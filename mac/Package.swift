// swift-tools-version: 6.2
import PackageDescription

/// ConnectKit: everything of Frog Connect that is not AppKit or SwiftUI. `ConnectCore` is pure logic
/// (protocol, crypto, state machines); `ConnectLink` adds the transports and the coordinator.
/// Run the tests with `swift test` in this folder. The Xcode project next to it links both libraries.
let strict: [SwiftSetting] = [
    .swiftLanguageMode(.v6),
    .enableUpcomingFeature("ExistentialAny"),
    .enableUpcomingFeature("InternalImportsByDefault"),
]

let package = Package(
    name: "ConnectKit",
    platforms: [.macOS(.v14)],
    products: [
        .library(name: "ConnectCore", targets: ["ConnectCore"]),
        .library(name: "ConnectLink", targets: ["ConnectLink"]),
    ],
    targets: [
        .target(name: "ConnectCore", path: "ConnectKit/Sources/ConnectCore", swiftSettings: strict),
        .target(name: "ConnectLink", dependencies: ["ConnectCore"], path: "ConnectKit/Sources/ConnectLink",
                swiftSettings: strict),
        .testTarget(name: "ConnectCoreTests", dependencies: ["ConnectCore"], path: "ConnectKit/Tests/ConnectCoreTests",
                    swiftSettings: strict),
        .testTarget(name: "ConnectLinkTests", dependencies: ["ConnectLink"], path: "ConnectKit/Tests/ConnectLinkTests",
                    swiftSettings: strict),
    ]
)
