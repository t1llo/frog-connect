package xyz.beffa.frog.companion.keyboard

import android.os.Debug
import android.os.Process
import android.util.Log
import android.view.Choreographer
import xyz.beffa.frog.companion.BuildConfig

/**
 * The strip's timeline from a key to the words it shows, one logcat line per event under [TAG]: where a
 * first letter's words lose their time on a device (r16: Frog's first words came 95-139 ms after the first
 * key, median about 117, Gboard's 41-176, median about 92, with the predictor itself at 0.2-2.5 ms per
 * word on the JVM). It answers which of these it is: the worker queue ([SuggestionEngine]'s other tasks
 * ahead of the question), the worker thread starved of CPU (wall time well above CPU time), or the answer
 * waiting for the main thread.
 *
 * Off unless the tag is enabled when a field opens ([startField], from onStartInputView):
 * `adb shell setprop log.tag.FrogStrip DEBUG`, then focus a field; `adb logcat -s FrogStrip` reads it, and
 * `adb shell setprop log.tag.FrogStrip ""` turns it off again at the next field. It works in every build
 * type, the capture build included ([BuildConfig.DEBUG] is false there). Only debug builds log the letters
 * of the word asked about; every other build, the capture build included (release code, installable
 * anywhere), logs only their count (`typed=#3`), which still tells a burst's prefixes apart. Off, every call
 * returns after reading one volatile boolean and allocates nothing.
 *
 * One line per event: `t=<uptime ns> ev=<name> k=v ...`, t from [System.nanoTime] (CLOCK_MONOTONIC: the
 * clock of SystemClock.uptimeMillis and of Choreographer's frame times), durations in ms with two
 * decimals, `-` for a duration whose start was not stamped (the trace turned on in between). Events:
 * - `field`: a field opened with the trace on; then `prio thread=main nice=<n>` and, from the worker,
 *   `prio thread=worker nice=<n>` (Linux nice values: 0 default, -2 foreground, -4 display, lower is more).
 * - `key kind=<STANDARD|DELETE|SPACE|ENTER>`: a key went down (its press feedback).
 * - `commit len=<n>`: a key's text is committed; n is the length of the word being composed after it.
 * - `first since=<uptime ms>`: a word's first letter; since is the first letter's clock
 *   ([FirstLetterHold.since]), -1 when the strip does not wait for its words.
 * - `ask id=<n> kind=<prefetch|request|await> typed=<w> ctx=<none|set>`: a question goes to the worker's
 *   queue; ctx none is a word asked before the words before it were read.
 * - `coalesced id=<n> by=<m>`: question n, still waiting, was replaced by the newer m (newest wins); n's
 *   answer never comes.
 * - `attach id=<n>`: the strip's question joined the same question n, already being computed.
 * - `drain id=<n> wait=<ms> age=<ms> [idle=<k>]`: the worker takes question n; wait is the time since its drain
 *   task was queued (what the worker did before it), age the time since n itself was asked, k the
 *   housekeeping tasks still queued that it went ahead of ([SuggestionEngine]'s idle lane).
 * - `done id=<n> ms=<wall> cpu=<ms>`: n computed; wall minus cpu is time the worker was ready but not running
 *   (starved) or blocked (page faults, loading).
 * - `deliver id=<n> delay=<ms>`: n's answer reaches the main thread, delay after the worker posted it.
 * - `task name=<prepare|warm|glideWords|learn|keep|unlearn|block|save|flush|late> ms=<wall> cpu=<ms> wait=<ms>
 *   [lane=<order|idle>] queued=<uptime ms> start=<uptime ms> end=<uptime ms>`: any other worker task, with
 *   its time in the queue, its lane (order: kept in order with the questions; idle: housekeeping that runs
 *   only when no question waits) and when it was queued, started and ended, in uptime ms with two decimals
 *   (`queued=-` when it was queued with the trace off). Also `name=glideLive`, a live glide decode on the
 *   glide thread ([GlideEngine.decodeLive]: how far apart they run and how long each takes), and
 *   `name=glideLiveResult`, its result on the main thread (wait: from the decode's end).
 * - `offer step=<wait|show|showStale|pass> typed=<w> answer=<w> [until=<uptime ms>]`: what the first
 *   letter's wait ([FirstLetterHold.offer]) does with the best words in hand.
 * - `floor`: the first letter's switch at [FirstLetterSwitch.MIN_MS] fired.
 * - `hold what=<start|cap>`: the strip starts keeping what it shows for words, or the 150 ms cap gave up.
 * - `show typed=<w> answer=<w> stale=<0|1>`: the wait ends with words, applied now; then
 *   `frame vsync=<frame time ns> after=<ms>` for the first frame callback after it. A show inside the strip's
 *   own frame callback (no `deliver` or `floor` line just before it) drew in the frame before that one.
 * - `frameGap ms=<gap> last=<event>`: the main thread's frame watch ([watchFrames], started when a field opens
 *   with the trace on) saw two consecutive frame callbacks more than [FRAME_GAP_MS] apart (their frame times):
 *   a frame the main thread missed. last is the name of the last event traced before it (any thread), the
 *   likely culprit's neighbour. The watch asks for every frame while the keyboard shows, so it runs only with
 *   the trace on and ends when the trace goes off or the keyboard hides; it allocates nothing per frame. A
 *   gap over [FRAME_GAP_MAX_MS] is not logged: frames stop while the display is off, so it is a pause, not a
 *   missed frame.
 *
 * A glide's lift (r24), all on the main thread, to tell where the time from the finger's lift to the
 * strip's three slots goes (main-thread work at the lift, a late frame, or the trail's own drawing):
 * - `glideUp up=<uptime ms> handled=<uptime ms> lag=<ms>`: FrogKeyboardService.onGlideEnd starts; up is the
 *   stroke's last sample (the lift's event time, `-` without one), handled when the lift is handled.
 * - `glideDecode ms=<wall> cpu=<ms> n=<candidates>`: the lift's final decode (GlideEngine.decode).
 * - `glideRead path=<mirror|editor|none> ms=<wall>`: the text before the cursor at the lift
 *   (GlideContextRead.atLift): the keyboard's own mirror, a blocking editor read, or neither.
 * - `glideEnd ms=<wall> cpu=<ms>`: onGlideEnd returns, wall from the `glideUp` line (the commit and the
 *   learn included).
 * - `lone what=<lifted|alone|alts|end> reason=<frame|late|key|glide|cancel|field|swap|none>`: each step of
 *   the strip's lone word ([xyz.beffa.frog.companion.keyboard.glide.GlideLoneWord]): lifted, first shown
 *   alone, its alternatives (in the next frame, or at once for a late first rebuild), or ended by a key, a
 *   new glide, a cancel, the field closing, a strip pick (swap) or another clock (none).
 * - `slots kind=<live|alone|alts> n=<filled slots>`: the strip is given a glide's slots (the live word, the
 *   typed word alone, or its alternatives; n counts the slots with a word or the emoji); then
 *   `frame vsync=<frame time ns> after=<ms>` for the first frame callback after it, as for `show`.
 * - `trailDraw ms=<wall> pieces=<n> area=<px^2>`: the overlay's draw of the glide trail (main thread: what it
 *   records, not the RenderThread's raster), the pieces it drew and its layer's area; only frames that draw
 *   some trail.
 * - `glideSel ms=<wall>`: an onUpdateSelection while a glided word is the session's, or within [GLIDE_SEL_MS]
 *   after a lift (an editor report the keyboard already had, BELATED, returns early and is not logged).
 *
 * Thread-safe: the worker logs its events itself.
 */
