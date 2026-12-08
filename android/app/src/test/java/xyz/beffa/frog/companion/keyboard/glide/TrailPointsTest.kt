package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideTrail
import kotlin.math.abs
import kotlin.math.hypot

class TrailPointsTest {
    /**
     * Gboard's ribbon measured across its width in the rec_glide recording (1080 px wide phone, light
     * theme, h-e-l-l-o then w-o-r-l-d), by the age of the trail point in ms: (width px, accent opacity).
     * Past 665 ms the ribbon holds as a thin line (see aWholeWordStaysVisibleWhileItIsDrawn).
     */
    private val gboard = listOf(
        0L to (39f to 0.97f),
        150L to (34f to 0.89f),
        215L to (29f to 0.80f),
        280L to (26f to 0.73f),
        350L to (23f to 0.66f),
        415L to (21f to 0.58f),
        480L to (17f to 0.50f),
        580L to (14f to 0.40f),
        665L to (9f to 0.29f),
    )
    /**
     * Gboard's ribbon width by the age of the trail point, measured again on rec_glide (round 3, light)
     * at eleven fixed points of 'world', each followed frame by frame while the finger was down: the
     * ribbon's width across its axis at half its colour, in px. Frog's 39 px head measures 36 px the
     * same way on its own recording, so the widths are scaled by 39/36 to compare with
     * [TrailPoints.widthAt]. (Gboard keeps narrowing past 600 ms; Frog holds 16 px from there, see
     * aWholeWordStaysVisibleWhileItIsDrawn.)
     *
     * The round-4 brief asked for 26-32 px on the newest segment; these measurements put Gboard's at
     * 34-36 px in matched frames (its head is 36 px across at half its colour, 42 px at the stroke's
     * fastest), so Frog follows the measurement: 33-39 px on the newest 150 ms, see
     * theHeadIsBarelyWiderThanTheRibbonBehindIt.
     */
    private val gboardWidth = listOf(
        0L to 36f,
        100L to 34f,
        200L to 30.5f,
        300L to 26.5f,
        400L to 23f,
        500L to 19f,
        600L to 16f,
    )
    private val head = 39f
    /** The tapers on the 1080 px capture, where a key-area dp is 3 px (as [GlideTrail.HEAD_WIDTH_DP]). */
    private val widthTaper = GlideTrail.WIDTH_TAPER_DP * 3f
    private val alphaTaper = GlideTrail.ALPHA_TAPER_DP * 3f
    /**
     * px of path a millisecond along the last stretch of 'world' as rec_glide draws it (keyboard_capture.py's
     * glide_path: r-l-d, 1250 px in 12 events 33 ms apart), where the points followed frame by frame
     * aged: Gboard's measurements by age read as lengths behind the fingertip.
     */
    private val pace = 3.15f

    @Test fun widthFollowsGboardsRibbon() {
        assertEquals(39f, GlideTrail.HEAD_WIDTH_DP * 3f, 0.5f) // 13 dp at the 360 dp reference = 39 px
        for ((age, measured) in gboardWidth) {
            val w = TrailPoints.widthAt(age * pace, widthTaper, head)
            assertEquals("width at $age ms", measured * head / 36f, w, 3f)
        }
        // Further back is never wider.
        var last = Float.MAX_VALUE
        for (d in 0..20_000 step 10) {
            val w = TrailPoints.widthAt(d.toFloat(), widthTaper, head)
            assertTrue(w <= last)
            last = w
        }
    }

    @Test fun theHeadIsBarelyWiderThanTheRibbonBehindIt() {
        // Gboard's head is a round end on a near-constant ribbon, not a blob: at most 1.15x the newest
        // segment (the last 150 ms of the path).
        val newest = (0..150).map { TrailPoints.widthAt(it * pace, widthTaper, head) }.average().toFloat()
        assertTrue("newest segment $newest px", newest in 33f..39f)
        assertTrue("head ${head / newest}x the newest segment", head / newest <= 1.15f)
    }

    @Test fun opacityFollowsGboardsRibbon() {
        for ((age, measured) in gboard) {
            val a = TrailPoints.alphaAt(age * pace, alphaTaper, GlideTrail.HEAD_ALPHA)
            assertEquals("opacity at $age ms", measured.second, a, 0.06f)
        }
        var last = Float.MAX_VALUE
        for (d in 0..20_000 step 10) {
            val a = TrailPoints.alphaAt(d.toFloat(), alphaTaper, GlideTrail.HEAD_ALPHA)
            assertTrue(a <= last)
            last = a
        }
    }

