import AppKit
import ConnectCore
import ConnectLink
import UniformTypeIdentifiers

/// Reads and writes the pasteboard away from the main thread: a read can wait on the app that promised
/// the data. Remembers its own writes, so they are never taken for a new copy.
actor PasteboardReader {
    nonisolated struct Observation: Sendable, Equatable {
        var changeCount: Int
        var copy: ClipboardCopy?
        /// The text of the copy is not there yet; some apps add it a moment later.
        var retry = false
    }

    nonisolated let name: NSPasteboard.Name
    private var ownWrite: Int?

    init(name: NSPasteboard.Name) { self.name = name }

    private var pasteboard: NSPasteboard { NSPasteboard(name: name) }

    /// The count alone, which is all the watch looks at while nothing is copied. It never asks for permission.
    func changeCount() -> Int { pasteboard.changeCount }

    /// The copy made since `previous`, when it is text or an image that may go to a phone.
    func observe(after previous: Int) -> Observation {
        let pasteboard = self.pasteboard
        let count = pasteboard.changeCount
        guard count != previous, count != ownWrite else { return Observation(changeCount: count) }
        let items = pasteboard.pasteboardItems ?? []
        // One item: several are a selection of files or a multi-part copy, never what the phone wants.
        guard items.count == 1, let item = items.first else { return Observation(changeCount: count) }
        let types = item.types.map(\.rawValue)
        guard !ClipboardRules.staysOnMac(types: types) else { return Observation(changeCount: count) }
        var observation = Observation(changeCount: count)
        switch ClipboardRules.preferredContent(types: types) {
        case .image:
            observation.copy = Self.image(item) ?? Self.text(item, types: types, retry: &observation.retry)
        case .text:
            observation.copy = Self.text(item, types: types, retry: &observation.retry) ?? Self.image(item)
        case .none:
            break
        }
        // Changed while being read: the next look takes the newer copy.
        if pasteboard.changeCount != count { return Observation(changeCount: previous) }
        return observation
    }

    /// What a manual Send Clipboard sends: files copied in Finder, text, or an image.
    func snapshot() -> ClipboardRules.Snapshot {
        let pasteboard = self.pasteboard
        let types = (pasteboard.types ?? []).map(\.rawValue)
        if types.contains(where: ClipboardRules.sensitiveMarks.contains) { return .secret }
        if let urls = pasteboard.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
           !urls.isEmpty {
            return .files(urls)
        }
        guard let item = pasteboard.pasteboardItems?.first else { return .empty }
        let itemTypes = item.types.map(\.rawValue)
        var image: ClipboardCopy? { Self.image(item) }
        var text: ClipboardRules.Snapshot? {
            guard let string = item.string(forType: .string), !string.isEmpty else { return nil }
            if ClipboardSecret.detect(string) != nil { return .secret }
            return string.utf8.count <= ClipboardRules.maxSize ? .copy(.text(string)) : nil
        }
        switch ClipboardRules.preferredContent(types: itemTypes) {
        case .image: return image.map(ClipboardRules.Snapshot.copy) ?? text ?? .empty
        case .text: return text ?? image.map(ClipboardRules.Snapshot.copy) ?? .empty
        case .none: return .empty
        }
    }

    /// Puts text from a phone on the pasteboard. A password is marked concealed and kept to this Mac.
    func write(text: String, concealed: Bool) -> Int? {
        let item = NSPasteboardItem()
        item.setString(text, forType: .string)
        if concealed { item.setString("", forType: NSPasteboard.PasteboardType(ClipboardRules.concealedType)) }
        return write(item, options: concealed ? .currentHostOnly : [])
    }

    /// Puts an image from a phone on the pasteboard, with TIFF beside it for apps that only read that.
    func write(image: Data, mime: String) -> Int? {
        let item = NSPasteboardItem()
        let type = UTType(mimeType: mime)?.identifier ?? ClipboardRules.pngType
        item.setData(image, forType: NSPasteboard.PasteboardType(type))
        if type != ClipboardRules.tiffType, let tiff = NSBitmapImageRep(data: image)?.tiffRepresentation {
            item.setData(tiff, forType: .tiff)
        }
        return write(item, options: [])
    }

    private func write(_ item: NSPasteboardItem, options: NSPasteboard.ContentsOptions) -> Int? {
        let pasteboard = self.pasteboard
        pasteboard.prepareForNewContents(with: options)
        guard pasteboard.writeObjects([item]) else { return nil }
        ownWrite = pasteboard.changeCount
        return ownWrite
    }

    private static func image(_ item: NSPasteboardItem) -> ClipboardCopy? {
        var png = item.data(forType: .png)
        if png == nil, let tiff = item.data(forType: .tiff) {
            png = NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:])
        }
        guard let png, ClipboardRules.acceptsImage(png) else { return nil }
        return .image(png)
    }

    private static func text(_ item: NSPasteboardItem, types: [String], retry: inout Bool) -> ClipboardCopy? {
        guard let text = item.string(forType: .string) else {
            retry = types.contains(ClipboardRules.textType)
            return nil
        }
        if text.isEmpty { retry = true; return nil }
        return ClipboardRules.acceptsText(text) ? .text(text) : nil
    }
}

