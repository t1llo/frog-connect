public import ConnectCore
public import Foundation
public import Observation
import os

/// The phone connection as a whole: paired phones, live connections, pairing, what goes out and what
/// comes in. Everything the interface shows lives here, on the main actor; the work itself (sealing,
/// reading files, the Keychain, saving) happens on other actors.
///
/// Transports run only while a phone is paired or the pairing sheet is open, so nothing listens,
/// advertises or asks for a permission before the person pairs a phone.
@MainActor
@Observable
public final class PhoneLink {
    /// TCP connections that may wait for their hello at once.
    public static let maxPendingConnections = 8

    public let environment: LinkEnvironment
    public private(set) var isLoaded = false
    public private(set) var macID: UUID?
    public private(set) var macName: String
    public private(set) var phones: [PairedPhone] = []
    public private(set) var phoneStates: [UUID: PhoneConnectionState] = [:]
    /// Paired phones that cannot connect because their key could not be read from the Keychain.
    public private(set) var keyProblems: [UUID: KeyProblem] = [:]
    public private(set) var recents = RecentLog()
    public private(set) var pairing = PairingCodeSession()
    /// The QR text while a code is shown and the Mac ID is on disk.
    public private(set) var pairingURL: String?
    public private(set) var pairingHosts: [String] = []
    public private(set) var bluetooth: BluetoothAvailability = .unknown
    public private(set) var listener: ListenerState = .stopped
    public private(set) var conflict: ConflictRules.Conflict?
    /// The last thing that went wrong, in one sentence, for the window.
    public var lastError: String?
    public var settings = LinkSettings()
    /// Whether the Frog app is running, from the app's workspace watch; part of conflict detection.
    public var frogRunning = false { didSet { if frogRunning != oldValue { evaluateConflict() } } }
    /// Frog's Mac ID from its pairing file, when it has one; part of conflict detection.
    public var legacyMacID: UUID? { didSet { evaluateConflict() } }

    @ObservationIgnored public weak var clipboard: (any ClipboardSink)?
    @ObservationIgnored public weak var notifier: (any LinkNotifier)?
    @ObservationIgnored public let pairingStore: PairingStore
    @ObservationIgnored public let now: @Sendable () -> Date
    @ObservationIgnored private let files: any ReceivedFileStore
    @ObservationIgnored private let timers: Bool
    @ObservationIgnored private let computerName: @Sendable () async -> String
    @ObservationIgnored private let addresses: @Sendable () async -> [String]
    @ObservationIgnored private var connections: [UUID: Connection] = [:]
    @ObservationIgnored private var outbox = Outbox()
    @ObservationIgnored private var received = ReceivedClipLog()
    /// Received clips being saved right now, by lowercased ID.
    @ObservationIgnored private var saving: [String: Task<SessionConnection.ReceiveResult, Never>] = [:]
    @ObservationIgnored private var macIDPersisted = false
    @ObservationIgnored private var pairingTimer: Task<Void, Never>?
    @ObservationIgnored private let makeTransports: (@MainActor @Sendable (UUID, TransportEvents) -> any LinkTransports)?
    @ObservationIgnored private var transports: (any LinkTransports)?
    /// Counts transport sets, so events from a stopped one are dropped.
    @ObservationIgnored private var transportGeneration = 0
    /// The last stop, until the set it stopped let go of the TCP port.
    @ObservationIgnored private var stopping: Task<Void, Never>?
    @ObservationIgnored private var stopCount = 0
    /// Pair a Phone… came before the pairings were loaded; the code shows once they are.
    @ObservationIgnored private var pairingRequested = false
    @ObservationIgnored private var serviceName: String?
    @ObservationIgnored private var discovered: [DiscoveredServer] = []
    @ObservationIgnored private var portTaken = false
    @ObservationIgnored private var anyConnected = false
    @ObservationIgnored private var keyBackoff = RetryBackoff()
    @ObservationIgnored private var keyReloadRunning = false
    private static let log = Logger(subsystem: "frog-connect", category: "link")

    private struct Connection {
        let connection: SessionConnection
        let transport: CompanionTransport
        var peerID: UUID?
        var peerName = ""
        var established = false
    }

