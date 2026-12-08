public import ConnectCore
public import Foundation
import Network
import os

/// One accepted TCP connection from a phone.
///
/// `@unchecked Sendable`: the connection is used only through Network's thread-safe calls (`send`,
/// `receive`, `cancel`), and the pipe's own mutable state sits behind a lock.
public final class TCPPipe: BytePipe, @unchecked Sendable {
    public let transport = CompanionTransport.tcp
    public let incoming: AsyncStream<Data>

    private let continuation: AsyncStream<Data>.Continuation
    private let connection: NWConnection
    private let queue: DispatchQueue
    private let state: OSAllocatedUnfairLock<State>

    private struct State {
        var closed = false
        var lastByteAt: Date
    }

    init(connection: NWConnection, queue: DispatchQueue) {
        self.connection = connection
        self.queue = queue
        state = OSAllocatedUnfairLock(initialState: State(lastByteAt: Date()))
        (incoming, continuation) = AsyncStream.makeStream(of: Data.self)
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled: self?.closeNow()
            default: break
            }
        }
        connection.start(queue: queue)
        receiveNext()
    }

    public var lastByteAt: Date { state.withLock { $0.lastByteAt } }
    public var isClosed: Bool { state.withLock { $0.closed } }

    private func receiveNext() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let data, !data.isEmpty {
                let open = self.state.withLock { state -> Bool in
                    guard !state.closed else { return false }
                    state.lastByteAt = Date()
                    return true
                }
                guard open else { return }
                self.continuation.yield(data)
            }
            if isComplete || error != nil {
                self.closeNow()
            } else if !self.isClosed {
                self.receiveNext()
            }
        }
    }

    public func send(_ data: Data) {
        guard !isClosed else { return }
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            if error != nil { self?.closeNow() }
        })
    }

    /// Ends the stream; what was sent before (such as `unpair`) still goes out, then the connection closes.
    public func close() {
        guard markClosed() else { return }
        continuation.finish()
        let connection = self.connection
        connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
            connection.cancel()
        })
        queue.asyncAfter(deadline: .now() + 2) { connection.cancel() }
    }

    private func closeNow() {
        if markClosed() { continuation.finish() }
        connection.cancel()
    }

    private func markClosed() -> Bool {
        state.withLock { state in
            guard !state.closed else { return false }
            state.closed = true
            return true
        }
    }
}

