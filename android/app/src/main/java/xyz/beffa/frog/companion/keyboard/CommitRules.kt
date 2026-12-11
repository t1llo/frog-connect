package xyz.beffa.frog.companion.keyboard

/**
 * Whether the keyboard corrects and learns a word as it ends, from the settings, the primary language and
 * the field: the rules [FrogKeyboardService] applies at Space, punctuation and Enter, while a word is typed,
 * at a strip pick or a glide, and when its field closes. Pure, so each is tested for Schweizerdeutsch and
 * for a language with a dictionary alike.
 *
 * Correcting needs both auto-correction switches on ([KeyboardPrefs.correctsIn] for the [primary]
 * language: off by default in Schweizerdeutsch, which then commits what was typed).
 */
object CommitRules {
    /**
     * Whether Space, punctuation or Enter may put a correction in for the word being finished: the caller
     * [asked] for one (a separator ends it, not a pick), words are offered in the field ([suggestionsOff]
     * false) and the field lets the keyboard correct ([autocorrectOff] false).
     */
    fun correctsOnCommit(
        prefs: KeyboardPrefs,
        primary: SuggestionLanguage,
        asked: Boolean,
        suggestionsOff: Boolean,
        autocorrectOff: Boolean,
    ): Boolean = asked && prefs.correctsIn(primary) && !suggestionsOff && !autocorrectOff

    /**
     * Whether the strip's question about [typed] asks for a correction (the one Space would put in, drawn
     * bold): not for a word [glued] to the text before it ("gmail" of "me@gmail"), one [resumed] after it
     * was committed, or one whose correction the person [rejected] in this field.
     */
    fun asksCorrection(
        prefs: KeyboardPrefs,
        primary: SuggestionLanguage,
        typed: String,
        autocorrectOff: Boolean,
        glued: Boolean,
        resumed: Boolean,
        rejected: Boolean,
    ): Boolean = typed.isNotEmpty() && prefs.correctsIn(primary) && !autocorrectOff && !glued && !resumed && !rejected

    /**
     * Whether a word ended by Space, punctuation, Enter, a strip pick or a glide is learned: always, but in
     * a language of the person's own words ([SuggestionLanguage.learnsWord]) not a piece of an address
     * [glued] to the text before it. Fields that learn nothing are the caller's to check.
     */
    fun learnsCommitted(primary: SuggestionLanguage, glued: Boolean): Boolean = primary.learnsWord(glued)

    /** What happens to the word still being typed when its field closes. */
    enum class OnClose {
        /** Nothing is learned. */
        NOTHING,
        /** Learned and kept as typed: auto-correction leaves it alone from now on ([SuggestionEngine.keep]). */
        KEEP,
        /** Learned like a word committed with Space. */
        LEARN,
    }

    /**
     * What becomes of [composing], still being typed as its field closes. It stays in the field as typed:
     * like Gboard, it is learned from this one keep, and auto-correction leaves it alone from now on where
     * Space would have made it another word; a word [glued] to the text before it was never Space's to
     * correct and is only learned. Nothing is learned where the field learns nothing ([learning] false), of a
     * word taken up again after it was committed ([resumed]: learned then), or in a language of the person's
     * own words: there a word learned once is offered from then on, and a word nobody ended (a search typed
     * half, the app's own suggestion tapped) is no first use.
     */
    fun onFieldClose(
        prefs: KeyboardPrefs,
        primary: SuggestionLanguage,
        composing: CharSequence,
        learning: Boolean,
        resumed: Boolean,
        glued: Boolean,
        autocorrectOff: Boolean,
    ): OnClose = when {
        composing.isEmpty() || !learning || resumed || primary.ownWordsFirst -> OnClose.NOTHING
        prefs.correctsIn(primary) && !autocorrectOff && !glued -> OnClose.KEEP
        else -> OnClose.LEARN
    }
}
