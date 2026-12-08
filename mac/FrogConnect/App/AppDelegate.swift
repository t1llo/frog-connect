import AppKit
import os

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var model: AppModel?
    private var statusItem: StatusItemController?
    private var windows: WindowRouter?
    private var showRequests: SingleInstance.Listener?

    func applicationDidFinishLaunching(_ notification: Notification) {
        let launch = LaunchOptions.current()
        // Hosted unit tests load the app only for its code.
        guard !launch.isTesting else { return }
        if !launch.isDemo, SingleInstance.handOffToRunningCopy() {
            NSApp.terminate(nil)
            return
        }
        let model = AppModel(launch: launch)
        let windows = WindowRouter(model: model)
        model.windows = windows
        NSApp.mainMenu = MainMenu.make(model: model)
        let statusItem = StatusItemController(model: model)
        model.statusItem = statusItem
        self.model = model
        self.windows = windows
        self.statusItem = statusItem
        if !launch.isDemo {
            showRequests = SingleInstance.listen { [weak model] in model?.openMainWindow() }
        }
        model.start()
    }

    /// Closes the connections first, so a phone sees the Mac leave instead of waiting for a timeout; at most two seconds.
    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard let model else { return .terminateNow }
        Logger.app.info("Quitting")
        Task {
            await withTaskGroup(of: Void.self) { group in
                group.addTask { await model.shutdown() }
                group.addTask { try? await Task.sleep(for: .seconds(2)) }
                await group.next()
                group.cancelAll()
            }
            Logger.app.info("Connections closed; quitting now")
            sender.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }

    /// Opening the app again (Finder, Spotlight, a second launch) shows the window.
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        model?.openMainWindow()
        return false
    }

    func applicationDidBecomeActive(_ notification: Notification) {
        model?.refreshSystemState()
    }

    func applicationSupportsSecureRestorableState(_ app: NSApplication) -> Bool { true }
}

/// Only one copy runs; a second launch asks the first to show its window and quits.
enum SingleInstance {
    private static var identifier: String { Bundle.main.bundleIdentifier ?? "frog-connect" }
    private static var showName: Notification.Name { Notification.Name("\(identifier).show-window") }

    /// True when another copy of this build is already running; it has been asked to come forward.
    static func handOffToRunningCopy() -> Bool {
        let others = NSRunningApplication.runningApplications(withBundleIdentifier: identifier)
            .filter { $0.processIdentifier != ProcessInfo.processInfo.processIdentifier }
        guard !others.isEmpty else { return false }
        DistributedNotificationCenter.default().postNotificationName(showName, object: nil, userInfo: nil, deliverImmediately: true)
        return true
    }

    final class Listener {
        private let token: any NSObjectProtocol
        init(_ token: any NSObjectProtocol) { self.token = token }
        isolated deinit { DistributedNotificationCenter.default().removeObserver(token) }
    }

    static func listen(_ action: @escaping @MainActor () -> Void) -> Listener {
        Listener(DistributedNotificationCenter.default().addObserver(forName: showName, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { action() }
        })
    }
}

extension Logger {
    static let app = Logger(subsystem: "frog-connect", category: "app")
}