    @Test fun aWholeWordStaysVisibleWhileItIsDrawn() {
        // Gboard keeps a word's whole path on screen during the stroke (h-e-l-l-o all visible), the
        // older segments as a ribbon of 16 px or more, never a hairline, at about 30% opacity, however
        // far back: the taper is by position, and nothing ages while the finger is down.
        for (d in 0..100_000 step 25) {
            assertTrue("width $d px back", TrailPoints.widthAt(d.toFloat(), widthTaper, head) >= 16f)
            assertTrue("opacity $d px back", TrailPoints.alphaAt(d.toFloat(), alphaTaper, GlideTrail.HEAD_ALPHA) >= 0.25f)
        }
        assertEquals(17f, TrailPoints.widthAt(widthTaper, widthTaper, head), 0.5f)
        assertEquals(TrailPoints.MIN_ALPHA, TrailPoints.alphaAt(alphaTaper, alphaTaper, GlideTrail.HEAD_ALPHA), 0f)
    }

    /**
     * The trail's constants as fitted to Gboard's rec_glide recordings (GlideTrailInkTest holds the fit:
     * peak ink, and the ink after the lift): a change here is a change to how the trail looks, to be
     * measured again.
     */
    @Test fun theTrailIsDrawnWithTheFittedConstants() {
        assertEquals(13f, GlideTrail.HEAD_WIDTH_DP, 0f)
        assertEquals(0.97f, GlideTrail.HEAD_ALPHA, 0f)
        assertEquals(1f, GlideTrail.HEAD_ALPHA_DARK, 0f)
        assertEquals(990f, GlideTrail.WIDTH_TAPER_DP, 0f)
        assertEquals(945f, GlideTrail.ALPHA_TAPER_DP, 0f)
        assertEquals(0.44f, TrailPoints.MIN_WIDTH, 0f)
        assertEquals(0.3f, TrailPoints.MIN_ALPHA, 0f)
        assertEquals(500f, TrailPoints.LIFT_FADE_MS, 0f)
        assertEquals(700f, TrailPoints.LIFT_ALPHA_MS, 0f)
    }

    @Test fun afterTheLiftTheRibbonThinsQuicklyThenGentlyAndHoldsItsColourAtFirst() {
        assertEquals(1f, TrailPoints.liftWidth(0), 0f)
        assertEquals(1f, TrailPoints.liftAlpha(0), 0f)
        // The width about halves by 200 ms and keeps thinning ever more slowly.
        assertEquals(0.52f, TrailPoints.liftWidth(200), 0.02f)
        assertTrue(TrailPoints.liftWidth(50) - TrailPoints.liftWidth(100) > TrailPoints.liftWidth(400) - TrailPoints.liftWidth(450))
        // The colour holds at first, then goes ever faster: the faint tail drops out of sight first.
        assertEquals(0.98f, TrailPoints.liftAlpha(100), 0.01f)
        assertEquals(0.67f, TrailPoints.liftAlpha(400), 0.02f)
        assertTrue(TrailPoints.liftWidth(TrailPoints.LIFT_FADE_MS.toLong() - 10) > 0f)
        assertTrue(TrailPoints.liftAlpha(TrailPoints.LIFT_FADE_MS.toLong() - 10) > 0f)
        assertEquals(0f, TrailPoints.liftWidth(TrailPoints.LIFT_FADE_MS.toLong()), 0f)
        assertEquals(0f, TrailPoints.liftAlpha(TrailPoints.LIFT_FADE_MS.toLong()), 0f)
        var lastW = Float.MAX_VALUE
        var lastA = Float.MAX_VALUE
        for (t in -10L..1_000L) {
            val w = TrailPoints.liftWidth(t)
            val a = TrailPoints.liftAlpha(t)
            assertTrue(w <= lastW && a <= lastA)
            lastW = w
            lastA = a
        }
    }

