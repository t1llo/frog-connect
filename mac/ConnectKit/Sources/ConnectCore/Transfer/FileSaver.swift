public import Foundation

/// Saves received files into a folder (Downloads by default), never overwriting.
public enum FileSaver {
    public static func save(_ data: Data, suggestedName: String?, in folder: URL) throws -> URL {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var url = uniqueURL(for: sanitized(suggestedName), in: folder)
        // Another app may take the name between the check and the write; try the next one.
        for _ in 0..<5 {
            do {
                try data.write(to: url, options: .withoutOverwriting)
                return url
            } catch CocoaError.fileWriteFileExists {
                url = uniqueURL(for: url.lastPathComponent, in: folder)
            }
        }
        try data.write(to: url, options: .withoutOverwriting)
        return url
    }

    /// The longest name `sanitized` returns, in UTF-8 bytes: `uniqueURL`'s " 2" still fits the 255 a
    /// file name may have.
    public static let maxNameBytes = 200

    /// A safe single file name from the phone: no separators, no leading dots, no control or format
    /// characters (a right-to-left override would let "invoice\u{202E}fdp.app" pass for a PDF in Finder
    /// and in the notification), and at most `maxNameBytes` bytes with the extension kept.
    public static func sanitized(_ name: String?) -> String {
        var scalars = String.UnicodeScalarView()
        for scalar in (name ?? "").unicodeScalars {
            switch scalar.properties.generalCategory {
            case .control, .format: continue
            default: scalars.append(scalar)
            }
        }
        var cleaned = String(scalars)
            .replacingOccurrences(of: "/", with: "-")
            .replacingOccurrences(of: ":", with: "-")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        while cleaned.hasPrefix(".") { cleaned.removeFirst() }
        cleaned = truncated(cleaned, maxBytes: maxNameBytes)
        return cleaned.isEmpty ? "Phone file" : cleaned
    }

    /// At most `maxBytes` of UTF-8, cut between characters, keeping a short extension.
    static func truncated(_ name: String, maxBytes: Int) -> String {
        guard name.utf8.count > maxBytes else { return name }
        let ext = (name as NSString).pathExtension
        let keepsExtension = !ext.isEmpty && ext.utf8.count <= 16
        let suffix = keepsExtension ? "." + ext : ""
        let stem = keepsExtension ? (name as NSString).deletingPathExtension : name
        var kept = ""
        var used = suffix.utf8.count
        for character in stem {
            used += character.utf8.count
            if used > maxBytes { break }
            kept.append(character)
        }
        kept = kept.trimmingCharacters(in: .whitespaces)
        return kept.isEmpty ? "" : kept + suffix
    }

    /// "photo.jpg", then "photo 2.jpg", "photo 3.jpg", like Finder.
    public static func uniqueURL(for name: String, in folder: URL) -> URL {
        let fm = FileManager.default
        var candidate = folder.appendingPathComponent(name)
        guard fm.fileExists(atPath: candidate.path) else { return candidate }
        let ext = (name as NSString).pathExtension
        let stem = (name as NSString).deletingPathExtension
        var n = 2
        repeat {
            candidate = folder.appendingPathComponent(ext.isEmpty ? "\(stem) \(n)" : "\(stem) \(n).\(ext)")
            n += 1
        } while fm.fileExists(atPath: candidate.path)
        return candidate
    }

    /// The file name for a received image saved as a file: "Image from Pixel 9.png".
    public static func imageName(mime: String, from phoneName: String) -> String {
        "Image from \(phoneName).\(mime == "image/jpeg" ? "jpg" : "png")"
    }
}
