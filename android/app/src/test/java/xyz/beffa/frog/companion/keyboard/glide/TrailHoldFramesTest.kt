package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The trail's frames while a new stroke is held ([TrailHoldFrames]), replayed against [TrailPoints] on a
 * vsync clock the way GlideTrail.draw and KeyboardView use them: a frame is drawn only when something
 * asked for it (a touch sample, a lift or cancel, the draw before it, or the hold-end callback posted on
 * the animation clock, run by the first frame due at its time or later).
 */
class TrailHoldFramesTest {
    private class Drawn(val time: Long, val pieces: Int, val newestX: Float, val widths: List<Float>)

    /** The overlay and its trail on a [periodUs] vsync clock; [canAsk] false is a trail with no view to post on. */
    private class Rig(private val periodUs: Long = 16_667L, private val canAsk: Boolean = true) {
        val points = TrailPoints(512)
        val holdFrames = TrailHoldFrames()
        var frameAsked = false
        var postedAt = TrailHoldFrames.NONE
        var requests = 0
        val drawn = ArrayList<Drawn>()
        private var drawing = false

        fun vsync(k: Int): Long = k * periodUs / 1_000L

        private fun touched(now: Long) {
            if (holdFrames.moveAsksFrame(points.holdEnd, now)) frameAsked = true
        }

        /** The glide is recognised at [now]: the trail starts with every sample since the touch-down. */
        fun start(now: Long, samples: List<Pair<Float, Long>>) {
            points.start()
            holdFrames.start()
            drawing = true
            for ((x, t) in samples) points.add(x, 0f, t, minStep = 3f, subStep = 9f)
            touched(now)
        }

        fun add(x: Float, time: Long) {
            points.add(x, 0f, time, minStep = 3f, subStep = 9f)
            touched(time)
        }

        fun lift(now: Long) {
            points.finish(subStep = 9f)
            drawing = false
            touched(now)
        }

        fun cancel(now: Long) {
            points.dropStroke()
            drawing = false
            touched(now)
        }

        /** The frame at vsync [v]: the hold-end callback when due, then the overlay's draw if anything asked for it. */
        fun frame(v: Long) {
            if (postedAt != TrailHoldFrames.NONE && v >= postedAt) {
                postedAt = TrailHoldFrames.NONE
                frameAsked = true
            }
            if (!frameAsked) return
            frameAsked = false
            // GlideTrail.draw, as of v.
            if (!points.dropExpired(v - TrailPoints.LIFETIME_MS)) {
                if (!drawing) points.clear()
                return
            }
            points.beginFrame(v)
            val at = holdFrames.requestAt(points.holdEnd, canAsk)
            if (at != TrailHoldFrames.NONE) {
                requests++
                postedAt = v + TrailHoldFrames.delay(at, v)
            }
            var pieces = 0
            var newestX = Float.NaN
            val widths = ArrayList<Float>()
            points.drawFrame(v, HEAD, 1f) { _, _, x1, _, width, _ ->
                pieces++
                newestX = x1
                widths.add(width)
            }
            drawn.add(Drawn(v, pieces, newestX, widths))
            if (holdFrames.drawAsksNextFrame(points.holdEnd)) frameAsked = true
        }

        /** Runs the frames from vsync [k0] through [k1], with [events] (time to what happens) applied before the first vsync at or after their time. */
        fun run(k0: Int, k1: Int, events: List<Pair<Long, Rig.() -> Unit>> = emptyList()) {
            var e = 0
            val sorted = events.sortedBy { it.first }
            for (k in k0..k1) {
                val v = vsync(k)
                while (e < sorted.size && sorted[e].first <= v) sorted[e++].second(this)
                frame(v)
            }
        }
    }

    private fun at(time: Long, what: Rig.() -> Unit): Pair<Long, Rig.() -> Unit> = time to what

    /** Samples every [step] ms from [t0] through [t1], 6 px apart from [x0]. */
    private fun samples(t0: Long, t1: Long, step: Long = 8L, x0: Float = 0f): List<Pair<Float, Long>> =
        (t0..t1 step step).mapIndexed { i, t -> x0 + i * 6f to t }

