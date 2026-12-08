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
