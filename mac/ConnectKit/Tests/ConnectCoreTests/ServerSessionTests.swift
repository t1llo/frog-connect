import Foundation
import Testing
@testable import ConnectCore

/// The phone's side of the protocol, written from protocol/README.md.
struct FakePhone {
    var id = UUID()
    let secret: Data
    var nonce = CompanionBytes.random(count: 32)
    var sealer: CompanionFrameSealer?
    var opener: CompanionFrameOpener?
    var reader = CompanionFrameReader()

    var handshake: CompanionHandshake { CompanionHandshake(deviceID: id, nonce: nonce) }

    mutating func receiveServerHandshake(_ bytes: Data, macID: UUID) throws {
        reader.append(bytes)
        let server = try #require(try reader.readHandshake())
        #expect(server.deviceID == macID)
        let keys = CompanionKeys.derive(secret: secret, clientNonce: nonce, serverNonce: server.nonce)
        sealer = CompanionFrameSealer(key: keys.clientToServer)
        opener = CompanionFrameOpener(key: keys.serverToClient)
    }

    mutating func frame(_ message: CompanionMessage) throws -> Data { try sealer!.seal(message.encoded()) }

    mutating func messages(_ bytes: Data) throws -> [CompanionMessage] {
        reader.append(bytes)
        var out: [CompanionMessage] = []
        while let sealed = try reader.readSealedFrame() { out.append(try CompanionMessage.decode(try opener!.open(sealed))) }
        return out
    }
}

/// Drives a `ServerSession` the way `SessionConnection` does: writes are collected, clips are stored
/// in a set (so a repeat is a duplicate) and acked, and the session is resumed after each decision.
struct SessionHarness {
    var session: ServerSession
    var candidates: [SecretCandidate]
    var written = Data()
    var clips: [CompanionClipHeader] = []
    var acks: [String] = []
    var established: SecretCandidate?
    var unpaired = false
    var closed: ServerSession.CloseReason?
    var handshaking: UUID?
    var refused: UUID?
    var stored = Set<String>()
    var now: Date
    /// Whether storing a clip works.
    var storeSucceeds = true

    init(macID: UUID, transport: CompanionTransport = .tcp, candidates: [SecretCandidate],
         now: Date = Date(timeIntervalSince1970: 1_000), nonce: Data? = nil) {
        self.now = now
        self.candidates = candidates
        let makeNonce: @Sendable () -> Data
        if let nonce { makeNonce = { nonce } } else { makeNonce = { CompanionBytes.random(count: 32) } }
        session = ServerSession(localID: macID, localName: "Test Mac", transport: transport, now: now, randomNonce: makeNonce)
    }

    mutating func feed(_ data: Data, chunk: Int = 5) {
        var i = data.startIndex
        while i < data.endIndex {
            let end = min(i + chunk, data.endIndex)
            let list = candidates
            handle(session.receive(data[i..<end], now: now, candidates: { _ in list }))
            i = end
        }
    }

    mutating func tick(lastByteAt: Date) { handle(session.tick(now: now, lastByteAt: lastByteAt)) }

    mutating func takeWritten() -> Data { defer { written = Data() }; return written }

    private mutating func handle(_ outputs: [ServerSession.Output]) {
        var queue = outputs
        while !queue.isEmpty {
            let output = queue.removeFirst()
            let list = candidates
            switch output {
            case .write(let data): written.append(data)
            case .handshaking(let peer): handshaking = peer
            case .refused(let peer): refused = peer
            case .established(_, _, _, let candidate):
                established = candidate
                queue += session.resume(now: now, candidates: { _ in list })
            case .clip(let header, _):
                if storeSucceeds {
                    if stored.insert(header.id.lowercased()).inserted { clips.append(header) }
                    if let frame = try? session.ack(header.id, now: now) { written.append(frame) }
                }
                queue += session.resume(now: now, candidates: { _ in list })
            case .ackReceived(let id): acks.append(id)
            case .unpaired: unpaired = true
            case .closed(let reason): closed = reason
            }
        }
    }
}

@Suite("Server session")
struct ServerSessionTests {
    let macID = UUID()

