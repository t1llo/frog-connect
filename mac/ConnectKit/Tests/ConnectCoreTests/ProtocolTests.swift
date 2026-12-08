import CryptoKit
import Foundation
import Testing
@testable import ConnectCore

@Suite("Constants match the shared vectors")
struct ConstantsTests {
    @Test func everyWireConstant() {
        let c = Vectors.section("constants")
        #expect(CompanionBytes.hex(CompanionProtocol.magic) == c["magic"] as? String)
        #expect(CompanionProtocol.handshakeLength == c["handshakeLength"] as? Int)
        #expect(CompanionProtocol.nonceLength == c["nonceLength"] as? Int)
        #expect(CompanionProtocol.secretLength == c["secretLength"] as? Int)
        #expect(CompanionProtocol.tagLength == c["tagLength"] as? Int)
        #expect(CompanionProtocol.minSealedLength == c["minSealedLength"] as? Int)
        #expect(CompanionProtocol.maxSealedLength == c["maxSealedLength"] as? Int)
        #expect(CompanionProtocol.maxClipTCP == c["maxClipTCP"] as? Int)
        #expect(CompanionProtocol.maxClipBluetooth == c["maxClipBluetooth"] as? Int)
        #expect(Int(CompanionProtocol.pingIntervalTCP) == c["pingIntervalTCPSeconds"] as? Int)
        #expect(Int(CompanionProtocol.pingIntervalBluetooth) == c["pingIntervalBluetoothSeconds"] as? Int)
        #expect(Int(CompanionProtocol.receiveTimeout) == c["receiveTimeoutSeconds"] as? Int)
        #expect(CompanionProtocol.rememberedClipIDs == c["rememberedClipIDs"] as? Int)
        #expect(Int(CompanionProtocol.defaultTCPPort) == c["defaultTCPPort"] as? Int)
        #expect(CompanionProtocol.bonjourType == c["bonjourType"] as? String)
        #expect(CompanionProtocol.bonjourTXTKey == c["bonjourTXTKey"] as? String)
        #expect(CompanionProtocol.bleServiceUUID == c["bleServiceUUID"] as? String)
        #expect(CompanionProtocol.bleRxUUID == c["bleRxUUID"] as? String)
        #expect(CompanionProtocol.bleTxUUID == c["bleTxUUID"] as? String)
        #expect(CompanionProtocol.maxBluetoothChunk == c["bleMaxChunk"] as? Int)
        #expect(CompanionProtocol.bleLocalName == c["bleAdvertisedLocalName"] as? String)
        #expect(String(decoding: CompanionProtocol.infoC2S, as: UTF8.self) == c["infoC2S"] as? String)
        #expect(String(decoding: CompanionProtocol.infoS2C, as: UTF8.self) == c["infoS2C"] as? String)
        #expect(CompanionProtocol.platformMac == c["platformMac"] as? String)
        #expect(CompanionProtocol.platformAndroid == c["platformAndroid"] as? String)
        #expect(String(CompanionProtocol.version) == c["pairingVersion"] as? String)
        #expect(Vectors.root["version"] as? Int == CompanionProtocol.version)
    }
}

@Suite("Keys")
struct KeyTests {
    @Test func fixedVector() {
        let keys = Vectors.keys
        #expect(CompanionBytes.hex(keys.clientToServer.companionData) == Vectors.string("keys", "c2sKey"))
        #expect(CompanionBytes.hex(keys.serverToClient.companionData) == Vectors.string("keys", "s2cKey"))
    }

    @Test func saltOrderAndDirectionMatter() {
        let a = Vectors.keys
        let b = CompanionKeys.derive(secret: Vectors.secret, clientNonce: Vectors.serverNonce, serverNonce: Vectors.clientNonce)
        #expect(a.clientToServer.companionData != b.clientToServer.companionData)
        #expect(a.clientToServer.companionData != a.serverToClient.companionData)
    }

    /// HKDF-SHA256 per RFC 5869, written out by hand, agrees with CryptoKit.
    @Test func matchesManualHKDF() {
        let salt = Vectors.clientNonce + Vectors.serverNonce
        let prk = Data(HMAC<SHA256>.authenticationCode(for: Vectors.secret, using: SymmetricKey(data: salt)))
        let t1 = Data(HMAC<SHA256>.authenticationCode(for: CompanionProtocol.infoC2S + Data([1]), using: SymmetricKey(data: prk)))
        #expect(Vectors.keys.clientToServer.companionData == t1)
    }