/// Listens on TCP 47321, or any free port when that one is taken, and advertises `_frogcompanion._tcp`
/// with TXT `id=<mac uuid>` under the computer's default service name. Runs on its own queue, which is
/// also this actor's executor, so nothing here touches the main thread.
public actor TCPServer: QueueActor {
    public enum Event: Sendable {
        case state(ListenerState, portTaken: Bool)
        /// The Bonjour name the system registered (nil when withdrawn).
        case serviceName(String?)
        case pipe(TCPPipe)
    }

    nonisolated let queue = DispatchSerialQueue(label: "frog-connect.tcp", qos: .userInitiated)
    public nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

    private let macID: UUID
    private let advertise: Bool
    private let loopbackOnly: Bool
    private let preferredPort: UInt16
    private let onEvent: @Sendable (Event) -> Void
    private var listener: NWListener?
    /// Cancelled listeners until they report `.cancelled`, when their port is free again.
    private var closing: [ObjectIdentifier: NWListener] = [:]
    private var releaseWaiters: [CheckedContinuation<Void, Never>] = []
    private var stopped = true
    private var portTaken = false
    private var retryPending = false
    private static let log = Logger(subsystem: "frog-connect", category: "tcp")
    /// `kDNSServiceErr_PolicyDenied`: the Local Network privacy setting is off for this app.
    private static let policyDenied: Int32 = -65570

    /// - Parameters:
    ///   - port: the port to try first; 0 means any free port.
    ///   - advertise: publish the Bonjour service (off for the loopback test).
    ///   - loopbackOnly: accept only connections from this Mac (the loopback test).
    public init(macID: UUID, port: UInt16 = CompanionProtocol.defaultTCPPort, advertise: Bool = true, loopbackOnly: Bool = false,
                onEvent: @escaping @Sendable (Event) -> Void) {
        self.macID = macID
        self.preferredPort = port
        self.advertise = advertise
        self.loopbackOnly = loopbackOnly
        self.onEvent = onEvent
    }

    public func start() {
        guard stopped else { return }
        stopped = false
        onEvent(.state(.starting, portTaken: false))
        listen(on: NWEndpoint.Port(rawValue: preferredPort) ?? .any)
    }

    /// Stops listening; returns once the port is free for a new listener (at most about two seconds).
    public func stop() async {
        stopped = true
        if let listener { cancel(listener) }
        listener = nil
        onEvent(.state(.stopped, portTaken: false))
        await untilReleased()
    }

    private func cancel(_ listener: NWListener) {
        closing[ObjectIdentifier(listener)] = listener
        listener.cancel()
    }

    private func untilReleased() async {
        guard !closing.isEmpty else { return }
        await withCheckedContinuation { continuation in
            releaseWaiters.append(continuation)
            queue.asyncAfter(deadline: .now() + 2) { [self] in onQueue { $0.resumeReleaseWaiters() } }
        }
    }

    private func released(_ id: ObjectIdentifier) {
        closing[id] = nil
        if closing.isEmpty { resumeReleaseWaiters() }
    }

    private func resumeReleaseWaiters() {
        let waiters = releaseWaiters
        releaseWaiters = []
        for waiter in waiters { waiter.resume() }
    }

    /// Tries again now after a failure, as when a network comes back.
    public func retryIfFailed() {
        guard !stopped, listener == nil else { return }
        listen(on: NWEndpoint.Port(rawValue: preferredPort) ?? .any)
    }

    private func listen(on port: NWEndpoint.Port) {
        guard !stopped else { return }
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.includePeerToPeer = false
        parameters.allowLocalEndpointReuse = true
        if loopbackOnly { parameters.requiredInterfaceType = .loopback }

        let listener: NWListener
        do {
            listener = try NWListener(using: parameters, on: port)
        } catch {
            Self.log.error("Listener could not start: \(error.localizedDescription, privacy: .public)")
            if port != .any { listen(on: .any) } else { fail(error) }
            return
        }
        if advertise {
            var txt = NWTXTRecord()
            txt[CompanionProtocol.bonjourTXTKey] = macID.companionString
            listener.service = NWListener.Service(name: nil, type: CompanionProtocol.bonjourType, domain: nil, txtRecord: txt)
            listener.serviceRegistrationUpdateHandler = { [weak self] change in
                self?.onQueue { server in server.registrationChanged(change) }
            }
        }
        let fallback = port == .any && preferredPort != 0
        let id = ObjectIdentifier(listener)
        listener.stateUpdateHandler = { [weak self, weak listener] state in
            if case .cancelled = state {
                self?.onQueue { server in server.released(id) }
                return
            }
            guard let listener else { return }
            self?.onQueue { server in server.listenerChanged(state, listener: listener, requested: port, fallback: fallback) }
        }
        listener.newConnectionHandler = { [weak self] connection in
            self?.onQueue { server in server.accept(connection) }
        }
        self.listener = listener
        listener.start(queue: queue)
    }

    private func listenerChanged(_ state: NWListener.State, listener: NWListener, requested: NWEndpoint.Port, fallback: Bool) {
        guard listener === self.listener else { return }
        switch state {
        case .ready:
            onEvent(.state(.listening(port: listener.port?.rawValue ?? 0, fallback: fallback), portTaken: portTaken))
        case .waiting(let error):
            if Self.isPolicyDenied(error) { onEvent(.state(.localNetworkDenied, portTaken: portTaken)) }
        case .failed(let error):
            Self.log.error("Listener failed: \(error.localizedDescription, privacy: .public)")
            cancel(listener)
            self.listener = nil
            if requested != .any, case .posix(.EADDRINUSE) = error {
                portTaken = true
                listen(on: .any)
            } else {
                fail(error)
            }
        default:
            break
        }
    }

    private func fail(_ error: any Error) {
        if let error = error as? NWError, Self.isPolicyDenied(error) {
            onEvent(.state(.localNetworkDenied, portTaken: portTaken))
        } else {
            onEvent(.state(.failed(error.localizedDescription), portTaken: portTaken))
        }
        scheduleRetry()
    }

    /// Every 5 s after a failure.
    private func scheduleRetry() {
        guard !retryPending else { return }
        retryPending = true
        queue.asyncAfter(deadline: .now() + 5) { [weak self] in
            self?.onQueue { server in
                server.retryPending = false
                server.retryIfFailed()
            }
        }
    }

    private func registrationChanged(_ change: NWListener.ServiceRegistrationChange) {
        switch change {
        case .add(let endpoint):
            if case let .service(name, _, _, _) = endpoint { onEvent(.serviceName(name)) }
        case .remove:
            onEvent(.serviceName(nil))
        @unknown default:
            break
        }
    }

    private func accept(_ connection: NWConnection) {
        guard !stopped else { connection.cancel(); return }
        let pipe = TCPPipe(connection: connection, queue: queue)
        pipe.start()
        onEvent(.pipe(pipe))
    }

    static func isPolicyDenied(_ error: NWError) -> Bool {
        if case .dns(let code) = error { return code == policyDenied }
        return false
    }
}
