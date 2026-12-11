# Frog Connect

[![Android](https://github.com/t1llo/frog-connect/actions/workflows/android.yml/badge.svg)](https://github.com/t1llo/frog-connect/actions/workflows/android.yml)
[![Mac](https://github.com/t1llo/frog-connect/actions/workflows/mac.yml/badge.svg)](https://github.com/t1llo/frog-connect/actions/workflows/mac.yml)
[![Secret scan](https://github.com/t1llo/frog-connect/actions/workflows/secret-scan.yml/badge.svg)](https://github.com/t1llo/frog-connect/actions/workflows/secret-scan.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

Copy on your Mac, paste on your Android phone, and back: the clipboard and files move between them,
end-to-end encrypted, with no server and no account.

![Frog Connect on a Mac, the pairing screen of Frog Companion, and Frog Keyboard with a clip from the Mac](docs/screenshots/hero.png)

Frog Connect is two apps that talk straight to each other over your Wi-Fi, or over Bluetooth LE when
there is no shared network:

- **Frog Connect for Mac**, a small menu bar app ([`mac/`](mac/README.md)).
- **Frog Companion for Android**, with **Frog Keyboard**, a keyboard that works like Gboard and sends
  what you copy to your Mac ([`android/`](android/README.md)).

## What you get

### Frog Companion (Android)

- **Clipboard both ways.** What you copy on the Mac lands on the phone's clipboard. What you copy on the
  phone lands on the Mac's clipboard, on its own while Frog Keyboard is your keyboard.
- **Files both ways.** Files from the Mac are saved to Downloads. Send photos and files to the Mac from
  the share sheet (**Send to Mac**).
- **One tap to send the clipboard** from the notification, a Quick Settings tile or the launcher shortcut.
- **History** of recent clips in both directions; tap one to copy it again.
- **Reconnects on its own**: the Mac's last address, then Bonjour, then Bluetooth LE.

### Frog Keyboard

Android 10 and later let only the app on screen and the keyboard in use read the clipboard. So Frog
Companion includes a full keyboard: while it is your keyboard, every copy, in every app, goes to your Mac.
Nothing flashes on screen and no accessibility access is needed.

- **Looks and works like Gboard**: the toolbar, the long-press accents, two symbol pages, the number
  pad in number fields, an Enter key that follows the field, cursor control on the space bar, one-handed
  mode, a text-editing panel and a resizable keyboard.
- **Glide typing**: slide through the letters of a word; the guesses show live and the word goes in when
  you lift.
- **Suggestions, auto-correction and next-word predictions, offline**, from bundled dictionaries of about
  100,000 words per language plus the words you type, which stay on the phone. Nothing is learned in
  password fields or incognito tabs.
- **Emoji**: an emoji panel like Gboard's, with recently used emoji, every Unicode 18.0 emoji the phone
  can draw, skin tones, search by name in every keyboard language, and emoticons.
- **Clipboard panel** with pinned and recent clips from the phone and the Mac.
- **Mac clips above the keys**: what you copy on the Mac waits in the suggestion strip, one tap to paste.
- **Password-manager chips**: Bitwarden, 1Password and Google Password Manager show their logins in the
  strip (Android 11 and later). The password manager draws them, so the keyboard never sees the passwords.
- **Copies sync to the Mac automatically.** Clips an app marks as sensitive stay on the phone, except
  short numeric one-time codes.
- **Languages**: English (QWERTY), German (QWERTZ, Swiss German, and QWERTZ with ä/ö/ü keys), French
  (AZERTY), Spanish, Italian, Portuguese and Dutch.

Not there yet: voice typing. GIFs, stickers and Emoji Kitchen are left out because they need Google's
content service.

| Suggestions while you type | Dark mode |
| --- | --- |
| ![Frog Keyboard suggesting "station" and "stay" after "sta"](docs/screenshots/keyboard-typing-light.png) | ![Frog Keyboard in dark mode](docs/screenshots/keyboard-typing-dark.png) |
| **A clip from your Mac, above the keys** | **The clipboard panel** |
| ![The clip "Dinner at 8?" from the Mac waiting in the suggestion strip](docs/screenshots/keyboard-mac-clip-light.png) | ![The clipboard panel with a pinned clip and recent clips](docs/screenshots/keyboard-clipboard-light.png) |

**The emoji panel**

<img src="docs/screenshots/keyboard-emoji-light.png" width="49%" alt="Frog Keyboard's emoji panel">

### Frog Connect (Mac)

- **A menu bar app.** The icon shows whether your phone is connected; the window holds pairing, sending,
  recent items and settings.
- **Pairing by QR code.** The code holds a one-time key, pairs one phone and expires after ten minutes.
- **Clipboard both ways**, automatically. Passwords, keys and copies apps mark as private never leave the
  Mac.
- **Files both ways**: from the menu, the window or by dropping them on it, up to 200 MB each. Files from
  the phone go to Downloads, or a folder you choose.
- **Wi-Fi first, Bluetooth LE as the fallback** when the Mac and the phone share no network. Files over
  1 MB wait for Wi-Fi.

| Light | Dark |
| --- | --- |
| ![Frog Connect's window with a connected phone](docs/screenshots/connected-light.png) | ![The same window in dark mode](docs/screenshots/connected-dark.png) |

## Privacy

- **End-to-end encrypted.** Pairing makes a 32-byte secret on the Mac, which reaches the phone once,
  inside the QR code. Each connection derives fresh keys from it with HKDF-SHA256 and a random nonce from
  each side, and seals every message with AES-256-GCM. The secret is kept in the Mac's login Keychain (not
  synced) and, on the phone, wrapped by an Android Keystore key.
- **No server, no account, no analytics.** The Mac and the phone talk directly, on your network or over
  Bluetooth. No ads, no tracking.
- **Passwords stay put.** The Mac never sends copies marked concealed, transient or auto-generated, or
  text that looks like a password or key. The phone never sends clips an app marks as sensitive, except
  short numeric one-time codes.
- **The keyboard keeps to itself.** Learned words and recent emoji stay on the phone.
- **Recent items on the Mac stay in memory** and are gone when you quit.

The whole wire format is in [protocol/README.md](protocol/README.md).

## Install

**Android** (10 or later): [Frog Companion on Google Play](https://play.google.com/store/apps/details?id=com.tillo.frogcompanion).
It may still be in testing there; if the page doesn't open for you, build it from source (below).

**Mac** (macOS 14 or later): signed builds on [GitHub Releases](https://github.com/t1llo/frog-connect/releases)
are coming soon. Until then, build it from source (below); it takes one `xcodebuild` command.

## Getting started

1. **On your Mac**, open Frog Connect, click its icon in the menu bar and choose **Pair a Phone…**.
   macOS asks to let Frog Connect use Bluetooth and the local network: allow both, so your phone can find
   the Mac.
2. **On your phone**, open Frog Companion, tap **Scan pairing code** and point it at the code. Copies and
   files now move both ways.
3. **Turn on Frog Keyboard** from the card in the app (**Turn on Frog Keyboard**, then **Switch to Frog
   Keyboard**), so every copy on the phone reaches the Mac without a tap.

To send copies automatically on recent macOS, choose **Always Allow** for Frog Connect under System
Settings → Privacy & Security → Paste from Other Apps. If macOS asks when you first copy something,
Frog Connect stops reading the clipboard on its own after that question, so it never repeats, and starts
again as soon as the setting allows it.

| The code on the Mac | Frog Companion on the phone |
| --- | --- |
| ![Frog Connect showing a pairing code](docs/screenshots/pairing-light.png) | <img src="docs/screenshots/android-pairing-light.png" width="240" alt="Frog Companion's pairing screen"> |

## Moving from Frog's Phone feature

Frog Connect replaces Phone in the Frog app. Don't use both at once: they would both answer your phone.

1. Install Frog Connect and open it.
2. In Frog, open **Features** and turn **Phone** off.
3. In Frog Connect, choose **Move from Frog…** and click **Allow** when macOS asks to use the pairing key
   Frog stored. Your phone reconnects by itself; no new code to scan.

Prefer a fresh start? In Frog → Phone, click **Unpair** while your phone is connected (this removes the
Mac from the phone too), turn Phone off, then **Pair a Phone…** in Frog Connect.

Older versions of Frog Companion on Android may still say "Frog" in places. On your Mac, that's now Frog
Connect. If both run anyway, Frog Connect shows a warning in its window and menu, and never changes the
other app.

## Repository layout

```
android/            Frog Companion and Frog Keyboard (Kotlin, Gradle)      → android/README.md
mac/                Frog Connect for Mac (Swift, SwiftUI and AppKit)        → mac/README.md
protocol/           the wire protocol both apps speak, and its shared test vectors
scripts/            check-public.sh, the public-repository gate
docs/screenshots/   the images in these READMEs
.github/workflows/  CI: Android, Mac, a secret scan and the public-repository gate
```

## Building

**Android** needs JDK 17 or later and the Android SDK (compile SDK 37). Point the build at them with
`JAVA_HOME` and `ANDROID_HOME`, or a `local.properties` file with `sdk.dir=...` (never committed):

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release builds, signing and the dictionary build are in [android/README.md](android/README.md).

**Mac** needs macOS 14 or later and Xcode 26 or later:

```bash
cd mac
swift test                      # ConnectKit: protocol, crypto, session, pairing, transports
xcodebuild -project FrogConnect.xcodeproj -scheme "Frog Connect" -configuration Debug \
  -derivedDataPath ../build/DerivedData build CODE_SIGN_IDENTITY=-
make check                      # project sanity and scripts/check-public.sh
```

Signing with your own identity, demo mode and every `make` target are in [mac/README.md](mac/README.md).

Both test suites check [`protocol/test-vectors.json`](protocol/test-vectors.json): `swift test` in `mac/`
and `ProtocolVectorsTest` in `android/`.

## Contributing

Issues and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) has the short version: build and
test both apps, keep the protocol byte for byte compatible with its test vectors, and keep secrets and
personal data out of the repository (`scripts/check-public.sh` checks). To report a security issue,
see [SECURITY.md](SECURITY.md).

## Licence

MIT, see [LICENSE](LICENSE). Copyright (c) 2026 Tillo Beffa.

The Android app bundles third-party fonts, icons, data, libraries and a little derived code under their
own licences. The full list is in [android/README.md](android/README.md#third-party-assets), and the
licence texts ship in the app (Settings → Open-source licences):

- **Fonts**: Frog Sans, Frog Key Sans, Frog Strip Sans and Frog Tile Sans, static instances of Google
  Sans Flex (Copyright 2015 The Google Sans Flex Authors, SIL Open Font License 1.1) for the keys,
  panels, suggestion strip and clipboard tiles: Modified Versions under the same licence, renamed. Licence:
  [`GoogleSansFlex-OFL.txt`](android/app/src/main/assets/licenses/GoogleSansFlex-OFL.txt).
- **Dictionaries**: AOSP LatinIME word lists (Apache License 2.0), Tatoeba sentences (CC BY 2.0 FR),
  Taskmaster-1/2/3 (CC BY 4.0, Google LLC), MultiWOZ 2.2 (MIT) and Unicode CLDR (Unicode License v3).
  Notices: [`assets/dict/NOTICE.txt`](android/app/src/main/assets/dict/NOTICE.txt), inputs:
  [`assets/dict/SOURCES.json`](android/app/src/main/assets/dict/SOURCES.json).
- **Emoji data** (no images or fonts): Unicode emoji-test.txt 18.0 and CLDR 49 annotations (Unicode
  License v3), and the AndroidX emoji2-emojipicker category lists (Apache License 2.0). Notices:
  [`assets/emoji/NOTICE.txt`](android/app/src/main/assets/emoji/NOTICE.txt).
- **Code**: the long-press panel's column placement and the US English long-press letters follow AOSP
  LatinIME (Apache License 2.0). Notice:
  [`aosp-latinime.txt`](android/app/src/main/assets/licenses/aosp-latinime.txt).
- **Icons**: Material Icons (Copyright Google LLC, Apache License 2.0) on the app's screens, from
  `material-icons-core` and in four drawables, and the keyboard's palette glyph from Material Symbols. Notice:
  [`material-icons.txt`](android/app/src/main/assets/licenses/material-icons.txt).
- **Libraries**: AndroidX and Jetpack Compose (The Android Open Source Project), Kotlin, kotlinx.coroutines
  and kotlinx.serialization (JetBrains), ZXing and ZXing Android Embedded, JSpecify and Guava
  ListenableFuture, all Apache License 2.0. Notice:
  [`third-party-libraries.txt`](android/app/src/main/assets/licenses/third-party-libraries.txt).

The Mac app has no third-party code. Emoji on the phone are drawn by the phone's own emoji font.

Gboard, Google, Android, Pixel, Google Sans and Google Password Manager are trademarks of Google LLC.
Frog Connect is an independent project, not affiliated with or endorsed by Google; it contains no Gboard
code, images or data.