    /// - Parameters:
    ///   - timers: runs the connections' and the pairing code's timers; tests turn them off and tick by hand.
    ///   - computerName: this Mac's name, read once at load (off the main thread in the app).
    ///   - addresses: the IPv4 addresses for the pairing code.
    ///   - transports: makes the transports for a Mac ID; the real ones when `.live` and nil, none otherwise.
    public init(environment: LinkEnvironment, pairingStore: PairingStore, files: any ReceivedFileStore,
                macName: String = "",
                now: @escaping @Sendable () -> Date = Date.init,
                timers: Bool = true,
                computerName: @escaping @Sendable () async -> String = { "Mac" },
                addresses: @escaping @Sendable () async -> [String] = { await LinkWork.currentAddresses() },
                transports: (@MainActor @Sendable (UUID, TransportEvents) -> any LinkTransports)? = nil) {
        self.environment = environment
        if let transports {
            makeTransports = transports
        } else if environment == .live {
            makeTransports = { @MainActor @Sendable macID, events in LiveTransports(macID: macID, events: events) }
        } else {
            makeTransports = nil
        }
        self.pairingStore = pairingStore
        self.files = files
        self.macName = macName
        self.now = now
        self.timers = timers
        self.computerName = computerName
        self.addresses = addresses
    }

    // MARK: Status

    public var status: LinkStatus {
        LinkStatus(phones: phones.map { LinkStatus.Phone(name: $0.name, state: phoneStates[$0.id] ?? .offline) },
                   pairing: pairing.isShowing, attention: attention)
    }

    /// Why the menu bar shows the attention icon: a conflict, a key that cannot be read, or no way for a
    /// phone to reach this Mac.
    public var attention: String? {
        if let conflict { return conflict.menuTitle }
        if !keyProblems.isEmpty { return "A phone's pairing key can't be read" }
        if transportsRunning, listener.isUnavailable, bluetooth.isUnavailable { return "Wi-Fi and Bluetooth are unavailable" }
        return nil
    }

    public var transportsRunning: Bool { transports != nil }

    public func state(of phoneID: UUID) -> PhoneConnectionState { phoneStates[phoneID] ?? .offline }

    public var hasConnectedPhone: Bool { phoneStates.values.contains { $0.isConnected } }

    public var connectedPhoneNames: [String] {
        phones.filter { phoneStates[$0.id]?.isConnected == true }.map(\.name)
    }

    // MARK: Lifecycle

    /// Reads the pairings (and with them the Keychain) off the main thread, then starts the transports
    /// if a phone is paired. A known phone never meets an empty registry.
    public func load() async {
        guard !isLoaded else { return }
        if macName.isEmpty { macName = await computerName() }
        let snapshot = await pairingStore.load()
        apply(snapshot)
        isLoaded = true
        updateTransports()
        if pairingRequested {
            pairingRequested = false
            beginPairing()
        }
    }

    /// Closes every connection and stops the transports.
    public func shutdown() async {
        endPairing()
        let all = connections.values.map(\.connection)
        for connection in all { await connection.close(.local("Frog Connect quit")) }
        stopTransports()
        await stopping?.value
    }

    private func apply(_ snapshot: PairingSnapshot) {
        macID = snapshot.macID
        macIDPersisted = snapshot.macIDPersisted
        if phones != snapshot.phones { phones = snapshot.phones }
        if keyProblems != snapshot.keyProblems { keyProblems = snapshot.keyProblems }
        refreshStates()
    }

    // MARK: Pairing keys

    /// Reads again the pairing keys the Keychain refused, as the window's Try Again does: after a denied
    /// Keychain prompt, or a keychain that was locked when Frog Connect opened at login.
    public func retryKeys() async {
        keyBackoff = RetryBackoff()
        await reloadKeys(only: nil)
    }

    private func reloadKeys(only ids: Set<UUID>?) async {
        guard isLoaded, !keyReloadRunning else { return }
        keyReloadRunning = true
        let snapshot = await pairingStore.reloadSecrets(only: ids)
        keyReloadRunning = false
        apply(snapshot)
        let stillUnreadable = snapshot.keyProblems.contains { id, problem in
            problem != .missing && ids?.contains(id) ?? true
        }
        if stillUnreadable { keyBackoff.failed(at: now()) } else { keyBackoff = RetryBackoff() }
    }

    // MARK: Transports

