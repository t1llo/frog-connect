import Foundation
import Testing
@testable import ConnectCore

@Suite("Clipboard rules")
struct ClipboardRulesTests {
    @Test func markedCopiesAndFinderFilesStay() {
        for mark in ClipboardRules.localOnlyMarks {
            #expect(ClipboardRules.staysOnMac(types: [ClipboardRules.textType, mark]))
        }
        #expect(ClipboardRules.staysOnMac(types: [ClipboardRules.fileURLType, ClipboardRules.textType]))
        #expect(!ClipboardRules.staysOnMac(types: [ClipboardRules.textType]))
    }

    @Test func whicheverTheAppListedFirst() {
        #expect(ClipboardRules.preferredContent(types: [ClipboardRules.tiffType, ClipboardRules.textType]) == .image)
        #expect(ClipboardRules.preferredContent(types: [ClipboardRules.textType, ClipboardRules.pngType]) == .text)
        #expect(ClipboardRules.preferredContent(types: [ClipboardRules.pngType]) == .image)
        #expect(ClipboardRules.preferredContent(types: ["public.rtf", ClipboardRules.textType]) == .text)
        #expect(ClipboardRules.preferredContent(types: ["public.rtf"]) == .none)
    }

    @Test func textLimits() {
        #expect(ClipboardRules.acceptsText("Dinner at 7:30?"))
        #expect(!ClipboardRules.acceptsText(""))
        #expect(!ClipboardRules.acceptsText("Tr0ub4dor&3"), "A password stays")
        #expect(!ClipboardRules.acceptsImage(Data()))
        #expect(ClipboardRules.acceptsImage(Data([1])))
    }

    @Test func outcomeMessages() {
        #expect(ClipboardRules.Outcome.sent(to: "Pixel 9").message == "Sent to Pixel 9")
        #expect(ClipboardRules.Outcome.sendingFiles(count: 3, to: "Pixel 9").message == "Sending 3 files to Pixel 9")
        #expect(ClipboardRules.Outcome.sendingFiles(count: 1, to: "Pixel 9").message == "Sending 1 file to Pixel 9")
        #expect(ClipboardRules.Outcome.refusedSecret.message == "Frog Connect doesn't send passwords or keys")
        #expect(ClipboardRules.Outcome.nothingToSend.message == "Nothing on the clipboard to send")
        #expect(ClipboardRules.Outcome.noPhoneConnected.message == "No phone is connected")
        #expect(!ClipboardRules.Outcome.noPhoneConnected.succeeded)
    }
}

@Suite("Link status")
struct LinkStatusTests {
    @Test func linesAndIcons() {
        #expect(LinkStatus(phones: []).line == "No phone paired")
        #expect(LinkStatus(phones: []).menuIcon == .noPhone)
        #expect(LinkStatus(phones: [], pairing: true).menuIcon == .connecting)
        #expect(LinkStatus(phones: [], pairing: true).accessibilityLabel == "Frog Connect: pairing")

        let wifi = LinkStatus(phones: [.init(name: "Pixel 9", state: .wifi)])
        #expect(wifi.line == "Pixel 9 · Connected over Wi-Fi")
        #expect(wifi.menuIcon == .connected)
        #expect(wifi.accessibilityLabel == "Frog Connect: Pixel 9 connected over wi-fi")

        let waiting = LinkStatus(phones: [.init(name: "Pixel 9", state: .offline)])
        #expect(waiting.line == "Waiting for Pixel 9")
        #expect(waiting.menuIcon == .connecting)
        #expect(waiting.accessibilityLabel == "Frog Connect: waiting for Pixel 9")

        let connecting = LinkStatus(phones: [.init(name: "Pixel 9", state: .connecting)])
        #expect(connecting.line == "Pixel 9 · Connecting…")

        let two = LinkStatus(phones: [.init(name: "A", state: .wifi), .init(name: "B", state: .bluetooth)])
        #expect(two.line == "2 phones connected")
        #expect(two.overall == .wifi)
        #expect(LinkStatus(phones: [.init(name: "A", state: .offline), .init(name: "B", state: .offline)]).line == "No phone connected")

        let attention = LinkStatus(phones: [.init(name: "Pixel 9", state: .wifi)], attention: "Phone in Frog is also on")
        #expect(attention.menuIcon == .attention)
        #expect(attention.accessibilityLabel == "Frog Connect needs attention: Phone in Frog is also on")
    }

    @Test func symbolsWithFallback() {
        #expect(MenuIconState.noPhone.symbolNames == ["iphone.slash"])
        #expect(MenuIconState.connected.symbolNames == ["iphone.radiowaves.left.and.right"])
        #expect(MenuIconState.attention.symbolNames.last == "exclamationmark.triangle")
    }
}

