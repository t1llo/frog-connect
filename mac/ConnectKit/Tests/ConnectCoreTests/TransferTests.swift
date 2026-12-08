import Foundation
import os
import Testing
@testable import ConnectCore

private func clip(_ size: Int = 3, id: String = UUID().companionString) -> OutgoingClip {
    OutgoingClip(id: id, kind: .file, mime: "application/octet-stream", name: "f", size: size, payload: .data(Data(count: size)), title: "f")
}

@Suite("Outbox")
struct OutboxTests {
    let phone = UUID()
    let session = UUID()

    @Test func onlyTheLastTwentyPerPhone() {
        var outbox = Outbox()
        let clips = (0..<25).map { _ in clip() }
        for c in clips { outbox.enqueue(c, for: [phone]) }
        #expect(outbox.count(for: phone) == 20)
        let taken = outbox.takeSendable(for: phone, session: session, maxSize: .max)
        #expect(taken.map(\.id) == clips.suffix(20).map(\.id), "The oldest drop")
    }

    @Test func onlyThePhonesGiven() {
        var outbox = Outbox()
        outbox.enqueue(clip(), for: [phone])
        #expect(outbox.takeSendable(for: UUID(), session: session, maxSize: .max).isEmpty)
    }

    @Test func inFlightUntilAckedAndBackOnClose() {
        var outbox = Outbox()
        let c = clip()
        outbox.enqueue(c, for: [phone])
        #expect(outbox.status(of: c.id) == .sending)
        #expect(outbox.takeSendable(for: phone, session: session, maxSize: .max) == [c])
        #expect(outbox.takeSendable(for: phone, session: session, maxSize: .max).isEmpty, "In flight: not taken twice")
        outbox.sessionClosed(session, phone: phone)
        #expect(outbox.takeSendable(for: phone, session: UUID(), maxSize: .max) == [c], "Sendable again after the close")
        let acknowledged = outbox.acknowledge(c.id.uppercased(), from: phone)
        #expect(acknowledged)
        #expect(!outbox.isPending(c.id))
        #expect(outbox.status(of: c.id) == nil)
        let again = outbox.acknowledge(c.id, from: phone)
        #expect(!again)
    }

    @Test func largeClipWaitsForWiFi() {
        var outbox = Outbox()
        let big = clip(CompanionProtocol.maxClipBluetooth + 1)
        let small = clip(10)
        outbox.enqueue(big, for: [phone])
        outbox.enqueue(small, for: [phone])
        let overBluetooth = outbox.takeSendable(for: phone, session: session, maxSize: CompanionTransport.bluetooth.maxClipSize)
        #expect(overBluetooth == [small])
        #expect(outbox.status(of: big.id) == .waitingForWiFi)
        #expect(outbox.status(of: small.id) == .sending)
        #expect(outbox.takeSendable(for: phone, session: UUID(), maxSize: CompanionTransport.tcp.maxClipSize) == [big])
        #expect(outbox.status(of: big.id) == .sending)
    }

    @Test func failedAndForget() {
        var outbox = Outbox()
        let a = clip(), b = clip()
        outbox.enqueue(a, for: [phone])
        outbox.enqueue(b, for: [phone])
        outbox.failed(a.id, phone: phone)
        #expect(!outbox.isPending(a.id))
        outbox.forget(phone: phone)
        #expect(outbox.count(for: phone) == 0)
    }
}

@Suite("Received clip log")
struct ReceivedClipLogTests {
    @Test func remembersSixtyFourIgnoringCase() {
        var log = ReceivedClipLog()
        let ids = (0..<70).map { _ in UUID().uuidString }
        for id in ids { log.insert(id) }
        #expect(log.count == 64)
        #expect(!log.contains(ids[5]))
        #expect(log.contains(ids[69].lowercased()))
        #expect(log.contains(ids[69].uppercased()))
    }
}

@Suite("Recent")
struct RecentTests {
    private func item(_ id: String, _ title: String = "t") -> RecentItem {
        RecentItem(id: id, direction: .sent, kind: .text, title: title, peerName: "Test phone", date: Date(), status: .sending, size: 1)
    }

    @Test func twentyNewestFirstWithUpsert() {
        var log = RecentLog()
        for i in 0..<25 { log.insert(item("\(i)")) }
        #expect(log.items.count == 20)
        #expect(log.items.first?.id == "24")
        log.insert(item("10", "again"))
        #expect(log.items.first?.title == "again")
        #expect(log.items.filter { $0.id == "10" }.count == 1)
        log.update("10") { $0.status = .delivered }
        #expect(log.items.first?.statusText == "Sent to Test phone")
        log.clear()
        #expect(log.items.isEmpty)
    }

    @Test func peerLabels() {
        #expect(RecentLog.sentPeerLabel(connected: [], paired: ["Pixel"]) == "Pixel")
        #expect(RecentLog.sentPeerLabel(connected: [], paired: ["A", "B"]) == "your phone")
        #expect(RecentLog.sentPeerLabel(connected: ["A"], paired: ["A", "B"]) == "A")
        #expect(RecentLog.sentPeerLabel(connected: ["A", "B"], paired: ["A", "B"]) == "2 phones")
    }

    @Test func titlesAndStatuses() {
        #expect(RecentItem.title(kind: .text, name: nil, text: "  \nfirst line\nsecond") == "Text", "The first line, even when empty")
        #expect(RecentItem.title(kind: .text, name: nil, text: "Dinner at 7:30?\nok") == "Dinner at 7:30?")
        #expect(RecentItem.title(kind: .image, name: nil, text: nil) == "Image")
        #expect(RecentItem.title(kind: .file, name: "a.pdf", text: nil) == "a.pdf")
        var waiting = item("w")
        waiting.status = .waitingForWiFi
        #expect(waiting.statusText == "Waiting for Wi-Fi")
        #expect(waiting.needsAttention)
        waiting.status = .notDelivered
        #expect(waiting.statusText == "Not sent: no phone connected")
    }
}