/// Watches the clipboard for new copies to send, and writes what phones send. Twice a second it compares
/// the change count, and only while automatic sending is on and a phone is connected. The contents are
/// read only after a change, and never while macOS would ask the person each time.
final class PasteboardWatcher: ClipboardSink {
    /// Whether macOS lets Frog Connect read the general pasteboard without asking.
    enum Permission: Equatable {
        case allowed
        /// Never decided: reading asks once, then the choice shows in System Settings.
        case undecided
        /// Set to ask every time, or to deny.
        case blocked
    }

    var onCopy: ((ClipboardCopy) -> Void)?
    var onPermissionChange: ((Bool) -> Void)?
    var onAsked: (() -> Void)?
    /// macOS already asked once; an undecided permission is then treated as blocked, so prompts never repeat.
    var askedOnce = false

    private(set) var isEnabled = false
    private(set) var phoneConnected = false
    private(set) var permission = Permission.allowed
    let pasteboard: NSPasteboard
    private let reader: PasteboardReader
    private let readPermission: () -> Permission
    private let pause: @Sendable () async throws -> Void
    private var changeCount: Int
    private var epoch = 0
    private var pendingCount: Int?
    private var pendingAttempts = 0
    private var polling: Task<Void, Never>?

    init(pasteboard: NSPasteboard = .general,
         readPermission: (() -> Permission)? = nil,
         pause: @escaping @Sendable () async throws -> Void = { try await Task.sleep(for: .milliseconds(500), tolerance: .milliseconds(100)) }) {
        self.pasteboard = pasteboard
        reader = PasteboardReader(name: pasteboard.name)
        self.readPermission = readPermission ?? { Self.systemPermission(for: pasteboard) }
        self.pause = pause
        changeCount = pasteboard.changeCount
        permission = self.readPermission()
    }

    /// Reads copies only while this holds.
    var isWatching: Bool { isEnabled && phoneConnected && mayRead }

    private var mayRead: Bool {
        switch permission {
        case .allowed: true
        case .undecided: !askedOnce
        case .blocked: false
        }
    }

    /// Whether to show the note asking for clipboard access.
    var needsPermission: Bool { isEnabled && !mayRead }

    func setEnabled(_ enabled: Bool) {
        guard enabled != isEnabled else { return }
        isEnabled = enabled
        restart()
    }

    func phoneConnectivityChanged(anyConnected: Bool) {
        guard anyConnected != phoneConnected else { return }
        phoneConnected = anyConnected
        restart()
    }

