public import Foundation

/// A Frog Companion server another app on this Mac (or another Mac) advertises over Bonjour.
public struct DiscoveredServer: Sendable, Equatable, Hashable {
    public var name: String
    /// TXT `id`: that server's Mac ID, lowercase.
    public var txtID: String?

    public init(name: String, txtID: String?) {
        self.name = name
        self.txtID = txtID?.lowercased()
    }
}

/// Two phone servers on one Mac would both answer the phone. These rules only warn; Frog Connect never
/// acts on the other app.
public enum ConflictRules {
    public enum Conflict: Sendable, Equatable {
        /// The Frog app's Phone feature is on beside Frog Connect.
        case frogPhoneIsOn
        /// Another server answers with this Mac's own ID (after Move from Frog, Frog's Phone turned back on).
        case sameIdentity

        public var message: String {
            switch self {
            case .frogPhoneIsOn: "Phone in Frog is also on. Turn it off in Frog (Features → Phone) so only Frog Connect answers your phone."
            case .sameIdentity: "Another app answers your phone as this Mac. Turn off Phone in Frog (Features → Phone)."
            }
        }

        public var menuTitle: String {
            switch self {
            case .frogPhoneIsOn: "Phone in Frog is also on"
            case .sameIdentity: "Another app answers as this Mac"
            }
        }
    }

    /// - Parameters:
    ///   - frogRunning: the Frog app is running.
    ///   - portTaken: binding 47321 failed because it is in use.
    ///   - servers: what Bonjour sees for `_frogcompanion._tcp`.
    ///   - ownName: the service name Frog Connect registered, once known.
    ///   - ownID: Frog Connect's Mac ID.
    ///   - legacyMacID: Frog's Mac ID from its pairing file, when there is one.
    ///   - computerName: this Mac's name, the default service name of both apps.
    public static func detect(frogRunning: Bool, portTaken: Bool, servers: [DiscoveredServer], ownName: String?, ownID: UUID,
                              legacyMacID: UUID?, computerName: String) -> Conflict? {
        let own = ownID.companionString
        let others = servers.filter { $0.name != ownName }
        if ownName != nil, others.contains(where: { $0.txtID == own }) { return .sameIdentity }
        guard frogRunning else { return nil }
        if portTaken { return .frogPhoneIsOn }
        let legacy = legacyMacID?.companionString
        let frogLike = others.contains { server in
            guard server.txtID != own else { return false }
            if let legacy, server.txtID == legacy { return true }
            return ownName != nil && isComputerName(server.name, computerName)
        }
        return frogLike ? .frogPhoneIsOn : nil
    }

    /// "Name" or "Name (2)": Bonjour's rename of a second service with the same name.
    static func isComputerName(_ name: String, _ computerName: String) -> Bool {
        if name == computerName { return true }
        guard name.hasPrefix(computerName + " ("), name.hasSuffix(")") else { return false }
        let number = name.dropFirst(computerName.count + 2).dropLast()
        return !number.isEmpty && number.allSatisfy(\.isNumber)
    }
}
