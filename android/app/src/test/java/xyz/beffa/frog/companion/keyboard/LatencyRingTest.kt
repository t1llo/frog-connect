package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/** The debug key-latency ring behind [KeyLatencyTrace]. */
class LatencyRingTest {
    @Test fun emptyRingSaysZero() {
        val ring = LatencyRing()
        assertEquals(0, ring.percentile(50))
        assertEquals(0, ring.max())
        assertEquals("keys=0 of 0 p50=0.0ms p95=0.0ms max=0.0ms", ring.summary())
    }

    @Test fun percentilesByNearestRank() {
        val ring = LatencyRing()
        // 1..100 ms in microseconds, shuffled.
        for (i in (1..100).shuffled(java.util.Random(7))) ring.add(i * 1_000)
        assertEquals(50_000, ring.percentile(50))
        assertEquals(95_000, ring.percentile(95))
        assertEquals(100_000, ring.percentile(100))
        assertEquals(1_000, ring.percentile(0))
        assertEquals(100_000, ring.max())
        assertEquals("keys=100 of 100 p50=50.0ms p95=95.0ms max=100.0ms", ring.summary())
    }

    @Test fun keepsTheLastKeysOnly() {
        val ring = LatencyRing()
        repeat(LatencyRing.CAPACITY) { ring.add(9_000) }
        repeat(LatencyRing.CAPACITY) { ring.add(1_250) }
        assertEquals(LatencyRing.CAPACITY, ring.size)
        assertEquals(2L * LatencyRing.CAPACITY, ring.added)
        assertEquals(1_250, ring.max())
        assertEquals("keys=256 of 512 p50=1.3ms p95=1.3ms max=1.3ms", ring.summary())
    }

    @Test fun aPercentileLeavesTheSamplesInOrder() {
        val ring = LatencyRing()
        for (v in intArrayOf(5, 1, 4, 2, 3)) ring.add(v * 100)
        assertEquals(300, ring.percentile(50))
        // The ring is still in arrival order: the next overwrite takes the oldest, not the smallest.
        repeat(LatencyRing.CAPACITY - 5) { ring.add(100) }
        ring.add(100)
        assertEquals(400, ring.max())
    }
}

/** [KeyLatencyRecorder]: which commits count as a key's, and when it logs. */
class KeyLatencyRecorderTest {
    private var now = 0L
    private val logs = ArrayList<String>()
    private val recorder = KeyLatencyRecorder({ now }, logEvery = 3) { logs += it.commits.summary() }

    private fun key(upToCommitMicros: Long) {
        recorder.keyUp()
        now += upToCommitMicros * 1_000
        recorder.committed()
        recorder.keyUpDone()
    }

    @Test fun aCommitInsideTheTouchUpCountsOnce() {
        recorder.keyUp()
        now += 2_000_000
        recorder.committed()
        recorder.committed()
        recorder.keyUpDone()
        recorder.flush()
        assertEquals(listOf("keys=1 of 1 p50=2.0ms p95=2.0ms max=2.0ms"), logs)
    }

    /** Shift or a Delete tap commits nothing; a strip pick seconds later is not measured from it. */
    @Test fun aCommitAfterTheTouchUpWasHandledIsNotAKeys() {
        recorder.keyUp()
        recorder.keyUpDone()
        now += 3_000_000_000
        recorder.committed()
        recorder.flush()
        assertEquals(emptyList<String>(), logs)
    }

    @Test fun logsEveryFewKeysAndOnceAtTheEnd() {
        key(1_000)
        key(2_000)
        assertEquals(0, logs.size)
        key(3_000)
        assertEquals(listOf("keys=3 of 3 p50=2.0ms p95=3.0ms max=3.0ms"), logs)
        recorder.flush()
        assertEquals(1, logs.size)
        key(4_000)
        recorder.flush()
        recorder.flush()
        assertEquals(2, logs.size)
    }
}

/** [KeyLatencyRecorder]'s dispatch lag and handler time per touch-down and touch-up. */
class TouchTimingRecorderTest {
    private var now = 0L
    private val logs = ArrayList<String>()
    private val recorder = KeyLatencyRecorder({ now }, logEvery = 3) { logs += it.summary() }

    /** A touch of [kind] stamped [lagMs] before the view's handler starts, which then takes [handlerMs]. */
    private fun touch(kind: Int, lagMs: Long, handlerMs: Long) {
        recorder.touchStart(kind, now - lagMs * 1_000_000)
        now += handlerMs * 1_000_000
        recorder.touchEnd()
    }

