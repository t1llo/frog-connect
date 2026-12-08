import ConnectCore
import Foundation
import Testing
@testable import ConnectLink

@Suite("Phone link")
@MainActor
struct PhoneLinkTests {
    @Test func pairingStoresThePhoneAndShowsSuccess() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        _ = try await fixture.pairPhone()
        #expect(fixture.link.phones.map(\.name) == ["Test phone"])
        #expect(fixture.link.pairing.state == .paired(phoneName: "Test phone"))
        #expect(fixture.link.pairingURL == nil, "The code is gone once used")
        #expect(fixture.link.status.line == "Test phone · Connected over Wi-Fi")
        #expect(fixture.link.status.menuIcon == .connected)
        #expect(fixture.notifier.paired == ["Test phone"])
        #expect(fixture.clipboard.connectivity == [true])
        #expect(!fixture.link.pairingStore.registry.hasPending)
    }

    @Test func unknownPhoneIsRefusedWithoutACode() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        pipe.feed(CompanionHandshake.random(deviceID: UUID()).encoded())
        try await eventually { pipe.isClosed }
        #expect(pipe.sentCount == 0, "Not even a server handshake")
        #expect(fixture.link.phones.isEmpty)
    }

    @Test func expiredCodePairsNothing() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        fixture.link.beginPairing()
        try await eventually { fixture.link.pairingURL != nil }
        let urlString = try #require(fixture.link.pairingURL)
        let url = try #require(CompanionPairingURL(string: urlString))
        fixture.clock.advance(PairingCodeSession.lifetime)
        fixture.link.tickPairing()
        #expect(fixture.link.pairing.state == .expired)
        #expect(fixture.link.pairingURL == nil)
        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        pipe.feed(CompanionHandshake(deviceID: UUID(), nonce: CompanionBytes.random(count: 32)).encoded())
        try await eventually { pipe.isClosed }
        #expect(pipe.sentCount == 0)
        _ = url
    }

    /// The code's secret, read from the QR text the sheet shows.
    private func shownSecret(_ fixture: LinkFixture) async throws -> Data {
        fixture.link.beginPairing()
        try await eventually { fixture.link.pairingURL != nil }
        let text = try #require(fixture.link.pairingURL)
        return try #require(CompanionPairingURL(string: text)).secret
    }

    @Test func aPairingThatFinishesAfterCancelIsRefused() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let secret = try await shownSecret(fixture)
        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        let phone = TestPhone(MemoryWire(pipe), secret: secret)
        try await phone.handshake()
        fixture.link.endPairing()
        await #expect(throws: TimedOut.self) { try await phone.hello() }
        try await eventually { pipe.isClosed }
        #expect(fixture.link.phones.isEmpty)
        #expect(try fixture.secrets.read(phoneID: phone.id) == nil)
    }

    @Test func aPairingThatFinishesAfterTheCodeExpiredIsRefused() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let secret = try await shownSecret(fixture)
        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        let phone = TestPhone(MemoryWire(pipe), secret: secret)
        try await phone.handshake()
        fixture.clock.advance(PairingCodeSession.lifetime)
        await #expect(throws: TimedOut.self) { try await phone.hello() }
        #expect(fixture.link.phones.isEmpty)
    }

    @Test func oneCodePairsOnePhone() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let secret = try await shownSecret(fixture)
        let firstPipe = MemoryPipe(), secondPipe = MemoryPipe()
        fixture.link.accept(firstPipe)
        fixture.link.accept(secondPipe)
        let first = TestPhone(MemoryWire(firstPipe), secret: secret)
        let second = TestPhone(MemoryWire(secondPipe), secret: secret)
        // Both shook hands while the code was valid.
        try await first.handshake()
        try await second.handshake()
        #expect(try await first.hello(name: "First phone") == .hello(name: "Test Mac", platform: "macos", version: 1))
        await #expect(throws: TimedOut.self) { try await second.hello(name: "Second phone") }
        try await eventually { secondPipe.isClosed }
        #expect(fixture.link.phones.map(\.name) == ["First phone"])
        #expect(!fixture.link.pairingStore.registry.hasPending)
    }

    @Test func receivedTextGoesOnTheClipboardAndIsAcked() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        let body = Data("Fixture from the phone".utf8)
        phone.send(.clip(CompanionClipHeader(id: "clip-1", kind: .text, mime: "text/plain", size: body.count), body: body))
        #expect(try await phone.next() == .ack(id: "clip-1"))
        #expect(fixture.clipboard.texts.map(\.0) == ["Fixture from the phone"])
        #expect(fixture.clipboard.texts.first?.1 == false)
        #expect(fixture.link.recents.items.first?.direction == .received)
        #expect(fixture.link.recents.items.first?.title == "Fixture from the phone")
        #expect(fixture.link.recents.items.first?.statusText == "From Test phone")

        // The same clip again: acked, not stored twice.
        phone.send(.clip(CompanionClipHeader(id: "CLIP-1", kind: .text, mime: "text/plain", size: body.count), body: body))
        #expect(try await phone.next() == .ack(id: "CLIP-1"))
        #expect(fixture.clipboard.texts.count == 1)
    }

    @Test func receivedSecretIsConcealedAndHidden() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        let body = Data("Tr0ub4dor&3".utf8)
        phone.send(.clip(CompanionClipHeader(id: "s", kind: .text, mime: "text/plain", size: body.count), body: body))
        #expect(try await phone.next() == .ack(id: "s"))
        #expect(fixture.clipboard.texts.first?.1 == true, "Marked concealed")
        #expect(fixture.link.recents.items.first?.title == "Hidden text")
    }

    @Test func receivedFileIsSavedAndAnnounced() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        let body = Data([1, 2, 3])
        phone.send(.clip(CompanionClipHeader(id: "file-1", kind: .file, mime: "application/octet-stream", name: "../notes.bin", size: 3), body: body))
        #expect(try await phone.next() == .ack(id: "file-1"))
        let saved = fixture.downloads.appendingPathComponent("-notes.bin")
        #expect(try Data(contentsOf: saved) == body)
        #expect(fixture.link.recents.items.first?.fileURL?.lastPathComponent == "-notes.bin")
        #expect(fixture.notifier.files.map(\.1) == ["Test phone"])
    }

    @Test func withClipboardReceivingOffTextWaitsInRecentAndImagesAreSaved() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        fixture.link.settings.receiveToClipboard = false
        let phone = try await fixture.pairPhone()
        let body = Data("Kept for later".utf8)
        phone.send(.clip(CompanionClipHeader(id: "t", kind: .text, mime: "text/plain", size: body.count), body: body))
        #expect(try await phone.next() == .ack(id: "t"))
        #expect(fixture.clipboard.texts.isEmpty)
        #expect(fixture.link.recents.items.first?.text == "Kept for later")
        #expect(await fixture.link.copyRecent("t"))
        #expect(fixture.clipboard.texts.map(\.0) == ["Kept for later"])

        let png = Data([0x89, 0x50, 0x4E, 0x47])
        phone.send(.clip(CompanionClipHeader(id: "i", kind: .image, mime: "image/png", size: png.count), body: png))
        #expect(try await phone.next() == .ack(id: "i"))
        #expect(fixture.clipboard.images.isEmpty)
        #expect(fixture.link.recents.items.first?.fileURL?.lastPathComponent == "Image from Test phone.png")
    }

    @Test func failedStoreIsNotAckedAndTheRetryIs() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        fixture.clipboard.works = false
        let body = Data("x".utf8)
        let clip = CompanionMessage.clip(CompanionClipHeader(id: "r", kind: .text, mime: "text/plain", size: 1), body: body)
        phone.send(clip)
        try await phone.expectSilence()
        fixture.clipboard.works = true
        phone.send(clip)
        #expect(try await phone.next() == .ack(id: "r"))
    }

    /// The phone on Wi-Fi and Bluetooth at once, sending one clip over Bluetooth and then again over Wi-Fi
    /// while the Mac is still saving the first copy.
    private func sendTwiceWhileSaving(_ fixture: LinkFixture, saveWorks: Bool) async throws -> (wifi: TestPhone, ble: TestPhone, clip: CompanionMessage) {
        let wifi = try await fixture.pairPhone()
        let pipe = MemoryPipe(transport: .bluetooth)
        fixture.link.accept(pipe)
        let ble = TestPhone(MemoryWire(pipe), id: wifi.id, secret: wifi.secret)
        try await ble.connect()
        #expect(!wifi.wire.isClosed, "Both links stay up")
        let body = Data("Handed over".utf8)
        let clip = CompanionMessage.clip(CompanionClipHeader(id: "handover-1", kind: .text, mime: "text/plain", size: body.count), body: body)
        fixture.clipboard.holding = true
        fixture.clipboard.works = saveWorks
        ble.send(clip)
        try await eventually { fixture.clipboard.heldCount == 1 }
        wifi.send(clip)
        try await wifi.expectSilence()
        fixture.clipboard.releaseHeld()
        return (wifi, ble, clip)
    }

    @Test func aCopyArrivingWhileTheFirstIsSavedIsAckedOnlyOnceThatWorked() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let (wifi, ble, _) = try await sendTwiceWhileSaving(fixture, saveWorks: true)
        #expect(try await ble.next() == .ack(id: "handover-1"))
        #expect(try await wifi.next() == .ack(id: "handover-1"))
        #expect(fixture.clipboard.texts.map(\.0) == ["Handed over"], "Stored once")
    }

    @Test func aCopyArrivingWhileTheFirstSaveFailsIsNotAcked() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let (wifi, ble, clip) = try await sendTwiceWhileSaving(fixture, saveWorks: false)
        try await ble.expectSilence()
        try await wifi.expectSilence()
        // The phone still has it, so it sends it again later; then it is stored.
        fixture.clipboard.works = true
        wifi.send(clip)
        #expect(try await wifi.next() == .ack(id: "handover-1"))
        #expect(fixture.clipboard.texts.map(\.0) == ["Handed over"])
    }

    @Test func copiesGoToTheConnectedPhoneUntilAcked() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        fixture.link.clipboardDidCopy(.text("Fixture copy"))
        guard case let .clip(header, body) = try await phone.next() else { Issue.record("Expected a clip"); return }
        #expect(String(data: body, encoding: .utf8) == "Fixture copy")
        #expect(header.kind == .text)
        #expect(fixture.link.recents.items.first?.status == .sending)
        #expect(fixture.link.recents.items.first?.statusText == "Sending to Test phone")
        phone.send(.ack(id: header.id))
        try await eventually { fixture.link.recents.items.first?.status == .delivered }

        fixture.link.settings.autoSend = false
        fixture.link.clipboardDidCopy(.text("Not sent"))
        try await phone.expectSilence()
    }

    @Test func manualSendsSayWhatHappened() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        #expect(await fixture.link.send(.secret) == .refusedSecret)
        #expect(await fixture.link.send(.empty) == .nothingToSend)
        let phone = try await fixture.pairPhone()
        #expect(await fixture.link.send(.copy(.text("Fixture note"))) == .sent(to: "Test phone"))
        guard case .clip = try await phone.next() else { Issue.record("Expected a clip"); return }

        try FileManager.default.createDirectory(at: fixture.folder, withIntermediateDirectories: true)
        let file = fixture.folder.appendingPathComponent("slides.pdf")
        try Data([7, 7]).write(to: file)
        #expect(await fixture.link.sendFiles([file, fixture.folder]) == .sendingFiles(count: 1, to: "Test phone"))
        guard case let .clip(header, body) = try await phone.next() else { Issue.record("Expected the file"); return }
        #expect(header.name == "slides.pdf")
        #expect(header.mime == "application/pdf")
        #expect(body == Data([7, 7]))
        #expect(await fixture.link.sendFiles([fixture.folder]) == .noUsableFiles)
    }

    @Test func nothingIsQueuedForAnOfflinePhone() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        (phone.wire as? MemoryWire)?.pipe.close()
        try await eventually { fixture.link.state(of: phone.id) == .offline }
        #expect(await fixture.link.send(.copy(.text("Nobody home"))) == .noPhoneConnected)
        #expect(fixture.link.recents.items.first?.status == .notDelivered)
        #expect(fixture.link.recents.items.first?.statusText == "Not sent: no phone connected")
        let back = try await fixture.reconnect(phone)
        try await back.expectSilence()
    }

    @Test func unacknowledgedClipIsSentAgainOnReconnect() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        fixture.link.clipboardDidCopy(.text("Fixture again"))
        guard case .clip = try await phone.next() else { Issue.record("Expected a clip"); return }
        (phone.wire as? MemoryWire)?.pipe.close()
        try await eventually { fixture.link.state(of: phone.id) == .offline }

        let again = try await fixture.reconnect(phone)
        guard case let .clip(_, body) = try await again.next() else { Issue.record("Expected the clip again"); return }
        #expect(String(data: body, encoding: .utf8) == "Fixture again")
    }

    @Test func largeClipWaitsForWiFiThenGoesOverTCP() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone(transport: .bluetooth)
        #expect(fixture.link.status.line == "Test phone · Connected over Bluetooth")
        let big = Data(count: CompanionProtocol.maxClipBluetooth + 1)
        fixture.link.clipboardDidCopy(.image(big))
        try await phone.expectSilence()
        #expect(fixture.link.recents.items.first?.status == .waitingForWiFi)

        let wifi = try await fixture.reconnect(phone, transport: .tcp)
        guard case let .clip(header, body) = try await wifi.next() else { Issue.record("Expected the image over TCP"); return }
        #expect(body.count == big.count)
        #expect(header.kind == .image)
        #expect(fixture.link.recents.items.first?.status == .sending)
        #expect(fixture.link.state(of: phone.id) == .wifi, "Wi-Fi wins over Bluetooth")
    }

    @Test func unpairTellsThePhoneAndForgetsIt() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        await fixture.link.unpair(phone.id)
        #expect(try await phone.next() == .unpair)
        #expect(fixture.link.phones.isEmpty)
        #expect(try fixture.secrets.read(phoneID: phone.id) == nil)
        try await eventually { phone.wire.isClosed }
    }

    @Test func phoneUnpairingMakesTheMacForgetIt() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        phone.send(.unpair)
        try await eventually { fixture.link.phones.isEmpty }
        #expect(fixture.notifier.unpaired == ["Test phone"])
        #expect(fixture.link.status.line == "No phone paired")
    }

    @Test func newerSessionOnTheSameTransportReplacesTheOlder() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        let newer = try await fixture.reconnect(phone)
        try await eventually { phone.wire.isClosed }
        #expect(!newer.wire.isClosed)
        #expect(fixture.link.state(of: phone.id) == .wifi)
    }

    @Test func helloRenamesThePhone() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        let renamed = TestPhone(MemoryWire(pipe), id: phone.id, secret: phone.secret)
        try await renamed.connect(name: "Renamed phone")
        try await eventually { fixture.link.phones.first?.name == "Renamed phone" }
    }

    @Test func tooManyWaitingConnectionsAreRefused() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let pipes = (0..<PhoneLink.maxPendingConnections).map { _ in MemoryPipe() }
        for pipe in pipes { fixture.link.accept(pipe) }
        let extra = MemoryPipe()
        fixture.link.accept(extra)
        #expect(extra.isClosed)
        #expect(!pipes.contains { $0.isClosed })
    }

    @Test func loadingKnowsThePhonesBeforeAnyConnection() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        let macID = fixture.link.macID
        // A second link over the same file and Keychain: the app after a relaunch.
        let store = PairingStore(fileURL: fixture.folder.appendingPathComponent(PairingStore.fileName), secrets: fixture.secrets,
                                 registry: PairingRegistry())
        let relaunched = PhoneLink(environment: .test, pairingStore: store, files: FolderFileStore(folder: fixture.downloads),
                                   macName: "Test Mac", timers: false)
        await relaunched.load()
        #expect(relaunched.macID == macID)
        #expect(relaunched.phones.map(\.id) == [phone.id])
        let pipe = MemoryPipe()
        relaunched.accept(pipe)
        try await TestPhone(MemoryWire(pipe), id: phone.id, secret: phone.secret).connect(expectMacID: macID)
        try await eventually { relaunched.state(of: phone.id) == .wifi }
    }

    /// The app after a relaunch over the same file and Keychain, with the fixture's clock.
    private func relaunch(_ fixture: LinkFixture) async -> PhoneLink {
        let store = PairingStore(fileURL: fixture.folder.appendingPathComponent(PairingStore.fileName), secrets: fixture.secrets,
                                 registry: PairingRegistry())
        let clock = fixture.clock
        let link = PhoneLink(environment: .test, pairingStore: store, files: FolderFileStore(folder: fixture.downloads),
                             macName: "Test Mac", now: { clock.now }, timers: false)
        await link.load()
        return link
    }

    /// A known phone's handshake that the link turns away without a byte.
    private func expectRefused(_ link: PhoneLink, phoneID: UUID) async throws {
        let pipe = MemoryPipe()
        link.accept(pipe)
        pipe.feed(CompanionHandshake.random(deviceID: phoneID).encoded())
        try await eventually { pipe.isClosed }
        #expect(pipe.sentCount == 0)
    }

    @Test func aKeyTheKeychainRefusedAtLaunchIsReadAgainWhenThePhoneComesBack() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        // Relaunched, and the Keychain refuses the first read (Deny at its prompt).
        fixture.secrets.fail(reads: 1, with: .denied)
        let relaunched = await relaunch(fixture)
        #expect(relaunched.phones.map(\.id) == [phone.id], "Still listed as paired")
        #expect(relaunched.keyProblems == [phone.id: .unreadable(.denied)])
        #expect(relaunched.attention != nil, "Not a silent offline")

        // The phone's next try is turned away, and its key is read again meanwhile ...
        try await expectRefused(relaunched, phoneID: phone.id)
        try await eventually { relaunched.keyProblems.isEmpty }
        #expect(relaunched.attention == nil)
        // ... so the try after that connects.
        let pipe = MemoryPipe()
        relaunched.accept(pipe)
        try await TestPhone(MemoryWire(pipe), id: phone.id, secret: phone.secret).connect()
        try await eventually { relaunched.state(of: phone.id) == .wifi }
    }

    @Test func refusedKeyReadsBackOffAndTryAgainReadsAtOnce() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let phone = try await fixture.pairPhone()
        fixture.secrets.fail(reads: 2, with: .denied)
        let relaunched = await relaunch(fixture)
        let reads = fixture.secrets.readCount

        try await expectRefused(relaunched, phoneID: phone.id)
        try await eventually { fixture.secrets.readCount == reads + 1 }
        #expect(relaunched.keyProblems == [phone.id: .unreadable(.denied)], "Denied again")

        // Retrying right away would bring the Keychain prompt back on every try of the phone.
        try await expectRefused(relaunched, phoneID: phone.id)
        try await Task.sleep(for: .milliseconds(50))
        #expect(fixture.secrets.readCount == reads + 1)

        fixture.clock.advance(RetryBackoff.first)
        try await expectRefused(relaunched, phoneID: phone.id)
        try await eventually { relaunched.keyProblems.isEmpty }

        // Try Again in the window does not wait.
        fixture.secrets.fail(reads: 1, with: .locked)
        let again = await relaunch(fixture)
        #expect(again.keyProblems == [phone.id: .unreadable(.locked)])
        await again.retryKeys()
        #expect(again.keyProblems.isEmpty)
    }

    @Test func movingFromFrogKeepsThePhoneWithoutANewCode() async throws {
        let fixture = LinkFixture()
        await fixture.load()
        let frogMacID = UUID(uuidString: "00000000-0000-4000-8000-000000000002")!
        let phoneID = UUID(uuidString: "00000000-0000-4000-8000-0000000000b1")!
        let secret = Data(repeating: 9, count: CompanionProtocol.secretLength)
        let legacy = LegacyFrogPairings(macID: frogMacID, phones: [PairedPhone(id: phoneID, name: "Test phone", pairedAt: fixture.clock.now)])
        try await fixture.link.adopt(legacy, secrets: [phoneID: secret])
        #expect(fixture.link.macID == frogMacID)
        #expect(fixture.link.phones.map(\.id) == [phoneID])
        #expect(try fixture.secrets.read(phoneID: phoneID) == secret)

        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        try await TestPhone(MemoryWire(pipe), id: phoneID, secret: secret).connect(expectMacID: frogMacID)
        try await eventually { fixture.link.state(of: phoneID) == .wifi }

        await #expect(throws: PairingStore.AdoptError.alreadyPaired) { try await fixture.link.adopt(legacy, secrets: [phoneID: secret]) }
    }

    @Test func demoAcceptsNothing() {
        let fixture = LinkFixture(environment: .demo)
        let pipe = MemoryPipe()
        fixture.link.accept(pipe)
        #expect(pipe.isClosed)
    }
}
