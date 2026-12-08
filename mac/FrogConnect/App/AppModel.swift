import AppKit
import ConnectCore
import ConnectLink
import CoreBluetooth
import Observation
import os
import SwiftUI

/// The app's state and actions: the phone link, the settings, and the system pieces (clipboard,
/// notifications, login item, save folder) plugged into it.
@Observable
final class AppModel {
    enum MoveState: Equatable {
        case idle
        case checking
        case moving
        case done(String)
        case failed(String)

        var isBusy: Bool { self == .checking || self == .moving }
    }

    let link: PhoneLink
    let preferences: Preferences
    let isDemo: Bool
    let showsDemoBadge: Bool

    var showsPairingSheet = false
    var showsMoveSheet = false
    /// What the last send did, shown under the Send section for a few seconds.
    var sendResult: ClipboardRules.Outcome?
    var login = LoginItem.Snapshot()
    var notificationsDenied = false
    /// macOS asks before each clipboard read; automatic sending waits for "Always Allow".
    var pasteboardNeedsPermission = false
    /// Bluetooth was never asked for yet: the pairing sheet explains the coming prompts.
    var permissionsUndetermined = false
    /// Frog's pairings, offered for Move from Frog while nothing is paired here.
    var legacy: LegacyFrogPairings?
    var move = MoveState.idle
    var saveFolder: URL
    var saveFolderNote: String?

    @ObservationIgnored weak var windows: WindowRouter?
    @ObservationIgnored weak var statusItem: StatusItemController?
    @ObservationIgnored let launch: LaunchOptions
    @ObservationIgnored private let files: SaveFolderStore
    @ObservationIgnored private var pasteboard: PasteboardWatcher?
    @ObservationIgnored private var notifier: Notifier?
    @ObservationIgnored private var frogWatcher: FrogAppWatcher?
    @ObservationIgnored private let toast = StatusToast()
    @ObservationIgnored private var sendResultExpiry: Task<Void, Never>?

    init(launch: LaunchOptions) {
        self.launch = launch
        isDemo = launch.isDemo
        let defaults = launch.isDemo ? (UserDefaults(suiteName: "\(AppPaths.bundleID).demo") ?? .standard) : .standard
        preferences = Preferences(defaults: defaults)
        let resolved = SaveFolderStore.resolve(bookmark: preferences.saveFolderBookmark)
        files = SaveFolderStore(resolved.folder)
        saveFolder = resolved.folder.url
        saveFolderNote = resolved.note
        if let refreshed = resolved.refreshedBookmark { preferences.saveFolderBookmark = refreshed }
        #if DEBUG
        if launch.demo != nil {
            showsDemoBadge = launch.demoBadge
            link = DemoData.makeLink(files: files)
            return
        }
        #endif
        showsDemoBadge = false
        let store = PairingStore(fileURL: PairingStore.defaultFile(in: AppPaths.support),
                                 secrets: KeychainSecretStore(service: KeychainSecretStore.service(forBundleID: AppPaths.bundleID)),
                                 registry: PairingRegistry())
        link = PhoneLink(environment: .live, pairingStore: store, files: files, computerName: { await LinkWork.computerName() })
        link.settings = linkSettings
    }

    // MARK: Lifecycle

    func start() {
        #if DEBUG
        if let scenario = launch.demo {
            DemoData.apply(scenario, to: self)
            openDemoWindows()
            return
        }
        #endif
        let pasteboard = PasteboardWatcher()
        pasteboard.onCopy = { [weak self] copy in self?.link.clipboardDidCopy(copy) }
        pasteboard.onPermissionChange = { [weak self] needed in self?.pasteboardNeedsPermission = needed }
        pasteboard.setEnabled(preferences.autoSend)
        self.pasteboard = pasteboard
        link.clipboard = pasteboard

        let notifier = Notifier()
        notifier.onAuthorizationChange = { [weak self] denied in self?.notificationsDenied = denied }
        notifier.start()
        self.notifier = notifier
        link.notifier = notifier

        frogWatcher = FrogAppWatcher { [weak self] running in self?.link.frogRunning = running }
        refreshSystemState()

        Task {
            await link.load()
            let found = await LegacyImporter.find()
            link.legacyMacID = found?.macID
            if link.phones.isEmpty {
                if preferences.legacyImport == .notOffered { legacy = found }
                openMainWindow()
            }
        }
    }

