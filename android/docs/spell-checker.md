# Frog spell checker

Apps underline words through Android's system spell checker, which on most phones is Gboard's. For a
dialect with no dictionary, such as Swiss German, that underlines nearly every word and offers corrections
nobody wants. Frog ships its own spell checker, which Android can use instead.

## What it does

- **Frog spell checker** (`keyboard/spell/FrogSpellCheckerService`) is a `SpellCheckerService` declared in
  the manifest with `res/xml/spellchecker.xml` (English, German, German (Switzerland), French, Italian,
  Spanish, Portuguese, Dutch). Choose it on Android's spell checker page, which the Settings row below
  opens.
- It runs in the app's one process, beside the keyboard, so it reads the keyboard's settings and learned words
  directly. A word is underlined only when none of these says it is fine (`SpellRules.isMisspelled`):
  - the switch **Underline misspelled words** is off (Settings > Frog Keyboard, on by default);
  - **Schweizerdeutsch** (`gsw`) is one of the keyboard's languages: then nothing is ever underlined;
  - it is a number or has a digit, a URL, a domain or file name, an email address, an @mention or a #tag,
    has a capital inside (`iPhone`), is in capitals and at most five letters long (`SBB`), or is shorter
    than two letters;
  - the person typed it before (`TypedWords`, which asks `LearnedWords`): their words used at least twice, picked from
    the strip, or kept by undoing an autocorrection (`UserHistory.EXPLICIT`, the rule by which autocorrect
    leaves a word alone). The keyboard learns every word it commits at once, so a word used only once may
    be the very typo being checked, and stays underlined. Their words also count for a word's parts and
    with a plural or genitive `s` (`Zorbix's`, `Zorbixs`, `Zorbix-Haus`);
  - it has a letter none of the active dictionaries has (Cyrillic, Japanese, Arabic): no dictionary can
    judge it. Words are compared in composed form (NFC);
  - one of the keyboard's languages' dictionaries knows it (`SpellDictionary`), in a case the keyboard
    accepts (`Hallo`, `HALLO`, but not `haus` for `Haus`), part by part around hyphens and apostrophes
    (`E-Mail-Adresse`, `geht's`, `qu'il`, `all'università`, `jusqu'ici`), with `ss` for `ß` in Swiss
    spelling (`grüssen`), as a German compound of two or three common words (`Frühlingsferien`) or a
    two-letter separable prefix and a verb (`zuschicken`), as a Spanish or Italian verb with pronouns
    attached (`déjame`, `dammelo`), or as the British spelling of a listed American word (`colour`,
    `organise`, `travelling`).
- A misspelled word gets up to four corrections (the most the keyboard's predictor, `WordPredictor`,
  gives), which include the person's own words and leave out suggestions they removed from the strip.
- Android 12+ asks for whole sentences: each word comes back with its offset and length in the sentence,
  and with the sentence's cookie and sequence, as the asking `TextView` matches them. A sentence with no
  word to check still gets one "spelled right" answer.
- Dictionaries load once, on a background thread, when a session opens (`SpellModels`); until they are in,
  nothing is underlined. The keyboard and the spell checker open them through `SharedLexicons`, so the
  process holds one copy of each: with the Frog keyboard in use, the spell checker finds them loaded. With
  another keyboard, they are read again when Android binds the service again after letting it go. A
  dictionary that fails to load (other than not existing) underlines nothing for that question and is
  tried again on the next. Any failure answers "spelled right": the spell checker never crashes the
  process the keyboard runs in.
- Learned words are live: `TypedWords` asks `LearnedWords.knows(prefs, word, UserHistory.EXPLICIT)`, so
  once the keyboard has loaded its history in this process, a word stops being underlined at its second
  use, without waiting for the keyboard's next save, and is underlined again once removed from the strip.
  Before the keyboard has run, `LearnedWords` reads its last save. Corrections still come from the saved
  history (`SavedKnownWords.history`), which also carries the removed suggestions.

## Limits

The dictionaries are the keyboard's, about 100,000 words per language, so some right words are still
underlined: rarer inflections (French `raterions`, Italian `perderemmo`), slang and loanwords (German
`googeln`, `chillen`, `Homeoffice`, `sorry`), and regional words (`Moin`, `Servus`). Using such a word
twice on the Frog keyboard makes it the person's own, and it is never underlined again. English is the
keyboard's American dictionary; British spellings pass by their American form, but corrections are
American. Swiss German is never underlined at all.

## Settings

Settings > Frog Keyboard has, below Auto-correction (`ui/SpellCheckRow.kt`):

- **Spell checker**: whether Android's spell checker is on and whether Frog's is the one chosen (Android 12+;
  older versions only show the button), and **Open Android spell checker settings**, which opens Settings'
  spell checker page, else the keyboards page, else Settings, and says so when the phone opens none.
- **Underline misspelled words**: the Frog spell checker's one switch.

To stop all underlines, turn Android's spell checker off on that page; to keep suggestions above the keys
and underline only real typos, choose Frog spell checker there.

## Checking on a device

Pick Frog spell checker in Android's settings, type in any app's text field (a notes app, Messages): a typo
in an active language gets a red line and Frog's corrections on tap; a word typed before, Schweizerdeutsch,
and every word with the switch off do not; a typo typed twice is the person's word from then on. Underlines already drawn stay until the text is checked again
(edited, or the field focused anew).