    @Test fun downsAndUpsAreTimedApart() {
        touch(KeyLatencyRecorder.TOUCH_DOWN, lagMs = 2, handlerMs = 1)
        touch(KeyLatencyRecorder.TOUCH_UP, lagMs = 20, handlerMs = 5)
        assertEquals(2_000, recorder.downLag.max())
        assertEquals(1_000, recorder.downHandler.max())
        assertEquals(20_000, recorder.upLag.max())
        assertEquals(5_000, recorder.upHandler.max())
        assertEquals(1L, recorder.downLag.added)
        assertEquals(1L, recorder.upHandler.added)
    }

    @Test fun movesAndCancelsAreNotTimed() {
        touch(KeyLatencyRecorder.TOUCH_OTHER, lagMs = 40, handlerMs = 9)
        recorder.touchEnd()
        assertEquals(0L, recorder.downLag.added + recorder.upLag.added + recorder.downHandler.added + recorder.upHandler.added)
        // A down whose handler threw never reached touchEnd: the next event's start replaces its stamp.
        recorder.touchStart(KeyLatencyRecorder.TOUCH_DOWN, now)
        touch(KeyLatencyRecorder.TOUCH_OTHER, lagMs = 0, handlerMs = 3)
        assertEquals(1L, recorder.downLag.added)
        assertEquals(0L, recorder.downHandler.added)
    }

    @Test fun anEventStampedAfterTheHandlerStartsCountsAsNoLag() {
        recorder.touchStart(KeyLatencyRecorder.TOUCH_UP, now + 1_000_000)
        recorder.touchEnd()
        assertEquals(0, recorder.upLag.max())
        assertEquals(1L, recorder.upLag.added)
    }

    @Test fun theKeysCommitIsMeasuredInsideItsUpHandler() {
        recorder.touchStart(KeyLatencyRecorder.TOUCH_UP, now - 1_000_000)
        recorder.keyUp()
        now += 700_000
        recorder.committed()
        now += 2_300_000
        recorder.keyUpDone()
        recorder.touchEnd()
        assertEquals(700, recorder.commits.max())
        assertEquals(3_000, recorder.upHandler.max())
        assertEquals(1_000, recorder.upLag.max())
    }

    @Test fun logsEveryFewUpsWithoutCommitsAndOnceAtTheEnd() {
        // Delete taps commit nothing: the touch timings still log every few keys.
        repeat(2) {
            touch(KeyLatencyRecorder.TOUCH_DOWN, lagMs = 1, handlerMs = 1)
            touch(KeyLatencyRecorder.TOUCH_UP, lagMs = 2, handlerMs = 3)
        }
        assertEquals(0, logs.size)
        touch(KeyLatencyRecorder.TOUCH_DOWN, lagMs = 1, handlerMs = 1)
        touch(KeyLatencyRecorder.TOUCH_UP, lagMs = 2, handlerMs = 3)
        assertEquals(
            listOf(
                "up-to-commit keys=0 of 0 p50=0.0ms p95=0.0ms max=0.0ms" +
                    " | lag down n=3 p50=1.0ms p95=1.0ms max=1.0ms up n=3 p50=2.0ms p95=2.0ms max=2.0ms" +
                    " | handler down n=3 p50=1.0ms p95=1.0ms max=1.0ms up n=3 p50=3.0ms p95=3.0ms max=3.0ms",
            ),
            logs,
        )
        recorder.flush()
        assertEquals(1, logs.size)
        // A down alone is new since the log: closing the keyboard logs it, once.
        touch(KeyLatencyRecorder.TOUCH_DOWN, lagMs = 1, handlerMs = 1)
        recorder.flush()
        recorder.flush()
        assertEquals(2, logs.size)
    }

    @Test fun aKeysCommitAndItsUpLogOnce() {
        // The third key's commit logs; its up handler, ending right after, does not log again.
        repeat(3) {
            recorder.touchStart(KeyLatencyRecorder.TOUCH_UP, now)
            recorder.keyUp()
            now += 1_000_000
            recorder.committed()
            recorder.keyUpDone()
            recorder.touchEnd()
        }
        assertEquals(1, logs.size)
        recorder.flush()
        // The third up's handler time came after that log: it is new, so the close logs it.
        assertEquals(2, logs.size)
        recorder.flush()
        assertEquals(2, logs.size)
    }
}
