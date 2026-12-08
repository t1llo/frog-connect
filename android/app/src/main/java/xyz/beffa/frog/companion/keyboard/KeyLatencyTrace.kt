package xyz.beffa.frog.companion.keyboard

import android.util.Log
import xyz.beffa.frog.companion.BuildConfig
import java.util.Arrays

/**
 * Debug builds only: how long a key takes from its touch-up being handled to its text being committed,
 * logged under the tag [TAG] as p50/p95/max over the last [LatencyRing.CAPACITY] keys, every [LOG_EVERY]
 * keys and when the keyboard closes. Gboard parity target: p95 ≤ 4 ms, max ≤ 8 ms on the lead's device
 * (`adb logcat -s FrogLatency`).
 *
 * The view stamps [keyUp] at the top of its pointer-up handling; [committed] after the text is in the
 * field (a letter, a mark or a Space) measures from that stamp and spends it, so one touch-up counts once.
 * A key going down ([keyDown]) drops a stamp no commit used (Shift, Delete, a glide that typed nothing).
 *
 * Every call is a no-op in release builds ([BuildConfig.DEBUG] is a constant there, so R8 drops the
 * bodies). In debug builds nothing is allocated per key: the ring is two int arrays made on the first
 * key, and only the log line every [LOG_EVERY] keys builds a string. Main thread only.
 */
object KeyLatencyTrace {
    const val TAG = "FrogLatency"
    const val LOG_EVERY = 25

    private var ring: LatencyRing? = null
    private var upAt = NO_STAMP

    /** [LatencyRing.added] at the last log line, so closing the keyboard twice logs once. */
    private var logged = 0L

    /** The view began handling a touch-up. */
    fun keyUp() {
        if (!BuildConfig.DEBUG) return
        upAt = System.nanoTime()
    }

    /** A key went down: a stamp no commit used is stale from here on. */
    fun keyDown() {
        if (!BuildConfig.DEBUG) return
        upAt = NO_STAMP
    }

    /** The text of the key whose touch-up was stamped is now committed. */
    fun committed() {
        if (!BuildConfig.DEBUG) return
        val at = upAt
        if (at == NO_STAMP) return
        upAt = NO_STAMP
        val r = ring ?: LatencyRing().also { ring = it }
        r.add(((System.nanoTime() - at) / 1_000L).toInt())
        if (r.added - logged >= LOG_EVERY) log(r)
    }

    /** The keyboard closed: logs what was measured since the last log. */
    fun flush() {
        if (!BuildConfig.DEBUG) return
        val r = ring ?: return
        if (r.added != logged) log(r)
    }

    private fun log(r: LatencyRing) {
        logged = r.added
        Log.d(TAG, r.summary())
    }

    private const val NO_STAMP = Long.MIN_VALUE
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