    /// Rule L1: transports run while a phone is paired or the pairing sheet is open, and only then.
    private func updateTransports() {
        let shouldRun = makeTransports != nil && isLoaded && (!phones.isEmpty || pairing.isActive)
        if shouldRun, transports == nil, let macID, let makeTransports {
            transportGeneration += 1
            let started = makeTransports(macID, TransportEvents(generation: transportGeneration, link: self))
            transports = started
            listener = .starting
            if let previous = stopping {
                // The set before still holds the port; a listener started now would fall back to another one.
                Task { [weak self] in
                    await previous.value
                    guard let self, self.transports === started else { return }
                    started.start()
                }
            } else {
                started.start()
            }
        } else if !shouldRun, transports != nil {
            stopTransports()
        }
    }

    /// Whether events from this transport set still count.
    func isCurrentTransports(_ generation: Int) -> Bool {
        transports != nil && generation == transportGeneration
    }

    private func stopTransports() {
        if let old = transports {
            transports = nil
            transportGeneration += 1
            stopCount += 1
            let count = stopCount, previous = stopping
            stopping = Task { [weak self] in
                await previous?.value
                await old.stop()
                if let self, self.stopCount == count { self.stopping = nil }
            }
        }
        listener = .stopped
        bluetooth = .unknown
        serviceName = nil
        discovered = []
        portTaken = false
        for record in connections.values {
            let connection = record.connection
            Task { await connection.close(.local("stopped")) }
        }
        evaluateConflict()
    }

    func listenerChanged(_ state: ListenerState, portTaken taken: Bool) {
        guard transports != nil else { return }
        let portChanged = state.port != listener.port
        listener = state
        if taken != portTaken { portTaken = taken; evaluateConflict() }
        if portChanged { refreshPairingURL() }
    }

    func bluetoothChanged(_ availability: BluetoothAvailability) {
        guard transports != nil else { return }
        bluetooth = availability
    }

    func serviceRegistered(_ name: String?) {
        serviceName = name
        evaluateConflict()
    }

    func serversChanged(_ servers: [DiscoveredServer]) {
        discovered = servers
        evaluateConflict()
    }

    /// A network came or went: new addresses for a code on screen.
    func networkChanged() {
        refreshPairingURL()
    }

    private func evaluateConflict() {
        guard let macID else { conflict = nil; return }
        let found = transports == nil && !frogRunning ? nil : ConflictRules.detect(
            frogRunning: frogRunning, portTaken: portTaken, servers: discovered, ownName: serviceName, ownID: macID,
            legacyMacID: legacyMacID, computerName: macName)
        if found != conflict { conflict = found }
    }

    // MARK: Pairing

    /// Shows a new pairing code. The Mac ID is written first, so the code never names an ID the Mac forgets.
    public func beginPairing() {
        guard isLoaded else { pairingRequested = true; return }
        let secret = CompanionBytes.random(count: CompanionProtocol.secretLength)
        pairing.begin(secret: secret, now: now())
        pairingStore.registry.setPending(secret, expiresAt: pairing.expiresAt)
        pairingURL = nil
        lastError = nil
        updateTransports()
        startPairingTimer()
        if macIDPersisted {
            refreshPairingURL()
        } else {
            Task {
                do {
                    let snapshot = try await pairingStore.ensureMacIDPersisted()
                    macIDPersisted = snapshot.macIDPersisted
                    refreshPairingURL()
                } catch {
                    lastError = error.localizedDescription
                }
            }
        }
    }

    /// Hides the code and forgets its secret.
    public func endPairing() {
        pairingRequested = false
        pairing.cancel()
        pairingStore.registry.setPending(nil, expiresAt: nil)
        pairingURL = nil
        pairingTimer?.cancel()
        pairingTimer = nil
        updateTransports()
    }

    /// Expires the code once its ten minutes are up; the timer calls it every second.
    public func tickPairing() {
        let wasShowing = pairing.isShowing
        pairing.tick(now: now())
        if wasShowing, !pairing.isShowing {
            pairingStore.registry.setPending(nil, expiresAt: nil)
            pairingURL = nil
            pairingTimer?.cancel()
            pairingTimer = nil
            refreshStates()
        }
    }

