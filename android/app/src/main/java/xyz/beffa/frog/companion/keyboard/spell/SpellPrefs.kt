package xyz.beffa.frog.companion.keyboard.spell

import android.content.Context
import android.content.SharedPreferences
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.KeyboardPrefs

/**
 * The spell checker's switch and what it reads of the keyboard's settings, in the keyboard's own
 * preferences: the keyboard, the app's Settings screen and the spell checker share one process, so they
 * see one another's changes at once.
 */
class SpellPrefs internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("keyboard", Context.MODE_PRIVATE))

    val keyboard: KeyboardPrefs = KeyboardPrefs(prefs)

    /** Settings > Frog Keyboard > "Underline misspelled words": on by default. */
    var underline: Boolean
        get() = prefs.getBoolean(KEY_UNDERLINE, true)
        set(v) = prefs.edit().putBoolean(KEY_UNDERLINE, v).apply()

    /**
     * Schweizerdeutsch ("gsw") is one of the keyboard's languages. Read from the saved list itself, so it
     * holds whether or not this build's [KeyboardPrefs.suggestionLanguages] knows the language.
     */
    val swissGerman: Boolean
        get() = SpellRules.hasSwissGerman(prefs.getString(KEY_LANGUAGES, null)) ||
            keyboard.suggestionLanguages.any { it.id == SpellRules.SWISS_GERMAN }

    /**
     * The key layout the keyboard types on, which prices the slips a suggestion undoes. Read without
     * writing ([KeyboardPrefs.keyLayoutReadOnly]): asked on binder threads, beside the keyboard's own writes.
     */
    val keyLayout: KeyLayout get() = keyboard.keyLayoutReadOnly

    /** The switches as they are now. */
    fun settings(): SpellSettings {
        val underline = underline
        val swiss = swissGerman
        // Nothing is underlined either way: no dictionary is needed.
        val languages = if (!underline || swiss) emptyList() else keyboard.suggestionLanguages.map { it.id }
        return SpellSettings(underline, swiss, languages)
    }

    companion object {
        const val KEY_UNDERLINE = "spell_underline"

        /** [KeyboardPrefs.suggestionLanguages]' key: ids joined by commas, primary first. */
        private const val KEY_LANGUAGES = "suggestion_languages"
    }
}