    func refreshPermission() {
        let now = readPermission()
        let before = (permission, needsPermission)
        permission = now
        if before.0 != now { restart() }
        if before.1 != needsPermission { onPermissionChange?(needsPermission) }
    }

    private func restart(automaticallyPoll: Bool = true) {
        epoch += 1
        pendingCount = nil
        pendingAttempts = 0
        polling?.cancel()
        polling = nil
        onPermissionChange?(needsPermission)
        guard isWatching else { return }
        // A copy made before the watch started is not sent.
        changeCount = pasteboard.changeCount
        guard automaticallyPoll else { return }
        let reader = self.reader, pause = self.pause
        polling = Task.detached(priority: .utility) { [weak self] in
            // The change count already dealt with; nil while a copy's text is awaited.
            var settled: Int?
            while !Task.isCancelled {
                do { try await pause() } catch { return }
                if let settled, await reader.changeCount() == settled { continue }
                guard let request = await self?.readRequest else { return }
                let observation = await reader.observe(after: request.count)
                guard !Task.isCancelled, let self else { return }
                settled = await self.receive(observation, epoch: request.epoch)
            }
        }
    }

    /// One look at the pasteboard, as the polling task makes it; tests call it directly.
    func poll() async {
        guard isWatching else { return }
        let request = readRequest
        let observation = await reader.observe(after: request.count)
        receive(observation, epoch: request.epoch)
    }

    /// For tests: starts watching without the polling task.
    func startWithoutPolling() {
        isEnabled = true
        phoneConnected = true
        restart(automaticallyPoll: false)
    }

    private var readRequest: (count: Int, epoch: Int) {
        if permission == .undecided, !askedOnce {
            // This read may show macOS's question; it is not asked again on its own.
            askedOnce = true
            onAsked?()
        }
        return (changeCount, epoch)
    }

    @discardableResult
    private func receive(_ observation: PasteboardReader.Observation, epoch current: Int) -> Int? {
        guard isEnabled, phoneConnected, current == epoch else { return pendingCount == nil ? changeCount : nil }
        // The read that let macOS ask is the last one until the person allows Frog Connect for good.
        defer { if !mayRead { stopAfterAsking() } }
        if observation.retry {
            if pendingCount != observation.changeCount {
                pendingCount = observation.changeCount
                pendingAttempts = 0
            }
            pendingAttempts += 1
            if pendingAttempts < ClipboardRules.lateTextRetries { return nil }
        }
        pendingCount = nil
        pendingAttempts = 0
        changeCount = observation.changeCount
        if let copy = observation.copy { onCopy?(copy) }
        return changeCount
    }

    private func stopAfterAsking() {
        polling?.cancel()
        polling = nil
        onPermissionChange?(needsPermission)
    }

    // MARK: Writing what phones send

    func writeReceived(text: String, concealed: Bool) async -> Bool {
        epoch += 1
        guard let count = await reader.write(text: text, concealed: concealed) else { return false }
        didWrite(count)
        return true
    }

    func writeReceived(image: Data, mime: String) async -> Bool {
        epoch += 1
        guard let count = await reader.write(image: image, mime: mime) else { return false }
        didWrite(count)
        return true
    }

    /// A look already under way belongs to the old epoch and is dropped; the next one starts after this write.
    private func didWrite(_ count: Int) {
        pendingCount = nil
        pendingAttempts = 0
        changeCount = count
    }

    /// What Send Clipboard sends; this read is the person's own request.
    func snapshotForSending() async -> ClipboardRules.Snapshot {
        await reader.snapshot()
    }

    private static func systemPermission(for pasteboard: NSPasteboard) -> Permission {
        guard #available(macOS 15.4, *) else { return .allowed }
        switch pasteboard.accessBehavior {
        case .alwaysAllow: return .allowed
        case .ask, .alwaysDeny: return .blocked
        case .default: return pasteboard.name == .general ? .undecided : .allowed
        @unknown default: return .undecided
        }
    }

    isolated deinit { polling?.cancel() }
}
