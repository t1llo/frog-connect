# Frog Companion for Android

Frog Companion is the Android side of [Frog Connect](../README.md). It keeps your Android phone and Frog Connect for Mac in sync:

- What you copy on the Mac lands on the phone's clipboard. Files are saved to Downloads.
- What you copy on the phone lands on the Mac's clipboard on its own while **Frog Keyboard** is your keyboard, including codes you tap in an authenticator app.
- Shared text, photos and files go to the Mac from the share sheet; the notification, a Quick Settings tile and the launcher shortcut send the clipboard with one tap.
- The history keeps recent clips in both directions; tap one to copy it again.

### Frog Keyboard

Android 10+ lets only the app on screen and the keyboard in use read the clipboard. So Frog Companion includes a full keyboard, and while it is the keyboard in use it sees every copy, in every app, and sends it to the Mac. Nothing flashes on screen and no accessibility access is needed.

- Typing: English (QWERTY), German (QWERTZ, Swiss German, and QWERTZ with dedicated ä/ö/ü keys), French (AZERTY), Spanish (with ñ), Italian, Portuguese, and Dutch layouts; digits and accents on long-press, two symbol pages, number pad for number and phone fields, `@` and `/` keys in email and URL fields, an Enter key that follows the field (Search, Send, Next, Done), two-thumb rollover, slide on the space bar to move the cursor, swipe left or hold delete to delete words, double-tap Shift for caps lock, optional number row. Tap the globe key to switch between enabled languages (Settings → Frog Keyboard → Languages).
- Glide typing: slide through the letters of a word without lifting your finger, as on Gboard. A trail follows your finger, the best guesses show live in the strip, and the word goes in when you lift, with a space before the next glided or typed word but not before punctuation (which keeps the space for the word after it: "hello, world"). Tap a guess in the strip to swap the word, or press delete once to remove it. Shift and caps lock carry over; it is off in password, number and phone fields. The decoder is Frog's own (SHARK2-style shape and location matching over the bundled dictionaries, a short list of everyday word forms, and words you type often) and runs on the phone. Settings → Frog Keyboard → Glide typing turns it, or its trail, off.
- Suggestions, auto-correction and next-word predictions work offline from bundled dictionaries (about 100,000 words per language, with word pairs and triples) plus the words and word pairs you type, which stay on the phone. The strip shows what you typed on the left, the best word in the middle (bold when Space will put it in) and another word or up to two emoji on the right. Delete right after an auto-correction to undo it; tap the word you typed to keep it from then on; touch and hold a suggestion to remove it. Nothing is learned in password fields or incognito tabs.
- Toolbar, as on Gboard: the grid button on the left opens all features (hold and drag a tile onto the top row to customise it); the tools in between are one-handed mode, text editing, clipboard, settings and theme by default; the round button on the right is your Mac, and turns green while it is connected. While you type, the toolbar gives way to suggestions.
- Text editing panel (arrows, select, Home/End, select all, copy, paste, delete), one-handed mode (switch side, back to full width, resize) and resize mode (drag the handle to make the keys taller or shorter; it is remembered).
- Clipboard history: the strip shows the newest clip, from the Mac or copied here, for a minute (three for Mac clips; one tap pastes it, then offers Undo). The clipboard button opens a two-column clipboard history with pinned clips, recent clips from both the phone and your paired Mac, an on/off switch, an edit mode to pin, delete or select several, and clear recent — working on-device even when unpaired. As on Gboard, unpinned clips copied on the phone leave the history after an hour; Mac clips follow the Mac's history, and pinned clips stay.
- Password managers (Bitwarden, 1Password, Google Password Manager) show their logins as chips in the strip on Android 11+, as on Gboard. The chips are drawn by the password manager, so the keyboard never sees the passwords.
- The emoji key opens an emoji panel like Gboard's: recently used emoji, every Unicode 18.0 emoji the phone's font can draw in nine categories, skin tones and genders on long-press (the last choice sticks, and Settings has a default skin tone), search by name or keyword in all seven keyboard languages, and a :-) tab with emoticons and kaomoji. Backspace deletes a whole emoji, flags and family emoji included. Emoji are drawn by the phone's own emoji font, as they are in the app you type into; Apple's emoji artwork is Apple's and can't ship in an Android app. GIFs, stickers and Emoji Kitchen are left out: they need Google's content service.
- Clips an app marks sensitive (password managers) stay on the phone, except short numeric one-time codes.
- Long-press the space bar to pick a language, open Language settings or switch keyboards. With one language the globe key switches to the next keyboard, as on Gboard. Settings → Frog Keyboard has its switches.
- The keyboard's toolbar, key and panel glyphs (`KeyGlyphs`, `ToolbarIcons`, `ChipGlyphs`) are drawn in code for Frog, except the palette, which is Material Symbols'. The app's own screens use a few Material Icons, and the keyboard's fonts are made from Google Sans Flex; both are listed under [Third-party assets](#third-party-assets).

Turn it on from the card in the app: **Turn on Frog Keyboard** (Android's keyboard list), then **Switch to Frog Keyboard**. Not there yet: voice typing.

Once paired, the app reconnects on its own: it tries the Mac's last addresses, then Bonjour, then Bluetooth LE, retries at most every 15 seconds, and connects within moments when Wi-Fi comes back or the Mac's Bonjour service appears.

It connects over Wi-Fi when the phone and Mac share a network, and over Bluetooth LE when they don't. Everything is end-to-end encrypted with a key made during pairing. There is no server and no account.

The wire format is specified in [protocol/README.md](../protocol/README.md). The Mac and Android test suites check the same [test vectors](../protocol/test-vectors.json).

## Pairing

1. On your Mac, open [Frog Connect for Mac](https://github.com/t1llo/frog-connect/releases), click its icon in the menu bar and choose **Pair a Phone…**.
2. Open Frog Companion on the phone, tap **Scan pairing code** and point it at the QR code.

## Building

Requirements: JDK 17 or later and the Android SDK (compile SDK 37). Point the build at them with environment variables or a `local.properties` file (`sdk.dir=...`, never committed):

```sh
export JAVA_HOME=/path/to/jdk
export ANDROID_HOME=/path/to/android/sdk

./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Install it on a phone with USB debugging on:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Release builds

```sh
./gradlew :app:bundleRelease   # app/build/outputs/bundle/release/app-release.aab
./gradlew :app:assembleRelease # app/build/outputs/apk/release/
```

Release builds are minified with R8. They are signed when signing values are available, from a `keystore.properties` file next to `settings.gradle.kts`:

```properties
storeFile=/path/to/upload-keystore.jks
storePassword=...
keyAlias=...
keyPassword=...
```

or from the environment: `FROG_COMPANION_KEYSTORE`, `FROG_COMPANION_KEYSTORE_PASSWORD`, `FROG_COMPANION_KEY_ALIAS`, `FROG_COMPANION_KEY_PASSWORD`. Without them the release build is left unsigned. `keystore.properties`, `*.jks` and `*.keystore` are ignored by Git; keep keys out of this repository.

### Dictionaries

`app/src/main/assets/dict/<lang>.dict` are generated, not edited by hand. `tools/build_dictionaries.py` (Python 3, standard library only) downloads its inputs into a cache directory when they are missing, checks their hashes and rebuilds the files reproducibly:

```sh
python3 tools/build_dictionaries.py --cache /tmp/frog-dict-cache   # all languages; --langs en,de for some
```

They contain data from the [AOSP LatinIME word lists](https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/heads/main/dictionaries/) (Apache License 2.0, © The Android Open Source Project), word counts from [Tatoeba](https://tatoeba.org) sentences ([CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/)), English next-word counts from the user turns of [Taskmaster-1/2/3](https://github.com/google-research-datasets/Taskmaster) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), Google LLC) and [MultiWOZ 2.2](https://github.com/budzianowski/multiwoz) (MIT, © 2019 Paweł Budzianowski) and Unicode CLDR emoji annotations and emoji-test.txt (Unicode License v3, © Unicode, Inc.). `assets/dict/NOTICE.txt` ships the attributions and licence texts in the app; `assets/dict/SOURCES.json` lists the exact inputs.

Every input is pinned by SHA-256. Tatoeba only serves its latest weekly export, so rebuilding the shipped files byte for byte needs the cached exports they were built from; `--new-corpus` accepts a newer export and records its hashes (update `TATOEBA_SHA256` in the same commit). Offensive words stay in the files so they are never "corrected" away, but they are flagged and never suggested or predicted: the AOSP `offensive` and `possibly_offensive` marks plus the script's curated per-language block and allow lists.

### Keyboard playground and device tools

Debug builds include a keyboard playground: one focused text field of the type you pass, with made-up Mac and password-manager features so screenshots and tests need no Mac, no password manager and no real data. `app/src/debug/java/xyz/beffa/frog/companion/debug/KeyboardPlaygroundActivity.kt` lists every option.

```sh
adb shell am start -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.KeyboardPlaygroundActivity \
    --es field text --es mac_demo connected --es mac_clip 'Dinner at 8?'
```

`tools/keyboard_capture.py` (side-by-side screenshots of Gboard and Frog Keyboard) and `tools/keyboard_quality.py` (the same scripted taps and glides on both, compared by what lands in the field) drive that playground over adb. They need Python 3 with Pillow (`pip install pillow`), `adb` on the `PATH` or under `ANDROID_HOME`, and an emulator with a 1080 × 2412 screen at 480 dpi, since their key coordinates are fixed. The unit tests replay the quality runs on the JVM (`DeviceEvalReplayTest`, `GlideNoisyEvalTest`), so you don't need a device to run them.

## Layout

```
app/src/main/java/xyz/beffa/frog/companion/
  protocol/   handshake, HKDF keys, AES-GCM frames, messages, pairing QR
  transport/  TCP, Bluetooth LE GATT pipe, NSD discovery, the session
  service/    foreground service, connection controller, notifications
  clipboard/  reading and writing the clipboard, share target, tile, sender activity
  keyboard/   Frog Keyboard: input method service, key view, strip, clip panel, text rules, clip sync
  data/       pairing store (secret wrapped by an Android Keystore key), history
  ui/         Compose screens and Frog's design tokens (Theme.kt)
app/src/test/ protocol tests, including the shared vectors in ../protocol/test-vectors.json
```

The application ID is `com.tillo.frogcompanion`; the Kotlin package is `xyz.beffa.frog.companion`.

## Third-party assets

Every notice below ships in the app and opens from **Settings → Open-source licences**.

- **Frog Sans** (`app/src/main/res/font/frog_sans_regular.ttf`, `frog_sans_medium.ttf`, `frog_sans_book.ttf`) and **Frog Key Sans** (`key_label_regular.ttf`, `key_label_medium.ttf`), the fonts of Frog Keyboard's keys and panels, made from **Google Sans Flex**. Copyright 2015 The Google Sans Flex Authors, licensed under the SIL Open Font License 1.1 (no Reserved Font Name). The bundled files are static instances of the variable font from [google/fonts](https://github.com/google/fonts/tree/main/ofl/googlesansflex) (regular wght 380 / wdth 86, medium wght 485 / wdth 100 and book wght 325 / wdth 86, optical size 15, ROND 0, built by `tools/key_font/instance_key_font.py`), subset to Latin, punctuation, currency and math characters. Frog Key Sans takes some glyphs from other locations of the same variable font, scaled or raised to match Gboard's key labels (listed in `tools/key_font/README.md`). All five are Modified Versions under the same licence, renamed so they are never mistaken for the original. Full licence: `app/src/main/assets/licenses/GoogleSansFlex-OFL.txt`. When the device ships Google Sans Text, the keyboard uses that instead.
- **Frog Strip Sans** (`app/src/main/res/font/strip_chip.ttf`, `strip_word.ttf`), the suggestion strip's clip chip label and suggestion words: plain static instances of the same Google Sans Flex variable font (chip wght 450 / wdth 86, words wght 344 / wdth 85, optical size 15, ROND 0, built by `tools/strip_font/instance_strip_font.py`, see `tools/strip_font/README.md`), subset like the key fonts and renamed. Copyright 2015 The Google Sans Flex Authors, SIL Open Font License 1.1 (no Reserved Font Name); Modified Versions under the same licence. Full licence: `app/src/main/assets/licenses/GoogleSansFlex-OFL.txt`. When the device ships Google Sans Text, the strip uses that instead.
- **Frog Tile Sans** (`app/src/main/res/font/frog_sans_tile.ttf`), the clipboard panel's clip text (tips and the My Mac page use Frog Sans Book): Frog Sans Book (wght 325 / wdth 86, optical size 15, ROND 0) from the same Google Sans Flex variable font, with its capitals, figures, ascenders, descenders, a few letters and the side bearings adjusted to match Gboard's clip tiles (built by `tools/tile_font/instance_tile_font.py`, which lists every change). A Modified Version under the SIL Open Font License 1.1, renamed. Full licence: `app/src/main/assets/licenses/GoogleSansFlex-OFL.txt`. When the device ships Google Sans Text, the keyboard uses that instead.
- **Material Icons** (Copyright Google LLC, Apache License 2.0): the check mark, settings gear and back arrow on the app's screens come from `androidx.compose.material:material-icons-core`, and the path data of four drawables is taken from Material Icons: `res/drawable/ic_kind_file.xml` (insert_drive_file), `ic_kind_image.xml` (image), `ic_dir_sent.xml` (arrow_outward) and `ic_dir_received.xml` (arrow_outward, turned); the keyboard's palette glyph (`ToolbarIcons`) is the path data of Material Symbols' palette (Outlined, weight 300, filled, 24 px). Notice and licence: `app/src/main/assets/licenses/material-icons.txt`.

## Third-party code

- **AOSP LatinIME** (Copyright (C) 2011 The Android Open Source Project, Apache License 2.0): the column placement of Frog Keyboard's long-press panel (`keyboard/MoreKeysPanel.kt`) is derived from LatinIME's `MoreKeysKeyboard.java`, and the US English long-press letters (`keyboard/Layouts.kt`) follow the English entries of its `KeyboardTextsTable.java`. The notice and the license text ship in the app as `app/src/main/assets/licenses/aosp-latinime.txt`.
- **Hex** (https://github.com/anomalyco/hex, Copyright (c) 2026 Christopher Langton, MIT License): parts of Frog Keyboard follow Hex's Android keyboard and its published black-box measurements of Gboard 15.1. Adapted: grapheme-safe space-bar cursor steps (`keyboard/Graphemes.kt`, `CursorTrack`, from Hex's `CursorSlide`), the Enter-key decision order for multi-line fields and labelled editor actions (`keyboard/TextEditing.kt`, `EditorActions.enter`, from Hex's `EnterPress`), the URL and no-suggestion field rules and their test cases (from Hex's `FieldTyping`), and the English contractions typed without an apostrophe (from Hex's `EnglishFixes`). Measurements taken from Hex's tests of Gboard: the space-bar cursor's start (17 dp, and only from 180 ms after touch-down) and step (12.6 dp), the double-space period window (1 s, inside Hex's 0.87–1.07 s bracket), and row heights by screen width and in landscape. The notice and licence text ship in the app as `app/src/main/assets/licenses/hex-mit.txt`.

## Third-party libraries

The APK includes these libraries, all under the Apache License 2.0; versions are in `gradle/libs.versions.toml`, and the notice with the licence text is `app/src/main/assets/licenses/third-party-libraries.txt`:

- AndroidX and Jetpack Compose, including Material 3 and material-icons-core (The Android Open Source Project);
- the Kotlin standard library, kotlinx.coroutines, kotlinx.serialization and JetBrains Java Annotations (JetBrains s.r.o.);
- ZXing core (ZXing authors) and ZXing Android Embedded (ZXing authors and Journey Mobile), for the pairing code scanner;
- JSpecify (The JSpecify Authors) and Guava ListenableFuture (The Guava Authors), pulled in by AndroidX.

## Third-party data

The emoji data in `app/src/main/assets/emoji/` is generated by `tools/gen_emoji.py` (run it again to move to a newer Unicode or CLDR release). It bundles no images or fonts. Full notices are in `app/src/main/assets/emoji/NOTICE.txt`:

- Unicode emoji-test.txt 18.0 and Unicode CLDR 49 annotations (emoji names and search keywords in en, de, fr, es, it, pt, nl): Copyright © Unicode, Inc., Unicode License v3.
- AndroidX emoji2-emojipicker category lists (emoji order and skin-tone/gender grouping): Copyright The Android Open Source Project, Apache License 2.0.

Frog Keyboard's row heights on screens other than 360 dp wide and in landscape (`keyboard/KeyboardGeometry.kt`, `KeyRows`) follow the black-box measurements of Gboard 15.1 published by **Hex** (https://github.com/anomalyco/hex, Copyright (c) 2026 Christopher Langton, MIT License). Only the measured numbers are used, no code.

## Trademarks

Gboard, Google, Android, Pixel, Google Sans and Google Password Manager are trademarks of Google LLC; Bitwarden and 1Password belong to their owners. Frog Connect is an independent project, not affiliated with or endorsed by Google. It contains no Gboard code, images or data: "like Gboard" describes how the keyboard behaves.
