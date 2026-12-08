import Foundation
import Observation

/// The settings people choose, kept in user defaults. The demo uses its own suite, so it never changes them.
@Observable
final class Preferences {
    enum LegacyImport: String {
        case notOffered, done, dismissed
    }

    private enum Key {
        static let autoSend = "AutoSend"
        static let receiveToClipboard = "ReceiveToClipboard"
        static let notifyOnFile = "NotifyOnFile"
        static let saveFolderBookmark = "SaveFolderBookmark"
        static let legacyImport = "LegacyImport"
        static let askedForPasteboard = "AskedForPasteboard"
    }

    @ObservationIgnored private let defaults: UserDefaults

    /// Sends each new copy of text or an image to connected phones.
    var autoSend: Bool { didSet { defaults.set(autoSend, forKey: Key.autoSend) } }
    /// Puts copies from the phone on the clipboard; when off they wait in Recent.
    var receiveToClipboard: Bool { didSet { defaults.set(receiveToClipboard, forKey: Key.receiveToClipboard) } }
    var notifyOnFile: Bool { didSet { defaults.set(notifyOnFile, forKey: Key.notifyOnFile) } }
    /// A security-scoped bookmark to the chosen folder; nil means Downloads.
    var saveFolderBookmark: Data? { didSet { defaults.set(saveFolderBookmark, forKey: Key.saveFolderBookmark) } }
    var legacyImport: LegacyImport { didSet { defaults.set(legacyImport.rawValue, forKey: Key.legacyImport) } }
    /// macOS asked once whether Frog Connect may read the clipboard; it is not asked again on its own.
    var askedForPasteboard: Bool { didSet { defaults.set(askedForPasteboard, forKey: Key.askedForPasteboard) } }

    init(defaults: UserDefaults) {
        self.defaults = defaults
        defaults.register(defaults: [Key.autoSend: true, Key.receiveToClipboard: true, Key.notifyOnFile: true])
        autoSend = defaults.bool(forKey: Key.autoSend)
        receiveToClipboard = defaults.bool(forKey: Key.receiveToClipboard)
        notifyOnFile = defaults.bool(forKey: Key.notifyOnFile)
        saveFolderBookmark = defaults.data(forKey: Key.saveFolderBookmark)
        legacyImport = LegacyImport(rawValue: defaults.string(forKey: Key.legacyImport) ?? "") ?? .notOffered
        askedForPasteboard = defaults.bool(forKey: Key.askedForPasteboard)
    }
}

/// Where Frog Connect keeps its files: Application Support inside its container.
enum AppPaths {
    static var support: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("Frog Connect", isDirectory: true)
    }

    static var bundleID: String { Bundle.main.bundleIdentifier ?? "xyz.beffa.frog.connect" }

    /// The project's home, for Settings → About.
    static let repository = URL(string: "https://github.com/t1llo/frog-connect")!
    static var protocolSpec: URL { repository.appending(path: "blob/main/protocol/README.md") }

    static var version: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "1.0"
        let build = info?["CFBundleVersion"] as? String ?? "1"
        return "\(short) (\(build))"
    }
}