    private func startPairingTimer() {
        pairingTimer?.cancel()
        guard timers else { return }
        pairingTimer = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1), tolerance: .milliseconds(250))
                guard let self, !Task.isCancelled else { return }
                self.tickPairing()
            }
        }
    }

    private func refreshPairingURL() {
        guard pairing.isShowing, macIDPersisted, macID != nil else { return }
        let addresses = self.addresses
        Task {
            let hosts = await addresses()
            guard pairing.isShowing, let macID else { return }
            pairingHosts = hosts
            let url = pairing.url(macID: macID, macName: macName, port: listener.port, hosts: hosts)
            if url != pairingURL { pairingURL = url }
        }
    }

    // MARK: Phones

    public func unpair(_ phoneID: UUID) async {
        let live = connections.values.filter { $0.peerID == phoneID }.map(\.connection)
        for connection in live { await connection.sendUnpairAndClose() }
        await forget(phoneID)
    }

    private func forget(_ phoneID: UUID) async {
        do {
            apply(try await pairingStore.remove(phoneID))
        } catch {
            lastError = error.localizedDescription
            Self.log.error("Could not forget a phone: \(error.localizedDescription, privacy: .public)")
        }
        outbox.forget(phone: phoneID)
        for record in connections.values where record.peerID == phoneID {
            let connection = record.connection
            Task { await connection.close(.local("forgotten")) }
        }
        refreshStates()
        refreshSentStatuses()
        updateTransports()
    }

    // MARK: Move from Frog

    /// Takes over the Frog app's pairings, so its phones reconnect without a new code: they know this Mac by
    /// Frog's Mac ID and their secrets. Only while no phone is paired here; a code on screen is withdrawn.
    public func adopt(_ legacy: LegacyFrogPairings, secrets: [UUID: Data]) async throws {
        guard isLoaded, phones.isEmpty else { throw PairingStore.AdoptError.alreadyPaired }
        if pairing.isActive { endPairing() }
        let snapshot = try await pairingStore.adopt(macID: legacy.macID, phones: legacy.phones, secrets: secrets)
        // Anything running still speaks for the old ID.
        if transports != nil { stopTransports() }
        apply(snapshot)
        legacyMacID = legacy.macID
        updateTransports()
    }

    // MARK: Connections

    /// Takes a new connection from a transport, or from a test.
    public func accept(_ pipe: any BytePipe) {
        guard isLoaded, let macID, environment != .demo else { pipe.close(); return }
        guard connections.values.filter({ !$0.established }).count < Self.maxPendingConnections else {
            Self.log.info("Refusing a connection: too many waiting for their hello")
            pipe.close()
            return
        }
        let registry = pairingStore.registry
        let now = self.now
        let connection = SessionConnection(pipe: pipe, localID: macID, localName: macName,
                                           candidates: { registry.candidates(for: $0, now: now()) },
                                           delegate: self, now: now, tickInterval: timers ? .seconds(1) : nil)
        connections[connection.id] = Connection(connection: connection, transport: pipe.transport)
        Task.detached(priority: .userInitiated) { await connection.run() }
    }

    /// Wi-Fi before Bluetooth.
    private func bestConnection(for phoneID: UUID) -> (id: UUID, record: Connection)? {
        let live = connections.filter { $0.value.established && $0.value.peerID == phoneID }
        if let tcp = live.first(where: { $0.value.transport == .tcp }) { return (tcp.key, tcp.value) }
        return live.first.map { ($0.key, $0.value) }
    }

    private func refreshStates() {
        var states: [UUID: PhoneConnectionState] = [:]
        for record in connections.values {
            guard let peer = record.peerID else { continue }
            let state: PhoneConnectionState = record.established ? (record.transport == .tcp ? .wifi : .bluetooth) : .connecting
            if let current = states[peer], current.rank >= state.rank { continue }
            states[peer] = state
        }
        let known = Set(phones.map(\.id))
        states = states.filter { known.contains($0.key) }
        if states != phoneStates { phoneStates = states }
        let connected = states.values.contains { $0.isConnected }
        if connected != anyConnected {
            anyConnected = connected
            clipboard?.phoneConnectivityChanged(anyConnected: connected)
        }
    }

    // MARK: Sending

    /// A new copy from the clipboard watcher.
    public func clipboardDidCopy(_ copy: ClipboardCopy) {
        guard isLoaded, settings.autoSend, !phones.isEmpty else { return }
        dispatch(OutgoingClip(copy))
    }

    /// Sends what was on the clipboard when the person asked.
    public func send(_ snapshot: ClipboardRules.Snapshot) async -> ClipboardRules.Outcome {
        switch snapshot {
        case .files(let urls): return await sendFiles(urls)
        case .copy(let copy):
            let reached = dispatch(OutgoingClip(copy))
            return reached.isEmpty ? .noPhoneConnected : .sent(to: RecentLog.sentPeerLabel(connected: reached, paired: []))
        case .secret: return .refusedSecret
        case .empty: return .nothingToSend
        }
    }

    /// Sends files, one clip each; folders and files over 200 MB are left out.
    public func sendFiles(_ urls: [URL]) async -> ClipboardRules.Outcome {
        let clips = await LinkWork.fileClips(urls)
        guard !clips.isEmpty else { return .noUsableFiles }
        var reached: [String] = []
        for clip in clips { reached = dispatch(clip) }
        return reached.isEmpty ? .noPhoneConnected
            : .sendingFiles(count: clips.count, to: RecentLog.sentPeerLabel(connected: reached, paired: []))
    }

    /// Queues the clip for each connected phone and sends it. Returns the names of the phones it went to.
    @discardableResult
    private func dispatch(_ clip: OutgoingClip) -> [String] {
        let connected = phones.filter { bestConnection(for: $0.id) != nil }
        outbox.enqueue(clip, for: connected.map(\.id))
        let peer = RecentLog.sentPeerLabel(connected: connected.map(\.name), paired: phones.map(\.name))
        recents.insert(RecentItem(id: clip.id, direction: .sent, kind: clip.kind, title: clip.title, peerName: peer, date: now(),
                                  status: connected.isEmpty ? .notDelivered : (outbox.status(of: clip.id) ?? .sending),
                                  fileURL: clip.fileURL, size: clip.size))
        for phone in connected { flush(phone.id) }
        return connected.map(\.name)
    }

    /// Sends every queued clip that is not in flight and fits the best link to this phone.
    private func flush(_ phoneID: UUID) {
        defer { refreshSentStatuses() }
        guard let (sessionID, record) = bestConnection(for: phoneID) else { return }
        let clips = outbox.takeSendable(for: phoneID, session: sessionID, maxSize: record.transport.maxClipSize)
        guard !clips.isEmpty else { return }
        let connection = record.connection
        Task { [weak self] in
            for clip in clips {
                do {
                    try await connection.send(clip)
                } catch SessionConnection.SendError.closed {
                    // The close puts it back in the queue for the next session.
                } catch {
                    Self.log.error("Could not send a clip: \(String(describing: error), privacy: .public)")
                    self?.sendFailed(clip.id, phoneID: phoneID)
                }
            }
        }
    }

    private func sendFailed(_ clipID: String, phoneID: UUID) {
        outbox.failed(clipID, phone: phoneID)
        if !outbox.isPending(clipID) { recents.update(clipID) { $0.status = .notDelivered } }
        refreshSentStatuses()
    }

    private func refreshSentStatuses() {
        for item in recents.items where item.direction == .sent && (item.status == .sending || item.status == .waitingForWiFi) {
            let status = outbox.status(of: item.id) ?? .notDelivered
            if status != item.status { recents.update(item.id) { $0.status = status } }
        }
    }

    // MARK: Recents

    public func clearRecents() { recents.clear() }

    /// Puts a received text that waited in Recent on the clipboard.
    public func copyRecent(_ id: String) async -> Bool {
        guard let item = recents.items.first(where: { $0.id == id }), let text = item.text, let clipboard else { return false }
        return await clipboard.writeReceived(text: text, concealed: item.isHidden)
    }

    // MARK: Receiving

    /// Saves a clip once. The same clip can arrive over a second link while the first copy is still being
    /// saved: the phone sends again what was in flight on Bluetooth when it moves to Wi-Fi. That copy waits
    /// for the first save and is acknowledged only if it worked, since an ack makes the phone drop the clip.
    private func store(_ header: CompanionClipHeader, body: Data, from phoneName: String) async -> SessionConnection.ReceiveResult {
        let key = header.id.lowercased()
        if received.contains(key) { return .duplicate }
        if let running = saving[key] { return await running.value == .failed ? .failed : .duplicate }
        let task = Task { await self.save(header, body: body, from: phoneName) }
        saving[key] = task
        let result = await task.value
        saving[key] = nil
        if result != .failed { received.insert(key) }
        return result
    }

    private func save(_ header: CompanionClipHeader, body: Data, from peer: String) async -> SessionConnection.ReceiveResult {
        let settings = self.settings
        var item = RecentItem(id: header.id, direction: .received, kind: header.kind,
                              title: RecentItem.title(kind: header.kind, name: header.name, text: nil), peerName: peer,
                              date: now(), status: .received, size: body.count)
        switch header.kind {
        case .text:
            guard let (text, secret) = await LinkWork.readText(body) else { return .failed }
            item = RecentItem(id: header.id, direction: .received, kind: .text,
                              title: secret ? RecentItem.hiddenTitle : RecentItem.title(kind: .text, name: nil, text: text),
                              peerName: peer, date: item.date, status: .received, size: body.count, isHidden: secret)
            if settings.receiveToClipboard {
                guard let clipboard, await clipboard.writeReceived(text: text, concealed: secret) else { return .failed }
            } else {
                item.text = text
            }
        case .image:
            if settings.receiveToClipboard {
                guard let clipboard, await clipboard.writeReceived(image: body, mime: header.mime) else { return .failed }
            } else {
                do {
                    item.fileURL = try await files.save(body, suggestedName: FileSaver.imageName(mime: header.mime, from: peer))
                } catch {
                    Self.log.error("Could not save a received image: \(error.localizedDescription, privacy: .public)")
                    return .failed
                }
            }
        case .file:
            do {
                let url = try await files.save(body, suggestedName: header.name)
                item = RecentItem(id: header.id, direction: .received, kind: .file, title: url.lastPathComponent, peerName: peer,
                                  date: item.date, status: .received, fileURL: url, size: body.count)
                if settings.notifyOnFile { notifier?.fileSaved(url, from: peer) }
            } catch {
                Self.log.error("Could not save a received file: \(error.localizedDescription, privacy: .public)")
                return .failed
            }
        }
        recents.insert(item)
        return .stored
    }

    // MARK: Demo

    /// Shows fixed, made-up state for screenshots. Only the demo environment uses it.
    @_spi(Demo) public func showDemo(macID: UUID, macName: String, phones: [PairedPhone], states: [UUID: PhoneConnectionState],
                                     recents: [RecentItem], pairing: PairingCodeSession, pairingURL: String?,
                                     bluetooth: BluetoothAvailability, conflict: ConflictRules.Conflict?) {
        precondition(environment == .demo)
        self.macID = macID
        self.macName = macName
        self.phones = phones
        self.phoneStates = states
        self.recents = RecentLog(recents)
        self.pairing = pairing
        self.pairingURL = pairingURL
        self.pairingHosts = ["192.0.2.10"]
        self.bluetooth = bluetooth
        self.conflict = conflict
        self.listener = .listening(port: CompanionProtocol.defaultTCPPort, fallback: false)
        self.isLoaded = true
    }
}

