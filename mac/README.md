# Frog Connect for Mac

The Mac side of [Frog Connect](../README.md): a small menu bar app that pairs with Frog Companion on an
Android phone and moves the clipboard and files between them, end-to-end encrypted, over Wi-Fi or
Bluetooth LE.

![Frog Connect with a connected phone](../docs/screenshots/connected-light.png)

- **Pair with a QR code.** The Mac shows a code; Frog Companion on the phone scans it. The code holds a
  one-time key, pairs one phone and expires after ten minutes.
- **Clipboard both ways.** Text and images you copy on the Mac go to your connected phone (they show in
  Frog Keyboard's clipboard chip), and copies from the phone land on the Mac's clipboard. Passwords,
  keys and copies apps mark as private never leave the Mac.
- **Files both ways.** Send files from the menu, the window or by dropping them on it; files from the
  phone are saved to Downloads (or a folder you choose) with a notification.
- **Wi-Fi first, Bluetooth when there is no shared network.** Large files (over 1 MB) wait for Wi-Fi.
- **A menu bar app.** The icon shows whether your phone is connected; the window holds pairing, sending,
  recent items and settings. Recent items stay in memory and are gone when you quit.
- The app runs in the App Sandbox with the Hardened Runtime.

## Building

Needs macOS 14 or later and Xcode 26 or later. There is nothing to install besides Xcode. Every command
runs from this folder (`mac/`).

```bash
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

The `Makefile` wraps the same commands:

| Target | What it does |
| --- | --- |
| `make test` | `swift test` |
| `make app-test` | the app's hosted tests (`xcodebuild test`) |
| `make build` | Debug build, ad-hoc signed unless `Config/Local.xcconfig` sets an identity |
| `make run` | build and open the app |
| `make demo SCENARIO=x` | build and open with made-up data (see Demo mode) |
| `make screenshots` | render every demo scenario, light and dark, into `../docs/screenshots` |
| `make release` | Release build (Developer ID signing needs `Config/Local.xcconfig`), then `release-check` |
| `make release-check` | fails if the Release app carries the `get-task-allow` debugging entitlement |
| `make check` | project sanity and the public-repository gate (`../scripts/check-public.sh`) |

**Signing.** Builds are ad-hoc signed ("-") by default, so anyone can build and run them on their own Mac.
To sign with your own identity, copy `Config/Local.xcconfig.example` to `Config/Local.xcconfig` (git
ignores it) and set your identity and team there, and your own bundle ID (`FROG_CONNECT_BUNDLE_ID`,
`xyz.beffa.frog.connect` by default) if you publish builds. With ad-hoc signing every rebuild is a new app
to macOS, which may ask again for Bluetooth, Local Network and Keychain access; a Developer ID build keeps
its permissions.

**Debug builds** are called **Frog Connect Dev** and use their own bundle ID, Keychain items and settings,
so they never touch an installed copy.

**Demo mode** (Debug builds only): `-FrogConnectDemo connected|bluetooth|waiting|empty|pairing|paired|attention`
shows made-up states with nothing listening and nothing stored. `Scripts/screenshots.sh` renders them
all; every Mac screenshot in this repository comes from it, never from a real pairing code.

## Layout

```
Package.swift               ConnectKit: ConnectCore (protocol, crypto, session, pairing, rules)
ConnectKit/                 and ConnectLink (TCP, Bluetooth LE, the phone link coordinator), with tests
FrogConnect.xcodeproj       the app; every build setting is in Config/*.xcconfig
FrogConnect/                App/ Platform/ Views/ Demo/ Resources/
FrogConnectTests/           hosted tests for the AppKit parts
Scripts/                    make-icon.swift, screenshots.sh
```

The wire protocol is specified in [protocol/README.md](../protocol/README.md); `swift test` checks the
shared [test vectors](../protocol/test-vectors.json).
