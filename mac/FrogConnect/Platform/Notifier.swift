import AppKit
import ConnectLink
import SwiftUI
import UserNotifications

/// Notifications for arrived files and for a phone that unpaired this Mac, and VoiceOver announcements.
/// Permission is asked the first time there is something to say, not at launch.
final class Notifier: NSObject, LinkNotifier, UNUserNotificationCenterDelegate {
    nonisolated static let fileCategory = "file-saved"
    nonisolated static let showInFinderAction = "show-in-finder"
    private nonisolated static let pathKey = "path"

    var onAuthorizationChange: ((Bool) -> Void)?
    private(set) var denied = false

    /// Notifications need the bundled app; a bare test binary has no bundle identifier.
    private var center: UNUserNotificationCenter? {
        Bundle.main.bundleIdentifier == nil ? nil : UNUserNotificationCenter.current()
    }

    func start() {
        guard let center else { return }
        center.delegate = self
        let show = UNNotificationAction(identifier: Self.showInFinderAction, title: String(localized: "Show in Finder"), options: [.foreground])
        center.setNotificationCategories([UNNotificationCategory(identifier: Self.fileCategory, actions: [show], intentIdentifiers: [])])
        refreshAuthorization()
    }

    func refreshAuthorization() {
        guard let center else { return }
        Task {
            let status = await center.notificationSettings().authorizationStatus
            setDenied(status == .denied)
        }
    }

    func requestAuthorization() {
        guard let center else { return }
        Task {
            let granted = (try? await center.requestAuthorization(options: [.alert, .sound])) ?? false
            setDenied(!granted)
        }
    }

    private func setDenied(_ value: Bool) {
        guard value != denied else { return }
        denied = value
        onAuthorizationChange?(value)
    }

    // MARK: LinkNotifier

    func fileSaved(_ url: URL, from phoneName: String) {
        let content = UNMutableNotificationContent()
        content.title = url.lastPathComponent
        content.body = String(localized: "From \(phoneName) · Saved in \(url.deletingLastPathComponent().lastPathComponent)")
        content.categoryIdentifier = Self.fileCategory
        content.userInfo = [Self.pathKey: url.path]
        content.sound = .default
        post(content)
    }

    func phoneUnpairedThisMac(_ phoneName: String) {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "\(phoneName) unpaired this Mac")
        content.body = String(localized: "Pair again from Frog Connect to share the clipboard and files.")
        post(content)
    }

    func phonePaired(_ phoneName: String) {
        AccessibilityNotification.Announcement(String(localized: "\(phoneName) is paired")).post()
        // A good moment to ask: files can arrive from now on.
        requestAuthorization()
    }

    private func post(_ content: UNMutableNotificationContent) {
        guard let center else { return }
        let request = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil)
        Task {
            let settings = await center.notificationSettings()
            if settings.authorizationStatus == .notDetermined {
                guard (try? await center.requestAuthorization(options: [.alert, .sound])) == true else { setDenied(true); return }
            } else if settings.authorizationStatus == .denied {
                setDenied(true)
                return
            }
            try? await center.add(request)
        }
    }

    // MARK: UNUserNotificationCenterDelegate

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification)
        async -> UNNotificationPresentationOptions {
        [.banner, .sound, .list]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard response.actionIdentifier == Self.showInFinderAction || response.actionIdentifier == UNNotificationDefaultActionIdentifier,
              let path = response.notification.request.content.userInfo[Self.pathKey] as? String else { return }
        let url = URL(fileURLWithPath: path)
        await MainActor.run { NSWorkspace.shared.activateFileViewerSelecting([url]) }
    }
}
