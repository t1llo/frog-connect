package xyz.beffa.frog.companion.keyboard

/**
 * A word Space committed as typed because its correction was not computed within a frame
 * ([SuggestionEngine.awaitForSpace]): [typed] and the [separator] after it, committed in [context], left
 * the cursor at [at]. When the correction comes a few milliseconds later ([SuggestionEngine.answerLate]) it
 * is applied in place, as if Space had waited for it, but only while nothing happened since: no new word
 * begun, the cursor still at [at] with nothing selected, and the text before it still ending in what Space
 * committed. Otherwise the word stays as typed, as a person who moved on expects. Pure, for unit tests.
 */
class LateCorrection(val typed: String, val separator: String, val context: TypingContext, val at: Int) {
    /** What Space committed, now right before the cursor if nothing changed. */
    val committed: String get() = typed + separator

    /**
     * The text to put in place of [committed] for correction [fix], or null when there is nothing to apply
     * or anything changed: [composing] a new word, the selection [selStart]..[selEnd] moved, or the text
     * [before] the cursor (read only when the rest fits) no longer ends in [committed].
     */
    fun replacement(fix: String?, composing: Boolean, selStart: Int, selEnd: Int, before: () -> CharSequence?): String? {
        if (fix == null || fix == typed || composing || selStart != at || selEnd != at) return null
        val text = before() ?: return null
        if (!text.endsWith(committed)) return null
        // The word started where the text does or after a non-letter: never part of a longer word.
        val start = text.length - committed.length
        if (start > 0 && TextRules.isWordChar(text[start - 1])) return null
        return fix + separator
    }
}
