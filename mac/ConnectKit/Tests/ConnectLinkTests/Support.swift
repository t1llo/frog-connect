import ConnectCore
import Foundation
import Network
import os
import Testing
@testable import ConnectLink

struct TimedOut: Error {}

/// Waits until `condition` holds, checking every few milliseconds.
@MainActor
func eventually(_ timeout: Duration = .seconds(3), _ condition: () -> Bool) async throws {
    let deadline = ContinuousClock.now + timeout
    while !condition() {
        if ContinuousClock.now > deadline { throw TimedOut() }
        try await Task.sleep(for: .milliseconds(5))
    }
}

/// A clock the test moves by hand.
final class TestClock: Sendable {
    private let value = OSAllocatedUnfairLock(initialState: Date(timeIntervalSince1970: 1_800_000_000))
    var now: Date { value.withLock { $0 } }
    func advance(_ seconds: TimeInterval) { value.withLock { $0 += seconds } }
}

/// The phone's end of a connection: what it writes, and what it has received so far.
protocol PhoneWire: Sendable {
    func write(_ data: Data)
    func takeReceived() -> Data
    var isClosed: Bool { get }
    /// Everything the Mac sent has been collected and nothing more comes.
    var hasEnded: Bool { get }
}

/// Bytes collected by a background drain.
final class ByteBox: Sendable {
    private let state = OSAllocatedUnfairLock(initialState: (data: Data(), closed: false))
    func append(_ data: Data) { state.withLock { $0.data.append(data) } }
    func take() -> Data { state.withLock { s in defer { s.data = Data() }; return s.data } }
    func markClosed() { state.withLock { $0.closed = true } }
    var isClosed: Bool { state.withLock { $0.closed } }
}

/// The phone's end of a `MemoryPipe`.
final class MemoryWire: PhoneWire {
    let pipe: MemoryPipe
    private let box = ByteBox()

    init(_ pipe: MemoryPipe) {
        self.pipe = pipe
        let box = self.box
        let outgoing = pipe.outgoing
        Task.detached {
            for await chunk in outgoing { box.append(chunk) }
            box.markClosed()
        }
    }

    func write(_ data: Data) { pipe.feed(data) }
    func takeReceived() -> Data { box.take() }
    var isClosed: Bool { pipe.isClosed }
    var hasEnded: Bool { box.isClosed }
}

/// The phone's end of a real TCP connection to 127.0.0.1.
final class TCPWire: PhoneWire {
    private let connection: NWConnection
    private let box = ByteBox()

    init(port: UInt16) {
        connection = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
        connection.start(queue: DispatchQueue(label: "test.phone"))
        receive()
    }

    private func receive() {
        let box = self.box, connection = self.connection
        connection.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, complete, error in
            if let data { box.append(data) }
            if complete || error != nil { box.markClosed() } else { self?.receive() }
        }
    }

    func write(_ data: Data) { connection.send(content: data, completion: .idempotent) }
    func takeReceived() -> Data { box.take() }
    var isClosed: Bool { box.isClosed }
    var hasEnded: Bool { box.isClosed }
    func cancel() { connection.cancel() }
}

/// The phone's side of the protocol, from protocol/README.md.
@MainActor
final class TestPhone {
    let id: UUID
    let secret: Data
    let wire: any PhoneWire
    let nonce = CompanionBytes.random(count: 32)
    private var reader = CompanionFrameReader()
    private var sealer: CompanionFrameSealer?
    private var opener: CompanionFrameOpener?

    init(_ wire: any PhoneWire, id: UUID = UUID(), secret: Data) {
        self.wire = wire
        self.id = id
        self.secret = secret
    }

    /// Handshake and hellos. Returns the Mac's hello.
    @discardableResult
    func connect(name: String = "Test phone", expectMacID macID: UUID? = nil) async throws -> CompanionMessage {
        try await handshake(expectMacID: macID)
        return try await hello(name: name)
    }

    /// The first half of `connect`: both handshakes, and the keys from them.
    func handshake(expectMacID macID: UUID? = nil) async throws {
        wire.write(CompanionHandshake(deviceID: id, nonce: nonce).encoded())
        let server = try await serverHandshake()
        if let macID { #expect(server.deviceID == macID) }
        let keys = CompanionKeys.derive(secret: secret, clientNonce: nonce, serverNonce: server.nonce)
        sealer = CompanionFrameSealer(key: keys.clientToServer)
        opener = CompanionFrameOpener(key: keys.serverToClient)
    }

    /// The second half: the phone's hello. Returns the Mac's.
    func hello(name: String = "Test phone") async throws -> CompanionMessage {
        send(.hello(name: name, platform: "android", version: 1))
        return try await next()
    }

    private func serverHandshake() async throws -> CompanionHandshake {
        let deadline = ContinuousClock.now + .seconds(3)
        while true {
            reader.append(wire.takeReceived())
            if let handshake = try reader.readHandshake() { return handshake }
            if ContinuousClock.now > deadline || wire.isClosed { throw TimedOut() }
            try await Task.sleep(for: .milliseconds(5))
        }
    }

    func send(_ message: CompanionMessage) {
        wire.write(try! sealer!.seal(message.encoded()))
    }

    /// The next message from the Mac.
    func next(timeout: Duration = .seconds(3)) async throws -> CompanionMessage {
        let deadline = ContinuousClock.now + timeout
        while true {
            let ended = wire.hasEnded
            reader.append(wire.takeReceived())
            if let sealed = try reader.readSealedFrame() { return try CompanionMessage.decode(try opener!.open(sealed)) }
            if ended || ContinuousClock.now > deadline { throw TimedOut() }
            try await Task.sleep(for: .milliseconds(5))
        }
    }

    /// Nothing more arrives for a moment.
    func expectSilence(_ duration: Duration = .milliseconds(150)) async throws {
        try await Task.sleep(for: duration)
        reader.append(wire.takeReceived())
        #expect(try reader.readSealedFrame() == nil)
    }
}

@MainActor
final class FakeClipboard: ClipboardSink {
    var texts: [(String, Bool)] = []
    var images: [(Data, String)] = []
    var works = true
    var connectivity: [Bool] = []
    /// While set, writes wait for `releaseHeld()`, like a pasteboard owner that takes its time.
    var holding = false
    private var held: [CheckedContinuation<Void, Never>] = []
    var heldCount: Int { held.count }

