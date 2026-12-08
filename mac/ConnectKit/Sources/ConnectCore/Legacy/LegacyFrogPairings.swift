public import Foundation

/// The pairings of the Frog app's Phone feature, which Frog Connect can take over ("Move from Frog…").
/// Read only: nothing here writes or deletes Frog's file or Keychain items.
public struct LegacyFrogPairings: Sendable, Equatable {
    /// Frog's bundle identifier, to see whether it is running.
    public static let bundleID = "xyz.beffa.frog"
    /// Frog's Keychain service for phone pairing secrets.
    public static let keychainService = "com.frog.phone-pairing"
    /// Frog's pairing file, relative to the real home folder.
    public static let relativePath = "Library/Application Support/Frog/phone.json"
    static let maximumFileSize = 1_048_576

    public var macID: UUID
    public var phones: [PairedPhone]

    public init(macID: UUID, phones: [PairedPhone]) {
        self.macID = macID
        self.phones = phones
    }

    private struct Stored: Decodable {
        var macID: UUID
        var phones: [PairedPhone]
    }

    public enum DecodeError: Error, Equatable {
        case tooLarge
        case malformed
    }

    /// Decodes Frog's `phone.json`: `{"macID": …, "phones": [{"id", "name", "pairedAt"}]}`.
    public static func decode(_ data: Data) throws -> LegacyFrogPairings {
        guard data.count <= maximumFileSize else { throw DecodeError.tooLarge }
        guard let stored = try? PairingStore.decoder.decode(Stored.self, from: data) else { throw DecodeError.malformed }
        return LegacyFrogPairings(macID: stored.macID, phones: stored.phones)
    }

    /// The file under a home folder, or nil when it does not exist or cannot be used.
    public static func read(home: URL) -> LegacyFrogPairings? {
        let url = home.appendingPathComponent(relativePath)
        guard let data = try? PrivateFile.read(url, maximumBytes: maximumFileSize) else { return nil }
        return try? decode(data)
    }
}
