# Security

Frog Connect moves clipboards and files between a Mac and a phone, so security problems matter here. If
you find one, please report it privately.

## How to report

Use GitHub's private vulnerability reporting: open the repository's **Security** tab and choose
**Report a vulnerability** ([direct link](https://github.com/t1llo/frog-connect/security/advisories/new)).
Only the maintainers see the report.

Please don't open a public issue or pull request for a vulnerability until a fix is out.

A good report says:

- which app and version (Frog Connect for Mac, Frog Companion or Frog Keyboard), and the macOS or Android
  version;
- what an attacker can do, and from where (same Wi-Fi, Bluetooth range, another app on the phone, ...);
- the steps to reproduce it, or a proof of concept.

## What counts

For example: a way to read or inject clips without the pairing secret, to pair without the QR code, to
recover keys, to make either app send a clip it should keep (passwords, concealed or sensitive copies),
or to write files outside the folder the user chose. The protocol is specified in
[protocol/README.md](protocol/README.md).

Only the latest release of each app gets security fixes.
