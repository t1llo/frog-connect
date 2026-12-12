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
import xyz.beffa.frog.companion.keyboard.TouchConfig
import kotlin.math.hypot

/** [GlideInput]'s touch state machine, fed samples the way KeyboardView feeds it MotionEvents. */
class GlideInputTest {
    private val kb = GlideTestKit.keyboard()

    private class Revert(val pointerId: Int, val x: Float, val y: Float, val retarget: Boolean)

    private inner class FakeHost(private val board: GlideKeyboard = kb) : GlideInput.Host {
        val started = ArrayList<Int>()
        val reverted = ArrayList<Revert>()
        /** Where the not yet shown glide's preview was sent, in order. */
        val followed = ArrayList<Float>()
        /** When each glide showed (the test clock), and how often a trail was asked for. */
        val shownAt = ArrayList<Long>()
        var trails = 0
        /** The view's side of a follow and a show, for tests that model its previews. */
        var onFollow: ((Float, Float) -> Unit)? = null
        var onShown: (() -> Unit)? = null
        val timer = GlideTestKit.GlideTimer()
        var now = 0L
        override var shift = ShiftState.OFF
        override fun glideKeyboard(): GlideKeyboard? = board
        override fun onGlideStarted(pointerId: Int) { started.add(pointerId) }
        override fun onGlideFollow(pointerId: Int, x: Float, y: Float) {
            followed.add(x)
            onFollow?.invoke(x, y)
        }
        override fun onGlideShown(pointerId: Int) {
            shownAt.add(now)
            onShown?.invoke()
        }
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
        /** The path length of each live update's stroke. */
        val lengths = ArrayList<Float>()
        override fun onGlideStart() { starts++ }
        override fun onGlideShown() { shows++ }
        override fun onGlideUpdate(stroke: GlideStroke) {
            updates.add(stroke.size)
            var length = 0f
            for (i in 1 until stroke.size) length += hypot(stroke.xs[i] - stroke.xs[i - 1], stroke.ys[i] - stroke.ys[i - 1])
            lengths.add(length)
        }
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
        val t = maxOf(slide(1, x0, cy('g'), cx('g') + kb.keyWidth * 0.15f, cy('g'), 0L, 40), GlideInput.ONSET_MIN_MS)
        assertTrue(glide.isGliding)
        // It shows as any glide, here at the onset floor, the finger resting in g till then; the lift in its
        // key takes the trail and live word back.
        clock(t)
        assertTrue(glide.isShown)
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
     * Recognised at the move where [GestureStartDetector] starts the glide (the touch is the glide's from
     * then on), shown then or [GlideInput.ONSET_MIN_MS] after the touch-down when that is later: its
     * preview goes, its trail appears with the whole path since the touch-down, and its first live word
     * comes with it. Past the floor no wait: the slower the finger, the later it is recognised and shown.
     */
    @Test fun aGlideShowsWhenRecognisedButNoSoonerThanTheOnsetFloor() {
        // h to f in 96 ms, 8 ms a sample, until it is recognised: 32 ms in, before the floor.
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        var t = 0L
        var x = cx('h')
        while (!glide.isGliding && t < 96L) {
            t += 8
            x = cx('h') - (cx('h') - cx('f')) * t / 96f
            moveTo(1, x, cy('h'), t)
        }
        assertTrue(glide.isGliding)
        assertTrue(t < GlideInput.ONSET_MIN_MS)
        // The touch is the glide's (no tap, no long-press), its preview still up: nothing shows yet.
        assertEquals(listOf(1), host.started)
        assertEquals(1, listener.starts)
        assertFalse(glide.isShown)
        assertTrue(host.shownAt.isEmpty())
        assertEquals(0, host.trails)
        assertTrue(listener.updates.isEmpty())
        assertEquals(GlideInput.ONSET_MIN_MS, host.timer.at)
        // A move before the floor shows nothing either; the timer shows it at the floor.
        t += 1
        x = cx('h') - (cx('h') - cx('f')) * t / 96f
        assertTrue(moveTo(1, x, cy('h'), t))
        assertFalse(glide.isShown)
        clock(GlideInput.ONSET_MIN_MS)
        assertTrue(glide.isShown)
        assertEquals(listOf(GlideInput.ONSET_MIN_MS), host.shownAt)
        assertEquals(1, host.trails)
        assertEquals(1, listener.shows)
        assertTrue(host.followed.isEmpty())
        // The first live word with the trail, the whole path since the touch-down in it.
        assertEquals(1, listener.updates.size)
        assertTrue(listener.lengths.single() >= cx('h') - x - kb.keyWidth / 12f)
        assertEquals(GlideInput.NO_TIMER, host.timer.at)
        t = slide(1, x, cy('h'), cx('f'), cy('f'), t, 64)
        assertTrue(glide.up(1, cx('f'), cy('f'), t + 8))
        assertFalse(glide.isShown)

        // h to f in 320 ms: recognised past the floor (80 ms in), and shown at that very move.
        val h2 = FakeHost()
        var begun = -1L
        val g2 = GlideInput(h2).also {
            it.listener = object : GlideInput.Listener {
                override fun onGlideStart() { begun = h2.now }
                override fun onGlideUpdate(stroke: GlideStroke) = Unit
                override fun onGlideEnd(stroke: GlideStroke) = true
                override fun onGlideCancel() = Unit
            }
            it.enabled = true
        }
        g2.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        t = 0L
        while (!g2.isGliding && t < 320L) {
            t += 8
            h2.timer.runUntil(g2, t)
            h2.now = t
            if (g2.startMove(1, blocked = false)) {
                g2.sample(cx('h') - (cx('h') - cx('f')) * t / 320f, cy('h'), t)
                g2.finishMove(t)
            }
        }
        assertTrue(begun > GlideInput.ONSET_MIN_MS)
        assertEquals(listOf(begun), h2.shownAt)
    }

    /**
     * r22: the onset floor counts from when the view handled the touch-down (KeyboardView passes
     * [TouchConfig.handledAt] of its event time), not from the event time: a touch-down handed over
     * 14 ms late shows its glide 50 ms after it was handled, 64 ms after its event, its key preview up
     * its three frames all the same. The path keeps the events' own times; a clock behind the events
     * changes nothing.
     */
    @Test fun theOnsetFloorCountsFromWhenTheTouchDownWasHandled() {
        var uptime = 14L
        val config = TouchConfig(1f, clock = TouchConfig.Clock { uptime })
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true, handledAt = config.handledAt(0L))
        var t = 0L
        var x = cx('h')
        while (!glide.isGliding && t < 96L) {
            t += 8
            uptime = t + 14
            x = cx('h') - (cx('h') - cx('f')) * t / 96f
            moveTo(1, x, cy('h'), t)
        }
        assertTrue(glide.isGliding)
        assertFalse(glide.isShown)
        assertEquals(14L + GlideInput.ONSET_MIN_MS, host.timer.at)
        clock(GlideInput.ONSET_MIN_MS)
        assertFalse(glide.isShown)
        clock(14L + GlideInput.ONSET_MIN_MS)
        assertTrue(glide.isShown)
        assertEquals(listOf(14L + GlideInput.ONSET_MIN_MS), host.shownAt)
        t = slide(1, x, cy('h'), cx('f'), cy('f'), 14L + GlideInput.ONSET_MIN_MS, 64)
        assertTrue(glide.up(1, cx('f'), cy('f'), t + 8))
        // The stroke starts at the touch-down's event time.
        assertEquals(0L, listener.ended.single().ts!![0])

        // A handled time before the event (another clock) counts from the event.
        val h2 = FakeHost()
        val g2 = GlideInput(h2).also {
            it.listener = FakeListener()
            it.enabled = true
        }
        g2.down(1, cx('h'), cy('h'), 100L, letterKey = true, handledAt = 90L)
        var t2 = 100L
        while (!g2.isGliding && t2 < 196L) {
            t2 += 8
            h2.timer.runUntil(g2, t2)
            h2.now = t2
            if (g2.startMove(1, blocked = false)) {
                g2.sample(cx('h') - (cx('h') - cx('f')) * (t2 - 100) / 96f, cy('h'), t2)
                g2.finishMove(t2)
            }
        }
        assertEquals(100L + GlideInput.ONSET_MIN_MS, h2.timer.at)
    }