extension PhoneLink: SessionConnectionDelegate {
    /// A paired phone whose key could not be read is turned away like a stranger. Its key is read again
    /// (backing off, so a denied Keychain prompt does not come back on every try), and its next try works.
    public func connection(_ connection: SessionConnection, refusedUnknownClient peerID: UUID) async {
        guard let problem = keyProblems[peerID], problem != .missing, keyBackoff.allows(now()) else { return }
        Task { await reloadKeys(only: [peerID]) }
    }

    public func connection(_ connection: SessionConnection, isHandshakingWith peerID: UUID) async {
        guard connections[connection.id] != nil else { return }
        connections[connection.id]?.peerID = peerID
        refreshStates()
    }

    public func connection(_ connection: SessionConnection, establishedWith peerID: UUID, name: String, platform: String,
                           candidate: SecretCandidate) async -> Bool {
        guard connections[connection.id] != nil else { return false }
        let name = name.isEmpty ? "Android phone" : name
        if candidate.isPending {
            // One code, one phone: taken before the first await, so a second client with the same code, or one
            // whose handshake came just before Cancel or the expiry, is closed instead of stored.
            guard pairingStore.registry.consumePending(candidate.secret, now: now()) else {
                Self.log.info("Refused a pairing: its code was withdrawn, expired or already used")
                return false
            }
            do {
                apply(try await pairingStore.save(id: peerID, name: name, secret: candidate.secret, at: now()))
            } catch {
                lastError = "The new phone could not be stored: \(error.localizedDescription)"
                Self.log.error("Could not store a pairing: \(error.localizedDescription, privacy: .public)")
                // The code on screen still works for the next try.
                if pairing.pendingSecret(now: now()) == candidate.secret {
                    pairingStore.registry.setPending(candidate.secret, expiresAt: pairing.expiresAt)
                }
                return false
            }
            pairing.didPair(phoneName: name)
            pairingURL = nil
            pairingTimer?.cancel()
            pairingTimer = nil
            notifier?.phonePaired(name)
        } else if let snapshot = await pairingStore.rename(peerID, to: name) {
            apply(snapshot)
        }
        guard connections[connection.id] != nil else { return false }
        connections[connection.id]?.established = true
        connections[connection.id]?.peerName = name
        // One session per phone and link: the newest wins.
        for (id, other) in connections where id != connection.id && other.peerID == peerID && other.transport == connection.transport {
            let older = other.connection
            Task { await older.close(.local("replaced by a newer connection")) }
        }
        refreshStates()
        updateTransports()
        flush(peerID)
        return true
    }