    @Test fun theRibbonReachesTheFingertip() {
        val p = TrailPoints(256)
        // Sparse samples, a key apart, as the eval's injected events come.
        val xs = floatArrayOf(0f, 107f, 214f, 321f)
        for (i in xs.indices) p.add(xs[i], 0f, minStep = 3f, subStep = 9f)
        assertTrue(p.hasHead)
        val pieces = ArrayList<FloatArray>()
        p.forEachPiece { x0, y0, d0, x1, y1, d1 -> pieces.add(floatArrayOf(x0, y0, d0, x1, y1, d1)) }
        assertEquals(p.drawnSize - 1, pieces.size)
        // One after the other, oldest first, from the first sample to the fingertip: no dot a sample ahead.
        assertEquals(0f, pieces.first()[0], 0f)
        for (i in 1 until pieces.size) {
            assertEquals(pieces[i - 1][3], pieces[i][0], 0f)
            assertTrue(pieces[i][2] >= pieces[i - 1][2])
        }
        val last = pieces.last()
        assertEquals(p.headX, last[3], 0f)
        assertEquals(p.headY, last[4], 0f)
        // Its far end is the fingertip, the whole path's length along (a straight one here).
        assertEquals(321f, last[5], 0.01f)
        assertEquals(p.headDistance, last[5], 0f)
        // Its straight last piece starts where the smoothed ribbon ends (the sample before the head).
        assertEquals(p.x(p.size - 1), last[0], 0f)
        assertEquals(214f, last[0], 1e-3f)
        // A single point has no pieces: GlideTrail draws it as a dot.
        val one = TrailPoints(16)
        one.add(5f, 5f, minStep = 3f, subStep = 9f)
        var count = 0
        one.forEachPiece { _, _, _, _, _, _ -> count++ }
        assertEquals(1, one.drawnSize)
        assertEquals(0, count)
    }

    @Test fun smoothedPointsFollowTheSamplesInOrder() {
        val p = TrailPoints(256)
        // A right angle sampled coarsely: (0,0) → (40,0) → (80,0) → (80,40) → (80,80).
        val xs = floatArrayOf(0f, 40f, 80f, 80f, 80f)
        val ys = floatArrayOf(0f, 0f, 0f, 40f, 80f)
        for (i in xs.indices) p.add(xs[i], ys[i], minStep = 1f, subStep = 5f)
        assertTrue(p.hasHead)
        assertEquals(80f, p.headX, 0f)
        assertEquals(80f, p.headY, 0f)
        p.finish(subStep = 5f)
        assertFalse(p.hasHead)
        // Starts and ends on the samples, passes every sample, each point as far along as the path to it.
        assertEquals(0f, p.x(0), 0f)
        assertEquals(80f, p.y(p.size - 1), 1e-3f)
        for (i in xs.indices) {
            val hit = (0 until p.size).any { abs(p.x(it) - xs[i]) < 1e-3f && abs(p.y(it) - ys[i]) < 1e-3f }
            assertTrue("sample $i on the curve", hit)
        }
        assertEquals(0f, p.distance(0), 0f)
        for (i in 1 until p.size) {
            val step = hypot(p.x(i) - p.x(i - 1), p.y(i) - p.y(i - 1))
            assertEquals(p.distance(i - 1) + step, p.distance(i), 1e-3f)
            assertTrue("gap at $i", step <= 8f)
        }
        // About the samples' path (the curve rounds the corner a little).
        assertEquals(160f, p.headDistance, 4f)
    }

    @Test fun samplesCloserThanTheMinimumStepAreSkipped() {
        val p = TrailPoints(64)
        p.add(0f, 0f, minStep = 3f, subStep = 5f)
        p.add(1f, 1f, minStep = 3f, subStep = 5f)
        assertEquals(1, p.size)
        assertFalse(p.hasHead)
    }

    @Test fun theOldestPointsGoFirstAndTheRingNeverOverflows() {
        val p = TrailPoints(32)
        for (i in 0 until 200) p.add(i * 10f, 0f, minStep = 1f, subStep = 100f)
        assertEquals(32, p.size)
        // The newest points, still placed along the whole path.
        assertEquals(1990f, p.headDistance, 0.01f)
        assertEquals(p.x(0), p.distance(0), 0.01f)
        assertTrue(p.x(0) > 1500f)
        p.clear()
        assertEquals(0f, p.headDistance, 0f)
        assertEquals(0, p.size)
        assertFalse(p.hasHead)
    }
}
