# Frog Companion protocol, version 1

Frog Connect (the Mac app in `mac/`) moves clipboard items and files between a Mac and the Frog Companion
app (in `android/`) on paired Android phones. The Mac is always the **server**; the phone is always the
**client**. The same byte stream runs over two transports: TCP on a shared Wi-Fi network, and a Bluetooth
LE GATT pipe when there is no shared network.

This protocol was first spoken by the Phone feature of the Frog app. Frog Connect speaks it byte for
byte, so a phone paired with either one works unchanged.

All integers are unsigned big-endian. "base64url" means RFC 4648 §5 without padding.

[`test-vectors.json`](test-vectors.json) holds fixed inputs and outputs that both the Mac (Swift) and the
Android (Kotlin) test suites check: constants, key derivation, AES-GCM, a ping frame, the pairing URL and
a full transcript of one session.

## 1. Identities and pairing

- Every install has a random **device ID**: a UUID, stored as 16 raw bytes on the wire (RFC 4122 byte
  order) and as a lowercase hyphenated string elsewhere.
- A pairing has one **secret**: 32 random bytes made by the Mac.

The Mac shows a QR code whose text is:

```
frog://pair?v=1&id=<mac uuid>&n=<mac name, percent-encoded>&k=<secret base64url>&p=<tcp port>&h=<comma-separated IPv4 addresses>
```

- `n` is percent-encoded as UTF-8 over everything but the RFC 3986 unreserved characters
  (`A–Z a–z 0–9 - . _ ~`): a space is `%20`, and `+` is a literal plus.
- UUIDs are parsed case-insensitively and written lowercase.
- `p` defaults to 47321 when absent.

While the QR code is shown (at most 10 minutes), that secret is the Mac's **pending secret**. The phone
stores the Mac's ID, name, secret, port and hosts, then connects. When the Mac receives a handshake from a
client ID it does not know, it uses the pending secret; if that client's `hello` decrypts, the Mac stores
`{clientId, name, secret}` permanently and clears the pending secret. A client ID the Mac does not know
while no pending secret exists is disconnected immediately, without a server handshake.

A pending secret pairs one phone. If the code was withdrawn, expired or already used by the time a
client's `hello` decrypts (its handshake came earlier), the Mac closes the connection without sending its
own `hello`, so the phone does not take itself for paired.

## 2. Handshake (cleartext)

Each side sends exactly 52 bytes:

| Bytes | Field |
| --- | --- |
| 4 | magic `FRG1` (ASCII `46 52 47 31`) |
| 16 | sender device ID |
| 32 | random nonce |

The client sends first. The server reads the client's 52 bytes, picks the secrets it may use for that
client ID (the stored one first, then the pending one), then sends its own 52 bytes. The client
disconnects if the server ID is not the paired Mac's ID. Either side disconnects on a wrong magic.

## 3. Keys

```
salt   = clientNonce || serverNonce                       (64 bytes)
c2sKey = HKDF-SHA256(ikm = secret, salt, info = "frog-companion/v1/c2s", L = 32)
s2cKey = HKDF-SHA256(ikm = secret, salt, info = "frog-companion/v1/s2c", L = 32)
```

The client encrypts with `c2sKey` and decrypts with `s2cKey`; the server does the opposite.

## 4. Frames

After the handshake every unit on the wire is a frame:

| Bytes | Field |
| --- | --- |
| 4 | `N`, length of `sealed` |
| N | `sealed` = AES-256-GCM ciphertext followed by the 16-byte tag |

- Nonce (12 bytes, never sent): 4 zero bytes followed by a u64 counter. Each direction has its own
  counter, starting at 0 for the first frame and adding 1 per frame.
- No additional authenticated data.
- `N` must be at least 16 and at most 268,436,480 (256 MiB + 1 KiB). Anything else, or a frame that
  fails to decrypt, closes the connection.

## 5. Messages (the plaintext of a frame)

| Bytes | Field |
| --- | --- |
| 4 | `H`, header length |
| H | header, UTF-8 JSON object |
| rest | body (may be empty) |

The header always has a `"type"`. Unknown types are ignored; unknown fields are ignored; a `clip` with
an unknown `kind` is ignored like an unknown type. Key order is free: the Mac writes sorted keys, the
phone writes insertion order, and both read either.

