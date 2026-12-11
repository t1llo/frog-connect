package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideTrail
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

class TrailPointsTest {
    /**
     * Gboard's ribbon by the age of its sample: r08 rec_glide, light, the path point at x = 600 on h-e
     * (drawn at about 0.80 s) followed frame by frame. Width: the pixels of a vertical cut with blue minus
     * red more than 12 above the key; opacity: the cut's core excess as a share of the head's (71).
     */
    private val gboard = listOf(
        0L to (40f to 1f), 90L to (40f to 1f), 140L to (36f to 0.89f), 190L to (33f to 0.86f),
        230L to (32f to 0.79f), 290L to (32f to 0.75f), 350L to (28f to 0.69f), 400L to (26f to 0.65f),
        460L to (21f to 0.58f), 500L to (20f to 0.54f), 560L to (17f to 0.44f), 600L to (16f to 0.38f),
        670L to (12f to 0.32f), 710L to (9f to 0.25f), 790L to (6f to 0.24f), 840L to (2f to 0.18f),
        870L to (0f to 0.13f),
    )

    /** The head on the 1080 px capture, where a key-area dp is 3 px. */
    private val head = GlideTrail.HEAD_WIDTH_DP * 3f

    /** A vertical cut through h-e (from (647,1877) to (272,1726)) is 1 / cos 22 degrees as long as the ribbon is wide. */
    private val heSlant = 1f / cos(atan2(151f, 375f))

    @Test fun widthAndOpacityAgeAsGboards() {
        val wrong = ArrayList<String>()
        for ((age, measured) in gboard) {
            val w = TrailPoints.widthAt(age, head) * heSlant
            val a = TrailPoints.alphaAt(age, 1f)
            if (abs(w - measured.first) > 3f) wrong.add("width at $age ms: $w, Gboard ${measured.first}")
            if (abs(a - measured.second) > 0.06f) wrong.add("opacity at $age ms: $a, Gboard ${measured.second}")
        }
        assertTrue("$wrong", wrong.isEmpty())
        // Gone by about 930 ms (Gboard): nothing drawn from LIFETIME_MS on, whatever happens.
        for (age in TrailPoints.LIFETIME_MS..5_000L step 10) assertEquals("width at $age ms", 0f, TrailPoints.widthAt(age, head), 0f)
        assertTrue(TrailPoints.LIFETIME_MS in 870L..930L)
        // The head's width and colour for the first 90 ms (a sample a frame newer than the clock too), then
        // ever thinner and paler: no floor.
        assertEquals(head, TrailPoints.widthAt(-5, head), 0f)
        assertEquals(GlideTrail.HEAD_ALPHA, TrailPoints.alphaAt(TrailPoints.HOLD_MS, GlideTrail.HEAD_ALPHA), 0f)
        var lastW = Float.MAX_VALUE
        var lastA = Float.MAX_VALUE
        for (age in 0L..1_200L) {
            val w = TrailPoints.widthAt(age, head)
            val a = TrailPoints.alphaAt(age, 1f)
            assertTrue(w <= lastW && a <= lastA)
            lastW = w
            lastA = a
        }
        assertTrue(TrailPoints.widthAt(800, head) < head * 0.15f)
        assertTrue(TrailPoints.alphaAt(800, 1f) < 0.25f)
    }

    /** The trail's constants as fitted to Gboard's r08 rec_glide (GlideTrailInkTest holds the fit). */
    @Test fun theTrailIsDrawnWithTheFittedConstants() {
        assertEquals(12f, GlideTrail.HEAD_WIDTH_DP, 0f)
        assertEquals(0.97f, GlideTrail.HEAD_ALPHA, 0f)
        assertEquals(0.94f, GlideTrail.HEAD_ALPHA_DARK, 0f)
        assertEquals(90L, TrailPoints.HOLD_MS)
        assertEquals(920L, TrailPoints.WIDTH_END_MS)
        assertEquals(960L, TrailPoints.ALPHA_END_MS)
        assertEquals(TrailPoints.WIDTH_END_MS, TrailPoints.LIFETIME_MS)
    }

