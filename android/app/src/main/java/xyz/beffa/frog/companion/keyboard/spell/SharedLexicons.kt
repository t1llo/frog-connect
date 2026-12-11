package xyz.beffa.frog.companion.keyboard.spell

import android.content.Context
import xyz.beffa.frog.companion.keyboard.Lexicon
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * The keyboard's dictionaries (assets/dict/<language>.dict), each read at most once while anyone in this
 * process still holds it: a [Lexicon] is immutable and safe on any thread, and the larger ones take
 * megabytes, so the keyboard (FrogKeyboardService's SuggestionEngine) and the spell checker's sessions
 * share one copy. With the Frog keyboard in use, its suggestion engine holds the copy, so the spell
 * checker finds it loaded whenever Android binds it again.
 *
 * Held weakly: a dictionary goes when its last user lets it go. [open] blocks while it reads, so it is
 * called off the main thread.
 */
object SharedLexicons {
    private val loaded = ConcurrentHashMap<String, WeakReference<Lexicon>>()
    /** Languages the app has no dictionary for ("gsw"): not looked for again. */
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val locks = ConcurrentHashMap<String, Any>()

    /**
     * [language]'s dictionary, read from the app's assets unless it is loaded already; null when the app has
     * none. Throws when reading it failed otherwise (out of memory, a broken read): the next call tries again.
     */
    fun open(context: Context, language: String): Lexicon? {
        val assets = context.applicationContext.assets
        return open(language) { assets.open("dict/$language.dict").use(Lexicon::read) }
    }

    /**
     * [language]'s dictionary, from [read] unless it is loaded already. A [read] that finds no file counts as
     * none, for good; any other failure is thrown to the caller and not remembered.
     */
    fun open(language: String, read: () -> Lexicon): Lexicon? {
        loaded[language]?.get()?.let { return it }
        if (language in missing) return null
        // One reader per language: a second session asking meanwhile waits for the first one's copy.
        synchronized(locks.getOrPut(language) { Any() }) {
            loaded[language]?.get()?.let { return it }
            val lexicon = try {
                read()
            } catch (e: java.io.FileNotFoundException) {
                missing.add(language)
                return null
            }
            loaded[language] = WeakReference(lexicon)
            return lexicon
        }
    }
}
