import Foundation
@testable import ConnectCore

/// `protocol/test-vectors.json` at the repository root, shared with the Android test suite.
enum Vectors {
    /// Read once and never mutated, so sharing it across test threads is safe.
    nonisolated(unsafe) static let root: [String: Any] = {
        var folder = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while folder.path != "/" {
            let candidate = folder.appendingPathComponent("protocol/test-vectors.json")
            if let data = try? Data(contentsOf: candidate),
               let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                return object
            }
            folder.deleteLastPathComponent()
        }
        fatalError("protocol/test-vectors.json not found above \(#filePath)")
    }()

    static func section(_ name: String) -> [String: Any] {
        guard let value = root[name] as? [String: Any] else { fatalError("No section \(name) in test-vectors.json") }
        return value
    }

    static func string(_ section: String, _ key: String) -> String {
        guard let value = Self.section(section)[key] as? String else { fatalError("No string \(section).\(key)") }
        return value
    }

    static func int(_ section: String, _ key: String) -> Int {
        guard let value = Self.section(section)[key] as? Int else { fatalError("No number \(section).\(key)") }
        return value
    }

    static func hex(_ section: String, _ key: String) -> Data {
        guard let data = CompanionBytes.data(hex: string(section, key)) else { fatalError("Not hex: \(section).\(key)") }
        return data
    }

    static func uuid(_ section: String, _ key: String) -> UUID {
        guard let id = UUID(uuidString: string(section, key)) else { fatalError("Not a UUID: \(section).\(key)") }
        return id
    }

    static var secret: Data { hex("keys", "secret") }
    static var clientNonce: Data { hex("keys", "clientNonce") }
    static var serverNonce: Data { hex("keys", "serverNonce") }
    static var keys: CompanionKeys { CompanionKeys.derive(secret: secret, clientNonce: clientNonce, serverNonce: serverNonce) }
}
