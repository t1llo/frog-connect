package xyz.beffa.frog.companion.protocol

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.transport.BytePipe
import xyz.beffa.frog.companion.transport.CompanionBle
import xyz.beffa.frog.companion.transport.NsdFinder
import xyz.beffa.frog.companion.transport.PipeClosedException
import xyz.beffa.frog.companion.transport.Session
import xyz.beffa.frog.companion.transport.Transport
import java.io.File
import java.util.UUID

/**
 * The phone's protocol code against protocol/test-vectors.json, the vectors the Mac test suite
 * (mac/ConnectKit, ConnectCoreTests) checks too. Gradle passes the file's path in [Vectors.PROPERTY];
 * there is one copy, at the repository root.
 *
 * Header JSON key order differs between the two encoders (the Mac sorts keys, the phone keeps insertion
 * order), so the phone must produce the phone's plaintexts byte for byte and decode the Mac's.
 */
class ProtocolVectorsTest {

    @Test fun constants() = checkConstants(Vectors())

    @Test fun keysAndHkdf() = checkKeys(Vectors())

    @Test fun gcm() = checkGcm(Vectors())

    @Test fun pingFrame() = checkPing(Vectors())

    @Test fun pairingUrl() = checkPairingUrl(Vectors())

    @Test fun transcriptByteForByte() = checkTranscript(Vectors())

    @Test fun sessionReplaysTheTranscript() = checkSession(Vectors())

    /** Every value in the file is read by one of the checks above, so a vector added on the Mac side is not skipped here. */
    @Test
    fun everyVectorIsChecked() {
        val v = Vectors()
        checkConstants(v)
        checkKeys(v)
        checkGcm(v)
        checkPing(v)
        checkPairingUrl(v)
        checkTranscript(v)
        checkSession(v)
        assertEquals("vectors without a check", emptySet<String>(), v.allKeys() - v.read)
    }

    private fun checkConstants(v: Vectors) {
        assertEquals(1L, v.long(ROOT, "version"))
        val c = "constants"
        assertEquals(v.string(c, "magic"), Handshake.MAGIC.hex())
        assertEquals(v.int(c, "handshakeLength"), Handshake.SIZE)
        assertEquals(v.int(c, "handshakeLength"), Handshake(UUID.randomUUID(), ByteArray(Handshake.NONCE_SIZE)).encode().size)
        assertEquals(v.int(c, "nonceLength"), Handshake.NONCE_SIZE)
        assertEquals(v.int(c, "tagLength"), FrameCipher.TAG_BYTES)
        assertEquals(v.int(c, "tagLength"), FrameCipher(ByteArray(32)).seal(ByteArray(0)).size)
        assertEquals(v.long(c, "minSealedLength"), FrameLimits.MIN_SEALED.toLong())
        assertEquals(v.long(c, "maxSealedLength"), FrameLimits.MAX_SEALED.toLong())
        FrameLimits.check(v.long(c, "minSealedLength"))
        FrameLimits.check(v.long(c, "maxSealedLength"))
        assertThrows<ProtocolException> { FrameLimits.check(v.long(c, "minSealedLength") - 1) }
        assertThrows<ProtocolException> { FrameLimits.check(v.long(c, "maxSealedLength") + 1) }
        assertEquals(v.long(c, "maxClipTCP"), Limits.MAX_CLIP_TCP)
        assertEquals(v.long(c, "maxClipBluetooth"), Limits.MAX_CLIP_BLE)
        assertEquals(v.long(c, "pingIntervalTCPSeconds") * 1000, Limits.PING_AFTER_TCP_MS)
        assertEquals(v.long(c, "pingIntervalBluetoothSeconds") * 1000, Limits.PING_AFTER_BLE_MS)
        assertEquals(v.long(c, "receiveTimeoutSeconds") * 1000, Limits.RECEIVE_TIMEOUT_MS)
        assertEquals(v.int(c, "rememberedClipIDs"), Limits.DEDUPE_WINDOW)
        assertEquals(v.int(c, "defaultTCPPort"), Limits.TCP_PORT)
        assertEquals(v.string(c, "bonjourType"), NsdFinder.SERVICE_TYPE)
        assertEquals(v.string(c, "bonjourTXTKey"), NsdFinder.TXT_ID_KEY)
        assertEquals(UUID.fromString(v.string(c, "bleServiceUUID")), CompanionBle.SERVICE)
        assertEquals(UUID.fromString(v.string(c, "bleRxUUID")), CompanionBle.RX)
        assertEquals(UUID.fromString(v.string(c, "bleTxUUID")), CompanionBle.TX)
        assertEquals(v.int(c, "bleMaxChunk"), CompanionBle.MAX_ATTRIBUTE)
        // The Mac's advertised name is for people; the phone finds the Mac by the service UUID alone.
        v.markRead(c, "bleAdvertisedLocalName")
        // infoC2S, infoS2C, secretLength, pairingScheme, pairingVersion, platformAndroid and platformMac
        // are checked where the phone uses them: key derivation, pairing URLs and the hellos.
    }