object StripTrace {
    const val TAG = "FrogStrip"

    /** A worker task's lane ([task]): kept in order with the questions. */
    const val ORDERED = "order"

    /** A worker task's lane ([task]): housekeeping, run only when no question or change waits. */
    const val IDLE = "idle"

    /** [glideSel]: onUpdateSelection is traced up to this long (ms) after a glide's lift. */
    const val GLIDE_SEL_MS = 300L

    /** [glideUp]: no time (the stroke has no sample times). */
    const val NO_MS = Long.MIN_VALUE

    /** [slots]' kinds: the live word while gliding, the typed word alone after the lift, its alternatives. */
    const val SLOTS_LIVE = "live"
    const val SLOTS_ALONE = "alone"
    const val SLOTS_ALTS = "alts"

    /** [watchFrames]: consecutive frame callbacks further apart than this (ms) log a `frameGap` line. */
    const val FRAME_GAP_MS = 32L

    /**
     * [watchFrames]: a gap longer than this (ms) is not logged. Choreographer sends no frames while the display
     * is off, so the first frame after it would log the whole pause, with an unrelated last event.
     */
    const val FRAME_GAP_MAX_MS = 1_000L

    /** What the trace reads and writes through: the device's, or a test's ([StripTraceTest]). */
    interface Env {
        /** Uptime in ns ([System.nanoTime]). */
        fun nanos(): Long

        /** CPU time of the calling thread in ns. */
        fun threadCpuNanos(): Long

        /** The calling thread's nice value. */
        fun threadPriority(): Int

