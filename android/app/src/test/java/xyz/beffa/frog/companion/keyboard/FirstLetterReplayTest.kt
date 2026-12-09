package xyz.beffa.frog.companion.keyboard

import android.view.Choreographer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.PriorityQueue
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * rec_typing's first word replayed on the JVM: "hello" typed over the clip chip, h, e, l, l, o at 0, 30,
 * 60, 90 and 120 ms (the capture's `input tap` burst, letters 25-35 ms apart), with the strip's
 * first-letter steps ([FirstLetterHold], [FirstLetterSwitch]) and the shipped [SuggestionEngine] on one
 * virtual clock with 16.7 ms frames. The keyboard's side ([Keyboard]) is FrogKeyboardService's strip path
 * call for call: a key's noteFirstLetter, prefetchWord and frame request, the frame's rebuildStrip, the
 * answers' onWordsAnswer / onStripAnswer, the switch at the floor and the 150 ms cap. The engine's worker
 * runs on its own thread, held at the virtual time its work ends ([Sim]), so a question's place in the
 * queue, newest-wins and a strip question joining the one being computed are the engine's own.
 *
 * r16's device numbers (first key frame to first words): Frog 95-139 ms, median about 117, Gboard 41-176,
 * median about 92; on the device the first answer came about 90 ms or more after the letter. Here a worker
 * that answers in 5 ms shows words at the first frame after [FirstLetterSwitch.MIN_MS]; a worker busy with
 * another task for 100 ms shows the newest prefix's words at the first frame after that task and the
 * question ([theFirstWordsWaitForATaskTheWorkerIsBusyWith]).
 */
class FirstLetterReplayTest {
    /**
     * Virtual time in µs for the keyboard's main thread (the test thread: keys, frames, posted runnables and
     * the answers [SuggestionEngine] hands to [deliver]) and the suggestion worker (its own thread, held in
     * [work] until the clock reaches the end of its work). Tasks given to the worker start between main
     * thread events only, so each event finds the worker as it stood at that virtual time.
     */
    private class Sim(start: Long) {
        private val lock = Object()
        private var now = start
        /** When the worker's current work ends while it waits for it in [work]; [IDLE] otherwise (the clock releases it). */
        private var wakeAt = IDLE
        /** Tasks handed to the worker thread and not finished. */
        private var running = 0
        /** Tasks given to the worker, not yet handed to its thread. */
        private val waiting = ArrayList<Runnable>()
        private val events = PriorityQueue<Event>()
        private var seq = 0L
        private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "replay-worker").apply { isDaemon = true } }

        /** The virtual times the worker was given each task. */
        val queuedAt = ArrayList<Long>()

        private class Event(val at: Long, val seq: Long, val action: () -> Unit) : Comparable<Event> {
            override fun compareTo(other: Event): Int = compareValuesBy(this, other, { it.at }, { it.seq })
        }

        val time: Long get() = synchronized(lock) { now }

        val worker: ExecutorService = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                synchronized(lock) {
                    waiting.add(command)
                    queuedAt.add(now)
                }
            }
            override fun shutdown() = thread.shutdown()
            override fun shutdownNow(): MutableList<Runnable> = thread.shutdownNow()
            override fun isShutdown() = thread.isShutdown
            override fun isTerminated() = thread.isTerminated
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = thread.awaitTermination(timeout, unit)
        }

        /** The main looper: an answer runs at the virtual time it was sent. */
        val deliver = Executor { r -> at(time) { r.run() } }

        /** Runs [action] on the main thread at [us] (after what was posted for the same time before it). */
        fun at(us: Long, action: () -> Unit) {
            synchronized(lock) { events.add(Event(us, seq++, action)) }
        }

        /** [us] of work on the worker thread: it goes on once the clock is there. */
        fun work(us: Long) {
            if (us <= 0) return
            synchronized(lock) {
                val until = now + us
                wakeAt = until
                lock.notifyAll()
                try {
                    while (now < until) lock.wait()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    wakeAt = IDLE
                }
            }
        }

        /** Runs the main thread's events and the worker in time order up to [end]; at equal times the main thread first. */
        fun runUntil(end: Long) {
            while (true) {
                settle()
                val next: Event?
                val wake: Long
                synchronized(lock) {
                    next = events.peek()
                    wake = wakeAt
                }
                val main = next?.at ?: Long.MAX_VALUE
                val work = if (wake != IDLE) wake else Long.MAX_VALUE
                if (minOf(main, work) > end) {
                    synchronized(lock) { if (end > now) now = end }
                    return
                }
                if (main <= work) {
                    synchronized(lock) {
                        events.poll()
                        if (main > now) now = main
                    }
                    next!!.action()
                } else {
                    synchronized(lock) {
                        now = wake
                        wakeAt = IDLE
                        lock.notifyAll()
                    }
                }
            }
        }

        /** Hands the waiting tasks to the worker thread and waits (in real time) until it is idle or in [work]. */
        private fun settle() {
            while (true) {
                val handed = synchronized(lock) {
                    val tasks = ArrayList(waiting)
                    waiting.clear()
                    running += tasks.size
                    tasks
                }
                for (task in handed) {
                    thread.execute {
                        try {
                            task.run()
                        } finally {
                            synchronized(lock) {
                                running--
                                lock.notifyAll()
                            }
                        }
                    }
                }
                synchronized(lock) {
                    val giveUp = System.nanoTime() + 30_000_000_000L
                    while (running != 0 && wakeAt == IDLE) {
                        check(System.nanoTime() < giveUp) { "the worker never settled" }
                        lock.wait(1)
                    }
                    if (waiting.isEmpty()) return
                }
            }
        }

        fun close() {
            thread.shutdownNow()
        }

        private companion object {
            /** [wakeAt] while the worker does not wait: virtual times go below 0 (the field opens before the first key). */
            const val IDLE = Long.MIN_VALUE
        }
    }

    /** A predictor whose words for each prefix of "hello" take [us] of the worker's virtual time. */
    private class Words(private val sim: Sim, private val us: Long) : SuggestionEngine.Predictor {
        override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
            sim.work(us)
            val correction = if (allowAutoCorrect) CORRECTIONS[typed] else null
            return WordPredictor.Result(typed, WORDS[typed].orEmpty(), correction, typed in VALID, if (correction == null) EMOJI[typed].orEmpty() else emptyList())
        }
        override fun predict(context: TypingContext, limit: Int): List<String> = emptyList()
        override fun noteCommitted(word: String) = Unit

        companion object {
            val WORDS = mapOf(
                "h" to listOf("how", "hey", "hi"),
                "he" to listOf("hey", "her", "help"),
                "hel" to listOf("hello", "help", "held"),
                "hell" to listOf("hello", "hells", "hell's"),
                "hello" to listOf("hellos", "hello's", "hell"),
            )
            val VALID = setOf("he", "hell", "hello")
            /** Space would correct "hel" to "help": its own words show it bold, a stale set never. */
            val CORRECTIONS = mapOf("hel" to "help")
            val EMOJI = mapOf("he" to listOf("👨"), "hello" to listOf("👋"))
        }
    }

    /** What the strip showed from [atUs] on: [answer]'s words for the word [typed] then, [stale] or its own. */
    private data class Shown(val atUs: Long, val typed: String, val answer: String, val stale: Boolean, val slots: TextRules.StripSlots)

    /**
     * FrogKeyboardService's strip path for a word typed over the clip chip, on [sim]'s main thread. [contextKnown]:
     * the mirror knows the text before the cursor when the word starts (its context is set at the key);
     * otherwise it is read [contextReadUs] after the key ([FrogKeyboardService] contextRead, an editor read).
     */
    private class Keyboard(
        val sim: Sim,
        workUs: Long,
        private val contextKnown: Boolean = true,
        private val contextReadUs: Long = 8_000,
    ) {
        val engine = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = object : SuggestionEngine.HistoryStore {
                override fun load() = UserHistory()
                override fun save(history: UserHistory) = Unit
            },
            deliver = sim.deliver,
            worker = sim.worker,
            newPredictor = { _, _, _ -> Words(sim, workUs) },
        )
        private val languages = listOf("en")
        private val composing = StringBuilder()
        private var composingContext: TypingContext? = null
        private var contextReadPosted = false
        var mode = StripMode.CHIP
            private set
        val shows = ArrayList<Shown>()
        var capFired = false
            private set
        /** Glide's words came ([FrogKeyboardService.updateGlide]): the glide engine is prepared. */
        var glideReady = false
            private set
        var glideTasks = 0
            private set

        private val firstLetter = FirstLetterHold<SuggestionEngine.Answer>()
        private var wordsHeld = false
        private var wordsGaveUp = false
        private var stripQuery: SuggestionEngine.Query? = null
        private var frameAsked = false
        private var switchPosts = 0
        private var capPosts = 0

        private val nowMs: Long get() = Math.floorDiv(sim.time, 1_000L)

        /** onStartInputView: the dictionaries ([FrogKeyboardService.syncLexicons]) and glide's words (updateGlide). */
        fun fieldStart() {
            engine.prepare(languages, KeyLayout.QWERTY)
            engine.glideWords(languages, KeyLayout.QWERTY, GLIDE_LEARNED_MIN, unlessUnchanged = glideReady) { _, _ ->
                glideTasks++
                glideReady = true
            }
        }

        /** onText's word branch, then refreshStrip. */
        fun key(c: Char) {
            if (composing.isEmpty()) composingContext = if (contextKnown) TypingContext.START else null
            composing.append(c)
            refreshStrip()
        }

        private fun refreshStrip() {
            noteFirstLetter()
            prefetchWord()
            requestFrame()
        }

        private fun noteFirstLetter() {
            if (composing.length != 1) return
            firstLetter.noteLetter(nowMs, composing.length, StripModeRules.waitsForWords(typed = true, showing = mode))
        }

        private fun prefetchWord() {
            if (composing.isEmpty()) return
            val query = suggestionQuery(composing.toString())?.takeIf(SuggestionEngine::asksAtKey) ?: return
            engine.prefetch(query, prefetched)
        }

        private val prefetched: (SuggestionEngine.Answer) -> Unit = { if (wordsHeld && firstLetter.active) onWordsAnswer(it) }

        private fun suggestionQuery(typed: String): SuggestionEngine.Query? {
            val context = composingContext ?: run {
                if (!contextReadPosted) {
                    contextReadPosted = true
                    sim.at(sim.time + contextReadUs, contextRead)
                }
                return SuggestionEngine.Query(typed, TypingContext.NONE, languages, KeyLayout.QWERTY, autoCorrect = false)
            }
            return SuggestionEngine.Query(typed, context, languages, KeyLayout.QWERTY, autoCorrect = true)
        }

        private val contextRead: () -> Unit = {
            contextReadPosted = false
            if (composing.isNotEmpty() && composingContext == null) {
                composingContext = TypingContext.START
                refreshStrip()
            }
        }

        /** The strip's FrameCoalescer: one rebuild at the next frame for any number of requests. */
        private fun requestFrame() {
            if (frameAsked) return
            frameAsked = true
            sim.at(nextFrameAfter(sim.time)) {
                frameAsked = false
                rebuildStrip(null)
            }
        }

        private fun rebuildStrip(arrived: SuggestionEngine.Answer?) {
            val typed = composing.toString()
            val query = suggestionQuery(typed)
            stripQuery = query
            val words = StripModeRules.wordsFor(
                query = query,
                typed = query?.typed?.isNotEmpty() == true,
                showing = mode,
                settling = false,
                gaveUp = wordsGaveUp,
                arrived = arrived,
                source = stripWords,
            ) { onWordsAnswer(it) }
            var answer = (words as? StripModeRules.Words.Ready)?.answer
            var stale = false
            var hold = words == StripModeRules.Words.Hold
            if (firstLetter.active && query != null && typed.isNotEmpty() && StripModeRules.waitsForWords(typed = true, showing = mode)) {
                val candidate = answer ?: SuggestionEngine.closer(query, SuggestionEngine.closer(query, arrived, firstLetter.buffered), engine.latestPrefixOf(query))
                if (candidate != null) {
                    when (val step = firstLetter.offer(nowMs, candidate, candidate.query.typed, candidate.query == query, query.typed, mode)) {
                        is FirstLetterHold.Step.Show -> {
                            answer = step.answer
                            stale = step.stale
                            hold = false
                        }
                        is FirstLetterHold.Step.Wait -> {
                            val post = ++switchPosts
                            sim.at(step.untilMs * 1_000L) { if (post == switchPosts) firstLetterSwitch() }
                            hold = true
                        }
                        FirstLetterHold.Step.Pass -> Unit
                    }
                }
            }
            if (hold) {
                if (!wordsHeld) {
                    wordsHeld = true
                    val post = ++capPosts
                    sim.at(sim.time + StripModeRules.SETTLE_MS * 1_000L) { if (post == capPosts) wordsCap() }
                }
                return
            }
            endWordsHold()
            if (answer != null) show(answer, stale)
        }

        private fun onWordsAnswer(answer: SuggestionEngine.Answer) {
            val query = stripQuery ?: return
            when {
                answer.query == query -> onStripAnswer(answer)
                wordsHeld && firstLetter.active && SuggestionEngine.sameWord(answer.query, query) -> rebuildStrip(answer)
            }
        }

        private fun onStripAnswer(answer: SuggestionEngine.Answer) {
            if (wordsHeld) rebuildStrip(answer) else show(answer, stale = false)
        }

        private val stripWords = object : StripModeRules.WordSource<SuggestionEngine.Query, SuggestionEngine.Answer> {
            override fun latest(query: SuggestionEngine.Query) = engine.latest(query)
            override fun answers(answer: SuggestionEngine.Answer, query: SuggestionEngine.Query) = answer.query == query
            override fun request(query: SuggestionEngine.Query, onAnswer: (SuggestionEngine.Answer) -> Unit) {
                engine.request(query, onAnswer)
            }
        }

        private fun firstLetterSwitch() {
            if (wordsHeld && firstLetter.active) rebuildStrip(firstLetter.buffered)
        }

        private fun wordsCap() {
            if (!wordsHeld) return
            capFired = true
            wordsGaveUp = true
            try {
                rebuildStrip(null)
            } finally {
                wordsGaveUp = false
                endWordsHold()
            }
        }

        private fun endWordsHold() {
            wordsHeld = false
            capPosts++
            firstLetter.end()
            switchPosts++
        }

        /** showSlots / showAnswer, as the service arranges them. */
        private fun show(answer: SuggestionEngine.Answer, stale: Boolean) {
            val typed = composing.toString()
            val r = answer.result
            val slots = if (stale) {
                FirstLetterSwitch.staleSlots(typed, r.suggestions)
            } else {
                val emoji = if (r.typedIsValid && r.autoCorrection == null) r.emoji.firstOrNull() else null
                TextRules.arrangeStrip(r.typed, r.suggestions, r.autoCorrection, emoji, r.besideEmoji)
            }
            mode = StripMode.SUGGESTIONS
            shows += Shown(sim.time, typed, answer.query.typed, stale, slots)
        }

        /** What the frame at [frameUs] draws: the last words shown by then, or null for the chip. */
        fun drawnAt(frameUs: Long): Shown? = shows.lastOrNull { it.atUs <= frameUs }

        /** The first frame that draws words. */
        fun firstWordsFrame(): Long = frameAtOrAfter(shows.first().atUs)
    }

    private val lines = ArrayList<String>()
    private var sim = Sim(start = -1_000_000L)

    @Before fun trace() {
        // The trace on the virtual clock: what a device run logs, from the replay.
        StripTrace.env = object : StripTrace.Env {
            override fun nanos() = (sim.time + TRACE_EPOCH_US) * 1_000L
            override fun threadCpuNanos() = (sim.time + TRACE_EPOCH_US) * 1_000L
            override fun threadPriority() = 0
            override fun loggable() = true
            override fun write(line: String) {
                synchronized(lines) { lines.add(line) }
            }
            override fun postFrame(callback: Choreographer.FrameCallback) = Unit
        }
        StripTrace.startField()
    }

    @After fun end() {
        StripTrace.stop()
        StripTrace.env = StripTrace.AndroidEnv
        sim.close()
    }

    private fun traced(): List<String> = synchronized(lines) { ArrayList(lines) }

    private fun field(line: String, key: String): String? =
        line.split(' ').firstOrNull { it.startsWith("$key=") }?.substring(key.length + 1)

    /** The keyboard opened 0.8 s before the burst (rec_typing), [busy] run on the worker, then "hello" typed. */
    private fun typeHello(k: Keyboard, busy: (Sim) -> Unit = {}): Keyboard {
        sim.at(-800_000L) { k.fieldStart() }
        busy(sim)
        for ((i, c) in "hello".withIndex()) sim.at(KEYS_MS[i] * 1_000L) { k.key(c) }
        sim.runUntil(400_000L)
        return k
    }

    /**
     * The rules every run keeps: no words before [FirstLetterSwitch.MIN_MS] from the first letter (never in
     * its key's own frame), an earlier prefix's words never bold and without emoji, the word as typed among
     * them, no cap, the chip never back once words showed, and the word's own words at the end.
     */
    private fun assertTheStripsRules(k: Keyboard) {
        assertTrue(k.shows.isNotEmpty())
        assertTrue("words at ${k.shows.first().atUs} us", k.shows.first().atUs >= FirstLetterSwitch.MIN_MS * 1_000L)
        assertTrue(k.firstWordsFrame() > 0)
        for (s in k.shows) {
            if (!s.stale) continue
            assertEquals(-1, s.slots.autoIndex)
            assertNull(s.slots.emoji)
            assertTrue(s.slots.words.contains(s.typed))
            assertTrue(s.typed.startsWith(s.answer) && s.typed != s.answer)
        }
        assertFalse("the 150 ms cap fired", k.capFired)
        assertEquals(StripMode.SUGGESTIONS, k.mode)
        val last = k.shows.last()
        assertEquals("hello", last.answer)
        assertFalse(last.stale)
    }

    /**
     * A worker that answers in 5 ms (the predictor on a phone with nothing else to do): the chip until the
     * floor, then at the first frame after it the words of "h" or "he" ("he"'s here, in by 35 ms), and each
     * prefix's own words as the word goes on.
     */
    @Test fun aQuickWorkerShowsWordsAtTheFirstFrameAfterTheFloor() {
        val k = typeHello(Keyboard(sim, workUs = 5_000))
        assertTheStripsRules(k)
        assertEquals(frameAtOrAfter(FirstLetterSwitch.MIN_MS * 1_000L), k.firstWordsFrame())
        val first = k.drawnAt(k.firstWordsFrame())!!
        assertTrue(first.answer, first.answer == "h" || first.answer == "he")
        assertEquals("he", first.typed)
        for (frame in framesBefore(k.firstWordsFrame())) assertNull("words at $frame us", k.drawnAt(frame))
        // The question for each letter was asked at its key (it carries Space's correction) and joined by
        // the strip's: one computed per letter.
        assertEquals(5, traced().count { field(it, "ev") == "drain" })
    }

    /**
     * A worker that takes 25 ms per word: "he"'s words are not in at the floor, so the first frame after it
     * shows "h"'s, stale (the word as typed among them, none bold, no emoji), and "he"'s own replace them.
     */
    @Test fun aSlowerWorkerShowsTheFirstLettersWordsStaleUntilTheWordsOwn() {
        val k = typeHello(Keyboard(sim, workUs = 25_000))
        assertTheStripsRules(k)
        val floorFrame = frameAtOrAfter(FirstLetterSwitch.MIN_MS * 1_000L)
        assertEquals(floorFrame, k.firstWordsFrame())
        val first = k.drawnAt(floorFrame)!!
        assertEquals(Shown(45_000, "he", "h", stale = true, FirstLetterSwitch.staleSlots("he", Words.WORDS.getValue("h"))), first)
        val next = k.drawnAt(floorFrame + FRAME_US)!!
        assertEquals("he", next.answer)
        assertFalse(next.stale)
    }

    /**
     * Candidate 2 of r16's root cause, a busy worker: a 100 ms task queued 10 ms before the first letter
     * (a glide index, a save, the field start's work). Every question waits behind it, newest wins, and
     * the first words come at the first frame after the task and one question, for the newest prefix:
     * "hell" at 100.2 ms, where the device showed words at "hello" or after the space. The trace says so:
     * the drain queued at the first key waited 90 ms.
     */
    @Test fun theFirstWordsWaitForATaskTheWorkerIsBusyWith() {
        val k = typeHello(Keyboard(sim, workUs = 5_000)) { s ->
            s.at(-10_000L) { s.worker.execute { s.work(100_000L) } }
        }
        assertTheStripsRules(k)
        assertEquals(frameAtOrAfter(95_000L), k.firstWordsFrame())
        val first = k.drawnAt(k.firstWordsFrame())!!
        assertEquals("hell", first.answer)
        for (frame in framesBefore(k.firstWordsFrame())) assertNull(k.drawnAt(frame))
        // The first letter's drain, queued at its key, waited the rest of the task: 90 ms.
        val drain = traced().first { field(it, "ev") == "drain" }
        assertEquals(drain, "90.00", field(drain, "wait"))
        // The questions for h, he, hel and the first l replaced one another while they waited.
        assertTrue(traced().count { field(it, "ev") == "coalesced" } >= 4)
    }

    /**
     * Step C: a second field start with the same languages, layout and learned words queues no glide task
     * ahead of its first letter's question; a learned word in between does.
     */
    @Test fun anUnchangedSecondFieldStartQueuesNoGlideTask() {
        val k = Keyboard(sim, workUs = 5_000)
        fun tasks(name: String) = traced().count { field(it, "ev") == "task" && field(it, "name") == name }
        sim.at(-900_000L) { k.fieldStart() }
        sim.at(-500_000L) { k.fieldStart() }
        sim.runUntil(-400_000L)
        assertEquals(1, k.glideTasks)
        assertEquals(1, tasks("glideWords"))
        assertEquals(2, tasks("prepare"))
        sim.at(-300_000L) { k.engine.learn("hello", TypingContext.START) }
        sim.at(-200_000L) { k.fieldStart() }
        sim.runUntil(-100_000L)
        assertEquals(2, tasks("glideWords"))
        assertEquals(2, k.glideTasks)
    }

    /**
     * Step D: a first letter whose context is not read yet (the mirror does not know the text before the
     * cursor; contextRead reads it 8 ms later) is asked for at its key, without context and without
     * correcting, not at the strip's next frame; the read's question with context takes its place, and the
     * words still show at the first frame after the floor.
     */
    @Test fun aFirstLetterIsAskedForAtItsKeyBeforeItsContextIsRead() {
        val k = typeHello(Keyboard(sim, workUs = 5_000, contextKnown = false, contextReadUs = 8_000))
        assertTheStripsRules(k)
        val asks = traced().filter { field(it, "ev") == "ask" }
        val first = asks.first()
        assertEquals(first, ((0L + TRACE_EPOCH_US) * 1_000L).toString(), field(first, "t"))
        assertEquals("prefetch", field(first, "kind"))
        assertEquals("h", field(first, "typed"))
        assertEquals("none", field(first, "ctx"))
        // The worker took it at the key: its drain was queued then.
        assertEquals(0L, sim.queuedAt.first { it >= 0 })
        // Then, once read, the letter with its context.
        assertEquals("set", field(asks[1], "ctx"))
        assertEquals("h", field(asks[1], "typed"))
        assertEquals(frameAtOrAfter(FirstLetterSwitch.MIN_MS * 1_000L), k.firstWordsFrame())
        assertTrue(SuggestionEngine.asksAtKey(SuggestionEngine.Query("h", TypingContext.NONE, listOf("en"), KeyLayout.QWERTY, autoCorrect = false)))
        assertFalse(SuggestionEngine.asksAtKey(SuggestionEngine.Query("he", TypingContext.NONE, listOf("en"), KeyLayout.QWERTY, autoCorrect = false)))
    }

    private companion object {
        /** rec_typing's taps, ms after the first. */
        val KEYS_MS = longArrayOf(0, 30, 60, 90, 120)
        const val FRAME_US = 16_700L
        const val GLIDE_LEARNED_MIN = 3
        /** The trace's clock is the virtual one moved on by 10 s, as uptime never reads 0 (a 0 stamp is "not stamped"). */
        const val TRACE_EPOCH_US = 10_000_000L

        /** The first frame at or after [us]. */
        fun frameAtOrAfter(us: Long): Long = Math.floorDiv(us + FRAME_US - 1, FRAME_US) * FRAME_US

        /** The first frame after [us]: the strip's rebuild for a key at [us]. */
        fun nextFrameAfter(us: Long): Long = (Math.floorDiv(us, FRAME_US) + 1) * FRAME_US

        /** The frames from the first letter's to [frameUs], not included. */
        fun framesBefore(frameUs: Long): List<Long> = (0L until frameUs step FRAME_US).toList()
    }
}
