package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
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

    /**
     * The engine's own worker raises its priority once, on its own thread, as it starts (on a device
     * [android.os.Process.THREAD_PRIORITY_FOREGROUND]); a priority the system refuses leaves it answering.
     */
    @Test fun theWorkerRaisesItsPriorityOnceOnItsOwnThread() {
        val calls = java.util.Collections.synchronizedList(ArrayList<String>())
        val e = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = MemoryStore(),
            deliver = direct,
            raisePriority = { calls.add(Thread.currentThread().name) },
        )
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        assertEquals("the", e.await(query("teh"), timeoutMs = 5_000)?.result?.autoCorrection)
        e.learn("hello", TypingContext.NONE)
        assertEquals("the", e.await(query("tge"), timeoutMs = 5_000)?.result?.autoCorrection)
        e.close()
        assertEquals(listOf("frog-suggestions"), calls)

        val refused = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = MemoryStore(),
            deliver = direct,
            raisePriority = { throw SecurityException("not allowed") },
        )
        assertEquals("the", refused.await(query("teh"), timeoutMs = 5_000)?.result?.autoCorrection)
        refused.close()
    }

    /**
     * Glide's words are asked for at every field start: once glide has them, a field start with the same
     * languages, layout and learned words queues nothing; a learn, another layout or glide not prepared
     * asks again.
     */
    @Test fun anUnchangedFieldStartQueuesNoGlideTask() {
        val e = engine()
        var handed = 0
        fun fieldStart(prepared: Boolean, layout: KeyLayout = KeyLayout.QWERTY) =
            e.glideWords(listOf("en"), layout, 3, unlessUnchanged = prepared) { _, _ -> handed++ }
        fun drain() = worker.submit {}.get(10, TimeUnit.SECONDS)
        assertTrue(fieldStart(prepared = false))
        drain()
        assertFalse(fieldStart(prepared = true))
        drain()
        assertEquals(1, handed)
        // A learned word in between: the learned words may have changed.
        e.learn("hello", TypingContext.START)
        assertTrue(fieldStart(prepared = true))
        assertFalse(fieldStart(prepared = true))
        // Drained between calls: a call a newer one follows before its task runs hands nothing (r22).
        drain()
        // Another layout, or glide not prepared (its index still building, or none for these languages).
        assertTrue(fieldStart(prepared = true, layout = KeyLayout.QWERTZ))
        drain()
        assertTrue(fieldStart(prepared = false, layout = KeyLayout.QWERTZ))
        drain()
        assertEquals(4, handed)
        // Without the flag (another caller) it always asks.
        assertTrue(e.glideWords(listOf("en"), KeyLayout.QWERTZ, 3) { _, _ -> handed++ })
        finish(e)
        assertEquals(5, handed)
    }

    /**
     * A predictor the field start's [SuggestionEngine.prepare] builds answers one throwaway question ("t" at a
     * sentence start) on the worker, and nothing the strip reads changes: the answer in hand still answers its
     * word and its prefixes, nothing is delivered, nothing is computed again. An unchanged prepare warms nothing.
     */
    @Test fun aPredictorPrepareBuildsIsWarmedWithoutAnAnswer() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var builds = 0
        var delivered = 0
        val e = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = MemoryStore(),
            deliver = Executor {
                delivered++
                it.run()
            },
            worker = worker,
            newPredictor = { lexicons, history, layout ->
                builds++
                val inner = WordPredictor(lexicons, history, layout)
                object : SuggestionEngine.Predictor by inner {
                    override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
                        asked.add("$typed ${context.sentenceStart}")
                        return inner.suggest(typed, context, allowAutoCorrect)
                    }
                }
            },
        )
        fun drain() = worker.submit {}.get(10, TimeUnit.SECONDS)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        drain()
        assertEquals(1, builds)
        assertEquals(listOf("t true"), asked)
        val h = query("h", TypingContext.START)
        val a = e.await(h, timeoutMs = 5_000)!!
        assertEquals(listOf("t true", "h true"), asked)
        // The next field: nothing rebuilt, nothing warmed.
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        drain()
        assertEquals(1, builds)
        assertEquals(2, asked.size)
        // Another language: rebuilt and warmed, and the strip's answer is still the one in hand.
        e.prepare(listOf("de", "en"), KeyLayout.QWERTY)
        drain()
        assertEquals(2, builds)
        assertEquals(listOf("t true", "h true", "t true"), asked)
        assertTrue(e.latest(h) === a)
        assertTrue(e.latestPrefixOf(query("hel", TypingContext.START)) === a)
        assertTrue(e.await(h, timeoutMs = 5_000) === a)
        assertEquals(3, asked.size)
        assertEquals(0, delivered)
        finish(e)
    }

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
        /** Scheduling slack on a busy test machine for a lookup that never waits. */
        const val SLACK_MS = 50L
    }

    /** Space after the answer for the word came: its decision is used without waiting. */
    @Test fun spaceUsesTheDecisionTheStripsAnswerCarries() {
        val e = slowEngine(predictorMs = 60)
        e.timeSpace = true
        ready(e)
        e.request(query("teh")) {}
        assertEquals("the", e.await(query("teh"), timeoutMs = 5_000)?.result?.autoCorrection)
        val started = System.nanoTime()
        assertEquals("the", e.spaceAnswer(query("teh"))?.result?.autoCorrection)
        assertTrue(millisSince(started) < SLACK_MS)
        assertEquals(1, e.spaceWaits.ready)
        assertEquals(0, e.spaceWaits.missed)
        finish(e)
    }

    /**
     * Space never waits, whatever the worker is doing: computing the word on a slow phone (a 300 ms
     * stand-in predictor) or busy with another question. The word is then committed as typed. A thousand
     * lookups take what one wait of a millisecond each would take a second for.
     */
    @Test fun spaceNeverWaits() {
        val e = slowEngine(predictorMs = 300)
        e.timeSpace = true
        ready(e)
        e.request(query("teh")) {}
        val started = System.nanoTime()
        repeat(1_000) {
            for (typed in listOf("teh", "tge", "hte")) assertNull(e.spaceAnswer(query(typed)))
        }
        assertTrue("took ${millisSince(started)} ms", millisSince(started) < 2 * SLACK_MS)
        assertEquals(3_000, e.spaceWaits.missed)
        assertEquals(0, e.spaceWaits.ready)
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
        assertNull(e.spaceAnswer(query("teh")))
        assertTrue(millisSince(started) < SLACK_MS)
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
            val committed = e.spaceAnswer(startQuery(typed))?.result?.autoCorrection ?: typed
            if (committed != want) wrong.add("$typed -> $committed")
            e.learn(committed, TypingContext.START)
        }
        println("eval speed, Space waits: ${e.spaceWaits.summary()}")
        assertTrue(wrong.joinToString(), wrong.isEmpty())
        assertEquals(DeviceEvalReplayTest.AUTOCORRECT.size, e.spaceWaits.ready)
        finish(e)
    }

    /**
     * Fast typing on a slow phone (a word takes the predictor 4 ms more): letters 20 ms apart, each asking
     * for its word as the key is handled ([SuggestionEngine.prefetch]) and the strip a frame (8 ms) later,
     * and Space 5 ms after the last letter. Space never waits; a correction not in hand is applied when it
     * comes ([SuggestionEngine.answerLate]), so all 40 are corrected. Prints the lookups.
     */
    @Test fun fastTypingNeverWaitsAndStillCorrectsEveryWord() = typeEval(letterMs = 20, spaceMs = 5, predictorMs = 4)

    /**
     * A burst, as capture.py's type_word sends its taps in one adb batch: letters 2 ms apart, Space right
     * after the last, on a phone busy elsewhere (20 ms per word). Space finds no answer in hand for the
     * whole word and commits it as typed; every correction then comes late and is applied: 40/40.
     */
    @Test fun aBurstOfTapsStillCorrectsEveryWord() = typeEval(letterMs = 2, spaceMs = 0, predictorMs = 20)

    private fun typeEval(letterMs: Long, spaceMs: Long, predictorMs: Long) {
        val e = phoneEngine(ms = predictorMs)
        ready(e)
        var corrected = 0
        var late = 0
        for ((typed, want) in DeviceEvalReplayTest.AUTOCORRECT) {
            for (n in 1..typed.length) {
                e.prefetch(startQuery(typed.substring(0, n)))
                if (n == typed.length) break
                val frame = minOf(8L, letterMs)
                Thread.sleep(frame)
                e.request(startQuery(typed.substring(0, n))) {}
                Thread.sleep(letterMs - frame)
            }
            Thread.sleep(spaceMs)
            var committed = e.spaceAnswer(startQuery(typed))?.result?.autoCorrection
            if (committed == null && e.spaceWaits.missed > late) {
                late++
                val came = CountDownLatch(1)
                e.answerLate(startQuery(typed)) {
                    committed = it.result.autoCorrection
                    came.countDown()
                }
                assertTrue(came.await(5, TimeUnit.SECONDS))
            }
            if ((committed ?: typed) == want) corrected++
            e.learn(committed ?: typed, TypingContext.START)
        }
        println("letters ${letterMs}ms apart, Space ${spaceMs}ms after, predictor ${predictorMs}ms: Space ${e.spaceWaits.summary()}, corrected $corrected/${DeviceEvalReplayTest.AUTOCORRECT.size}, $late late")
        assertEquals(DeviceEvalReplayTest.AUTOCORRECT.size, corrected)
        // Wall-clock times mean little on shared CI runners (noisy neighbours, throttled CPUs).
        if (System.getenv("CI") == null) assertTrue(e.spaceWaits.maxMicros < SLACK_MS * 1_000)
        finish(e)
    }

    /**
     * A correction Space did not wait for still comes, although the strip's next question (the predictions
     * after the space) took the place of the one the key left waiting, and before Space's word is learned.
     */
    @Test fun aCorrectionSpaceDidNotWaitForStillComes() {
        val e = slowEngine(predictorMs = 60)
        e.timeSpace = true
        ready(e)
        e.prefetch(query("teh"))
        assertNull(e.spaceAnswer(query("teh")))
        val came = CountDownLatch(1)
        var fix: String? = null
        e.answerLate(query("teh")) {
            fix = it.result.autoCorrection
            came.countDown()
        }
        e.request(query("", TypingContext("teh"))) {}
        e.learn("teh", TypingContext.NONE)
        assertTrue(came.await(5, TimeUnit.SECONDS))
        assertEquals("the", fix)
        finish(e)
    }

    /** The strip's question for the word a key already asked for joins it: computed once, answered to both. */
    @Test fun theStripJoinsTheQuestionItsKeyAsked() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val e = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = MemoryStore(),
            deliver = direct,
            worker = worker,
            newPredictor = { _, _, _ ->
                object : SuggestionEngine.Predictor by SlowPredictor(80) {
                    override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
                        calls.incrementAndGet()
                        return SlowPredictor(80).suggest(typed, context, allowAutoCorrect)
                    }
                }
            },
        )
        ready(e)
        calls.set(0) // the prepared predictor's warm-up
        e.prefetch(query("teh"))
        e.prefetch(query("teh"))
        Thread.sleep(30) // the worker is on it
        val came = CountDownLatch(1)
        var fix: String? = null
        e.request(query("teh")) {
            fix = it.result.autoCorrection
            came.countDown()
        }
        assertTrue(came.await(5, TimeUnit.SECONDS))
        assertEquals("the", fix)
        e.prefetch(query("teh")) // answered already: nothing to compute
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertEquals(1, calls.get())
        finish(e)
    }

    /**
     * While the strip waits for a first letter's words ([FirstLetterSwitch]) it may show an earlier
     * prefix's: the answer a key's [SuggestionEngine.prefetch] computed for "h" answers "hel" as a stale
     * prefix, and that prefetch tells the strip when it is in.
     */
    @Test fun latestPrefixOfReturnsThePrefetchAnswer() {
        val e = engine()
        ready(e)
        val came = CountDownLatch(1)
        var told: SuggestionEngine.Answer? = null
        e.prefetch(query("h", TypingContext("say"))) {
            told = it
            came.countDown()
        }
        assertTrue(came.await(5, TimeUnit.SECONDS))
        val h = e.latestPrefixOf(query("hel", TypingContext("say")))
        assertTrue(h != null && h === told)
        assertEquals("h", h!!.query.typed)
        // Its own word answers too; another word, an ended one or another context does not.
        assertTrue(e.latestPrefixOf(query("h", TypingContext("say"))) === h)
        assertNull(e.latestPrefixOf(query("j", TypingContext("say"))))
        assertNull(e.latestPrefixOf(query("h ", TypingContext("say"))))
        assertNull(e.latestPrefixOf(query("hel", TypingContext("tell"))))
        assertNull(e.latestPrefixOf(query("hel", TypingContext("say"), languages = listOf("de"))))
        // Only answers no history change made stale.
        e.learn("hello", TypingContext("say"))
        assertNull(e.latestPrefixOf(query("hel", TypingContext("say"))))
        finish(e)
    }

    @Test fun aFirstLettersAnswerBeforeItsContextWasReadIsTheSameWords() {
        val e = engine()
        ready(e)
        val h = e.await(query("h"), timeoutMs = 5_000)!!
        // Asked before the words before it were read (TypingContext.NONE): still that word's start.
        assertTrue(e.latestPrefixOf(query("hel", TypingContext("say"))) === h)
        assertTrue(SuggestionEngine.sameWord(h.query, query("he", TypingContext("say"))))
        assertFalse(SuggestionEngine.sameWord(query("h", TypingContext("say")), query("he", TypingContext.NONE)))
        finish(e)
    }

    @Test fun theCloserAnswerIsTheWordsOwnThenTheLongerPrefix() {
        val hel = query("hel")
        fun answer(q: SuggestionEngine.Query) = SuggestionEngine.Answer(q, WordPredictor.Result.EMPTY, emptyList(), 0)
        val h = answer(query("h"))
        val he = answer(query("he"))
        val own = answer(hel)
        val other = answer(query("x"))
        assertTrue(SuggestionEngine.closer(hel, h, he) === he)
        assertTrue(SuggestionEngine.closer(hel, he, h) === he)
        assertTrue(SuggestionEngine.closer(hel, he, own) === own)
        assertTrue(SuggestionEngine.closer(hel, own, h) === own)
        assertTrue(SuggestionEngine.closer(hel, other, h) === h)
        assertTrue(SuggestionEngine.closer(hel, null, null) == null)
        assertTrue(SuggestionEngine.closer(hel, other, null) == null)
    }

    /** The history is saved after the questions queued when it is due, not before them. */
    @Test fun aDueSaveWaitsForQueuedQuestions() {
        val order = ArrayList<String>()
        val store = object : SuggestionEngine.HistoryStore {
            override fun load() = UserHistory()
            override fun save(history: UserHistory) {
                synchronized(order) { order.add("save") }
            }
        }
        val e = SuggestionEngine(openLexicon = { Dictionaries.lexicon(it) }, store = store, deliver = direct, worker = worker)
        ready(e)
        val first = CountDownLatch(1)
        val hold = CountDownLatch(1)
        val held = CountDownLatch(1)
        worker.execute { first.await(5, TimeUnit.SECONDS) }
        repeat(20) { e.learn("word$it", TypingContext.NONE) } // the 20th change makes a save due
        worker.execute {
            held.countDown()
            hold.await(5, TimeUnit.SECONDS)
        }
        first.countDown()
        // The learns ran and queued the due save behind the held worker; a question comes after it.
        assertTrue(held.await(5, TimeUnit.SECONDS))
        e.request(query("teh")) { synchronized(order) { order.add("answer") } }
        hold.countDown()
        worker.submit {}.get(5, TimeUnit.SECONDS)
        worker.submit {}.get(5, TimeUnit.SECONDS)
        synchronized(order) { assertEquals(listOf("answer", "save"), order) }
        finish(e)
    }

    @Test fun waitStatsGiveTheDistribution() {
        val stats = WaitStats()
        assertEquals(0, stats.percentileMicros(0.5))
        for (micros in listOf(0L, 3L, 900L, 1_500L, 15_000L)) stats.record(micros * 1_000, ready = micros < 1_000)
        assertEquals(5, stats.count)
        assertEquals(3, stats.ready)
        assertEquals(2, stats.missed)
        assertEquals(15_000, stats.maxMicros)
        assertEquals(1_024, stats.percentileMicros(0.5))
        assertEquals(16_384, stats.percentileMicros(0.95))
        stats.lateApplied()
        stats.lateLost()
        stats.lateApplied()
        assertEquals(2, stats.late)
        assertEquals(1, stats.lost)
        assertEquals("n=5 hits=3 misses=2 late=2 lost=1 p50<1024us p95<16384us max=15000us", stats.summary())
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

    /**
     * Where the letters were tapped is part of the question: the worker prices the taps the question carries
     * (read when it was asked, not when the worker gets to it), an answer for other taps never answers it, and
     * a field closing on a word keeps it by the correction those taps would have made.
     */
    @Test fun tapsArePartOfTheQuestion() {
        val seen = ArrayList<TapOffsets?>()
        val stand = object : SuggestionEngine.Predictor {
            override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean) =
                suggest(typed, context, allowAutoCorrect, null)
            override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean, taps: TapOffsets?): WordPredictor.Result {
                synchronized(seen) { seen.add(taps) }
                return WordPredictor.Result(typed, listOf("on"), null, true, emptyList(), null)
            }
            override fun predict(context: TypingContext, limit: Int) = emptyList<String>()
            override fun noteCommitted(word: String) = Unit
        }
        val e = SuggestionEngine({ Dictionaries.lexicon(it) }, MemoryStore(), direct, worker, newPredictor = { _, _, _ -> stand })
        ready(e)
        val leanLeft = TapOffsets(floatArrayOf(0f, -0.3f), floatArrayOf(0f, 0f))
        val leanRight = TapOffsets(floatArrayOf(0f, 0.3f), floatArrayOf(0f, 0f))
        val asked = query("on").copy(taps = leanLeft)
        val answer = e.await(asked, timeoutMs = 5_000)!!
        assertTrue(seen.last() === leanLeft)
        assertTrue(e.latest(asked.copy(taps = TapOffsets(floatArrayOf(0f, -0.3f), floatArrayOf(0f, 0f)))) === answer)
        // "n" deleted and typed again with another lean: the old answer is not this word's.
        assertNull(e.latest(asked.copy(taps = leanRight)))
        assertNull(e.latest(asked.copy(taps = null)))
        e.keep("on", TypingContext.NONE, taps = leanRight)
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertTrue(seen.last() === leanRight)
        finish(e)
    }

    // The worker's lanes: a question goes ahead of housekeeping, never ahead of a change asked before it.

    /** Runs the engine's turns when the test says, on the test thread: the order the worker takes its tasks in. */
    private class ManualWorker : AbstractExecutorService() {
        private val tasks = ArrayDeque<Runnable>()
        private var shut = false
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }
        fun run(turns: Int) = repeat(turns) { tasks.removeFirst().run() }
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
        override fun shutdown() {
            shut = true
        }
        override fun shutdownNow(): MutableList<Runnable> = ArrayList(tasks).also { shutdown() }
        override fun isShutdown() = shut
        override fun isTerminated() = shut
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    /** [StripTrace] on a clock the test moves (a millisecond per line): the worker's lines, in the order they ran. */
    private class TraceClock : StripTrace.Env {
        var now = 1_000_000_000L
        val lines = ArrayList<String>()
        override fun nanos() = now.also { now += 1_000_000L }
        override fun threadCpuNanos() = 0L
        override fun threadPriority() = 0
        override fun loggable() = true
        override fun write(line: String) {
            lines.add(line)
        }
        override fun postFrame(callback: android.view.Choreographer.FrameCallback) = Unit

        private fun field(line: String, key: String) = line.split(' ').firstOrNull { it.startsWith("$key=") }?.substringAfter('=')

        /** The worker's tasks and questions as they ran: `task <name>` and `drain`. */
        fun ran(): List<String> = lines.mapNotNull {
            when (field(it, "ev")) {
                "task" -> "task ${field(it, "name")}"
                "drain" -> "drain"
                else -> null
            }
        }

        fun drain(): String = lines.single { field(it, "ev") == "drain" }

        fun value(line: String, key: String) = field(line, key)
    }

    /** Runs [test] with [StripTrace] on a [TraceClock], and off again after it. */
    private fun traced(test: (TraceClock) -> Unit) {
        val clock = TraceClock()
        StripTrace.env = clock
        StripTrace.startField()
        try {
            test(clock)
        } finally {
            StripTrace.stop()
            StripTrace.env = StripTrace.AndroidEnv
        }
    }

    /** An engine on [w] that writes what it computes, builds and saves to [order]. */
    private fun laneEngine(w: ManualWorker, order: MutableList<String>) = SuggestionEngine(
        openLexicon = { Dictionaries.lexicon(it) },
        store = object : SuggestionEngine.HistoryStore {
            override fun load() = UserHistory()
            override fun save(history: UserHistory) {
                order.add("save")
            }
        },
        deliver = direct,
        worker = w,
        newPredictor = { lexicons, history, layout ->
            order.add("build ${lexicons.size}")
            val inner = WordPredictor(lexicons, history, layout)
            object : SuggestionEngine.Predictor by inner {
                override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
                    order.add("ask $typed")
                    return inner.suggest(typed, context, allowAutoCorrect)
                }
            }
        },
    )

    /**
     * r21c: a first letter's words came 130 ms after its commit. A field start queues housekeeping (glide's
     * words, a save the scene before made due, a flush, the prepare of the languages loaded already); the
     * first letter's question asked after all of it runs first, and the housekeeping after it, in its order.
     */
    @Test fun aQuestionGoesAheadOfQueuedHousekeeping() = traced { clock ->
        val w = ManualWorker()
        val order = ArrayList<String>()
        val e = laneEngine(w, order)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        w.runAll()
        assertEquals(listOf("build 1", "ask t"), order)
        order.clear()
        // The scene before: its 20th learn makes a save due, queued behind it, not run yet.
        repeat(20) { e.learn("word$it", TypingContext.NONE) }
        w.run(20)
        // The field start, then its first letter.
        e.glideWords(listOf("en"), KeyLayout.QWERTY, 3) { _, _ -> order.add("glide") }
        e.flush()
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        clock.lines.clear()
        var answered: SuggestionEngine.Answer? = null
        e.request(query("h", TypingContext.START)) {
            order.add("answer")
            answered = it
        }
        w.runAll()
        assertEquals(listOf("ask h", "answer", "save", "glide"), order)
        assertEquals("h", answered?.query?.typed)
        assertEquals(listOf("drain", "task save", "task glideWords", "task flush", "task prepare"), clock.ran())
        // The question went ahead of the four.
        assertEquals("4", clock.value(clock.drain(), "idle"))
        val prepare = clock.lines.last { clock.value(it, "name") == "prepare" }
        assertEquals("idle", clock.value(prepare, "lane"))
        // Each task line carries when it was queued, started and ended, in uptime ms.
        val queued = clock.value(prepare, "queued")!!.toDouble()
        val started = clock.value(prepare, "start")!!.toDouble()
        val ended = clock.value(prepare, "end")!!.toDouble()
        assertTrue("$queued $started $ended", queued < started && started < ended)
        assertTrue(e.latest(query("h", TypingContext.START)) === answered)
    }

    /** A question asked after a learn waits for it and sees the learned word; the housekeeping still waits for both. */
    @Test fun aQuestionAfterALearnRunsAfterItAndSeesTheWord() = traced { clock ->
        val w = ManualWorker()
        val order = ArrayList<String>()
        val e = laneEngine(w, order)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        w.runAll()
        e.glideWords(listOf("en"), KeyLayout.QWERTY, 3) { _, _ -> order.add("glide") }
        e.flush()
        e.learn("Tillo", TypingContext.NONE, UserHistory.EXPLICIT)
        clock.lines.clear()
        var answered: SuggestionEngine.Answer? = null
        e.request(query("tillo")) { answered = it }
        w.runAll()
        assertEquals("Tillo", answered?.result?.autoCorrection)
        assertEquals(listOf("task learn", "drain", "task glideWords", "task flush"), clock.ran())
        val learn = clock.lines.first { clock.value(it, "name") == "learn" }
        assertEquals("order", clock.value(learn, "lane"))
    }

    /**
     * A prepare for another language keeps its place: the question asked after it is answered by the
     * predictor it built, and that question warms it, so the warm-up queued behind has nothing left to do.
     */
    @Test fun aQuestionAfterAChangedPrepareRunsAfterIt() = traced { clock ->
        val w = ManualWorker()
        val order = ArrayList<String>()
        val e = laneEngine(w, order)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        w.runAll()
        order.clear()
        // A field start in German and English, as the keyboard asks: the prepare, glide's words, then the first letter.
        e.prepare(listOf("de", "en"), KeyLayout.QWERTY)
        e.glideWords(listOf("de", "en"), KeyLayout.QWERTY, 3) { _, _ -> order.add("glide") }
        e.flush()
        clock.lines.clear()
        val hallo = query("hallo", languages = listOf("de", "en"))
        var answered: SuggestionEngine.Answer? = null
        e.request(hallo) { answered = it }
        w.runAll()
        assertTrue(answered!!.query == hallo)
        // Built by the prepare (two dictionaries), asked once by the question and never warmed.
        assertEquals(listOf("build 2", "ask hallo", "glide"), order)
        assertEquals(listOf("task prepare", "drain", "task glideWords", "task flush"), clock.ran())
    }

    /** With nothing asked, the warm-up of a predictor a prepare for another language built still runs, as housekeeping. */
    @Test fun aChangedPreparesWarmUpRunsWhenNoQuestionCame() = traced { clock ->
        val w = ManualWorker()
        val order = ArrayList<String>()
        val e = laneEngine(w, order)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        e.prepare(listOf("de", "en"), KeyLayout.QWERTY)
        w.runAll()
        // The first predictor was replaced before its warm-up ran: only the one in use is warmed.
        assertEquals(listOf("build 1", "build 2", "ask t"), order)
        assertEquals(listOf("task prepare", "task prepare", "task warm"), clock.ran())
        val warm = clock.lines.single { clock.value(it, "name") == "warm" }
        assertEquals("idle", clock.value(warm, "lane"))
    }

    /**
     * Two language switches before the worker got to the housekeeping: the stale glide task does nothing
     * (it would build its languages' predictor again over the newer prepare's), the newer one hands its
     * words, and each predictor is built once and the one in use warmed.
     */
    @Test fun aStaleGlideTaskDoesNotRebuildOverANewerPrepare() = traced {
        val w = ManualWorker()
        val order = ArrayList<String>()
        val e = laneEngine(w, order)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        w.runAll()
        order.clear()
        val glided = ArrayList<Set<String>>()
        e.prepare(listOf("de", "en"), KeyLayout.QWERTY)
        e.glideWords(listOf("de", "en"), KeyLayout.QWERTY, 3) { lexicons, _ -> glided.add(lexicons.keys) }
        e.prepare(listOf("fr", "en"), KeyLayout.QWERTY)
        e.glideWords(listOf("fr", "en"), KeyLayout.QWERTY, 3) { lexicons, _ -> glided.add(lexicons.keys) }
        w.runAll()
        assertEquals(listOf("build 2", "build 2", "ask t"), order)
        assertEquals(listOf(setOf("fr", "en")), glided)
        // The question asks the predictor the last prepare built: nothing is built again.
        order.clear()
        e.request(query("bonjour", languages = listOf("fr", "en"))) {}
        w.runAll()
        assertEquals(listOf("ask bonjour"), order)
    }

    /** A glide task that builds the predictor itself (no prepare before it) warms what it built, as housekeeping. */
    @Test fun aPredictorAGlideTaskBuildsIsWarmed() = traced { clock ->
        val w = ManualWorker()
        val order = ArrayList<String>()
        val e = laneEngine(w, order)
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        w.runAll()
        order.clear()
        e.glideWords(listOf("de", "en"), KeyLayout.QWERTY, 3) { _, _ -> order.add("glide") }
        w.runAll()
        assertEquals(listOf("build 2", "glide", "ask t"), order)
        assertEquals("warm", clock.ran().last().removePrefix("task "))
    }
}