    /**
     * The head's core as the recording shows it: the enter key's colour records (175,195,252) on its own,
     * the keys and the background below it as (251,251,253) and (236,236,239) in light, (46,48,52) and
     * (26,28,32) in dark. Gboard's core records (179,196,250) in light and (166,186,238) in dark (166-168,
     * 186-188, 238-240 over the keys and between them); r08's opaque dark head recorded (175,195,252).
     */
    @Test fun theHeadsCoreRecordsAsGboards() {
        val enter = intArrayOf(175, 195, 252)
        fun over(under: IntArray, alpha: Float) = IntArray(3) { c -> (under[c] + alpha * (enter[c] - under[c])).roundToInt() }
        fun near(a: IntArray, b: IntArray) = (0 until 3).all { abs(a[it] - b[it]) <= 3 }
        for (under in listOf(intArrayOf(251, 251, 253), intArrayOf(236, 236, 239))) {
            val core = over(under, GlideTrail.HEAD_ALPHA)
            assertTrue("light ${core.toList()}", near(core, intArrayOf(179, 196, 250)))
        }
        for (under in listOf(intArrayOf(46, 48, 52), intArrayOf(26, 28, 32))) {
            val core = over(under, GlideTrail.HEAD_ALPHA_DARK)
            assertTrue("dark ${core.toList()}", near(core, intArrayOf(166, 186, 238)))
        }
    }

    /** One straight stroke along x, a sample every [stepMs] ms 40 px apart from [t0]; returns the time of the last. */
    private fun stroke(p: TrailPoints, samples: Int, t0: Long, stepMs: Long, x0: Float = 0f, y: Float = 0f): Long {
        for (i in 0 until samples) p.add(x0 + i * 40f, y, t0 + i * stepMs, minStep = 3f, subStep = 9f)
        return t0 + (samples - 1) * stepMs
    }

    private class Piece(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val time: Long)

    /** The pieces a frame draws once the frame before it has had every sample there is ([TrailPoints.markShown]). */
    private fun pieces(p: TrailPoints): List<Piece> {
        p.markShown()
        return shownPieces(p)
    }

    /** The pieces as the next frame draws them: up to the samples the last frame had. */
    private fun shownPieces(p: TrailPoints): List<Piece> {
        val out = ArrayList<Piece>()
        p.forEachPiece { x0, y0, x1, y1, time -> out.add(Piece(x0, y0, x1, y1, time)) }
        return out
    }

    /** A piece as a frame draws it: its ends, width and opacity. */
    private class Drawn(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val width: Float, val alpha: Float)

    /** One frame as GlideTrail draws it ([TrailPoints.drawFrame]): its pieces, the only things it draws. */
    private fun frame(p: TrailPoints, now: Long): List<Drawn> {
        val out = ArrayList<Drawn>()
        p.drawFrame(now, head, 1f) { x0, y0, x1, y1, width, alpha -> out.add(Drawn(x0, y0, x1, y1, width, alpha)) }
        return out
    }

    /**
     * The ribbon runs a frame behind the finger with nothing ahead of it (r18c: Gboard's ribbon is whole
     * up to its head in every recorded frame, no fingertip dot apart from it): the pieces end on the
     * newest sample the last frame had, and a sample that came since shows in the next frame; the lift
     * shows every sample at once.
     */
    @Test fun theRibbonRunsAFrameBehindTheFingertip() {
        val p = TrailPoints(256)
        stroke(p, 4, 1_000L, 40L)
        p.markShown()
        assertFalse(p.lagging)
        // Caught up: the ribbon reaches the fingertip (the head, 120 px along).
        assertEquals(120f, shownPieces(p).last().x1, 0f)
        // Two samples come before the next frame: it draws the ribbon to 120 and nothing past it.
        p.add(160f, 0f, 1_160L, minStep = 3f, subStep = 9f)
        p.add(200f, 0f, 1_200L, minStep = 3f, subStep = 9f)
        assertTrue(p.lagging)
        assertFalse(p.headShown)
        val lagging = shownPieces(p)
        assertEquals(120f, lagging.last().x1, 1e-3f)
        assertTrue(lagging.all { it.x0 <= 120f + 1e-3f && it.x1 <= 120f + 1e-3f })
        assertTrue(p.shownSize < p.drawnSize)
        val drawn = frame(p, 1_210L)
        assertEquals(lagging.size, drawn.size)
        assertTrue(drawn.all { it.x0 <= 120f + 1e-3f && it.x1 <= 120f + 1e-3f })
        // The next frame's ribbon reaches the newest sample, at the head's width and colour.
        assertFalse(p.lagging)
        val next = frame(p, 1_226L)
        assertEquals(200f, next.last().x1, 0f)
        assertEquals(head, next.last().width, 0f)
        assertEquals(1f, next.last().alpha, 0f)
        // A sample after that, then the lift before the next frame: everything shows.
        p.add(240f, 0f, 1_240L, minStep = 3f, subStep = 9f)
        p.finish(subStep = 9f)
        assertFalse(p.lagging)
        val lifted = frame(p, 1_250L)
        assertEquals(240f, lifted.last().x1, 1e-3f)
    }

