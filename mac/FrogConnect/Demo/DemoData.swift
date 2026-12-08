#if DEBUG
import ConnectCore
@_spi(Demo) import ConnectLink
import Foundation

/// Made-up states for screenshots and design checks: `-FrogConnectDemo <scenario>`. Debug builds only.
/// Nothing listens, nothing is stored, and every name and address is fake (192.0.2.0/24 is for documentation).
enum DemoScenario: String, CaseIterable {
    case connected, bluetooth, waiting, empty, pairing, paired, attention
}

nonisolated enum DemoData {
    static let macID = UUID(uuidString: "00000000-0000-4000-8000-000000000001")!
    static let phoneID = UUID(uuidString: "00000000-0000-4000-8000-0000000000a1")!
    static let phoneName = "My Phone"
    static let macName = "Demo Mac"

    /// Today at 9:41, the time the demo stands still at.
    static let now: Date = at(9, 41)

    static func at(_ hour: Int, _ minute: Int) -> Date {
        Calendar.current.date(bySettingHour: hour, minute: minute, second: 0, of: Date()) ?? Date()
    }

    static var pairingURL: String {
        CompanionPairingURL(macID: macID, macName: macName, secret: Data(count: CompanionProtocol.secretLength),
                            port: CompanionProtocol.defaultTCPPort, hosts: ["192.0.2.10"]).string
    }

    static var phone: PairedPhone {
        PairedPhone(id: phoneID, name: phoneName, pairedAt: Calendar.current.date(byAdding: .day, value: -3, to: now) ?? now)
    }

    @MainActor
    static func makeLink(files: any ReceivedFileStore) -> PhoneLink {
        let store = PairingStore(fileURL: FileManager.default.temporaryDirectory.appendingPathComponent("frog-connect-demo/pairings.json"),
                                 secrets: InMemorySecretStore(), registry: PairingRegistry())
        return PhoneLink(environment: .demo, pairingStore: store, files: files, macName: macName, now: { DemoData.now }, timers: false)
    }

    static func recents(for scenario: DemoScenario) -> [RecentItem] {
        let downloads = SaveFolderStore.Folder.downloads.url
        var items = [
            RecentItem(id: "d1", direction: .received, kind: .text, title: "Dinner at 7:30?", peerName: phoneName, date: at(9, 41),
                       status: .received, size: 15),
            RecentItem(id: "d2", direction: .sent, kind: .image, title: "Image", peerName: phoneName, date: at(9, 38),
                       status: .delivered, size: 482_000),
            RecentItem(id: "d3", direction: .received, kind: .file, title: "boarding-pass.pdf", peerName: phoneName, date: at(9, 30),
                       status: .received, fileURL: downloads.appendingPathComponent("boarding-pass.pdf"), size: 210_000),
            RecentItem(id: "d4", direction: .sent, kind: .text, title: "https://example.com/notes", peerName: phoneName, date: at(9, 12),
                       status: .delivered, size: 25),
            RecentItem(id: "d5", direction: .sent, kind: .file, title: "Slides.key", peerName: phoneName, date: at(9, 5),
                       status: .delivered, size: 24_000_000),
            RecentItem(id: "d6", direction: .received, kind: .text, title: RecentItem.hiddenTitle, peerName: phoneName, date: at(8, 55),
                       status: .received, size: 12, isHidden: true),
        ]
        if scenario == .bluetooth {
            items.insert(RecentItem(id: "d0", direction: .sent, kind: .file, title: "Slides.key", peerName: phoneName, date: at(9, 41),
                                    status: .waitingForWiFi, size: 24_000_000), at: 0)
            items.removeAll { $0.id == "d5" }
        }
        return items
    }

    @MainActor
    static func apply(_ scenario: DemoScenario, to model: AppModel) {
        var pairing = PairingCodeSession()
        var phones = [phone]
        var states: [UUID: PhoneConnectionState] = [phoneID: .wifi]
        var recents = recents(for: scenario)
        var conflict: ConflictRules.Conflict?
        var url: String?
        switch scenario {
        case .connected:
            break
        case .bluetooth:
            states = [phoneID: .bluetooth]
        case .waiting:
            states = [:]
        case .empty:
            phones = []
            states = [:]
            recents = []
            model.legacy = LegacyFrogPairings(macID: UUID(uuidString: "00000000-0000-4000-8000-000000000002")!, phones: [phone])
        case .pairing:
            phones = []
            states = [:]
            recents = []
            // 19 seconds in: the countdown reads 9:41.
            pairing.begin(secret: Data(count: CompanionProtocol.secretLength), now: now.addingTimeInterval(-19))
            url = pairingURL
            model.showsPairingSheet = true
        case .paired:
            pairing.begin(secret: Data(count: CompanionProtocol.secretLength), now: now)
            pairing.didPair(phoneName: phoneName)
            recents = []
            model.showsPairingSheet = true
        case .attention:
            conflict = .frogPhoneIsOn
            states = [:]
        }
        // The login switch shows on, and does nothing in the demo.
        model.login = LoginItem.Snapshot(enabled: true)
        model.link.showDemo(macID: macID, macName: macName, phones: phones, states: states, recents: recents, pairing: pairing,
                            pairingURL: url, bluetooth: .on, conflict: conflict)
    }
}
#endif
