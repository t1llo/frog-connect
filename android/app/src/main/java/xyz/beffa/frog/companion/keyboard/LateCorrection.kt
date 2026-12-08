package xyz.beffa.frog.companion.keyboard

/**
 * A word Space committed as typed because its correction was not in hand ([SuggestionEngine.spaceAnswer]
 * never waits): [typed] and the [separator] after it, committed in [context], left the cursor at [at]. When
 * the correction comes a few milliseconds later ([SuggestionEngine.answerLate]) it is applied in place, so
 * the text ends up as if Space had waited for it: right away, after the marks, spaces or emoji typed right
 * after it ([followedBy]: "teh." becomes "the."), or while the next word is being typed right after that
 * ("teh w" becomes "the w", the word being typed kept as it is). Anything else leaves the word as typed, as
 * a person who moved on expects: the cursor moved or a selection made, another word finished, the text
 * before it changed. Pure, for unit tests ([SpaceCorrector] runs it).
 */
class LateCorrection(val typed: String, val separator: String, val context: TypingContext, at: Int) {
    /** The cursor right after [committed]. */
    var at = at
        private set

    /** What was committed right after [separator] while the correction was coming ([followedBy]): kept. */
    var after = ""
        private set

    /** What was committed, right before the cursor or before the word being typed if nothing changed. */
    val committed: String get() = typed + separator + after

    /**
     * [text] was committed right after [committed] (a mark, a space, an emoji), leaving the cursor at
     * [cursor]: the correction will keep it after the word. False, nothing changed, when it went anywhere
     * else.
     */
    fun followedBy(text: String, cursor: Int): Boolean {
        if (text.isEmpty() || cursor != at + text.length) return false
        after += text
        at = cursor
        return true
    }

    /** The editor calls a late correction makes (InputConnection's, the cursor moving with each edit). */
    interface Editor {
        fun beginBatchEdit()
        fun endBatchEdit()
        /**
         * setComposingText: [text] in place of the word being composed (or at the cursor), the cursor after
         * it; empty removes the word.
         */
        fun compose(text: CharSequence)
        /** Deletes [beforeLength] chars before the cursor. */
        fun deleteSurroundingText(beforeLength: Int)
        fun commitText(text: CharSequence)
    }

    /**
     * The text to put in place of [committed] for correction [fix], or null when there is nothing to apply or
     * the person moved on. [word] is the word being typed now (empty: none), [selStart]..[selEnd] the
     * selection, and [before] the text before [word] (before the cursor when there is none), read only when
     * the rest fits. With a [word], the word must have begun right after [committed] and the cursor must
     * still be at its end.
     */
    fun replacement(fix: String?, word: CharSequence, selStart: Int, selEnd: Int, before: () -> CharSequence?): String? {
        if (fix == null || fix == typed || selStart != selEnd || selStart != at + word.length) return null
        val text = before() ?: return null
        if (!text.endsWith(committed)) return null
        // The word started where the text does or after a non-letter: never part of a longer word.
        val start = text.length - committed.length
        if (start > 0 && TextRules.isWordChar(text[start - 1])) return null
        return fix + separator + after
    }

    /**
     * Puts [replacement] in place of [committed] through [editor], in one batch edit, and tells [mirror]. The
     * word being typed ([word]) is taken out first and composed again after it as it was, so the cursor
     * ends at its end, where it was.
     */
    fun apply(replacement: String, word: CharSequence, editor: Editor, mirror: BeforeCursorMirror) {
        val composing = word.isNotEmpty()
        editor.beginBatchEdit()
        if (composing) editor.compose("")
        editor.deleteSurroundingText(committed.length)
        editor.commitText(replacement)
        if (composing) editor.compose(word)
        editor.endBatchEdit()
        if (composing) mirror.composing(0)
        mirror.replaced(committed, replacement)
        if (composing) mirror.composing(word.length)
    }

    /**
     * [next], a context that followed the typed word right after its space ("teh" before the next word), as
     * it follows [fix] instead; any other context as it is.
     */
    fun corrected(next: TypingContext?, fix: String): TypingContext? =
        if (separator == " " && after.isEmpty() && next != null && next == context.then(typed)) context.then(fix) else next

    companion object {
        /**
         * The text before the word being typed, from [read], the editor's text before the cursor with
         * [word] at its end; null when it does not end in [word].
         */
        fun beforeWord(read: CharSequence?, word: CharSequence): CharSequence? =
            if (read == null || !read.endsWith(word)) null else read.subSequence(0, read.length - word.length)
    }
}
