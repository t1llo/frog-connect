# Frog spell checker

Apps underline words through Android's system spell checker, which on most phones is Gboard's. For a
dialect with no dictionary, such as Swiss German, that underlines nearly every word and offers corrections
nobody wants. Frog ships its own spell checker, which Android can use instead.

## What it does

- **Frog spell checker** (`keyboard/spell/FrogSpellCheckerService`) is a `SpellCheckerService` declared in
  the manifest with `res/xml/spellchecker.xml` (English, German, German (Switzerland), French, Italian,
  Spanish, Portuguese, Dutch). Choose it on Android's spell checker page, which the Settings row below
  opens.
- It runs in the app's one process, beside the keyboard, so it reads the keyboard's settings and saved words
  directly. A word is underlined only when none of these says it is fine (`SpellRules.isMisspelled`):
  - the switch **Underline misspelled words** is off (Settings > Frog Keyboard, on by default);
  - **Schweizerdeutsch** (`gsw`) is one of the keyboard's languages: then nothing is ever underlined;
  - it is a number or has a digit, a URL, a domain or file name, an email address, an @mention or a #tag,
    has a capital inside (`iPhone`), is in capitals and at most five letters long (`SBB`), or is shorter
    than two letters;
  - the person typed it before (the keyboard's learned and kept words, through `KnownWords`);
  - one of the keyboard's languages' dictionaries knows it, in a case the keyboard accepts (`Hallo`,
    `HALLO`, but not `haus` for `Haus`), part by part around hyphens and apostrophes (`E-Mail-Adresse`,
    `geht's`, `qu'il`), with `ss` for `ß` in Swiss spelling (`grüssen`), or as a German compound of two or
    three common words (`Frühlingsferien`).
- A misspelled word gets up to five corrections from the keyboard's own predictor (`WordPredictor`), which
  includes the person's own words.
- Android 12+ asks for whole sentences: each word comes back with its offset and length in the sentence,
  and with the sentence's cookie and sequence, as the asking `TextView` matches them. A sentence with no
  word to check still gets one "spelled right" answer.
- Dictionaries load once, on a background thread, when a session opens (`SpellModels`); until they are in,
  nothing is underlined. They are shared within the process (`SharedLexicons`) and let go when Android
  unbinds the service. Any failure answers "spelled right": the spell checker never crashes the process the
  keyboard runs in.

## Settings

Settings > Frog Keyboard has, below Auto-correction (`ui/SpellCheckRow.kt`):

- **Spell checker**: whether Android's spell checker is on and whether Frog's is the one chosen (Android 12+;
  older versions only show the button), and **Open Android spell checker settings**, which opens Settings'
  spell checker page, else the keyboards page, else Settings.
- **Underline misspelled words**: the Frog spell checker's one switch.

To stop all underlines, turn Android's spell checker off on that page; to keep suggestions above the keys
and underline only real typos, choose Frog spell checker there.

## Checking on a device

Pick Frog spell checker in Android's settings, type in any app's text field (a notes app, Messages): a typo
in an active language gets a red line and Frog's corrections on tap; a word typed before, Schweizerdeutsch,
and every word with the switch off do not. Underlines already drawn stay until the text is checked again
(edited, or the field focused anew).
