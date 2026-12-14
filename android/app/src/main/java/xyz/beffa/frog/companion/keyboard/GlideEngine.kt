package xyz.beffa.frog.companion.keyboard

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import xyz.beffa.frog.companion.keyboard.glide.CoreWords
import xyz.beffa.frog.companion.keyboard.glide.GestureDecoder
import xyz.beffa.frog.companion.keyboard.glide.GlideIndex
import xyz.beffa.frog.companion.keyboard.glide.GlideLexicon
import xyz.beffa.frog.companion.keyboard.glide.GlideLiveGuess
import xyz.beffa.frog.companion.keyboard.glide.GlideLiveRequests
import xyz.beffa.frog.companion.keyboard.glide.GlideRules
import xyz.beffa.frog.companion.keyboard.glide.GlideStrokeLog
import xyz.beffa.frog.companion.keyboard.glide.LearnedLexicon
import java.util.concurrent.Executor

/**
 * The keyboard service's side of glide typing: builds the [GlideIndex] from the dictionary's words on a
 * background thread, decodes a finished glide on the main thread (well under a millisecond, so the word
 * is there the moment the finger lifts and always before the next key), and decodes glides in progress
 * on the background thread for the live strip, dropping results a newer request has overtaken.
 *
 * [prepare] builds everything on the background thread, the main thread's decoders included, and the
 * main thread only takes them over ([MainDecoders]): nothing is built on the main thread while a field's
 * first letter may be handled there. [background] and [mainThread] stand in for the two threads in tests
 * ([newDecoder] counts what is built where); the keyboard's engine has the 'frog-glide' thread and the
 * main looper.
 */
