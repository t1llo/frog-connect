package xyz.beffa.frog.companion.keyboard

import android.content.Context

/**
 * The words this person has typed with Frog Keyboard, in any language, for the rest of Frog in the same
 * process (the spell checker treats them as correct): [knows] tells whether a word is one of them,
 * ignoring case. Read-only and thread-safe; asks nothing of the suggestion worker and never blocks on it.
 *
 * Once the keyboard has loaded its history ([PrefsHistoryStore.load] calls [attach]) the answer is live: a
 * word counts from the moment it is learned (in Schweizerdeutsch, from its first use), and stops counting
 * when the person removes it from the strip. Before that, in a process the keyboard has not run in yet, it
 * comes from the history the keyboard last saved ([KeyboardPrefs.learnedWords]), read once per saved version.
 */
object LearnedWords {
    @Volatile private var live: UserHistory? = null
    @Volatile private var saved: Saved? = null

    /** The saved history as last read: the pref's string (the same instance until it is written again) and its words. */
    private class Saved(val raw: String?, val history: UserHistory)

    /** Whether [word] (any case, surrounding spaces ignored) is one the person has typed. Any thread. */
    fun knows(context: Context, word: String): Boolean = knows(KeyboardPrefs(context), word)

    internal fun knows(prefs: KeyboardPrefs, word: String): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        live?.let { return it.knows(trimmed) }
        val raw = prefs.learnedWords
        val last = saved
        val history = if (last != null && last.raw === raw) {
            last.history
        } else {
            UserHistory.decode(raw).also { saved = Saved(raw, it) }
        }
        return history.knows(trimmed)
    }

    /** [history] is the keyboard's own, live from now on; null goes back to the saved one (tests). */
    internal fun attach(history: UserHistory?) {
        live = history
    }
}
