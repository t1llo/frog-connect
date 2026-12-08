public import Foundation

/// One item sent to or received from a phone, kept in memory only.
public struct RecentItem: Identifiable, Equatable, Sendable {
    public enum Direction: String, Sendable { case sent, received }

    public enum Status: String, Sendable {
        /// Sent; no phone acknowledged it yet.
        case sending
        /// A phone acknowledged it.
        case delivered
        /// Too large for Bluetooth; goes out when a phone connects over Wi-Fi.
        case waitingForWiFi
        /// No phone was connected, or it could not be read.
        case notDelivered
        case received
    }

    public let id: String
    public let direction: Direction
    public let kind: CompanionClipKind
    /// One line: the text, the file name, "Image", or "Hidden text".
    public let title: String
    public let peerName: String
    public let date: Date
    public var status: Status
    /// A received file (or an image saved as one), or the file that was sent.
    public var fileURL: URL?
    public let size: Int
    /// Received text that did not go onto the clipboard, for its Copy button.
    public var text: String?
    /// Received text that looks like a password or key: copied as concealed, shown as "Hidden text".
    public var isHidden: Bool

    public init(id: String, direction: Direction, kind: CompanionClipKind, title: String, peerName: String, date: Date,
                status: Status, fileURL: URL? = nil, size: Int, text: String? = nil, isHidden: Bool = false) {
        self.id = id; self.direction = direction; self.kind = kind; self.title = title; self.peerName = peerName
        self.date = date; self.status = status; self.fileURL = fileURL; self.size = size; self.text = text; self.isHidden = isHidden
    }

    public static let hiddenTitle = "Hidden text"

    /// A one-line title for a clip.
    public static func title(kind: CompanionClipKind, name: String?, text: String?) -> String {
        switch kind {
        case .text:
            let line = (text ?? "").prefix(300).split(whereSeparator: \.isNewline).first
                .map { String($0).trimmingCharacters(in: .whitespaces) } ?? ""
            return line.isEmpty ? "Text" : line
        case .image: return name ?? "Image"
        case .file: return name ?? "File"
        }
    }

    /// "Sending to Pixel 9", "Waiting for Wi-Fi", "From Pixel 9"…
    public var statusText: String {
        switch status {
        case .sending: "Sending to \(peerName)"
        case .delivered: "Sent to \(peerName)"
        case .waitingForWiFi: "Waiting for Wi-Fi"
        case .notDelivered: "Not sent: no phone connected"
        case .received: "From \(peerName)"
        }
    }

    /// Orange in the list: it has not reached a phone.
    public var needsAttention: Bool { status == .waitingForWiFi || status == .notDelivered }
}

/// The last 20 items, newest first.
public struct RecentLog: Sendable, Equatable {
    public static let limit = 20
    public private(set) var items: [RecentItem] = []

    public init(_ items: [RecentItem] = []) { self.items = Array(items.prefix(Self.limit)) }

    /// Adds an item at the top; one with the same ID moves up.
    public mutating func insert(_ item: RecentItem) {
        items = Array(([item] + items.filter { $0.id != item.id }).prefix(Self.limit))
    }

    public mutating func update(_ id: String, _ change: (inout RecentItem) -> Void) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        change(&items[index])
    }

    public mutating func clear() { items = [] }

    /// Who a sent item went to: the phone's name, "N phones", or "your phone" when it reached none.
    public static func sentPeerLabel(connected: [String], paired: [String]) -> String {
        switch connected.count {
        case 0: paired.count == 1 ? paired[0] : "your phone"
        case 1: connected[0]
        default: "\(connected.count) phones"
        }
    }
}
