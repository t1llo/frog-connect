package xyz.beffa.frog.companion.keyboard

import android.view.Choreographer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * [StripTrace]'s lines, through an injected [StripTrace.Env]: `t=<uptime ns> ev=<name> k=v ...`, one per
 * event, nothing at all while the tag is off, and the engine's questions traced from the ask to the main
 * thread with one id.
 */
class StripTraceTest {
    /** A clock the test moves, a fixed thread priority and CPU clock, the lines written and the frame asked for. */
    private class FakeEnv(var loggable: Boolean = true) : StripTrace.Env {
        var now = 1_000_000_000L
        var cpu = 0L
        var nice = -2
        val lines = ArrayList<String>()
        val frames = ArrayList<Choreographer.FrameCallback>()
        override fun nanos() = now
        override fun threadCpuNanos() = cpu
        override fun threadPriority() = nice
        override fun loggable() = loggable
        override fun write(line: String) {
            synchronized(lines) { lines.add(line) }
        }
        override fun postFrame(callback: Choreographer.FrameCallback) {
            frames.add(callback)
        }

        fun ms(ms: Double) {
            now += (ms * 1_000_000).toLong()
        }
    }

    /** Runs its tasks when the test says, on the test thread. */
    private class ManualWorker : AbstractExecutorService() {
        val tasks = ArrayDeque<Runnable>()
        private var shut = false
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }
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

    private val env = FakeEnv()

    private val logsText = StripTrace.logsText

    @After fun off() {
        StripTrace.stop()
        StripTrace.env = StripTrace.AndroidEnv
        StripTrace.logsText = logsText
    }

    private fun start(e: FakeEnv = env) {
        StripTrace.env = e
        StripTrace.startField()
    }

    private fun lines(): List<String> = synchronized(env.lines) { ArrayList(env.lines) }

    private fun events(): List<String> = lines().map { field(it, "ev")!! }

    /** The value of [key] in [line], or null. */
    private fun field(line: String, key: String): String? =
        line.split(' ').firstOrNull { it.startsWith("$key=") }?.substring(key.length + 1)

    private fun line(ev: String): String = lines().single { field(it, "ev") == ev }

    @Test fun everyLineIsTimeThenEventThenKeyValues() {
        start()
        StripTrace.key(KeyFeedback.STANDARD)
        StripTrace.commit(1)
        StripTrace.firstLetter(1_000)
        StripTrace.ask(7, "prefetch", "h", contextKnown = false)
        StripTrace.coalesced(7, 8)
        StripTrace.attach(8)
        StripTrace.floor()
        StripTrace.holdStart()
        StripTrace.holdCap()
        val format = Regex("""t=\d+ ev=[a-zA-Z]+( [a-zA-Z]+=\S*)*""")
        for (l in lines()) assertTrue(l, format.matches(l))
        assertEquals(
            listOf(
                "t=1000000000 ev=field",
                "t=1000000000 ev=prio thread=main nice=-2",
                "t=1000000000 ev=key kind=STANDARD",
                "t=1000000000 ev=commit len=1",
                "t=1000000000 ev=first since=1000",
                "t=1000000000 ev=ask id=7 kind=prefetch typed=h ctx=none",
                "t=1000000000 ev=coalesced id=7 by=8",
                "t=1000000000 ev=attach id=8",
                "t=1000000000 ev=floor",
                "t=1000000000 ev=hold what=start",
                "t=1000000000 ev=hold what=cap",
            ),
            lines(),
        )
    }

    @Test fun offWritesNothingAndStampsNothing() {
        start(FakeEnv(loggable = false).also { StripTrace.env = it })
        assertFalse(StripTrace.on)
        assertEquals(0L, StripTrace.stamp())
        assertEquals(0L, StripTrace.cpuStamp())
        StripTrace.key(KeyFeedback.SPACE)
        StripTrace.ask(1, "request", "he", contextKnown = true)
        assertEquals(0L, StripTrace.drain(1, 5, 5))
        var ran = false
        StripTrace.task("prepare", 0L) { ran = true }
        assertTrue("a task runs whether or not it is traced", ran)
        StripTrace.show("he", "h", stale = true)
        assertTrue((StripTrace.env as FakeEnv).lines.isEmpty())
        assertTrue((StripTrace.env as FakeEnv).frames.isEmpty())
        // A field opened with the tag on turns it on; the next one with it off turns it off again.
        start()
        assertTrue(StripTrace.on)
        env.loggable = false
        start()
        assertFalse(StripTrace.on)
    }