    private fun checkKeys(v: Vectors) {
        val secret = v.hex("keys", "secret")
        val clientNonce = v.hex("keys", "clientNonce")
        val serverNonce = v.hex("keys", "serverNonce")
        val keys = SessionKeys.derive(secret, clientNonce, serverNonce)
        assertEquals(v.string("keys", "c2sKey"), keys.c2sKey.hex())
        assertEquals(v.string("keys", "s2cKey"), keys.s2cKey.hex())

        // HKDF-SHA256 itself, with the info strings from the constants.
        val salt = clientNonce + serverNonce
        val c2s = Hkdf.derive(secret, salt, v.string("constants", "infoC2S").toByteArray(Charsets.US_ASCII), 32)
        val s2c = Hkdf.derive(secret, salt, v.string("constants", "infoS2C").toByteArray(Charsets.US_ASCII), 32)
        assertEquals(v.string("keys", "c2sKey"), c2s.hex())
        assertEquals(v.string("keys", "s2cKey"), s2c.hex())
    }

    private fun checkGcm(v: Vectors) {
        assertEquals(v.string("gcm", "nonceForCounter0102030405060708"), FrameCipher.nonce(0x0102030405060708L).hex())

        val emptySealed = v.string("gcm", "zeroKeyCounter0EmptyPlaintextSealed")
        assertEquals(emptySealed, FrameCipher(ByteArray(32)).seal(ByteArray(0)).hex())
        assertArrayEquals(ByteArray(0), FrameCipher(ByteArray(32)).open(hex(emptySealed)))

        val zerosSealed = v.string("gcm", "zeroKeyCounter0SixteenZeroBytesSealed")
        assertEquals(zerosSealed, FrameCipher(ByteArray(32)).seal(ByteArray(16)).hex())
        assertArrayEquals(ByteArray(16), FrameCipher(ByteArray(32)).open(hex(zerosSealed)))

        // A flipped bit fails to authenticate.
        val tampered = hex(zerosSealed).also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows<ProtocolException> { FrameCipher(ByteArray(32)).open(tampered) }
    }

    private fun checkPing(v: Vectors) {
        val keys = v.vectorKeys()
        val plaintext = MessageCodec.encode(Message.Ping)
        assertEquals(v.string("ping", "plaintext"), plaintext.hex())
        val sealed = FrameCipher(keys.c2sKey).seal(plaintext)
        assertEquals(v.string("ping", "sealedC2SCounter0"), sealed.hex())
        assertEquals(v.string("ping", "frameC2SCounter0"), FrameLimits.frame(sealed).hex())
        assertEquals(Message.Ping, MessageCodec.decode(FrameCipher(keys.c2sKey).open(sealed)))
    }

