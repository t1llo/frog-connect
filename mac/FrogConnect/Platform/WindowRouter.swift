import AppKit
import SwiftUI

/// Opens the main and settings windows. AppKit windows hosting SwiftUI, so they open the same way from the
/// menu, at launch and from a notification, and the app stays a menu bar app.
final class WindowRouter: NSObject, NSWindowDelegate {
    private let model: AppModel
    private var main: NSWindow?
    private var settings: NSWindow?

    init(model: AppModel) {
        self.model = model
    }

    func showMain() {
        let window = main ?? makeMain()
        main = window
        present(window)
    }

    func showSettings() {
        let window = settings ?? makeSettings()
        settings = window
        present(window)
    }

    private func present(_ window: NSWindow) {
        NSApp.activate()
        window.makeKeyAndOrderFront(nil)
    }

    private func makeMain() -> NSWindow {
        let window = makeWindow(title: String(localized: "Frog Connect"), content: MainView(), size: NSSize(width: 520, height: 640),
                                minimum: NSSize(width: 460, height: 480))
        if !model.isDemo { window.setFrameAutosaveName("FrogConnectMain") }
        return window
    }

    private func makeSettings() -> NSWindow {
        let window = makeWindow(title: String(localized: "Frog Connect Settings"), content: SettingsView(), size: NSSize(width: 460, height: 640),
                                minimum: NSSize(width: 460, height: 360))
        if !model.isDemo { window.setFrameAutosaveName("FrogConnectSettings") }
        return window
    }

    private func makeWindow(title: String, content: some View, size: NSSize, minimum: NSSize) -> NSWindow {
        let hosting = NSHostingController(rootView: content.environment(model))
        hosting.sizingOptions = []
        let window = NSWindow(contentRect: NSRect(origin: .zero, size: size),
                              styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.contentViewController = hosting
        window.title = title
        window.setContentSize(size)
        window.contentMinSize = minimum
        window.isReleasedWhenClosed = false
        window.isRestorable = false
        window.tabbingMode = .disallowed
        window.collectionBehavior = [.moveToActiveSpace, .fullScreenNone]
        window.delegate = self
        if model.showsDemoBadge { addDemoBadge(to: window) }
        window.center()
        return window
    }

    /// A "Demo" capsule in the title bar, so a demo screenshot is never taken for a real pairing.
    private func addDemoBadge(to window: NSWindow) {
        let badge = NSHostingView(rootView: DemoBadge())
        badge.frame.size = badge.fittingSize
        let accessory = NSTitlebarAccessoryViewController()
        accessory.layoutAttribute = .trailing
        accessory.view = badge
        window.addTitlebarAccessoryViewController(accessory)
    }

    #if DEBUG
    /// Renders the front window (a sheet when one is open) with its title bar into `<folder>/<name>-<light|dark>.png`.
    /// The sandbox may not reach `folder`; the image then goes to the app's own temporary folder.
    /// Drawing its own window needs no Screen Recording permission.
    @discardableResult
    func export(to folder: URL, name: String) -> URL? {
        guard let window = main?.attachedSheet ?? main ?? settings, let frame = window.contentView?.superview,
              let bitmap = frame.bitmapImageRepForCachingDisplay(in: frame.bounds) else { return nil }
        frame.cacheDisplay(in: frame.bounds, to: bitmap)
        guard let png = bitmap.representation(using: .png, properties: [:]) else { return nil }
        let appearance = NSApp.effectiveAppearance.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua ? "dark" : "light"
        let file = "\(name)-\(appearance).png"
        let fallback = FileManager.default.temporaryDirectory.appendingPathComponent("FrogConnectDemoExport", isDirectory: true)
        for target in [folder, fallback] {
            do {
                try FileManager.default.createDirectory(at: target, withIntermediateDirectories: true)
                let url = target.appendingPathComponent(file)
                try png.write(to: url)
                return url
            } catch {
                continue
            }
        }
        return nil
    }
    #endif
}

private struct DemoBadge: View {
    var body: some View {
        Text("Demo")
            .font(.caption.weight(.semibold))
            .padding(.horizontal, 8)
            .padding(.vertical, 2)
            .background(.orange.opacity(0.2), in: Capsule())
            .foregroundStyle(.orange)
            .padding(.horizontal, 8)
            .accessibilityLabel("Demo mode: made-up data")
    }
}
