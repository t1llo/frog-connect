public import Foundation

/// The pairing code's life: shown for ten minutes with one secret, then paired or expired.
public struct PairingCodeSession: Sendable, Equatable {
    public enum State: Sendable, Equatable {
        case idle
        case showing(expiresAt: Date)
        case paired(phoneName: String)
        case expired
    }

    public static let lifetime: TimeInterval = 10 * 60

    public private(set) var state: State = .idle
    /// Only while the code is shown; never written anywhere.
    private var secret: Data?

    public init() {}

    /// Shows a new code with this secret.
    public mutating func begin(secret: Data, now: Date) {
        self.secret = secret
        state = .showing(expiresAt: now.addingTimeInterval(Self.lifetime))
    }

    public var isShowing: Bool { if case .showing = state { true } else { false } }

    /// Whether the pairing sheet has something on screen: a code, the success or the expiry.
    public var isActive: Bool { state != .idle }

    public var expiresAt: Date? { if case .showing(let date) = state { date } else { nil } }

    /// The secret a new phone may use: only while the code is shown and before it expires.
    public func pendingSecret(now: Date) -> Data? {
        guard case .showing(let expiresAt) = state, now < expiresAt else { return nil }
        return secret
    }

    /// The QR text. The same secret every time, so a new port or address keeps the code valid.
    public func url(macID: UUID, macName: String, port: UInt16?, hosts: [String]) -> String? {
        guard isShowing, let secret else { return nil }
        return CompanionPairingURL(macID: macID, macName: macName, secret: secret,
                                   port: port ?? CompanionProtocol.defaultTCPPort, hosts: hosts).string
    }

    public mutating func didPair(phoneName: String) {
        secret = nil
        state = .paired(phoneName: phoneName)
    }

    /// Expires the code once its time is up.
    public mutating func tick(now: Date) {
        guard case .showing(let expiresAt) = state, now >= expiresAt else { return }
        secret = nil
        state = .expired
    }

    public mutating func cancel() {
        secret = nil
        state = .idle
    }
}
