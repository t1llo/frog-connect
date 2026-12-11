package xyz.beffa.frog.companion.keyboard.spell

import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.TypingContext
import xyz.beffa.frog.companion.keyboard.UserHistory
import xyz.beffa.frog.companion.keyboard.WordPredictor
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The keyboard's languages' dictionaries, loaded: [dictionary] says which words are spelled right, and
 * [suggest] corrects the others with the keyboard's own predictor, the person's words among its candidates.
 */
class SpellModel(
    val lexicons: List<Lexicon>,
    private val keyLayout: KeyLayout,
    /** The person's saved words, read-only; a new instance when the keyboard saved again. */
    private val history: () -> UserHistory,
) {
    val dictionary = SpellDictionary(lexicons)

    private var predictor: WordPredictor? = null
    private var predictorHistory: UserHistory? = null

    /**
     * Up to [limit] corrections for the misspelled [word] after [previous] (null when unknown), best first
     * and cased like it: the keyboard's suggestions for the word as typed, which may correct it into one
     * of the person's own words. None for a word the keyboard would never compose (with a hyphen).
     * [WordPredictor] is not thread-safe: one question at a time.
     */
    @Synchronized
    fun suggest(word: String, previous: String?, limit: Int): List<String> {
        if (limit <= 0 || word.length > WordPredictor.MAX_TYPED || !word.all { it.isLetter() || SpellRules.isApostrophe(it) }) {
            return emptyList()
        }
        val history = history()
        val predictor = predictor?.takeIf { predictorHistory === history }
            ?: WordPredictor(lexicons, history, keyLayout).also {
                predictor = it
                predictorHistory = history
            }
        val context = previous?.let { TypingContext(previous = it) } ?: TypingContext.NONE
        return predictor.suggest(word, context, true).suggestions.filter { it != word }.take(limit)
    }

    /** One lookup and one correction, so the first real question pays no first-use costs. */
    fun warm() {
        dictionary.knows("the")
        suggest("tge", null, 1)
    }
}

/**
 * Loads the [SpellModel] for the keyboard's languages on [loader] (one background thread), once per set
 * of languages and key layout, and keeps it until they change. A question waits at most [waitMs] for a
 * load in progress: until it is done, nothing is underlined. A load that failed (a dictionary that could
 * not be read for a reason other than not being there) underlines nothing and is not kept: the next
 * question loads again, rather than underlining every word of the language that failed. Thread-safe.
 *
 * [open] gives a language's dictionary, null when the app has none ("gsw"), and throws when reading it failed.
 */
class SpellModels(
    private val open: (language: String) -> Lexicon?,
    private val keyLayout: () -> KeyLayout,
    private val history: () -> UserHistory,
    private val loader: Executor,
    private val waitMs: Long = WAIT_MS,
) {
    private var languages: List<String>? = null
    private var layout: KeyLayout? = null
    private var model: Future<SpellModel?>? = null

    /** Starts loading [languages]' model, if it is not loaded or loading. */
    fun prepare(languages: List<String>) {
        future(languages)
    }

    /** [languages]' model, waiting at most [waitMs] for it; null while it loads, when none of them has a dictionary, or on an error. */
    fun get(languages: List<String>): SpellModel? {
        val future = future(languages) ?: return null
        return try {
            future.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            null
        } catch (e: ExecutionException) {
            forget(future)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    /** Lets the model go (the spell checker stopped); a later question loads it again. */
    @Synchronized
    fun release() {
        model = null
        languages = null
        layout = null
    }

    /** Drops [failed], unless a newer load replaced it already. */
    @Synchronized
    private fun forget(failed: Future<SpellModel?>) {
        if (model === failed) release()
    }

    @Synchronized
    private fun future(languages: List<String>): Future<SpellModel?>? {
        if (languages.isEmpty()) return null
        val layout = keyLayout()
        model?.let { if (languages == this.languages && layout == this.layout) return it }
        val task = FutureTask { build(languages, layout) }
        try {
            loader.execute(task)
        } catch (e: RejectedExecutionException) {
            return null
        }
        this.languages = languages
        this.layout = layout
        model = task
        return task
    }

    /** Null when none of [languages] has a dictionary; throws when one could not be read. */
    private fun build(languages: List<String>, layout: KeyLayout): SpellModel? {
        val lexicons = languages.mapNotNull { open(it) }
        if (lexicons.isEmpty()) return null
        return SpellModel(lexicons, layout, history).also { runCatching { it.warm() } }
    }

    companion object {
        /**
         * The longest a question waits for its dictionaries: about what the largest takes to load on a
         * slow phone. The client does not wait for it, as Android asks a spell checker asynchronously.
         */
        const val WAIT_MS = 2_000L
    }
}