    @Test fun durationsAreMillisecondsWithTwoDecimals() {
        start()
        val queued = StripTrace.stamp()
        env.ms(12.345)
        val asked = StripTrace.stamp()
        env.ms(3.0)
        val started = StripTrace.drain(4, queued, asked)
        env.cpu = 500_000
        val cpu = StripTrace.cpuStamp()
        env.cpu = 2_000_000
        env.ms(2.5)
        StripTrace.done(4, started, cpu)
        env.ms(0.004)
        StripTrace.deliver(4, 0L)
        assertEquals("15.35", field(line("drain"), "wait"))
        assertEquals("3.00", field(line("drain"), "age"))
        assertEquals("2.50", field(line("done"), "ms"))
        assertEquals("1.50", field(line("done"), "cpu"))
        // A start the trace did not stamp (it turned on in between) prints as "-".
        assertEquals("-", field(line("deliver"), "delay"))
    }

    @Test fun aTaskLogsItsNameTimesAndQueueWait() {
        start()
        val queued = StripTrace.stamp()
        env.ms(4.0)
        env.cpu = 7_000_000
        StripTrace.task("glideWords", queued) {
            env.ms(7.0)
            env.cpu += 2_000_000
        }
        val l = line("task")
        assertEquals("glideWords", field(l, "name"))
        assertEquals("7.00", field(l, "ms"))
        assertEquals("2.00", field(l, "cpu"))
        assertEquals("4.00", field(l, "wait"))
        // When it was queued, started and ended, in uptime ms; no lane given, none logged.
        assertEquals("1000.00", field(l, "queued"))
        assertEquals("1004.00", field(l, "start"))
        assertEquals("1011.00", field(l, "end"))
        assertEquals(null, field(l, "lane"))
        StripTrace.task("flush", 0L, StripTrace.IDLE) { env.ms(0.5) }
        val flush = lines().last()
        assertEquals("idle", field(flush, "lane"))
        assertEquals("-", field(flush, "queued"))
        assertEquals("1011.00", field(flush, "start"))
        assertEquals("1011.50", field(flush, "end"))
    }

    @Test fun offerNamesTheStepAndShowLogsTheNextFrame() {
        start()
        StripTrace.offer(FirstLetterHold.Step.Wait(1_045), "he", "h")
        StripTrace.offer(FirstLetterHold.Step.Show("x", stale = true), "he", "h")
        StripTrace.offer(FirstLetterHold.Step.Show("x", stale = false), "he", "he")
        StripTrace.offer(FirstLetterHold.Step.Pass, "he", "x")
        assertEquals(
            listOf(
                "ev=offer step=wait typed=he answer=h until=1045",
                "ev=offer step=showStale typed=he answer=h",
                "ev=offer step=show typed=he answer=he",
                "ev=offer step=pass typed=he answer=x",
            ),
            lines().filter { field(it, "ev") == "offer" }.map { it.substringAfter(' ') },
        )
        StripTrace.show("hel", "h", stale = true)
        StripTrace.show("hel", "he", stale = true)
        // One frame line for the shows of one frame, with the frame's vsync and the time since the last show.
        assertEquals(1, env.frames.size)
        assertEquals("typed=hel answer=h stale=1", lines().first { field(it, "ev") == "show" }.substringAfter("ev=show "))
        val vsync = env.now + 9_000_000
        env.frames.single().doFrame(vsync)
        val frame = line("frame")
        assertEquals(vsync.toString(), field(frame, "vsync"))
        assertEquals("9.00", field(frame, "after"))
        // A vsync before the show it follows: negative.
        StripTrace.show("hell", "hel", stale = true)
        env.frames.last().doFrame(env.now - 2_000_000)
        assertEquals("-2.00", field(lines().last(), "after"))
        assertEquals(2, env.frames.size)
    }

    /** Drives the frame watch's chain: each call runs the callback it last posted at [vsyncNanos]. */
    private fun frameAt(vsyncNanos: Long) {
        env.frames.last().doFrame(vsyncNanos)
    }

    private val ms = 1_000_000L

    @Test fun theFrameWatchWritesNothingAndPostsNothingWhenOff() {
        start(FakeEnv(loggable = false).also { StripTrace.env = it })
        StripTrace.watchFrames { true }
        assertTrue((StripTrace.env as FakeEnv).frames.isEmpty())
        assertTrue((StripTrace.env as FakeEnv).lines.isEmpty())
    }

