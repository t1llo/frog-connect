package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A letter's long-press panel is drawn one frame later than the frame after its long-press, as Gboard's is
 * (rec_accent_cursor r19c-r22d: Frog's panel came about a frame, 14-22 ms, before Gboard's), while the
 * long-press itself, its haptic, the finger's tracking over the panel and the choice its lift types stay
 * at [TouchConfig.LONG_PRESS_MS]. The long-pressed key's bubble stays until the panel's first frame, as the
 * overlay draws them ([PanelReveal] over a [PreviewTiming.Pool]), on a 60 Hz vsync clock.
 */
class PanelShowLagTest {
    private val lag = MoreKeysStyle.PANEL_SHOW_LAG_MS

    /** Vsyncs at 60 Hz (the first at or after each n * 1000 / 60 ms, as the frame clock reads them) from [from] on. */
    private fun vsyncs(from: Long, count: Int): List<Long> {
        val out = ArrayList<Long>()
        var n = (from * 60 + 999) / 1000
        while (out.size < count) {
            out += (n * 1000 + 59) / 60
            n++
        }
        return out
    }

    /** One long-press drawn frame by frame: per vsync, the pop-in step and the bubbles drawn. */
    private class Frames(val longPressAt: Long, count: Int, vsyncs: List<Long>, hideAt: Long = Long.MAX_VALUE) {
        val steps = ArrayList<Int>()
        val bubbles = ArrayList<Int>()
        val frames = vsyncs.take(count)
        val reveal = PanelReveal()

        init {
            val pool = PreviewTiming.Pool(4)
            val order = IntArray(4)
            // "e" down 300 ms before its long-press: its bubble held under pointer 0.
            pool.show(0, longPressAt - TouchConfig.LONG_PRESS_MS, keyId = 'e'.code, newTouch = true)
            // The long-press: the panel is shown, then the key's bubble hidden at once (KeyTouchMachine order).
            reveal.show(longPressAt, pointerId = 0)
            if (!reveal.keepsBubble(0, linger = false)) pool.release(0, longPressAt, linger = false)
            var hidden = false
            for (v in frames) {
                if (!hidden && v >= hideAt) {
                    reveal.close(pool, hideAt)
                    hidden = true
                }
                steps += if (reveal.isOpen) reveal.frame(v, pool, v) else NOT_OPEN
                bubbles += pool.drawOrder(v, order)
            }
        }
    }

    @Test fun thePanelShowsInTheFirstFrameAtLeast16msAfterTheLongPress() {
        // Every offset of the long-press to the vsync.
        for (t in 1_300L until 1_317L) {
            val vs = vsyncs(t + 1, 8)
            val f = Frames(t, 8, vs)
            val first = f.frames.indexOfFirst { it >= t + lag }
            for (i in f.frames.indices) {
                val what = "long-press at $t, frame at ${f.frames[i]}"
                if (i < first) {
                    assertEquals(what, MoreKeysStyle.POP_IN_HIDDEN, f.steps[i])
                    assertEquals(what, 1, f.bubbles[i])
                } else {
                    assertEquals(what, 0, f.bubbles[i])
                }
            }
            // The pop-in's four stages from there, one per drawn frame.
            assertEquals("long-press at $t", listOf(0, 1, 2, 3, 3), f.steps.subList(first, first + 5))
            // At 60 Hz exactly one frame is held back (only a long-press within 0.67 ms of the vsync before
            // the next one holds none).
            if (f.frames[0] < t + lag) assertEquals("long-press at $t", 1, first) else assertEquals(0, first)
        }
    }

    @Test fun theStepsFollowGboardsSizesFromTheRevealFrame() {
        val clock = MoreKeysStyle.PopInClock()
        clock.reset(shownAt = 1_300L)
        assertFalse(clock.isRevealed)
        assertEquals(MoreKeysStyle.POP_IN_HIDDEN, clock.frame(1_300L))
        assertEquals(MoreKeysStyle.POP_IN_HIDDEN, clock.frame(1_315L))
        assertFalse(clock.isRevealed)
        val s = listOf(1_317L, 1_333L, 1_350L, 1_367L).map { clock.frame(it) }
        assertTrue(clock.isRevealed)
        assertEquals(listOf(0.43f, 0.64f, 0.96f, 1f), s.map { MoreKeysStyle.popInScale(it) })
        assertEquals(listOf(0.4f, 0.6f, 0.94f, 1f), s.map { MoreKeysStyle.popInAlpha(it) })
        // A plain reset (no show time) draws in the next frame, as before.
        clock.reset()
        assertEquals(0, clock.frame(1_400L))
    }

