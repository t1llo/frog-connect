public import Foundation
import UniformTypeIdentifiers

/// What the clipboard watcher hands over: text or an image, never files and never marked or
/// secret-looking content.
public enum ClipboardCopy: Equatable, Sendable {
    case text(String)
    /// PNG data.
    case image(Data)
}

/// Keeps a file's security scope open while a clip that reads it exists. A dropped or chosen file may be
/// read long after it was picked (it waits for Wi-Fi, or goes again after a reconnect), and every
/// `startAccessingSecurityScopedResource` must be balanced, or the app runs out of them over weeks.
/// The scope closes when the last copy of the clip is gone: acknowledged, failed, dropped from the
/// outbox, or never queued because no phone was connected.
public final class FileAccess: Sendable {
    private let close: @Sendable () -> Void

    public init(close: @escaping @Sendable () -> Void) { self.close = close }

    deinit { close() }

    /// Opens the URL's security scope; nil when it has none, so there is nothing to close.
    public static func open(_ url: URL) -> FileAccess? {
        guard url.startAccessingSecurityScopedResource() else { return nil }
        return FileAccess { url.stopAccessingSecurityScopedResource() }
    }
}

/// A clip ready to send. Files stay on disk until a session sends them.
public struct OutgoingClip: Identifiable, Equatable, Sendable {
    public enum Payload: Equatable, Sendable {
        case data(Data)
        case file(URL)
    }

    public let id: String
    public let kind: CompanionClipKind
    public let mime: String
    public let name: String?
    public let size: Int
    public let payload: Payload
    /// One line for Recent.
    public let title: String
    /// The file's security scope, open as long as this clip (or a copy of it) exists.
    public let access: FileAccess?

    public init(id: String = UUID().companionString, kind: CompanionClipKind, mime: String, name: String? = nil, size: Int,
                payload: Payload, title: String, access: FileAccess? = nil) {
        self.id = id; self.kind = kind; self.mime = mime; self.name = name; self.size = size; self.payload = payload; self.title = title
        self.access = access
    }

    public static func == (lhs: OutgoingClip, rhs: OutgoingClip) -> Bool {
        lhs.id == rhs.id && lhs.kind == rhs.kind && lhs.mime == rhs.mime && lhs.name == rhs.name && lhs.size == rhs.size
            && lhs.payload == rhs.payload && lhs.title == rhs.title
    }

    public var header: CompanionClipHeader { CompanionClipHeader(id: id, kind: kind, mime: mime, name: name, size: size) }
    public var fileURL: URL? { if case .file(let url) = payload { url } else { nil } }

    public enum LoadError: Error, Equatable {
        /// The file is not the size it was when it was chosen.
        case changed
    }

    /// The body, read when it is sent: a file is mapped, not copied into memory.
    public func loadBody() throws -> Data {
        let body: Data = switch payload {
        case .data(let data): data
        case .file(let url): try Data(contentsOf: url, options: .alwaysMapped)
        }
        guard body.count == size else { throw LoadError.changed }
        return body
    }

    public init(_ copy: ClipboardCopy) {
        switch copy {
        case .text(let text):
            let data = Data(text.utf8)
            self.init(kind: .text, mime: "text/plain", size: data.count, payload: .data(data),
                      title: RecentItem.title(kind: .text, name: nil, text: text))
        case .image(let png):
            self.init(kind: .image, mime: "image/png", size: png.count, payload: .data(png), title: "Image")
        }
    }

    /// A regular file up to the Wi-Fi limit; nil for folders, packages and larger files. Reads the file's
    /// attributes, so call it off the main thread. The file's security scope, if it has one, stays open
    /// with the clip; for a file that is not sent it closes right away.
    public static func file(_ url: URL, access open: (URL) -> FileAccess? = FileAccess.open) -> OutgoingClip? {
        let access = open(url)
        guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
              values.isRegularFile == true, let size = values.fileSize, size <= CompanionProtocol.maxClipTCP else { return nil }
        return OutgoingClip(kind: .file, mime: mimeType(forExtension: url.pathExtension), name: url.lastPathComponent, size: size,
                            payload: .file(url), title: url.lastPathComponent, access: access)
    }

    public static func mimeType(forExtension pathExtension: String) -> String {
        UTType(filenameExtension: pathExtension)?.preferredMIMEType ?? "application/octet-stream"
    }
}