@Suite("File saver")
struct FileSaverTests {
    @Test func namesAreSafeAndUnique() throws {
        #expect(FileSaver.sanitized("../a/b:c") == "-a-b-c")
        #expect(FileSaver.sanitized("  ") == "Phone file")
        #expect(FileSaver.sanitized(nil) == "Phone file")
        #expect(FileSaver.sanitized("...hidden") == "hidden")
        #expect(FileSaver.sanitized(String(repeating: "x", count: 300)).utf8.count == FileSaver.maxNameBytes)
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        let first = try FileSaver.save(Data([1]), suggestedName: "photo.jpg", in: folder)
        let second = try FileSaver.save(Data([2]), suggestedName: "photo.jpg", in: folder)
        let third = try FileSaver.save(Data([3]), suggestedName: "photo.jpg", in: folder)
        #expect(first.lastPathComponent == "photo.jpg")
        #expect(second.lastPathComponent == "photo 2.jpg")
        #expect(third.lastPathComponent == "photo 3.jpg")
        #expect(try Data(contentsOf: first) == Data([1]))
    }

    @Test func controlAndFormatCharactersAreDropped() {
        #expect(FileSaver.sanitized("invoice\u{202E}fdp.app") == "invoicefdp.app", "No right-to-left override")
        #expect(FileSaver.sanitized("a\u{2066}b\u{200F}c\u{200B}.txt") == "abc.txt")
        #expect(FileSaver.sanitized("line\none\ttab\0nul\u{7F}.txt") == "lineonetabnul.txt")
        #expect(FileSaver.sanitized("\u{202E}") == "Phone file")
    }

    @Test func longNamesAreCutByBytesAndKeepTheirExtension() throws {
        let name = String(repeating: "\u{1F438}", count: 120) + ".jpeg"
        let cut = FileSaver.sanitized(name)
        #expect(cut.utf8.count <= FileSaver.maxNameBytes)
        #expect(cut.hasSuffix(".jpeg"))
        #expect(cut.dropLast(5).allSatisfy { $0 == "\u{1F438}" }, "Cut between characters")
        #expect(FileSaver.sanitized(String(repeating: "\u{E9}", count: 250)).utf8.count <= FileSaver.maxNameBytes)
        let folder = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: folder) }
        _ = try FileSaver.save(Data([1]), suggestedName: name, in: folder)
        let second = try FileSaver.save(Data([2]), suggestedName: name, in: folder)
        #expect(second.lastPathComponent.hasSuffix(" 2.jpeg"), "The number still fits")
    }

    @Test func imageNames() {
        #expect(FileSaver.imageName(mime: "image/jpeg", from: "Pixel 9") == "Image from Pixel 9.jpg")
        #expect(FileSaver.imageName(mime: "image/png", from: "Pixel 9") == "Image from Pixel 9.png")
    }
}

@Suite("Outgoing clips")
struct OutgoingClipTests {
    @Test func copiesBecomeClips() throws {
        let text = OutgoingClip(.text("héllo"))
        #expect(text.kind == .text)
        #expect(text.mime == "text/plain")
        #expect(text.size == 6)
        #expect(try text.loadBody() == Data("héllo".utf8))
        let image = OutgoingClip(.image(Data([0x89, 0x50])))
        #expect(image.mime == "image/png")
        #expect(image.title == "Image")
        #expect(text.id == text.id.lowercased())
    }

    @Test func filesAreRegularAndMappedAtSendTime() throws {
        let folder = temporaryFolder()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appendingPathComponent("notes.pdf")
        try Data([1, 2, 3]).write(to: url)
        let file = try #require(OutgoingClip.file(url))
        #expect(file.mime == "application/pdf")
        #expect(file.name == "notes.pdf")
        #expect(try file.loadBody() == Data([1, 2, 3]))
        #expect(OutgoingClip.file(folder) == nil, "Folders are not sent")
        try Data([1]).write(to: url)
        #expect(throws: OutgoingClip.LoadError.changed) { try file.loadBody() }
        #expect(OutgoingClip.mimeType(forExtension: "zzz-unknown") == "application/octet-stream")
    }

    @Test func aFilesSecurityScopeStaysOpenUntilItsClipIsGone() throws {
        let folder = temporaryFolder()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appendingPathComponent("slides.key")
        try Data([1]).write(to: url)
        let closed = ClosedCount()
        let open = { (_: URL) in FileAccess { closed.add() } }

        #expect(OutgoingClip.file(folder, access: open) == nil)
        #expect(closed.value == 1, "A folder is not sent, so its scope closes at once")

        let phone = UUID()
        var outbox = Outbox()
        var file = OutgoingClip.file(url, access: open)
        let id = try #require(file?.id)
        outbox.enqueue(try #require(file), for: [phone])
        file = nil
        #expect(closed.value == 1, "Open while the phone has not acknowledged it")
        outbox.acknowledge(id, from: phone)
        #expect(closed.value == 2, "Closed with the last copy")

        // Queued for nobody (no phone connected): closed as soon as it is dropped.
        outbox.enqueue(try #require(OutgoingClip.file(url, access: open)), for: [])
        #expect(closed.value == 3)
    }
}

/// Counts closed file scopes, from whatever thread a clip is released on.
final class ClosedCount: Sendable {
    private let count = OSAllocatedUnfairLock(initialState: 0)
    func add() { count.withLock { $0 += 1 } }
    var value: Int { count.withLock { $0 } }
}