    /**
     * The frame a glide is recognised in shows nothing of it, nor do those within
     * [TrailPoints.RECOGNITION_EMPTY_MS] after it (Gboard: one empty recorded frame before the first
     * ribbon in each of its four recordings); what is left of the last glide still ages out in them. The
     * frame after them shows the ribbon through the samples there were at the last of them, and nothing
     * ahead of it.
     */
    @Test fun theFrameOfRecognitionShowsNothingOfTheNewStroke() {
        val p = TrailPoints(256)
        stroke(p, 6, 1_000L, 40L)
        p.finish(subStep = 9f)
        val old = frame(p, 1_250L)
        assertTrue(old.isNotEmpty())
        // Recognised at the third sample: the stroke starts with the path so far.
        p.start()
        stroke(p, 3, 1_400L, 40L, y = 300f)
        assertTrue(p.holding)
        val recognised = frame(p, 1_485L)
        assertTrue(recognised.isNotEmpty() && recognised.all { it.y0 == 0f && it.y1 == 0f })
        // The next 60 Hz frame is within 25 ms of it: still none of the new stroke, nor its rest.
        p.add(120f, 300f, 1_490L, minStep = 3f, subStep = 9f)
        val held = frame(p, 1_501L)
        assertTrue(held.isNotEmpty() && held.all { it.y0 == 0f && it.y1 == 0f })
        assertTrue(p.holding)
        // A fifth sample before the third frame (33 ms on): the ribbon to the fourth (120 px along), nothing at the fifth.
        p.add(160f, 300f, 1_510L, minStep = 3f, subStep = 9f)
        val shown = frame(p, 1_518L)
        assertFalse(p.holding)
        val ribbon = shown.filter { it.y1 == 300f }
        assertEquals(120f, ribbon.last().x1, 1e-3f)
        assertTrue(ribbon.all { it.x0 <= 120f + 1e-3f && it.x1 <= 120f + 1e-3f })
        // Dropped (it typed nothing): the old stroke as it was, none of the new one.
        p.dropStroke()
        assertTrue(frame(p, 1_534L).all { it.y0 == 0f && it.y1 == 0f })
    }

    /**
     * The hold is timed from the frame of recognition, whenever it comes, and at any refresh rate lasts
     * about one recorded frame: 33 ms at 60 Hz (two empty frames) and 90 Hz (three), 25 at 120 (three).
     * A lift in it ends it: the next frame shows the whole stroke.
     */
    @Test fun theNewStrokeIsHeldBackForAboutOneRecordedFrame() {
        for ((hz, empty) in listOf(60 to 2, 90 to 3, 120 to 3)) {
            for (phase in 0 until 8) {
                val p = TrailPoints(256)
                p.start()
                stroke(p, 3, 1_000L, 40L)
                var frames = 0
                var k = 0
                var now: Long
                while (true) {
                    now = 1_081L + phase + (k++ * 1000L + hz / 2) / hz
                    val drawn = frame(p, now)
                    if (drawn.isNotEmpty()) break
                    frames++
                }
                assertEquals("$hz Hz phase $phase", empty, frames)
                assertTrue("$hz Hz phase $phase: ${now - 1_081L - phase} ms", now - 1_081L - phase in 25L..34L)
            }
        }
        val p = TrailPoints(256)
        p.start()
        stroke(p, 3, 1_000L, 40L)
        assertTrue(frame(p, 1_081L).isEmpty())
        p.finish(subStep = 9f)
        assertFalse(p.holding)
        val lifted = frame(p, 1_090L)
        assertEquals(80f, lifted.last().x1, 1e-3f)
    }

