import AppKit
import SwiftUI

/// A short message under the menu bar icon after Send Clipboard or Send File… from the menu, which has no
/// window to show it in. It never takes focus, and VoiceOver reads the same words.
final class StatusToast {
    private var panel: NSPanel?
    private var hide: Task<Void, Never>?

    func show(_ message: String, succeeded: Bool, below anchor: NSRect?) {
        AccessibilityNotification.Announcement(message).post()
        let panel = self.panel ?? makePanel()
        self.panel = panel
        let content = NSHostingView(rootView: ToastView(message: message, succeeded: succeeded))
        let size = content.fittingSize
        panel.contentView = content
        panel.setContentSize(size)
        panel.setFrameOrigin(origin(for: size, below: anchor))
        panel.alphaValue = 1
        panel.orderFrontRegardless()

        hide?.cancel()
        hide = Task { [weak panel] in
            try? await Task.sleep(for: .seconds(2.5))
            guard !Task.isCancelled, let panel else { return }
            if NSWorkspace.shared.accessibilityDisplayShouldReduceMotion {
                panel.orderOut(nil)
            } else {
                await NSAnimationContext.runAnimationGroup { context in
                    context.duration = 0.2
                    panel.animator().alphaValue = 0
                }
                if !Task.isCancelled { panel.orderOut(nil) }
            }
        }
    }

    private func makePanel() -> NSPanel {
        let panel = NSPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: true)
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.level = .statusBar
        panel.ignoresMouseEvents = true
        panel.isReleasedWhenClosed = false
        panel.hidesOnDeactivate = false
        panel.collectionBehavior = [.canJoinAllSpaces, .transient, .ignoresCycle]
        return panel
    }

    /// Centred under the icon, kept on its screen.
    private func origin(for size: NSSize, below anchor: NSRect?) -> NSPoint {
        let screen = anchor.flatMap { frame in NSScreen.screens.first { $0.frame.intersects(frame) } } ?? NSScreen.main
        let visible = screen?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let x: CGFloat
        let top: CGFloat
        if let anchor {
            x = anchor.midX - size.width / 2
            top = anchor.minY - 6
        } else {
            x = visible.maxX - size.width - 12
            top = visible.maxY - 6
        }
        return NSPoint(x: min(max(x, visible.minX + 8), visible.maxX - size.width - 8), y: top - size.height)
    }
}

private struct ToastView: View {
    let message: String
    let succeeded: Bool

    var body: some View {
        Label {
            Text(message)
        } icon: {
            Image(systemName: succeeded ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                .foregroundStyle(succeeded ? .green : .orange)
        }
        .font(.callout)
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .background(.regularMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(.separator, lineWidth: 0.5))
        .padding(6)
        .fixedSize()
    }
}