    /** A glide lifted after it was recognised but before its show was due shows then, so its lift ends a glide that showed, as always. */
    @Test fun aGlideLiftedBeforeItsShowWasDueShowsAtTheLift() {
        glide.down(1, cx('h'), cy('h'), 0L, letterKey = true)
        var t = 0L
        while (!glide.isGliding) {
            t += 4
            moveTo(1, cx('h') - kb.keyWidth * t / 12f, cy('h'), t)
        }
        assertTrue(t < GlideInput.ONSET_MIN_MS)
        assertFalse(glide.isShown)
        val x = cx('h') - kb.keyWidth * (t + 4) / 12f
        clock(t + 4)
        assertTrue(glide.up(1, x, cy('h'), t + 4))
        assertEquals(listOf(t + 4), host.shownAt)
        assertEquals(1, listener.shows)
        assertEquals(1, listener.ended.size)
        assertEquals(GlideInput.NO_TIMER, host.timer.at)
    }

    /**
     * Gboard's r08 rec_glide ([GlideTimingReference.GboardOnset]): the start key's preview, at most one
     * hop, a frame with nothing, then the trail at the second move event, 1.2 to 2.4 key widths from the
     * touch-down. Replayed as the capture draws 'hello' and 'world' ([GlideTestKit.recGlidePath]: six
     * events per pair of letters between the capture's key centres) at Gboard's 40 ms per event: shown at
     * the second move (80 ms in, past [GlideInput.ONSET_MIN_MS]), the first trail at most 2.5 key widths of
     * path. At 20 ms per event the second move comes before the floor: shown at the floor, after the third
     * move. Both: the start key's preview and one hop at most before the show (the view's slide before the
     * detection, modelled here by the key nearest the finger), none after it, at the lift or between the
     * glides. r08 waited 110 ms after the touch-down: at 20 ms per event six keys went by first.
     */
    @Test fun aRecGlideShowsAtItsSecondMoveAfterOneHopAtMost() {
        val board = GlideTestKit.captureKeyboard()
        val wrong = ArrayList<String>()
        for (pace in longArrayOf(GlideTimingReference.GboardOnset.EVENT_MS, 20L)) {
            val h = FakeHost(board)
            val l = FakeListener()
            val g = GlideInput(h).also {
                it.listener = l
                it.enabled = true
            }
            // The previews the view shows, as (time, key).
            val previews = ArrayList<Pair<Long, Int>>()
            var previewKey = -1
            fun preview(x: Float, y: Float) {
                val k = board.nearestKey(x, y)
                if (k == previewKey) return
                previewKey = k
                previews.add(h.now to k)
            }
            h.onFollow = { x, y -> preview(x, y) }
            h.onShown = { previewKey = -1 }
            var t0 = 1_000L
            for (word in listOf("hello", "world")) {
                val path = GlideTestKit.recGlidePath(word)
                val before = previews.size
                val updatesBefore = l.lengths.size
                h.now = t0
                g.down(1, path.xs[0], path.ys[0], t0, letterKey = true)
                previewKey = -1
                preview(path.xs[0], path.ys[0])
                var shownAtMove = -1
                var shownAt = -1L
                for (i in 1 until path.size) {
                    val t = t0 + i * pace
                    h.timer.runUntil(g, t)
                    h.now = t
                    var owned = false
                    if (g.startMove(1, blocked = false)) {
                        g.sample(path.xs[i], path.ys[i], t)
                        owned = g.finishMove(t)
                    }
                    // A move the glide doesn't own is the view's: a slide, its preview on the key under the finger.
                    if (!owned) preview(path.xs[i], path.ys[i])
                    if (g.isShown && shownAtMove < 0) {
                        shownAtMove = i
                        shownAt = t
                    }
                }
                val lift = t0 + path.size * pace
                h.timer.runUntil(g, lift)
                h.now = lift
                if (!g.up(1, path.xs.last(), path.ys.last(), lift)) wrong.add("$word @$pace: typed nothing")
                previewKey = -1
                val mine = previews.subList(before, previews.size).toList()
                val hops = mine.drop(1).map { board.chars[it.second] }
                println("rec_glide $word @${pace}ms: shown at move $shownAtMove, previews ${mine.map { board.chars[it.second] }}, first trail ${"%.2f".format(l.lengths[updatesBefore] / board.keyWidth)} key widths")
                val gboardPace = pace == GlideTimingReference.GboardOnset.EVENT_MS
                val showMove = if (gboardPace) GlideTimingReference.GboardOnset.SHOWN_AT_MOVE else (GlideInput.ONSET_MIN_MS / pace + 1).toInt()
                if (shownAtMove != showMove) wrong.add("$word @$pace: shown at move $shownAtMove")
                if (board.chars[mine.first().second] != word[0]) wrong.add("$word @$pace: start preview ${board.chars[mine.first().second]}")
                if (hops.size > GlideTimingReference.GboardOnset.HOPS) wrong.add("$word @$pace: hops $hops")
                if (mine.any { it.first >= shownAt }) wrong.add("$word @$pace: a preview from the show on: $mine")
                if (gboardPace && l.lengths[updatesBefore] > board.keyWidth * GlideTimingReference.GboardOnset.FIRST_TRAIL_MAX_KEYS) wrong.add("$word @$pace: first trail ${l.lengths[updatesBefore] / board.keyWidth} key widths")
                // Nothing until the next glide's touch-down.
                t0 = lift + 400L
                h.timer.runUntil(g, t0)
                if (previews.size != before + mine.size) wrong.add("$word @$pace: a preview after the lift")
            }
            assertEquals(2, h.trails)
            assertEquals(2, l.ended.size)
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * A touch recognised while still in its key shows as any glide does, at recognition or at the onset
     * floor (r8 held it back until it left the key, its preview following the finger); one that then
     * leaves the key glides on.
     */
    @Test fun aGlideRecognisedInItsKeyShowsAtOnce() {
        // A quick roll inside g (recognised as a glide), held, then on to h and k.
        val x0 = cx('g') - kb.keyWidth * 0.45f
        glide.down(1, x0, cy('g'), 0L, letterKey = true)
        var t = slide(1, x0, cy('g'), cx('g') + kb.keyWidth * 0.3f, cy('g'), 0L, 40)
        assertTrue(glide.isGliding)
        clock(maxOf(t, GlideInput.ONSET_MIN_MS))
        assertTrue(glide.isShown)
        assertEquals(1, host.shownAt.size)
        assertEquals(1, host.trails)
        assertTrue(listener.updates.isNotEmpty())
        clock(200L)
        t = slide(1, cx('g') + kb.keyWidth * 0.3f, cy('g'), cx('h'), cy('h'), 200L, 64)
        t = slide(1, cx('h'), cy('h'), cx('k'), cy('k'), t, 64)
        assertEquals(1, host.shownAt.size)
        assertTrue(host.followed.isEmpty())
        assertTrue(glide.up(1, cx('k'), cy('k'), t + 8))
        assertEquals(1, listener.ended.size)
    }

    /**
     * A glide recognised in its key that leaves it only as it lifts types its word as any other, here
     * lifted before the onset floor: it shows at the lift.
     */
    @Test fun aGlideLeavingItsKeyAsItLiftsTypesItsWord() {
        val x0 = cx('g') - kb.keyWidth * 0.45f
        glide.down(1, x0, cy('g'), 0L, letterKey = true)
        val t = slide(1, x0, cy('g'), cx('g') + kb.keyWidth * 0.3f, cy('g'), 0L, 40)
        assertTrue(glide.isGliding)
        assertTrue(t + 8 < GlideInput.ONSET_MIN_MS)
        assertFalse(glide.isShown)
        clock(t + 8)
        assertTrue(glide.up(1, cx('j'), cy('j'), t + 8))
        assertEquals(listOf(t + 8), host.shownAt)
        assertEquals(1, listener.ended.size)
        assertEquals(0, listener.cancels)
        assertTrue(host.reverted.isEmpty())
        assertEquals(GlideInput.NO_TIMER, host.timer.at)
    }

    /**
     * Over the eval's strokes, glided in 0.4, 0.7 and 1.2 s at 60 Hz, every glide shows at the very move
     * it is recognised, or at [GlideInput.ONSET_MIN_MS] when that is later (words recognised at their
     * second or third 60 Hz move, 33 or 50 ms in, most of them 0.4 s ones): r8's wait for the finger to leave its first key
     * (LEAVE_KEYS) held 46 of 120 back at 0.7 s, by 16 to 233 ms.
     */
    @Test fun everyEvalGlideShowsAtTheMoveItIsRecognised() {
        val paths = GlideTestKit.evalPaths()
        val board = GlideTestKit.captureKeyboard()
        val late = ArrayList<String>()
        var glided = 0
        for (strokeMs in longArrayOf(400L, 700L, 1_200L)) for (path in paths) {
            val h = FakeHost(board)
            var recognisedAt = -1L
            val g = GlideInput(h)
            g.listener = object : GlideInput.Listener {
                override fun onGlideStart() { recognisedAt = h.now }
                override fun onGlideUpdate(stroke: GlideStroke) = Unit
                override fun onGlideEnd(stroke: GlideStroke) = true
                override fun onGlideCancel() = Unit
            }
            g.enabled = true
            val cum = FloatArray(path.size)
            for (i in 1 until path.size) cum[i] = cum[i - 1] + hypot(path.xs[i] - path.xs[i - 1], path.ys[i] - path.ys[i - 1])
            g.down(1, path.xs[0], path.ys[0], 0L, letterKey = true)
            var seg = 1
            var frame = 1
            while (frame * 1000L / 60 <= strokeMs) {
                runTimer(h, g, frame * 1000L / 60)
                val d = h.now.toFloat() / strokeMs * cum.last()
                while (seg < path.size - 1 && cum[seg] < d) seg++
                val f = ((d - cum[seg - 1]) / (cum[seg] - cum[seg - 1]).coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                if (g.startMove(1, blocked = false)) {
                    g.sample(path.xs[seg - 1] + (path.xs[seg] - path.xs[seg - 1]) * f, path.ys[seg - 1] + (path.ys[seg] - path.ys[seg - 1]) * f, h.now)
                    g.finishMove(h.now)
                }
                frame++
            }
            if (recognisedAt < 0) continue
            glided++
            if (h.shownAt != listOf(maxOf(recognisedAt, GlideInput.ONSET_MIN_MS))) late.add("${path.set} ${path.word} in $strokeMs ms: recognised $recognisedAt, shown ${h.shownAt}")
        }
        assertTrue("$glided", glided >= 300)
        assertTrue("$late", late.isEmpty())
    }

    /** One stroke of a replay: its touch-down, recognition ([GlideInput.Listener.onGlideStart]) and show times. */
    private class Onset(val word: String, val down: Long, val begin: Long, val show: Long)

    /**
     * Replays strokes through [GlideInput] (and so [GestureStartDetector]) as KeyboardView feeds it with
     * unbuffered dispatch: one move event per sample at its own time, the glide's timer run before each
     * event as the view's handler would, and the lift. Returns each stroke's onset.
     */
    private fun replay(strokes: List<Pair<String, GlideTestKit.UinputStroke>>, board: GlideKeyboard = GlideTestKit.captureKeyboard()): List<Onset> {
        val h = FakeHost(board)
        var begin = -1L
        val g = GlideInput(h)
        g.listener = object : GlideInput.Listener {
            override fun onGlideStart() { begin = h.now }
            override fun onGlideUpdate(stroke: GlideStroke) = Unit
            override fun onGlideEnd(stroke: GlideStroke) = true
            override fun onGlideCancel() = Unit
        }
        g.enabled = true
        val out = ArrayList<Onset>()
        for ((word, stroke) in strokes) {
            val s = stroke.samples
            runTimer(h, g, s.ts[0])
            begin = -1L
            val shows = h.shownAt.size
            g.down(1, s.xs[0], s.ys[0], s.ts[0], letterKey = true)
            for (i in 1 until s.size) {
                runTimer(h, g, s.ts[i])
                if (g.startMove(1, blocked = false)) {
                    g.sample(s.xs[i], s.ys[i], s.ts[i])
                    g.finishMove(s.ts[i])
                }
            }
            runTimer(h, g, stroke.liftAt)
            assertTrue("$word typed", g.up(1, s.xs.last(), s.ys.last(), stroke.liftAt))
            out.add(Onset(word, s.ts[0], begin, h.shownAt.getOrElse(shows) { -1L }))
        }
        return out
    }

    /** Runs the glide's timer up to [t] on [h]'s clock, as the view's handler would before an event at [t]. */
    private fun runTimer(h: FakeHost, g: GlideInput, t: Long) {
        while (h.timer.at != GlideInput.NO_TIMER && h.timer.at <= t) {
            h.now = h.timer.at
            h.timer.runUntil(g, h.now)
        }
        h.now = t
    }

    /** rec_glide as the r18c capture's uinput script plays it (ts_rec_glide.json): 'hello' down at 1 000 ms, 'world' at 2 407. */
    private fun recGlideUinput() = listOf(
        "hello" to GlideTestKit.uinputGlide("hello", t0 = 1_000L),
        "world" to GlideTestKit.uinputGlide("world", t0 = 2_407L),
    )

    /**
     * r18c's rec_glide replayed sample for sample: both strokes are recognised 29 ms after their touch-down
     * ('world' moves 31 px a sample against 'hello's 16, yet [GestureStartDetector]'s fast rule needs its
     * 20 ms after the first fast move on both), so the second stroke's short onset on the device was not
     * an earlier recognition. Until round 19 both showed at recognition, their key preview drawn in one
     * or two 60 Hz frames by phase; round 19 showed them 34 ms after the touch-down, round 20 at
     * [GlideInput.ONSET_MIN_MS] (50 ms), the preview in at least three 60 Hz frames at every phase, and
     * the touch is the glide's from recognition on. The floor stays under Gboard's quickest touch to
     * first ribbon ([GlideTimingReference.GboardUinputOnset]).
     */
    @Test fun theUinputRecGlideOnsets() {
        val onsets = replay(recGlideUinput())
        for (o in onsets) println("rec_glide uinput ${o.word}: down ${o.down}, recognised ${o.begin} (+${o.begin - o.down}), shown ${o.show} (+${o.show - o.down})")
        assertEquals(listOf(1_000L, 2_407L), onsets.map { it.down })
        assertEquals(listOf(1_029L, 2_436L), onsets.map { it.begin })
        assertTrue(GlideInput.ONSET_MIN_MS < GlideTimingReference.GboardUinputOnset.ALL.min())
        for (o in onsets) {
            assertEquals(o.word, o.down + GlideInput.ONSET_MIN_MS, o.show)
            // The key preview, up from the touch-down until the show, in two 60 Hz frames or more at every phase.
            for (phase in 0 until 17) {
                val frames = (0 until 20).map { o.down - 10L + phase + (it * 1000L + 30L) / 60L }.count { it >= o.down && it < o.show }
                assertTrue("${o.word} phase $phase: the preview in $frames frames", frames >= 3)
            }
        }
    }

    /** Decoding has every sample from the touch-down, whenever the glide shows: the stroke typed is the whole path. */
    @Test fun theUinputStrokesDecodeEveryPointFromTheTouchDown() {
        val board = GlideTestKit.captureKeyboard()
        for ((word, stroke) in recGlideUinput()) {
            val h = FakeHost(board)
            val l = FakeListener()
            val g = GlideInput(h).also {
                it.listener = l
                it.enabled = true
            }
            val s = stroke.samples
            g.down(1, s.xs[0], s.ys[0], s.ts[0], letterKey = true)
            for (i in 1 until s.size) {
                runTimer(h, g, s.ts[i])
                if (g.startMove(1, blocked = false)) {
                    g.sample(s.xs[i], s.ys[i], s.ts[i])
                    g.finishMove(s.ts[i])
                }
            }
            runTimer(h, g, stroke.liftAt)
            assertTrue(g.up(1, s.xs.last(), s.ys.last(), stroke.liftAt))
            val typed = l.ended.single()
            // Every sample from the touch-down on (but those within a twelfth of a key of the last kept, as
            // always), then the lift.
            val kept = ArrayList<Int>()
            for (i in 0 until s.size) {
                val k = kept.lastOrNull()
                if (k == null || hypot(s.xs[i] - s.xs[k], s.ys[i] - s.ys[k]) >= board.keyWidth / 12f) kept.add(i)
            }
            assertEquals(word, kept.size + 1, typed.size)
            for ((j, i) in kept.withIndex()) {
                assertEquals(s.xs[i], typed.xs[j], 0f)
                assertEquals(s.ys[i], typed.ys[j], 0f)
            }
            // The first live word, at the show, already has every one up to it.
            val shown = h.shownAt.single()
            assertEquals(word, kept.count { s.ts[it] <= shown }, l.updates.first())
        }
    }

    /**
     * At 17 to 60 ms per event each stroke shows at the very move it is recognised, or at
     * [GlideInput.ONSET_MIN_MS] when that is later. From 33 ms per event on (the r08 and r09 recordings'
     * 40 among them, shown at 80 ms as before) no stroke is recognised sooner than the floor, so the
     * slower paces show exactly as before.
     */
    @Test fun slowerEventsShowAtTheMoveTheyAreRecognised() {
        val board = GlideTestKit.captureKeyboard()
        val wrong = ArrayList<String>()
        for (pace in 17L..60L) for (word in listOf("hello", "world")) {
            val path = GlideTestKit.recGlidePath(word)
            val h = FakeHost(board)
            var begun = -1L
            val g = GlideInput(h)
            g.listener = object : GlideInput.Listener {
                override fun onGlideStart() { begun = h.now }
                override fun onGlideUpdate(stroke: GlideStroke) = Unit
                override fun onGlideEnd(stroke: GlideStroke) = true
                override fun onGlideCancel() = Unit
            }
            g.enabled = true
            g.down(1, path.xs[0], path.ys[0], 0L, letterKey = true)
            for (i in 1 until path.size) {
                runTimer(h, g, i * pace)
                if (g.startMove(1, blocked = false)) {
                    g.sample(path.xs[i], path.ys[i], i * pace)
                    g.finishMove(i * pace)
                }
            }
            if (begun < 0 || h.shownAt != listOf(maxOf(begun, GlideInput.ONSET_MIN_MS))) wrong.add("$word @$pace: recognised $begun, shown ${h.shownAt}")
            if (pace >= 33 && begun < GlideInput.ONSET_MIN_MS) wrong.add("$word @$pace: recognised $begun, before the floor")
            if (pace == GlideTimingReference.GboardOnset.EVENT_MS && h.shownAt != listOf(80L)) wrong.add("$word @$pace: shown ${h.shownAt}, not at 80 ms")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * A whole glide drawn and lifted before [GlideInput.ONSET_MIN_MS] shows at its lift and types its word:
     * the stroke handed over has every point from the touch-down and decodes as any other.
     */
    @Test fun aGlideLiftedBeforeTheOnsetFloorDecodesAndTypesItsWord() {
        val board = GlideTestKit.captureKeyboard()
        val decoder = GestureDecoder(GlideIndex.build(board.chars.concatToString(), listOf(GlideTestKit.shippedEnglish())))
        for (word in listOf("hello", "world")) {
            // The rec_glide path in 40 ms, a sample every 2 ms: lifted about 42 ms after the touch-down.
            val stroke = GlideTestKit.uinputGlide(word, t0 = 1_000L, durMs = 40, sampleMs = 2)
            val s = stroke.samples
            assertTrue(word, stroke.liftAt - s.ts[0] < GlideInput.ONSET_MIN_MS)
            val h = FakeHost(board)
            val l = FakeListener()
            val g = GlideInput(h).also {
                it.listener = l
                it.enabled = true
            }
            g.down(1, s.xs[0], s.ys[0], s.ts[0], letterKey = true)
            for (i in 1 until s.size) {
                runTimer(h, g, s.ts[i])
                if (g.startMove(1, blocked = false)) {
                    g.sample(s.xs[i], s.ys[i], s.ts[i])
                    g.finishMove(s.ts[i])
                }
            }
            runTimer(h, g, stroke.liftAt)
            assertTrue(word, g.isGliding)
            assertFalse(word, g.isShown)
            assertTrue(word, g.up(1, s.xs.last(), s.ys.last(), stroke.liftAt))
            assertEquals(word, listOf(stroke.liftAt), h.shownAt)
            val typed = l.ended.single()
            assertEquals(word, s.xs[0], typed.xs[0], 0f)
            assertEquals(word, decoder.decodeWithAlternatives(board, typed.xs, typed.ys, typed.size).first().word)
        }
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