    private func connect(secret: Data, candidates: [SecretCandidate], transport: CompanionTransport = .tcp)
        throws -> (SessionHarness, FakePhone) {
        var harness = SessionHarness(macID: macID, transport: transport, candidates: candidates)
        var phone = FakePhone(secret: secret)
        harness.feed(phone.handshake.encoded())
        let serverHandshake = harness.takeWritten()
        #expect(serverHandshake.count == 52)
        #expect(harness.handshaking == phone.id)
        try phone.receiveServerHandshake(serverHandshake, macID: macID)
        harness.feed(try phone.frame(.hello(name: "Test phone", platform: "android", version: 1)))
        return (harness, phone)
    }

    @Test func handshakeHelloClipAckPing() throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)])
        #expect(harness.session.isEstablished)
        #expect(harness.session.peerName == "Test phone")
        #expect(harness.session.peerPlatform == "android")
        #expect(try phone.messages(harness.takeWritten()) == [.hello(name: "Test Mac", platform: "macos", version: 1)])

        let body = Data("hi".utf8)
        let clip = CompanionClipHeader(id: "c1", kind: .text, mime: "text/plain", size: 2)
        // Three frames in one chunk: the session pauses at the clip and goes on after the ack.
        harness.feed(try phone.frame(.clip(clip, body: body)) + phone.frame(.clip(clip, body: body)) + phone.frame(.ping), chunk: 1 << 20)
        #expect(harness.clips.map(\.id) == ["c1"], "A duplicate is stored once")
        #expect(try phone.messages(harness.takeWritten()) == [.ack(id: "c1"), .ack(id: "c1"), .pong], "and acked twice, in order")

        let frame = try harness.session.send(.clip(CompanionClipHeader(id: "m1", kind: .text, mime: "text/plain", size: 1), body: Data("x".utf8)),
                                             now: harness.now)
        harness.feed(try phone.frame(.ack(id: "m1")))
        #expect(harness.acks == ["m1"])
        #expect(try phone.messages(frame).count == 1)
    }

    @Test func pendingSecretIsTriedAfterStoredOne() throws {
        let stale = CompanionBytes.random(count: 32)
        let pending = CompanionBytes.random(count: 32)
        let (harness, _) = try connect(secret: pending, candidates: [.init(secret: stale, isPending: false), .init(secret: pending, isPending: true)])
        #expect(harness.session.isEstablished)
        #expect(harness.established?.isPending == true)
    }

    @Test func theMacsHelloWaitsUntilTheOwnerAccepts() throws {
        let secret = CompanionBytes.random(count: 32)
        let list = [SecretCandidate(secret: secret, isPending: true)]
        let now = Date(timeIntervalSince1970: 1_000)
        var session = ServerSession(localID: macID, localName: "Test Mac", transport: .tcp, now: now)
        var phone = FakePhone(secret: secret)
        guard case let .write(serverHandshake)? = session.receive(phone.handshake.encoded(), now: now, candidates: { _ in list }).first else {
            Issue.record("Expected the server handshake"); return
        }
        try phone.receiveServerHandshake(serverHandshake, macID: macID)
        let outputs = session.receive(try phone.frame(.hello(name: "Test phone", platform: "android", version: 1)), now: now,
                                      candidates: { _ in list })
        #expect(outputs == [.established(peerID: phone.id, name: "Test phone", platform: "android", candidate: list[0])],
                "Nothing is written before the owner decides")

        // Refused (the code was withdrawn meanwhile): the phone never hears it is paired.
        var refused = session
        #expect(refused.close(.local("refused")) == [.closed(.local("refused"))])

        // Accepted: the hello goes first, then anything the owner sends.
        var accepted = session
        let resumed = accepted.resume(now: now, candidates: { _ in list })
        guard case let .write(reply)? = resumed.first else { Issue.record("Expected the Mac's hello"); return }
        #expect(try phone.messages(reply) == [.hello(name: "Test Mac", platform: "macos", version: 1)])

        // A clip sealed before `resume` (the owner flushing its queue) carries the hello before it.
        var early = session
        var earlyPhone = phone
        earlyPhone.reader = CompanionFrameReader()
        earlyPhone.opener = CompanionFrameOpener(key: try #require(phone.opener).key)
        let frame = try early.send(.ping, now: now)
        #expect(try earlyPhone.messages(frame) == [.hello(name: "Test Mac", platform: "macos", version: 1), .ping])
        #expect(early.resume(now: now, candidates: { _ in list }).isEmpty, "The hello goes once")
    }

    @Test func unknownClientIsClosedWithoutAByte() {
        var harness = SessionHarness(macID: macID, candidates: [])
        let stranger = UUID()
        harness.feed(CompanionHandshake.random(deviceID: stranger).encoded())
        #expect(harness.written.isEmpty)
        #expect(harness.closed == .unknownClient)
        #expect(harness.refused == stranger, "The owner hears who it was")
        #expect(harness.handshaking == nil)
    }

    @Test func wrongSecretCloses() throws {
        let (harness, _) = try connect(secret: CompanionBytes.random(count: 32),
                                       candidates: [.init(secret: CompanionBytes.random(count: 32), isPending: false)])
        #expect(!harness.session.isEstablished)
        #expect(harness.closed == .decryptFailed)
    }

    @Test func firstFrameMustBeHello() throws {
        let secret = CompanionBytes.random(count: 32)
        var harness = SessionHarness(macID: macID, candidates: [.init(secret: secret, isPending: false)])
        var phone = FakePhone(secret: secret)
        harness.feed(phone.handshake.encoded())
        try phone.receiveServerHandshake(harness.takeWritten(), macID: macID)
        harness.feed(try phone.frame(.ping))
        #expect(harness.closed == .expectedHello)
        #expect(harness.written.isEmpty, "No server hello before the client's")
    }

    @Test func wrongMagicCloses() {
        var harness = SessionHarness(macID: macID, candidates: [.init(secret: Data(count: 32), isPending: false)])
        var bytes = CompanionHandshake.random(deviceID: UUID()).encoded()
        bytes[0] = 0
        harness.feed(bytes)
        #expect(harness.closed == .protocolError("bad handshake"))
        #expect(harness.written.isEmpty)
    }

    @Test func oversizedBluetoothClipIsNotAcked() throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)], transport: .bluetooth)
        _ = harness.takeWritten()
        let big = Data(count: CompanionProtocol.maxClipBluetooth + 1)
        harness.feed(try phone.frame(.clip(CompanionClipHeader(id: "big", kind: .file, mime: "application/octet-stream", name: "b", size: big.count), body: big)),
                     chunk: 4096)
        #expect(harness.clips.isEmpty)
        #expect(harness.written.isEmpty)
        #expect(harness.session.isEstablished)
    }

    @Test func clipWhoseSizeIsWrongIsIgnored() throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)])
        _ = harness.takeWritten()
        harness.feed(try phone.frame(.clip(CompanionClipHeader(id: "x", kind: .text, mime: "text/plain", size: 9), body: Data("hi".utf8))))
        #expect(harness.clips.isEmpty)
        #expect(harness.written.isEmpty)
        #expect(harness.session.isEstablished)
    }

    @Test func failedStoreSendsNoAck() throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)])
        _ = harness.takeWritten()
        harness.storeSucceeds = false
        harness.feed(try phone.frame(.clip(CompanionClipHeader(id: "x", kind: .text, mime: "text/plain", size: 2), body: Data("hi".utf8))))
        #expect(harness.written.isEmpty)
        #expect(harness.session.isEstablished)
    }

    @Test func malformedMessageIsIgnoredButTamperingCloses() throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)])
        _ = try phone.messages(harness.takeWritten())
        harness.feed(try phone.sealer!.seal(Data([0, 0, 0, 2, 0x7B])))
        #expect(harness.session.isEstablished, "A malformed message is ignored")
        harness.feed(try phone.frame(.ping))
        #expect(try phone.messages(harness.takeWritten()) == [.pong])
        var tampered = try phone.frame(.ping)
        tampered[tampered.endIndex - 1] ^= 1
        harness.feed(tampered)
        #expect(harness.closed == .decryptFailed)
    }

    @Test func unpairForgetsAndCloses() throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)])
        harness.feed(try phone.frame(.unpair))
        #expect(harness.unpaired)
        #expect(harness.closed == .peerUnpaired)
    }

    @Test(arguments: [(CompanionTransport.tcp, 15.0), (.bluetooth, 25.0)])
    func pingsWhenIdleAndClosesAfterSilence(transport: CompanionTransport, interval: TimeInterval) throws {
        let secret = CompanionBytes.random(count: 32)
        var (harness, phone) = try connect(secret: secret, candidates: [.init(secret: secret, isPending: false)], transport: transport)
        #expect(try phone.messages(harness.takeWritten()).count == 1, "The Mac's hello")
        let start = harness.now
        harness.now = start + interval - 1
        harness.tick(lastByteAt: start)
        #expect(harness.written.isEmpty, "No ping before \(interval) s")
        harness.now = start + interval
        harness.tick(lastByteAt: start)
        #expect(try phone.messages(harness.takeWritten()) == [.ping])
        harness.now = start + 59
        harness.tick(lastByteAt: start + 1)
        #expect(harness.closed == nil, "Bytes a second later keep it open")
        harness.now = start + 61
        harness.tick(lastByteAt: start + 1)
        #expect(harness.closed == .timeout, "Closed 60 s after the last byte")
    }

    @Test func handshakeMustFinishWithinTheDeadline() {
        let secret = CompanionBytes.random(count: 32)
        var harness = SessionHarness(macID: macID, candidates: [.init(secret: secret, isPending: false)])
        let start = harness.now
        harness.feed(FakePhone(secret: secret).handshake.encoded())
        harness.now = start + 14
        harness.tick(lastByteAt: start + 14)
        #expect(harness.closed == nil)
        harness.now = start + 15
        harness.tick(lastByteAt: start + 15)
        #expect(harness.closed == .handshakeTimeout)
    }

    @Test func oversizedHelloIsRefusedBeforeBuffering() throws {
        let secret = CompanionBytes.random(count: 32)
        var harness = SessionHarness(macID: macID, candidates: [.init(secret: secret, isPending: false)])
        var phone = FakePhone(secret: secret)
        harness.feed(phone.handshake.encoded())
        try phone.receiveServerHandshake(harness.takeWritten(), macID: macID)
        // Only the length arrives: the claim alone is enough to refuse.
        harness.feed(CompanionBytes.bigEndian(UInt32(ServerSession.maxHelloSealedLength + 1)))
        #expect(harness.closed == .helloTooLarge)
    }

    @Test func sendingBeforeEstablishedThrows() {
        var session = ServerSession(localID: macID, localName: "Mac", transport: .tcp, now: Date())
        #expect(throws: ServerSession.SendError.notEstablished) { try session.send(.ping, now: Date()) }
    }
}

