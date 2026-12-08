import Foundation
import Testing
@testable import ConnectCore

func temporaryFolder(_ name: String = #function) -> URL {
    FileManager.default.temporaryDirectory
        .appendingPathComponent("frog-connect-tests-\(UUID().uuidString)", isDirectory: true)
}

@Suite("Pairing code")
struct PairingCodeTests {
    let start = Date(timeIntervalSince1970: 10_000)
    let macID = UUID()
    let secret = CompanionBytes.random(count: 32)

    @Test func expiresAtExactlyTenMinutes() {
        var code = PairingCodeSession()
        code.begin(secret: secret, now: start)
        #expect(code.pendingSecret(now: start + 599) == secret)
        code.tick(now: start + 599)
        #expect(code.isShowing)
        #expect(code.pendingSecret(now: start + 600) == nil, "Not valid at 600 s even before the tick")
        code.tick(now: start + 600)
        #expect(code.state == .expired)
        #expect(code.url(macID: macID, macName: "Mac", port: nil, hosts: []) == nil)
    }

    @Test func noSecretAfterCancelOrSuccess() {
        var code = PairingCodeSession()
        code.begin(secret: secret, now: start)
        code.didPair(phoneName: "Test phone")
        #expect(code.state == .paired(phoneName: "Test phone"))
        #expect(code.pendingSecret(now: start) == nil)
        code.begin(secret: secret, now: start)
        code.cancel()
        #expect(code.state == .idle)
        #expect(code.pendingSecret(now: start) == nil)
    }

    @Test func urlKeepsItsSecretAcrossPortAndHostChanges() throws {
        var code = PairingCodeSession()
        code.begin(secret: secret, now: start)
        let firstText = try #require(code.url(macID: macID, macName: "Mac", port: nil, hosts: []))
        let secondText = try #require(code.url(macID: macID, macName: "Mac", port: 50_000, hosts: ["192.0.2.10"]))
        let first = try #require(CompanionPairingURL(string: firstText))
        let second = try #require(CompanionPairingURL(string: secondText))
        #expect(first.port == CompanionProtocol.defaultTCPPort, "47321 while not listening yet")
        #expect(second.port == 50_000)
        #expect(second.hosts == ["192.0.2.10"])
        #expect(first.secret == secret && second.secret == secret)
        #expect(first.macID == macID)
    }
}

@Suite("Pairing registry")
struct PairingRegistryTests {
    @Test func storedFirstThenPendingUntilExpiry() {
        let registry = PairingRegistry()
        let phone = UUID()
        let stored = Data(repeating: 1, count: 32)
        let pending = Data(repeating: 2, count: 32)
        let now = Date()
        #expect(registry.candidates(for: phone, now: now).isEmpty)
        registry.setSecret(stored, for: phone)
        registry.setPending(pending, expiresAt: now + 10)
        #expect(registry.candidates(for: phone, now: now) == [.init(secret: stored, isPending: false), .init(secret: pending, isPending: true)])
        #expect(registry.candidates(for: UUID(), now: now) == [.init(secret: pending, isPending: true)])
        #expect(registry.candidates(for: UUID(), now: now + 10).isEmpty, "Expired")
        registry.setPending(nil, expiresAt: nil)
        #expect(registry.candidates(for: phone, now: now) == [.init(secret: stored, isPending: false)])
    }

    @Test func thePendingSecretPairsOnce() {
        let registry = PairingRegistry()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let pending = Data(repeating: 2, count: 32)
        registry.setPending(pending, expiresAt: now + 10)
        #expect(!registry.consumePending(Data(repeating: 3, count: 32), now: now), "Another secret")
        #expect(!registry.consumePending(pending, now: now + 10), "Expired")
        #expect(registry.consumePending(pending, now: now))
        #expect(!registry.consumePending(pending, now: now), "Already used")
        #expect(!registry.hasPending)
        #expect(registry.candidates(for: UUID(), now: now).isEmpty)
        registry.setPending(pending, expiresAt: now + 10)
        registry.setPending(nil, expiresAt: nil)
        #expect(!registry.consumePending(pending, now: now), "Withdrawn")
    }
}