    /** Recognition at vsync 60 (1 000 ms at 60 Hz), the touch-down 40 ms before. */
    private fun recognised(rig: Rig, moves: Boolean, liftAt: Long = Long.MAX_VALUE): Long {
        val v0 = rig.vsync(60)
        val before = samples(v0 - 40L, v0 - 1L)
        val after = if (moves) samples(v0 + 3L, minOf(liftAt - 1L, v0 + 300L), x0 = before.last().first + 6f) else emptyList()
        val events = ArrayList<Pair<Long, Rig.() -> Unit>>()
        events.add(v0 - 1L to { start(v0 - 1L, before) })
        for ((x, t) in after) events.add(t to { add(x, t) })
        if (liftAt != Long.MAX_VALUE) events.add(liftAt to { lift(liftAt) })
        rig.run(59, 120, events)
        return v0
    }

    @Test fun theFrameOfRecognitionAsksForTheHoldEndFrameOnce() {
        val rig = Rig()
        val v0 = recognised(rig, moves = true)
        assertEquals(1, rig.requests)
        // The frame of recognition is drawn and empty; it asked for the frame at its time + RECOGNITION_EMPTY_MS.
        val recognition = rig.drawn.first { it.time >= v0 }
        assertEquals(v0, recognition.time)
        assertEquals(0, recognition.pieces)
        // A second stroke asks again, once.
        val rig2 = Rig()
        recognised(rig2, moves = false)
        rig2.start(rig2.vsync(130), samples(rig2.vsync(130) - 40L, rig2.vsync(130) - 1L))
        rig2.run(130, 150)
        assertEquals(2, rig2.requests)
        // The request itself: only with a hold whose end is set, only once, never without a view.
        val f = TrailHoldFrames()
        assertEquals(TrailHoldFrames.NONE, f.requestAt(TrailPoints.NO_HOLD_END, canAsk = true))
        assertEquals(1_025L, f.requestAt(1_025L, canAsk = true))
        assertEquals(TrailHoldFrames.NONE, f.requestAt(1_025L, canAsk = true))
        f.start()
        assertEquals(TrailHoldFrames.NONE, f.requestAt(1_025L, canAsk = false))
        assertEquals(TrailHoldFrames.NONE, f.heldUntil(1_025L))
    }

    @Test fun movesInTheHoldDrawNoFrameAndTheHoldEndFrameShowsTheRibbon() {
        val rig = Rig()
        val v0 = recognised(rig, moves = true)
        val holdEnd = v0 + TrailPoints.RECOGNITION_EMPTY_MS
        // Samples came every 8 ms through the hold: no frame between the frame of recognition and the hold's end.
        assertTrue(rig.drawn.none { it.time in v0 + 1 until holdEnd })
        // The frame at the hold's end, the first vsync from then on (the second after recognition at 60 Hz),
        // shows the ribbon through the samples the vsync before it (not drawn) had: a frame behind the finger,
        // as every later frame, not the whole hold. The frame of recognition had up to 24 px; the samples
        // at 1 003 and 1 011 ms (30, 36 px) came by vsync 61 (1 016), the one at 1 019 (42 px) after it.
        val first = rig.drawn.first { it.time > v0 }
        assertEquals(rig.vsync(62), first.time)
        assertTrue(first.pieces > 0)
        assertEquals(36f, first.newestX, 1e-3f)
        // From then on every vsync is drawn, as before.
        val after = rig.drawn.filter { it.time > first.time && it.time < rig.vsync(70) }.map { it.time }
        assertEquals((63 until 70).map { rig.vsync(it) }, after)
    }

    @Test fun aRestingFingerStillGetsItsRibbonAndTheFramesAfterIt() {
        // No move after recognition: nothing but the posted hold-end callback asks for the ribbon's first frame.
        val rig = Rig()
        val v0 = recognised(rig, moves = false)
        val first = rig.drawn.first { it.time > v0 }
        assertEquals(rig.vsync(62), first.time)
        assertTrue(first.pieces > 0)
        // The ribbon goes on ageing frame by frame (it lags the resting fingertip, then rests on it).
        assertNotNull(rig.drawn.firstOrNull { it.time == rig.vsync(63) })
        assertNotNull(rig.drawn.firstOrNull { it.time == rig.vsync(64) })
    }