        /** Whether the tag is enabled for debug lines. */
        fun loggable(): Boolean

        fun write(line: String)

        /** Runs [callback] at the next frame. Main thread. */
        fun postFrame(callback: Choreographer.FrameCallback)
    }

    /** The device's: logcat, Choreographer, the kernel's clocks. */
    object AndroidEnv : Env {
        override fun nanos(): Long = System.nanoTime()
        override fun threadCpuNanos(): Long = Debug.threadCpuTimeNanos()
        override fun threadPriority(): Int = Process.getThreadPriority(Process.myTid())
        override fun loggable(): Boolean = Log.isLoggable(TAG, Log.DEBUG)
        override fun write(line: String) {
            Log.d(TAG, line)
        }
        override fun postFrame(callback: Choreographer.FrameCallback) = Choreographer.getInstance().postFrameCallback(callback)
    }

    @Volatile var env: Env = AndroidEnv

    /** Read by every call: false, nothing is logged or allocated. */
    @Volatile var on = false
        private set

    /**
     * Whether a word's letters are logged, not only its length: debug builds only. The capture build is
     * release code that can leave the lead's device, and a keyboard writes nothing typed to logcat there.
     * A var for [StripTraceTest].
     */
    @Volatile var logsText = BuildConfig.DEBUG

    /** Main thread: when the last [show] was, for its [frame] line, and whether that line is still coming. */
    private var shownAt = 0L
    private var framePosted = false
    private val frame = Choreographer.FrameCallback { frameTimeNanos ->
        framePosted = false
        if (on) write(line("frame").append(" vsync=").append(frameTimeNanos).ms(" after", shownAt, frameTimeNanos))
    }

    /** The name of the last event traced ([line]), for a `frameGap` line; a `frameGap` itself is not one. */
    @Volatile private var lastEvent = "none"