    /**
     * When the hold ends is known from the frame of recognition on ([TrailPoints.holdEnd]): that frame's
     * time plus [TrailPoints.RECOGNITION_EMPTY_MS], until the hold ends, the stroke lifts or is dropped.
     * GlideTrail draws no frame before it (nothing of the stroke would show), only the one at it: that
     * frame shows the ribbon through the samples the frame of recognition had, as a frame drawn between
     * would have left the same to show.
     */
    @Test fun theHoldEndIsKnownFromTheFrameOfRecognition() {
        val p = TrailPoints(256)
        assertEquals(TrailPoints.NO_HOLD_END, p.holdEnd)
        p.start()
        stroke(p, 3, 1_000L, 40L)
        // Before the frame of recognition the hold has no end yet: that frame is asked for as usual.
        assertTrue(p.holding)
        assertEquals(TrailPoints.NO_HOLD_END, p.holdEnd)
        assertTrue(frame(p, 1_090L).isEmpty())
        assertEquals(1_090L + TrailPoints.RECOGNITION_EMPTY_MS, p.holdEnd)
        // Moves in the hold: no frame for them (60 Hz vsyncs at 1 107 and 1 123 are skipped).
        p.add(120f, 0f, 1_100L, minStep = 3f, subStep = 9f)
        p.add(160f, 0f, 1_120L, minStep = 3f, subStep = 9f)
        assertEquals(1_115L, p.holdEnd)
        // The frame at the hold's end (the first vsync from then on): the ribbon to the fourth sample, the
        // newest the skipped vsync before it (1 107) had (120 px along), a frame behind the finger, not to
        // the third, all the frame of recognition had (80 px); nothing of the fifth.
        val shown = frame(p, 1_123L)
        assertFalse(p.holding)
        assertEquals(TrailPoints.NO_HOLD_END, p.holdEnd)
        assertEquals(120f, shown.last().x1, 1e-3f)
        assertTrue(shown.all { it.x1 <= 120f + 1e-3f })
        // The next frame catches up as usual.
        assertEquals(160f, frame(p, 1_140L).last().x1, 1e-3f)
        // A hold-end frame with no sample old enough keeps what the frame of recognition had.
        val q = TrailPoints(256)
        q.start()
        stroke(q, 3, 2_000L, 40L)
        frame(q, 2_081L)
        q.add(120f, 0f, 2_100L, minStep = 3f, subStep = 9f)
        q.add(160f, 0f, 2_104L, minStep = 3f, subStep = 9f)
        assertEquals(80f, frame(q, 2_106L).last().x1, 1e-3f)
        // A lift or a drop in the hold ends it: the next frame draws at once.
        for (end in 0 until 2) {
            p.start()
            stroke(p, 3, 1_200L, 40L, y = 50f)
            frame(p, 1_290L)
            assertEquals(1_315L, p.holdEnd)
            if (end == 0) p.finish(subStep = 9f) else p.dropStroke()
            assertEquals(TrailPoints.NO_HOLD_END, p.holdEnd)
        }
        p.start()
        frame(p, 1_400L)
        p.clear()
        assertEquals(TrailPoints.NO_HOLD_END, p.holdEnd)
    }

    /** After the lift the next frame shows the whole ribbon, whenever it comes, and the stroke only ages from then on. */
    @Test fun theLiftShowsTheWholeRibbonInTheNextFrame() {
        for (framesBefore in 0..2) {
            val p = TrailPoints(256)
            p.start()
            for (i in 0 until 8) {
                p.add(i * 40f, 0f, 1_000L + 40L * i, minStep = 3f, subStep = 9f)
                if (i < framesBefore * 3) frame(p, 1_005L + 40L * i)
            }
            p.finish(subStep = 9f)
            for (now in 1_300L..2_300L step 16) {
                val drawn = frame(p, now)
                assertTrue("frame at $now", drawn.all { it.x0 <= 280f + 1e-3f && it.x1 <= 280f + 1e-3f })
                if (now == 1_300L) assertEquals(280f, drawn.last().x1, 1e-3f)
            }
        }
    }