    @Test fun aFiftyMsGapWritesOneLineWithTheLastEvent() {
        start()
        StripTrace.watchFrames { true }
        assertEquals(1, env.frames.size)
        val t0 = 5_000 * ms
        frameAt(t0)
        frameAt(t0 + 16 * ms)
        StripTrace.key(KeyFeedback.STANDARD)
        frameAt(t0 + 66 * ms)
        frameAt(t0 + 83 * ms)
        val gaps = lines().filter { field(it, "ev") == "frameGap" }
        assertEquals(1, gaps.size)
        assertEquals("50.00", field(gaps.single(), "ms"))
        assertEquals("key", field(gaps.single(), "last"))
        // A second start while the watch runs keeps one chain: one callback posted per frame.
        val posted = env.frames.size
        StripTrace.watchFrames { true }
        assertEquals(posted, env.frames.size)
    }

    @Test fun aSixtyHertzCadenceWritesNothing() {
        start()
        StripTrace.watchFrames { true }
        var t = 5_000 * ms
        repeat(60) {
            frameAt(t)
            t += 16_666_667L
        }
        assertTrue(lines().none { field(it, "ev") == "frameGap" })
        // a gap at the limit is no gap; just over it is
        frameAt(t - 16_666_667L + 32 * ms)
        assertTrue(lines().none { field(it, "ev") == "frameGap" })
    }

    @Test fun theWatchEndsWhenTheKeyboardHidesOrTheTraceGoesOff() {
        start()
        var shown = true
        StripTrace.watchFrames { shown }
        frameAt(1_000 * ms)
        shown = false
        val posted = env.frames.size
        frameAt(1_100 * ms)
        assertEquals("hidden: no callback posted again", posted, env.frames.size)
        assertFalse("hidden: the caller's lambda (the service) is let go", StripTrace.holdsWatchCaller())
        // The next field starts it again, without a gap across the time it was off.
        shown = true
        start()
        StripTrace.watchFrames { shown }
        assertEquals(posted + 1, env.frames.size)
        frameAt(9_000 * ms)
        assertTrue(StripTrace.holdsWatchCaller())
        StripTrace.stop()
        assertFalse("stopped: the caller's lambda is let go at once", StripTrace.holdsWatchCaller())
        frameAt(9_100 * ms)
        assertEquals(posted + 2, env.frames.size)
        assertTrue(lines().none { field(it, "ev") == "frameGap" })
    }

    @Test fun aPauseLongerThanTheCapIsNoGap() {
        start()
        StripTrace.watchFrames { true }
        val t0 = 5_000 * ms
        frameAt(t0)
        StripTrace.key(KeyFeedback.STANDARD)
        // the display was off: no frames for 5 s, then the cadence goes on
        frameAt(t0 + 5_000 * ms)
        frameAt(t0 + 5_016 * ms)
        assertTrue(lines().none { field(it, "ev") == "frameGap" })
        // at the cap it is still a gap, and the watch measures on from the frame after the pause
        frameAt(t0 + 5_016 * ms + StripTrace.FRAME_GAP_MAX_MS * ms)
        assertEquals(listOf("1000.00"), lines().filter { field(it, "ev") == "frameGap" }.map { field(it, "ms") })
    }