    /// RFC 5869 appendix A, test cases 1 to 3 (the Kotlin suite checks the same).
    @Test(arguments: [
        ("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b", "000102030405060708090a0b0c", "f0f1f2f3f4f5f6f7f8f9", 42,
         "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
        ("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f404142434445464748494a4b4c4d4e4f",
         "606162636465666768696a6b6c6d6e6f707172737475767778797a7b7c7d7e7f808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9fa0a1a2a3a4a5a6a7a8a9aaabacadaeaf",
         "b0b1b2b3b4b5b6b7b8b9babbbcbdbebfc0c1c2c3c4c5c6c7c8c9cacbcccdcecfd0d1d2d3d4d5d6d7d8d9dadbdcdddedfe0e1e2e3e4e5e6e7e8e9eaebecedeeeff0f1f2f3f4f5f6f7f8f9fafbfcfdfeff",
         82,
         "b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87"),
        ("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b", "", "", 42,
         "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
    ])
    func rfc5869(ikm: String, salt: String, info: String, length: Int, okm: String) throws {
        let key = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: try #require(CompanionBytes.data(hex: ikm))),
                                         salt: try #require(CompanionBytes.data(hex: salt)),
                                         info: try #require(CompanionBytes.data(hex: info)), outputByteCount: length)
        #expect(CompanionBytes.hex(key.companionData) == okm)
    }
}

@Suite("Frames")
struct FrameTests {
    private let keys = Vectors.keys

    @Test func nonceLayout() {
        #expect(CompanionBytes.hex(Data(CompanionFrameCrypto.nonce(counter: 0x0102030405060708)))
                == Vectors.string("gcm", "nonceForCounter0102030405060708"))
        #expect(CompanionBytes.hex(Data(CompanionFrameCrypto.nonce(counter: 0))) == String(repeating: "0", count: 24))
    }

    /// NIST GCM test cases 13 and 14: a zero key and nonce (counter 0 gives the zero nonce).
    @Test func nistCases13And14() throws {
        let zero = SymmetricKey(data: Data(count: 32))
        #expect(CompanionBytes.hex(try CompanionFrameCrypto.seal(Data(), key: zero, counter: 0))
                == Vectors.string("gcm", "zeroKeyCounter0EmptyPlaintextSealed"))
        let sixteen = try CompanionFrameCrypto.seal(Data(count: 16), key: zero, counter: 0)
        #expect(CompanionBytes.hex(sixteen) == Vectors.string("gcm", "zeroKeyCounter0SixteenZeroBytesSealed"))
        #expect(try CompanionFrameCrypto.open(sixteen, key: zero, counter: 0) == Data(count: 16))
    }

    @Test func pingVector() throws {
        let plaintext = CompanionMessage.ping.encoded()
        #expect(CompanionBytes.hex(plaintext) == Vectors.string("ping", "plaintext"))
        let sealed = try CompanionFrameCrypto.seal(plaintext, key: keys.clientToServer, counter: 0)
        #expect(CompanionBytes.hex(sealed) == Vectors.string("ping", "sealedC2SCounter0"))
        #expect(try CompanionFrameCrypto.open(sealed, key: keys.clientToServer, counter: 0) == plaintext)

        var sealer = CompanionFrameSealer(key: keys.clientToServer)
        let frame = try sealer.seal(plaintext)
        #expect(CompanionBytes.hex(frame.prefix(4)) == "00000023")
        #expect(CompanionBytes.hex(frame) == Vectors.string("ping", "frameC2SCounter0"))
    }

    @Test func countersAdvanceAndMustMatch() throws {
        var sealer = CompanionFrameSealer(key: keys.serverToClient)
        let messages: [CompanionMessage] = [.ping, .pong, .ack(id: "x"), .unpair]
        var wire = Data()
        for message in messages { wire.append(try sealer.seal(message.encoded())) }
        #expect(sealer.counter == 4)

        var reader = CompanionFrameReader()
        var opener = CompanionFrameOpener(key: keys.serverToClient)
        var opened: [CompanionMessage] = []
        var index = wire.startIndex
        while index < wire.endIndex {
            let end = min(index + 7, wire.endIndex)
            reader.append(wire[index..<end])
            index = end
            while let sealed = try reader.readSealedFrame() {
                opened.append(try CompanionMessage.decode(try opener.open(sealed)))
            }
        }
        #expect(opened == messages)

        var fresh = CompanionFrameSealer(key: keys.serverToClient)
        let frame = Data(try fresh.seal(CompanionMessage.ping.encoded()).dropFirst(4))
        #expect(throws: CompanionFrameError.decryptFailed) { try CompanionFrameCrypto.open(frame, key: keys.serverToClient, counter: 1) }
        #expect(throws: CompanionFrameError.decryptFailed) { try CompanionFrameCrypto.open(frame, key: keys.clientToServer, counter: 0) }
        var tampered = frame
        tampered[tampered.startIndex] ^= 1
        #expect(throws: CompanionFrameError.decryptFailed) { try CompanionFrameCrypto.open(tampered, key: keys.serverToClient, counter: 0) }
    }

