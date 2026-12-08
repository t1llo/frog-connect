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
 * The keyboard runs on the test thread ([Keyboard], FrogKeyboardService's typing path around the shipped
 * [SpaceCorrector], with the real engine, [BeforeCursorMirror], [LateCorrection] and [WordPredictor]), the engine's worker on its own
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
     * [SuggestionEngine.prefetch]), marks (onText, mark branch), Space (onSpace, finishWord,
     * computeAutoCorrection), an emoji pick (onPickEmojiSuggestion), Enter in a multi-line field (onEnter)
     * and Delete's undo of an autocorrection, on a [FakeEditor], with the shipped [SpaceCorrector] deciding
     * and correcting late through the same [SpaceCorrector.Host] calls as the service's. [sync] makes every
     * word wait for its answer, as a keyboard that blocks would: the reference text. [knowsText] false: the
     * mirror never learns the text before the cursor, only where the cursor is.
     */
    private class Keyboard(val sim: Sim, private val sync: Boolean = false, knowsText: Boolean = true) {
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
        private val rejected = HashSet<String>()
        /** Reads of the editor's text the corrector made. */
        var reads = 0

        private data class Correction(val typed: String, val corrected: String, val separator: String, val context: TypingContext)

        private val lateEditor = object : LateCorrection.Editor {
            override fun beginBatchEdit() = editor.beginBatchEdit()
            override fun endBatchEdit() = editor.endBatchEdit()
            override fun compose(text: CharSequence) = editor.setComposingText(text)
            override fun deleteSurroundingText(beforeLength: Int) = editor.deleteSurroundingText(beforeLength)
            override fun commitText(text: CharSequence) = editor.commitText(text)
        }

        /** As FrogKeyboardService's spaceHost. */
        private val host = object : SpaceCorrector.Host {
            override val mirror get() = this@Keyboard.mirror
            override val composing: CharSequence get() = this@Keyboard.composing
            override fun relearn(typed: String, fix: String, context: TypingContext) {
                unlearn(typed, context)
                learn(fix, context)
            }
            override fun editor() = lateEditor
            override fun textBeforeCursor(length: Int): CharSequence {
                reads++
                return editor.textBeforeCursor(length)
            }
            override fun corrected(late: LateCorrection, fix: String, undoable: Boolean) {
                if (undoable) correction = Correction(late.typed, fix, late.separator, late.context)
                lastCommittedWord = late.corrected(lastCommittedWord, fix)
                composingContext = late.corrected(composingContext, fix)
                // refreshStrip -> prefetchWord: the word being typed is asked for again in its new context.
                if (composing.isNotEmpty()) engine.prefetch(query(composing.toString()))
            }
        }

        val corrector = SpaceCorrector(engine, host)

        init {
            // onStartInputView in an empty field: the keyboard knows there is no text before the cursor.
            mirror.restart(0, 0)
            // [knowsText] false: the field's text was never read, so the corrector reads the editor's.
            if (knowsText) mirror.remember("", 64, 0)
            engine.prepare(listOf("en"), KeyLayout.QWERTY)
            sim.advanceTo(0)
        }

        val text: String get() = editor.text.toString()

        /**
         * Types [keys] (letters, marks and spaces): a letter [gapMs] after the key before it, a space or a mark
         * [spaceMs] after the key before it, and the next word's first letter [afterSpaceMs] after a space.
         */
        fun type(keys: String, gapMs: Long, spaceMs: Long = gapMs, afterSpaceMs: Long = gapMs) {
            var at = sim.time
            var prev = if (at == 0L) 'x' else ' '
            for (c in keys) {
                at += when {
                    c == ' ' || !TextRules.isWordChar(c) -> spaceMs
                    prev == ' ' -> afterSpaceMs
                    else -> gapMs
                }
                sim.advanceTo(at)
                reports()
                when {
                    c == ' ' -> space()
                    TextRules.isWordChar(c) -> letter(c)
                    else -> mark(c.toString())
                }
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
                val before = mirror.known() ?: editor.textBeforeCursor(64)
                lastCommittedWord = TextRules.typingContext("$before ")
                editor.commitText(" ")
                mirror.committed(" ")
                corrector.followedBy(" ")
            }
            editor.endBatchEdit()
        }

        /** onText, a mark: ends the word being typed (corrected on its known context), then the mark. */
        fun mark(text: String) {
            correction = null
            if (composing.isEmpty()) mirror.notComposing()
            editor.beginBatchEdit()
            if (composing.isNotEmpty()) finishWord("")
            editor.commitText(text)
            mirror.committed(text)
            corrector.followedBy(text)
            editor.endBatchEdit()
            lastCommittedWord = null
        }

        /** onPickEmojiSuggestion: the word being typed ends as at Space, then the emoji. */
        fun pickEmoji(emoji: String) {
            sim.advanceTo(sim.time + 5)
            reports()
            editor.beginBatchEdit()
            if (composing.isNotEmpty()) finishWord(" ")
            editor.commitText(emoji)
            mirror.committed(emoji)
            corrector.followedBy(emoji)
            editor.endBatchEdit()
            lastCommittedWord = null
            correction = null
        }

        /**
         * onEnter in a multi-line field: the word waits for its correction, at most [waitMs]; then the line
         * break, after which the mirror knows nothing.
         */
        fun enter(waitMs: Long) {
            sim.advanceTo(sim.time + 5)
            reports()
            correction = null
            lastCommittedWord = null
            if (composing.isNotEmpty()) finishWord("", waitMs)
            editor.commitText("\n")
            mirror.clear()
        }

        private fun finishWord(separator: String, waitMs: Long = 0L) {
            val typed = composing.toString()
            composing.clear()
            val fix = computeAutoCorrection(typed, waitMs)
            val final = fix ?: typed
            editor.commitText(final + separator)
            mirror.committed(final + separator)
            val context = composingContext ?: TypingContext.NONE
            lastCommittedWord = if (separator == " ") context.then(final) else null
            if (fix != null) correction = Correction(typed, fix, separator, context)
            corrector.committed(typed, separator, context)
            learn(final, context)
        }

        private fun computeAutoCorrection(typed: String, waitMs: Long): String? {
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
            val answer = corrector.decide(query, waitMs)
            // Space gives the worker nothing to do, so nothing it could wait for.
            if (waitMs == 0L) assertEquals(asked, sim.submitted.get())
            return answer?.result?.autoCorrection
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

    /**
     * Marks, spaces after them and an emoji pick typed right after a word whose correction is still coming:
     * the correction keeps them after the word, and the text ends as the waiting keyboard's ("the.", "the 🍕").
     */
    @Test fun marksAndEmojiAfterALateWordKeepTheirPlace() {
        val script: (Keyboard) -> Unit = { k ->
            k.type("hello teh. helo, wrold", gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
            k.pickEmoji("\uD83C\uDF55")
            k.type(" ok teh", gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
            k.pickEmoji("\uD83C\uDF55")
            k.idle(1_000)
        }
        val waited = Keyboard(sim(50), sync = true)
        script(waited)
        assertTrue(waited.text, waited.text.startsWith("hello the. hello, world"))
        for (workMs in listOf(0L, 20L, 50L)) {
            val k = Keyboard(sim(workMs))
            script(k)
            val stats = k.engine.spaceWaits
            assertEquals("predictor $workMs ms", waited.text, k.text)
            assertEquals("predictor $workMs ms", 0, stats.lost)
            if (workMs >= 20L) assertTrue("predictor $workMs ms: ${stats.summary()}", stats.late >= 3)
        }
    }

    /** A mark after the late word, then a letter: Delete does not undo it, as after "the." at once. */
    @Test fun noUndoForALateWordWithAMarkAfterIt() {
        val k = Keyboard(sim(50))
        k.type("teh.", gapMs = 80, spaceMs = 5)
        k.idle(200)
        assertEquals("the.", k.text)
        assertFalse(k.deleteUndo())
    }

    /** The mirror never knew the text: the corrector reads the editor's, and the text still ends the same. */
    @Test fun readsTheEditorWhenTheMirrorDoesNotKnow() {
        val waited = Keyboard(sim(50), sync = true, knowsText = false)
        waited.type(sentence, gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
        waited.idle(1_000)
        val k = Keyboard(sim(50), knowsText = false)
        k.type(sentence, gapMs = 80, spaceMs = 5, afterSpaceMs = 1)
        k.idle(1_000)
        assertEquals(waited.text, k.text)
        assertTrue(k.engine.spaceWaits.late >= 1)
        assertTrue(k.reads >= 1)
    }

    /**
     * Enter alone waits for a correction not in hand, at most its frame ([SpaceCorrector.decide] with a
     * wait); Space takes what is in hand and leaves the rest to the late answer.
     */
    @Test fun enterWaitsSpaceDoesNot() {
        val k = Keyboard(sim(0))
        val q = SuggestionEngine.Query("teh", TypingContext.START, listOf("en"), KeyLayout.QWERTY, autoCorrect = true)
        assertNull(k.corrector.decide(q))
        assertEquals("the", k.corrector.decide(q, waitMs = 2_000)?.result?.autoCorrection)
        // The question Space missed is the one its late answer is for; Enter's answer leaves none behind.
        assertEquals(1, k.engine.spaceWaits.missed)
    }

    /** A late answer for a word of the last field is dropped: the new field gets nothing applied. */
    @Test fun aNewFieldDropsTheWait() {
        val k = Keyboard(sim(50))
        k.type("teh ", gapMs = 80, spaceMs = 5)
        assertEquals("teh ", k.text)
        k.corrector.clear()
        k.idle(200)
        assertEquals("teh ", k.text)
        assertEquals(1, k.engine.spaceWaits.lost)
    }
}
