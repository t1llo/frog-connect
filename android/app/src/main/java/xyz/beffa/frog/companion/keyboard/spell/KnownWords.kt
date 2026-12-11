package xyz.beffa.frog.companion.keyboard.spell

import xyz.beffa.frog.companion.keyboard.KeyboardPrefs
import xyz.beffa.frog.companion.keyboard.UserHistory

/** Whether the person typed [word] before: the spell checker never underlines their own words. */
fun interface KnownWords {
    fun knows(word: String): Boolean
}

/**
 * The person's words as the keyboard last saved them ([KeyboardPrefs.learnedWords] and
 * [KeyboardPrefs.keptWords], [UserHistory]'s storage format), read-only: decoded again only when the
 * saved text changes, so a lookup is a hash lookup. Words typed since the keyboard's last save (it saves
 * every few words and when a field closes) are seen from that save on.
 *
 * Thread-safe: the decoded history is never changed, and a new one replaces it whole.
 */
class SavedKnownWords(private val prefs: KeyboardPrefs) : KnownWords {
    private class Saved(val words: String?, val kept: String?, val history: UserHistory)

    @Volatile private var saved: Saved? = null

    override fun knows(word: String): Boolean {
        val history = history()
        val key = UserHistory.keyOf(word)
        return history.word(key) != null || history.isKept(key)
    }

    /** The saved history, decoded again when the keyboard saved a new one. Never written to. */
    fun history(): UserHistory {
        val words = prefs.learnedWords
        val kept = prefs.keptWords
        saved?.let { if (same(it.words, words) && same(it.kept, kept)) return it.history }
        synchronized(this) {
            saved?.let { if (same(it.words, words) && same(it.kept, kept)) return it.history }
            val history = UserHistory.decode(words, kept = kept)
            saved = Saved(words, kept, history)
            return history
        }
    }

    /** The same saved text: SharedPreferences hands back the same String until it changes, so mostly by reference. */
    private fun same(a: String?, b: String?): Boolean = a === b || a == b
}
