import ConnectCore
public import Foundation

/// Where the link runs. Only `.live` opens a listener, advertises or touches Bluetooth.
public enum LinkEnvironment: Sendable, Equatable {
    case live
    /// Fake data for screenshots; nothing listens and nothing is stored.
    case demo
    /// Unit tests: pipes come from the test.
    case test
}

public enum BluetoothAvailability: Sendable, Equatable {
    case unknown, on, off, unauthorized, unsupported

    /// The note shown when Bluetooth cannot carry the link.
    public var note: String? {
        switch self {
        case .off: "Bluetooth is off. Your phone needs the same Wi-Fi."
        case .unauthorized: "Bluetooth is not allowed for Frog Connect. Allow it in System Settings → Privacy & Security → Bluetooth."
        case .unsupported: "This Mac has no Bluetooth LE. Your phone needs the same Wi-Fi."
        case .on, .unknown: nil
        }
    }

    public var isUnavailable: Bool { self == .off || self == .unauthorized || self == .unsupported }
}

public enum ListenerState: Sendable, Equatable {
    case stopped
    case starting
    /// `fallback`: 47321 was taken, so another port was bound; phones find it through Bonjour.
    case listening(port: UInt16, fallback: Bool)
    case failed(String)
    /// macOS refused the local network: the Local Network privacy setting is off for Frog Connect.
    case localNetworkDenied

    public var port: UInt16? { if case .listening(let port, _) = self { port } else { nil } }
    public var isUnavailable: Bool {
        switch self {
        case .failed, .localNetworkDenied: true
        default: false
        }
    }
}

/// Settings that change what the link does with copies and files.
public struct LinkSettings: Sendable, Equatable {
    /// Sends each new copy of text or an image to connected phones.
    public var autoSend = true
    /// Puts text and images from the phone on the clipboard; when off they wait in Recent.
    public var receiveToClipboard = true
    /// Posts a notification when a file arrives.
    public var notifyOnFile = true

    public init(autoSend: Bool = true, receiveToClipboard: Bool = true, notifyOnFile: Bool = true) {
        self.autoSend = autoSend; self.receiveToClipboard = receiveToClipboard; self.notifyOnFile = notifyOnFile
    }
}

/// The Mac's clipboard, as the link needs it. The app's pasteboard watcher implements it.
@MainActor
public protocol ClipboardSink: AnyObject {
    /// Puts text a phone sent on the clipboard. `concealed` marks it as a password: kept to this Mac and
    /// out of clipboard managers. Never taken for a new copy.
    func writeReceived(text: String, concealed: Bool) async -> Bool
    func writeReceived(image: Data, mime: String) async -> Bool
    /// Whether any phone is connected; the watcher reads clipboard contents only then.
    func phoneConnectivityChanged(anyConnected: Bool)
}

/// Where received files go: Downloads, or the folder chosen in Settings. Works off the main thread.
public protocol ReceivedFileStore: Sendable {
    func save(_ data: Data, suggestedName: String?) async throws -> URL
}

/// A folder on disk, for tests and simple setups.
public struct FolderFileStore: ReceivedFileStore {
    public let folder: URL
    public init(folder: URL) { self.folder = folder }
    public func save(_ data: Data, suggestedName: String?) async throws -> URL {
        try FileSaver.save(data, suggestedName: suggestedName, in: folder)
    }
}

/// Notifications and announcements the link asks for.
@MainActor
public protocol LinkNotifier: AnyObject {
    func fileSaved(_ url: URL, from phoneName: String)
    func phoneUnpairedThisMac(_ phoneName: String)
    func phonePaired(_ phoneName: String)
}