    func shutdown() async {
        await link.shutdown()
    }

    /// Permissions and the login item can change in System Settings while the app runs.
    func refreshSystemState() {
        guard !isDemo else { return }
        notifier?.refreshAuthorization()
        pasteboard?.refreshPermission()
        permissionsUndetermined = CBManager.authorization == .notDetermined
        Task { login = await LoginItem.status() }
    }

    /// The clipboard setting, looked at again when the menu opens: a menu bar app is rarely made active,
    /// so a change in System Settings would otherwise wait for the window.
    func refreshPasteboardPermission() {
        pasteboard?.refreshPermission()
    }

    // MARK: Windows

    func openMainWindow() { windows?.showMain() }
    func openSettings() { windows?.showSettings() }

    // MARK: Settings

    var autoSend: Bool {
        get { preferences.autoSend }
        set { preferences.autoSend = newValue; applySettings() }
    }

    var receiveToClipboard: Bool {
        get { preferences.receiveToClipboard }
        set { preferences.receiveToClipboard = newValue; applySettings() }
    }

    var notifyOnFile: Bool {
        get { preferences.notifyOnFile }
        set {
            preferences.notifyOnFile = newValue
            applySettings()
            if newValue { notifier?.requestAuthorization() }
        }
    }

    private var linkSettings: LinkSettings {
        LinkSettings(autoSend: preferences.autoSend, receiveToClipboard: preferences.receiveToClipboard,
                     notifyOnFile: preferences.notifyOnFile)
    }

    private func applySettings() {
        link.settings = linkSettings
        pasteboard?.setEnabled(preferences.autoSend)
    }

    func setOpenAtLogin(_ enabled: Bool) {
        guard !isDemo else { return }
        Task {
            do {
                login = try await LoginItem.setEnabled(enabled)
            } catch {
                var snapshot = await LoginItem.status()
                snapshot.note = error.localizedDescription
                login = snapshot
            }
        }
    }

