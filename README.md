# Frog Connect

Share the clipboard and files between your Mac and your Android phone, end-to-end encrypted, over Wi-Fi
or Bluetooth LE. No accounts, no servers.

![Frog Connect with a connected phone](docs/screenshots/connected-light.png)

- `mac/`: Frog Connect for Mac, a small menu bar app (this README).
- `android/`: Frog Companion and Frog Keyboard for Android ([its README](android/README.md)).
- `protocol/`: the wire protocol both sides speak, with [shared test vectors](protocol/test-vectors.json).

## What it does

- **Pair with a QR code.** The Mac shows a code; Frog Companion on the phone scans it. The code holds a
  one-time key and expires after ten minutes.
- **Clipboard both ways.** Text and images you copy on the Mac go to your connected phone (they show in
  the Frog Keyboard's clipboard chip), and copies from the phone land on the Mac's clipboard. Passwords,
  keys and copies apps mark as private never leave the Mac.
- **Files both ways.** Send files from the menu, the window or by dropping them on it; files from the
  phone are saved to Downloads (or a folder you choose) with a notification.
- **Wi-Fi first, Bluetooth when there is no shared network.** Large files (over 1 MB) wait for Wi-Fi.
- **A menu bar app.** The icon shows whether your phone is connected; the window holds pairing, sending,
  recent items and settings.

## Install and pair

1. Build the app (below) and move **Frog Connect.app** to Applications, then open it.
2. Click **Pair a Phone…**. macOS asks to let Frog Connect use Bluetooth and the local network: allow
   both, so your phone can find the Mac.
3. On your Android phone, open **Frog Companion**, tap **Scan pairing code** and point it at the code.
4. "Pixel 9 is paired" (with your phone's name): copies and files now move both ways.

![The pairing code](docs/screenshots/pairing-light.png)

To send copies automatically on recent macOS, choose **Always Allow** for Frog Connect under System
Settings → Privacy & Security → Paste from Other Apps. If macOS asks when you first copy something,
Frog Connect stops reading the clipboard on its own after that question, so it never repeats, and starts
again as soon as the setting allows it.

## Moving from Frog's Phone feature

Frog Connect replaces Phone in the Frog app. Don't use both at once: they would both answer your phone.

1. Install Frog Connect and open it.
2. In Frog, open **Features** and turn **Phone** off.
3. In Frog Connect, choose **Move from Frog…** and click **Allow** when macOS asks to use the pairing key
   Frog stored. Your phone reconnects by itself; no new code to scan.

Prefer a fresh start? In Frog → Phone, click **Unpair** while your phone is connected (this removes the
Mac from the phone too), turn Phone off, then **Pair a Phone…** in Frog Connect.

Older versions of Frog Companion on Android may still say "Frog" in places. On your Mac, that's now Frog Connect.

If both run anyway, Frog Connect shows a warning in its window and menu, and never changes the other app.

## Privacy

- **End-to-end encrypted.** Every item is sealed with AES-256-GCM under keys derived (HKDF-SHA256) from a
  pairing secret that never leaves your Mac and your phone. The secret sits in your login Keychain, not
  synced.
- **No servers, no accounts, no analytics.** The Mac and the phone talk directly on your network or over
  Bluetooth.
- **Recent items stay in memory** and are gone when you quit.
- **Passwords and marked copies are never sent**: text that looks like a password or key, and copies
  apps mark as concealed, transient or auto-generated, stay on the Mac.
- The app runs in the App Sandbox with the Hardened Runtime.

## Building

Needs macOS 14 or later and Xcode 26 or later. There is nothing to install besides Xcode.

```bash
cd mac

# Pure logic, the coordinator and a loopback TCP test (Swift package ConnectKit)
swift test

# The app, ad-hoc signed
xcodebuild -project FrogConnect.xcodeproj -scheme "Frog Connect" -configuration Debug \
  -derivedDataPath ../build/DerivedData build

# The app's own tests
xcodebuild -project FrogConnect.xcodeproj -scheme "Frog Connect" -configuration Debug \
  -derivedDataPath ../build/DerivedData test

# Run it, or run it with made-up data
open "../build/DerivedData/Build/Products/Debug/Frog Connect.app"
open "../build/DerivedData/Build/Products/Debug/Frog Connect.app" --args -FrogConnectDemo connected
```

`make -C mac test|build|run|demo|screenshots|release|check` wraps the same commands.

**Signing.** Builds are ad-hoc signed ("-") by default, so anyone can build and run them on their own Mac.
To sign with your own identity, copy `mac/Config/Local.xcconfig.example` to `mac/Config/Local.xcconfig`
(git ignores it) and set your identity and team there, and your own bundle ID (`FROG_CONNECT_BUNDLE_ID`,
`xyz.beffa.frog.connect` by default) if you publish builds. With ad-hoc signing every rebuild is a new app to
macOS, which may ask again for Bluetooth, Local Network and Keychain access; a Developer ID build keeps
its permissions.

Debug builds are called **Frog Connect Dev** and use their own bundle ID, Keychain items and settings,
so they never touch an installed copy.

**Demo mode** (Debug builds only): `-FrogConnectDemo connected|bluetooth|waiting|empty|pairing|paired|attention`
shows made-up states with nothing listening and nothing stored. `mac/Scripts/screenshots.sh` renders them
all; every screenshot here comes from it, never from a real pairing code.

**Android.** Frog Companion builds with Gradle (JDK 17 or later and the Android SDK; see
[android/README.md](android/README.md)):

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Both test suites check [`protocol/test-vectors.json`](protocol/test-vectors.json): `swift test` in `mac/` and
`ProtocolVectorsTest` in `android/`.

**Before publishing**, run `scripts/check-public.sh`. It fails on home-folder paths, email addresses,
signing teams, real IP addresses, key-shaped strings, the words in an untracked `scripts/.denylist`, and
attribution lines in commit messages.

## Layout

```
mac/
  Package.swift               ConnectKit: ConnectCore (protocol, crypto, session, pairing, rules)
  ConnectKit/                 and ConnectLink (TCP, Bluetooth LE, the phone link coordinator), with tests
  FrogConnect.xcodeproj       the app; every build setting is in Config/*.xcconfig
  FrogConnect/                App/ Platform/ Views/ Demo/ Resources/
  FrogConnectTests/           hosted tests for the AppKit parts
  Scripts/                    make-icon.swift, screenshots.sh
android/                      Frog Companion and Frog Keyboard (Kotlin, Gradle)
protocol/                     the protocol spec and the shared test vectors
scripts/check-public.sh       the public-repository gate
```

## License

MIT. See [LICENSE](LICENSE).