    /**
     * A finger resting on a key is caught up with at once: the frame after it stopped has the ribbon on
     * the spot, as fresh as the last event there, and nothing apart from it.
     */
    @Test fun aRestingFingerIsCaughtUpWithAndKeptFresh() {
        val p = TrailPoints(256)
        val last = stroke(p, 5, 1_000L, 40L)
        frame(p, last + 5L)
        for (k in 1..3) p.add(160f, 1f, last + 41L * k, minStep = 3f, subStep = 9f)
        val drawn = frame(p, last + 130L)
        assertEquals(160f, drawn.last { it.y1 == 0f }.x1, 0f)
        // The rest on the ribbon's end, aged from the last event there (7 ms): all the head's width and
        // colour, not those of the sample 130 ms old.
        val rest = drawn.last()
        assertTrue(rest.x0 == 160f && rest.x1 == 160f && rest.y0 == 0f && rest.y1 == 0f)
        assertEquals(head, rest.width, 0f)
        assertEquals(1f, rest.alpha, 0f)
        assertTrue(TrailPoints.alphaAt(130L, 1f) < 1f)
        assertTrue(drawn.all { it.x1 <= 160f })
    }

    @Test fun theRibbonReachesTheFingertip() {
        val p = TrailPoints(256)
        // Sparse samples, a key apart, as the eval's injected events come.
        val xs = floatArrayOf(0f, 107f, 214f, 321f)
        for (i in xs.indices) p.add(xs[i], 0f, 1_000L + 40L * i, minStep = 3f, subStep = 9f)
        assertTrue(p.hasHead)
        val pieces = pieces(p)
        assertEquals(p.drawnSize - 1, pieces.size)
        // One after the other, oldest first, from the first sample to the fingertip.
        assertEquals(0f, pieces.first().x0, 0f)
        for (i in 1 until pieces.size) {
            assertEquals(pieces[i - 1].x1, pieces[i].x0, 0f)
            assertTrue(pieces[i].time >= pieces[i - 1].time)
        }
        val last = pieces.last()
        assertEquals(p.headX, last.x1, 0f)
        assertEquals(p.headY, last.y1, 0f)
        // Its newer end is the fingertip's sample, the newest time.
        assertEquals(1_120L, last.time)
        assertEquals(p.headTime, last.time)
        // Its straight last piece starts where the smoothed ribbon ends (the sample before the head).
        assertEquals(214f, last.x0, 1e-3f)
        // A single point is one piece with both ends on it: a dot.
        val one = TrailPoints(16)
        one.add(5f, 5f, 7L, minStep = 3f, subStep = 9f)
        val dot = pieces(one).single()
        assertTrue(dot.x0 == dot.x1 && dot.y0 == dot.y1)
        assertEquals(7L, dot.time)
    }

