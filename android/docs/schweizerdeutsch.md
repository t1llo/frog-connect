# Schweizerdeutsch: a language of your own words

Swiss German is a dialect with no dictionary: it is written the way it is spoken, and everyone spells it their own way. A German dictionary corrects almost every word of it into something else. So Frog Keyboard's **Schweizerdeutsch** (id `gsw`, locale `de-CH`, QWERTZ) builds the language from your own words instead of correcting them.

Turn it on in Settings → Frog Keyboard → Languages → Edit. It works like any other language: it goes in the globe's rotation and the long-press-space "Change keyboard" dialog (as "Schweizerdeutsch / QWERTZ"), and the system lists it as a Frog Keyboard subtype. The space bar shows it as `GSW` when two or more languages are on.

## While Schweizerdeutsch is the primary language

- **Nothing is corrected.** Space, punctuation and Enter put in exactly what you typed. The word you are typing stays in the strip's left slot, also when nothing fits beside it, and nothing in the strip is bold.
- **Every word you type is learned the first time you use it.** From then on it is offered as a suggestion and completed from its first letters. Words are not learned in password, email and URL fields, in incognito fields (no personalised learning), or when they contain digits. A piece of an address glued to the text before it ("gmail" in "me@gmail", "com" in "example.com") is not learned either, whether typed, picked from the strip or glided. A word still unfinished when its field closes (a search typed halfway, then the app's own suggestion tapped) is not learned: only a word ended by Space, punctuation, Enter, a pick or a glide counts as a first use.
- **Your words stay.** The keyboard keeps up to 3000 of your words. When it is full it forgets the least used ones, the oldest of them first, and never the word you just typed.
- **Your words come first.** Whichever of your words fit what you typed lead the strip, ranked by how often you use them and use them after the word before. German words only fill the slots left over, and they are never put in for you.
- **Next words are your own.** After a word, the strip first offers what you wrote after it (and after the two words before). Then come German's continuations if German knows the word, then the words you write most, and only after those German's commonest words.
- **Emoji** come from German's emoji words ("Katze", "Bier", "Herz") when you type such a word right.
- **Glide** decodes against your words and German. Each of your words glides from its first use, weighted like a common word. A glided word goes in as decoded and is never replaced afterwards.
- **Touch and hold a suggestion → Remove suggestion** forgets the word, as in every language.

The rules apply when Schweizerdeutsch leads, because the language on the space bar decides. Behind another language Schweizerdeutsch adds no dictionary: with German first, German typing (and German auto-correction) stays as it was, and with English first, English typing gets no German words or corrections unless Deutsch is on as well.

A phone whose system language is Swiss German (`gsw`) still starts with English, as before Schweizerdeutsch existed: Schweizerdeutsch is never a default language, so an update changes nobody's keyboard.

## Auto-correction per language

Each language now has its own **auto-correction** switch, next to its key layout under Languages → Edit. It is on by default for every language except Schweizerdeutsch. The old Settings → Auto-correction switch is the master: it keeps its old key (`autocorrect`), and when it is off nothing is corrected anywhere. Older prefs need no migration, because every language they knew corrects by default (`KeyboardPrefs.autocorrectFor`, `correctsIn`).

If you turn Schweizerdeutsch's switch on, it only fixes slips into words you have used at least twice. It never corrects into a German word, and it never touches words shorter than four letters.

## For the spell checker: `LearnedWords`

`LearnedWords.knows(context: Context, word: String, minUses: Int = 1): Boolean` tells whether you have typed a word with Frog Keyboard, in any language, at least `minUses` times; `LearnedWords.uses(context, word)` says how often. Both ignore case and surrounding spaces, so the spell checker can accept the word. They are read-only and thread-safe, and they never wait for the suggestion worker:

- once the keyboard has loaded its history in this process, the answer is live (`UserHistory.knows` and `uses`, backed by a concurrent map of counts): a word counts as soon as it is learned and stops counting when it is removed;
- before that, it reads the history the keyboard last saved (the `learned_words` and `kept_words` prefs) and parses it once per saved version.

Every language learns each word it commits, so a typo auto-correction did not fix is known after one use. The keyboard itself trusts a word no dictionary has only from two uses (`UserHistory.EXPLICIT`); a spell checker that wants the same bar outside Schweizerdeutsch asks `knows(context, word, UserHistory.EXPLICIT)`. A word you kept as typed where auto-correction would have changed it is known at any bar.

## Code and tests

`SuggestionLanguage.GSW` (`ownWordsFirst`, `dictionary = "de"`, `autocorrectByDefault = false`) is in `Layouts.kt`. `SuggestionEngine.predictorFor` resolves dictionaries (`SuggestionLanguage.dictionariesFor`) and picks `WordPredictor(ownWordsFirst = true)`, which provides `putOwnWordsFirst`, `ownCorrection` and `predictOwnFirst`. The service asks `CommitRules` (Space, the strip's question, a pick, a glide, a field closing) whether to correct and what to learn. `LearnedWords.kt` holds the spell-checker API. The tests are `SchweizerdeutschTest` (language, prefs, subtypes, captions, defaults), `OwnWordsTest` (predictor and engine against the real German dictionary), `CommitRulesTest` (what the service corrects and learns) and `LearnedWordsTest` (including eviction).