@Suite("Pairing store")
struct PairingStoreTests {
    let secret = Data((1...32).map { UInt8($0) })

    @Test func phonesPersistAndSecretsStayOutOfTheFile() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = PairingStore.defaultFile(in: folder)
        let secrets = InMemorySecretStore()
        let store = PairingStore(fileURL: file, secrets: secrets, registry: PairingRegistry())
        let first = await store.load()
        #expect(first.phones.isEmpty)
        #expect(!first.macIDPersisted)
        #expect(!FileManager.default.fileExists(atPath: file.path), "Nothing is written before a code is shown")
        let phoneID = UUID()
        _ = try await store.save(id: phoneID, name: "Test phone", secret: secret, at: Date(timeIntervalSince1970: 0))

        let registry = PairingRegistry()
        let reloaded = await PairingStore(fileURL: file, secrets: secrets, registry: registry).load()
        #expect(reloaded.macID == first.macID, "The Mac keeps its device ID")
        #expect(reloaded.phones.map(\.name) == ["Test phone"])
        #expect(registry.candidates(for: phoneID, now: Date()) == [.init(secret: secret, isPending: false)])

        let text = try String(contentsOf: file, encoding: .utf8)
        #expect(!text.contains(CompanionBytes.base64URL(secret)))
        #expect(!text.contains(secret.base64EncodedString()))
        #expect(!text.contains(CompanionBytes.hex(secret)))
        #expect(text.contains("\"version\" : 1"))

        let attributes = try FileManager.default.attributesOfItem(atPath: file.path)
        #expect((attributes[.posixPermissions] as? Int) == 0o600)
        let folderAttributes = try FileManager.default.attributesOfItem(atPath: folder.path)
        #expect((folderAttributes[.posixPermissions] as? Int) == 0o700)