    /** Each smoothed point is as old as the samples around it: times run on with the path, between theirs. */
    @Test fun smoothedPointsFollowTheSamplesInOrderAndInTime() {
        val p = TrailPoints(256)
        // A right angle sampled coarsely: (0,0) → (40,0) → (80,0) → (80,40) → (80,80), 16 ms apart.
        val xs = floatArrayOf(0f, 40f, 80f, 80f, 80f)
        val ys = floatArrayOf(0f, 0f, 0f, 40f, 80f)
        for (i in xs.indices) p.add(xs[i], ys[i], 100L + 16L * i, minStep = 1f, subStep = 5f)
        assertTrue(p.hasHead)
        assertEquals(80f, p.headX, 0f)
        assertEquals(80f, p.headY, 0f)
        assertEquals(164L, p.headTime)
        p.finish(subStep = 5f)
        assertFalse(p.hasHead)
        // Starts and ends on the samples, passes every sample at its own time.
        assertEquals(0f, p.x(0), 0f)
        assertEquals(80f, p.y(p.size - 1), 1e-3f)
        for (i in xs.indices) {
            val at = (0 until p.size).firstOrNull { abs(p.x(it) - xs[i]) < 1e-3f && abs(p.y(it) - ys[i]) < 1e-3f }
            assertTrue("sample $i on the curve", at != null)
            assertEquals(100L + 16L * i, p.time(at!!))
        }
        for (i in 1 until p.size) {
            assertTrue(p.time(i) >= p.time(i - 1))
            assertTrue("gap at $i", hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1)) <= 8f)
        }
    }

    /**
     * A finger resting on a spot keeps it fresh with every event it sends there, adding no points: on
     * Gboard's rec_glide the finger holds 'l' for six events (41 ms apart, the last at about 1.475 s), the
     * core there stays at 69 over the key until the finger leaves (1.501 to 1.622 s) while the stretch
     * before it fades, then fades from that last event: 56 at 1.729 s, 34 at 1.992 s.
     */
    @Test fun aRestingFingerKeepsItsSpotFreshWhileItsEventsCome() {
        val p = TrailPoints(256)
        val last = stroke(p, 6, 1_000L, 40L)
        val size = p.size
        assertEquals(TrailPoints.NO_REST, p.restTime)
        // Six more events on the same spot, a pixel off at most.
        var rest = last
        for (k in 1..6) {
            rest = last + 41L * k
            p.add(200f + (k % 2), 0.5f, rest, minStep = 3f, subStep = 9f)
        }
        assertEquals(size, p.size)
        assertEquals(last, p.headTime)
        assertEquals(rest, p.restTime)
        // Drawn as before, then a dot on the head as fresh as the last event: the head keeps all its
        // colour while the ribbon behind it ages.
        val resting = pieces(p)
        val dot = resting.last()
        assertTrue(dot.x0 == 200f && dot.x1 == 200f && dot.y0 == 0f && dot.y1 == 0f)
        assertEquals(rest, dot.time)
        assertEquals(last, resting[resting.size - 2].time)
        assertEquals(1f, TrailPoints.alphaAt(rest + 30L - dot.time, 1f), 0f)
        // Still to be drawn a lifetime after the last move, while the events come.
        assertTrue(p.dropExpired(rest - 1L))
        // The finger moves on: the spot stays in the ribbon as fresh as its last event and fades from it.
        p.add(240f, 0f, rest + 41L, minStep = 3f, subStep = 9f)
        p.add(280f, 0f, rest + 82L, minStep = 3f, subStep = 9f)
        assertEquals(TrailPoints.NO_REST, p.restTime)
        val moved = pieces(p)
        val spot = moved.single { it.x0 == 200f && it.x1 == 200f && it.time == rest }
        // The segment after it ages from when the finger left the spot, not from when it came.
        val after = moved.filter { it.x1 > 200f && it.x1 < 240f }
        assertTrue(after.isNotEmpty() && after.all { it.time in rest..rest + 41L })
        val heldAt69 = 69f
        assertEquals(56f / heldAt69, TrailPoints.alphaAt(1_729L - 1_475L, 1f), 0.06f)
        assertEquals(34f / heldAt69, TrailPoints.alphaAt(1_992L - 1_475L, 1f), 0.06f)
        // 300 ms on, the spot is still wider than the stretch before it, which aged from the last move.
        val now = rest + 300L
        assertTrue(TrailPoints.widthAt(now - spot.time, 36f) > TrailPoints.widthAt(now - last, 36f))
    }

    /** A finger that sends no events adds nothing: the whole ribbon ages, its head too, and is gone a lifetime later. */
    @Test fun aSilentFingerLetsItsHeadAge() {
        val p = TrailPoints(256)
        val last = stroke(p, 6, 1_000L, 40L)
        assertTrue(p.hasHead)
        assertEquals(TrailPoints.NO_REST, p.restTime)
        assertTrue(p.dropExpired(last - 1L))
        assertFalse(p.dropExpired(last))
    }

    /**
     * After the lift only ageing changes the ribbon: the same pieces, the tail's going first, and the last
     * segment gone 0.9 s after the lift when the lift comes 40 ms after the last move, as on Gboard's
     * rec_glide (its last segment fades out 0.7 to 0.9 s after the lift).
     */
    @Test fun afterTheLiftTheRibbonOnlyAges() {
        val p = TrailPoints(256)
        val last = stroke(p, 12, 1_000L, 40L)
        val lift = last + 40L
        p.finish(subStep = 9f)
        val atLift = pieces(p)
        assertTrue(atLift.size > 10)
        var shown = atLift.size
        for (now in lift..lift + 1_000L step 20) {
            val alive = p.dropExpired(now - TrailPoints.LIFETIME_MS)
            val after = pieces(p)
            // What is left is the newest part of the ribbon as it was at the lift, piece for piece.
            val offset = atLift.size - after.size
            for ((k, piece) in after.withIndex()) {
                val was = atLift[offset + k]
                assertTrue(piece.x0 == was.x0 && piece.x1 == was.x1 && piece.time == was.time)
            }
            assertTrue(after.size <= shown)
            shown = after.size
            // Every piece still held is still to be seen.
            for (piece in after) assertTrue(TrailPoints.widthAt(now - piece.time, 36f) > 0f || now - piece.time >= TrailPoints.LIFETIME_MS)
            if (now < last + TrailPoints.LIFETIME_MS) assertTrue("at +${now - lift} ms", alive)
        }
        assertFalse(p.dropExpired(lift + 900L - TrailPoints.LIFETIME_MS + 1))
        assertEquals(0, p.size)
        // The tail went first: 700 ms after the lift the older half of a 440 ms stroke is gone (its samples
        // a lifetime old), the newer half still there.
        val q = TrailPoints(256)
        stroke(q, 12, 1_000L, 40L)
        q.finish(subStep = 9f)
        assertTrue(q.dropExpired(lift + 700L - TrailPoints.LIFETIME_MS))
        assertTrue("${q.x(0)}", q.x(0) in 200f..300f)
    }

    /** A new stroke is never joined to what is left of the last one, which ages out on its own. */
    @Test fun aNewStrokeLeavesTheLastOneToAgeOut() {
        val p = TrailPoints(256)
        val end = stroke(p, 6, 1_000L, 40L)
        p.finish(subStep = 9f)
        val first = p.size
        p.start()
        stroke(p, 4, end + 700L, 40L, x0 = 500f, y = 300f)
        // Past the frames of recognition, which show none of it.
        p.beginFrame(end + 830L)
        p.beginFrame(end + 830L + TrailPoints.RECOGNITION_EMPTY_MS)
        val pieces = pieces(p)
        assertTrue(pieces.any { it.y1 == 300f })
        // No piece from the old stroke's end (200, 0) to the new one's start (500, 300).
        assertTrue(pieces.none { it.x0 <= 200f && it.y0 == 0f && it.y1 == 300f })
        assertTrue(p.startsStroke(first))
        assertEquals(500f, p.x(first), 0f)
        // The old stroke goes first; the new one stays.
        assertTrue(p.dropExpired(end + 10L))
        assertEquals(500f, p.x(0), 0f)
        assertTrue(p.startsStroke(0))
        // Dropping the new stroke (a glide that typed nothing) leaves nothing of it.
        p.dropStroke()
        assertEquals(0, p.drawnSize)
    }

    @Test fun droppingAStrokeKeepsTheOneBefore() {
        val p = TrailPoints(256)
        stroke(p, 6, 1_000L, 40L)
        p.finish(subStep = 9f)
        val kept = p.size
        p.start()
        // Started, nothing added yet: nothing of it to drop.
        p.dropStroke()
        assertEquals(kept, p.size)
        p.start()
        stroke(p, 5, 2_000L, 40L, x0 = 400f)
        assertTrue(p.size > kept)
        p.dropStroke()
        assertEquals(kept, p.size)
        assertFalse(p.hasHead)
        assertEquals(200f, p.x(kept - 1), 1e-3f)
    }

    @Test fun samplesCloserThanTheMinimumStepAreSkipped() {
        val p = TrailPoints(64)
        p.add(0f, 0f, 0L, minStep = 3f, subStep = 5f)
        p.add(1f, 1f, 16L, minStep = 3f, subStep = 5f)
        assertEquals(1, p.size)
        assertFalse(p.hasHead)
        assertEquals(0L, p.time(0))
        // Only its time counts: the first spot is fresh as of then.
        assertEquals(16L, p.restTime)
        assertEquals(listOf(0L, 16L), pieces(p).map { it.time })
        // Left, the spot keeps that time in the ribbon, and the way from it starts then.
        p.add(10f, 0f, 32L, minStep = 3f, subStep = 5f)
        assertEquals(listOf(0L, 16L), (0 until p.size).map { p.time(it) })
        p.add(20f, 0f, 48L, minStep = 3f, subStep = 5f)
        assertTrue((2 until p.size).all { p.time(it) in 16L..32L })
    }

    @Test fun theOldestPointsGoFirstAndTheRingNeverOverflows() {
        val p = TrailPoints(32)
        for (i in 0 until 200) p.add(i * 10f, 0f, i.toLong(), minStep = 1f, subStep = 100f)
        assertEquals(32, p.size)
        // The newest points, the oldest left beginning what is left of the stroke.
        assertTrue(p.x(0) > 1500f)
        assertTrue(p.startsStroke(0))
        assertEquals(1990f, p.headX, 0f)
        p.clear()
        assertEquals(0, p.size)
        assertEquals(0, p.drawnSize)
        assertFalse(p.hasHead)
    }
}