    @Test func frameLengthLimits() throws {
        var small = CompanionFrameReader()
        small.append(CompanionBytes.bigEndian(UInt32(15)))
        #expect(throws: CompanionFrameError.invalidLength(15)) { try small.readSealedFrame() }

        var big = CompanionFrameReader()
        big.append(CompanionBytes.bigEndian(UInt32(268_436_481)))
        #expect(throws: CompanionFrameError.invalidLength(268_436_481)) { try big.readSealedFrame() }

        var max = CompanionFrameReader()
        max.append(CompanionBytes.bigEndian(UInt32(268_436_480)))
        #expect(try max.readSealedFrame() == nil, "A valid length waits for its bytes")

        var capped = CompanionFrameReader()
        capped.append(CompanionBytes.bigEndian(UInt32(70_000)))
        #expect(throws: CompanionFrameError.invalidLength(70_000)) { try capped.readSealedFrame(maxLength: 65_536) }
    }

    @Test func handshakeRoundTrip() throws {
        let id = try #require(UUID(uuidString: "00112233-4455-6677-8899-AABBCCDDEEFF"))
        let handshake = CompanionHandshake(deviceID: id, nonce: Vectors.clientNonce)
        let bytes = handshake.encoded()
        #expect(bytes.count == 52)
        #expect(CompanionBytes.hex(bytes.prefix(20)) == "46524731" + "00112233445566778899aabbccddeeff")
        #expect(try CompanionHandshake.decode(bytes) == handshake)

        var bad = bytes
        bad[0] = 0x47
        #expect(throws: CompanionHandshake.DecodeError.wrongMagic) { try CompanionHandshake.decode(bad) }

        var reader = CompanionFrameReader()
        var sealer = CompanionFrameSealer(key: keys.clientToServer)
        reader.append(bytes + (try sealer.seal(CompanionMessage.ping.encoded())))
        #expect(try reader.readHandshake() == handshake)
        #expect(try reader.readSealedFrame() != nil)
    }

    @Test func transcriptHandshakesAreTheVectorBytes() {
        let client = CompanionHandshake(deviceID: Vectors.uuid("transcript", "clientID"), nonce: Vectors.clientNonce)
        let server = CompanionHandshake(deviceID: Vectors.uuid("transcript", "macID"), nonce: Vectors.serverNonce)
        #expect(client.encoded() == Vectors.hex("transcript", "clientHandshake"))
        #expect(server.encoded() == Vectors.hex("transcript", "serverHandshake"))
    }

    @Test func byteQueueHandsOverItsTailWithoutLosingBytes() {
        var queue = CompanionByteQueue()
        queue.append(Data([1, 2, 3, 4, 5, 6]))
        #expect(queue.read(2) == Data([1, 2]))
        queue.append(Data([7]))
        #expect(queue.read(5) == Data([3, 4, 5, 6, 7]))
        #expect(queue.count == 0)
        let slice = Data([9, 9, 1, 2, 3])[2...]
        queue.append(slice)
        #expect(queue.peekUInt32() == nil)
        #expect(queue.read(3) == Data([1, 2, 3]))
    }
}

@Suite("Messages")
struct MessageTests {
    @Test func pingIsExact() {
        let data = CompanionMessage.ping.encoded()
        #expect(String(data: data.dropFirst(4), encoding: .utf8) == #"{"type":"ping"}"#)
    }

    @Test func roundTrips() throws {
        let body = Data("héllo ✓".utf8)
        let messages: [CompanionMessage] = [
            .hello(name: "Test Mac", platform: "macos", version: 1),
            .clip(CompanionClipHeader(id: "clip-1", kind: .text, mime: "text/plain", size: body.count), body: body),
            .clip(CompanionClipHeader(id: "clip-2", kind: .file, mime: "application/pdf", name: "a/b.pdf", size: 3), body: Data([1, 2, 3])),
            .clip(CompanionClipHeader(id: "clip-3", kind: .image, mime: "image/png", size: 0), body: Data()),
            .ack(id: "clip-1"),
            .ping, .pong, .unpair,
        ]
        for message in messages {
            #expect(try CompanionMessage.decode(message.encoded()) == message)
        }
    }

    @Test func layout() throws {
        let body = Data([0xDE, 0xAD])
        let encoded = CompanionMessage.clip(CompanionClipHeader(id: "i", kind: .image, mime: "image/png", size: 2), body: body).encoded()
        let h = Int(CompanionBytes.uint32(encoded, at: 0))
        let header = try #require(try JSONSerialization.jsonObject(with: encoded.subdata(in: 4..<4 + h)) as? [String: Any])
        #expect(header["type"] as? String == "clip")
        #expect(header["kind"] as? String == "image")
        #expect(header["size"] as? Int == 2)
        #expect(header["name"] == nil)
        #expect(encoded.suffix(2) == body)
    }