        _ = try await store.remove(phoneID)
        #expect(try secrets.read(phoneID: phoneID) == nil)
        #expect(await PairingStore(fileURL: file, secrets: secrets, registry: PairingRegistry()).load().phones.isEmpty)
    }

    @Test func macIDIsWrittenWhenTheFirstCodeIsShown() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = PairingStore.defaultFile(in: folder)
        let store = PairingStore(fileURL: file, secrets: InMemorySecretStore(), registry: PairingRegistry())
        let first = await store.load()
        let persisted = try await store.ensureMacIDPersisted()
        #expect(persisted.macIDPersisted)
        #expect(persisted.macID == first.macID)
        #expect(await PairingStore(fileURL: file, secrets: InMemorySecretStore(), registry: PairingRegistry()).load().macID == first.macID)
    }

    @Test func repairingUpdatesNameAndSecret() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let secrets = InMemorySecretStore()
        let registry = PairingRegistry()
        let store = PairingStore(fileURL: PairingStore.defaultFile(in: folder), secrets: secrets, registry: registry)
        _ = await store.load()
        let id = UUID()
        _ = try await store.save(id: id, name: "Old", secret: secret, at: Date())
        let newSecret = Data(repeating: 9, count: 32)
        let snapshot = try await store.save(id: id, name: "New", secret: newSecret, at: Date())
        #expect(snapshot.phones.map(\.name) == ["New"])
        #expect(try secrets.read(phoneID: id) == newSecret)
        #expect(registry.candidates(for: id, now: Date()).first?.secret == newSecret)
        #expect(await store.rename(id, to: "New") == nil, "Same name: nothing to do")
        #expect(await store.rename(id, to: "Renamed")?.phones.first?.name == "Renamed")
    }

    @Test func aKeyTheKeychainRefusedIsNotedAndReadAgain() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = PairingStore.defaultFile(in: folder)
        let secrets = InMemorySecretStore()
        let id = UUID(), gone = UUID()
        let first = PairingStore(fileURL: file, secrets: secrets, registry: PairingRegistry())
        _ = await first.load()
        _ = try await first.save(id: id, name: "Test phone", secret: secret, at: Date(timeIntervalSince1970: 0))
        _ = try await first.save(id: gone, name: "Other phone", secret: secret, at: Date(timeIntervalSince1970: 0))
        try secrets.delete(phoneID: gone)

        // The app opens again; macOS asks for the Keychain and the person clicks Deny.
        secrets.fail(reads: 1, with: .denied)
        let registry = PairingRegistry()
        let store = PairingStore(fileURL: file, secrets: secrets, registry: registry)
        let loaded = await store.load()
        #expect(loaded.phones.count == 2, "Still paired")
        #expect(loaded.keyProblems == [id: .unreadable(.denied), gone: .missing])
        #expect(registry.candidates(for: id, now: Date()).isEmpty)

        let reloaded = await store.reloadSecrets()
        #expect(reloaded.keyProblems == [gone: .missing], "A missing key needs a new pairing, not another read")
        #expect(registry.candidates(for: id, now: Date()) == [.init(secret: secret, isPending: false)])
        _ = try await store.remove(gone)
        #expect(await store.reloadSecrets().keyProblems.isEmpty)
    }

    @Test func aKeyTheKeychainWouldNotDeleteIsDeletedAtTheNextLaunch() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = PairingStore.defaultFile(in: folder)
        let secrets = InMemorySecretStore()
        let store = PairingStore(fileURL: file, secrets: secrets, registry: PairingRegistry())
        _ = await store.load()
        let id = UUID()
        _ = try await store.save(id: id, name: "Test phone", secret: secret, at: Date(timeIntervalSince1970: 0))

        secrets.fail(deletes: 1, with: .locked)
        #expect(try await store.remove(id).phones.isEmpty, "Unpaired all the same")
        #expect(secrets.storedIDs == [id], "The Keychain kept the key this time")
        #expect(try String(contentsOf: file, encoding: .utf8).contains(id.uuidString))

        let relaunched = await PairingStore(fileURL: file, secrets: secrets, registry: PairingRegistry()).load()
        #expect(relaunched.phones.isEmpty)
        #expect(secrets.storedIDs.isEmpty, "Deleted at the next launch")
        #expect(!(try String(contentsOf: file, encoding: .utf8)).contains(id.uuidString), "and no longer noted")
    }

    @Test func damagedFileIsMovedAsideNotDeleted() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = PairingStore.defaultFile(in: folder)
        try Data("not json".utf8).write(to: file)
        let snapshot = await PairingStore(fileURL: file, secrets: InMemorySecretStore(), registry: PairingRegistry()).load()
        #expect(snapshot.phones.isEmpty)
        let names = try FileManager.default.contentsOfDirectory(atPath: folder.path)
        #expect(names.contains { $0.hasPrefix("pairings-damaged-") })
    }

    @Test func adoptIsAllOrNothing() async throws {
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let secrets = InMemorySecretStore()
        let registry = PairingRegistry()
        let store = PairingStore(fileURL: PairingStore.defaultFile(in: folder), secrets: secrets, registry: registry)
        _ = await store.load()
        let phone = PairedPhone(id: UUID(), name: "Test phone", pairedAt: Date(timeIntervalSince1970: 0))
        let legacyMac = UUID()
        await #expect(throws: PairingStore.AdoptError.nothingToAdopt) {
            try await store.adopt(macID: legacyMac, phones: [phone], secrets: [:])
        }
        let adopted = try await store.adopt(macID: legacyMac, phones: [phone], secrets: [phone.id: secret])
        #expect(adopted.macID == legacyMac)
        #expect(adopted.phones == [phone])
        #expect(registry.candidates(for: phone.id, now: Date()).first?.secret == secret)
        await #expect(throws: PairingStore.AdoptError.alreadyPaired) {
            try await store.adopt(macID: UUID(), phones: [phone], secrets: [phone.id: secret])
        }
    }
}
