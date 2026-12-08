public import Foundation
import os
import Security

/// Where phone pairing secrets live: the login Keychain in the app, memory in tests and the demo.
public protocol SecretStore: Sendable {
    func read(phoneID: UUID) throws -> Data?
    func save(_ secret: Data, phoneID: UUID) throws
    func delete(phoneID: UUID) throws
}

/// Why a Keychain call failed, as far as the person can act on it. Never carries an item or a secret.
public enum KeychainError: Error, Equatable, LocalizedError {
    case locked
    case cancelled
    case denied
    case unavailable
    case other(OSStatus)

    public init(_ status: OSStatus) {
        switch status {
        case errSecInteractionNotAllowed: self = .locked
        case errSecUserCanceled: self = .cancelled
        case errSecAuthFailed: self = .denied
        case errSecNoSuchKeychain, errSecNoDefaultKeychain, errSecNotAvailable: self = .unavailable
        default: self = .other(status)
        }
    }

    public var errorDescription: String? {
        switch self {
        case .locked: "Your login keychain is locked. Unlock it and try again."
        case .cancelled: "Keychain access was cancelled. Try again and allow Frog Connect when macOS asks."
        case .denied: "macOS did not allow Frog Connect to use the Keychain. Try again, and allow it when macOS asks."
        case .unavailable: "No login keychain is available. Check it in Keychain Access, then try again."
        case .other(let status): "Keychain access failed (\(status)). Try again; if it keeps failing, check your login keychain in Keychain Access."
        }
    }
}

/// One generic password per phone, never synced, readable after first unlock.
public struct KeychainSecretStore: SecretStore {
    public let service: String
    public let label: String

    /// `<bundle id>.phone-pairing`, so a debug build never touches the installed app's items.
    public static func service(forBundleID bundleID: String) -> String { "\(bundleID).phone-pairing" }

    public init(service: String, label: String = "Frog Connect phone pairing") {
        self.service = service
        self.label = label
    }

    public func read(phoneID: UUID) throws -> Data? {
        var query = identity(phoneID)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw KeychainError(status) }
        return result as? Data
    }

    public func save(_ secret: Data, phoneID: UUID) throws {
        let query = identity(phoneID)
        let attributes: [String: Any] = [kSecValueData as String: secret]
        var status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var item = query
            item[kSecValueData as String] = secret
            item[kSecAttrLabel as String] = label
            item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(item as CFDictionary, nil)
            // A concurrent save may have created it between the update and the add.
            if status == errSecDuplicateItem { status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary) }
        }
        guard status == errSecSuccess else { throw KeychainError(status) }
    }

    public func delete(phoneID: UUID) throws {
        let status = SecItemDelete(identity(phoneID) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw KeychainError(status) }
    }

    private func identity(_ id: UUID) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: id.companionString,
         kSecAttrSynchronizable as String: false]
    }
}

/// Secrets in memory, for tests and the demo. Tests can make it fail like a Keychain that says no.
public final class InMemorySecretStore: SecretStore {
    private struct State {
        var secrets: [UUID: Data]
        var failingReads = 0
        var failingDeletes = 0
        var error = KeychainError.cancelled
        var reads = 0
    }

    private let state: OSAllocatedUnfairLock<State>
    public init(_ initial: [UUID: Data] = [:]) { state = OSAllocatedUnfairLock(initialState: State(secrets: initial)) }

    /// The next `reads` reads and `deletes` deletes throw `error`, as after Deny at a Keychain prompt.
    public func fail(reads: Int = 0, deletes: Int = 0, with error: KeychainError = .cancelled) {
        state.withLock { $0.failingReads = reads; $0.failingDeletes = deletes; $0.error = error }
    }

    /// How many reads were tried, failed ones included.
    public var readCount: Int { state.withLock { $0.reads } }

    public func read(phoneID: UUID) throws -> Data? {
        try state.withLock { state in
            state.reads += 1
            if state.failingReads > 0 { state.failingReads -= 1; throw state.error }
            return state.secrets[phoneID]
        }
    }

    public func save(_ secret: Data, phoneID: UUID) throws { state.withLock { $0.secrets[phoneID] = secret } }

    public func delete(phoneID: UUID) throws {
        try state.withLock { state in
            if state.failingDeletes > 0 { state.failingDeletes -= 1; throw state.error }
            state.secrets.removeValue(forKey: phoneID)
        }
    }

    /// Every stored phone ID, for checks that nothing was left behind.
    public var storedIDs: Set<UUID> { state.withLock { Set($0.secrets.keys) } }
}
