package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LiveGate] is recording_metrics.py's live-word gate: fed the r21c rec_glide recordings' live-word states
 * (metrics.json `live_states`: frame time, whether the frame shows a new live word) and each stroke's
 * window (from its touch, the first key-preview frame, to the last trail growth or the frame before the
 * alternatives, as analyse_glide hands them to live_holds), it gives back metrics.txt's rows and verdicts
 * character for character. The replays in GlideLiveCadenceTest judge Frog's live words through it.
 */
class LiveGateTest {
    private class Recording(val states: List<LiveGate.State>, val windows: List<Pair<Double, Double>>) {
        val holds: List<LiveGate.Holds> get() = windows.map { (t0, t1) -> LiveGate.liveHolds(states, t0, t1) }
    }

    /** States from their frame times; `t to false` for a frame that shows no new live word. */
    private fun states(vararg s: Any): List<LiveGate.State> = s.map {
        @Suppress("UNCHECKED_CAST")
        if (it is Pair<*, *>) LiveGate.State(it.first as Double, it.second as Boolean) else LiveGate.State(it as Double)
    }

    // r21c rec_glide (SP/p22/metrics/metrics.json), stroke 1 'hello', stroke 2 'world'.
    private val gboardLight = Recording(
        states(0.0 to false, 2.087144, 2.212922, 2.299878, 2.703589, 2.7215, 2.791178, 3.411644 to false, 3.439344 to false, 3.498467, 3.615, 3.723078, 3.836989, 3.952222, 4.099956, 4.165756),
        windows = listOf(1.964256 to 2.765911, 3.374578 to 4.122133),
    )
    private val frogLight = Recording(
        states(0.0 to false, 1.997144, 2.1756, 2.317744, 2.601878, 2.663156, 3.443311, 3.600989, 3.703589, 3.902467, 4.088144),
        windows = listOf(1.925011 to 2.601878, 3.329778 to 4.071578),
    )
    private val gboardDark = Recording(
        states(0.0 to false, 1.988556, 2.065, 2.216244, 2.312378, 2.6341, 2.665878, 3.398622, 3.515167, 3.619933, 3.728011, 3.849222, 3.989378 to false, 4.090922),
        windows = listOf(1.906711 to 2.6341, 3.288022 to 4.062989),
    )
    private val frogDark = Recording(
        states(0.0 to false, 2.100422, 2.299789, 2.468378, 2.747911, 2.783911, 3.446656 to false, 3.491244 to false, 3.533311, 3.6957, 3.826167, 4.131689, 4.205344),
        windows = listOf(2.018844 to 2.747911, 3.429767 to 4.131689),
    )

    /** metrics.txt's rec_glide table rows for the four recordings, in its column order. */
    @Test fun theTableRowsAreMetricsTxts() {
        val columns = listOf(gboardLight, frogLight, gboardDark, frogDark)
        val rows = (0..1).map { k ->
            columns.joinToString(" | ") { LiveGate.changesCell(it.holds[k]) } to columns.joinToString(" | ") { LiveGate.gapHoldCell(it.holds[k]) }
        }
        assertEquals("123 249 336 739 757 | 72 251 393 677 | 82 158 310 406 727 | 82 281 450 729", rows[0].first)
        assertEquals("18 / 404 @336 | 142 / 284 @393 | 76 / 322 @406 | 169 / 280 @450", rows[0].second)
        assertEquals("124 240 349 462 578 725 | 114 271 374 573 | 111 227 332 440 561 | 104 266 396 702", rows[1].first)
        assertEquals("108 / 148 @578 | 103 / 199 @374 | 105 / 140 @561 | 130 / 306 @396", rows[1].second)
    }

