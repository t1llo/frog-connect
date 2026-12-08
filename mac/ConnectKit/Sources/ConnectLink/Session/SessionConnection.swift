public import ConnectCore
public import Foundation
import os

/// What the owner of the connections (the `PhoneLink`) hears from each one, on the main actor.
@MainActor
public protocol SessionConnectionDelegate: AnyObject, Sendable {
    func connection(_ connection: SessionConnection, isHandshakingWith peerID: UUID) async
    /// A client with no secret here was turned away (the connection closes next).
    func connection(_ connection: SessionConnection, refusedUnknownClient peerID: UUID) async
    /// Return false to close the connection, as when a new pairing could not be stored.
    func connection(_ connection: SessionConnection, establishedWith peerID: UUID, name: String, platform: String,
                    candidate: SecretCandidate) async -> Bool
    /// Store the clip; it is acked unless this returns `.failed`.
    func connection(_ connection: SessionConnection, received header: CompanionClipHeader, body: Data) async -> SessionConnection.ReceiveResult
    func connection(_ connection: SessionConnection, receivedAck clipID: String) async
    func connectionReceivedUnpair(_ connection: SessionConnection) async
    func connection(_ connection: SessionConnection, closedWith reason: ServerSession.CloseReason) async
}

extension SessionConnectionDelegate {
    public func connection(_ connection: SessionConnection, refusedUnknownClient peerID: UUID) async {}
}

/// Runs one `ServerSession` over one pipe, off the main thread: it reads the pipe's bytes one chunk at a
/// time, seals and opens frames (up to 200 MiB) here, and ticks the session's timers once a second.
///
/// Every frame is sealed and written in one step on this actor, so frames leave in counter order even
/// while the delegate is busy storing a clip.
public actor SessionConnection {
    public enum ReceiveResult: Sendable, Equatable {
        /// Stored now: acknowledge it.
        case stored
        /// Seen before: not stored again, still acknowledged.
        case duplicate
        /// Could not be stored: no acknowledgement, so the phone sends it again later.
        case failed
    }

    public enum SendError: Error, Equatable {
        case closed
    }

    public nonisolated let id = UUID()
    public nonisolated let transport: CompanionTransport

    private let pipe: any BytePipe
    private var session: ServerSession
    private weak var delegate: (any SessionConnectionDelegate)?
    private let candidates: @Sendable (UUID) -> [SecretCandidate]
    private let now: @Sendable () -> Date
    private let tickInterval: Duration?
    private var finished = false
    private var ticker: Task<Void, Never>?
    private static let log = Logger(subsystem: "frog-connect", category: "session")

    /// - Parameter tickInterval: how often the timers run; nil leaves them to `tick()`, for tests.
    public init(pipe: any BytePipe, localID: UUID, localName: String,
                candidates: @escaping @Sendable (UUID) -> [SecretCandidate],
                delegate: any SessionConnectionDelegate,
                now: @escaping @Sendable () -> Date = Date.init,
                tickInterval: Duration? = .seconds(1),
                randomNonce: @escaping @Sendable () -> Data = { CompanionBytes.random(count: CompanionProtocol.nonceLength) }) {
        self.pipe = pipe
        self.transport = pipe.transport
        self.session = ServerSession(localID: localID, localName: localName, transport: pipe.transport, now: now(),
                                     randomNonce: randomNonce)
        self.delegate = delegate
        self.candidates = candidates
        self.now = now
        self.tickInterval = tickInterval
    }

    public var isEstablished: Bool { session.isEstablished && !finished }
    public var isFinished: Bool { finished }

    /// Reads the pipe until the connection ends. Call once.
    public func run() async {
        if let interval = tickInterval {
            ticker = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: interval, tolerance: .milliseconds(200))
                    guard let self, !Task.isCancelled else { return }
                    await self.tick()
                }
            }
        }
        for await chunk in pipe.incoming {
            if finished { break }
            let outputs = session.receive(chunk, now: now(), candidates: candidates)
            await handle(outputs)
            if finished { break }
        }
        await finish(.pipeClosed)
    }

    /// The timers: handshake deadline, receive timeout and ping.
    public func tick() async {
        guard !finished else { return }
        await handle(session.tick(now: now(), lastByteAt: pipe.lastByteAt))
    }

    /// Reads the clip's body (a file is mapped), seals it and writes the frame.
    public func send(_ clip: OutgoingClip) throws {
        guard !finished, session.isEstablished else { throw SendError.closed }
        let body = try clip.loadBody()
        let frame = try session.send(.clip(clip.header, body: body), now: now())
        pipe.send(frame)
    }

    /// Tells the phone it is unpaired, as far as that goes, and closes.
    public func sendUnpairAndClose() async {
        if !finished, session.isEstablished, let frame = try? session.send(.unpair, now: now()) {
            pipe.send(frame)
        }
        await finish(.local("unpaired on this Mac"))
    }

    public func close(_ reason: ServerSession.CloseReason) async {
        await finish(reason)
    }

    private func handle(_ outputs: [ServerSession.Output]) async {
        var queue = outputs[...]
        while let output = queue.popFirst() {
            if finished { return }
            switch output {
            case .write(let data):
                pipe.send(data)
            case .handshaking(let peer):
                await delegate?.connection(self, isHandshakingWith: peer)
            case .refused(let peer):
                await delegate?.connection(self, refusedUnknownClient: peer)
            case let .established(peer, name, platform, candidate):
                let accepted = await delegate?.connection(self, establishedWith: peer, name: name, platform: platform,
                                                          candidate: candidate) ?? false
                guard accepted else { return await finish(.local("pairing not stored")) }
                queue.append(contentsOf: session.resume(now: now(), candidates: candidates))
            case let .clip(header, body):
                let result = await delegate?.connection(self, received: header, body: body) ?? .failed
                if finished { return }
                if result != .failed, let frame = try? session.ack(header.id, now: now()) { pipe.send(frame) }
                queue.append(contentsOf: session.resume(now: now(), candidates: candidates))
            case .ackReceived(let id):
                await delegate?.connection(self, receivedAck: id)
            case .unpaired:
                await delegate?.connectionReceivedUnpair(self)
            case .closed(let reason):
                await finish(reason)
            }
        }
    }

    private func finish(_ reason: ServerSession.CloseReason) async {
        guard !finished else { return }
        finished = true
        ticker?.cancel()
        ticker = nil
        _ = session.close(reason)
        pipe.close()
        Self.log.info("Connection over \(self.transport.rawValue, privacy: .public) closed: \(String(describing: reason), privacy: .public)")
        await delegate?.connection(self, closedWith: reason)
    }
}
