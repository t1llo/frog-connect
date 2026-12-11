package xyz.beffa.frog.companion.keyboard.spell

import xyz.beffa.frog.companion.keyboard.KeyboardPrefs
import xyz.beffa.frog.companion.keyboard.LearnedWords
import xyz.beffa.frog.companion.keyboard.UserHistory

/** Whether the person typed [word] before: the spell checker never underlines their own words. */
fun interface KnownWords {
    fun knows(word: String): Boolean
}

/**
 * The words the person typed before, live: [LearnedWords] at the keyboard's own bar ([UserHistory.EXPLICIT]
 * uses, or kept by undoing an autocorrection), the rule [SavedKnownWords.typedBefore] applies to a save.
 * Once the keyboard has loaded its history in this process a word counts from the moment it reaches the
 * bar, not from the keyboard's next save; before that, [LearnedWords] reads the last save. Thread-safe.
 */
class TypedWords(private val prefs: KeyboardPrefs) : KnownWords {
    override fun knows(word: String): Boolean = LearnedWords.knows(prefs, word, UserHistory.EXPLICIT)
}

/**
 * The person's words as the keyboard last saved them ([KeyboardPrefs.learnedWords],
 * [KeyboardPrefs.keptWords] and [KeyboardPrefs.blockedWords], [UserHistory]'s storage format), read-only:
 * decoded again only when the saved text changes, so a lookup is a hash lookup. Words typed since the
 * keyboard's last save (it saves every few words and when a field closes) are seen from that save on.
 *
 * Thread-safe: the decoded history is never changed, and a new one replaces it whole.
 */
class SavedKnownWords(private val prefs: KeyboardPrefs) : KnownWords {
    private class Saved(val words: String?, val kept: String?, val blocked: String?, val history: UserHistory)

    @Volatile private var saved: Saved? = null

    /** [typedBefore] in the saved history. */
    override fun knows(word: String): Boolean = typedBefore(history(), word)

    /**
     * The saved history, decoded again when the keyboard saved a new one. Never written to. Its removed
     * suggestions ([UserHistory.isBlocked]) keep them out of the spell checker's corrections too.
     */
    fun history(): UserHistory {
        val words = prefs.learnedWords
        val kept = prefs.keptWords
        val blocked = prefs.blockedWords
        saved?.let { if (it.matches(words, kept, blocked)) return it.history }
        synchronized(this) {
            saved?.let { if (it.matches(words, kept, blocked)) return it.history }
            val history = UserHistory.decode(words, blocked = blocked, kept = kept)
            saved = Saved(words, kept, blocked, history)
            return history
        }
    }

    private fun Saved.matches(words: String?, kept: String?, blocked: String?): Boolean =
        same(this.words, words) && same(this.kept, kept) && same(this.blocked, blocked)

    /** The same saved text: SharedPreferences hands back the same String until it changes, so mostly by reference. */
    private fun same(a: String?, b: String?): Boolean = a === b || a == b

    companion object {
        /**
         * [word] was typed before the time being checked: the keyboard learns every word it commits, once
         * ([UserHistory.learn]), so the word under the red line may be in the history from that one use. A
         * word counts as the person's own from its second use ([UserHistory.EXPLICIT]: also one picked from
         * the strip or kept by undoing an autocorrection), the same rule by which autocorrect leaves it
         * alone; a typo typed once is still underlined.
         */
        fun typedBefore(history: UserHistory, word: String): Boolean {
            val key = UserHistory.keyOf(word)
            return (history.word(key)?.count ?: 0) >= UserHistory.EXPLICIT || history.isKept(key)
        }
    }
}
