package xyz.beffa.frog.companion.keyboard

import android.util.Log
import xyz.beffa.frog.companion.BuildConfig
import java.util.Arrays

/**
 * Debug builds only: how long a key takes from its touch-up being handled to its text being committed,
 * logged under the tag [TAG] as p50/p95/max over the last [LatencyRing.CAPACITY] keys, every [LOG_EVERY]
 * keys and when the keyboard closes. Gboard parity target: p95 ≤ 4 ms, max ≤ 8 ms on the lead's device
 * (`adb logcat -s FrogLatency`). The bookkeeping is [KeyLatencyRecorder]'s.
 *
 * Every call is a no-op in release builds ([BuildConfig.DEBUG] is a constant there, so R8 drops the
 * bodies). In debug builds nothing is allocated per key, and only the log line every [LOG_EVERY] keys
 * builds a string. Main thread only.
 */
object KeyLatencyTrace {
    const val TAG = "FrogLatency"
    const val LOG_EVERY = 25

    private var recorder: KeyLatencyRecorder? = null

    private fun recorder(): KeyLatencyRecorder =
        recorder ?: KeyLatencyRecorder({ System.nanoTime() }, LOG_EVERY) { Log.d(TAG, it.summary()) }.also { recorder = it }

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
 * [log] gets the ring every [logEvery] samples and at [flush]. Allocates nothing per key.
 */
class KeyLatencyRecorder(private val clock: NanoClock, private val logEvery: Int, private val log: (LatencyRing) -> Unit) {
    /** Nanoseconds, allocation-free. */
    fun interface NanoClock {
        fun nanos(): Long
    }

    private val ring = LatencyRing()
    private var upAt = NO_STAMP

    /** [LatencyRing.added] at the last log, so closing the keyboard twice logs once. */
    private var logged = 0L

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
        ring.add(((clock.nanos() - at) / 1_000L).toInt())
        if (ring.added - logged >= logEvery) flush()
    }

    fun flush() {
        if (ring.added == logged) return
        logged = ring.added
        log(ring)
    }

    private companion object {
        const val NO_STAMP = Long.MIN_VALUE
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

    /** "keys=N p50=…ms p95=…ms max=…ms" over the kept samples. */
    fun summary(): String =
        "keys=$size of $added p50=${ms(percentile(50))}ms p95=${ms(percentile(95))}ms max=${ms(max())}ms"

    private fun ms(micros: Int): String {
        val tenths = (micros + 50) / 100
        return "${tenths / 10}.${tenths % 10}"
    }

    companion object {
        const val CAPACITY = 256
    }
}
