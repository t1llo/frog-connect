package xyz.beffa.frog.companion.keyboard

import android.os.Build
import android.util.Log
import android.view.MotionEvent
import xyz.beffa.frog.companion.BuildConfig
import java.util.Arrays

/**
 * Debug builds only: how long a key takes from its touch-up being handled to its text being committed,
 * how long each touch-down and touch-up waited before the view began handling it (dispatch lag: the
 * handler's start against the event's own time) and how long the view's handler then took, logged under
 * the tag [TAG] as p50/p95/max over the last [LatencyRing.CAPACITY] samples of each, every [LOG_EVERY]
 * keys and when the keyboard closes (`adb logcat -s FrogLatency`). Gboard parity target for the commit:
 * p95 ≤ 4 ms, max ≤ 8 ms on the lead's device. A dispatch lag past a frame says the main thread was busy
 * with something else when the touch came (an editor sharing the process, a long rebuild). The
 * bookkeeping is [KeyLatencyRecorder]'s.
 *
 * Every call is a no-op in release builds ([BuildConfig.DEBUG] is a constant there, so R8 drops the
 * bodies). In debug builds nothing is allocated per key or per touch event, and only the log line every
 * [LOG_EVERY] keys builds a string. Main thread only.
 */
object KeyLatencyTrace {
    const val TAG = "FrogLatency"
    const val LOG_EVERY = 25

    private var recorder: KeyLatencyRecorder? = null

    private fun recorder(): KeyLatencyRecorder =
        recorder ?: KeyLatencyRecorder({ System.nanoTime() }, LOG_EVERY) { Log.d(TAG, it.summary()) }.also { recorder = it }

    /**
     * The view's onTouchEvent began handling [event]. Downs and ups are timed (their dispatch lag now,
     * their handler at [touchEnd]); moves and cancels are not. [System.nanoTime] and the event's time
     * are both on the monotonic uptime clock.
     */
    fun touchStart(event: MotionEvent) {
        if (!BuildConfig.DEBUG) return
        val kind = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> KeyLatencyRecorder.TOUCH_DOWN
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> KeyLatencyRecorder.TOUCH_UP
            else -> KeyLatencyRecorder.TOUCH_OTHER
        }
        val eventNanos = if (Build.VERSION.SDK_INT >= 34) event.eventTimeNanos else event.eventTime * 1_000_000L
        recorder().touchStart(kind, eventNanos)
    }

    /** The view's onTouchEvent is returning. */
    fun touchEnd() {
        if (!BuildConfig.DEBUG) return
        recorder?.touchEnd()
    }

    /** The view began handling a touch-up. */
    fun keyUp() {
        if (!BuildConfig.DEBUG) return
        recorder().keyUp()
    }

    /** The view finished handling a touch-up: a commit after this is not that key's. */
    fun keyUpDone() {
        if (!BuildConfig.DEBUG) return
        recorder?.keyUpDone()
    }

    /** A key went down. */
    fun keyDown() {
        if (!BuildConfig.DEBUG) return
        recorder?.keyUpDone()
    }

    /** The text of the key whose touch-up is being handled is now committed. */
    fun committed() {
        if (!BuildConfig.DEBUG) return
        recorder?.committed()
    }

    /** The keyboard closed: logs what was measured since the last log. */
    fun flush() {
        if (!BuildConfig.DEBUG) return
        recorder?.flush()
    }
}

/**
 * The bookkeeping of [KeyLatencyTrace], pure: [keyUp] stamps the start of a touch-up's handling, [committed]
 * measures from that stamp and spends it (one touch-up counts once), and [keyUpDone] drops it when the
 * touch-up's handling ends, so text committed later by anything else (a strip pick, a late correction, a
 * clip) is never measured from a key that committed nothing (Shift, a Delete tap, the end of a cursor drag).
 * [touchStart] and [touchEnd] bracket the view's handling of one touch event: a down's or an up's dispatch
 * lag ([downLag], [upLag]) and handler time ([downHandler], [upHandler]). [log] gets the recorder every
 * [logEvery] commits or touch-ups and at [flush]. Allocates nothing per key.
 */
class KeyLatencyRecorder(private val clock: NanoClock, private val logEvery: Int, private val log: (KeyLatencyRecorder) -> Unit) {
    /** Nanoseconds, allocation-free. */
    fun interface NanoClock {
        fun nanos(): Long
    }

    /** A touch-up's handling started to its key's text committed. */
    val commits = LatencyRing()

    /** A touch-down's event time to the view's handler starting. */
    val downLag = LatencyRing()

    /** A touch-up's event time to the view's handler starting. */
    val upLag = LatencyRing()

    /** The view's handler for a touch-down, start to return. */
    val downHandler = LatencyRing()

    /** The view's handler for a touch-up, start to return (the key's commit and strip request included). */
    val upHandler = LatencyRing()