    private fun checkPairingUrl(v: Vectors) {
        val p = "pairingURL"
        val url = v.string(p, "string")
        val scheme = v.string("constants", "pairingScheme")
        assertTrue(url.startsWith(scheme + "v=" + v.string("constants", "pairingVersion") + "&"))

        val code = PairingCode.parse(url) ?: throw AssertionError("the vector's pairing URL did not parse")
        assertEquals(UUID.fromString(v.string(p, "macID")), code.macId)
        assertEquals(v.string(p, "macName"), code.macName)
        assertArrayEquals(v.hex(p, "secret"), code.secret)
        assertEquals(v.int("constants", "secretLength"), code.secret.size)
        assertEquals(v.int(p, "port"), code.port)
        assertEquals(v.array(p, "hosts"), code.hosts)

        // Another scheme or version is not a pairing code.
        assertNull(PairingCode.parse(url.replaceFirst(scheme, "frog://other?")))
        assertNull(PairingCode.parse(url.replaceFirst("v=1&", "v=2&")))
        // A secret of another length is refused.
        val short = PairingCode.encodeBase64Url(v.hex(p, "secret").copyOf(31))
        assertNull(PairingCode.parse(url.replace(PairingCode.encodeBase64Url(v.hex(p, "secret")), short)))

        assertEquals(v.string(p, "base64urlOutput"), PairingCode.encodeBase64Url(v.hex(p, "base64urlInput")))
        assertArrayEquals(v.hex(p, "base64urlInput"), PairingCode.decodeBase64Url(v.string(p, "base64urlOutput")))

        // A name made of reserved characters, as the Mac percent-encodes it ('+' stays a plus).
        assertEquals(v.string(p, "reservedName"), PairingCode.percentDecode(v.string(p, "reservedNameEncoded")))
        val reserved = url.replace(Regex("&n=[^&]*"), "&n=" + v.string(p, "reservedNameEncoded"))
        assertEquals(v.string(p, "reservedName"), PairingCode.parse(reserved)?.macName)
    }

    /** The transcript with the vector's client nonce, through the phone's handshake, keys, codec and frames. */
    private fun checkTranscript(v: Vectors) {
        val t = "transcript"
        val clientId = UUID.fromString(v.string(t, "clientID"))
        val macId = UUID.fromString(v.string(t, "macID"))

        val client = Handshake(clientId, v.hex("keys", "clientNonce"))
        assertEquals(v.string(t, "clientHandshake"), client.encode().hex())
        val server = Handshake.decode(v.hex(t, "serverHandshake"))
        assertEquals(macId, server.deviceId)
        assertArrayEquals(v.hex("keys", "serverNonce"), server.nonce)

        val keys = SessionKeys.derive(v.hex("keys", "secret"), client.nonce, server.nonce)
        val sealer = FrameCipher(keys.c2sKey)
        val opener = FrameCipher(keys.s2cKey)

        // Phone → Mac, counter 0: the phone's hello.
        val phoneHello = Message.Hello(name = PHONE_NAME, platform = v.string("constants", "platformAndroid"), version = 1)
        val phoneHelloPlain = MessageCodec.encode(phoneHello)
        assertEquals(v.string(t, "phoneHelloPlaintext"), phoneHelloPlain.hex())
        assertEquals(v.string(t, "phoneHelloFrameC2S0"), FrameLimits.frame(sealer.seal(phoneHelloPlain)).hex())

        // Mac → phone, counter 0: the Mac's hello.
        val macHello = openFrame(opener, v.hex(t, "macHelloFrameS2C0"))
        assertEquals(v.string(t, "macHelloPlaintext"), macHello.hex())
        assertEquals(Message.Hello(MAC_NAME, v.string("constants", "platformMac"), v.int(ROOT, "version")), MessageCodec.decode(macHello))

        // Phone → Mac, counter 1: a text clip.
        val body = v.hex(t, "phoneTextClipBody")
        assertEquals(TEXT_BODY, body.toString(Charsets.UTF_8))
        val clipPlain = MessageCodec.encode(Message.Clip(TEXT_CLIP_ID, ClipKind.TEXT, "text/plain", null, body))
        assertEquals(v.string(t, "phoneTextClipPlaintext"), clipPlain.hex())
        assertEquals(v.string(t, "phoneTextClipFrameC2S1"), FrameLimits.frame(sealer.seal(clipPlain)).hex())

        // Mac → phone, counter 1: the ack for it.
        val ack = openFrame(opener, v.hex(t, "macAckFrameS2C1"))
        assertEquals(v.string(t, "macAckPlaintext"), ack.hex())
        assertEquals(Message.Ack(TEXT_CLIP_ID), MessageCodec.decode(ack))

        // Mac → phone, counter 2: a file clip.
        val file = openFrame(opener, v.hex(t, "macFileClipFrameS2C2"))
        assertEquals(v.string(t, "macFileClipPlaintext"), file.hex())
        assertFileClip(MessageCodec.decode(file))
    }