    func chooseSaveFolder() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        panel.directoryURL = saveFolder
        panel.prompt = String(localized: "Choose")
        panel.message = String(localized: "Choose where files from your phone are saved.")
        NSApp.activate()
        panel.begin { [weak self] response in
            guard response == .OK, let url = panel.url, let self else { return }
            do {
                preferences.saveFolderBookmark = try SaveFolderStore.bookmark(for: url)
                files.use(SaveFolderStore.Folder(url: url, scoped: true))
                saveFolder = url
                saveFolderNote = nil
            } catch {
                saveFolderNote = String(localized: "That folder can't be used: \(error.localizedDescription)")
            }
        }
    }

    func useDownloads() {
        preferences.saveFolderBookmark = nil
        files.use(.downloads)
        saveFolder = SaveFolderStore.Folder.downloads.url
        saveFolderNote = nil
    }

    // MARK: Pairing

    func pairPhone() {
        openMainWindow()
        if !isDemo { link.beginPairing() }
        showsPairingSheet = true
    }

    func newPairingCode() {
        if !isDemo { link.beginPairing() }
    }

    #if DEBUG
    /// For the Android emulator's "Paste a pairing link instead". The link holds the pairing secret, so it is
    /// written like a password: marked concealed, kept off Universal Clipboard, and never sent to a phone.
    func copyPairingLink(_ url: String) {
        guard let pasteboard else { return }
        Task { _ = await pasteboard.writeReceived(text: url, concealed: true) }
    }
    #endif

    func pairingSheetClosed() {
        if !isDemo { link.endPairing() }
    }

    /// Reads the pairing keys the Keychain refused again; macOS may ask for the Keychain once more.
    func retryKeys() {
        guard !isDemo else { return }
        Task { await link.retryKeys() }
    }

    func unpair(_ phoneID: UUID) {
        guard !isDemo else { return }
        Task { await link.unpair(phoneID) }
    }

    // MARK: Sending

    var canSend: Bool { link.hasConnectedPhone }

    func sendClipboard(fromMenu: Bool) {
        guard let pasteboard else {
            report(canSend ? .sent(to: link.connectedPhoneNames.joined(separator: ", ")) : .noPhoneConnected, fromMenu: fromMenu)
            return
        }
        Task {
            let snapshot = await pasteboard.snapshotForSending()
            report(await link.send(snapshot), fromMenu: fromMenu)
        }
    }

    func chooseFilesToSend(fromMenu: Bool) {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        panel.prompt = String(localized: "Send")
        panel.message = String(localized: "Choose files to send to your phone, up to 200 MB each.")
        NSApp.activate()
        panel.begin { [weak self] response in
            guard response == .OK else { return }
            self?.sendFiles(panel.urls, fromMenu: fromMenu)
        }
    }

    func sendFiles(_ urls: [URL], fromMenu: Bool) {
        guard !urls.isEmpty else { return }
        guard !isDemo else { report(.sendingFiles(count: urls.count, to: "Pixel 9"), fromMenu: fromMenu); return }
        // Dropped files can carry a security scope. Access stays open: a file waiting for Wi-Fi is read later.
        for url in urls { _ = url.startAccessingSecurityScopedResource() }
        Task { report(await link.sendFiles(urls), fromMenu: fromMenu) }
    }

    private func report(_ outcome: ClipboardRules.Outcome, fromMenu: Bool) {
        sendResult = outcome
        sendResultExpiry?.cancel()
        sendResultExpiry = Task { [weak self] in
            try? await Task.sleep(for: .seconds(8))
            guard !Task.isCancelled else { return }
            self?.sendResult = nil
        }
        if fromMenu {
            toast.show(outcome.message, succeeded: outcome.succeeded, below: statusItem?.anchorFrame)
        } else {
            AccessibilityNotification.Announcement(outcome.message).post()
        }
    }

    // MARK: Recent

    func reveal(_ url: URL) {
        NSWorkspace.shared.activateFileViewerSelecting([url])
    }

    func copyRecent(_ id: String) {
        Task {
            if await link.copyRecent(id) { AccessibilityNotification.Announcement(String(localized: "Copied")).post() }
        }
    }

    // MARK: Move from Frog

    func showMoveSheet() {
        if !move.isBusy { move = .idle }
        openMainWindow()
        showsMoveSheet = true
    }

    func moveFromFrog() {
        guard let legacy, !isDemo, !move.isBusy else { return }
        move = .checking
        Task {
            // Two apps answering for one Mac ID would both talk to the phone.
            let servers = await BonjourProbe.servers()
            if servers.contains(where: { $0.txtID == legacy.macID.companionString }) {
                move = .failed(String(localized: "Turn off Phone in Frog first (Frog → Features → Phone), then try again."))
                return
            }
            move = .moving
            do {
                let secrets = try await LegacyImporter.readSecrets(for: legacy)
                try await link.adopt(legacy, secrets: secrets)
                preferences.legacyImport = .done
                self.legacy = nil
                let names = ListFormatter.localizedString(byJoining: legacy.phones.map(\.name))
                move = .done(legacy.phones.count == 1
                    ? String(localized: "\(names) moved. It reconnects on its own.")
                    : String(localized: "\(names) moved. They reconnect on their own."))
            } catch {
                move = .failed(LegacyImporter.message(for: error))
            }
        }
    }

    // MARK: Demo

    #if DEBUG
    private func openDemoWindows() {
        switch launch.demoAppearance {
        case "light": NSApp.appearance = NSAppearance(named: .aqua)
        case "dark": NSApp.appearance = NSAppearance(named: .darkAqua)
        default: break
        }
        switch launch.demoOpen {
        case "settings": openSettings()
        case "none": break
        default: openMainWindow()
        }
        if let folder = launch.demoExport, let scenario = launch.demo {
            Task {
                try? await Task.sleep(for: .seconds(1.5))
                let url = windows?.export(to: folder, name: scenario.rawValue)
                Logger.app.info("Demo exported to \(url?.path ?? "nowhere", privacy: .public)")
                // Nothing to close in a demo. (Terminating from inside a task would wait on the main queue it holds.)
                exit(url == nil ? 1 : 0)
            }
        }
    }
    #endif
}
