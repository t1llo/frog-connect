package xyz.beffa.frog.companion.keyboard

import android.content.Context
import android.content.SharedPreferences

/**
 * Whether the theme page has been opened since the app's data was cleared. A freshly cleared Gboard
 * 15.1 draws the bottom row's ?123 at an older, smaller size ([KeyLabels.SYMBOLS_KEY_FRESH]) until its
 * theme page has been opened once, and from then on at its 15.1 size; Frog keeps the same state.
 *
 * The flag lives in a preferences file of its own ([FILE]), not in "keyboard": the debug playground's
 * `kbreset` clears that file, and only clearing the app's data (`pm clear`) may reset this one, as
 * only `pm clear` resets Gboard's. For captures the debug playground sets it on purpose, to match the
 * Gboard session beside it: `--es kbfresh 1` after Gboard was pm cleared, `--es kbseen 1` otherwise.
 */
object ThemePageSeen {
    const val FILE = "keyboard_state"
    const val KEY = "theme_page_seen"

    /**
     * The flag as last read or written in this process, true before either: a keyboard view rebuilt
     * in the middle of a field (a rotation, a new theme) starts from it until the next field sets it.
     */
    @Volatile
    var lastKnown = true
        private set

    /** True once the theme page has been opened since the app's data was cleared. */
    fun seen(context: Context): Boolean = seen(prefs(context))

    /**
     * Starts reading the file in the background (the framework loads a preferences file on a thread
     * of its own when it is first asked for), so [seen] as the first field starts reads from memory
     * rather than waiting on the disk. The service calls this from onCreate.
     */
    fun preload(context: Context) {
        prefs(context)
    }

    /** The theme page is open: from the next field on, the keyboard draws ?123 at its 15.1 size. */
    fun markSeen(context: Context) = markSeen(prefs(context))

    internal fun seen(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY, false).also { lastKnown = it }

    internal fun markSeen(prefs: SharedPreferences) {
        lastKnown = true
        if (!prefs.getBoolean(KEY, false)) prefs.edit().putBoolean(KEY, true).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