    public func connection(_ connection: SessionConnection, received header: CompanionClipHeader, body: Data) async
        -> SessionConnection.ReceiveResult {
        guard let record = connections[connection.id] else { return .failed }
        return await store(header, body: body, from: record.peerName.isEmpty ? "Phone" : record.peerName)
    }

    public func connection(_ connection: SessionConnection, receivedAck clipID: String) async {
        guard let peer = connections[connection.id]?.peerID else { return }
        let id = clipID.lowercased()
        if outbox.acknowledge(id, from: peer) {
            recents.update(id) { if $0.direction == .sent { $0.status = .delivered } }
        }
        refreshSentStatuses()
    }

    public func connectionReceivedUnpair(_ connection: SessionConnection) async {
        guard let peer = connections[connection.id]?.peerID else { return }
        let name = phones.first { $0.id == peer }?.name ?? "Your phone"
        await forget(peer)
        notifier?.phoneUnpairedThisMac(name)
    }

    public func connection(_ connection: SessionConnection, closedWith reason: ServerSession.CloseReason) async {
        guard let record = connections.removeValue(forKey: connection.id) else { return }
        if let peer = record.peerID, record.established {
            outbox.sessionClosed(connection.id, phone: peer)
            refreshStates()
            // What was in flight goes out over the phone's other link, if it has one.
            flush(peer)
        } else {
            refreshStates()
        }
    }
}

