public import Foundation

/// The QR code's text (protocol §1):
/// `frog://pair?v=1&id=<mac uuid>&n=<name>&k=<secret base64url>&p=<port>&h=<ipv4,ipv4>`
///
/// Frog Connect only makes this string; the phone parses it. It never registers the `frog://` scheme.
public struct CompanionPairingURL: Equatable, Sendable {
    public var macID: UUID
    public var macName: String
    public var secret: Data
    public var port: UInt16
    public var hosts: [String]

    /// RFC 3986 unreserved characters; everything else in the name is percent-encoded as UTF-8.
    private static let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    public init(macID: UUID, macName: String, secret: Data, port: UInt16, hosts: [String]) {
        self.macID = macID; self.macName = macName; self.secret = secret; self.port = port; self.hosts = hosts
    }

    public var string: String {
        let name = macName.addingPercentEncoding(withAllowedCharacters: Self.unreserved) ?? ""
        return "frog://pair?v=\(CompanionProtocol.version)"
            + "&id=\(macID.companionString)"
            + "&n=\(name)"
            + "&k=\(CompanionBytes.base64URL(secret))"
            + "&p=\(port)"
            + "&h=\(hosts.joined(separator: ","))"
    }

    /// Parses the QR text, the phone's job; here for round-trip tests.
    public init?(string: String) {
        guard let components = URLComponents(string: string), components.scheme == "frog", components.host == "pair",
              let items = components.queryItems else { return nil }
        var values: [String: String] = [:]
        for item in items { values[item.name] = item.value ?? "" }
        guard values["v"] == "1",
              let idString = values["id"], let id = UUID(uuidString: idString),
              let name = values["n"],
              let k = values["k"], let secret = CompanionBytes.data(base64URL: k), secret.count == CompanionProtocol.secretLength,
              let p = values["p"], let port = UInt16(p) else { return nil }
        let hosts = (values["h"] ?? "").split(separator: ",").map(String.init)
        self.init(macID: id, macName: name, secret: secret, port: port, hosts: hosts)
    }
}
