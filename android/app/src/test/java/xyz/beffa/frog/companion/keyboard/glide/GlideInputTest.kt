package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideInput
import xyz.beffa.frog.companion.keyboard.GlideStroke
import xyz.beffa.frog.companion.keyboard.GlideTrail
import xyz.beffa.frog.companion.keyboard.ShiftState

/** [GlideInput]'s touch state machine, fed samples the way KeyboardView feeds it MotionEvents. */
class GlideInputTest {
    private val kb = GlideTestKit.keyboard()

    private class Revert(val pointerId: Int, val x: Float, val y: Float, val retarget: Boolean)

    private inner class FakeHost : GlideInput.Host {
        val started = ArrayList<Int>()
        val reverted = ArrayList<Revert>()
        /** Where the not yet shown glide's preview was sent, in order. */
        val followed = ArrayList<Float>()
        /** When each glide showed (the test clock), and how often a trail was asked for. */
        val shownAt = ArrayList<Long>()
        var trails = 0
        val timer = GlideTestKit.GlideTimer()
        var now = 0L
        override var shift = ShiftState.OFF
        override fun glideKeyboard(): GlideKeyboard? = kb
        override fun onGlideStarted(pointerId: Int) { started.add(pointerId) }
        override fun onGlideFollow(pointerId: Int, x: Float, y: Float) { followed.add(x) }
        override fun onGlideShown(pointerId: Int) { shownAt.add(now) }
        override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
        override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) { reverted.add(Revert(pointerId, x, y, retarget)) }
        override fun glideTrail(offset: FloatArray): GlideTrail? {
            trails++
            return null
        }
        override fun invalidateTrail() = Unit
    }

    private class FakeListener(var typesWord: Boolean = true) : GlideInput.Listener {
        var starts = 0
        var shows = 0
        var cancels = 0
        val ended = ArrayList<GlideStroke>()
        val updates = ArrayList<Int>()
        override fun onGlideStart() { starts++ }
        override fun onGlideShown() { shows++ }
        override fun onGlideUpdate(stroke: GlideStroke) { updates.add(stroke.size) }
        override fun onGlideEnd(stroke: GlideStroke): Boolean {
            ended.add(stroke)
            return typesWord
        }
        override fun onGlideCancel() { cancels++ }
    }

    private val host = FakeHost()
    private val listener = FakeListener()
    private val glide = GlideInput(host).also {
        it.listener = listener
        it.enabled = true
    }

    private fun cx(c: Char) = kb.centerX[kb.indexOf(c)]
    private fun cy(c: Char) = kb.centerY[kb.indexOf(c)]

    /** Runs the glide's timer up to [t], as the view's handler would before an event at [t]. */
    private fun clock(t: Long) {
        while (host.timer.at != GlideInput.NO_TIMER && host.timer.at <= t) {
            host.now = host.timer.at
            host.timer.runUntil(glide, host.now)
        }
        host.now = t
    }

    /** One move event with a single sample; returns what the view would get (true: the glide owns it). */
    private fun moveTo(id: Int, x: Float, y: Float, t: Long, blocked: Boolean = false): Boolean {
        clock(t)
        if (!glide.startMove(id, blocked)) return false
        glide.sample(x, y, t)
        return glide.finishMove(t)
    }

    /** Slides pointer [id] in a straight line to ([x], [y]) over [ms], 8 ms a sample; returns the end time. */
    private fun slide(id: Int, fromX: Float, fromY: Float, x: Float, y: Float, start: Long, ms: Long): Long {
        var t = start
        while (t < start + ms) {
            t += 8
            val f = ((t - start).toFloat() / ms).coerceAtMost(1f)
            moveTo(id, fromX + (x - fromX) * f, fromY + (y - fromY) * f, t)
        }
        return t
    }

    @Test fun aQuickTraceAcrossKeysGlidesAndTypesItsWord() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        var t = slide(1, cx('h'), cy('h'), cx('e'), cy('e'), 0L, 120)
        t = slide(1, cx('e'), cy('e'), cx('l'), cy('l'), t, 150)
        assertTrue(glide.isGliding)
        assertEquals(listOf(1), host.started)
        assertEquals(1, listener.starts)
        assertTrue(glide.up(1, cx('l'), cy('l'), t + 8))
        assertFalse(glide.isGliding)
        assertEquals(1, listener.ended.size)
        assertTrue(listener.ended[0].size > 5)
        assertTrue(host.reverted.isEmpty())
    }

    @Test fun aGlideThatNeverLeavesItsKeyIsHandedBackAsATap() {
        // Down near g's left edge, a quick roll to just right of its centre: far enough to start a
        // glide, never out of g. The view gets the touch back and types g.
        val x0 = cx('g') - kb.keyWidth * 0.45f
        glide.down(1, x0, cy('g'), 0L, letterKey = true)
        val t = slide(1, x0, cy('g'), cx('g') + kb.keyWidth * 0.15f, cy('g'), 0L, 40)
        assertTrue(glide.isGliding)
        assertFalse(glide.up(1, cx('g') + kb.keyWidth * 0.15f, cy('g'), t + 8))
        assertEquals(1, listener.cancels)
        assertTrue(listener.ended.isEmpty())
        assertEquals(1, host.reverted.size)
        assertFalse(host.reverted[0].retarget)
    }

    @Test fun aShortSlideWithNoWordTypesTheKeyItEndsOn() {
        listener.typesWord = false
        glide.down(1, cx('q'), cy('q'), 0L, letterKey = true)
        val t = slide(1, cx('q'), cy('q'), cx('w'), cy('w'), 0L, 150)
        assertTrue(glide.isGliding)
        assertFalse(glide.up(1, cx('w'), cy('w'), t + 8))
        assertEquals(1, listener.ended.size)
        val r = host.reverted.single()
        assertEquals(1, r.pointerId)
        assertTrue(r.retarget)
        assertEquals(cx('w'), r.x, 0.01f)
    }

    @Test fun aLongStrokeWithNoWordTypesNothing() {
        listener.typesWord = false
        glide.down(1, cx('q'), cy('q'), 0L, letterKey = true)
        val t = slide(1, cx('q'), cy('q'), cx('p'), cy('p'), 0L, 400)
        assertTrue(glide.up(1, cx('p'), cy('p'), t + 8))
        assertTrue(host.reverted.isEmpty())
    }

    @Test fun aLongPressedTouchNeverGlides() {
        glide.down(1, cx('e'), cy('e'), 0L, letterKey = true)
        // The long-press popup is up: the view reports the touch as blocked from then on.
        assertFalse(moveTo(1, cx('e') + 5f, cy('e'), 8L, blocked = true))
        val t = slide(1, cx('e'), cy('e'), cx('o'), cy('o'), 8L, 150)
        assertFalse(glide.isGliding)
        assertTrue(host.started.isEmpty())
        assertFalse(glide.up(1, cx('o'), cy('o'), t + 8))
        assertTrue(listener.ended.isEmpty())
    }

    @Test fun cancelMidGlideReportsOnce() {
        glide.down(1, cx('a'), cy('a'), 0L, letterKey = true)
        val t = slide(1, cx('a'), cy('a'), cx('d'), cy('d'), 0L, 120)
        assertTrue(glide.isGliding)
        glide.cancel()
        glide.cancel()
        assertEquals(1, listener.cancels)
        assertFalse(glide.isGliding)
        // The lift after a cancel is no longer a glide.
        assertFalse(glide.up(1, cx('d'), cy('d'), t + 8))
        assertTrue(listener.ended.isEmpty())
    }

    @Test fun aSecondFingerIsIgnoredWhileGliding() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        var t = slide(1, cx('h'), cy('h'), cx('e'), cy('e'), 0L, 120)
        assertTrue(glide.isGliding)
        glide.down(2, cx('m'), cy('m'), t, letterKey = true)
        assertFalse(moveTo(2, cx('n'), cy('n'), t + 8))
        assertFalse(glide.up(2, cx('n'), cy('n'), t + 16))
        assertTrue(glide.isGliding)
        t = slide(1, cx('e'), cy('e'), cx('y'), cy('y'), t + 16, 120)
        assertTrue(glide.up(1, cx('y'), cy('y'), t + 8))
        assertEquals(listOf(1), host.started)
        assertEquals(1, listener.ended.size)
    }

    @Test fun nonLetterTouchesAndDisabledGlideNeverStart() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = false)
        slide(1, cx('h'), cy('h'), cx('l'), cy('l'), 0L, 120)
        assertFalse(glide.isGliding)

        glide.enabled = false
        glide.down(2, cx('h'), cy('h'), 500L, letterKey = true)
        slide(2, cx('h'), cy('h'), cx('l'), cy('l'), 500L, 120)
        assertFalse(glide.isGliding)
        assertTrue(host.started.isEmpty())
    }

    @Test fun shiftIsTakenWhenTheTouchWentDown() {
        host.shift = ShiftState.ON
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        host.shift = ShiftState.OFF
        val t = slide(1, cx('h'), cy('h'), cx('i'), cy('i'), 0L, 150)
        assertTrue(glide.up(1, cx('i'), cy('i'), t + 8))
        assertEquals(ShiftState.ON, listener.ended.single().shift)
    }

    /**
     * A finger's samples arrive one per MotionEvent with unbuffered dispatch, or a frame's worth per
     * event as history with buffered dispatch; [GlideInput.move] feeds the history oldest first, then the
     * event's own sample, through the same [GlideInput.sample]. Either way the glide is the same stroke,
     * sample for sample, and types the same word; only the live updates, at most one per event, differ.
     */
    @Test fun batchedAndUnbatchedMovesMakeTheSameStroke() {
        val decoder = GestureDecoder(GlideIndex.build(kb.chars.concatToString(), listOf(GlideTestKit.shippedEnglish())))
        val words = listOf("hello", "world", "keyboard", "quick", "together")
        for ((n, word) in words.withIndex()) {
            val trace = GlideTestKit.trace(kb, word, aimSigma = 0.15f, cornerSigma = 0.2f, jitterPx = 1.5f, seed = 40L + n)

            /** Glides [trace] with [perEvent] samples per move event; the stroke the lift hands over. */
            fun glideWith(perEvent: Int): GlideStroke {
                val l = FakeListener()
                val g = GlideInput(FakeHost()).also {
                    it.listener = l
                    it.enabled = true
                }
                g.down(1, trace.xs[0], trace.ys[0], trace.ts[0], letterKey = true)
                var i = 1
                while (i < trace.size) {
                    val last = minOf(i + perEvent, trace.size) - 1
                    if (g.startMove(1, blocked = false)) {
                        for (h in i..last) g.sample(trace.xs[h], trace.ys[h], trace.ts[h])
                        g.finishMove(trace.ts[last])
                    }
                    i = last + 1
                }
                assertTrue("$word ($perEvent per event) typed", g.up(1, trace.xs.last(), trace.ys.last(), trace.ts.last() + 8))
                return l.ended.single()
            }

            val one = glideWith(1)
            val typed = decoder.decode(kb, one.xs, one.ys, one.size).first().word
            assertEquals(word, typed)
            for (perEvent in intArrayOf(2, 3, 5)) {
                val batched = glideWith(perEvent)
                assertTrue("$word: $perEvent per event", one.xs.contentEquals(batched.xs) && one.ys.contentEquals(batched.ys))
                assertEquals(typed, decoder.decode(kb, batched.xs, batched.ys, batched.size).first().word)
            }
        }
    }

    @Test fun aTapRightAfterAnotherLetterRaisesTheBar() {
        // A quick tap on t, then a key-wide flick 60 ms later: the roll of fast typing, not a glide.
        glide.down(1, cx('t'), cy('t'), 0L, letterKey = true)
        assertFalse(glide.up(1, cx('t'), cy('t'), 60L))
        glide.down(2, cx('h'), cy('h'), 120L, letterKey = true)
        slide(2, cx('h'), cy('h'), cx('j'), cy('j'), 120L, 60)
        assertFalse(glide.isGliding)
        assertNull(listener.ended.firstOrNull())
    }

    /**
     * Gboard's rec_glide: the trail shows about 110 ms after the touch-down, the key preview of a slide
     * until then. Recognised at once (no other finger or long-press takes the touch), shown at the
     * first event from [GlideInput.ONSET_MS] on, its first live word with it, its trail drawn from the
     * touch-down.
     */
    @Test fun aGlideShowsAtItsOnsetNotWhenItIsRecognised() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        var t = slide(1, cx('h'), cy('h'), cx('g'), cy('g'), 0L, 48)
        assertTrue(glide.isGliding)
        assertEquals(listOf(1), host.started)
        assertEquals(1, listener.starts)
        // Recognised, not shown: no trail, no live word, the preview still on the keys.
        assertFalse(glide.isShown)
        assertEquals(0, host.trails)
        assertEquals(0, listener.shows)
        assertTrue(listener.updates.isEmpty())
        t = slide(1, cx('g'), cy('g'), cx('f'), cy('f'), t, 96)
        assertEquals(1, host.shownAt.size)
        val onset = host.shownAt.single()
        assertTrue("shown at $onset", onset >= GlideInput.ONSET_MS && onset < GlideInput.ONSET_MS + 8)
        assertTrue(glide.isShown)
        assertEquals(1, host.trails)
        assertEquals(1, listener.shows)
        // The first live word with the trail, the whole path since the touch-down in it.
        assertTrue(listener.updates.first() >= 8)
        assertTrue(glide.up(1, cx('f'), cy('f'), t + 8))
        assertFalse(glide.isShown)
    }

    /** A finger that stops after leaving its key: the glide shows on time all the same, from the timer. */
    @Test fun aGlideShowsOnTimeWhenTheFingerStops() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        slide(1, cx('h'), cy('h'), cx('j'), cy('j'), 0L, 48)
        assertTrue(glide.isGliding)
        assertEquals(GlideInput.ONSET_MS, host.timer.at)
        clock(300L)
        assertEquals(listOf(GlideInput.ONSET_MS), host.shownAt)
        assertEquals(1, listener.updates.size)
    }

    /** Never before the finger is out of its first key, however long it takes to get there. */
    @Test fun aGlideShowsOnlyOnceTheFingerHasLeftItsKey() {
        // A quick roll inside g (recognised as a glide), held, then on to h.
        val x0 = cx('g') - kb.keyWidth * 0.45f
        glide.down(1, x0, cy('g'), 0L, letterKey = true)
        var t = slide(1, x0, cy('g'), cx('g') + kb.keyWidth * 0.3f, cy('g'), 0L, 40)
        assertTrue(glide.isGliding)
        clock(200L)
        assertTrue(host.shownAt.isEmpty())
        t = slide(1, cx('g') + kb.keyWidth * 0.3f, cy('g'), cx('h'), cy('h'), 200L, 64)
        val onset = host.shownAt.single()
        assertTrue("shown at $onset", onset in 200L..t)
        // Shown the moment the finger crossed LEAVE_KEYS: no later than the event that took it there.
        assertTrue(onset <= 200L + 64)
    }

    /** Until the onset the preview follows the finger to the next keys; after it, nothing more. */
    @Test fun thePreviewFollowsTheFingerUntilTheOnset() {
        glide.down(1, cx('q'), cy('q'), 0L, letterKey = true)
        val t = slide(1, cx('q'), cy('q'), cx('r'), cy('r'), 0L, 104)
        assertTrue(glide.isGliding)
        assertTrue(host.shownAt.isEmpty())
        assertTrue(host.followed.isNotEmpty())
        // Every move from the detection to the onset, ending near r.
        assertTrue(host.followed.last() > cx('e'))
        val before = host.followed.size
        slide(1, cx('r'), cy('r'), cx('y'), cy('y'), t, 120)
        assertEquals(1, host.shownAt.size)
        assertEquals(before, host.followed.size)
    }

    /** A glide lifted before its onset types its word with no trail flashed and no live word. */
    @Test fun aGlideLiftedBeforeItsOnsetTypesWithoutATrail() {
        glide.down(1, cx('q'), cy('q'), 0L, letterKey = true)
        val t = slide(1, cx('q'), cy('q'), cx('t'), cy('t'), 0L, 88)
        assertTrue(glide.isGliding)
        assertTrue(glide.up(1, cx('t'), cy('t'), t + 8))
        assertEquals(1, listener.ended.size)
        assertEquals(0, host.trails)
        assertTrue(host.shownAt.isEmpty())
        assertTrue(listener.updates.isEmpty())
        // Its onset timer is gone with it.
        assertEquals(GlideInput.NO_TIMER, host.timer.at)
    }

    /** A tap, and a slide to the neighbour, never show a trail. */
    @Test fun tapsAndSlidesNeverShowATrail() {
        glide.down(1, cx('k'), cy('k'), 0L, letterKey = true)
        moveTo(1, cx('k') + 3f, cy('k'), 40L)
        clock(400L)
        assertFalse(glide.up(1, cx('k') + 3f, cy('k'), 400L))
        // A slow slide from k to l: a slide, not a glide.
        glide.down(2, cx('k'), cy('k'), 1000L, letterKey = true)
        slide(2, cx('k'), cy('k'), cx('l'), cy('l'), 1000L, 600)
        clock(1700L)
        assertFalse(glide.up(2, cx('l'), cy('l'), 1700L))
        assertEquals(0, host.trails)
        assertTrue(host.shownAt.isEmpty())
        assertTrue(host.started.isEmpty())
    }

    /**
     * The finger stops before the next update is due: that last stretch is decoded when the interval
     * is up, not at the lift, so the strip shows the word for the whole path before the finger lifts.
     */
    @Test fun theLastStretchIsDecodedWhenTheFingerStops() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        val t = slide(1, cx('h'), cy('h'), cx('l'), cy('l'), 0L, 200)
        val drawn = listener.updates.size
        assertTrue(drawn >= 2)
        clock(t + 100)
        assertEquals(drawn + 1, listener.updates.size)
        // The whole path.
        assertTrue(listener.updates.last() > listener.updates[drawn - 1])
        // Nothing more while it rests.
        clock(t + 400)
        assertEquals(drawn + 1, listener.updates.size)
        assertTrue(glide.up(1, cx('l'), cy('l'), t + 400))
    }
}
