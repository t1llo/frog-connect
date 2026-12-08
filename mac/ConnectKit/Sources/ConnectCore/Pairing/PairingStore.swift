public import Foundation
import os
import Security

public struct PairedPhone: Codable, Identifiable, Equatable, Hashable, Sendable {
    public let id: UUID
    public var name: String
    public var pairedAt: Date

    public init(id: UUID, name: String, pairedAt: Date) {
        self.id = id; self.name = name; self.pairedAt = pairedAt
    }
}

public struct PairingSnapshot: Sendable, Equatable {
    public var macID: UUID
    public var phones: [PairedPhone]
    /// Whether the Mac ID is on disk yet. It is written when the first pairing code is shown.
    public var macIDPersisted: Bool
    /// Paired phones whose key is not in the registry, so they cannot connect until it is read.
    public var keyProblems: [UUID: KeyProblem]

    public init(macID: UUID, phones: [PairedPhone], macIDPersisted: Bool, keyProblems: [UUID: KeyProblem] = [:]) {
        self.macID = macID; self.phones = phones; self.macIDPersisted = macIDPersisted; self.keyProblems = keyProblems
    }
}

/// Why a paired phone's key is not available.
public enum KeyProblem: Sendable, Equatable {
    /// The Keychain refused or failed the read: access denied or cancelled at its prompt, a locked keychain
    /// at login. Reading again can work.
    case unreadable(KeychainError)
    /// The Keychain has no key for the phone; it has to be paired again.
    case missing
}

/// The secrets a session may try for a client, read synchronously by every connection. Holds the
/// stored secret of each paired phone and the pending pairing secret with its expiry.
public final class PairingRegistry: Sendable {
    private struct State {
        var secrets: [UUID: Data] = [:]
        var pending: Data?
        var pendingExpiresAt = Date.distantPast
    }

    private let state = OSAllocatedUnfairLock(initialState: State())

    public init() {}

    /// The stored secret first, then the pending one while it is valid. Empty for a stranger.
    public func candidates(for clientID: UUID, now: Date) -> [SecretCandidate] {
        state.withLock { state in
            var list: [SecretCandidate] = []
            if let stored = state.secrets[clientID] { list.append(SecretCandidate(secret: stored, isPending: false)) }
            if let pending = state.pending, now < state.pendingExpiresAt, pending != state.secrets[clientID] {
                list.append(SecretCandidate(secret: pending, isPending: true))
            }
            return list
        }
    }

    public func setPending(_ secret: Data?, expiresAt: Date?) {
        state.withLock {
            $0.pending = secret
            $0.pendingExpiresAt = secret == nil ? .distantPast : (expiresAt ?? .distantPast)
        }
    }

    public var hasPending: Bool { state.withLock { $0.pending != nil } }

    /// Uses up the pending secret for one pairing. True only while it is still the code on screen and
    /// unexpired; it is gone afterwards, so a code withdrawn, expired or already used pairs nothing, even
    /// for a client whose handshake came before that.
    public func consumePending(_ secret: Data, now: Date) -> Bool {
        state.withLock { state in
            guard let pending = state.pending, pending == secret, now < state.pendingExpiresAt else { return false }
            state.pending = nil
            state.pendingExpiresAt = .distantPast
            return true
        }
    }

    func setSecret(_ secret: Data?, for id: UUID) {
        state.withLock { $0.secrets[id] = secret }
    }

    func replaceSecrets(_ secrets: [UUID: Data]) {
        state.withLock { $0.secrets = secrets }
    }
}

