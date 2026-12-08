import Foundation

/// How this launch runs: for real, inside hosted unit tests, or (debug builds only) as a demo with made-up data.
struct LaunchOptions {
    var isTesting = false
    #if DEBUG
    var demo: DemoScenario?
    /// Which window the demo opens: main, settings or none.
    var demoOpen = "main"
    var demoBadge = true
    /// light or dark; the system's appearance otherwise.
    var demoAppearance: String?
    /// Renders the window into this folder as PNG and quits (for the README screenshots).
    var demoExport: URL?
    #endif

    var isDemo: Bool {
        #if DEBUG
        demo != nil
        #else
        false
        #endif
    }

    /// Launch arguments arrive through the defaults argument domain: `-FrogConnectDemo connected`.
    static func current(arguments: UserDefaults = .standard, environment: [String: String] = ProcessInfo.processInfo.environment) -> LaunchOptions {
        var options = LaunchOptions()
        options.isTesting = environment["XCTestConfigurationFilePath"] != nil
        #if DEBUG
        if let name = arguments.string(forKey: "FrogConnectDemo") {
            options.demo = DemoScenario(rawValue: name) ?? .connected
            options.demoOpen = arguments.string(forKey: "FrogConnectDemoOpen") ?? "main"
            if arguments.object(forKey: "FrogConnectDemoBadge") != nil { options.demoBadge = arguments.bool(forKey: "FrogConnectDemoBadge") }
            options.demoAppearance = arguments.string(forKey: "FrogConnectDemoAppearance")
            if let path = arguments.string(forKey: "FrogConnectDemoExport") { options.demoExport = URL(fileURLWithPath: path, isDirectory: true) }
        }
        #endif
        return options
    }
}
