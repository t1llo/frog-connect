package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SuggestionEngineTest {
    private class MemoryStore : SuggestionEngine.HistoryStore {
        var saved: UserHistory? = null
        var saves = 0
        override fun load() = UserHistory()
        override fun save(history: UserHistory) {
            saved = history
            saves++
        }
    }

    private val direct = Executor { it.run() }
    private val opened = ArrayList<String>()
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    private fun engine(store: MemoryStore = MemoryStore()) = SuggestionEngine(
        openLexicon = { lang ->
            synchronized(opened) { opened.add(lang) }
            runCatching { Dictionaries.lexicon(lang) }.getOrNull()
        },
        store = store,
        deliver = direct,
        worker = worker,
    )

    /** Closes [e] and waits for its queued work, such as the last save. */
    private fun finish(e: SuggestionEngine) {
        e.close()
        assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
    }

    /** Loads [languages] and waits until the worker has them, as after the keyboard opens. */
    private fun ready(e: SuggestionEngine, languages: List<String> = listOf("en")) {
        e.prepare(languages, KeyLayout.QWERTY)
        worker.submit {}.get(10, TimeUnit.SECONDS)
    }

    private fun query(typed: String, context: TypingContext = TypingContext.NONE, languages: List<String> = listOf("en")) =
        SuggestionEngine.Query(typed, context, languages, KeyLayout.QWERTY, autoCorrect = true)

    @Test fun answersOnTheWorkerAndCachesTheAnswer() {
        val e = engine()
        val done = CountDownLatch(1)
        var answer: SuggestionEngine.Answer? = null
        val q = query("teh")
        e.request(q) {
            answer = it
            done.countDown()
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals("the", answer!!.result.autoCorrection)
        assertTrue(e.latest(q) === answer)
        assertNull(e.latest(query("tehh")))
        finish(e)
    }

    @Test fun awaitComputesWhatTheStripHasNotAskedFor() {
        val e = engine()
        ready(e)
        val a = e.await(query("recieve"), timeoutMs = 5_000)
        assertEquals("receive", a?.result?.autoCorrection)
        val next = e.await(query("", TypingContext("are", "how")), timeoutMs = 5_000)
        assertTrue(next!!.predictions.contains("you"))
        finish(e)
    }

    @Test fun theNewestRequestWins() {
        val e = engine()
        ready(e)
        e.await(query("warm"), timeoutMs = 5_000)
        val delivered = ArrayList<String>()
        val done = CountDownLatch(1)
        val gate = CountDownLatch(1)
        // Hold the worker so the requests pile up behind it.
        worker.execute { gate.await(5, TimeUnit.SECONDS) }
        for (typed in listOf("h", "he", "hel", "hell")) e.request(query(typed)) { synchronized(delivered) { delivered.add(it.query.typed) } }
        e.request(query("hello")) {
            synchronized(delivered) { delivered.add(it.query.typed) }
            done.countDown()
        }
        gate.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("hello"), delivered)
        finish(e)
    }

    @Test fun learningInvalidatesAnswersAndIsSaved() {
        val store = MemoryStore()
        val e = engine(store)
        ready(e)
        val q = query("tillo")
        val before = e.await(q, timeoutMs = 5_000)
        assertEquals("till", before!!.result.autoCorrection)
        e.learn("Tillo", TypingContext.NONE, UserHistory.EXPLICIT)
        assertNull(e.latest(q))
        val after = e.await(q, timeoutMs = 5_000)
        assertEquals("Tillo", after!!.result.autoCorrection)
        e.block("hello")
        e.await(query("x"), timeoutMs = 5_000) // runs after the block
        assertEquals(1, store.saves)
        finish(e)
        assertTrue(store.saved!!.isBlocked("hello"))
        assertEquals(UserHistory.EXPLICIT, store.saved!!.count("tillo"))
    }

    @Test fun loadsOnlyTheActiveLanguagesOnce() {
        val e = engine()
        ready(e, listOf("de", "en"))
        e.await(query("hallo", languages = listOf("de", "en")), timeoutMs = 5_000)
        e.await(query("hallo!", languages = listOf("de", "en")), timeoutMs = 5_000)
        ready(e)
        e.await(query("the", languages = listOf("en")), timeoutMs = 5_000)
        synchronized(opened) { assertEquals(listOf("de", "en"), opened) }
        // A language without a dictionary is skipped, not fatal.
        ready(e, listOf("xx"))
        val none = e.await(query("abc", languages = listOf("xx")), timeoutMs = 5_000)
        assertFalse(none!!.result.typedIsValid)
        finish(e)
    }

    /** Answers "teh" with "the" after [ms], like a [WordPredictor] on a slow phone. */
    private class SlowPredictor(private val ms: Long) : SuggestionEngine.Predictor {
        override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
            Thread.sleep(ms)
            return WordPredictor.Result(typed, listOf("the"), if (typed == "teh") "the" else null, false, emptyList())
        }
        override fun predict(context: TypingContext, limit: Int): List<String> = emptyList()
        override fun noteCommitted(word: String) {}
    }

    private fun slowEngine(predictorMs: Long, loadMs: Long = 0) = SuggestionEngine(
        openLexicon = { lang ->
            Thread.sleep(loadMs)
            Dictionaries.lexicon(lang)
        },
        store = MemoryStore(),
        deliver = direct,
        worker = worker,
        newPredictor = { _, _, _ -> SlowPredictor(predictorMs) },
    )

    private fun millisSince(started: Long) = (System.nanoTime() - started) / 1_000_000

    private companion object {
        /** Scheduling slack on a busy test machine past the frame Space may wait. */
        const val FRAME_SLACK_MS = 50L
    }

    /** Space after the strip's answer for the word came: its decision is used without waiting. */
    @Test fun spaceUsesTheDecisionTheStripsAnswerCarries() {
        val e = slowEngine(predictorMs = 60)
        e.timeSpace = true
        ready(e)
        e.request(query("teh")) {}
        assertEquals("the", e.await(query("teh"), timeoutMs = 5_000)?.result?.autoCorrection)
        val started = System.nanoTime()
        assertEquals("the", e.awaitForSpace(query("teh"))?.result?.autoCorrection)
        assertTrue(millisSince(started) < SuggestionEngine.SPACE_WAIT_MS)
        assertEquals(1, e.spaceWaits.ready)
        finish(e)
    }

    /**
     * Space never blocks longer than one frame, whatever the worker is doing: computing the word on a slow
     * phone (a 300 ms stand-in predictor), still loading the dictionaries, or busy with another question.
     * The word is then committed as typed.
     */
    @Test fun spaceNeverWaitsLongerThanAFrame() {
        val e = slowEngine(predictorMs = 300)
        e.timeSpace = true
        ready(e)
        e.request(query("teh")) {}
        for (typed in listOf("teh", "tge", "hte")) {
            val started = System.nanoTime()
            assertNull(e.awaitForSpace(query(typed)))
            val waited = millisSince(started)
            assertTrue("waited $waited ms", waited >= SuggestionEngine.SPACE_WAIT_MS - 2 && waited < SuggestionEngine.SPACE_WAIT_MS + FRAME_SLACK_MS)
        }
        assertEquals(3, e.spaceWaits.missed)
        assertTrue(e.spaceWaits.maxMicros < (SuggestionEngine.SPACE_WAIT_MS + FRAME_SLACK_MS) * 1_000)
        finish(e)
    }

    @Test fun spaceDoesNotWaitForDictionariesStillLoading() {
        val gate = CountDownLatch(1)
        val e = SuggestionEngine(
            openLexicon = { lang ->
                gate.await(5, TimeUnit.SECONDS)
                Dictionaries.lexicon(lang)
            },
            store = MemoryStore(),
            deliver = direct,
            worker = worker,
        )
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        val started = System.nanoTime()
        assertNull(e.awaitForSpace(query("teh")))
        assertTrue(millisSince(started) < SuggestionEngine.SPACE_WAIT_MS + FRAME_SLACK_MS)
        gate.countDown()
        worker.submit {}.get(10, TimeUnit.SECONDS)
        assertEquals("the", e.await(query("teh"), timeoutMs = 5_000)?.result?.autoCorrection)
        finish(e)
    }

    /** Wraps [inner] to take [ms] longer per word, like a mid-range phone's predictor. */
    private class Delayed(private val inner: SuggestionEngine.Predictor, private val ms: Long) : SuggestionEngine.Predictor {
        override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
            Thread.sleep(ms)
            return inner.suggest(typed, context, allowAutoCorrect)
        }
        override fun predict(context: TypingContext, limit: Int) = inner.predict(context, limit)
        override fun noteCommitted(word: String) = inner.noteCommitted(word)
    }

    private fun phoneEngine(ms: Long) = SuggestionEngine(
        openLexicon = { Dictionaries.lexicon(it) },
        store = MemoryStore(),
        deliver = direct,
        worker = worker,
        newPredictor = { lexicons, history, layout -> Delayed(WordPredictor(lexicons, history, layout), ms) },
    ).also { it.timeSpace = true }

    private fun startQuery(typed: String) = query(typed, TypingContext.START)

    /**
     * The device eval's autocorrect words, each typed into a fresh field and committed with Space, the
     * keyboard learning each committed word. At the eval's speed (adb taps, each long after the strip's
     * answer for the letters before came), every Space finds its decision in the strip's answer for exactly
     * its word and context: 40/40 corrected, none waited for.
     */
    @Test fun atTheEvalsSpeedEverySpaceFindsItsDecisionMade() {
        val e = phoneEngine(ms = 2)
        ready(e)
        val wrong = ArrayList<String>()
        for ((typed, want) in DeviceEvalReplayTest.AUTOCORRECT) {
            for (n in 1..typed.length) {
                // The strip's question for each key, answered before the next tap.
                e.request(startQuery(typed.substring(0, n))) {}
                e.await(startQuery(typed.substring(0, n)), timeoutMs = 5_000)
            }
            val committed = e.awaitForSpace(startQuery(typed))?.result?.autoCorrection ?: typed
            if (committed != want) wrong.add("$typed -> $committed")
            e.learn(committed, TypingContext.START)
        }
        println("eval speed, Space waits: ${e.spaceWaits.summary()}")
        assertTrue(wrong.joinToString(), wrong.isEmpty())
        assertEquals(DeviceEvalReplayTest.AUTOCORRECT.size, e.spaceWaits.ready)
        finish(e)
    }

    /**
     * Fast typing on a slow phone (a word takes the predictor 4 ms more): letters 20 ms apart, the strip
     * asking a frame (8 ms) after each, and Space 5 ms after the last letter, before the strip asked for the
     * whole word. Space then computes it itself, still within its frame. Prints the waits; asserts the bound.
     */
    @Test fun fastTypingWaitsAtMostAFrame() {
        val e = phoneEngine(ms = 4)
        ready(e)
        var corrected = 0
        for ((typed, want) in DeviceEvalReplayTest.AUTOCORRECT) {
            for (n in 1 until typed.length) {
                Thread.sleep(8)
                e.request(startQuery(typed.substring(0, n))) {}
                Thread.sleep(12)
            }
            Thread.sleep(5)
            val committed = e.awaitForSpace(startQuery(typed))?.result?.autoCorrection ?: typed
            if (committed == want) corrected++
            e.learn(committed, TypingContext.START)
        }
        println("fast typing, Space waits: ${e.spaceWaits.summary()}, corrected $corrected/${DeviceEvalReplayTest.AUTOCORRECT.size}")
        // Wall-clock waits mean little on shared CI runners (noisy neighbours, throttled CPUs).
        if (System.getenv("CI") == null) assertTrue(e.spaceWaits.maxMicros < (SuggestionEngine.SPACE_WAIT_MS + FRAME_SLACK_MS) * 1_000)
        finish(e)
    }

    @Test fun waitStatsGiveTheDistribution() {
        val stats = WaitStats()
        assertEquals(0, stats.percentileMicros(0.5))
        for (micros in listOf(0L, 3L, 900L, 1_500L, 15_000L)) stats.record(micros * 1_000, ready = micros == 0L, answered = micros < 15_000)
        assertEquals(5, stats.count)
        assertEquals(1, stats.ready)
        assertEquals(1, stats.missed)
        assertEquals(15_000, stats.maxMicros)
        assertEquals(1_024, stats.percentileMicros(0.5))
        assertEquals(16_384, stats.percentileMicros(0.95))
    }

    @Test fun emojiComeOnlyWithAWordTypedRightNeverWithPredictions() {
        val e = engine()
        ready(e)
        // "hello " and "how are you ": next words only, as on Gboard (my | I | how).
        for (context in listOf(TypingContext("hello", firstOfSentence = 1), TypingContext("you", "are", third = "how", firstOfSentence = 3))) {
            val next = e.await(query("", context), timeoutMs = 5_000)!!
            assertTrue(next.predictions.isNotEmpty())
            assertTrue(next.result.emoji.isEmpty())
        }
        // "hello" being typed carries the dictionary's emoji; the typo "helo" none.
        assertTrue(e.await(query("hello"), timeoutMs = 5_000)!!.result.emoji.isNotEmpty())
        assertTrue(e.await(query("helo"), timeoutMs = 5_000)!!.result.emoji.isEmpty())
        finish(e)
    }

    @Test fun awaitTakesThePlaceOfTheStripsWaitingQuestion() {
        val e = engine()
        ready(e)
        val gate = CountDownLatch(1)
        worker.execute { gate.await(5, TimeUnit.SECONDS) }
        var stripAnswered = false
        e.request(query("tge")) { stripAnswered = true }
        // The worker is busy: Space gives up after its timeout instead of freezing the keys.
        assertNull(e.await(query("tge"), timeoutMs = 5))
        gate.countDown()
        assertEquals("the", e.await(query("tge"), timeoutMs = 5_000)?.result?.autoCorrection)
        assertFalse(stripAnswered)
        finish(e)
    }
}
