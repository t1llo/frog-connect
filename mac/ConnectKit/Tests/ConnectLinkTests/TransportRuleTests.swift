import ConnectCore
import Foundation
import Network
import os
import Testing
@testable import ConnectLink

/// Rule L1: nothing listens, advertises or asks for Bluetooth until a phone is paired or the pairing
/// sheet is open, and it all stops again after the last phone is unpaired.
@Suite("Transports (rule L1)")
@MainActor
struct TransportRuleTests {
    @Test func nothingRunsUntilTheSheetOpensAndItStopsWhenItCloses() async throws {
        let log = TransportLog()
        let fixture = LinkFixture(transports: log)
        await fixture.load()
        #expect(log.made.isEmpty, "No listener, advert or Bluetooth prompt at first launch")
        fixture.link.beginPairing()
        #expect(log.running.count == 1)
        #expect(fixture.link.transportsRunning)
        fixture.link.endPairing()
        try await eventually { log.made.first?.stopped == true }
        #expect(log.running.isEmpty)
        #expect(!fixture.link.transportsRunning)
    }

    @Test func aPairedPhoneKeepsThemRunningUntilItIsUnpaired() async throws {
        let log = TransportLog()
        let fixture = LinkFixture(transports: log)
        await fixture.load()
        let phone = try await fixture.pairPhone()
        fixture.link.endPairing()
        #expect(log.running.count == 1, "The sheet closed, but a phone is paired")

        // The app opens again with that phone: the transports start at load.
        let store = PairingStore(fileURL: fixture.folder.appendingPathComponent(PairingStore.fileName), secrets: fixture.secrets,
                                 registry: PairingRegistry())
        let relaunchLog = TransportLog()
        let relaunched = PhoneLink(environment: .test, pairingStore: store, files: FolderFileStore(folder: fixture.downloads),
                                   macName: "Test Mac", timers: false, transports: relaunchLog.factory)
        #expect(relaunchLog.made.isEmpty)
        await relaunched.load()
        #expect(relaunchLog.running.map(\.macID) == [try #require(fixture.link.macID)])

        await fixture.link.unpair(phone.id)
        try await eventually { log.running.isEmpty && log.made.allSatisfy(\.stopped) }
    }

    @Test func movingFromFrogRestartsThemUnderFrogsMacID() async throws {
        let log = TransportLog()
        let fixture = LinkFixture(transports: log)
        await fixture.load()
        fixture.link.beginPairing()
        let first = try #require(log.running.first)
        let frogMacID = UUID(uuidString: "00000000-0000-4000-8000-000000000002")!
        let phoneID = UUID(uuidString: "00000000-0000-4000-8000-0000000000b1")!
        let legacy = LegacyFrogPairings(macID: frogMacID, phones: [PairedPhone(id: phoneID, name: "Test phone", pairedAt: fixture.clock.now)])
        try await fixture.link.adopt(legacy, secrets: [phoneID: Data(repeating: 9, count: CompanionProtocol.secretLength)])
        try await eventually { log.running.map(\.macID) == [frogMacID] }
        #expect(first.stopped)
    }

    @Test func aNewSetStartsOnlyOnceTheOldOneLetGoOfThePort() async throws {
        let log = TransportLog()
        let fixture = LinkFixture(transports: log)
        await fixture.load()
        fixture.link.beginPairing()
        log.holdStops = true
        fixture.link.endPairing()
        fixture.link.beginPairing()
        #expect(log.made.count == 2)
        try await Task.sleep(for: .milliseconds(50))
        #expect(!log.made[1].started, "The old listener still holds the port")
        log.releaseStops()
        try await eventually { log.made[1].started }
    }

    @Test func eventsFromAStoppedSetAreDropped() async throws {
        let log = TransportLog()
        let fixture = LinkFixture(transports: log)
        await fixture.load()
        fixture.link.beginPairing()
        let old = try #require(log.made.first)
        fixture.link.endPairing()
        fixture.link.beginPairing()
        try await eventually { log.made.count == 2 && log.made[1].started }
        let current = log.made[1]
        current.events.listener(.listening(port: 50_000, fallback: true), portTaken: true)
        current.events.bluetooth(.on)
        try await eventually { fixture.link.listener.port == 50_000 }

        // Late news from the stopped set, as from a listener whose cancel was still under way.
        old.events.listener(.stopped, portTaken: false)
        old.events.bluetooth(.off)
        let pipe = MemoryPipe()
        old.events.accept(pipe)
        try await eventually { pipe.isClosed }
        #expect(fixture.link.listener == .listening(port: 50_000, fallback: true))
        #expect(fixture.link.bluetooth == .on)
    }

    @Test func pairAPhoneBeforeTheLoadShowsTheCodeOnceLoaded() async throws {
        let fixture = LinkFixture()
        fixture.link.beginPairing()
        #expect(!fixture.link.pairing.isShowing)
        await fixture.load()
        #expect(fixture.link.pairing.isShowing, "The sheet that opened meanwhile gets its code")
        try await eventually { fixture.link.pairingURL != nil }

        let cancelled = LinkFixture()
        cancelled.link.beginPairing()
        cancelled.link.endPairing()
        await cancelled.load()
        #expect(!cancelled.link.pairing.isActive)
    }
}

/// TCPServer on real sockets: falling back when the port is taken, and letting go of it on stop.
@Suite("TCP listener", .serialized)
struct TCPServerTests {
    /// Collects the listener states a server reports.
    final class States: Sendable {
        private let list = OSAllocatedUnfairLock(initialState: [(ListenerState, Bool)]())
        func add(_ state: ListenerState, taken: Bool) { list.withLock { $0.append((state, taken)) } }
        var listening: (port: UInt16, fallback: Bool, taken: Bool)? {
            list.withLock { list in
                for (state, taken) in list.reversed() {
                    if case let .listening(port, fallback) = state { return (port, fallback, taken) }
                }
                return nil
            }
        }
    }

    private func server(port: UInt16, states: States) -> TCPServer {
        TCPServer(macID: UUID(), port: port, advertise: false, loopbackOnly: true) { event in
            if case let .state(state, taken) = event { states.add(state, taken: taken) }
        }
    }

    private func waitForListening(_ states: States) async throws -> (port: UInt16, fallback: Bool, taken: Bool) {
        let deadline = ContinuousClock.now + .seconds(5)
        while true {
            if let listening = states.listening { return listening }
            if ContinuousClock.now > deadline { throw TimedOut() }
            try await Task.sleep(for: .milliseconds(5))
        }
    }

    @Test func aTakenPortFallsBackToAnotherAndSaysSo() async throws {
        // Another app holds the port first.
        let holderStates = States()
        let holder = server(port: 0, states: holderStates)
        await holder.start()
        let taken = try await waitForListening(holderStates).port

        let states = States()
        let fallback = server(port: taken, states: states)
        await fallback.start()
        let listening = try await waitForListening(states)
        #expect(listening.port != taken)
        #expect(listening.fallback, "Phones find it through Bonjour")
        #expect(listening.taken, "Which conflict detection reads as another phone server")
        await fallback.stop()
        await holder.stop()
    }

    @Test func aStoppedServerHasLetGoOfItsPort() async throws {
        let firstStates = States()
        let first = server(port: 0, states: firstStates)
        await first.start()
        let port = try await waitForListening(firstStates).port
        await first.stop()

        // Bound again at once, as transports that restart after an unpair and a new code.
        let againStates = States()
        let again = server(port: port, states: againStates)
        await again.start()
        let listening = try await waitForListening(againStates)
        #expect(listening.port == port)
        #expect(!listening.fallback)
        await again.stop()
    }
}