/// `transcript` in protocol/test-vectors.json, replayed byte for byte against the server.
@Suite("Shared transcript")
struct TranscriptTests {
    @Test func serverEmitsTheExactBytes() throws {
        let macID = Vectors.uuid("transcript", "macID")
        let clientID = Vectors.uuid("transcript", "clientID")
        var harness = SessionHarness(macID: macID, candidates: [.init(secret: Vectors.secret, isPending: true)],
                                     nonce: Vectors.serverNonce)
        harness.feed(Vectors.hex("transcript", "clientHandshake"))
        #expect(harness.takeWritten() == Vectors.hex("transcript", "serverHandshake"))
        #expect(harness.handshaking == clientID)

        harness.feed(Vectors.hex("transcript", "phoneHelloFrameC2S0"))
        #expect(harness.takeWritten() == Vectors.hex("transcript", "macHelloFrameS2C0"))
        #expect(harness.session.peerID == clientID)
        #expect(harness.session.peerName == "Test phone")
        #expect(harness.established == SecretCandidate(secret: Vectors.secret, isPending: true))

        harness.feed(Vectors.hex("transcript", "phoneTextClipFrameC2S1"))
        #expect(harness.clips == [CompanionClipHeader(id: "00000000-0000-4000-8000-000000000002", kind: .text, mime: "text/plain", size: 10)])
        #expect(harness.takeWritten() == Vectors.hex("transcript", "macAckFrameS2C1"))

        let file = CompanionMessage.clip(CompanionClipHeader(id: "00000000-0000-4000-8000-000000000003", kind: .file,
                                                             mime: "application/pdf", name: "Report Q3.pdf", size: 3),
                                         body: Data([1, 2, 3]))
        #expect(try harness.session.send(file, now: harness.now) == Vectors.hex("transcript", "macFileClipFrameS2C2"))
    }

    @Test func wholeStreamInOneChunk() {
        var harness = SessionHarness(macID: Vectors.uuid("transcript", "macID"),
                                     candidates: [.init(secret: Vectors.secret, isPending: false)], nonce: Vectors.serverNonce)
        let stream = Vectors.hex("transcript", "clientHandshake") + Vectors.hex("transcript", "phoneHelloFrameC2S0")
            + Vectors.hex("transcript", "phoneTextClipFrameC2S1")
        harness.feed(stream, chunk: stream.count)
        #expect(harness.takeWritten() == Vectors.hex("transcript", "serverHandshake") + Vectors.hex("transcript", "macHelloFrameS2C0")
                + Vectors.hex("transcript", "macAckFrameS2C1"))
    }
}
