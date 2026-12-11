package xyz.beffa.frog.companion.keyboard

import android.content.Context

/**
 * The words this person has typed with Frog Keyboard, in any language, for the rest of Frog in the same
 * process (the spell checker treats them as correct): [knows] tells whether a word is one of them,
 * ignoring case, and [uses] how often they typed it. Read-only and thread-safe; asks nothing of the
 * suggestion worker and never blocks on it.
 *
 * A word typed once is known (the default `minUses = 1`): in Schweizerdeutsch every word is learned from its
 * first use. Every other language learns each committed word too, typos auto-correction left alone among
 * them, while the keyboard itself trusts a word no dictionary has only from [UserHistory.EXPLICIT] uses; a
 * caller that wants that bar asks `knows(context, word, UserHistory.EXPLICIT)`. A word the person kept as
 * typed where auto-correction would have changed it (left in a field as typed, or a correction undone
 * with Delete) is known at any bar.
 *
 * Once the keyboard has loaded its history ([PrefsHistoryStore.load] calls [attach]) the answer is live: a
 * word counts from the moment it is learned, and stops counting when the person removes it from the strip.
 * Before that, in a process the keyboard has not run in yet, it comes from the history the keyboard last
 * saved ([KeyboardPrefs.learnedWords], [KeyboardPrefs.keptWords]), read once per saved version.
 */
object LearnedWords {
    @Volatile private var live: UserHistory? = null
    @Volatile private var saved: Saved? = null

    /** The saved history as last read: the prefs' strings (the same instances until written again) and its words. */
    private class Saved(val words: String?, val kept: String?, val history: UserHistory)

    /**
     * Whether [word] (any case, surrounding spaces ignored) is one the person has typed at least [minUses]
     * times, or kept as typed. Any thread.
     */
    fun knows(context: Context, word: String, minUses: Int = 1): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        live?.let { return it.knows(trimmed, minUses) }
        return savedHistory(KeyboardPrefs(context)).knows(trimmed, minUses)
    }

    /** How many times the person has typed [word] (any case, surrounding spaces ignored); 0 if never. Any thread. */
    fun uses(context: Context, word: String): Int {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return 0
        live?.let { return it.uses(trimmed) }
        return savedHistory(KeyboardPrefs(context)).uses(trimmed)
    }

    internal fun knows(prefs: KeyboardPrefs, word: String, minUses: Int = 1): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        return (live ?: savedHistory(prefs)).knows(trimmed, minUses)
    }

    internal fun uses(prefs: KeyboardPrefs, word: String): Int {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return 0
        return (live ?: savedHistory(prefs)).uses(trimmed)
    }

    private fun savedHistory(prefs: KeyboardPrefs): UserHistory {
        val words = prefs.learnedWords
        val kept = prefs.keptWords
        val last = saved
        if (last != null && last.words === words && last.kept === kept) return last.history
        return UserHistory.decode(words, kept = kept).also { saved = Saved(words, kept, it) }
    }

    /** [history] is the keyboard's own, live from now on (the saved copy is dropped); null goes back to the saved one (tests). */
    internal fun attach(history: UserHistory?) {
        live = history
        if (history != null) saved = null
    }
}
