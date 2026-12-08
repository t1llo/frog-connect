public import Foundation

public enum CompanionClipKind: String, Sendable, Codable, Hashable {
    case text
    case image
    case file
}

public struct CompanionClipHeader: Equatable, Sendable {
    public var id: String
    public var kind: CompanionClipKind
    public var mime: String
    public var name: String?
    public var size: Int

    public init(id: String, kind: CompanionClipKind, mime: String, name: String? = nil, size: Int) {
        self.id = id; self.kind = kind; self.mime = mime; self.name = name; self.size = size
    }
}

/// The plaintext of a frame: u32 H || JSON header || body (protocol §5).
public enum CompanionMessage: Equatable, Sendable {
    case hello(name: String, platform: String, version: Int)
    case clip(CompanionClipHeader, body: Data)
    case ack(id: String)
    case ping
    case pong
    case unpair
    /// A type, or clip kind, this version does not know. Receivers ignore it.
    case unknown(type: String)

    public enum DecodeError: Error, Equatable {
        case truncated
        case badHeader
        case missingField(String)
    }

    public var typeName: String {
        switch self {
        case .hello: "hello"
        case .clip: "clip"
        case .ack: "ack"
        case .ping: "ping"
        case .pong: "pong"
        case .unpair: "unpair"
        case .unknown(let type): type
        }
    }

    /// The JSON header: sorted keys, slashes unescaped, so `ping` is exactly `{"type":"ping"}`.
    public func encodedHeader() -> Data {
        var header: [String: Any] = ["type": typeName]
        switch self {
        case .hello(let name, let platform, let version):
            header["name"] = name
            header["platform"] = platform
            header["version"] = version
        case .clip(let clip, _):
            header["id"] = clip.id
            header["kind"] = clip.kind.rawValue
            header["mime"] = clip.mime
            if let name = clip.name { header["name"] = name }
            header["size"] = clip.size
        case .ack(let id):
            header["id"] = id
        case .ping, .pong, .unpair, .unknown:
            break
        }
        // Strings and numbers always serialize.
        return (try? JSONSerialization.data(withJSONObject: header, options: [.sortedKeys, .withoutEscapingSlashes]))
            ?? Data(#"{"type":"ping"}"#.utf8)
    }

    public func encoded() -> Data {
        let json = encodedHeader()
        var body = Data()
        if case .clip(_, let clipBody) = self { body = clipBody }
        var out = Data(capacity: 4 + json.count + body.count)
        out.append(CompanionBytes.bigEndian(UInt32(json.count)))
        out.append(json)
        out.append(body)
        return out
    }

    /// Decodes a frame's plaintext. A clip's body is a slice of `plaintext`, so a large one is not copied.
    public static func decode(_ plaintext: Data) throws -> CompanionMessage {
        let data = plaintext
        guard data.count >= 4 else { throw DecodeError.truncated }
        let h = Int(CompanionBytes.uint32(data, at: 0))
        guard data.count - 4 >= h else { throw DecodeError.truncated }
        let headerStart = data.startIndex + 4
        guard let object = try? JSONSerialization.jsonObject(with: data.subdata(in: headerStart..<headerStart + h)),
              let header = object as? [String: Any] else { throw DecodeError.badHeader }
        guard let type = header["type"] as? String else { throw DecodeError.missingField("type") }

        func string(_ key: String) throws -> String {
            guard let value = header[key] as? String else { throw DecodeError.missingField(key) }
            return value
        }
        func int(_ key: String) throws -> Int {
            guard let number = header[key] as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else {
                throw DecodeError.missingField(key)
            }
            return number.intValue
        }

        switch type {
        case "hello":
            return .hello(name: (header["name"] as? String) ?? "", platform: (header["platform"] as? String) ?? "",
                          version: (try? int("version")) ?? 0)
        case "clip":
            guard let kind = CompanionClipKind(rawValue: try string("kind")) else { return .unknown(type: type) }
            let clip = CompanionClipHeader(id: try string("id"), kind: kind, mime: try string("mime"),
                                           name: header["name"] as? String, size: try int("size"))
            return .clip(clip, body: data[(headerStart + h)...])
        case "ack": return .ack(id: try string("id"))
        case "ping": return .ping
        case "pong": return .pong
        case "unpair": return .unpair
        default: return .unknown(type: type)
        }
    }
}