    /**
     * The phone's real [Session] against a Mac that answers with the transcript's server handshake and the
     * Mac's plaintexts. The session picks its own random nonce, so the Mac seals under the keys that nonce
     * gives; the phone's plaintexts must still be the transcript's byte for byte.
     */
    private fun checkSession(v: Vectors) = runBlocking {
        val t = "transcript"
        val toPhone = Channel<ByteArray>(Channel.UNLIMITED)
        val toMac = Channel<ByteArray>(Channel.UNLIMITED)
        val macSide = MemoryPipe(incoming = toMac, outgoing = toPhone)
        val handler = RecordingHandler(v)
        val session = Session(
            pipe = MemoryPipe(incoming = toPhone, outgoing = toMac),
            localId = UUID.fromString(v.string(t, "clientID")),
            localName = PHONE_NAME,
            macId = UUID.fromString(v.string(t, "macID")),
            secret = v.hex("keys", "secret"),
            handler = handler,
        )

        withTimeout(10_000) {
            val running = launch { session.run() }

            val clientHandshake = macSide.readExactly(Handshake.SIZE)
            val client = Handshake.decode(clientHandshake)
            // The transcript's handshake with this session's own nonce.
            assertEquals(v.string(t, "clientHandshake").substring(0, 40), clientHandshake.hex().substring(0, 40))
            macSide.write(v.hex(t, "serverHandshake"))

            val keys = SessionKeys.derive(v.hex("keys", "secret"), client.nonce, v.hex("keys", "serverNonce"))
            val opener = FrameCipher(keys.c2sKey)
            val sealer = FrameCipher(keys.s2cKey)

            assertEquals(v.string(t, "phoneHelloPlaintext"), macSide.readPlaintext(opener).hex())
            macSide.write(FrameLimits.frame(sealer.seal(v.hex(t, "macHelloPlaintext"))))

            // onOpen sends the text clip.
            assertEquals(v.string(t, "phoneTextClipPlaintext"), macSide.readPlaintext(opener).hex())
            macSide.write(FrameLimits.frame(sealer.seal(v.hex(t, "macAckPlaintext"))))
            macSide.write(FrameLimits.frame(sealer.seal(v.hex(t, "macFileClipPlaintext"))))

            // The phone stores the file clip and acks it.
            assertEquals(Message.Ack(FILE_CLIP_ID), MessageCodec.decode(macSide.readPlaintext(opener)))
            macSide.write(FrameLimits.frame(sealer.seal(MessageCodec.encode(Message.Unpair))))
            running.join()
        }

        assertEquals(Message.Hello(MAC_NAME, v.string("constants", "platformMac"), 1), handler.opened)
        assertEquals(listOf(TEXT_CLIP_ID), handler.acks)
        assertEquals(1, handler.clips.size)
        assertFileClip(handler.clips.single())
        assertTrue(handler.unpaired)
    }

    private fun assertFileClip(message: Message) {
        val clip = message as Message.Clip
        assertEquals(FILE_CLIP_ID, clip.id)
        assertEquals(ClipKind.FILE, clip.kind)
        assertEquals("application/pdf", clip.mime)
        assertEquals("Report Q3.pdf", clip.name)
        assertEquals(3L, clip.size)
        assertArrayEquals(byteArrayOf(1, 2, 3), clip.body)
    }

    private fun openFrame(opener: FrameCipher, frame: ByteArray): ByteArray {
        val n = FrameLimits.readLength(frame.copyOfRange(0, 4))
        FrameLimits.check(n)
        assertEquals(frame.size - 4L, n)
        return opener.open(frame.copyOfRange(4, frame.size))
    }

    private suspend fun MemoryPipe.readPlaintext(opener: FrameCipher): ByteArray {
        val n = FrameLimits.readLength(readExactly(4))
        FrameLimits.check(n)
        return opener.open(readExactly(n.toInt()))
    }

    private class RecordingHandler(private val v: Vectors) : Session.Handler {
        var opened: Message.Hello? = null
        val acks = mutableListOf<String>()
        val clips = mutableListOf<Message.Clip>()
        var unpaired = false