@Suite("Interface addresses")
struct InterfaceAddressTests {
    @Test func filterAndOrder() {
        let list: [InterfaceAddresses.Interface] = [
            .init(name: "utun3", address: "198.51.100.9"),
            .init(name: "bridge0", address: "192.0.2.20"),
            .init(name: "lo0", address: "127.0.0.1", isLoopback: true),
            .init(name: "en1", address: "192.0.2.11"),
            .init(name: "en0", address: "192.0.2.10"),
            .init(name: "en5", address: "169.254.1.2"),
            .init(name: "awdl0", address: "198.51.100.1"),
            .init(name: "llw0", address: "198.51.100.2"),
            .init(name: "en2", address: "192.0.2.10"),
            .init(name: "en3", address: "203.0.113.5", isRunning: false),
        ]
        #expect(InterfaceAddresses.filter(list) == ["192.0.2.10", "192.0.2.11", "192.0.2.20"])
    }

    @Test func currentNeverListsLoopback() {
        #expect(!InterfaceAddresses.current().contains("127.0.0.1"))
    }
}

@Suite("Moving from Frog")
struct LegacyFrogPairingsTests {
    /// The format of Frog's phone.json, with made-up IDs.
    static let fixture = """
    {
      "macID" : "00000000-0000-4000-8000-000000000001",
      "phones" : [
        {
          "id" : "00000000-0000-4000-8000-0000000000a1",
          "name" : "Pixel 9",
          "pairedAt" : "2026-05-01T09:41:00Z"
        }
      ]
    }
    """

    @Test func decodesFrogsFile() throws {
        let legacy = try LegacyFrogPairings.decode(Data(Self.fixture.utf8))
        #expect(legacy.macID.companionString == "00000000-0000-4000-8000-000000000001")
        #expect(legacy.phones.map(\.name) == ["Pixel 9"])
        #expect(legacy.phones.first?.pairedAt == Date(timeIntervalSince1970: 1_777_628_460))
    }

    @Test func rejectsMalformedAndOversized() {
        #expect(throws: LegacyFrogPairings.DecodeError.malformed) { try LegacyFrogPairings.decode(Data("{}".utf8)) }
        #expect(throws: LegacyFrogPairings.DecodeError.tooLarge) { try LegacyFrogPairings.decode(Data(count: 2_000_000)) }
    }

    @Test func readsFromAHomeFolder() throws {
        let home = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: home) }
        #expect(LegacyFrogPairings.read(home: home) == nil)
        let file = home.appendingPathComponent(LegacyFrogPairings.relativePath)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(Self.fixture.utf8).write(to: file)
        #expect(LegacyFrogPairings.read(home: home)?.phones.count == 1)
    }
}

@Suite("Conflicts")
struct ConflictRulesTests {
    let own = UUID()
    let legacy = UUID()

    @Test func frogPhoneOnBesideUs() {
        let frog = DiscoveredServer(name: "Demo Mac (2)", txtID: legacy.companionString)
        #expect(ConflictRules.detect(frogRunning: true, portTaken: false, servers: [frog], ownName: "Demo Mac", ownID: own,
                                     legacyMacID: legacy, computerName: "Demo Mac") == .frogPhoneIsOn)
        #expect(ConflictRules.detect(frogRunning: false, portTaken: false, servers: [frog], ownName: "Demo Mac", ownID: own,
                                     legacyMacID: legacy, computerName: "Demo Mac") == nil, "Frog not running: nothing to say")
        #expect(ConflictRules.detect(frogRunning: true, portTaken: true, servers: [], ownName: nil, ownID: own,
                                     legacyMacID: nil, computerName: "Demo Mac") == .frogPhoneIsOn)
        let sameName = DiscoveredServer(name: "Demo Mac (2)", txtID: UUID().companionString)
        #expect(ConflictRules.detect(frogRunning: true, portTaken: false, servers: [sameName], ownName: "Demo Mac", ownID: own,
                                     legacyMacID: nil, computerName: "Demo Mac") == .frogPhoneIsOn)
    }

    @Test func otherMacsAndOurselvesAreFine() {
        let ours = DiscoveredServer(name: "Demo Mac", txtID: own.companionString)
        let elsewhere = DiscoveredServer(name: "Other Mac", txtID: UUID().companionString)
        #expect(ConflictRules.detect(frogRunning: true, portTaken: false, servers: [ours, elsewhere], ownName: "Demo Mac", ownID: own,
                                     legacyMacID: legacy, computerName: "Demo Mac") == nil)
    }

    @Test func sameIdentityElsewhere() {
        let twin = DiscoveredServer(name: "Demo Mac (2)", txtID: own.companionString.uppercased())
        #expect(ConflictRules.detect(frogRunning: false, portTaken: false, servers: [twin], ownName: "Demo Mac", ownID: own,
                                     legacyMacID: nil, computerName: "Demo Mac") == .sameIdentity)
    }

    @Test func computerNameSuffixes() {
        #expect(ConflictRules.isComputerName("Demo Mac (12)", "Demo Mac"))
        #expect(!ConflictRules.isComputerName("Demo Mac (x)", "Demo Mac"))
        #expect(!ConflictRules.isComputerName("Demo Macintosh", "Demo Mac"))
    }
}
