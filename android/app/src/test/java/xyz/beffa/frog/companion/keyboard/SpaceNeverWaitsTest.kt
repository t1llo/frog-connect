package xyz.beffa.frog.companion.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Space never waits for the suggestion worker ([SuggestionEngine.spaceAnswer]): it commits the correction
 * already in hand, or the word as typed at once, and a correction that comes later is applied in place
 * ([LateCorrection]), also while the next word is being typed. Typed fast on a phone whose predictor takes 0,
 * 5, 20 or 50 ms per word, the text ends exactly as if every Space had waited.
 *
 * The keyboard runs on the test thread ([Keyboard], FrogKeyboardService's Space path call for call, with the
 * real engine, [BeforeCursorMirror], [LateCorrection] and [WordPredictor]), the engine's worker on its own
 * thread, both on one virtual clock ([Sim]): the worker's words take virtual time, and its answers reach
 * the keyboard in order at the virtual time they were sent, as on the main looper.
 */
class SpaceNeverWaitsTest {
    /**
     * Virtual time for the keyboard (the test thread) and the suggestion worker: a word takes the predictor
     * [workMs], and the worker gets no further in virtual time than the test lets it ([advanceTo]).
     */
    private class Sim(private val workMs: Long) {
        private val lock = Object()
        private var now = 0L
        /** The virtual time the worker waits for in [work]; -1 while it does not wait. */
        private var wakeAt = -1L
        private val unfinished = AtomicInteger()
        /** Every task the engine gave its worker, to show Space gives it none. */
        val submitted = AtomicInteger()
        private val main = ArrayDeque<Runnable>()
        private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "sim-suggestions").apply { isDaemon = true } }

        val time: Long get() = synchronized(lock) { now }

        val worker: ExecutorService = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                submitted.incrementAndGet()
                unfinished.incrementAndGet()
                thread.execute {
                    try {
                        command.run()
                    } finally {
                        unfinished.decrementAndGet()
                        synchronized(lock) { lock.notifyAll() }
                    }
                }
            }
            override fun shutdown() = thread.shutdown()
            override fun shutdownNow(): MutableList<Runnable> = thread.shutdownNow()
            override fun isShutdown() = thread.isShutdown
            override fun isTerminated() = thread.isTerminated
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = thread.awaitTermination(timeout, unit)
        }

        /** The main thread's queue: answers run on the keyboard's thread, in order. */
        val deliver = Executor { r ->
            synchronized(lock) {
                main.addLast(r)
                lock.notifyAll()
            }
        }

        /** One word's work on the worker: [workMs] of virtual time. */
        fun work() {
            if (workMs == 0L) return
            synchronized(lock) {
                val until = now + workMs
                wakeAt = until
                lock.notifyAll()
                try {
                    while (now < until) lock.wait()
                } catch (e: InterruptedException) {
                    // The test is over ([close]).
                    Thread.currentThread().interrupt()
                }
                wakeAt = -1
            }
        }

        /** Runs the worker and the keyboard's queue up to virtual time [t], in time order. */
        fun advanceTo(t: Long) {
            while (true) {
                val answer = synchronized(lock) {
                    quiet()
                    main.removeFirstOrNull()
                }
                if (answer != null) {
                    answer.run()
                    continue
                }
                val step = synchronized(lock) {
                    if (wakeAt in 0..t) {
                        now = wakeAt
                        lock.notifyAll()
                        true
                    } else {
                        if (t > now) now = t
                        false
                    }
                }
                if (!step) return
            }
        }

        /** Waits (in real time) until the worker is idle or waits for a later virtual time. */
        private fun quiet() {
            val giveUp = System.nanoTime() + 30_000_000_000L
            while (!(unfinished.get() == 0 || wakeAt > now)) {
                check(System.nanoTime() < giveUp) { "the worker never settled" }
                lock.wait(1)
            }
        }

        fun close() {
            thread.shutdownNow()
        }
    }

    /** A [WordPredictor] that takes [Sim]'s virtual time per word. */
    private class Timed(private val inner: SuggestionEngine.Predictor, private val sim: Sim) : SuggestionEngine.Predictor {
        override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
            sim.work()
            return inner.suggest(typed, context, allowAutoCorrect)
        }
        override fun predict(context: TypingContext, limit: Int): List<String> {
            sim.work()
            return inner.predict(context, limit)
        }
        override fun noteCommitted(word: String) = inner.noteCommitted(word)
    }

    /** The person's history, kept where the test can read it once the worker is quiet. */
    private class Store : SuggestionEngine.HistoryStore {
        val history = UserHistory()
        override fun load() = history
        override fun save(history: UserHistory) = Unit
    }

    /**
     * FrogKeyboardService's typing path for this test, call for call: letters (onText, word branch, and its
     * [SuggestionEngine.prefetch]), Space (onSpace, finishWord, computeAutoCorrection, awaitLateCorrection,
     * applyLateCorrection) and Delete's undo of an autocorrection, on a [FakeEditor]. [sync] makes every
     * Space wait for its answer, as a keyboard that blocks would: the reference text.
     */
    private class Keyboard(val sim: Sim, private val sync: Boolean = false) {
        val editor = FakeEditor()
        val mirror = BeforeCursorMirror { sim.time }
        val store = Store()
        val engine = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = store,
            deliver = sim.deliver,
            worker = sim.worker,
            newPredictor = { lexicons, history, layout -> Timed(WordPredictor(lexicons, history, layout), sim) },
        )
        /** What the keyboard asked the history to do, in order. */
        val learning = ArrayList<String>()
        private val composing = StringBuilder()
        private var composingContext: TypingContext? = null
        private var lastCommittedWord: TypingContext? = null
        private var correction: Correction? = null
        private var spaceMissed: SuggestionEngine.Query? = null
        private var lateCorrection: LateCorrection? = null
        private val rejected = HashSet<String>()

        private data class Correction(val typed: String, val corrected: String, val separator: String, val context: TypingContext)

        private val lateEditor = object : LateCorrection.Editor {
            override fun beginBatchEdit() = editor.beginBatchEdit()
            override fun endBatchEdit() = editor.endBatchEdit()
            override fun compose(text: CharSequence) = editor.setComposingText(text)
            override fun deleteSurroundingText(beforeLength: Int) = editor.deleteSurroundingText(beforeLength)
            override fun commitText(text: CharSequence) = editor.commitText(text)
        }

        init {
            // onStartInputView in an empty field: the keyboard knows there is no text before the cursor.
            mirror.restart(0, 0)
            mirror.remember("", 64, 0)
            engine.prepare(listOf("en"), KeyLayout.QWERTY)
            sim.advanceTo(0)
        }

        val text: String get() = editor.text.toString()

        /**
         * Types [keys] (letters and spaces): a letter [gapMs] after the key before it, a space [spaceMs] after
         * the word's last letter, and the next word's first letter [afterSpaceMs] after the space.
         */
        fun type(keys: String, gapMs: Long, spaceMs: Long = gapMs, afterSpaceMs: Long = gapMs) {
            var at = sim.time
            var prev = if (at == 0L) 'x' else ' '
            for (c in keys) {
                at += when {
                    c == ' ' -> spaceMs
                    prev == ' ' -> afterSpaceMs
                    else -> gapMs
                }
                sim.advanceTo(at)
                reports()
                if (c == ' ') space() else letter(c)
                prev = c
            }
        }

        /** The person stops for [ms]: late answers come, and the editor reports each edit as it is made. */
        fun idle(ms: Long) {
            val until = sim.time + ms
            while (sim.time < until) {
                sim.advanceTo(minOf(until, sim.time + 10))
                reports()
            }
        }

        private fun query(typed: String) = SuggestionEngine.Query(
            typed,
            composingContext ?: TypingContext.NONE,
            listOf("en"),
            KeyLayout.QWERTY,
            autoCorrect = typed.isNotEmpty() && UserHistory.keyOf(typed) !in rejected,
        )

        /** The editor's selection reports of the keyboard's own edits: none is anyone else's. */
        private fun reports() {
            while (editor.reports.isNotEmpty()) {
                val r = editor.reports.removeFirst()
                assertNotEquals(SelectionReport.FOREIGN, mirror.onSelection(r[2], r[3], r[4], r[5]))
            }
        }

        private fun letter(c: Char) {
            correction = null
            if (composing.isEmpty()) {
                mirror.notComposing()
                val head = if (lastCommittedWord == null) mirror.known() else null
                composingContext = lastCommittedWord ?: head?.let(TextRules::typingContext)
            }
            lastCommittedWord = null
            composing.append(c)
            editor.setComposingText(composing)
            mirror.composing(composing.length)
            // refreshStrip -> prefetchWord
            engine.prefetch(query(composing.toString()))
        }

        private fun space() {
            correction = null
            editor.beginBatchEdit()
            if (composing.isNotEmpty()) {
                finishWord(" ")
            } else {
                mirror.notComposing()
                val before = mirror.known()!!
                lastCommittedWord = TextRules.typingContext("$before ")
                editor.commitText(" ")
                mirror.committed(" ")
            }
            editor.endBatchEdit()
        }

        private fun finishWord(separator: String) {
            val typed = composing.toString()
            composing.clear()
            val fix = computeAutoCorrection(typed)
            val final = fix ?: typed
            editor.commitText(final + separator)
            mirror.committed(final + separator)
            val context = composingContext ?: TypingContext.NONE
            lastCommittedWord = context.then(final)
            if (fix != null) correction = Correction(typed, fix, separator, context)
            val missed = spaceMissed
            spaceMissed = null
            if (missed != null) awaitLateCorrection(missed, typed, separator, context)
            learn(final, context)
        }

        private fun computeAutoCorrection(typed: String): String? {
            val query = query(typed).takeIf { it.autoCorrect } ?: return null
            if (sync) {
                // The reference: a keyboard that blocks at Space until the worker has the word, time passing.
                while (true) {
                    engine.latest(query)?.let { return it.result.autoCorrection }
                    engine.prefetch(query)
                    sim.advanceTo(sim.time + 1)
                }
            }
            val asked = sim.submitted.get()
            val answer = engine.spaceAnswer(query)
            // Space gives the worker nothing to do, so nothing it could wait for.
            assertEquals(asked, sim.submitted.get())
            if (answer == null) spaceMissed = query
            return answer?.result?.autoCorrection
        }

        private fun awaitLateCorrection(query: SuggestionEngine.Query, typed: String, separator: String, context: TypingContext) {
            if (!mirror.tracking) return
            val late = LateCorrection(typed, separator, context, mirror.expectedStart)
            lateCorrection = late
            engine.answerLate(query) { answer ->
                val fix = answer.result.autoCorrection
                if (lateCorrection === late) {
                    lateCorrection = null
                    applyLateCorrection(late, fix)
                } else if (fix != null && fix != typed) {
                    engine.spaceWaits.lateLost()
                }
            }
        }

        private fun applyLateCorrection(late: LateCorrection, fix: String?) {
            val word = composing
            val replacement = late.replacement(fix, word, mirror.expectedStart, mirror.expectedEnd) {
                if (word.isEmpty()) mirror.at(late.at, late.at) else mirror.known()
            }
            if (replacement == null || fix == null) {
                if (fix != null && fix != late.typed) engine.spaceWaits.lateLost()
                return
            }
            late.apply(replacement, word, lateEditor, mirror)
            if (word.isEmpty()) correction = Correction(late.typed, fix, late.separator, late.context)
            lastCommittedWord = late.corrected(lastCommittedWord, fix)
            composingContext = late.corrected(composingContext, fix)
            unlearn(late.typed, late.context)
            learn(fix, late.context)
            engine.spaceWaits.lateApplied()
            // refreshStrip -> prefetchWord: the word being typed is asked for again in its new context.
            if (composing.isNotEmpty()) engine.prefetch(query(composing.toString()))
        }

        /** onDelete(0), its first branch: undoes the autocorrection right before the cursor. */
        fun deleteUndo(): Boolean {
            sim.advanceTo(sim.time + 1)
            reports()
            val undo = correction ?: return false
            correction = null
            val expected = undo.corrected + undo.separator
            val mirrored = mirror.at(mirror.expectedStart, mirror.expectedEnd) ?: return false
            if (!mirrored.endsWith(expected)) return false
            editor.beginBatchEdit()
            editor.deleteSurroundingText(expected.length)
            editor.commitText(undo.typed + undo.separator)
            editor.endBatchEdit()
            mirror.replaced(expected, undo.typed + undo.separator)
            rejected.add(UserHistory.keyOf(undo.typed))
            unlearn(undo.corrected, undo.context)
            learning += "keep:${undo.typed}"
            engine.keep(undo.typed, undo.context, undone = undo.corrected)
            return true
        }

        private fun learn(word: String, context: TypingContext) {
            learning += "learn:$word"
            engine.learn(word, context)
        }

        private fun unlearn(word: String, context: TypingContext) {
            learning += "unlearn:$word"
            engine.unlearn(word, context)
        }

        /** Waits for the worker's history changes; the history is then safe to read on this thread. */
        fun settled(): UserHistory {
            idle(1_000)
            return store.history
        }
    }

    private val sims = ArrayList<Sim>()

    private fun sim(workMs: Long) = Sim(workMs).also { sims += it }

    @After fun closeSims() {
        sims.forEach(Sim::close)
    }

    private val sentence = "hello how are you teh helo world "

    /** The text a keyboard that waits at every Space ends with. */
    private val reference: String by lazy {
        val k = Keyboard(sim(50), sync = true)
        k.type(sentence, gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
        k.idle(1_000)
        k.text
    }

    @Test fun theReferenceCorrectsBothTypos() {
        assertEquals("hello how are you the hello world ", reference)
    }

    /**
     * Fast typing (a letter every 80 ms, about 150 words a minute; Space rolled in 5 ms after a word's last
     * letter and the next word's first letter 1 ms after Space) on predictors of 0, 5, 20 and 50 ms per word:
     * Space never waits, and every text ends as the waiting keyboard's. From 20 ms a word, the worker is
     * still on the last letter's word at Space: both typos are committed as typed and corrected a few ms
     * later, while the next word is already being typed.
     */
    @Test fun everyTextEndsAsIfSpaceHadWaited() {
        for (workMs in listOf(0L, 5L, 20L, 50L)) {
            val k = Keyboard(sim(workMs))
            k.type(sentence, gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
            k.idle(1_000)
            val stats = k.engine.spaceWaits
            println("predictor $workMs ms: Space ${stats.summary()}")
            assertEquals("predictor $workMs ms", reference, k.text)
            assertEquals(7, stats.count)
            assertEquals(0, stats.lost)
            if (workMs <= 5L) assertEquals(0, stats.missed)
            if (workMs >= 20L) {
                assertEquals(7, stats.missed)
                assertEquals(2, stats.late)
            }
        }
    }

    /** A steady 30 ms a key, past any person, on a 20 ms predictor: the text still ends as the waiting keyboard's. */
    @Test fun aBurstStillEndsAsIfSpaceHadWaited() {
        val k = Keyboard(sim(20))
        k.type(sentence, gapMs = 30)
        k.idle(1_000)
        println("burst, predictor 20 ms: Space ${k.engine.spaceWaits.summary()}")
        assertEquals(reference, k.text)
    }

    /** Each late correction is learned once, as at Space: the typed word unlearned, the fix learned. */
    @Test fun aLateCorrectionIsLearnedOnceLikeOneAtSpace() {
        val late = Keyboard(sim(50))
        late.type("you teh w", gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
        late.type("orld ", gapMs = 80)
        late.idle(1_000)
        assertEquals("you the world ", late.text)
        assertEquals(listOf("learn:you", "learn:teh", "unlearn:teh", "learn:the", "learn:world"), late.learning)

        val waited = Keyboard(sim(0))
        waited.type("you teh world ", gapMs = 80)
        assertEquals(listOf("learn:you", "learn:the", "learn:world"), waited.learning)

        // Both histories end the same: "the" once, before "world"; "teh" not at all.
        for (history in listOf(late.settled(), waited.settled())) {
            assertEquals(1, history.count("the"))
            assertEquals(0, history.count("teh"))
            assertEquals(1, history.pairCount("the", "world"))
            assertEquals(0, history.pairCount("teh", "world"))
        }
    }

    /** Delete right after a late correction undoes it as after one at Space: "teh " back, kept, once. */
    @Test fun deleteUndoesALateCorrectionOnce() {
        val late = Keyboard(sim(50))
        late.type("teh ", gapMs = 80, spaceMs = 5)
        assertEquals("teh ", late.text)
        late.idle(200)
        assertEquals("the ", late.text)
        assertTrue(late.deleteUndo())
        assertEquals("teh ", late.text)
        assertFalse(late.deleteUndo())
        assertEquals(listOf("learn:teh", "unlearn:teh", "learn:the", "unlearn:the", "keep:teh"), late.learning)

        val waited = Keyboard(sim(0))
        waited.type("teh ", gapMs = 80)
        assertEquals("the ", waited.text)
        assertTrue(waited.deleteUndo())
        assertEquals("teh ", waited.text)
        assertEquals(listOf("learn:the", "unlearn:the", "keep:teh"), waited.learning)

        for (history in listOf(late.settled(), waited.settled())) {
            assertEquals(1, history.count("teh"))
            assertEquals(0, history.count("the"))
            assertTrue(history.isKept("teh"))
        }
    }

    /** A letter typed after the late correction came ends its undo, as a letter after Space does. */
    @Test fun noUndoOnceTheNextWordIsUnderWay() {
        val k = Keyboard(sim(50))
        k.type("teh w", gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
        k.idle(200)
        assertEquals("the w", k.text)
        assertFalse(k.deleteUndo())
    }

    /**
     * The person moved on before the correction came (a whole word and its space typed after it): the word
     * stays as typed, and the stats say so.
     */
    @Test fun aWordFinishedBeforeTheCorrectionCameStaysAsTyped() {
        val k = Keyboard(sim(200))
        k.type("teh a ", gapMs = 30, spaceMs = 5, afterSpaceMs = 1)
        k.idle(2_000)
        assertEquals("teh a ", k.text)
        assertEquals(1, k.engine.spaceWaits.lost)
    }

    /** Space's lookup takes the answer in hand or none: it never blocks, however long the worker takes. */
    @Test fun spaceReturnsAtOnceWhileTheWorkerIsBusy() {
        val s = sim(60_000)
        val engine = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = Store(),
            deliver = s.deliver,
            worker = s.worker,
            newPredictor = { lexicons, history, layout -> Timed(WordPredictor(lexicons, history, layout), s) },
        )
        engine.prepare(listOf("en"), KeyLayout.QWERTY)
        s.advanceTo(0)
        val q = SuggestionEngine.Query("teh", TypingContext.START, listOf("en"), KeyLayout.QWERTY, autoCorrect = true)
        // The worker is now on this word for a virtual minute it never gets.
        engine.prefetch(q)
        val started = System.nanoTime()
        repeat(1_000) { assertNull(engine.spaceAnswer(q)) }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("1000 lookups took $ms ms", ms < 100)
        assertEquals(1_000, engine.spaceWaits.missed)
    }
}