    @Test fun popInMaxStillBoundsThePopInFromItsFirstDrawnFrame() {
        val clock = MoreKeysStyle.PopInClock()
        clock.reset(shownAt = 1_000L)
        assertEquals(MoreKeysStyle.POP_IN_HIDDEN, clock.frame(1_010L))
        // First drawn late (a stall): still the first step, full POP_IN_MAX_MS after that frame.
        assertEquals(0, clock.frame(1_100L))
        assertEquals(1, clock.frame(1_200L))
        assertEquals(MoreKeysStyle.POP_IN_STEPS, clock.frame(1_100L + MoreKeysStyle.POP_IN_MAX_MS))
    }

    @Test fun theLagIsOneFrameNotALongerLongPress() {
        assertEquals(16L, MoreKeysStyle.PANEL_SHOW_LAG_MS)
        assertEquals(300L, TouchConfig.LONG_PRESS_MS)
    }

    @Test fun hideMoreKeysBeforeTheRevealShowsNothing() {
        for (t in 1_300L until 1_317L) {
            val vs = vsyncs(t + 1, 6)
            val f = Frames(t, 6, vs, hideAt = t + 8)
            for (i in f.frames.indices) {
                val v = f.frames[i]
                if (v < t + 8) {
                    // Before the close: the key's bubble, no panel.
                    assertEquals("long-press at $t, frame at $v", MoreKeysStyle.POP_IN_HIDDEN, f.steps[i])
                    assertEquals("long-press at $t, frame at $v", 1, f.bubbles[i])
                } else {
                    // Closed before its reveal: neither the panel nor the bubble is ever drawn again.
                    assertEquals("long-press at $t, frame at $v", NOT_OPEN, f.steps[i])
                    assertEquals("long-press at $t, frame at $v", 0, f.bubbles[i])
                }
            }
            assertFalse(f.reveal.popIn.isRevealed)
        }
    }

    @Test fun onlyTheOwnersBubbleIsKeptAndOnlyUntilTheReveal() {
        val pool = PreviewTiming.Pool(4)
        val reveal = PanelReveal()
        // No panel open: nothing is kept.
        assertFalse(reveal.keepsBubble(0, linger = false))
        reveal.show(1_000L, pointerId = 0)
        assertTrue(reveal.isWaiting)
        // Another finger's bubble, or a lingering hide, goes as it would.
        assertFalse(reveal.keepsBubble(1, linger = false))
        assertFalse(reveal.keepsBubble(0, linger = true))
        pool.show(0, 700L, keyId = 'e'.code, newTouch = true)
        assertTrue(reveal.keepsBubble(0, linger = false))
        assertEquals(0, reveal.keptBubble)
        assertEquals(MoreKeysStyle.POP_IN_HIDDEN, reveal.frame(1_008L, pool, 1_008L))
        assertEquals(1, pool.visibleCount(1_008L))
        assertEquals(0, reveal.frame(1_017L, pool, 1_017L))
        assertEquals(0, pool.visibleCount(1_017L))
        assertEquals(PanelReveal.NO_POINTER, reveal.keptBubble)
        // Drawn now: a hide is no longer kept.
        assertFalse(reveal.isWaiting)
        assertFalse(reveal.keepsBubble(0, linger = false))
        assertFalse(reveal.close(pool, 1_100L))
        assertFalse(reveal.isOpen)
    }

    @Test fun theMachineShowsThePanelBeforeHidingTheBubbleAndKeepsItsTiming() {
        val board = RowKeys.standard()
        val log = ArrayList<String>()
        val out = object : RecordingOutput() {
            override fun showMoreKeys(pointer: Int, slot: Int, items: List<String>, panel: MoreKeysPanel) {
                super.showMoreKeys(pointer, slot, items, panel)
                log += "show:$pointer"
            }
            override fun hidePreview(pointer: Int, linger: Boolean) {
                log += "hide:$pointer:$linger"
            }
            override fun haptic(kind: TouchHaptic) {
                super.haptic(kind)
                log += "haptic:$kind"
            }
        }
        val machine = KeyTouchMachine(board, out, TouchConfig(density = 1f))
        val x = board.x(KeyType.CHAR, "e")
        machine.down(0, x, RowKeys.Y, 1_000L)
        assertEquals(1_000L + TouchConfig.LONG_PRESS_MS, machine.nextDeadline())
        machine.onTimer(1_000L + TouchConfig.LONG_PRESS_MS)
        // The long-press haptic and the panel at 300 ms, then the bubble's hide, which the view keeps until
        // the panel's first frame.
        assertEquals(listOf("haptic:LONG_PRESS", "show:0", "hide:0:false"), log)
        assertTrue(machine.isMoreKeysOpen)
        // Lifted 8 ms later, before the panel is drawn: the default choice is typed and the panel closes.
        machine.up(0, x, RowKeys.Y, 1_308L)
        assertEquals("choice:é", out.events.first { it.startsWith("choice:") })
        assertTrue(out.events.contains("hideMoreKeys"))
        assertFalse(machine.isMoreKeysOpen)
    }

    private companion object {
        const val NOT_OPEN = -99
    }
}
