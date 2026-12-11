# Schweizerdeutsch: a language of your own words

Swiss German is a dialect with no dictionary: it is written the way it is spoken, and everyone spells it their own way. A German dictionary corrects almost every word of it into something else. So Frog Keyboard's **Schweizerdeutsch** (id `gsw`, locale `de-CH`, QWERTZ) builds the language from your own words instead of correcting them.

Turn it on in Settings → Frog Keyboard → Languages → Edit. It works like any other language: it goes in the globe's rotation and the long-press-space "Change keyboard" dialog (as "Schweizerdeutsch / QWERTZ"), and the system lists it as a Frog Keyboard subtype. The space bar shows it as `GSW` when two or more languages are on.

## While Schweizerdeutsch is the primary language

- **Nothing is corrected.** Space, punctuation and Enter put in exactly what you typed. The word you are typing stays in the strip's left slot, and nothing in the strip is bold.
- **Every word you type is learned the first time you use it.** From then on it is offered as a suggestion and completed from its first letters. Words are not learned in password, email and URL fields, in incognito fields (no personalised learning), or when they contain digits. A piece of an address glued to the text before it ("gmail" in "me@gmail", "com" in "example.com") is not learned either.
- **Your words come first.** Whichever of your words fit what you typed lead the strip, ranked by how often you use them and use them after the word before. German words only fill the slots left over, and they are never put in for you.
- **Next words are your own.** After a word, the strip first offers what you wrote after it (and after the two words before). Then come German's continuations if German knows the word, then the words you write most, and only after those German's commonest words.
- **Emoji** come from German's emoji words ("Katze", "Bier", "Herz") when you type such a word right.
- **Glide** decodes against your words and German. Each of your words glides from its first use, weighted like a common word. A glided word goes in as decoded and is never replaced afterwards.
- **Touch and hold a suggestion → Remove suggestion** forgets the word, as in every language.

The rules apply when Schweizerdeutsch leads, because the language on the space bar decides. With German first and Schweizerdeutsch second, German typing (and German auto-correction) stays as it was, and Schweizerdeutsch adds no dictionary of its own (German is read once).

## Auto-correction per language

Each language now has its own **auto-correction** switch, next to its key layout under Languages → Edit. It is on by default for every language except Schweizerdeutsch. The old Settings → Auto-correction switch is the master: it keeps its old key (`autocorrect`), and when it is off nothing is corrected anywhere. Older prefs need no migration, because every language they knew corrects by default (`KeyboardPrefs.autocorrectFor`, `correctsIn`).

If you turn Schweizerdeutsch's switch on, it only fixes slips into words you have used at least twice. It never corrects into a German word, and it never touches words shorter than four letters.

## For the spell checker: `LearnedWords`

`LearnedWords.knows(context: Context, word: String): Boolean` tells whether you have typed a word with Frog Keyboard, in any language. It ignores case and surrounding spaces, so the spell checker can accept the word. It is read-only and thread-safe, and it never waits for the suggestion worker:

- once the keyboard has loaded its history in this process, the answer is live (`UserHistory.knows`, backed by a concurrent set): a word counts as soon as it is learned and stops counting when it is removed;
- before that, it reads the history the keyboard last saved (the `learned_words` pref) and parses it once per saved version.

## Code and tests

`SuggestionLanguage.GSW` (`ownWordsFirst`, `dictionary = "de"`, `autocorrectByDefault = false`) is in `Layouts.kt`. `SuggestionEngine.predictorFor` resolves dictionaries (`SuggestionLanguage.dictionariesFor`) and picks `WordPredictor(ownWordsFirst = true)`, which provides `putOwnWordsFirst`, `ownCorrection` and `predictOwnFirst`. The service's `autocorrecting()` and `learnsWord` handle Space and learning. `LearnedWords.kt` holds the spell-checker API. The tests are `SchweizerdeutschTest` (language, prefs, subtypes, captions), `OwnWordsTest` (predictor and engine against the real German dictionary) and `LearnedWordsTest`.
