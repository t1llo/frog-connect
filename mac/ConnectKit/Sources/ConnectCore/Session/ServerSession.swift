public import Foundation

/// A secret the Mac may use for a client: the stored one, or the pending pairing secret.
public struct SecretCandidate: Sendable, Equatable {
    public var secret: Data
    public var isPending: Bool
    public init(secret: Data, isPending: Bool) { self.secret = secret; self.isPending = isPending }
}

/// Frog Companion protocol v1 as the server (the Mac), with no I/O of its own.
///
/// The owner feeds it the bytes that arrive with `receive`, writes every `.write` output to the pipe in
/// order, and calls `tick` about once a second. Time and the server nonce are injected, so a test can
/// replay a transcript byte for byte.
///
/// After `.established` and after each `.clip`, the session pauses: the owner first handles it (stores
/// the pairing, saves the clip and seals its `ack`), then calls `resume` to go on with the bytes already
/// buffered. Frames are sealed in counter order, so nothing the owner seals can overtake a frame the
/// session sealed but the owner had not written yet.
///
/// The Mac's `hello` is what tells the phone it is paired, so it is held back until the owner accepts the
/// session: `resume` writes it first, and so does the first frame the owner seals. A session the owner
/// closes instead (a pairing code withdrawn meanwhile, a pairing that could not be stored) never sends it.
public struct ServerSession: Sendable {
    public enum Phase: Sendable, Equatable {
        case awaitingHandshake
        case awaitingHello
        case established
        case closed(CloseReason)
    }

    public enum CloseReason: Sendable, Equatable {
        /// A client ID with no stored secret, while no pairing code is shown. No byte was sent back.
        case unknownClient
        case decryptFailed
        case expectedHello
        /// The first frame claimed more than `maxHelloSealedLength` bytes.
        case helloTooLarge
        /// No `hello` within `handshakeDeadline` of the accept.
        case handshakeTimeout
        /// Nothing received for `CompanionProtocol.receiveTimeout`.
        case timeout
        case protocolError(String)
        case peerUnpaired
        case pipeClosed
        case local(String)
    }

    public enum Output: Sendable, Equatable {
        /// Bytes for the pipe, in order.
        case write(Data)
        /// A known (or pairing) client sent its handshake and got ours: show "Connecting…".
        case handshaking(peerID: UUID)
        /// A client this Mac has no secret for sent its handshake; `.closed(.unknownClient)` follows. Nothing
        /// was sent back. The owner may know the ID but have failed to read its key.
        case refused(peerID: UUID)
        /// The client's hello decrypted. The session pauses until `resume`, which sends the Mac's hello.
        case established(peerID: UUID, name: String, platform: String, candidate: SecretCandidate)
        /// A clip within the limits. Store it, then `ack` it unless storing failed, then `resume`.
        case clip(CompanionClipHeader, body: Data)
        case ackReceived(String)
        /// The phone unpaired this Mac; `.closed(.peerUnpaired)` follows.
        case unpaired
        case closed(CloseReason)
    }

    public enum SendError: Error, Equatable {
        case notEstablished
    }

    /// The client's hello is tiny; a bigger first frame is refused before any of it is buffered.
    public static let maxHelloSealedLength = 64 * 1024
    /// From accept to an established session.
    public static let handshakeDeadline: TimeInterval = 15

    public let localID: UUID
    public let localName: String
    public let transport: CompanionTransport
    public let startedAt: Date

    public private(set) var phase: Phase = .awaitingHandshake
    public private(set) var peerID: UUID?
    public private(set) var peerName = ""
    public private(set) var peerPlatform = ""
    public private(set) var lastSentAt: Date
    /// Waiting for the owner to handle `.established` or `.clip`.
    public private(set) var isPaused = false

    private var reader = CompanionFrameReader()
    private var sealer: CompanionFrameSealer?
    private var opener: CompanionFrameOpener?
    private var pendingHello: PendingHello?
    /// The Mac's sealed hello, until the owner accepts the session.
    private var heldReply: Data?
    private let randomNonce: @Sendable () -> Data

    private struct PendingHello: Sendable {
        let clientID: UUID
        let clientNonce: Data
        let serverNonce: Data
        let candidates: [SecretCandidate]
    }

    public init(localID: UUID, localName: String, transport: CompanionTransport, now: Date,
                randomNonce: @escaping @Sendable () -> Data = { CompanionBytes.random(count: CompanionProtocol.nonceLength) }) {
        self.localID = localID
        self.localName = localName
        self.transport = transport
        self.startedAt = now
        self.lastSentAt = now
        self.randomNonce = randomNonce
    }

    public var isEstablished: Bool { phase == .established }
    public var isClosed: Bool { if case .closed = phase { true } else { false } }

    // MARK: Receiving

    /// Takes bytes in arrival order; chunk boundaries mean nothing.
    public mutating func receive(_ bytes: Data, now: Date, candidates: (UUID) -> [SecretCandidate]) -> [Output] {
        guard !isClosed else { return [] }
        reader.append(bytes)
        guard !isPaused else { return [] }
        return process(now: now, candidates: candidates)
    }

    /// Goes on after `.established` or `.clip` was handled.
    public mutating func resume(now: Date, candidates: (UUID) -> [SecretCandidate]) -> [Output] {
        guard isPaused, !isClosed else { return [] }
        isPaused = false
        let reply = takeHeldReply()
        return (reply.isEmpty ? [] : [.write(reply)]) + process(now: now, candidates: candidates)
    }

    /// The Mac's hello, once: whatever is written next must follow it.
    private mutating func takeHeldReply() -> Data {
        defer { heldReply = nil }
        return heldReply ?? Data()
    }

