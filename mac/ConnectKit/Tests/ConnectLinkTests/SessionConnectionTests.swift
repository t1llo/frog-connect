import ConnectCore
import Foundation
import Network
import Testing
@testable import ConnectLink

/// Records what a connection reports, and stores clips slowly when asked to.
@MainActor
final class RecordingDelegate: SessionConnectionDelegate {
    var established: [UUID] = []
    var clips: [CompanionClipHeader] = []
    var closed: [ServerSession.CloseReason] = []
    var storeDelay: Duration = .zero

    func connection(_ connection: SessionConnection, isHandshakingWith peerID: UUID) async {}
    func connection(_ connection: SessionConnection, establishedWith peerID: UUID, name: String, platform: String,
                    candidate: SecretCandidate) async -> Bool {
        established.append(peerID)
        return true
    }
    func connection(_ connection: SessionConnection, received header: CompanionClipHeader, body: Data) async -> SessionConnection.ReceiveResult {
        if storeDelay != .zero { try? await Task.sleep(for: storeDelay) }
        clips.append(header)
        return .stored
    }
    func connection(_ connection: SessionConnection, receivedAck clipID: String) async {}
    func connectionReceivedUnpair(_ connection: SessionConnection) async {}
    func connection(_ connection: SessionConnection, closedWith reason: ServerSession.CloseReason) async { closed.append(reason) }
}

@Suite("Session connection")
@MainActor
struct SessionConnectionTests {
    let macID = UUID()
    let secret = CompanionBytes.random(count: 32)

    private func start(_ pipe: MemoryPipe, delegate: RecordingDelegate, clock: TestClock? = nil) -> SessionConnection {
        let secret = self.secret
        let connection = SessionConnection(pipe: pipe, localID: macID, localName: "Test Mac",
                                           candidates: { _ in [SecretCandidate(secret: secret, isPending: false)] },
                                           delegate: delegate, now: { clock?.now ?? Date() }, tickInterval: nil)
        Task.detached { await connection.run() }
        return connection
    }

    /// A wire that hands the Mac one small piece at a time.
    final class ChunkedWire: PhoneWire {
        let inner: MemoryWire
        let size: Int
        init(_ pipe: MemoryPipe, size: Int) { inner = MemoryWire(pipe); self.size = size }
        func write(_ data: Data) {
            var i = data.startIndex
            while i < data.endIndex {
                let end = min(i + size, data.endIndex)
                inner.write(data[i..<end])
                i = end
            }
        }
        func takeReceived() -> Data { inner.takeReceived() }
        var isClosed: Bool { inner.isClosed }
        var hasEnded: Bool { inner.hasEnded }
    }

    @Test(arguments: [1, 4096])
    func chunkedInput(size: Int) async throws {
        let pipe = MemoryPipe()
        let delegate = RecordingDelegate()
        _ = start(pipe, delegate: delegate)
        let phone = TestPhone(ChunkedWire(pipe, size: size), secret: secret)
        try await phone.connect()
        let body = Data(repeating: 7, count: 10_000)
        phone.send(.clip(CompanionClipHeader(id: "c", kind: .file, mime: "application/octet-stream", name: "f", size: body.count), body: body))
        phone.send(.ping)
        #expect(try await phone.next() == .ack(id: "c"))
        #expect(try await phone.next() == .pong)
        #expect(delegate.established == [phone.id])
    }

    @Test func sendWhileReceivingKeepsFramesInOrder() async throws {
        let pipe = MemoryPipe()
        let delegate = RecordingDelegate()
        delegate.storeDelay = .milliseconds(100)
        let connection = start(pipe, delegate: delegate)
        let phone = TestPhone(MemoryWire(pipe), secret: secret)
        try await phone.connect()
        phone.send(.clip(CompanionClipHeader(id: "slow", kind: .text, mime: "text/plain", size: 1), body: Data("x".utf8)))
        try await Task.sleep(for: .milliseconds(20))
        // The Mac sends while the clip is still being stored; the ack follows, and both open in order.
        try await connection.send(OutgoingClip(.text("from the Mac")))
        guard case .clip = try await phone.next() else { Issue.record("Expected the Mac's clip first"); return }
        #expect(try await phone.next() == .ack(id: "slow"))
    }

    @Test func timesOutAfterSilenceByTheInjectedClock() async throws {
        let pipe = MemoryPipe(now: Date(timeIntervalSince1970: 1_800_000_000))
        let delegate = RecordingDelegate()
        let clock = TestClock()
        let connection = start(pipe, delegate: delegate, clock: clock)
        clock.advance(14)
        await connection.tick()
        #expect(delegate.closed.isEmpty)
        clock.advance(1)
        await connection.tick()
        try await eventually { delegate.closed == [.handshakeTimeout] }
        #expect(pipe.isClosed)
    }

    @Test func sendingAfterCloseThrows() async throws {
        let pipe = MemoryPipe()
        let delegate = RecordingDelegate()
        let connection = start(pipe, delegate: delegate)
        await connection.close(.local("test"))
        await #expect(throws: SessionConnection.SendError.closed) { try await connection.send(OutgoingClip(.text("x"))) }
        #expect(delegate.closed == [.local("test")])
    }
}

@Suite("TCP loopback", .serialized)
@MainActor
struct TCPLoopbackTests {
    @Test func pairAndExchangeClipsOverRealTCP() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let link = fixture.link
        let portBox = ByteBox()
        let (pipes, accepted) = AsyncStream.makeStream(of: TCPPipe.self)
        let server = TCPServer(macID: try #require(link.macID), port: 0, advertise: false, loopbackOnly: true) { event in
            switch event {
            case let .state(.listening(port, _), _): portBox.append(CompanionBytes.bigEndian(UInt32(port)))
            case let .pipe(pipe): accepted.yield(pipe)
            default: break
            }
        }
        let acceptor = Task { @MainActor in
            for await pipe in pipes { link.accept(pipe) }
        }
        defer { acceptor.cancel() }
        await server.start()
        var portData = Data()
        let deadline = ContinuousClock.now + .seconds(5)
        while portData.count < 4 {
            portData.append(portBox.take())
            if ContinuousClock.now > deadline { throw TimedOut() }
            try await Task.sleep(for: .milliseconds(5))
        }
        let port = UInt16(CompanionBytes.uint32(portData, at: 0))
        #expect(port != 0)

        link.beginPairing()
        try await eventually { link.pairingURL != nil }
        let urlString = try #require(link.pairingURL)
        let url = try #require(CompanionPairingURL(string: urlString))
        let wire = TCPWire(port: port)
        let phone = TestPhone(wire, secret: url.secret)
        #expect(try await phone.connect(expectMacID: link.macID) == .hello(name: "Test Mac", platform: "macos", version: 1))
        try await eventually { link.state(of: phone.id) == .wifi }

        let body = Data("over TCP".utf8)
        phone.send(.clip(CompanionClipHeader(id: "t1", kind: .text, mime: "text/plain", size: body.count), body: body))
        #expect(try await phone.next() == .ack(id: "t1"))
        #expect(fixture.clipboard.texts.map(\.0) == ["over TCP"])

        link.clipboardDidCopy(.text("from the Mac"))
        guard case let .clip(header, received) = try await phone.next() else { Issue.record("Expected a clip"); return }
        #expect(String(data: received, encoding: .utf8) == "from the Mac")
        phone.send(.ack(id: header.id))
        try await eventually { link.recents.items.first?.status == .delivered }

        wire.cancel()
        try await eventually { link.state(of: phone.id) == .offline }
        await server.stop()
    }
}