    @Test func decodesFromASlice() throws {
        let body = Data("x".utf8)
        let message = CompanionMessage.clip(CompanionClipHeader(id: "s", kind: .text, mime: "text/plain", size: 1), body: body)
        let padded = Data([0, 0, 0]) + message.encoded()
        #expect(try CompanionMessage.decode(padded[3...]) == message)
    }

    @Test func unknownTypesAndFieldsAreTolerated() throws {
        func frame(_ json: String) -> Data {
            let j = Data(json.utf8)
            return CompanionBytes.bigEndian(UInt32(j.count)) + j
        }
        #expect(try CompanionMessage.decode(frame(#"{"type":"future","x":1}"#)) == .unknown(type: "future"))
        #expect(try CompanionMessage.decode(frame(#"{"type":"ping","extra":[1,2]}"#)) == .ping)
        #expect(try CompanionMessage.decode(frame(#"{"type":"clip","id":"a","kind":"video","mime":"v","size":0}"#)) == .unknown(type: "clip"))
        #expect(try CompanionMessage.decode(frame(#"{"type":"hello","name":"Test phone","platform":"android","version":1,"model":"x"}"#))
                == .hello(name: "Test phone", platform: "android", version: 1))
        #expect(throws: CompanionMessage.DecodeError.missingField("type")) { try CompanionMessage.decode(frame(#"{"kind":"x"}"#)) }
        #expect(throws: CompanionMessage.DecodeError.truncated) { try CompanionMessage.decode(Data([0, 0, 0, 9, 1])) }
    }

    @Test func transcriptPlaintextsDecodeInEitherKeyOrder() throws {
        // The phone writes insertion order, the Mac sorted keys; both decode.
        #expect(try CompanionMessage.decode(Vectors.hex("transcript", "phoneHelloPlaintext"))
                == .hello(name: "Test phone", platform: "android", version: 1))
        let macHello = CompanionMessage.hello(name: "Test Mac", platform: "macos", version: 1)
        #expect(macHello.encoded() == Vectors.hex("transcript", "macHelloPlaintext"))
        let ack = CompanionMessage.ack(id: "00000000-0000-4000-8000-000000000002")
        #expect(ack.encoded() == Vectors.hex("transcript", "macAckPlaintext"))
        let file = CompanionMessage.clip(CompanionClipHeader(id: "00000000-0000-4000-8000-000000000003", kind: .file,
                                                             mime: "application/pdf", name: "Report Q3.pdf", size: 3),
                                         body: Data([1, 2, 3]))
        #expect(file.encoded() == Vectors.hex("transcript", "macFileClipPlaintext"))
        let text = try CompanionMessage.decode(Vectors.hex("transcript", "phoneTextClipPlaintext"))
        let body = Vectors.hex("transcript", "phoneTextClipBody")
        #expect(text == .clip(CompanionClipHeader(id: "00000000-0000-4000-8000-000000000002", kind: .text, mime: "text/plain",
                                                   size: body.count), body: body))
    }
}

@Suite("Pairing URL")
struct PairingURLTests {
    @Test func format() throws {
        let hosts = try #require(Vectors.section("pairingURL")["hosts"] as? [String])
        let url = CompanionPairingURL(macID: Vectors.uuid("pairingURL", "macID"), macName: Vectors.string("pairingURL", "macName"),
                                      secret: Vectors.hex("pairingURL", "secret"),
                                      port: UInt16(Vectors.int("pairingURL", "port")), hosts: hosts)
        #expect(url.string == Vectors.string("pairingURL", "string"))
        #expect(url.string.hasPrefix(Vectors.string("constants", "pairingScheme")))
        #expect(CompanionPairingURL(string: url.string) == url)
    }

    @Test func reservedCharactersInName() {
        let name = Vectors.string("pairingURL", "reservedName")
        let url = CompanionPairingURL(macID: UUID(), macName: name, secret: Vectors.secret, port: 1, hosts: [])
        #expect(url.string.contains("&n=\(Vectors.string("pairingURL", "reservedNameEncoded"))&"))
        #expect(url.string.hasSuffix("&h="))
        #expect(CompanionPairingURL(string: url.string)?.macName == name)
    }

    @Test func base64URL() {
        let data = Vectors.hex("pairingURL", "base64urlInput")
        #expect(CompanionBytes.base64URL(data) == Vectors.string("pairingURL", "base64urlOutput"))
        #expect(CompanionBytes.data(base64URL: "-_-_AA") == data)
        #expect(CompanionBytes.data(base64URL: "-_-_AA==") == nil)
    }
}