    /** Main thread: the frame watch ([watchFrames]), whether its callback is posted, and its last frame time. */
    private var watching = false
    private var lastFrameNanos = 0L
    private var watchShown: (() -> Boolean)? = null
    private val watch = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val shown = watchShown
            if (!on || shown == null || !shown()) {
                // The trace went off or the keyboard hid: the chain ends here (the next field starts it again),
                // and lets go of the caller's [shown] (it holds the service).
                endWatch()
                return
            }
            val last = lastFrameNanos
            lastFrameNanos = frameTimeNanos
            val gap = frameTimeNanos - last
            if (last != 0L && gap > FRAME_GAP_MS * 1_000_000L && gap <= FRAME_GAP_MAX_MS * 1_000_000L) {
                write(line("frameGap", remember = false).ms(" ms", last, frameTimeNanos).append(" last=").append(lastEvent))
            }
            env.postFrame(this)
        }
    }

    /**
     * Starts the main thread's frame watch for the field that just opened ([startField] first), while [shown]
     * (the keyboard's window is showing) holds: every frame callback reposts itself, and two more than
     * [FRAME_GAP_MS] apart log `frameGap`. Off, it returns at once; a watch already running keeps going with
     * this [shown]. Main thread.
     */
    fun watchFrames(shown: () -> Boolean) {
        if (!on) return
        watchShown = shown
        if (watching) return
        watching = true
        lastFrameNanos = 0L
        env.postFrame(watch)
    }

    /** A field opens: turns the trace on or off as the tag says, and logs the main thread's priority. Main thread. */
    fun startField() {
        on = runCatching { env.loggable() }.getOrDefault(false)
        // A frame line lost with an earlier field's window never holds back this field's.
        framePosted = false
        if (!on) return
        write(line("field"))
        priority("main")
    }

    /** Turns the trace off and forgets the frame watch (tests: a callback still posted ends on its own). */
    fun stop() {
        on = false
        endWatch()
    }

    private fun endWatch() {
        watching = false
        lastFrameNanos = 0L
        watchShown = null
    }

    /** Whether the frame watch still holds a caller's [watchFrames] lambda ([StripTraceTest]). */
    internal fun holdsWatchCaller(): Boolean = watchShown != null

    /** Now, when the trace is on; 0 otherwise (a start [ms] prints as `-`). */
    fun stamp(): Long = if (on) env.nanos() else 0L

    /** The calling thread's CPU time, when the trace is on; 0 otherwise. */
    fun cpuStamp(): Long = if (on) env.threadCpuNanos() else 0L

    /** Logs the calling thread's nice value as [thread]'s. */
    fun priority(thread: String) {
        if (!on) return
        write(line("prio").append(" thread=").append(thread).append(" nice=").append(env.threadPriority()))
    }

    fun key(kind: KeyFeedback) {
        if (!on) return
        write(line("key").append(" kind=").append(kind.name))
    }

    fun commit(composingLength: Int) {
        if (!on) return
        write(line("commit").append(" len=").append(composingLength))
    }

    fun firstLetter(sinceMs: Long) {
        if (!on) return
        write(line("first").append(" since=").append(sinceMs))
    }

    fun ask(id: Int, kind: String, typed: String, contextKnown: Boolean) {
        if (!on) return
        write(line("ask").id(id).append(" kind=").append(kind).typed(" typed", typed).append(" ctx=").append(if (contextKnown) "set" else "none"))
    }

    fun coalesced(id: Int, by: Int) {
        if (!on) return
        write(line("coalesced").id(id).append(" by=").append(by))
    }

    fun attach(id: Int) {
        if (!on) return
        write(line("attach").id(id))
    }

    /**
     * The worker takes question [id], with [idleWaiting] housekeeping tasks still queued (left out when
     * negative); returns when (0 with the trace off), for [done].
     */
    fun drain(id: Int, drainQueuedAt: Long, askedAt: Long, idleWaiting: Int = -1): Long {
        if (!on) return 0L
        val now = env.nanos()
        val b = line("drain", now).id(id).ms(" wait", drainQueuedAt, now).ms(" age", askedAt, now)
        if (idleWaiting >= 0) b.append(" idle=").append(idleWaiting)
        write(b)
        return now
    }

    fun done(id: Int, startedAt: Long, cpuAt: Long) {
        if (!on) return
        val now = env.nanos()
        write(line("done", now).id(id).ms(" ms", startedAt, now).ms(" cpu", cpuAt, env.threadCpuNanos()))
    }

    fun deliver(id: Int, postedAt: Long) {
        if (!on) return
        val now = env.nanos()
        write(line("deliver", now).id(id).ms(" delay", postedAt, now))
    }

    /**
     * Runs [block], a worker task other than a question, logging it as [name] (in [lane], [ORDERED] or
     * [IDLE], when given) when the trace is on.
     */
    fun task(name: String, queuedAt: Long, lane: String? = null, block: () -> Unit) {
        if (!on) {
            block()
            return
        }
        val started = env.nanos()
        val cpu = env.threadCpuNanos()
        block()
        val now = env.nanos()
        val b = line("task", now).append(" name=").append(name).ms(" ms", started, now).ms(" cpu", cpu, env.threadCpuNanos()).ms(" wait", queuedAt, started)
        if (lane != null) b.append(" lane=").append(lane)
        write(b.uptime(" queued", queuedAt).uptime(" start", started).uptime(" end", now))
    }

    fun offer(step: FirstLetterHold.Step<*>, typed: String, answerTyped: String) {
        if (!on) return
        val b = line("offer").append(" step=")
        when (step) {
            is FirstLetterHold.Step.Show -> b.append(if (step.stale) "showStale" else "show")
            is FirstLetterHold.Step.Wait -> b.append("wait")
            FirstLetterHold.Step.Pass -> b.append("pass")
        }
        b.typed(" typed", typed).typed(" answer", answerTyped)
        if (step is FirstLetterHold.Step.Wait) b.append(" until=").append(step.untilMs)
        write(b)
    }

    fun floor() {
        if (!on) return
        write(line("floor"))
    }

    fun holdStart() {
        if (!on) return
        write(line("hold").append(" what=start"))
    }

    fun holdCap() {
        if (!on) return
        write(line("hold").append(" what=cap"))
    }

    /** The first letter's wait ends with words; the next frame callback logs its frame time. Main thread. */
    fun show(typed: String, answerTyped: String, stale: Boolean) {
        if (!on) return
        val now = env.nanos()
        write(line("show", now).typed(" typed", typed).typed(" answer", answerTyped).append(" stale=").append(if (stale) 1 else 0))
        frameAfter(now)
    }

    /** The next frame callback logs its frame time, after something shown at [now] ([show], [slots]). Main thread. */
    private fun frameAfter(now: Long) {
        shownAt = now
        if (!framePosted) {
            framePosted = true
            env.postFrame(frame)
        }
    }

    /**
     * A glide's lift is handled at [handledMs] (uptime ms), its last sample at [upMs] ([NO_MS]: none): the
     * start of FrogKeyboardService.onGlideEnd. Returns its stamp, for [glideEnd] (0 with the trace off).
     */
    fun glideUp(upMs: Long, handledMs: Long): Long {
        if (!on) return 0L
        val now = env.nanos()
        val b = line("glideUp", now).append(" up=")
        if (upMs == NO_MS) b.append('-') else b.append(upMs)
        b.append(" handled=").append(handledMs).append(" lag=")
        if (upMs == NO_MS) b.append('-') else b.append(handledMs - upMs)
        write(b)
        return now
    }

    /** The lift's final decode, started at [startedAt] ([stamp]) with the thread's CPU at [cpuAt], gave [candidates] words. */
    fun glideDecode(startedAt: Long, cpuAt: Long, candidates: Int) {
        if (!on) return
        val now = env.nanos()
        write(line("glideDecode", now).ms(" ms", startedAt, now).ms(" cpu", cpuAt, env.threadCpuNanos()).append(" n=").append(candidates))
    }

    /** The text before the cursor at the lift came by [path] (mirror, editor or none), read from [startedAt] ([stamp]). */
    fun glideRead(path: String, startedAt: Long) {
        if (!on) return
        val now = env.nanos()
        write(line("glideRead", now).append(" path=").append(path).ms(" ms", startedAt, now))
    }

    /** onGlideEnd returns: wall from its [glideUp] stamp [startedAt], CPU from [cpuAt]. */
    fun glideEnd(startedAt: Long, cpuAt: Long) {
        if (!on) return
        val now = env.nanos()
        write(line("glideEnd", now).ms(" ms", startedAt, now).ms(" cpu", cpuAt, env.threadCpuNanos()))
    }

    /** A step of the strip's lone word ([what]: lifted, alone, alts or end) for [reason]. */
    fun lone(what: String, reason: String) {
        if (!on) return
        write(line("lone").append(" what=").append(what).append(" reason=").append(reason))
    }

    /**
     * The strip is given a glide's [slots] of [kind] ([SLOTS_LIVE], [SLOTS_ALONE], [SLOTS_ALTS]); the next
     * frame callback logs its frame time, as after [show]. Main thread.
     */
    fun slots(kind: String, slots: TextRules.StripSlots) {
        if (!on) return
        val now = env.nanos()
        var n = if (slots.emoji != null) 1 else 0
        for (w in slots.words) if (w.isNotEmpty()) n++
        write(line("slots", now).append(" kind=").append(kind).append(" n=").append(n))
        frameAfter(now)
    }

    /**
     * The overlay drew the glide trail from [startedAt] ([stamp]): [pieces] pieces into a layer of [area]
     * px². Logged only when it drew some ([pieces] above 0). Main thread.
     */
    fun trailDraw(startedAt: Long, pieces: Int, area: Float) {
        if (!on || pieces <= 0) return
        val now = env.nanos()
        write(line("trailDraw", now).ms(" ms", startedAt, now).append(" pieces=").append(pieces).append(" area=").append(area.toLong()))
    }

    /** onUpdateSelection returns, stamped at [startedAt] when it was to be traced (0: not traced). Main thread. */
    fun glideSel(startedAt: Long) {
        if (!on || startedAt == 0L) return
        val now = env.nanos()
        write(line("glideSel", now).ms(" ms", startedAt, now))
    }

    private fun line(event: String, now: Long = env.nanos(), remember: Boolean = true): StringBuilder {
        if (remember) lastEvent = event
        return StringBuilder(96).append("t=").append(now).append(" ev=").append(event)
    }

    private fun StringBuilder.id(id: Int): StringBuilder = append(" id=").append(id)

    private fun StringBuilder.typed(key: String, typed: String): StringBuilder {
        append(key).append('=')
        return if (logsText) append(typed) else append('#').append(typed.length)
    }

    /**
     * " key=<ms from [from] to [to]>" with two decimals, negative when [to] is earlier (a frame's vsync
     * before the show it follows); `-` when [from] was not stamped.
     */
    private fun StringBuilder.ms(key: String, from: Long, to: Long): StringBuilder {
        append(key).append('=')
        if (from == 0L) return append('-')
        val nanos = to - from
        if (nanos < 0) append('-')
        val hundredths = (kotlin.math.abs(nanos) + 5_000L) / 10_000L
        append(hundredths / 100).append('.')
        if (hundredths % 100 < 10) append('0')
        return append(hundredths % 100)
    }

    /** " key=<[nanos] as uptime ms>" with two decimals; `-` when [nanos] was not stamped. */
    private fun StringBuilder.uptime(key: String, nanos: Long): StringBuilder {
        append(key).append('=')
        if (nanos == 0L) return append('-')
        val hundredths = (nanos + 5_000L) / 10_000L
        append(hundredths / 100).append('.')
        if (hundredths % 100 < 10) append('0')
        return append(hundredths % 100)
    }

    private fun write(line: StringBuilder) = env.write(line.toString())
}