| type | Fields | Body |
| --- | --- | --- |
| `hello` | `name` (device name), `platform` (`"macos"` or `"android"`), `version` (1) | none |
| `clip` | `id` (UUID string), `kind` (`"text"`, `"image"` or `"file"`), `mime`, `name` (file name; files only, optional for images), `size` (body length) | the item |
| `ack` | `id` of the clip received | none |
| `ping` | — | none |
| `pong` | — | none |
| `unpair` | — | none |

- The first frame in each direction must be `hello`. The server sends its `hello` only after the
  client's `hello` decrypted and, for a new pairing, after it stored the phone.
- `text` bodies are UTF-8 with `mime` `text/plain`. `image` bodies are PNG or JPEG with the matching
  `mime`. `file` bodies are the raw file.
- A receiver sends `ack` after it has stored a clip. It remembers the last 64 clip IDs and drops a
  repeated ID silently (still acking it). A clip whose body length is not its `size`, or that is too
  large for the transport, is ignored without an `ack`.
- Send `ping` after 15 s without sending anything on TCP, 25 s on Bluetooth. Answer `ping` with `pong`.
  Close the connection after 60 s without receiving anything.
- On `unpair`, forget the other device and close.
- Maximum clip body: 200 MiB on TCP, 1 MiB on Bluetooth. A clip too large for the current transport is
  queued and sent when a TCP session opens.

### Server limits before authentication

These are implementation limits of the Mac; a real phone never reaches them, since it sends its
handshake and `hello` at once.

- The client's first frame (its `hello`) may be at most 64 KiB.
- A connection must finish the handshake and `hello` within 15 s of being accepted.
- At most 8 TCP connections may be waiting for their `hello` at once.

## 6. Wi-Fi transport

- The Mac listens on TCP port **47321** (or any free port if taken) and advertises Bonjour service type
  `_frogcompanion._tcp` with TXT record `id=<mac uuid>`, under the computer's default service name.
- The phone tries, in order: the hosts from the last successful connection and the QR code, then hosts
  found through Bonjour (NSD) whose TXT `id` matches. Connect timeout 3 s.

## 7. Bluetooth LE transport

- The Mac is the peripheral. It advertises service `F0C00001-2A32-4AC4-AF29-8824B655BF6F` and the local
  name `Frog`.
- Characteristics in that service:
  - `F0C00002-2A32-4AC4-AF29-8824B655BF6F` **rx**: the phone writes (write with response).
  - `F0C00003-2A32-4AC4-AF29-8824B655BF6F` **tx**: the Mac notifies; the phone subscribes.
- The characteristics carry the same byte stream as TCP (handshake, then frames), cut into chunks of any
  size up to the current limit: the phone requests MTU 517 and writes chunks of `min(MTU - 3, 512)` (an
  ATT value is at most 512 bytes); the Mac notifies chunks of
  `min(central.maximumUpdateValueLength, 512)`. Chunk boundaries mean nothing.
- The stream starts when the phone has subscribed to tx and writes its handshake. A new subscription
  resets the stream on the Mac. One phone at a time over Bluetooth.
- The phone uses Bluetooth only when no TCP connection works, and retries TCP every 30 s while on
  Bluetooth; when TCP succeeds, it drops the Bluetooth link.

## 8. Clipboard rules

- **Mac → phone**: Frog Connect watches the clipboard and sends text and images automatically (setting,
  on by default). It skips items marked `org.nspasteboard.ConcealedType`,
  `org.nspasteboard.TransientType` or `org.nspasteboard.AutoGeneratedType`, text that looks like a
  password or key, and changes it made itself. Files copied in Finder are sent only when the user
  chooses to, one `file` clip per file.
- **Phone → Mac**: Android 10+ lets only the focused app or the keyboard read the clipboard. While Frog
  Keyboard (the companion's own input method) is the keyboard in use, it listens for clipboard changes
  and sends every copy as a `clip`, except clips the source app marks
  `android.content.extra.IS_SENSITIVE` that are not short numeric one-time codes. With another keyboard
  and Automatic copy turned on (an accessibility service the user enables), the phone notices a copy and
  sends it like any other. It skips clips it just received from the Mac and a repeat of the clip it sent
  last. Without it, the phone sends on a tap: a notification action, a Quick Settings tile, or the share
  sheet.
- **Receiving on the Mac**: text and images go onto the clipboard (text that looks like a secret is
  marked concealed and kept to this Mac). Files are saved to Downloads, or the folder chosen in Settings.
