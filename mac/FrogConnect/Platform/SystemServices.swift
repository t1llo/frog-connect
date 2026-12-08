import AppKit
import ConnectCore
import ConnectLink
import os
import ServiceManagement

/// Open at login, through the main app's own login item. ServiceManagement can take a while to answer, so
/// every call runs off the main thread.
nonisolated enum LoginItem {
    nonisolated struct Snapshot: Sendable, Equatable {
        var enabled = false
        /// What the person must do, or why it failed; nil when nothing needs saying.
        var note: String?
        var needsApproval = false
    }

    @concurrent
    static func status() async -> Snapshot {
        snapshot(for: SMAppService.mainApp.status)
    }

    @concurrent
    static func setEnabled(_ enabled: Bool) async throws -> Snapshot {
        let service = SMAppService.mainApp
        if enabled {
            if service.status != .enabled { try service.register() }
        } else if service.status != .notRegistered {
            try await service.unregister()
        }
        return snapshot(for: service.status)
    }

    static func snapshot(for status: SMAppService.Status) -> Snapshot {
        switch status {
        case .enabled:
            return Snapshot(enabled: true)
        case .requiresApproval:
            // Still registered: turning the switch off unregisters it.
            return Snapshot(enabled: true, note: String(localized: "Allow Frog Connect in System Settings → General → Login Items."),
                            needsApproval: true)
        case .notFound:
            return Snapshot(note: String(localized: "Move Frog Connect to Applications to open it at login."))
        case .notRegistered:
            return Snapshot()
        @unknown default:
            return Snapshot()
        }
    }

    static func openSystemSettings() { SMAppService.openSystemSettingsLoginItems() }
}

/// Where received files go: Downloads, or a folder chosen in Settings and remembered with a security-scoped
/// bookmark. Saving runs off the main thread; a 200 MB file takes a moment to write.
nonisolated final class SaveFolderStore: ReceivedFileStore, Sendable {
    nonisolated struct Folder: Sendable, Equatable {
        var url: URL
        /// A chosen folder, reached through its security scope.
        var scoped: Bool

        static var downloads: Folder {
            let url = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
                ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
            // Inside the sandbox this is a link to the real Downloads folder; Finder should show the real one.
            return Folder(url: url.resolvingSymlinksInPath(), scoped: false)
        }
    }

    private let folder: OSAllocatedUnfairLock<Folder>

    init(_ folder: Folder) { self.folder = OSAllocatedUnfairLock(initialState: folder) }

    var current: Folder { folder.withLock { $0 } }

    func use(_ newFolder: Folder) { folder.withLock { $0 = newFolder } }

    @concurrent
    func save(_ data: Data, suggestedName: String?) async throws -> URL {
        let folder = current
        let scoped = folder.scoped && folder.url.startAccessingSecurityScopedResource()
        defer { if scoped { folder.url.stopAccessingSecurityScopedResource() } }
        return try FileSaver.save(data, suggestedName: suggestedName, in: folder.url)
    }

    static func bookmark(for url: URL) throws -> Data {
        try url.bookmarkData(options: [.withSecurityScope], includingResourceValuesForKeys: nil, relativeTo: nil)
    }

    /// The saved folder, or Downloads with a note when the bookmark no longer resolves.
    static func resolve(bookmark: Data?) -> (folder: Folder, note: String?, refreshedBookmark: Data?) {
        guard let bookmark else { return (.downloads, nil, nil) }
        var stale = false
        guard let url = try? URL(resolvingBookmarkData: bookmark, options: [.withSecurityScope], relativeTo: nil, bookmarkDataIsStale: &stale) else {
            return (.downloads, String(localized: "The folder you chose can't be found. Files go to Downloads."), nil)
        }
        var refreshed: Data?
        if stale, url.startAccessingSecurityScopedResource() {
            refreshed = try? Self.bookmark(for: url)
            url.stopAccessingSecurityScopedResource()
        }
        return (Folder(url: url, scoped: true), nil, refreshed)
    }
}

/// Reads the Frog app's phone pairings for Move from Frog. Never writes or deletes anything of Frog's.
nonisolated enum LegacyImporter {
    /// The real home folder: inside the sandbox, the usual APIs return the container.
    static var realHome: URL {
        if let entry = getpwuid(getuid()), let dir = entry.pointee.pw_dir {
            return URL(fileURLWithPath: String(cString: dir), isDirectory: true)
        }
        return FileManager.default.homeDirectoryForCurrentUser
    }

    @concurrent
    static func find() async -> LegacyFrogPairings? {
        LegacyFrogPairings.read(home: realHome)
    }

    /// The pairing keys from Frog's Keychain items. macOS asks the person to allow this.
    @concurrent
    static func readSecrets(for legacy: LegacyFrogPairings) async throws -> [UUID: Data] {
        let keychain = KeychainSecretStore(service: LegacyFrogPairings.keychainService)
        var secrets: [UUID: Data] = [:]
        for phone in legacy.phones {
            if let secret = try keychain.read(phoneID: phone.id) { secrets[phone.id] = secret }
        }
        return secrets
    }

    static func message(for error: any Error) -> String {
        if let error = error as? KeychainError, error == .cancelled || error == .denied {
            return String(localized: "Frog Connect wasn't allowed to use Frog's pairing key. Try again and click Allow, or pair with a new code.")
        }
        if let error = error as? PairingStore.AdoptError, error == .nothingToAdopt {
            return String(localized: "Frog's pairing key couldn't be read. Pair with a new code instead.")
        }
        return error.localizedDescription
    }
}

/// Tells whether the Frog app is running; its Phone feature would answer the same phone.
final class FrogAppWatcher {
    private var tokens: [any NSObjectProtocol] = []

    init(onChange: @escaping @MainActor (Bool) -> Void) {
        let center = NSWorkspace.shared.notificationCenter
        let refresh: @MainActor @Sendable () -> Void = { onChange(!NSRunningApplication.runningApplications(withBundleIdentifier: LegacyFrogPairings.bundleID).isEmpty) }
        for name in [NSWorkspace.didLaunchApplicationNotification, NSWorkspace.didTerminateApplicationNotification] {
            tokens.append(center.addObserver(forName: name, object: nil, queue: .main) { note in
                let bundleID = (note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication)?.bundleIdentifier
                guard bundleID == LegacyFrogPairings.bundleID else { return }
                MainActor.assumeIsolated { refresh() }
            })
        }
        refresh()
    }

    isolated deinit {
        for token in tokens { NSWorkspace.shared.notificationCenter.removeObserver(token) }
    }
}

/// Deep links into System Settings for the notes that ask for a permission.
enum SystemSettingsPane {
    case localNetwork, bluetooth, bluetoothPrivacy, notifications, pasteboard

    var url: URL {
        let string = switch self {
        case .localNetwork: "x-apple.systempreferences:com.apple.preference.security?Privacy_LocalNetwork"
        case .bluetooth: "x-apple.systempreferences:com.apple.BluetoothSettings"
        case .bluetoothPrivacy: "x-apple.systempreferences:com.apple.preference.security?Privacy_Bluetooth"
        case .notifications: "x-apple.systempreferences:com.apple.Notifications-Settings.extension?id=\(AppPaths.bundleID)"
        case .pasteboard: "x-apple.systempreferences:com.apple.preference.security?Privacy_Pasteboard"
        }
        return URL(string: string)!
    }

    func open() { NSWorkspace.shared.open(url) }
}
