public import Foundation
import UniformTypeIdentifiers

/// What the clipboard watcher hands over: text or an image, never files and never marked or
/// secret-looking content.
public enum ClipboardCopy: Equatable, Sendable {
    case text(String)
    /// PNG data.
    case image(Data)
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

    public init(id: String = UUID().companionString, kind: CompanionClipKind, mime: String, name: String? = nil, size: Int,
                payload: Payload, title: String) {
        self.id = id; self.kind = kind; self.mime = mime; self.name = name; self.size = size; self.payload = payload; self.title = title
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
    /// attributes, so call it off the main thread.
    public static func file(_ url: URL) -> OutgoingClip? {
        guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
              values.isRegularFile == true, let size = values.fileSize, size <= CompanionProtocol.maxClipTCP else { return nil }
        return OutgoingClip(kind: .file, mime: mimeType(forExtension: url.pathExtension), name: url.lastPathComponent, size: size,
                            payload: .file(url), title: url.lastPathComponent)
    }

    public static func mimeType(forExtension pathExtension: String) -> String {
        UTType(filenameExtension: pathExtension)?.preferredMIMEType ?? "application/octet-stream"
    }
}