    /**
     * r24, a glide's lift: `glideUp` (the stroke's last sample, the handled lift and the lag between them),
     * `glideDecode`, `glideRead`, `glideEnd`, `lone`, `slots` (then the next frame's `frame` line), `trailDraw`
     * and `glideSel`, each in the trace's line format.
     */
    @Test fun aGlidesLiftLogsEachStepInTheLineFormat() {
        start()
        // A CPU clock already running (a 0 stamp reads as not stamped).
        env.cpu = 40_000_000
        val up = StripTrace.glideUp(upMs = 2_640L, handledMs = 2_646L)
        assertEquals(env.now, up)
        val upCpu = StripTrace.cpuStamp()
        val decodeAt = StripTrace.stamp()
        val decodeCpu = StripTrace.cpuStamp()
        env.ms(6.25)
        env.cpu += 6_000_000
        StripTrace.glideDecode(decodeAt, decodeCpu, candidates = 8)
        val readAt = StripTrace.stamp()
        env.ms(0.12)
        StripTrace.glideRead("mirror", readAt)
        StripTrace.lone("lifted", "none")
        StripTrace.slots(StripTrace.SLOTS_ALONE, TextRules.StripSlots(listOf("", "hello", ""), 1))
        env.ms(1.0)
        env.cpu += 1_500_000
        StripTrace.glideEnd(up, upCpu)
        // The strip's next frame: its vsync 8 ms after the slots.
        val vsync = env.now + 7_000_000
        env.frames.single().doFrame(vsync)
        StripTrace.lone("alone", "none")
        StripTrace.slots(StripTrace.SLOTS_ALTS, TextRules.StripSlots(listOf("helo", "", "help"), -1, "x"))
        StripTrace.lone("alts", "frame")
        val drawAt = StripTrace.stamp()
        env.ms(0.4)
        StripTrace.trailDraw(drawAt, pieces = 212, area = 123_456.7f)
        val selAt = StripTrace.stamp()
        env.ms(0.8)
        StripTrace.glideSel(selAt)
        val format = Regex("""t=\d+ ev=[a-zA-Z]+( [a-zA-Z]+=\S*)*""")
        for (l in lines()) assertTrue(l, format.matches(l))
        assertEquals(
            listOf(
                "ev=glideUp up=2640 handled=2646 lag=6",
                "ev=glideDecode ms=6.25 cpu=6.00 n=8",
                "ev=glideRead path=mirror ms=0.12",
                "ev=lone what=lifted reason=none",
                "ev=slots kind=alone n=1",
                "ev=glideEnd ms=7.37 cpu=7.50",
                "ev=frame vsync=$vsync after=8.00",
                "ev=lone what=alone reason=none",
                "ev=slots kind=alts n=3",
                "ev=lone what=alts reason=frame",
                "ev=trailDraw ms=0.40 pieces=212 area=123456",
                "ev=glideSel ms=0.80",
            ),
            lines().filter { field(it, "ev") !in setOf("field", "prio") }.map { it.substringAfter(' ') },
        )
        // The alternatives' slots ask for the next frame's line again.
        assertEquals(2, env.frames.size)
    }

    /** A stroke without sample times logs `-` for its last sample and lag; a trail draw with nothing drawn and an untraced selection log nothing. */
    @Test fun aGlideLiftWithoutTimesOrPiecesLogsWhatItKnows() {
        start()
        StripTrace.glideUp(StripTrace.NO_MS, handledMs = 5_000L)
        StripTrace.trailDraw(StripTrace.stamp(), pieces = 0, area = 0f)
        StripTrace.glideSel(0L)
        StripTrace.glideRead("editor", 0L)
        assertEquals(
            listOf("ev=glideUp up=- handled=5000 lag=-", "ev=glideRead path=editor ms=-"),
            lines().filter { field(it, "ev") !in setOf("field", "prio") }.map { it.substringAfter(' ') },
        )
    }

    /** Off, the glide lift's calls write nothing, ask for no frame and return 0 stamps. */
    @Test fun offTheGlideLiftWritesNothing() {
        val off = FakeEnv(loggable = false)
        start(off)
        assertFalse(StripTrace.on)
        assertEquals(0L, StripTrace.glideUp(1_000L, 1_004L))
        StripTrace.glideDecode(0L, 0L, 3)
        StripTrace.glideRead("mirror", 0L)
        StripTrace.glideEnd(0L, 0L)
        StripTrace.lone("lifted", "none")
        StripTrace.slots(StripTrace.SLOTS_LIVE, TextRules.StripSlots(listOf("", "hey", ""), 1))
        StripTrace.trailDraw(0L, 40, 1_000f)
        StripTrace.glideSel(1L)
        assertTrue(off.lines.isEmpty())
        assertTrue(off.frames.isEmpty())
    }

    /** Every build but debug (the capture build included) logs a word's length, never its letters. */
    @Test fun withoutTextOnlyTheWordsLengthIsLogged() {
        StripTrace.logsText = false
        start()
        StripTrace.ask(3, "request", "hel", contextKnown = true)
        StripTrace.offer(FirstLetterHold.Step.Show("x", stale = true), "hel", "h")
        StripTrace.show("hel", "he", stale = true)
        assertEquals("id=3 kind=request typed=#3 ctx=set", line("ask").substringAfter("ev=ask "))
        assertEquals("step=showStale typed=#3 answer=#1", line("offer").substringAfter("ev=offer "))
        assertEquals("typed=#3 answer=#2 stale=1", line("show").substringAfter("ev=show "))
        for (l in lines()) assertFalse(l, l.contains("hel") || l.contains("=he ") || l.contains("=h "))
    }

    @Test fun priorityLinesNameTheThread() {
        start()
        env.nice = 0
        StripTrace.priority("worker")
        assertEquals("thread=worker nice=0", lines().last().substringAfter("ev=prio "))
    }

