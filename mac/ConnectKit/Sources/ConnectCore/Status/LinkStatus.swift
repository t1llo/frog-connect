import Foundation

/// How one paired phone is reached right now.
public enum PhoneConnectionState: Sendable, Equatable {
    case wifi
    case bluetooth
    case connecting
    case offline

    public var isConnected: Bool { self == .wifi || self == .bluetooth }

    /// "Connected over Wi-Fi", "Connecting…", "Waiting for your phone".
    public var label: String {
        switch self {
        case .wifi: "Connected over Wi-Fi"
        case .bluetooth: "Connected over Bluetooth"
        case .connecting: "Connecting…"
        case .offline: "Waiting for your phone"
        }
    }

    /// Wi-Fi, then Bluetooth, then a handshake under way.
    public var rank: Int {
        switch self {
        case .wifi: 3
        case .bluetooth: 2
        case .connecting: 1
        case .offline: 0
        }
    }
}

/// The menu bar icon's four states.
public enum MenuIconState: Sendable, Equatable {
    case noPhone
    case connecting
    case connected
    case attention

    /// SF Symbols, in order of preference; the app falls back to the next when one is missing.
    public var symbolNames: [String] {
        switch self {
        case .noPhone: ["iphone.slash"]
        case .connecting: ["iphone"]
        case .connected: ["iphone.radiowaves.left.and.right"]
        case .attention: ["iphone.badge.exclamationmark", "exclamationmark.triangle"]
        }
    }
}

/// Everything the menu bar shows, worked out from the link's state in one place.
public struct LinkStatus: Sendable, Equatable {
    public struct Phone: Sendable, Equatable {
        public var name: String
        public var state: PhoneConnectionState
        public init(name: String, state: PhoneConnectionState) { self.name = name; self.state = state }
    }

    public var phones: [Phone]
    public var pairing: Bool
    /// Why Frog Connect needs attention, in one sentence; nil when all is well.
    public var attention: String?

    public init(phones: [Phone], pairing: Bool = false, attention: String? = nil) {
        self.phones = phones; self.pairing = pairing; self.attention = attention
    }

    /// The best state of any phone.
    public var overall: PhoneConnectionState {
        phones.map(\.state).max { $0.rank < $1.rank } ?? .offline
    }

    public var connectedPhones: [Phone] { phones.filter { $0.state.isConnected } }

    /// "Pixel 9 · Connected over Wi-Fi", "2 phones connected", "No phone paired"…
    public var line: String {
        let connected = connectedPhones
        if phones.isEmpty { return pairing ? "Pairing a phone…" : "No phone paired" }
        if connected.count == 1 { return "\(connected[0].name) · \(connected[0].state.label)" }
        if connected.count > 1 { return "\(connected.count) phones connected" }
        if let connecting = phones.first(where: { $0.state == .connecting }) { return "\(connecting.name) · Connecting…" }
        return phones.count == 1 ? "Waiting for \(phones[0].name)" : "No phone connected"
    }

    public var menuIcon: MenuIconState {
        if attention != nil { return .attention }
        if !connectedPhones.isEmpty { return .connected }
        if phones.isEmpty && !pairing { return .noPhone }
        return .connecting
    }

    /// For VoiceOver on the menu bar item.
    public var accessibilityLabel: String {
        switch menuIcon {
        case .attention: "Frog Connect needs attention: \(attention ?? line)"
        case .noPhone: "Frog Connect: no phone paired"
        case .connected:
            connectedPhones.count == 1
                ? "Frog Connect: \(connectedPhones[0].name) \(connectedPhones[0].state.label.lowercased())"
                : "Frog Connect: \(connectedPhones.count) phones connected"
        case .connecting:
            if phones.isEmpty { "Frog Connect: pairing" }
            else if let connecting = phones.first(where: { $0.state == .connecting }) { "Frog Connect: connecting to \(connecting.name)" }
            else if phones.count == 1 { "Frog Connect: waiting for \(phones[0].name)" }
            else { "Frog Connect: waiting for your phones" }
        }
    }
}