    @Test fun theVerdictsAreMetricsTxts() {
        val (holdL, holdOkL) = LiveGate.liveHoldLine("light", gboardLight.holds, frogLight.holds)
        assertEquals(
            "LIVE HOLD (light): longest hold Gboard 404/148, Frog 284/199 ms; shortest gap Gboard 18/108, Frog 142/103 ms " +
                "(gate: Frog's longest <= Gboard's longest + 17 = 421, shortest gap >= min(79, Gboard's shortest) = 17): pass",
            holdL,
        )
        assertTrue(holdOkL)
        val (changesL, changesOkL) = LiveGate.liveChangesLine("light", gboardLight.holds, frogLight.holds)
        assertEquals(
            "LIVE CHANGES (light): stroke 1 Gboard 5 (first 123), Frog 4 (first 72); stroke 2 Gboard 6 (first 124), Frog 4 (first 114) " +
                "ms from the touch (gate: Frog's changes before the lift >= Gboard's - 1, its first within 17 ms of Gboard's): FAIL",
            changesL,
        )
        assertFalse(changesOkL)
        val (holdD, holdOkD) = LiveGate.liveHoldLine("dark", gboardDark.holds, frogDark.holds)
        assertEquals(
            "LIVE HOLD (dark): longest hold Gboard 322/140, Frog 280/306 ms; shortest gap Gboard 76/105, Frog 169/130 ms " +
                "(gate: Frog's longest <= Gboard's longest + 17 = 339, shortest gap >= min(79, Gboard's shortest) = 76): pass",
            holdD,
        )
        assertTrue(holdOkD)
        val (changesD, changesOkD) = LiveGate.liveChangesLine("dark", gboardDark.holds, frogDark.holds)
        assertEquals(
            "LIVE CHANGES (dark): stroke 1 Gboard 5 (first 82), Frog 4 (first 82); stroke 2 Gboard 5 (first 111), Frog 4 (first 104) " +
                "ms from the touch (gate: Frog's changes before the lift >= Gboard's - 1, its first within 17 ms of Gboard's): pass",
            changesD,
        )
        assertTrue(changesOkD)
    }

    /**
     * r23c ([GlideTimingReference.R23c]): Frog's recorded dark stroke 1 has the 4-letter prefix of hello 70
     * ms after "hey" (373 and 443 ms from the touch), under LIVE HOLD's 79 ms gap; Gboard's shortest gap
     * on r23c is longer, so the gate is 79. GlideLiveCadenceTest.r23cReplaysShowHelloAtTheLDwell holds
     * the r24 replays to it.
     */
    @Test fun r23cDarkStroke1sRecordedGapIsUnderTheGate() {
        val s = GlideTimingReference.R23c.STROKES.first { it.word == "hello" && it.dark }
        val recorded = LiveGate.liveHolds(s.frogMs.map { LiveGate.State(it / 1000.0) }, 0.0, s.frogMs.last() / 1000.0)
        assertEquals(70.0, recorded.minGapMs!!, 1e-6)
        assertTrue(recorded.minGapMs!! < s.gapGate)
        assertEquals(LiveGate.CHANGE_MIN_MS, s.gapGate, 0.0)
    }

    /** The rules the port keeps: only live states change, a hold ends at the next state or the window's end, none before the first change. */
    @Test fun holdsEndAtTheNextStateLiveOrNot() {
        val s = states(0.9, 1.1, 1.3 to false, 1.4, 2.0)
        val h = LiveGate.liveHolds(s, 1.0, 1.8)
        // 0.9 is before the window; 1.3 is no change but ends 1.1's hold; 2.0 is after it.
        assertEquals(listOf(100.0, 400.0), h.changesMs.map { Math.round(it).toDouble() })
        assertEquals(300.0, h.minGapMs!!, 1e-6)
        // 1.4 holds to the window's end (400 ms), longer than 1.1's 200.
        assertEquals(400.0, h.longestHoldMs!!, 1e-6)
        assertEquals(400.0, h.longestHoldAtMs!!, 1e-6)
        assertEquals(null, LiveGate.liveHolds(emptyList(), 0.0, 1.0).longestHoldMs)
        assertEquals("-", LiveGate.f0(null))
        // Python rounds the binary value half to even: 0.5 -> 0, 2.5 -> 2, 17.911 -> 18.
        assertEquals(listOf("0", "2", "18"), listOf(0.5, 2.5, 17.911).map { LiveGate.f0(it) })
    }
}
