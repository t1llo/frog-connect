public import Foundation

/// Per phone, the clips it has not acknowledged yet: in flight on a session, or waiting for a link that
/// carries them. Only phones connected when a clip is sent get it; an offline phone gets nothing, as the
/// phone itself does not queue for an absent Mac.
public struct Outbox: Sendable, Equatable {
    public static let limit = 20

    struct Entry: Sendable, Equatable {
        let clip: OutgoingClip
        var inFlightOn: UUID?
    }

    private(set) var queues: [UUID: [Entry]] = [:]

    public init() {}

    /// Queues the clip for each of these phones; past `limit` the oldest entries drop.
    public mutating func enqueue(_ clip: OutgoingClip, for phones: [UUID]) {
        for phone in phones {
            var entries = queues[phone, default: []]
            entries.append(Entry(clip: clip, inFlightOn: nil))
            if entries.count > Self.limit { entries.removeFirst(entries.count - Self.limit) }
            queues[phone] = entries
        }
    }

    /// The clips that are not in flight and fit `maxSize`, marked in flight on `session`.
    public mutating func takeSendable(for phone: UUID, session: UUID, maxSize: Int) -> [OutgoingClip] {
        guard var entries = queues[phone] else { return [] }
        var taken: [OutgoingClip] = []
        for index in entries.indices where entries[index].inFlightOn == nil && entries[index].clip.size <= maxSize {
            entries[index].inFlightOn = session
            taken.append(entries[index].clip)
        }
        queues[phone] = entries
        return taken
    }

    /// The phone has the clip. True when it was queued for that phone.
    @discardableResult
    public mutating func acknowledge(_ clipID: String, from phone: UUID) -> Bool {
        let id = clipID.lowercased()
        guard let entries = queues[phone], entries.contains(where: { $0.clip.id == id }) else { return false }
        queues[phone] = entries.filter { $0.clip.id != id }
        return true
    }

    /// Clips in flight on a closed session go back to waiting, to go out again on the next one.
    public mutating func sessionClosed(_ session: UUID, phone: UUID) {
        guard var entries = queues[phone] else { return }
        for index in entries.indices where entries[index].inFlightOn == session { entries[index].inFlightOn = nil }
        queues[phone] = entries
    }

    /// The clip could not be read or sealed: it is dropped for that phone.
    public mutating func failed(_ clipID: String, phone: UUID) {
        queues[phone]?.removeAll { $0.clip.id == clipID }
    }

    public mutating func forget(phone: UUID) {
        queues[phone] = nil
    }

    public mutating func removeAll() {
        queues = [:]
    }

    public func isPending(_ clipID: String) -> Bool {
        queues.values.contains { $0.contains { $0.clip.id == clipID } }
    }

    /// Waiting for Wi-Fi while some phone still needs it and it is too large for Bluetooth; sending
    /// while it is pending otherwise; nil once no phone is waiting for it.
    public func status(of clipID: String) -> RecentItem.Status? {
        var pending = false
        for entries in queues.values {
            for entry in entries where entry.clip.id == clipID {
                pending = true
                if entry.inFlightOn == nil, entry.clip.size > CompanionProtocol.maxClipBluetooth { return .waitingForWiFi }
            }
        }
        return pending ? .sending : nil
    }

    public func count(for phone: UUID) -> Int { queues[phone]?.count ?? 0 }
}

/// The last 64 received clip IDs, lowercased, across all phones: a repeat is acked, not stored again.
public struct ReceivedClipLog: Sendable, Equatable {
    private var ids: [String] = []
    public init() {}

    public func contains(_ id: String) -> Bool { ids.contains(id.lowercased()) }

    public mutating func insert(_ id: String) {
        let key = id.lowercased()
        guard !ids.contains(key) else { return }
        ids.append(key)
        if ids.count > CompanionProtocol.rememberedClipIDs { ids.removeFirst(ids.count - CompanionProtocol.rememberedClipIDs) }
    }

    /// Forgets an ID whose clip could not be stored, so the phone's next try is stored.
    public mutating func remove(_ id: String) {
        ids.removeAll { $0 == id.lowercased() }
    }

    public var count: Int { ids.count }
}