    /**
     * The engine's lines for one question, from the ask to the main thread, share its id: a prefetch the
     * strip's question replaced before the worker took it (coalesced), the drain with its waits, its
     * compute, and its delivery. Other worker tasks log their names.
     */
    @Test fun theEngineTracesAQuestionFromAskToDelivery() {
        val worker = ManualWorker()
        val main = ArrayDeque<Runnable>()
        val e = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = object : SuggestionEngine.HistoryStore {
                override fun load() = UserHistory()
                override fun save(history: UserHistory) = Unit
            },
            deliver = Executor { main.addLast(it) },
            worker = worker,
        )
        start()
        e.tracePriority()
        e.prepare(listOf("en"), KeyLayout.QWERTY)
        worker.runAll()
        val none = SuggestionEngine.Query("h", TypingContext.NONE, listOf("en"), KeyLayout.QWERTY, autoCorrect = false)
        val set = SuggestionEngine.Query("he", TypingContext.START, listOf("en"), KeyLayout.QWERTY, autoCorrect = true)
        e.prefetch(none) {}
        env.ms(1.0)
        var answered: SuggestionEngine.Answer? = null
        e.request(set) { answered = it }
        env.ms(5.0)
        worker.runAll()
        env.ms(2.0)
        while (main.isNotEmpty()) main.removeFirst().run()
        assertEquals("he", answered?.query?.typed)

        assertEquals("worker", field(lines().first { field(it, "ev") == "prio" && field(it, "thread") == "worker" }, "thread"))
        // The field start's prepare built the predictor, and its warm-up (step E) ran after it as housekeeping
        // (lane idle), before the first key.
        assertEquals(listOf("prepare", "warm"), lines().filter { field(it, "ev") == "task" }.map { field(it, "name") })
        assertEquals(listOf("order", "idle"), lines().filter { field(it, "ev") == "task" }.map { field(it, "lane") })
        val asks = lines().filter { field(it, "ev") == "ask" }
        assertEquals(listOf("prefetch", "request"), asks.map { field(it, "kind") })
        assertEquals(listOf("h", "he"), asks.map { field(it, "typed") })
        assertEquals(listOf("none", "set"), asks.map { field(it, "ctx") })
        val first = field(asks[0], "id")
        val id = field(asks[1], "id")
        val coalesced = line("coalesced")
        assertEquals(first, field(coalesced, "id"))
        assertEquals(id, field(coalesced, "by"))
        for (ev in listOf("drain", "done", "deliver")) assertEquals(ev, id, field(line(ev), "id"))
        // Queued with the prefetch, taken 6 ms later; the strip's question itself waited 5 ms.
        assertEquals("6.00", field(line("drain"), "wait"))
        assertEquals("5.00", field(line("drain"), "age"))
        assertEquals("2.00", field(line("deliver"), "delay"))
        assertEquals(
            listOf("field", "prio", "task", "prio", "task", "ask", "ask", "coalesced", "drain", "done", "deliver"),
            events(),
        )
        // A learn, a glide and a late answer are tasks of their own; glide's words, housekeeping, wait for the
        // late answer queued after them.
        e.learn("hello", TypingContext.START)
        e.glideWords(listOf("en"), KeyLayout.QWERTY, 3) { _, _ -> }
        e.answerLate(set) {}
        worker.runAll()
        assertEquals(listOf("prepare", "warm", "learn", "late", "glideWords"), lines().filter { field(it, "ev") == "task" }.map { field(it, "name") })
        assertEquals("0", field(line("drain"), "idle"))
    }

    /**
     * A worker task queued with the trace off goes to the worker unwrapped and is not traced, even when the
     * trace is on by the time it runs: off, the engine adds nothing to a task (no allocation).
     */
    @Test fun aTaskQueuedWithTheTraceOffIsNotTraced() {
        val worker = ManualWorker()
        val e = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = object : SuggestionEngine.HistoryStore {
                override fun load() = UserHistory()
                override fun save(history: UserHistory) = Unit
            },
            deliver = Executor { it.run() },
            worker = worker,
        )
        env.loggable = false
        start()
        e.glideWords(listOf("en"), KeyLayout.QWERTY, 3) { _, _ -> }
        e.flush()
        env.loggable = true
        start()
        worker.runAll()
        assertTrue(lines().none { field(it, "ev") == "task" })
        // Queued with it on: traced.
        e.flush()
        worker.runAll()
        assertEquals(listOf("flush"), lines().filter { field(it, "ev") == "task" }.map { field(it, "name") })
    }
}