/// How often a failing Keychain read is tried again on its own: right away, then after 30 s, doubling up
/// to 10 minutes. Try Again in the window resets it.
struct RetryBackoff: Sendable, Equatable {
    static let first: TimeInterval = 30
    static let longest: TimeInterval = 600
    private(set) var failures = 0
    private(set) var notBefore = Date.distantPast

    func allows(_ now: Date) -> Bool { now >= notBefore }

    mutating func failed(at now: Date) {
        failures += 1
        notBefore = now.addingTimeInterval(min(Self.first * pow(2, Double(failures - 1)), Self.longest))
    }
}

/// Work that must not run on the main actor.
public enum LinkWork {
    /// UTF-8 text and whether it looks like a password or key. Nil when it is not UTF-8.
    @concurrent
    public static func readText(_ body: Data) async -> (String, Bool)? {
        guard let text = String(data: body, encoding: .utf8) else { return nil }
        return (text, ClipboardSecret.detect(text) != nil)
    }

    @concurrent
    public static func fileClips(_ urls: [URL]) async -> [OutgoingClip] {
        urls.compactMap { OutgoingClip.file($0) }
    }

    @concurrent
    public static func currentAddresses() async -> [String] {
        InterfaceAddresses.current()
    }

    /// This Mac's name; the System Configuration lookup can take a moment.
    @concurrent
    public static func computerName() async -> String {
        ComputerName.current()
    }
}