    @Test fun aLiftOrCancelInTheHoldDrawsAtOnce() {
        val rig = Rig()
        val v0 = rig.vsync(60)
        // Lifted 10 ms into the hold: the next vsync draws the whole stroke, to the sample 3 ms after
        // recognition (30 px along).
        recognised(rig, moves = true, liftAt = v0 + 10L)
        val next = rig.drawn.first { it.time > v0 }
        assertEquals(rig.vsync(61), next.time)
        assertTrue(next.pieces > 0)
        assertEquals(30f, next.newestX, 1e-3f)
        // The posted hold-end callback, when it comes, draws an ordinary frame.
        assertTrue(rig.drawn.any { it.time == rig.vsync(62) })

        // Cancelled 10 ms into the hold, with an older trail ageing out: the next vsync draws it.
        val c = Rig()
        val first = samples(c.vsync(10) - 40L, c.vsync(30))
        c.run(
            9, 31,
            listOf(at(c.vsync(10) - 1L) { start(c.vsync(10) - 1L, first.subList(0, 5)) }) +
                first.drop(5).map { (x, t) -> at(t) { add(x, t) } } + at(c.vsync(30) + 1L) { lift(c.vsync(30) + 1L) },
        )
        val w0 = c.vsync(60)
        c.run(32, 59)
        c.run(60, 80, listOf(at(w0 - 1L) { start(w0 - 1L, samples(w0 - 40L, w0 - 1L, x0 = 400f)) }, at(w0 + 10L) { cancel(w0 + 10L) }))
        val afterCancel = c.drawn.first { it.time > w0 }
        assertEquals(c.vsync(61), afterCancel.time)
        assertTrue(afterCancel.pieces > 0)
        assertTrue(afterCancel.newestX < 400f)
    }

    /**
     * With no fingertip dot the ribbon shows a sample only in the frame after the one that had it, so the
     * frames must go on while the finger moves and once it stops: every vsync from the hold's end on is
     * drawn, each frame's ribbon ends on the newest sample the frame before had, and the frame after the
     * finger stopped has the last sample in it. After the lift the next frame has every sample.
     */
    @Test fun movesAndAStopAskTheFramesThatCatchTheRibbonUp() {
        val rig = Rig()
        val v0 = rig.vsync(60)
        // Samples every 8 ms, 6 px apart, until 1 200 ms; the finger then rests (no events) until it lifts at 1 400.
        val moves = samples(v0 + 3L, 1_200L, x0 = 30f)
        val events = ArrayList<Pair<Long, Rig.() -> Unit>>()
        events.add(v0 - 1L to { start(v0 - 1L, samples(v0 - 40L, v0 - 1L)) })
        for ((x, t) in moves) events.add(t to { add(x, t) })
        events.add(1_400L to { lift(1_400L) })
        rig.run(59, 100, events)
        val all = samples(v0 - 40L, v0 - 1L) + moves
        fun newestBy(t: Long): Float = all.last { it.second <= t }.first
        val shown = rig.drawn.filter { it.time >= rig.vsync(62) && it.time <= rig.vsync(100) }
        assertEquals((62..100).map { rig.vsync(it) }, shown.map { it.time })
        for (i in 1 until shown.size) {
            val f = shown[i]
            assertEquals("frame at ${f.time}", newestBy(shown[i - 1].time), f.newestX, 1e-3f)
        }
        // The first frame after the last sample's own frame reaches it.
        val last = moves.last()
        val caughtUp = shown.first { it.time > last.second && shown.any { b -> b.time in last.second until it.time } }
        assertEquals(last.first, caughtUp.newestX, 1e-3f)
        // The lift: the next frame has every sample (the rest changed nothing).
        assertEquals(last.first, rig.drawn.first { it.time >= 1_400L }.newestX, 1e-3f)
    }

