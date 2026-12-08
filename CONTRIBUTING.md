# Contributing

Thanks for helping. Issues and pull requests are welcome; for anything large, open an issue first so we
can agree on the approach.

## Build and test

Both apps build from a clean checkout with nothing but their usual tools (see the [README](README.md#building)).
Before you open a pull request, run what you touched:

```bash
# Android: JDK 17 or later and the Android SDK
(cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug)

# Mac: Xcode 26 or later
(cd mac && swift test)
(cd mac && xcodebuild -project FrogConnect.xcodeproj -scheme "Frog Connect" -configuration Debug \
  -derivedDataPath ../build/DerivedData build CODE_SIGN_IDENTITY=-)

# Both: the public-repository gate
scripts/check-public.sh
```

CI runs them on pull requests too: the Android and Mac jobs when a pull request touches `android/`,
`mac/` or `protocol/`, and the secret scan and `scripts/check-public.sh` on every pull request.

## Keep the protocol byte for byte

The Mac and the phone must keep understanding each other, and phones paired with older versions must
keep working. So:

- [`protocol/README.md`](protocol/README.md) is the specification. Both apps follow it exactly.
- [`protocol/test-vectors.json`](protocol/test-vectors.json) is checked by both test suites (`swift test`
  and `ProtocolVectorsTest`). Never change an existing value: that would break every paired phone.
- A change to the wire format updates the specification, the vectors and both apps in the same pull
  request, and both test suites pass against the new vectors.

## No secrets, no personal data

This is a public repository. Never commit:

- keys, tokens, passwords, keystores (`*.jks`, `*.keystore`), `keystore.properties`, `local.properties`
  or `mac/Config/Local.xcconfig` (all are git-ignored);
- signing team IDs or identities, real names, email addresses, device names or serial numbers, real IP
  addresses (use `192.0.2.x`, `198.51.100.x` or `203.0.113.x`), or home-folder paths;
- screenshots with real content. Use the Mac app's demo mode (`mac/README.md`) and, on Android, the debug
  build's keyboard playground with made-up text.

`scripts/check-public.sh` checks for most of this, and for `Co-Authored-By` or `Generated with` lines in
commit messages. List extra words to block (your own name or devices) one per line in
`scripts/.denylist`, which git ignores.

## Pull requests

- Small, focused commits with messages that say what changed and why.
- Add or update tests for behaviour you change, and screenshots for visible changes.
- Leave the Android `applicationId`, package name, `versionCode` and `versionName` alone; releases bump
  them.

By contributing you agree that your work is licensed under the [MIT License](LICENSE).