class GlideEngine internal constructor(
    background: Executor?,
    mainThread: Executor?,
    private val newDecoder: (List<GlideIndex>) -> GestureDecoder = ::GestureDecoder,
) {
    constructor() : this(null, null)

    private class Indexes(
        val baseKey: String,
        val base: GlideIndex,
        val learned: GlideIndex?,
        val sources: List<GlideLexicon>,
        /** The language of each of [sources], in the same order ([StripEmoji.forGlidedWord]). */
        val sourceLanguages: List<String>,
        /** For the debug stroke log only: the languages and the learned words this index was built from. */
        val languages: List<String>,
        val learnedWords: List<Pair<String, Int>>,
        /** Beginnings of the common words of [base], for the live word ([GlideIndex.beginnings]). */
        val beginnings: GlideIndex,
    ) {
        val all: List<GlideIndex> = listOfNotNull(base, learned)
    }

    // Made at first use, so a test's engine (its own executors) never touches the Android classes.
    private val thread by lazy { HandlerThread("frog-glide").apply { start() } }
    private val worker by lazy { Handler(thread.looper) }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** Where [prepare] builds: the 'frog-glide' thread, in order with [decodeLive]'s decodes. */
    private val prepareOn: Executor = background ?: Executor { worker.post(it) }
    /** Where [prepare] hands its decoders over: the main thread. */
    private val mainOn: Executor = mainThread ?: Executor { main.post(it) }

    /**
     * An index with the main thread's decoders for it ([mainDecoders]), built together on the background
     * thread: the main thread takes them over with three assignments.
     */
    private class MainDecoders(val forIndexes: Indexes, val whole: GestureDecoder, val open: GestureDecoder)

    @Volatile private var indexes: Indexes? = null
    private var mainDecoder: GestureDecoder? = null
    /** Word beginnings ([Indexes.beginnings]) on the main thread, for [decodeLiveNow]. */
    private var mainOpenDecoder: GestureDecoder? = null
    private var mainDecoderFor: Indexes? = null

    // Worker-thread only.
    private var workerDecoder: GestureDecoder? = null
    private var workerOpenDecoder: GestureDecoder? = null
    private var workerDecoderFor: Indexes? = null

    // Main-thread only.
    /** The live requests: which results still reach [decodeLive]'s caller, and the one [takePendingLive] gives. */
    private val live = GlideLiveRequests<GlideStroke>()

    /** True once words are indexed and a glide can be decoded. */
    val ready: Boolean get() = indexes != null

    /**
     * Readies decoding for a layout whose letter keys type [keyChars], in [languages] (primary first),
     * whose words [lexiconFor] gives (it is called on the background thread, so it must only read
     * loaded, immutable data), plus the person's own [learned] words. [onReady] runs on the main
     * thread once the new index is in place, or once glide has been found to have no words for these
     * languages (then [ready] is false).
     */
    fun prepare(
        keyChars: String,
        languages: List<String>,
        lexiconFor: (String) -> GlideLexicon?,
        learned: List<Pair<String, Int>>,
        onReady: () -> Unit,
    ) {
        val baseKey = keyChars + "|" + languages.joinToString(",")
        prepareOn.execute {
            // Tasks run in order, so a repeated request finds the index the previous one built.
            val reused = indexes?.takeIf { it.baseKey == baseKey }
            val withLanguage = if (reused != null) null else languages.mapNotNull { lang -> CoreWords.withCoreWords(lang, lexiconFor(lang))?.let { lang to it } }
            val sources = reused?.sources ?: withLanguage.orEmpty().map { it.second }
            val sourceLanguages = reused?.sourceLanguages ?: withLanguage.orEmpty().map { it.first }
            val base = reused?.base ?: sources.takeIf { it.isNotEmpty() }?.let { GlideIndex.build(keyChars, it) }
            if (base == null || base.wordCount == 0) {
                // A dictionary this layout can't spell (or a format the adapter no longer reads): glide
                // stays off rather than swallowing strokes it can never turn into words.
                Log.w(TAG, "no glide words for $languages on keys '$keyChars'; glide typing is off")
                indexes = null
            } else {
                // The person's own words are common to them: the strip shows them while a glide is drawn.
                val learnedIndex = if (learned.isEmpty()) null else GlideIndex.build(keyChars, listOf(LearnedLexicon(learned, minCount = LEARNED_MIN_COUNT)), commonFrom = Float.NEGATIVE_INFINITY)
                val learnedWords = learned.filter { it.second >= LEARNED_MIN_COUNT }
                val beginnings = reused?.beginnings ?: GlideIndex.beginnings(base)
                indexes = Indexes(baseKey, base, learnedIndex?.takeIf { it.wordCount > 0 }, sources, sourceLanguages, languages, learnedWords, beginnings)
            }
            // The main thread's decoders, built here: the main thread only swaps them in, not in the first
            // frame that needs one ([decodeLiveNow]) nor while it handles a key.
            val built = indexes?.let { MainDecoders(it, newDecoder(it.all), newDecoder(listOf(it.beginnings))) }
            mainOn.execute {
                if (built != null) {
                    mainDecoder = built.whole
                    mainOpenDecoder = built.open
                    mainDecoderFor = built.forIndexes
                }
                onReady()
            }
        }
    }

    /** Words for a finished glide, best first. Main thread. */
    fun decode(stroke: GlideStroke, context: GestureDecoder.Context?): List<GestureDecoder.Candidate> {
        val current = indexes ?: return emptyList()
        val decoder = mainDecoders(current)
        // The word and, for the strip, at least two alternatives (a second, wider look when the first
        // finds fewer; about a millisecond at most, once per glide).
        val result = decoder.decodeWithAlternatives(stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context)
        // Debug builds only, and off unless enabled (adb shell setprop log.tag.FrogGlideStroke DEBUG): the
        // glide and all the decode used, as a JVM fixture line.
        if (GlideStrokeTap.enabled()) {
            val predictions = (context as? GlideRules.PredictionContext)?.predictions.orEmpty()
            GlideStrokeTap.log(
                GlideStrokeLog.format(
                    stroke.keyboard, stroke.xs, stroke.ys, stroke.size, result.map { it.word },
                    current.languages, predictions, current.learnedWords,
                ),
            )
        }
        return result
    }

    /**
     * The dictionary's emoji for a glided [word] ([StripEmoji.forGlidedWord]): the ones typing the word
     * offers, of which [StripEmoji] picks the strip's one, as after typing it ("hello" -> 🤗, "world" -> 🌍,
     * as Gboard after a glide; "yo" none). Main thread.
     */
    fun emojiFor(word: String): List<String> {
        val current = indexes ?: return emptyList()
        return StripEmoji.forGlidedWord(word, current.sources, current.sourceLanguages)
    }

    /**
     * Whether a dictionary of the glide's languages keeps [word] off the strip ([GlideLexicon.hides]: the
     * blocklist flags it in any of them). Main thread.
     */
    fun hides(word: String): Boolean {
        val current = indexes ?: return false
        for (source in current.sources) if (source.hides(word)) return true
        return false
    }

    /**
     * Decodes a glide still in progress in the background ([GlideLiveGuess.decode]); [onResult] runs on
     * the main thread with it unless a newer result has been handed over already or the glide ended. A
     * request still waiting is replaced by a newer one; one being decoded still delivers, so the strip
     * keeps up even when decoding takes longer than the updates come.
     */
    fun decodeLive(stroke: GlideStroke, context: GestureDecoder.Context?, onResult: (GlideLiveGuess.Decode) -> Unit) {
        val ticket = live.request(stroke)
        // With StripTrace on: a `task name=glideLive` line per decode run (one replaced while it waited has
        // none), and `task name=glideLiveResult` for its result on the main thread (wait: the time it waited
        // there; ms: the live word and the strip's work with it). No letters are logged.
        val queued = StripTrace.stamp()
        worker.removeCallbacksAndMessages(LIVE)
        worker.postAtTime({
            val current = indexes ?: return@postAtTime
            if (workerDecoderFor !== current) {
                workerDecoder = GestureDecoder(current.all)
                workerOpenDecoder = GestureDecoder(current.beginnings)
                workerDecoderFor = current
            }
            val decoder = workerDecoder ?: return@postAtTime
            var decoded: GlideLiveGuess.Decode? = null
            StripTrace.task(LIVE_TASK, queued) {
                decoded = GlideLiveGuess.decode(decoder, workerOpenDecoder, stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context, ts = stroke.ts, lexicons = current.all)
            }
            val result = decoded ?: return@postAtTime
            val posted = StripTrace.stamp()
            main.post {
                if (!live.deliver(ticket)) return@post
                StripTrace.task(LIVE_RESULT_TASK, posted) { onResult(result) }
            }
        }, LIVE, SystemClock.uptimeMillis())
    }

    /**
     * The newest stroke [decodeLive] was given whose result has not come back, or null, taken for
     * [decodeLiveNow]: the request still queued and every result still on its way are dropped, as they
     * are of that stroke or older. Main thread.
     */
    fun takePendingLive(): GlideStroke? {
        val stroke = live.takeNow() ?: return null
        worker.removeCallbacksAndMessages(LIVE)
        return stroke
    }

    /**
     * [decodeLive] now, on the main thread (about 0.06 ms median, 0.35 ms p95 on the JVM eval), for a
     * glide whose first live word is due in the frame being started and has not come back from the
     * worker ([GlideLiveOnset.Host.wordNow]); [stroke] from [takePendingLive]. Null before words are indexed.
     */
    fun decodeLiveNow(stroke: GlideStroke, context: GestureDecoder.Context?): GlideLiveGuess.Decode? {
        val current = indexes ?: return null
        val decoder = mainDecoders(current)
        return GlideLiveGuess.decode(decoder, mainOpenDecoder, stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context, ts = stroke.ts, lexicons = current.all)
    }

    /**
     * The main thread's whole-word decoder for [current] (and [mainOpenDecoder] with it), made once per index:
     * the ones [prepare] built off the main thread and handed over, or, for an index whose decoders are still
     * on their way (a decode in the moment between the two), made here.
     */
    private fun mainDecoders(current: Indexes): GestureDecoder {
        mainDecoder?.takeIf { mainDecoderFor === current }?.let { return it }
        return newDecoder(current.all).also {
            mainDecoder = it
            mainOpenDecoder = newDecoder(listOf(current.beginnings))
            mainDecoderFor = current
        }
    }

    /** Whether the main thread holds decoders for the index in place ([mainDecoders] builds nothing). Main thread; tests. */
    internal val mainDecodersReady: Boolean
        get() = indexes.let { it != null && mainDecoderFor === it }

    /** Drops pending live results (the glide ended or was cancelled). */
    fun cancelLive() {
        live.cancel()
        worker.removeCallbacksAndMessages(LIVE)
    }

    fun close() {
        cancelLive()
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "FrogGlide"
        private val LIVE = Any()
        /** [StripTrace] task names of a live decode and of its result on the main thread ([decodeLive]). */
        private const val LIVE_TASK = "glideLive"
        private const val LIVE_RESULT_TASK = "glideLiveResult"
        /** Typed this often before a word the dictionary lacks glides too. */
        internal const val LEARNED_MIN_COUNT = 3
    }
}
