import AppKit

/// A menu bar app: AppKit owns the status item and the windows, SwiftUI draws what is inside them.
@main
enum Main {
    static func main() {
        let app = NSApplication.shared
        let delegate = AppDelegate()
        app.delegate = delegate
        withExtendedLifetime(delegate) { app.run() }
    }
}
