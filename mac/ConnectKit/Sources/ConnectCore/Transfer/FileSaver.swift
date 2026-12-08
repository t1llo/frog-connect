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

    /// A safe single file name: no separators, no leading dots, at most about 150 characters.
    public static func sanitized(_ name: String?) -> String {
        var cleaned = (name ?? "")
            .replacingOccurrences(of: "/", with: "-")
            .replacingOccurrences(of: ":", with: "-")
            .replacingOccurrences(of: "\0", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        while cleaned.hasPrefix(".") { cleaned.removeFirst() }
        if cleaned.isEmpty { cleaned = "Phone file" }
        if cleaned.utf8.count > 200 { cleaned = String(cleaned.prefix(150)) }
        return cleaned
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
