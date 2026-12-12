package xyz.beffa.frog.companion.keyboard

import android.os.Process
import xyz.beffa.frog.companion.keyboard.glide.GlideLexicon
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the [WordPredictor] on one background thread so a keystroke never waits for it: the keyboard
 * asks with [request], the newest question wins, and the answer comes back on [deliver] (the main
 * thread). Each key that changes the word asks for the word at once ([prefetch]), and that answer, which the
 * strip then shows, carries the autocorrection for exactly that word and context, so Space ([spaceAnswer])
 * finds its decision made. When it is not (Space right after the last letter, the worker still on it), Space
 * does not wait: it commits the word as typed, and the keyboard applies the correction when it comes
 * ([answerLate]), also while the next word is already being typed ([LateCorrection]): never a pause between
 * the key and its text, and never a correction skipped. History saves wait while questions are queued
 * ([saveWhenIdle]).
 *
 * The worker owns the dictionaries (loaded on first use per language), the predictor and the
 * person's [UserHistory]; learning calls are queued to it as well. A question's languages are
 * [SuggestionLanguage] ids: each reads its dictionary ([SuggestionLanguage.dictionariesFor], Schweizerdeutsch
 * German's), and a primary language of the person's own words gets [newOwnWordsPredictor]'s predictor. [StripTrace] logs each question's way
 * through the queue, the worker and back to [deliver], and every other worker task, when it is on.
 *
 * Questions come first ([ordered], [idle]): a question, Space's late answer, a history change and a [prepare]
 * for other languages keep their order, and the housekeeping ([glideWords], [flush], due saves, [warm], a
 * [prepare] of what is loaded already) waits until none of those does, so a field's first letter never
 * queues behind it (r21c: the first words came 130 ms after the first letter's commit, Gboard's within 79).
 *
 * [worker] is the engine's own thread unless one is given (tests). That thread runs at
 * [Process.THREAD_PRIORITY_FOREGROUND] ([raisePriority], called once on it as it starts), so a first
 * letter's question is not starved by the app, its RenderThread and the key previews' frames (r16: the
 * first words came 95-139 ms after the first key, with the predictor itself at a few ms). Never higher:
 * DISPLAY and above would take time from the frames themselves.
 */
class SuggestionEngine(
    private val openLexicon: (language: String) -> Lexicon?,
    private val store: HistoryStore,
    private val deliver: Executor,
    worker: ExecutorService? = null,
    private val newPredictor: (lexicons: List<Lexicon>, history: UserHistory, keyLayout: KeyLayout) -> Predictor = ::WordPredictor,
    /** Raises the calling thread's priority; the engine's own worker thread calls it once as it starts. A no-op on the JVM. */
    raisePriority: () -> Unit = { Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND) },
    /** The predictor while the primary language is one of the person's own words ([SuggestionLanguage.ownWordsFirst]). */
    private val newOwnWordsPredictor: (lexicons: List<Lexicon>, history: UserHistory, keyLayout: KeyLayout) -> Predictor =
        { lexicons, history, keyLayout -> WordPredictor(lexicons, history, keyLayout, ownWordsFirst = true) },
) {
    private val worker: ExecutorService = worker ?: Executors.newSingleThreadExecutor { r ->
        Thread({
            // A priority the system refuses leaves the thread as it was; the questions still run.
            runCatching(raisePriority)
            r.run()
        }, "frog-suggestions").apply { isDaemon = true }
    }

    /** Where the person's history lives between sessions. Called on the worker thread. */
    interface HistoryStore {
        fun load(): UserHistory
        fun save(history: UserHistory)
    }

    /** What the worker asks for words: [WordPredictor], or a stand-in in tests. */
    interface Predictor {
        fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean = true): WordPredictor.Result

        /** [suggest] knowing where each letter was tapped; a stand-in may ignore it. */
        fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean, taps: TapOffsets?): WordPredictor.Result =
            suggest(typed, context, allowAutoCorrect)
        fun predict(context: TypingContext, limit: Int = 3): List<String>
        fun noteCommitted(word: String)
    }

    data class Query(
        /** The word being typed; empty asks for next-word predictions. */
        val typed: String,
        val context: TypingContext,
        val languages: List<String>,
        val keyLayout: KeyLayout,
        val autoCorrect: Boolean,
        /**
         * Where [typed]'s letters were tapped, read when the question is asked ([ComposingTaps.of]): part of
         * the question, so an answer computed for other taps never answers it, and a late answer prices the
         * taps of the word Space committed, not those of the word typed since.
         */
        val taps: TapOffsets? = null,
    )

    /**
     * The words for [query]: [result] for a word being typed (with its emoji, see [WordPredictor.Result]),
     * or next-word [predictions], which never come with emoji, as on Gboard ("hello " -> my | I | how).
     */
    class Answer(
        val query: Query,
        val result: WordPredictor.Result,
        val predictions: List<String>,
        internal val generation: Int,
    )

    // Worker-confined state.
    private val lexicons = HashMap<String, Lexicon>()
    /** Written once, on the worker; volatile for [isBlocked], which only reads its thread-safe part. */
    @Volatile private var history: UserHistory? = null
    private var predictor: Predictor? = null
    private var predictorLanguages: List<String> = emptyList()
    private var predictorLayout: KeyLayout? = null
    private var unsaved = 0

    @Volatile private var last: Answer? = null
    /** How Space found its corrections ([spaceAnswer]) and how the late ones went. Main thread. */
    val spaceWaits = WaitStats()

    /** Logs [spaceWaits]; the keyboard turns it on in debug builds only. */
    @Volatile var timeSpace = false

    /** Notified whenever [last] changes, for [await]. */
    private val answered = Object()
    /**
     * History changes asked for (main thread) and applied (worker): an answer counts as current only when
     * it was computed after every change asked for so far.
     */
    @Volatile private var requested = 0
    @Volatile private var applied = 0
    private val pending = AtomicReference<Pending?>(null)
    /** The question the worker is computing, with the history generation it computes it at. */
    @Volatile private var computing: Pending? = null
    @Volatile private var computingGeneration = 0
    /** When the last drain task was queued ([StripTrace.stamp]), for its `drain` line's wait. */
    @Volatile private var drainQueuedAt = 0L
    /** What [glideWords] last queued, with the history changes asked for by then ([requested]). Main thread. */
    private var glideAsked: GlideAsk? = null
    /** Numbers [glideWords]' tasks as they are queued: a task whose number is not the latest one is stale. */
    @Volatile private var glideLatest = 0

    private data class GlideAsk(val languages: List<String>, val keyLayout: KeyLayout, val minLearned: Int, val generation: Int)

    /** What [prepare] last asked for. Main thread. */
    private var prepareAsked: PrepareAsk? = null

    private data class PrepareAsk(val languages: List<String>, val keyLayout: KeyLayout)

    /** A predictor [prepare] built that no question has asked yet: [warm]'s, unless a question gets to it first. Worker. */
    private var unwarmed: Predictor? = null

    /**
     * The worker's first lane: questions ([drain]), Space's late answers ([answerLate]), history changes
     * ([learn], [keep], [unlearn], [block]) and a [prepare] for other languages or another layout, first come
     * first served, so a question sees every change asked before it, and a late answer comes before any
     * change asked after it.
     */
    private val ordered = ConcurrentLinkedQueue<Runnable>()

    /**
     * The worker's second lane, housekeeping no question needs first: [glideWords], [flush], a due save
     * ([saveWhenIdle]), [warm], a [prepare] of what is loaded already and the priority trace. Its tasks run
     * in order, each only when no [ordered] task waits (r21c: a first letter's question no longer waits
     * behind a field start's).
     */
    private val idle = ConcurrentLinkedQueue<Runnable>()

    /**
     * One turn of [worker]: the next [ordered] task, else the next [idle] one. Each task queues one turn, so
     * every task runs, and a task given to [worker] itself (tests) still runs after every task queued before it.
     */
    private val turn = Runnable { (ordered.poll() ?: idle.poll())?.run() }

    /**
     * A question waiting for the worker; [direct] answers on the worker instead of on [deliver]. A strip
     * question for the same words asked while it is computed is [attach]ed to it instead of asked again.
     */
    private class Pending(val query: Query, val direct: Boolean, val onAnswer: (Answer) -> Unit) {
        /** Numbers the questions in [StripTrace]'s lines. */
        val id = ids.incrementAndGet()
        /** When it was asked, with the trace on ([StripTrace.stamp]). */
        val askedAt = StripTrace.stamp()
        private var also: ((Answer) -> Unit)? = null
        private var done = false

        /** Also hands its answer to [onAnswer] (on [deliver]); false once it was answered. */
        @Synchronized fun attach(onAnswer: (Answer) -> Unit): Boolean {
            if (done) return false
            val before = also
            also = if (before == null) onAnswer else { a -> before(a); onAnswer(a) }
            return true
        }

        /** Marks it answered; what was [attach]ed to it. */
        @Synchronized fun finish(): ((Answer) -> Unit)? {
            done = true
            return also
        }

        private companion object {
            val ids = AtomicInteger()
        }
    }

    /**
     * Loads [languages] ahead of the first keystroke. A predictor built or rebuilt here answers one
     * throwaway question ([warm]), so the field's first real one does not pay for its first use.
     *
     * Other languages or another layout than the last call's go in the [ordered] lane: a question asked
     * after it is answered by the predictor it builds. The same ones (every field start) are housekeeping
     * ([idle]): the worker has them unless a question for other languages replaced them since, and a first
     * letter's question goes first. The warm-up is housekeeping either way.
     */
    fun prepare(languages: List<String>, keyLayout: KeyLayout) {
        val ask = PrepareAsk(languages, keyLayout)
        val queued = StripTrace.stamp()
        if (ask == prepareAsked) {
            enqueue("prepare", idle = true) {
                build(languages, keyLayout)
                warmBuilt(queued)
            }
            return
        }
        prepareAsked = ask
        enqueue("prepare") { build(languages, keyLayout) }
        execute(idle = true) { warmBuilt(queued) }
    }

    /** [predictorFor], noting a predictor built here for [warmBuilt]. */
    private fun build(languages: List<String>, keyLayout: KeyLayout) {
        val before = predictor
        val built = predictorFor(languages, keyLayout)
        if (built != null && built !== before) unwarmed = built
    }

    /** [warm]s the predictor [build] made, unless a question has asked it since or it was replaced; [queued] for [StripTrace]. */
    private fun warmBuilt(queued: Long) {
        val p = unwarmed ?: return
        unwarmed = null
        if (p === predictor) warm(p, queued)
    }

    /**
     * One question to a predictor [prepare] just built, its answer thrown away: "t" at a sentence start,
     * which walks the dictionaries, the error model, the sentence-start context and the person's words, so
     * a field's first letter pays no class loading, first-use allocation or page faults (r16: the first
     * words came 95-139 ms after the first key on the device, the predictor itself a few ms on the JVM). It
     * sets nothing the strip reads ([last], [requested], [applied]) and delivers nothing.
     */
    private fun warm(p: Predictor, queued: Long) {
        // Asked with the trace off ([queued] 0), it is not traced, as every task queued then.
        if (!StripTrace.on || queued == 0L) return warmOnce(p)
        StripTrace.task("warm", queued, StripTrace.IDLE) { warmOnce(p) }
    }

    private fun warmOnce(p: Predictor) {
        runCatching { suggest(p, WARM_TYPED, TypingContext.START, true, null) }
    }

    /** Logs the worker thread's priority from the worker, when [StripTrace] is on. */
    fun tracePriority() {
        if (StripTrace.on) execute(idle = true) { StripTrace.priority("worker") }
    }

    /** The newest answer, when it answers [query]. */
    fun latest(query: Query): Answer? = last?.takeIf { it.query == query && it.generation == requested }

    /**
     * The newest answer, [query]'s own or one computed for an earlier prefix of the same word ([sameWord]):
     * "h"'s words while "hel" is typed, which the strip may show until "hel"'s come ([FirstLetterSwitch]).
     * A [prefetch]'s answer counts as well as one the strip asked for.
     */
    fun latestPrefixOf(query: Query): Answer? = last?.takeIf { it.generation == requested && sameWord(it.query, query) }

    /**
     * Computes [query] in the background; [onAnswer] runs on [deliver] unless a newer request replaced it.
     * The same question already being computed (a [prefetch]) is not asked again: its answer is handed on.
     */
    fun request(query: Query, onAnswer: (Answer) -> Unit): Boolean {
        val c = computing
        if (c != null && c.query == query && computingGeneration == requested && c.attach(onAnswer)) {
            StripTrace.attach(c.id)
            return true
        }
        return submit(Pending(query, direct = false, onAnswer), "request")
    }

    /**
     * Starts computing [query] now, at the key that changed the word, rather than at the strip's next frame,
     * so Space finds its decision made. Nothing when it is answered, being computed or waiting already.
     * [onAnswer], when given, gets the answer on [deliver] unless a newer question replaced it first (the
     * strip, while it waits for a first letter's words, takes them from either kind of question).
     */
    fun prefetch(query: Query, onAnswer: ((Answer) -> Unit)? = null) {
        if (latest(query) != null) return
        if (computing?.query == query && computingGeneration == requested) return
        if (pending.get()?.query == query) return
        submit(if (onAnswer == null) Pending(query, direct = true) {} else Pending(query, direct = false, onAnswer), "prefetch")
    }

    /**
     * Space committed [query]'s word as typed ([spaceAnswer] had no answer in hand): [onAnswer] gets its
     * answer on [deliver] as soon as it is computed (at once when the worker already has it), before any
     * history change asked for after it, and unlike a strip question no newer question replaces it. Its
     * correction can then still be applied ([LateCorrection]).
     */
    fun answerLate(query: Query, onAnswer: (Answer) -> Unit) = enqueue("late") {
        val answer = last?.takeIf { it.query == query && it.generation == applied } ?: compute(query)
        deliver.execute { onAnswer(answer) }
    }

    /**
     * The answer to [query]: the one the strip already has, the one the worker is computing for it, or one
     * computed now, waiting at most [timeoutMs] (also for dictionaries still loading). It takes the place
     * of a strip question still waiting, so it runs right after the word the worker is busy with. Null when
     * the time runs out. Blocks the calling thread: the strip's short wait for words it must show in the
     * same frame ([StripModeRules.waitsForWords]), and Enter's at most one frame ([SpaceCorrector.decide]);
     * Space never calls it ([spaceAnswer]).
     */
    fun await(query: Query, timeoutMs: Long = AWAIT_MS): Answer? {
        latest(query)?.let { return it }
        val inFlight = computing?.query == query && computingGeneration == requested
        if (!inFlight && !submit(Pending(query, direct = true) {}, "await")) return null
        val deadline = System.nanoTime() + timeoutMs * NANOS_PER_MS
        synchronized(answered) {
            while (true) {
                latest(query)?.let { return it }
                val left = (deadline - System.nanoTime()) / NANOS_PER_MS
                if (left <= 0) return null
                try {
                    answered.wait(left)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
    }

    /**
     * What Space commits [query]'s word as, never waited for: the answer in hand for exactly this word and
     * context, which [prefetch] asked for at the word's last key. Null when it is not in yet: the word is
     * then committed as typed and corrected when its answer comes ([answerLate]). Asks nothing of the
     * worker, so it cannot block. Main thread.
     */
    fun spaceAnswer(query: Query): Answer? {
        val started = System.nanoTime()
        val answer = latest(query)
        spaceWaits.record(System.nanoTime() - started, ready = answer != null)
        return answer
    }

    /** Queues [request] for the worker, in place of a question still waiting; [kind] names it for [StripTrace]. */
    private fun submit(request: Pending, kind: String): Boolean {
        StripTrace.ask(request.id, kind, request.query.typed, request.query.context != TypingContext.NONE)
        val replaced = pending.getAndSet(request)
        if (replaced != null) {
            StripTrace.coalesced(replaced.id, request.id)
            return true
        }
        drainQueuedAt = StripTrace.stamp()
        return execute(drainTask)
    }

    private val drainTask = Runnable { drain() }

    /**
     * Counts a committed [word] (weight > 1 for explicit choices; [picked] for a next-word prediction
     * chosen from the strip) and the continuation it forms with the context.
     */
    fun learn(word: String, context: TypingContext, weight: Int = 1, picked: Boolean = false) = change("learn") {
        history().learn(word, context.previous, weight, context.sentenceStart, context.secondWord, picked)
        predictor?.noteCommitted(word)
        changed()
    }

    /**
     * The person kept [word] as typed in [context]: it is learned once, as a word committed with Space, and
     * marked kept ([UserHistory.keep]) so autocorrect leaves it alone from now on, but only where the
     * correction was another spelling: [undone], an autocorrection they undid with Delete ("hello" back to
     * "helo"), or else the one Space would have made (a word left in a field as it closed). A correction that
     * only adds an apostrophe or a capital ("its" -> "it's", "i" -> "I", "dont" -> "don't") is not marked:
     * its own rules, per word and per context, decide when the learned word stops it. [taps], where the word's
     * letters were tapped, make the correction Space would have made the one it would have made for them.
     */
    fun keep(word: String, context: TypingContext, undone: String? = null, taps: TapOffsets? = null) = change("keep") {
        val corrected = undone ?: predictor?.let { suggest(it, word, context, true, taps) }?.autoCorrection
        history().learn(word, context.previous, 1, context.sentenceStart, context.secondWord)
        if (corrected != null && !sameSpelling(corrected, word)) history().keep(word)
        predictor?.noteCommitted(word)
        changed()
    }

    /** Takes back a [learn], for an autocorrection the person undid. */
    fun unlearn(word: String, context: TypingContext) = change("unlearn") {
        history().unlearn(word, context.previous, context.secondWord)
        changed()
    }

    /**
     * Whether the person removed [word] from the strip ([block]), as far as the worker has applied it; false
     * before the history is loaded. Any thread ([UserHistory.blocks]).
     */
    fun isBlocked(word: String): Boolean = history?.blocks(word) == true

    /** Forgets [word] for good (long-press "Remove suggestion"). */
    fun block(word: String) = change("block") {
        history().block(word)
        changed(saveNow = true)
    }

    /**
     * Glide typing's words: loads [languages] like [prepare], then hands [onReady] (on [deliver]) each
     * loaded dictionary as a [GlideLexicon] (immutable, safe to read on any thread), keyed by its name
     * ([SuggestionLanguage.dictionariesFor]: "de" for Schweizerdeutsch), and the person's words typed at
     * least [minLearned] times, as written, with their counts. With a primary language of the person's own
     * words every word they typed glides from its first use, its count weighed [OWN_GLIDE_WEIGHT] times.
     *
     * [unlessUnchanged]: the caller still has the words the last call handed it (glide is prepared), so
     * nothing is queued when [languages], [keyLayout], [minLearned] and the person's words are what that
     * call was for, no learn, keep, unlearn or block asked for since. Every field start asks (r16: the
     * task, a walk over the whole history, sat in the worker's queue ahead of the first letter's question).
     * Returns whether a task was queued.
     *
     * A task whose call a newer one followed before it ran does nothing: in the [idle] lane it can run after
     * a newer [prepare], and building its own languages' predictor again would drop that prepare's (r22
     * review: languages A, B, C before the worker got to it built C twice, the second time never warmed).
     * The newer call hands [onReady] its words. A predictor a task does build is warmed ([warmBuilt]).
     */
    fun glideWords(
        languages: List<String>,
        keyLayout: KeyLayout,
        minLearned: Int,
        unlessUnchanged: Boolean = false,
        onReady: (lexicons: Map<String, GlideLexicon>, learned: List<Pair<String, Int>>) -> Unit,
    ): Boolean {
        val ask = GlideAsk(languages, keyLayout, minLearned, requested)
        if (unlessUnchanged && ask == glideAsked) return false
        // Set before the task is queued, which the worker may run at once.
        val serial = ++glideLatest
        val asked = StripTrace.stamp()
        val queued = enqueue("glideWords", idle = true) {
            if (serial != glideLatest) return@enqueue
            val before = predictor
            build(languages, keyLayout)
            if (predictor !== before) execute(idle = true) { warmBuilt(asked) }
            val glide = HashMap<String, GlideLexicon>()
            for (dictionary in SuggestionLanguage.dictionariesFor(languages)) lexicons[dictionary]?.let { glide[dictionary] = it.glideLexicon() }
            val own = SuggestionLanguage.ownWordsFirst(languages)
            val min = if (own) 1 else minLearned
            val weight = if (own) OWN_GLIDE_WEIGHT else 1
            val learned = ArrayList<Pair<String, Int>>()
            history().forEachWord { _, w -> if (w.count >= min && !history().isBlocked(w.display)) learned.add(w.display to w.count * weight) }
            deliver.execute { onReady(glide, learned) }
        }
        glideAsked = ask.takeIf { queued }
        return queued
    }

    /** Writes the history if anything changed. */
    fun flush() = enqueue("flush", idle = true) { if (unsaved > 0) save() }

    fun close() {
        flush()
        worker.shutdown()
    }

    private fun drain() {
        // Read before the question is taken: a newer drain can be queued only once it is.
        val queuedAt = drainQueuedAt
        val request = pending.getAndSet(null) ?: return
        computingGeneration = applied
        computing = request
        val started = StripTrace.drain(request.id, queuedAt, request.askedAt, if (StripTrace.on) idle.size else -1)
        val cpu = StripTrace.cpuStamp()
        val answer = try {
            compute(request.query)
        } finally {
            computing = null
        }
        StripTrace.done(request.id, started, cpu)
        val attached = request.finish()
        if (request.direct) request.onAnswer(answer) else post(request.id, request.onAnswer, answer)
        if (attached != null) post(request.id, attached, answer)
    }

    /** Hands question [id]'s [answer] to [onAnswer] on [deliver]. */
    private fun post(id: Int, onAnswer: (Answer) -> Unit, answer: Answer) {
        val posted = StripTrace.stamp()
        deliver.execute {
            StripTrace.deliver(id, posted)
            onAnswer(answer)
        }
    }

    private fun compute(query: Query): Answer {
        val gen = applied
        val p = predictorFor(query.languages, query.keyLayout)
        // A question warms the predictor it asks: the warm-up queued behind it has nothing left to do.
        if (p != null && p === unwarmed) unwarmed = null
        val answer = when {
            p == null -> Answer(query, WordPredictor.Result.EMPTY, emptyList(), gen)
            query.typed.isEmpty() -> Answer(query, WordPredictor.Result.EMPTY, p.predict(query.context, PREDICTIONS), gen)
            else -> Answer(query, suggest(p, query.typed, query.context, query.autoCorrect, query.taps), emptyList(), gen)
        }
        last = answer
        synchronized(answered) { answered.notifyAll() }
        return answer
    }

    /** [Predictor.suggest], with [taps] when the keyboard knows them: a stand-in that ignores taps is asked as before. */
    private fun suggest(p: Predictor, typed: String, context: TypingContext, autoCorrect: Boolean, taps: TapOffsets?): WordPredictor.Result =
        if (taps == null) p.suggest(typed, context, autoCorrect) else p.suggest(typed, context, autoCorrect, taps)

    /**
     * The predictor for [languages] (ids, primary first) on [keyLayout], built when they change: their
     * dictionaries, each opened once ([SuggestionLanguage.dictionariesFor]), and the own-words predictor
     * when the primary language is one of the person's own words.
     */
    private fun predictorFor(languages: List<String>, keyLayout: KeyLayout): Predictor? {
        if (predictor != null && languages == predictorLanguages && keyLayout == predictorLayout) return predictor
        val dictionaries = SuggestionLanguage.dictionariesFor(languages)
        lexicons.keys.retainAll(dictionaries.toSet())
        val opened = dictionaries.mapNotNull { dict -> lexicons[dict] ?: openLexicon(dict)?.also { lexicons[dict] = it } }
        predictorLanguages = languages
        predictorLayout = keyLayout
        val build = if (SuggestionLanguage.ownWordsFirst(languages)) newOwnWordsPredictor else newPredictor
        predictor = if (opened.isEmpty()) null else build(opened, history(), keyLayout)
        return predictor
    }

    private fun history(): UserHistory = history ?: store.load().also { history = it }

    private fun changed(saveNow: Boolean = false) {
        when {
            saveNow -> save()
            ++unsaved == SAVE_EVERY -> saveWhenIdle()
        }
    }

    /**
     * Saves the history once no question waits for the worker: encoding it takes a phone milliseconds, which
     * a strip question or Space's correction queued behind it would wait for. While one waits, the save goes
     * back in the queue behind it.
     */
    private fun saveWhenIdle() {
        val queued = StripTrace.stamp()
        execute(idle = true) {
            when {
                unsaved == 0 -> Unit
                pending.get() != null -> saveWhenIdle()
                // Traced, the save is wrapped in a lambda; untraced, it allocates nothing more than it did.
                StripTrace.on -> StripTrace.task("save", queued, StripTrace.IDLE) { save() }
                else -> save()
            }
        }
    }

    /** Queues a history change ([name] for [StripTrace]); answers computed before it stop counting as current right away. */
    private fun change(name: String, block: () -> Unit) {
        val g = ++requested
        val queued = StripTrace.stamp()
        execute {
            StripTrace.task(name, queued, StripTrace.ORDERED, block)
            applied = g
        }
    }

    private fun save() {
        history?.let(store::save)
        unsaved = 0
    }

    /**
     * Queues a worker task other than a question, in the [idle] lane when [idle], else in the [ordered] one;
     * [name] names it for [StripTrace]. With the trace off when it is queued, [block] goes to the worker as it
     * is (no wrapper) and is not traced.
     */
    private fun enqueue(name: String, idle: Boolean = false, block: () -> Unit): Boolean {
        if (!StripTrace.on) return execute(idle, block)
        val queued = StripTrace.stamp()
        val lane = if (idle) StripTrace.IDLE else StripTrace.ORDERED
        return execute(idle) { StripTrace.task(name, queued, lane, block) }
    }

    private fun execute(idle: Boolean = false, block: () -> Unit): Boolean = execute(Runnable(block), idle)

    /** Puts [task] in its lane and queues a [turn] for it; false, and nothing queued, once the worker is shut down. */
    private fun execute(task: Runnable, idle: Boolean = false): Boolean {
        val lane = if (idle) this.idle else ordered
        lane.add(task)
        if (runCatching { worker.execute(turn) }.isSuccess) return true
        lane.remove(task)
        return false
    }

    companion object {
        /**
         * Whether the key that made [query]'s word asks for it as it is handled ([prefetch]) rather than at
         * the strip's next frame: a word Space may correct (the answer carries its correction, [spaceAnswer]),
         * and a word's first letter whatever its context, also before that was read ([TypingContext.NONE],
         * no correction). The first letter's words are the strip's first over a chip, Undo or the toolbar
         * ([FirstLetterSwitch]); asked at the key the worker starts on them a frame sooner, and the strip's
         * own question joins it or, still waiting, takes its place.
         */
        fun asksAtKey(query: Query): Boolean = query.autoCorrect || query.typed.length == 1

        /**
         * [answer] asks about the same word as [current], as typed then: its letters a start of [current]'s
         * with only word characters after them ([FirstLetterSwitch.sameWordPrefix]; "h" of "hel", "hel"
         * itself, not "he" of "he "), in the same languages and layout, and after the same words, or
         * before those were read ([TypingContext] NONE: a first letter asks before its context is known).
         */
        fun sameWord(answer: Query, current: Query): Boolean =
            FirstLetterSwitch.sameWordPrefix(answer.typed, current.typed) &&
                answer.languages == current.languages && answer.keyLayout == current.keyLayout &&
                (answer.context == current.context || answer.context == TypingContext.NONE)

        /**
         * Of [a] and [b], the answer to show for [query]: one that answers it exactly, else the one for the
         * longer earlier prefix of the same word ([sameWord]); null when neither is for that word.
         */
        fun closer(query: Query, a: Answer?, b: Answer?): Answer? {
            val sa = a?.takeIf { sameWord(it.query, query) }
            val sb = b?.takeIf { sameWord(it.query, query) }
            return when {
                sa == null -> sb
                sb == null -> sa
                sa.query == query -> sa
                sb.query == query -> sb
                sb.query.typed.length > sa.query.typed.length -> sb
                else -> sa
            }
        }

        /** [a] and [b] are one spelling but for case and apostrophes: "don't" and "dont", "I" and "i". */
        fun sameSpelling(a: String, b: String): Boolean =
            UserHistory.keyOf(a).replace("'", "") == UserHistory.keyOf(b).replace("'", "")

        /**
         * Default longest [await]: LatinIME's GET_SUGGESTED_WORDS_TIMEOUT. A word takes the predictor 0.2-0.3 ms
         * on a desktop JVM and a few ms on a mid-range phone, so the wait is only long while the worker is busy
         * or still loading.
         */
        const val AWAIT_MS = 200L

        /**
         * How many uses each use of a word counts for glide in a language of the person's own words
         * ([glideWords]): once is then as many as the glide index wants of a word no dictionary has
         * ([GlideEngine.LEARNED_MIN_COUNT]), and a word they write ranks as a common one.
         */
        const val OWN_GLIDE_WEIGHT = 3
        private const val NANOS_PER_MS = 1_000_000L
        private const val SAVE_EVERY = 20
        private const val PREDICTIONS = 3
        /** [warm]'s question: a common first letter. */
        private const val WARM_TYPED = "t"
    }
}

/**
 * How Space found its corrections ([SuggestionEngine.spaceAnswer]): how many Spaces asked, how many found
 * the answer in hand ([ready], hits), how many did not ([missed]: committed as typed, never waited for), how
 * many of those the late answer then corrected in place ([late]) and how many corrections came when the
 * person had moved on ([lost]), with how long Space's lookup took, in powers of two of a microsecond, for
 * p50 / p95. Recording allocates nothing. Not thread-safe: one thread.
 */
class WaitStats {
    var count = 0
        private set
    /** Answered by the answer already in hand (computed at the word's last key), without waiting. */
    var ready = 0
        private set
    /** No answer in hand: the word was committed as typed, its correction left to the late answer. */
    var missed = 0
        private set
    /** Late corrections applied in place ([LateCorrection]). */
    var late = 0
        private set
    /** Late corrections that could not be applied: the cursor moved, or more than the next word was typed. */
    var lost = 0
        private set
    var maxMicros = 0L
        private set
    /** Bucket b counts lookups of [2^(b-1), 2^b) µs; bucket 0 those under 1 µs. */
    private val buckets = IntArray(BUCKETS)

    /** One Space's lookup, [nanos] long, that found its answer in hand when [ready]. */
    fun record(nanos: Long, ready: Boolean) {
        val micros = nanos / 1_000
        count++
        if (ready) this.ready++ else missed++
        if (micros > maxMicros) maxMicros = micros
        buckets[minOf(BUCKETS - 1, 64 - java.lang.Long.numberOfLeadingZeros(micros))]++
    }

    /** A missed correction came and was applied in place. */
    fun lateApplied() {
        late++
    }

    /** A missed correction came after the person had moved on: the word stays as typed. */
    fun lateLost() {
        lost++
    }

    /** The lookup [fraction] of the lookups stay under, as its bucket's upper bound in µs; 0 with none. */
    fun percentileMicros(fraction: Double): Long {
        if (count == 0) return 0
        val rank = kotlin.math.ceil(fraction * count).toInt().coerceIn(1, count)
        var seen = 0
        for (b in buckets.indices) {
            seen += buckets[b]
            if (seen >= rank) return 1L shl b
        }
        return 1L shl (BUCKETS - 1)
    }

    fun summary(): String =
        "n=$count hits=$ready misses=$missed late=$late lost=$lost p50<${percentileMicros(0.5)}us p95<${percentileMicros(0.95)}us max=${maxMicros}us"

    companion object {
        private const val BUCKETS = 24

        /** How often (in Spaces) the keyboard logs [summary] in debug builds. */
        const val LOG_EVERY = 25
    }
}