    private mutating func process(now: Date, candidates: (UUID) -> [SecretCandidate]) -> [Output] {
        var out: [Output] = []
        do {
            while !isPaused {
                switch phase {
                case .closed:
                    return out

                case .awaitingHandshake:
                    guard let hello = try reader.readHandshake() else { return out }
                    let list = candidates(hello.deviceID)
                    // Nothing goes back to a client this Mac has no secret for.
                    guard !list.isEmpty else { return out + [.refused(peerID: hello.deviceID)] + close(.unknownClient) }
                    let mine = CompanionHandshake(deviceID: localID, nonce: randomNonce())
                    out.append(.write(mine.encoded()))
                    lastSentAt = now
                    pendingHello = PendingHello(clientID: hello.deviceID, clientNonce: hello.nonce, serverNonce: mine.nonce,
                                                candidates: list)
                    phase = .awaitingHello
                    out.append(.handshaking(peerID: hello.deviceID))

                case .awaitingHello:
                    guard let pending = pendingHello,
                          let sealed = try reader.readSealedFrame(maxLength: Self.maxHelloSealedLength) else { return out }
                    // Each candidate secret, the stored one first, is tried on the client's first frame.
                    var match: (CompanionKeys, SecretCandidate, Data)?
                    for candidate in pending.candidates {
                        let keys = CompanionKeys.derive(secret: candidate.secret, clientNonce: pending.clientNonce,
                                                        serverNonce: pending.serverNonce)
                        if let plaintext = try? CompanionFrameCrypto.open(sealed, key: keys.clientToServer, counter: 0) {
                            match = (keys, candidate, plaintext)
                            break
                        }
                    }
                    guard let (keys, candidate, plaintext) = match else { return out + close(.decryptFailed) }
                    guard case let .hello(name, platform, _) = try? CompanionMessage.decode(plaintext) else {
                        return out + close(.expectedHello)
                    }
                    opener = CompanionFrameOpener(key: keys.clientToServer, counter: 1)
                    sealer = CompanionFrameSealer(key: keys.serverToClient)
                    peerID = pending.clientID
                    peerName = name
                    peerPlatform = platform
                    pendingHello = nil
                    phase = .established
                    heldReply = try seal(.hello(name: localName, platform: CompanionProtocol.platformMac,
                                                version: CompanionProtocol.version), now: now)
                    out.append(.established(peerID: pending.clientID, name: name, platform: platform, candidate: candidate))
                    isPaused = true

                case .established:
                    guard let sealed = try reader.readSealedFrame(), var opener else { return out }
                    guard let plaintext = try? opener.open(sealed) else { return out + close(.decryptFailed) }
                    self.opener = opener
                    // A malformed message is ignored; the stream itself is still in step.
                    guard let message = try? CompanionMessage.decode(plaintext) else { continue }
                    switch message {
                    case let .clip(header, body):
                        // Wrong size or over the transport's limit: ignored without an ack.
                        guard body.count == header.size, body.count <= transport.maxClipSize else { continue }
                        out.append(.clip(header, body: body))
                        isPaused = true
                    case let .ack(id):
                        out.append(.ackReceived(id))
                    case .ping:
                        out.append(.write(try seal(.pong, now: now)))
                    case .unpair:
                        out.append(.unpaired)
                        return out + close(.peerUnpaired)
                    case .pong, .hello, .unknown:
                        continue
                    }
                }
            }
            return out
        } catch let CompanionFrameError.invalidLength(n) {
            if phase == .awaitingHello, Int(n) > Self.maxHelloSealedLength, Int(n) <= CompanionProtocol.maxSealedLength {
                return out + close(.helloTooLarge)
            }
            return out + close(.protocolError("frame length \(n)"))
        } catch is CompanionHandshake.DecodeError {
            return out + close(.protocolError("bad handshake"))
        } catch {
            return out + close(.protocolError(String(describing: error)))
        }
    }

    // MARK: Sending

    /// One sealed frame for the pipe. Only once established; the first one carries the Mac's hello before it.
    public mutating func send(_ message: CompanionMessage, now: Date) throws -> Data {
        guard phase == .established, sealer != nil else { throw SendError.notEstablished }
        let frame = try seal(message, now: now)
        return takeHeldReply() + frame
    }

    public mutating func ack(_ clipID: String, now: Date) throws -> Data {
        try send(.ack(id: clipID), now: now)
    }

    private mutating func seal(_ message: CompanionMessage, now: Date) throws -> Data {
        guard var sealer else { throw SendError.notEstablished }
        let frame = try sealer.seal { message.encoded() }
        self.sealer = sealer
        lastSentAt = now
        return frame
    }

    // MARK: Timers

    /// The handshake deadline, the receive timeout (from the last byte off the wire), and the ping after
    /// 15 s (TCP) or 25 s (Bluetooth) without sending.
    public mutating func tick(now: Date, lastByteAt: Date) -> [Output] {
        guard !isClosed else { return [] }
        if phase != .established, now.timeIntervalSince(startedAt) >= Self.handshakeDeadline {
            return close(.handshakeTimeout)
        }
        if now.timeIntervalSince(max(lastByteAt, startedAt)) >= CompanionProtocol.receiveTimeout {
            return close(.timeout)
        }
        if phase == .established, heldReply == nil, now.timeIntervalSince(lastSentAt) >= transport.pingInterval,
           let frame = try? seal(.ping, now: now) {
            return [.write(frame)]
        }
        return []
    }

    public mutating func close(_ reason: CloseReason) -> [Output] {
        guard !isClosed else { return [] }
        phase = .closed(reason)
        isPaused = false
        reader = CompanionFrameReader()
        sealer = nil
        opener = nil
        pendingHello = nil
        heldReply = nil
        return [.closed(reason)]
    }
}