/// Paired phones and this Mac's device ID. Names and IDs live in `pairings.json` (mode 0600); secrets
/// live in the `SecretStore`, never in the file. All file and Keychain work runs on this actor, away
/// from the main thread, where a Keychain prompt cannot hold up the interface.
public actor PairingStore {
    public static let fileName = "pairings.json"
    public static let fileVersion = 1
    static let maximumFileSize = 1_048_576

    private struct Stored: Codable {
        var version: Int?
        var macID: UUID
        var phones: [PairedPhone]
        /// Unpaired phones whose Keychain item could not be deleted yet; each launch tries again.
        var forgottenKeys: [UUID]?
    }

    public nonisolated let fileURL: URL
    public nonisolated let registry: PairingRegistry
    private let secrets: any SecretStore
    private var macID = UUID()
    private var phones: [PairedPhone] = []
    private var persisted = false
    private var keyProblems: [UUID: KeyProblem] = [:]
    private var forgottenKeys: [UUID] = []
    private static let log = Logger(subsystem: "frog-connect", category: "pairing")

    public init(fileURL: URL, secrets: any SecretStore, registry: PairingRegistry) {
        self.fileURL = fileURL
        self.secrets = secrets
        self.registry = registry
    }

    public static func defaultFile(in directory: URL) -> URL {
        directory.appendingPathComponent(fileName)
    }

    private var snapshot: PairingSnapshot {
        PairingSnapshot(macID: macID, phones: phones, macIDPersisted: persisted, keyProblems: keyProblems)
    }

    /// Reads the file and every phone's secret into the registry. A missing file is a fresh install; a
    /// damaged one is moved aside (never deleted) and Frog Connect starts unpaired.
    public func load() -> PairingSnapshot {
        do {
            if let data = try PrivateFile.read(fileURL, maximumBytes: Self.maximumFileSize) {
                let stored = try Self.decoder.decode(Stored.self, from: data)
                macID = stored.macID
                phones = stored.phones
                forgottenKeys = stored.forgottenKeys ?? []
                persisted = true
            }
        } catch {
            Self.log.error("Pairings file unusable, moved aside: \(String(describing: error), privacy: .public)")
            let aside = fileURL.deletingLastPathComponent().appendingPathComponent("pairings-damaged-\(Int(Date().timeIntervalSince1970)).json")
            try? FileManager.default.moveItem(at: fileURL, to: aside)
        }
        deleteForgottenKeys()
        keyProblems = [:]
        var loaded: [UUID: Data] = [:]
        for phone in phones {
            if let secret = readSecret(phone.id) { loaded[phone.id] = secret }
        }
        registry.replaceSecrets(loaded)
        return snapshot
    }

    /// Reads the keys that could not be read before, as after a Keychain prompt was denied or the keychain
    /// was locked at login. Each one read goes into the registry, so that phone's next connection works.
    /// `only` limits it to some phones.
    public func reloadSecrets(only ids: Set<UUID>? = nil) -> PairingSnapshot {
        for (id, problem) in keyProblems where problem != .missing && ids?.contains(id) ?? true {
            if let secret = readSecret(id) { registry.setSecret(secret, for: id) }
        }
        return snapshot
    }

    /// One phone's key, noting in `keyProblems` why there is none.
    private func readSecret(_ id: UUID) -> Data? {
        do {
            guard let secret = try secrets.read(phoneID: id) else {
                Self.log.error("A paired phone has no pairing key")
                keyProblems[id] = .missing
                return nil
            }
            keyProblems[id] = nil
            return secret
        } catch {
            Self.log.error("A pairing key could not be read: \(error.localizedDescription, privacy: .public)")
            keyProblems[id] = .unreadable(error as? KeychainError ?? .other(errSecInternalError))
            return nil
        }
    }

    /// Writes the Mac ID before a pairing code shows it, so the phone and the file always agree.
    public func ensureMacIDPersisted() throws -> PairingSnapshot {
        if !persisted { try persist() }
        return snapshot
    }

    /// Stores a newly paired phone; a known ID gets its new name and secret.
    public func save(id: UUID, name: String, secret: Data, at date: Date) throws -> PairingSnapshot {
        try secrets.save(secret, phoneID: id)
        registry.setSecret(secret, for: id)
        keyProblems[id] = nil
        forgottenKeys.removeAll { $0 == id }
        if let index = phones.firstIndex(where: { $0.id == id }) {
            phones[index].name = name
        } else {
            phones.append(PairedPhone(id: id, name: name, pairedAt: date))
        }
        try persist()
        return snapshot
    }

    /// The phone's own name, from its hello on each connect. Nil when nothing changed.
    public func rename(_ id: UUID, to name: String) -> PairingSnapshot? {
        guard !name.isEmpty, let index = phones.firstIndex(where: { $0.id == id }), phones[index].name != name else { return nil }
        phones[index].name = name
        try? persist()
        return snapshot
    }

    /// Forgets a phone. A key the Keychain will not delete now (locked, access denied) is noted in the file
    /// and deleted at a later launch, so unpairing never leaves a phone's key behind for good.
    public func remove(_ id: UUID) throws -> PairingSnapshot {
        do { try secrets.delete(phoneID: id) } catch {
            Self.log.error("A pairing key could not be deleted yet: \(error.localizedDescription, privacy: .public)")
            if !forgottenKeys.contains(id) { forgottenKeys.append(id) }
        }
        registry.setSecret(nil, for: id)
        keyProblems[id] = nil
        phones.removeAll { $0.id == id }
        try persist()
        return snapshot
    }

    /// Takes over another app's pairings: its Mac ID, phones and secrets. All or nothing: on any failure the
    /// new Keychain items are deleted again and this store is left as it was.
    public func adopt(macID newID: UUID, phones newPhones: [PairedPhone], secrets newSecrets: [UUID: Data]) throws -> PairingSnapshot {
        guard phones.isEmpty else { throw AdoptError.alreadyPaired }
        guard !newPhones.isEmpty, newPhones.allSatisfy({ newSecrets[$0.id]?.count == CompanionProtocol.secretLength }) else {
            throw AdoptError.nothingToAdopt
        }
        var written: [UUID] = []
        let previous = (macID, phones, persisted)
        do {
            for phone in newPhones {
                try secrets.save(newSecrets[phone.id]!, phoneID: phone.id)
                written.append(phone.id)
            }
            macID = newID
            phones = newPhones
            forgottenKeys.removeAll { id in newPhones.contains { $0.id == id } }
            try persist()
        } catch {
            for id in written { try? secrets.delete(phoneID: id) }
            (macID, phones, persisted) = previous
            throw error
        }
        var loaded: [UUID: Data] = [:]
        for phone in newPhones { loaded[phone.id] = newSecrets[phone.id] }
        registry.replaceSecrets(loaded)
        keyProblems = [:]
        return snapshot
    }

    public enum AdoptError: Error, Equatable, LocalizedError {
        case alreadyPaired
        case nothingToAdopt

        public var errorDescription: String? {
            switch self {
            case .alreadyPaired: "Frog Connect already has a paired phone."
            case .nothingToAdopt: "No paired phone with a readable key was found."
            }
        }
    }

    private func persist() throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        let stored = Stored(version: Self.fileVersion, macID: macID, phones: phones,
                            forgottenKeys: forgottenKeys.isEmpty ? nil : forgottenKeys)
        try PrivateFile.write(try encoder.encode(stored), to: fileURL)
        persisted = true
    }

    /// Deletes the keys of unpaired phones that the Keychain kept last time.
    private func deleteForgottenKeys() {
        guard !forgottenKeys.isEmpty else { return }
        let before = forgottenKeys
        forgottenKeys.removeAll { id in
            guard !phones.contains(where: { $0.id == id }) else { return true }
            do { try secrets.delete(phoneID: id); return true } catch { return false }
        }
        if forgottenKeys != before { try? persist() }
    }

    static let decoder: JSONDecoder = {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return decoder
    }()
}