        override suspend fun onOpen(session: Session, mac: Message.Hello) {
            opened = mac
            val body = v.hex("transcript", "phoneTextClipBody")
            session.send(Message.Clip(TEXT_CLIP_ID, ClipKind.TEXT, "text/plain", null, body))
        }

        override suspend fun onClip(session: Session, clip: Message.Clip): Boolean {
            clips += clip
            return true
        }

        override suspend fun onAck(session: Session, id: String) {
            acks += id
        }

        override suspend fun onUnpair(session: Session) {
            unpaired = true
        }
    }

    /** An in-memory stream; chunk boundaries are arbitrary (7 bytes), as on Bluetooth. */
    private class MemoryPipe(
        private val incoming: Channel<ByteArray>,
        private val outgoing: Channel<ByteArray>,
    ) : BytePipe {
        override val transport = Transport.WIFI
        override val lastReceiveMillis: Long get() = System.nanoTime() / 1_000_000
        private var buffer = ByteArray(0)

        override suspend fun readExactly(n: Int): ByteArray {
            while (buffer.size < n) buffer += incoming.receiveCatching().getOrNull() ?: throw PipeClosedException()
            return buffer.copyOfRange(0, n).also { buffer = buffer.copyOfRange(n, buffer.size) }
        }

        override suspend fun write(vararg chunks: ByteArray) {
            for (chunk in chunks) chunk.toList().chunked(7).forEach { outgoing.send(it.toByteArray()) }
        }

        override fun close() {
            incoming.close()
            outgoing.close()
        }
    }

    /** protocol/test-vectors.json, recording which values were read. */
    private class Vectors {
        val read = mutableSetOf<String>()

        fun allKeys(): Set<String> = buildSet {
            for ((name, value) in root) {
                if (name.startsWith("_")) continue
                if (value is JsonObject) value.keys.filterNot { it.startsWith("_") }.forEach { add("$name.$it") } else add(name)
            }
        }

        fun markRead(section: String, key: String) {
            value(section, key)
        }

        fun string(section: String, key: String): String = value(section, key).jsonPrimitive.content
        fun long(section: String, key: String): Long = value(section, key).jsonPrimitive.long
        fun int(section: String, key: String): Int = value(section, key).jsonPrimitive.int
        fun hex(section: String, key: String): ByteArray = hex(string(section, key))
        fun array(section: String, key: String): List<String> = value(section, key).jsonArray.map { it.jsonPrimitive.content }

        fun vectorKeys(): SessionKeys = SessionKeys.derive(hex("keys", "secret"), hex("keys", "clientNonce"), hex("keys", "serverNonce"))

        private fun value(section: String, key: String) = if (section == ROOT) {
            read += key
            root[key] ?: error("No $key in test-vectors.json")
        } else {
            read += "$section.$key"
            (root[section] as? JsonObject)?.get(key) ?: error("No $section.$key in test-vectors.json")
        }

        companion object {
            const val PROPERTY = "frog.protocol.vectors"

            val root: JsonObject by lazy { Json.parseToJsonElement(file().readText()).jsonObject }

            /** From Gradle's system property, or found above the working directory (an IDE run). */
            private fun file(): File {
                System.getProperty(PROPERTY)?.let { path ->
                    return File(path).also { require(it.isFile) { "$PROPERTY points at $path, which is not a file" } }
                }
                var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
                while (dir != null) {
                    val candidate = File(dir, "protocol/test-vectors.json")
                    if (candidate.isFile) return candidate
                    dir = dir.parentFile
                }
                error("protocol/test-vectors.json not found; run the tests through Gradle, which sets -D$PROPERTY")
            }
        }
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return
            throw AssertionError("expected ${T::class.simpleName}, got $e", e)
        }
        throw AssertionError("expected ${T::class.simpleName}, nothing was thrown")
    }

    private companion object {
        const val ROOT = ""

        // What the transcript's plaintexts hold (protocol/test-vectors.json, transcript).
        const val PHONE_NAME = "Test phone"
        const val MAC_NAME = "Test Mac"
        const val TEXT_CLIP_ID = "00000000-0000-4000-8000-000000000002"
        const val TEXT_BODY = "héllo ✓"
        const val FILE_CLIP_ID = "00000000-0000-4000-8000-000000000003"
    }
}
