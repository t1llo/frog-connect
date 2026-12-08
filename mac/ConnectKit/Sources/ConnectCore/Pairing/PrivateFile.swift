import Darwin
public import Foundation

/// Small private data files: read without following links and with a size cap, written atomically
/// with mode 0600 in a 0700 folder. Ported from Frog's `PrivateFile`.
public enum PrivateFile {
    public enum Failure: Error, Equatable, LocalizedError {
        case unreadable(String)
        case unsupported(String)
        case tooLarge(String)
        case unwritable(String)

        public var errorDescription: String? {
            switch self {
            case .unreadable(let name): "Frog Connect could not read \(name)."
            case .unsupported(let name): "\(name) is not a file Frog Connect can use. The original was kept."
            case .tooLarge(let name): "\(name) is too large."
            case .unwritable(let name): "Frog Connect could not save \(name). The previous file was kept."
            }
        }
    }

    /// The file's bytes, or nil when it does not exist.
    public static func read(_ url: URL, maximumBytes: Int) throws -> Data? {
        let name = url.lastPathComponent
        var info = stat()
        if lstat(url.path, &info) != 0 {
            if errno == ENOENT { return nil }
            throw Failure.unreadable(name)
        }
        guard (info.st_mode & S_IFMT) == S_IFREG else { throw Failure.unsupported(name) }
        guard info.st_size <= maximumBytes else { throw Failure.tooLarge(name) }
        let descriptor = open(url.path, O_RDONLY | O_NOFOLLOW)
        guard descriptor >= 0 else { throw Failure.unreadable(name) }
        defer { close(descriptor) }
        guard fstat(descriptor, &info) == 0, (info.st_mode & S_IFMT) == S_IFREG else { throw Failure.unsupported(name) }
        guard info.st_size <= maximumBytes else { throw Failure.tooLarge(name) }
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 16_384)
        while true {
            let count = Darwin.read(descriptor, &buffer, buffer.count)
            if count < 0 {
                if errno == EINTR { continue }
                throw Failure.unreadable(name)
            }
            if count == 0 { break }
            guard data.count + count <= maximumBytes else { throw Failure.tooLarge(name) }
            data.append(contentsOf: buffer.prefix(count))
        }
        return data
    }

    public static func write(_ data: Data, to url: URL) throws {
        let name = url.lastPathComponent
        let directory = url.deletingLastPathComponent()
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                    attributes: [.posixPermissions: 0o700])
        } catch {
            throw Failure.unwritable(name)
        }
        var info = stat()
        guard lstat(directory.path, &info) == 0, (info.st_mode & S_IFMT) == S_IFDIR, chmod(directory.path, 0o700) == 0 else {
            throw Failure.unwritable(name)
        }
        let temporary = directory.appendingPathComponent(".\(UUID().uuidString).tmp")
        let descriptor = open(temporary.path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
        guard descriptor >= 0 else { throw Failure.unwritable(name) }
        defer { close(descriptor); unlink(temporary.path) }
        try data.withUnsafeBytes { bytes in
            var offset = 0
            while offset < bytes.count {
                let count = Darwin.write(descriptor, bytes.baseAddress!.advanced(by: offset), bytes.count - offset)
                if count < 0 && errno == EINTR { continue }
                guard count > 0 else { throw Failure.unwritable(name) }
                offset += count
            }
        }
        guard fsync(descriptor) == 0, rename(temporary.path, url.path) == 0 else { throw Failure.unwritable(name) }
    }
}
