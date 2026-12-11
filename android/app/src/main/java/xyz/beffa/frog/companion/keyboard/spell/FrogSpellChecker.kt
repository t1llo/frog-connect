package xyz.beffa.frog.companion.keyboard.spell

/**
 * The Frog spell checker, without Android's service around it ([FrogSpellCheckerService]): splits a text
 * into words ([SpellRules.words]), judges each ([SpellRules.isMisspelled]) against the switches
 * ([settings]), the person's words ([known]) and their languages' dictionaries ([models]), and corrects
 * the misspelled ones. Thread-safe; Android asks from several binder threads at once.
 */
class FrogSpellChecker(
    private val settings: () -> SpellSettings,
    private val known: KnownWords,
    private val models: SpellModels,
) {
    /** A word's verdict: [misspelled] (a red line), with up to the asked number of [suggestions], best first. */
    class Verdict(val misspelled: Boolean, val suggestions: List<String>) {
        companion object {
            val RIGHT = Verdict(false, emptyList())
        }
    }

    /** The verdict on the word at [start], [length] chars long, of a checked text. */
    class Checked(val start: Int, val length: Int, val verdict: Verdict)

    /** Starts loading the dictionaries the next question will need (a session opened). */
    fun prepare() {
        val s = settings()
        if (s.languages.isNotEmpty()) models.prepare(s.languages)
    }

    /**
     * One word as Android hands it over, maybe with punctuation around it. Text of several words
     * ("hello,wrold") is misspelled when one of them is, but gets no corrections: one would replace it all.
     */
    fun checkWord(text: String, limit: Int, swissSpelling: Boolean): Verdict {
        val words = SpellRules.words(text)
        val wrong = check(words, limit, swissSpelling).filter { it.verdict.misspelled }
        return when {
            wrong.isEmpty() -> Verdict.RIGHT
            words.size == 1 -> wrong[0].verdict
            else -> Verdict(true, emptyList())
        }
    }

    /**
     * Every word of [text] with its verdict, in order, at its offset in [text]; nothing for what is not a
     * word (spaces, punctuation, emoji, URLs, addresses, mentions and tags).
     */
    fun checkSentence(text: String, limit: Int, swissSpelling: Boolean): List<Checked> =
        check(SpellRules.words(text), limit, swissSpelling)

    private fun check(words: List<SpellWord>, limit: Int, swissSpelling: Boolean): List<Checked> {
        if (words.isEmpty()) return emptyList()
        val s = settings()
        // Underlines off or Schweizerdeutsch: every word is right, and no dictionary is loaded for it.
        val model = if (!s.underline || s.swissGerman) null else models.get(s.languages)
        if (model == null) return words.map { Checked(it.start, it.length, Verdict.RIGHT) }
        val dictionary = model.dictionary
        var corrected = 0
        var previous: String? = null
        return words.map { w ->
            val misspelled = SpellRules.isMisspelled(w.text, s, known::knows) { dictionary.knows(it, swissSpelling, known::knows) }
            val verdict = if (!misspelled) {
                Verdict.RIGHT
            } else {
                // A text of many unknown words (a language the keyboard has no dictionary for) stays quick.
                val suggestions = if (corrected++ < MAX_CORRECTED) model.suggest(w.text, previous, limit) else emptyList()
                Verdict(true, suggestions)
            }
            previous = w.text
            Checked(w.start, w.length, verdict)
        }
    }

    companion object {
        /**
         * The most corrections asked for a misspelled word (SuggestionSpan's limit). The keyboard's predictor
         * gives at most four (WordPredictor), so that is what a word gets.
         */
        const val MAX_SUGGESTIONS = 5

        /** Misspelled words per question that get corrections; the rest are underlined without. */
        const val MAX_CORRECTED = 12
    }
}