    private var upAt = NO_STAMP
    private var touchAt = NO_STAMP
    private var touchKind = TOUCH_OTHER

    /** Counts at the last log, so closing the keyboard twice logs once. */
    private var loggedCommits = 0L
    private var loggedUps = 0L
    private var loggedTouches = 0L

    fun keyUp() {
        upAt = clock.nanos()
    }

    fun keyUpDone() {
        upAt = NO_STAMP
    }

    fun committed() {
        val at = upAt
        if (at == NO_STAMP) return
        upAt = NO_STAMP
        commits.add(micros(clock.nanos() - at))
        if (commits.added - loggedCommits >= logEvery) flush()
    }

    /**
     * The view began handling a touch event of [kind] ([TOUCH_DOWN], [TOUCH_UP], or [TOUCH_OTHER], which is
     * not timed) whose own time is [eventNanos] on [clock]'s timeline.
     */
    fun touchStart(kind: Int, eventNanos: Long) {
        if (kind != TOUCH_DOWN && kind != TOUCH_UP) {
            touchAt = NO_STAMP
            return
        }
        val now = clock.nanos()
        touchKind = kind
        touchAt = now
        (if (kind == TOUCH_DOWN) downLag else upLag).add(micros(now - eventNanos))
    }

    /** The view is returning from the touch event [touchStart] stamped (nothing when it was not timed). */
    fun touchEnd() {
        val at = touchAt
        if (at == NO_STAMP) return
        touchAt = NO_STAMP
        if (touchKind == TOUCH_DOWN) {
            downHandler.add(micros(clock.nanos() - at))
        } else {
            upHandler.add(micros(clock.nanos() - at))
            if (upHandler.added - loggedUps >= logEvery) flush()
        }
    }

    fun flush() {
        val touches = downLag.added + upLag.added + downHandler.added + upHandler.added
        if (commits.added == loggedCommits && touches == loggedTouches) return
        loggedCommits = commits.added
        loggedUps = upHandler.added
        loggedTouches = touches
        log(this)
    }

    /**
     * "up-to-commit keys=N of M p50=…ms p95=…ms max=…ms | lag down n=… p50=… up n=… p50=… | handler down
     * n=… p50=… up n=… p50=…", each over its kept samples. Builds a string: for a log line, not per key.
     */
    fun summary(): String =
        "up-to-commit ${commits.summary()} | lag down ${downLag.stats()} up ${upLag.stats()}" +
            " | handler down ${downHandler.stats()} up ${upHandler.stats()}"

    /** Microseconds, never below 0 (a clock read before the event's stamp) and within an Int. */
    private fun micros(nanos: Long): Int = (nanos / 1_000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    companion object {
        /** [touchStart]'s kinds: a move or a cancel, a touch-down (first finger or another), a touch-up. */
        const val TOUCH_OTHER = 0
        const val TOUCH_DOWN = 1
        const val TOUCH_UP = 2

        private const val NO_STAMP = Long.MIN_VALUE
    }
}

/**
 * The last [CAPACITY] key latencies in microseconds, with their percentiles. Allocates only when made.
 */
class LatencyRing {
    private val samples = IntArray(CAPACITY)
    private val sorted = IntArray(CAPACITY)

    /** Samples added in all; the ring keeps the last [CAPACITY]. */
    var added = 0L
        private set

    val size: Int get() = if (added < CAPACITY) added.toInt() else CAPACITY

    fun add(micros: Int) {
        samples[(added % CAPACITY).toInt()] = micros
        added++
    }

    /**
     * The [p]th percentile (0..100) of the kept samples in microseconds by nearest rank, or 0 when empty.
     * Sorts a copy of the samples: call it for a log line, not per key.
     */
    fun percentile(p: Int): Int {
        val n = size
        if (n == 0) return 0
        System.arraycopy(samples, 0, sorted, 0, n)
        Arrays.sort(sorted, 0, n)
        val rank = ((p.coerceIn(0, 100) * n + 99) / 100).coerceIn(1, n)
        return sorted[rank - 1]
    }

    fun max(): Int {
        var m = 0
        for (i in 0 until size) if (samples[i] > m) m = samples[i]
        return m
    }

    /** "keys=N of M p50=…ms p95=…ms max=…ms" over the kept samples. */
    fun summary(): String = "keys=$size of $added p50=${ms(percentile(50))}ms p95=${ms(percentile(95))}ms max=${ms(max())}ms"

    /** "n=N p50=…ms p95=…ms max=…ms" over the kept samples. */
    fun stats(): String = "n=$size p50=${ms(percentile(50))}ms p95=${ms(percentile(95))}ms max=${ms(max())}ms"

    private fun ms(micros: Int): String {
        val tenths = (micros + 50) / 100
        return "${tenths / 10}.${tenths % 10}"
    }

    companion object {
        const val CAPACITY = 256
    }
}