    @Test fun anOlderTrailWaitsForTheHoldEndFrameAndIsDrawnAsOldAsItIsThen() {
        val rig = Rig()
        // Stroke 1 from 0.40 s to its lift at 0.60 s; stroke 2 recognised 0.75 s after the lift, in the last
        // 170 ms of stroke 1's life.
        val s1 = samples(400L, 600L)
        val events = ArrayList<Pair<Long, Rig.() -> Unit>>()
        events.add(399L to { start(399L, s1.subList(0, 3)) })
        for ((x, t) in s1.drop(3)) events.add(t to { add(x, t) })
        events.add(601L to { lift(601L) })
        val k2 = 81
        val v2 = rig.vsync(k2)
        events.add(v2 - 1L to { start(v2 - 1L, samples(v2 - 40L, v2 - 1L, x0 = 600f)) })
        rig.run(23, k2 + 6, events)
        // Before stroke 2 the old tail draws every vsync.
        assertTrue((70 until k2).all { k -> rig.drawn.any { it.time == rig.vsync(k) } })
        // The frame of recognition draws it; then none until the hold-end frame (vsync k2 + 2).
        assertTrue(rig.drawn.any { it.time == v2 && it.pieces > 0 })
        assertNull(rig.drawn.firstOrNull { it.time == rig.vsync(k2 + 1) })
        val end = rig.drawn.first { it.time == rig.vsync(k2 + 2) }
        // There stroke 1 is as narrow as its age at that frame makes it: its newest piece ends on the
        // 600 ms sample. Stroke 2's ribbon is new, at the head's width.
        val tail = end.widths.filter { it < HEAD * 0.5f }
        assertTrue(tail.isNotEmpty())
        assertEquals(TrailPoints.widthAt(end.time - 600L, HEAD), tail.max(), 1e-3f)
        assertTrue(end.widths.any { it == HEAD })
    }

    @Test fun withNoViewToAskEveryFrameOfTheHoldIsDrawn() {
        val rig = Rig(canAsk = false)
        val v0 = recognised(rig, moves = true)
        assertEquals(0, rig.requests)
        val hold = rig.drawn.filter { it.time >= v0 && it.time <= rig.vsync(62) }
        assertEquals(listOf(rig.vsync(60), rig.vsync(61), rig.vsync(62)), hold.map { it.time })
        assertEquals(listOf(0, 0), hold.take(2).map { it.pieces })
        assertTrue(hold[2].pieces > 0)
    }

    @Test fun theHoldEndFrameAt120Hz() {
        val rig = Rig(periodUs = 8_333L)
        val v0 = rig.vsync(60)
        val events = ArrayList<Pair<Long, Rig.() -> Unit>>()
        events.add(v0 - 1L to { start(v0 - 1L, samples(v0 - 40L, v0 - 1L)) })
        for ((x, t) in samples(v0 + 3L, v0 + 100L, x0 = 40f)) events.add(t to { add(x, t) })
        rig.run(59, 90, events)
        val first = rig.drawn.first { it.time > v0 }
        // The first vsync at or after the hold's end: three frames after recognition.
        assertEquals((60..90).map { rig.vsync(it) }.first { it >= v0 + TrailPoints.RECOGNITION_EMPTY_MS }, first.time)
        assertTrue(first.pieces > 0)
        // Its ribbon ends on the newest sample a 60 Hz frame before it (HOLD_END_LAG_MS), past the
        // samples the frame of recognition had (to 24 px).
        val all = samples(v0 - 40L, v0 - 1L) + samples(v0 + 3L, v0 + 100L, x0 = 40f)
        val want = all.last { it.second <= first.time - TrailPoints.HOLD_END_LAG_MS }.first
        assertTrue(want > 24f)
        assertEquals(want, first.newestX, 1e-3f)
    }

    @Test fun moveAsksFrameAndTheCallbacksDelay() {
        val f = TrailHoldFrames()
        // Not held: every move asks for a frame.
        assertTrue(f.moveAsksFrame(TrailPoints.NO_HOLD_END, 1_000L))
        // Held with the hold-end frame asked for: not until its time.
        f.requestAt(1_025L, canAsk = true)
        assertEquals(1_025L, f.heldUntil(1_025L))
        assertFalse(f.moveAsksFrame(1_025L, 1_010L))
        assertFalse(f.drawAsksNextFrame(1_025L))
        assertTrue(f.moveAsksFrame(1_025L, 1_025L))
        // The hold over, lifted or dropped (TrailPoints.holdEnd is NO_HOLD_END then): frames as usual.
        assertTrue(f.moveAsksFrame(TrailPoints.NO_HOLD_END, 1_010L))
        assertTrue(f.drawAsksNextFrame(TrailPoints.NO_HOLD_END))
        assertEquals(15L, TrailHoldFrames.delay(1_025L, 1_010L))
        assertEquals(0L, TrailHoldFrames.delay(1_000L, 1_010L))
    }

    private companion object {
        const val HEAD = 30f
    }
}