    func releaseHeld() {
        holding = false
        let waiting = held
        held = []
        for continuation in waiting { continuation.resume() }
    }

    func writeReceived(text: String, concealed: Bool) async -> Bool {
        if holding { await withCheckedContinuation { held.append($0) } }
        guard works else { return false }
        texts.append((text, concealed))
        return true
    }

    func writeReceived(image: Data, mime: String) async -> Bool {
        guard works else { return false }
        images.append((image, mime))
        return true
    }

    func phoneConnectivityChanged(anyConnected: Bool) { connectivity.append(anyConnected) }
}

@MainActor
final class FakeNotifier: LinkNotifier {
    var files: [(URL, String)] = []
    var unpaired: [String] = []
    var paired: [String] = []
    func fileSaved(_ url: URL, from phoneName: String) { files.append((url, phoneName)) }
    func phoneUnpairedThisMac(_ phoneName: String) { unpaired.append(phoneName) }
    func phonePaired(_ phoneName: String) { paired.append(phoneName) }
}

/// Transports that only record what the link asks of them.
@MainActor
final class FakeTransports: LinkTransports {
    let macID: UUID
    let events: TransportEvents
    private let log: TransportLog
    private(set) var started = false
    private(set) var stopRequested = false
    private(set) var stopped = false

    init(macID: UUID, events: TransportEvents, log: TransportLog) {
        self.macID = macID
        self.events = events
        self.log = log
    }

    var isRunning: Bool { started && !stopRequested }

    func start() { started = true }

    func stop() async {
        stopRequested = true
        if log.holdStops { await withCheckedContinuation { log.held.append($0) } }
        stopped = true
    }
}

/// Every transport set a link made, in order.
@MainActor
final class TransportLog {
    private(set) var made: [FakeTransports] = []
    /// While set, stopping waits for `releaseStops()`, like a listener slow to let go of its port.
    var holdStops = false
    fileprivate var held: [CheckedContinuation<Void, Never>] = []

    var running: [FakeTransports] { made.filter(\.isRunning) }

    func releaseStops() {
        holdStops = false
        let waiting = held
        held = []
        for continuation in waiting { continuation.resume() }
    }

    var factory: @MainActor @Sendable (UUID, TransportEvents) -> any LinkTransports {
        { [self] macID, events in
            let transports = FakeTransports(macID: macID, events: events, log: self)
            made.append(transports)
            return transports
        }
    }
}

/// A link with no transports (or fake ones), an in-memory Keychain and a temporary folder.
@MainActor
final class LinkFixture {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("frog-connect-link-\(UUID().uuidString)", isDirectory: true)
    let clock = TestClock()
    let secrets = InMemorySecretStore()
    let clipboard = FakeClipboard()
    let notifier = FakeNotifier()
    let link: PhoneLink

    var downloads: URL { folder.appendingPathComponent("Downloads", isDirectory: true) }

    init(environment: LinkEnvironment = .test, transports: TransportLog? = nil) {
        let store = PairingStore(fileURL: folder.appendingPathComponent(PairingStore.fileName), secrets: secrets, registry: PairingRegistry())
        let clock = self.clock
        link = PhoneLink(environment: environment, pairingStore: store, files: FolderFileStore(folder: folder.appendingPathComponent("Downloads")),
                         macName: "Test Mac", now: { clock.now }, timers: false, addresses: { ["192.0.2.10"] },
                         transports: transports?.factory)
        link.clipboard = clipboard
        link.notifier = notifier
    }

    func load() async { await link.load() }

    deinit { try? FileManager.default.removeItem(at: folder) }

    /// Shows a code and pairs a phone with it over a new pipe; returns it connected.
    func pairPhone(transport: CompanionTransport = .tcp, name: String = "Test phone") async throws -> TestPhone {
        link.beginPairing()
        try await eventually { link.pairingURL != nil }
        let urlString = try #require(link.pairingURL)
        let url = try #require(CompanionPairingURL(string: urlString))
        #expect(url.macID == link.macID)
        #expect(url.macName == "Test Mac")
        #expect(url.hosts == ["192.0.2.10"])
        let pipe = MemoryPipe(transport: transport)
        link.accept(pipe)
        let phone = TestPhone(MemoryWire(pipe), secret: url.secret)
        let hello = try await phone.connect(name: name, expectMacID: link.macID)
        #expect(hello == .hello(name: "Test Mac", platform: "macos", version: 1))
        try await eventually { link.phones.contains { $0.id == phone.id } && link.state(of: phone.id).isConnected }
        return phone
    }

    /// The same phone coming back on a new pipe with its stored secret.
    func reconnect(_ phone: TestPhone, transport: CompanionTransport = .tcp) async throws -> TestPhone {
        let pipe = MemoryPipe(transport: transport)
        link.accept(pipe)
        let again = TestPhone(MemoryWire(pipe), id: phone.id, secret: phone.secret)
        try await again.connect()
        try await eventually { link.state(of: phone.id) == (transport == .tcp ? .wifi : .bluetooth) }
        return again
    }
}
