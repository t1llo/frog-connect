import AppKit
import ConnectCore
import Observation

/// The menu bar icon's symbol, with a fallback when this macOS lacks the preferred one.
enum MenuBarIcon {
    static func symbolName(for state: MenuIconState,
                           isAvailable: (String) -> Bool = { NSImage(systemSymbolName: $0, accessibilityDescription: nil) != nil }) -> String {
        state.symbolNames.first(where: isAvailable) ?? "iphone"
    }

    static func image(for state: MenuIconState, accessibilityLabel: String) -> NSImage? {
        let image = NSImage(systemSymbolName: symbolName(for: state), accessibilityDescription: accessibilityLabel)
        image?.isTemplate = true
        return image
    }
}

/// The menu bar item: a template symbol for the link's state, the status line as its tooltip, and the menu.
/// AppKit's status item rather than SwiftUI's MenuBarExtra, so the toast can sit under it and the icon keeps
/// a tooltip and an accessibility label.
final class StatusItemController: NSObject, NSMenuDelegate {
    private let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    private let model: AppModel

    init(model: AppModel) {
        self.model = model
        super.init()
        let menu = NSMenu()
        menu.delegate = self
        menu.autoenablesItems = false
        item.menu = menu
        item.button?.imagePosition = .imageOnly
        update()
        observe()
    }

    /// The icon's place on screen, for the toast.
    var anchorFrame: NSRect? { item.button?.window?.frame }

    private func observe() {
        withObservationTracking {
            _ = model.link.status
        } onChange: { [weak self] in
            Task { @MainActor in
                self?.update()
                self?.observe()
            }
        }
    }

    private func update() {
        let status = model.link.status
        item.button?.image = MenuBarIcon.image(for: status.menuIcon, accessibilityLabel: status.accessibilityLabel)
        item.button?.toolTip = status.line
        item.button?.setAccessibilityLabel(status.accessibilityLabel)
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        model.refreshPasteboardPermission()
        menu.removeAllItems()
        let link = model.link
        let status = link.status

        let line = NSMenuItem(title: status.line, action: nil, keyEquivalent: "")
        line.isEnabled = false
        menu.addItem(line)
        if let attention = link.attention {
            let warning = ActionMenuItem.make(title: attention) { [weak model] in model?.openMainWindow() }
            warning.image = NSImage(systemSymbolName: "exclamationmark.triangle", accessibilityDescription: nil)
            menu.addItem(warning)
        }
        menu.addItem(.separator())

        let canSend = model.canSend
        let sendClipboard = ActionMenuItem.make(title: String(localized: "Send Clipboard")) { [weak model] in model?.sendClipboard(fromMenu: true) }
        sendClipboard.isEnabled = canSend
        menu.addItem(sendClipboard)
        let sendFile = ActionMenuItem.make(title: String(localized: "Send File…")) { [weak model] in model?.chooseFilesToSend(fromMenu: true) }
        sendFile.isEnabled = canSend
        menu.addItem(sendFile)
        menu.addItem(.separator())

        menu.addItem(ActionMenuItem.make(title: String(localized: "Pair a Phone…")) { [weak model] in model?.pairPhone() })
        menu.addItem(ActionMenuItem.make(title: String(localized: "Open Frog Connect"), key: "o") { [weak model] in model?.openMainWindow() })
        menu.addItem(ActionMenuItem.make(title: String(localized: "Settings…"), key: ",") { [weak model] in model?.openSettings() })
        menu.addItem(.separator())
        menu.addItem(ActionMenuItem.make(title: String(localized: "Quit Frog Connect"), key: "q") { NSApp.terminate(nil) })
    }
}

/// A menu item that runs a closure; the item keeps its target alive.
final class ActionMenuItem {
    private final class Target: NSObject {
        let handler: () -> Void
        init(_ handler: @escaping () -> Void) { self.handler = handler }
        @objc func run() { handler() }
    }

    static func make(title: String, key: String = "", handler: @escaping () -> Void) -> NSMenuItem {
        let target = Target(handler)
        let item = NSMenuItem(title: title, action: #selector(Target.run), keyEquivalent: key)
        item.target = target
        item.representedObject = target
        return item
    }
}

/// The app's main menu. Hidden for a menu bar app, but its shortcuts work while a window is open.
enum MainMenu {
    static func make(model: AppModel) -> NSMenu {
        let main = NSMenu()

        let app = NSMenu(title: "Frog Connect")
        app.addItem(withTitle: String(localized: "About Frog Connect"), action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        app.addItem(.separator())
        app.addItem(ActionMenuItem.make(title: String(localized: "Settings…"), key: ",") { [weak model] in model?.openSettings() })
        app.addItem(.separator())
        app.addItem(withTitle: String(localized: "Hide Frog Connect"), action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        app.addItem(withTitle: String(localized: "Quit Frog Connect"), action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        main.addItem(submenu(app))

        let file = NSMenu(title: String(localized: "File"))
        file.addItem(ActionMenuItem.make(title: String(localized: "Open Frog Connect"), key: "o") { [weak model] in model?.openMainWindow() })
        file.addItem(ActionMenuItem.make(title: String(localized: "Pair a Phone…")) { [weak model] in model?.pairPhone() })
        file.addItem(.separator())
        file.addItem(withTitle: String(localized: "Close"), action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        main.addItem(submenu(file))

        let edit = NSMenu(title: String(localized: "Edit"))
        edit.addItem(withTitle: String(localized: "Undo"), action: Selector(("undo:")), keyEquivalent: "z")
        edit.addItem(withTitle: String(localized: "Redo"), action: Selector(("redo:")), keyEquivalent: "Z")
        edit.addItem(.separator())
        edit.addItem(withTitle: String(localized: "Cut"), action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        edit.addItem(withTitle: String(localized: "Copy"), action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        edit.addItem(withTitle: String(localized: "Paste"), action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        edit.addItem(withTitle: String(localized: "Select All"), action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        main.addItem(submenu(edit))

        let window = NSMenu(title: String(localized: "Window"))
        window.addItem(withTitle: String(localized: "Minimize"), action: #selector(NSWindow.performMiniaturize(_:)), keyEquivalent: "m")
        main.addItem(submenu(window))
        NSApp.windowsMenu = window
        return main
    }

    private static func submenu(_ menu: NSMenu) -> NSMenuItem {
        let item = NSMenuItem(title: menu.title, action: nil, keyEquivalent: "")
        item.submenu = menu
        return item
    }
}
