package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideInput
import xyz.beffa.frog.companion.keyboard.GlideTrail
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The trail against Gboard's own on r08's rec_glide 'hello' (tools/keyboard_capture.py, 1080 x 2412 at
 * 480 dpi, light and dark), cross-section by cross-section.
 *
 * The stroke comes as Gboard got it: keyboard_capture.py's glide_path (six MOVEs per pair of letters,
 * the coordinates truncated, then the last key), one event every 41 ms from 0.737 s (light) and 0.785 s
 * (dark) into the recording, the frames' clock; the lift 41 ms after the last. The trail is drawn here as
 * [GlideTrail] draws it: [TrailPoints] at GlideTrail's steps (1 and 3 dp), one round-capped piece per
 * piece of [TrailPoints.drawFrame] at [TrailPoints.widthAt] and [TrailPoints.alphaAt] of its age, each
 * replacing what is under it (SRC, anti-aliased by coverage), the frame before it drawn [FRAME_MS]
 * earlier (60 Hz).
 *
 * A cross-section is measured as on the recordings: the trail's opacity times the enter key colour's blue
 * minus red over what is under it (74 over the light keys, 71 over the dark ones), its width the pixels
 * over 12, its core the largest. Six cuts: vertical ones at x = 600 and 500 through h-e and e-l,
 * horizontal ones at y = 1800 and 1760 through l-o.
 */
class GlideTrailInkTest {
    private val head = GlideTrail.HEAD_WIDTH_DP * 3f
    private val minStep = 3f
    private val subStep = 9f

    private enum class Theme(val headAlpha: Float, val firstEventMs: Long, val excess: Float) {
        LIGHT(GlideTrail.HEAD_ALPHA, firstEventMs = 737, excess = 74f),
        DARK(GlideTrail.HEAD_ALPHA_DARK, firstEventMs = 785, excess = 71f),
    }

    /** keyboard_capture.py's key centres on the 1080 px capture. */
    private fun key(c: Char): IntArray {
        for ((row, y, x0) in listOf(Triple("qwertyuiop", 1726, 58), Triple("asdfghjkl", 1877, 112), Triple("zxcvbnm", 2033, 218))) {
            val i = row.indexOf(c)
            if (i >= 0) return intArrayOf(x0 + 107 * i, y)
        }
        error("no key $c")
    }

    private fun path(word: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        for (k in 0 until word.length - 1) {
            val a = key(word[k])
            val b = key(word[k + 1])
            for (s in 0 until 6) {
                out.add(intArrayOf((a[0] + (b[0] - a[0]) * s / 6f).toInt(), (a[1] + (b[1] - a[1]) * s / 6f).toInt()))
            }
        }
        out.add(key(word.last()))
        return out
    }

    private class Cut(val name: String, val vertical: Boolean, val at: Int, val centre: Int)

    private val cuts = listOf(
        Cut("h-e x600", true, 600, 1858), Cut("e-l x600", true, 600, 1797),
        Cut("h-e x500", true, 500, 1818), Cut("e-l x500", true, 500, 1775),
        Cut("l-o y1800", false, 1800, 940), Cut("l-o y1760", false, 1760, 925),
    )

    /** 'hello' as rec_glide drew it, the trail as it is at [now] (ms on the recording's clock). */
    private inner class Hello(private val theme: Theme) {
        private val path = path("hello")
        private val lift = theme.firstEventMs + 41L * path.size

        /** The trail as the frame at [now] draws it, the frame before it drawn [FRAME_MS] earlier. */
        private fun points(now: Long): TrailPoints {
            val p = TrailPoints(GlideTrail.CAPACITY)
            val before = now - FRAME_MS
            for ((k, s) in path.withIndex()) {
                val t = theme.firstEventMs + 41L * k
                if (t <= before) p.add(s[0].toFloat(), s[1].toFloat(), t, minStep, subStep)
            }
            if (before >= lift) p.finish(subStep)
            p.markShown()
            for ((k, s) in path.withIndex()) {
                val t = theme.firstEventMs + 41L * k
                if (t in before + 1..now) p.add(s[0].toFloat(), s[1].toFloat(), t, minStep, subStep)
            }
            if (now >= lift && before < lift) p.finish(subStep)
            return p
        }

        /** The opacity along a cut 53 px long (or 7 for [half] = 3) through [cut]. */
        fun profile(now: Long, cut: Cut, half: Int = 26): FloatArray {
            val layer = FloatArray(2 * half + 1)
            fun ink(x0: Float, y0: Float, x1: Float, y1: Float, w: Float, alpha: Float) {
                val a = (alpha * 255f).toInt() / 255f
                val r = w / 2f
                val dx = x1 - x0
                val dy = y1 - y0
                val len2 = dx * dx + dy * dy
                for (j in layer.indices) {
                    val px = if (cut.vertical) cut.at + 0.5f else cut.centre - half + j + 0.5f
                    val py = if (cut.vertical) cut.centre - half + j + 0.5f else cut.at + 0.5f
                    val t = if (len2 > 0f) (((px - x0) * dx + (py - y0) * dy) / len2).coerceIn(0f, 1f) else 0f
                    val ex = px - (x0 + t * dx)
                    val ey = py - (y0 + t * dy)
                    val cover = (r - sqrt(ex * ex + ey * ey) + 0.5f).coerceIn(0f, 1f)
                    if (cover > 0f) layer[j] += cover * (a - layer[j])
                }
            }
            points(now).drawFrame(now, head, theme.headAlpha) { x0, y0, x1, y1, w, a -> ink(x0, y0, x1, y1, w, a) }
            return layer
        }

        /** Width (pixels over 12) and core of a cut, as measured on the recordings. */
        fun measure(now: Long, cut: Cut): Pair<Int, Int> {
            val layer = profile(now, cut)
            return layer.count { it * theme.excess > 12f } to (layer.maxOrNull()!! * theme.excess).roundToInt()
        }

        /** The core over 'l', where the finger rests for six events (a 7 px cut through the key's centre). */
        fun onL(now: Long): Int = (profile(now, Cut("l", true, 968, 1877), half = 3).maxOrNull()!! * theme.excess).roundToInt()
    }

    /**
     * Gboard's cuts (width, core per cut, in [cuts]' order): with the finger on 'l' at the end of e-l
     * (1.360 s light, 1.389 s dark), on 'o' (1.729, 1.789) and about 300 ms after the lift (2.068, 2.098).
     */
    private val gboard = mapOf(
        Theme.LIGHT to listOf(
            1_360L to intArrayOf(17, 31, 28, 56, 19, 39, 28, 55, 0, 0, 0, 3),
            1_729L to intArrayOf(0, 0, 12, 26, 0, 8, 11, 25, 38, 69, 38, 71),
            2_068L to intArrayOf(0, 0, 0, 1, 0, 3, 0, 2, 22, 43, 25, 49),
        ),
        Theme.DARK to listOf(
            1_389L to intArrayOf(16, 30, 30, 52, 20, 33, 28, 51, 0, 0, 0, 1),
            1_789L to intArrayOf(0, 2, 14, 27, 0, 5, 12, 26, 36, 63, 38, 63),
            2_098L to intArrayOf(0, 2, 0, 2, 0, 3, 0, 2, 22, 39, 26, 43),
        ),
    )

    /** Each cut within 3 px of Gboard's width and 10% of its core (4 for faint ones), light and dark. */
    @Test fun theRibbonAgesAsGboardsOnHello() {
        val wrong = ArrayList<String>()
        for ((theme, frames) in gboard) {
            val hello = Hello(theme)
            for ((now, g) in frames) {
                val line = StringBuilder("$theme $now:")
                for ((c, cut) in cuts.withIndex()) {
                    val (w, core) = hello.measure(now, cut)
                    val gw = g[2 * c]
                    val gc = g[2 * c + 1]
                    line.append(" ${cut.name} $w/$gw $core/$gc")
                    if (abs(w - gw) > 3) wrong.add("$theme ${cut.name} at $now: width $w, Gboard $gw")
                    if (abs(core - gc) > max(0.1f * gc, 4f)) wrong.add("$theme ${cut.name} at $now: core $core, Gboard $gc")
                }
                println(line)
            }
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * The spot the finger rested on stays fresh until it leaves and fades from its last event there: Gboard's
     * core over 'l' (light from 1.501 s, dark from 1.553 s, while it is over 15), within 10. Aged from when
     * the finger came (no rest), it would be 12 short as the finger leaves and 16 short at 2.07 s.
     */
    @Test fun theRestedSpotFadesFromItsLastEventAsGboards() {
        val series = mapOf(
            Theme.LIGHT to "1501:69 1533:69 1568:69 1587:69 1622:69 1643:66 1671:62 1702:62 1729:56 1751:56 1794:53 " +
                "1813:51 1853:47 1882:45 1910:42 1937:39 1961:37 1992:34 2033:34 2068:32 2096:30 2123:27 2145:25 " +
                "2176:20 2225:16",
            Theme.DARK to "1553:65 1584:64 1613:64 1644:64 1672:57 1694:54 1728:54 1760:49 1789:49 1822:46 1850:43 " +
                "1871:44 1904:41 1931:38 1973:36 2015:34 2037:30 2078:24 2098:24 2137:20 2179:18",
        )
        val wrong = ArrayList<String>()
        for ((theme, s) in series) {
            val hello = Hello(theme)
            val line = StringBuilder("$theme on l:")
            for (token in s.split(" ")) {
                val (now, g) = token.split(":").map { it.toLong() }
                val core = hello.onL(now)
                line.append(" $now:$core/$g")
                if (abs(core - g) > 10) wrong.add("$theme on l at $now: $core, Gboard $g")
            }
            println(line)
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r08 Gboard light's rec_glide frames from 0.70 to 2.0 s (pts.txt, ms on the recording's clock): 'hello'
     * from its last key preview (0.757 s) to its fade.
     */
    private val r08LightFrames = longArrayOf(
        757, 795, 826, 857, 886, 913, 941, 968, 987, 1025, 1053, 1087, 1116, 1149, 1177, 1206, 1234, 1264, 1296,
        1317, 1360, 1391, 1413, 1445, 1474, 1501, 1533, 1568, 1587, 1622, 1643, 1671, 1702, 1729, 1751, 1794, 1813,
        1853, 1882, 1910, 1937, 1961, 1992,
    )

    private enum class Shows { PREVIEW, EMPTY, RIBBON, DOT_APART }

    /**
     * The empty frame of recognition and the ribbon's ends, frame by frame, on r08 light's 'hello' (events
     * 41 ms apart from 0.737 s, the lift 41 ms after the last): the glide recognised as [GestureStartDetector]
     * recognises it (the second move), its trail started then with the path so far, as GlideInput does, then
     * a sample per event. Frog draws a frame every vsync (60 Hz, at any phase against the recording) while
     * the trail shows; each of Gboard's recorded frames keeps the last frame drawn by its time.
     *
     * The frame of recognition and those within [TrailPoints.RECOGNITION_EMPTY_MS] after it show none of
     * the trail, the next the ribbon through the samples there were at the last of them (no frame is drawn
     * in the hold after the frame of recognition, [TrailPoints.holdEnd]). No frame has anything apart from
     * the ribbon: r08's Gboard showed a fingertip dot ahead of it in 5 of these frames at this 41 ms pace,
     * but r18c's, at uinput's 7-8 ms, in none, and the dot fitted to r08 stood apart from Frog's ribbon in
     * about 12 recorded frames per r18c run; [theUinputRibbonIsWholeToItsHeadInEveryFrame] replays r18c.
     * (This timeline is fitted to the ribbon's ageing and is an event late at the onset: Gboard's preview
     * is already on 'g', the first move's key, at 0.757 s. [theOnsetHasOneEmptyRecordedFrameAsGboards]
     * replays the onset itself.)
     */
    @Test fun theRibbonStandsAloneInEveryFrameOfR08Hello() {
        val hello = path("hello")
        val first = Theme.LIGHT.firstEventMs
        val lift = first + 41L * hello.size
        fun time(k: Int) = first + 41L * k
        val detector = GestureStartDetector()
        detector.down(hello[0][0].toFloat(), hello[0][1].toFloat(), first, 107f)
        val recognised = (1 until hello.size).first { detector.move(hello[it][0].toFloat(), hello[it][1].toFloat(), time(it)) }
        assertEquals("recognised at the second move", 2, recognised)
        val wrong = ArrayList<String>()
        val counts = IntArray(17)
        for (phase in counts.indices) {
            val p = TrailPoints(GlideTrail.CAPACITY)
            var next = 0
            var lifted = false
            val drawn = ArrayList<Pair<Long, Shows>>()
            var firstDraw = -1
            var firstDrawAt = 0L
            var newestAtLastEmpty: IntArray? = null
            var j = 0
            while (true) {
                val vsync = 600L + phase + (j++ * 1000L + 30L) / 60L
                if (vsync > 2_100L) break
                while (next < hello.size && time(next) <= vsync) {
                    if (next == recognised) {
                        p.start()
                        for (k in 0..next) p.add(hello[k][0].toFloat(), hello[k][1].toFloat(), time(k), minStep, subStep)
                    } else if (next > recognised) {
                        p.add(hello[next][0].toFloat(), hello[next][1].toFloat(), time(next), minStep, subStep)
                    }
                    next++
                }
                if (next <= recognised) {
                    drawn.add(vsync to Shows.PREVIEW)
                    continue
                }
                if (!lifted && vsync >= lift) {
                    p.finish(subStep)
                    lifted = true
                }
                // No frame in the hold once the frame of recognition set its end: GlideTrail asks for the one at it.
                if (p.holdEnd != TrailPoints.NO_HOLD_END && vsync < p.holdEnd) continue
                var pieces = 0
                var endX = Float.NaN
                var endY = Float.NaN
                var apart = false
                if (p.dropExpired(vsync - TrailPoints.LIFETIME_MS)) {
                    p.drawFrame(vsync, head, Theme.LIGHT.headAlpha) { x0, y0, x1, y1, _, _ ->
                        // Each piece starts where the one before it ended (or on it: a rest), never apart from it.
                        if (pieces > 0 && sqrt((x0 - endX) * (x0 - endX) + (y0 - endY) * (y0 - endY)) > 1e-3f) apart = true
                        pieces++
                        endX = x1
                        endY = y1
                    }
                }
                val shows = when {
                    pieces == 0 -> Shows.EMPTY
                    apart -> Shows.DOT_APART
                    else -> Shows.RIBBON
                }
                if (firstDraw < 0) {
                    firstDraw = drawn.size
                    firstDrawAt = vsync
                }
                if (vsync < firstDrawAt + TrailPoints.RECOGNITION_EMPTY_MS) {
                    // The frame of recognition, or one just after it: none of the trail.
                    if (shows != Shows.EMPTY) wrong.add("phase $phase: the frame at $vsync, recognised at $firstDrawAt, shows $shows")
                    newestAtLastEmpty = hello[next - 1]
                } else if (newestAtLastEmpty != null) {
                    // The first frame after them: the ribbon ends where the finger was at the last of them.
                    val n = newestAtLastEmpty
                    if (shows == Shows.EMPTY) wrong.add("phase $phase: no ribbon at $vsync, after the empty frames")
                    else if (abs(endX - n[0]) > 1e-3f || abs(endY - n[1]) > 1e-3f) wrong.add("phase $phase: the first ribbon ends at $endX,$endY, not ${n.toList()}")
                    newestAtLastEmpty = null
                }
                drawn.add(vsync to shows)
            }
            // What each recorded frame kept: the last frame drawn by its time.
            val recorded = r08LightFrames.map { f -> drawn.last { it.first <= f }.second }
            counts[phase] = recorded.count { it == Shows.DOT_APART }
            println("phase $phase: ${counts[phase]} apart, " + r08LightFrames.zip(recorded).take(20).joinToString(" ") { "${it.first}:${it.second.name[0]}" })
        }
        println("frames with something apart from the ribbon, by phase ${counts.toList()}")
        assertTrue("$wrong", wrong.isEmpty())
        assertTrue("${counts.toList()}", counts.all { it == 0 })
    }

    /**
     * r18c's rec_glide as its uinput script plays it ([GlideTestKit.uinputGlide]: 'hello' down at 1 000 ms,
     * 'world' at 2 407, a sample every 7-8 ms, 16 and 31 px apart), each stroke shown as GlideInput shows it
     * (recognised by [GestureStartDetector], no sooner than [GlideInput.ONSET_MIN_MS] after its touch-down,
     * the path so far added then) and drawn every 60 Hz vsync, at every phase, but in the hold after the
     * frame of recognition. Gboard's ribbon is whole up to its head in every r18c frame; r18's Frog showed
     * a fingertip dot ahead of its ribbon's end in about 12 recorded frames per run.
     *
     * In every frame the stroke's pieces run one into the next, nothing apart from them, and the ribbon
     * ends on the newest sample the frame before had; while the finger rests on 'l' (no events for 182 ms)
     * the frame after the first one there ends on it; after the lift the next frame ends on the last sample.
     * The first ribbon, after the hold's skipped frame, ends on the newest sample of the vsync before it
     * ([TrailPoints.HOLD_END_LAG_MS]), past those the frame of recognition had: a frame behind the finger,
     * not the whole hold (25-33 ms, 70 px on 'hello' and 135 on 'world' at this pace).
     */
    @Test fun theUinputRibbonIsWholeToItsHeadInEveryFrame() {
        val kb = GlideTestKit.captureKeyboard()
        val strokes = listOf(GlideTestKit.uinputGlide("hello", t0 = 1_000L), GlideTestKit.uinputGlide("world", t0 = 2_407L))
        // When each stroke shows: recognised at a sample, never before ONSET_MIN_MS from its touch-down.
        val showAt = strokes.map { st ->
            val s = st.samples
            val d = GestureStartDetector()
            d.down(s.xs[0], s.ys[0], s.ts[0], kb.keyWidth)
            val recognised = (1 until s.size).first { d.move(s.xs[it], s.ys[it], s.ts[it]) }
            maxOf(s.ts[recognised], s.ts[0] + GlideInput.ONSET_MIN_MS)
        }
        val wrong = ArrayList<String>()
        var restFrames = 0
        var holdEnds = 0
        var holdEndsAhead = 0
        var lagSum = 0.0
        var lagFrames = 0
        for (phase in 0 until 17) {
            val p = TrailPoints(GlideTrail.CAPACITY)
            var stroke = -1
            var next = 0
            var lifted = true
            var prev = Long.MIN_VALUE
            // The frames of the hold were skipped: this one ends it, a 60 Hz frame behind the finger.
            var skipped = false
            var j = 0
            while (true) {
                val vsync = 900L + phase + (j++ * 1000L + 30L) / 60L
                if (vsync > 3_300L) break
                // Touch events up to this vsync, in order: samples, the show, the lift.
                while (true) {
                    val k = if (lifted) stroke + 1 else stroke
                    if (k >= strokes.size) break
                    val st = strokes[k]
                    val s = st.samples
                    if (lifted) {
                        if (showAt[k] > vsync) break
                        stroke = k
                        lifted = false
                        p.start()
                        next = 0
                        while (next < s.size && s.ts[next] <= showAt[k]) {
                            p.add(s.xs[next], s.ys[next], s.ts[next], minStep, subStep)
                            next++
                        }
                    } else if (next < s.size && s.ts[next] <= vsync) {
                        p.add(s.xs[next], s.ys[next], s.ts[next], minStep, subStep)
                        next++
                    } else if (next == s.size && st.liftAt <= vsync) {
                        p.finish(subStep)
                        lifted = true
                    } else {
                        break
                    }
                }
                if (p.holdEnd != TrailPoints.NO_HOLD_END && vsync < p.holdEnd) {
                    skipped = true
                    continue
                }
                if (!p.dropExpired(vsync - TrailPoints.LIFETIME_MS)) {
                    prev = vsync
                    skipped = false
                    continue
                }
                val from = if (stroke >= 0) strokes[stroke].samples.ts[0] else Long.MAX_VALUE
                // The pieces with their times (the frame's own, as drawFrame begins it), then the frame drawn:
                // it draws exactly the visible ones of those, nothing else.
                p.beginFrame(vsync)
                val timed = ArrayList<FloatArray>()
                p.forEachPiece { x0, y0, x1, y1, time ->
                    if (TrailPoints.widthAt(vsync - time, head) > 0f) timed.add(floatArrayOf(x0, y0, x1, y1, if (time >= from) 1f else 0f))
                }
                val drawn = ArrayList<FloatArray>()
                p.drawFrame(vsync, head, Theme.LIGHT.headAlpha) { x0, y0, x1, y1, _, _ -> drawn.add(floatArrayOf(x0, y0, x1, y1)) }
                if (drawn.size != timed.size || drawn.indices.any { i -> (0 until 4).any { drawn[i][it] != timed[i][it] } }) {
                    wrong.add("phase $phase at $vsync: drew ${drawn.size} things, the ribbon has ${timed.size} pieces")
                }
                // The current stroke's pieces (the last one's tail ages out beside it): one ribbon, no gap.
                var pieces = 0
                var endX = Float.NaN
                var endY = Float.NaN
                var apart = false
                for (q in timed) {
                    if (q[4] == 0f) continue
                    if (pieces > 0 && hypotOf(q[0] - endX, q[1] - endY) > 1e-3f) apart = true
                    pieces++
                    endX = q[2]
                    endY = q[3]
                }
                val s = if (stroke >= 0) strokes[stroke].samples else null
                if (s != null && pieces > 0 && prev != Long.MIN_VALUE) {
                    // The frame before, or the vsync before a skipped hold (HOLD_END_LAG_MS), not the frame of
                    // recognition: the first ribbon is a frame behind the finger, as every later one.
                    val before = if (skipped) vsync - TrailPoints.HOLD_END_LAG_MS else prev
                    val last = (0 until s.size).last { s.ts[it] <= before }
                    val ended = lifted && strokes[stroke].liftAt <= vsync
                    val want = if (ended) s.size - 1 else last
                    if (skipped && !ended) {
                        holdEnds++
                        val recognitionHad = (0 until s.size).last { s.ts[it] <= prev }
                        if (last > recognitionHad) holdEndsAhead++
                    }
                    if (apart) wrong.add("phase $phase stroke $stroke at $vsync: a piece apart from the ribbon")
                    if (hypotOf(endX - s.xs[want], endY - s.ys[want]) > 1e-3f) {
                        wrong.add("phase $phase stroke $stroke at $vsync: ends at $endX,$endY, not sample $want (${s.xs[want]},${s.ys[want]})")
                    }
                    if (!ended) {
                        val newest = (0 until s.size).last { s.ts[it] <= vsync }
                        lagSum += hypotOf(endX - s.xs[newest], endY - s.ys[newest])
                        lagFrames++
                        // Resting on 'l' from 1 350 to 1 532 ms: the frame after the first there ends on it.
                        if (stroke == 0 && prev >= 1_350L && vsync < 1_532L) restFrames++
                    }
                }
                prev = vsync
                skipped = false
            }
        }
        println("hold-end frames: $holdEndsAhead of $holdEnds past the samples the frame of recognition had")
        println("ribbon end behind the finger: ${"%.1f".format(lagSum / lagFrames)} px a frame on average; $restFrames frames on the rested 'l'")
        assertTrue(wrong.take(20).joinToString("\n"), wrong.isEmpty())
        assertTrue(restFrames > 17 * 5)
        // Both strokes' first ribbon at every phase, each past what the frame of recognition had.
        assertEquals(2 * 17, holdEnds)
        assertEquals(holdEnds, holdEndsAhead)
    }

    private fun hypotOf(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

    /**
     * One of Gboard's rec_glide onsets ('hello'): its recorded frames (ms) from the last key preview, which
     * frame that is ([lastPreview]) and which are the empty one ([empty]) and the first ribbon ([ribbon]);
     * and the window the previews put the first move in ([firstMoveAfter], [firstMoveBy]: the frame before
     * the preview moved to the first move's key, and the first showing it there).
     */
    private class Onset(
        val name: String,
        val frames: LongArray,
        val firstMoveAfter: Long,
        val firstMoveBy: Long,
        val lastPreview: Long,
        val empty: Long,
        val ribbon: Long,
    )

    /**
     * From the frame dumps (pts.txt and the frames themselves): r08 light shows no preview at 0.630 s and
     * 'g' (the first move's key) at 0.757; r08 dark 'h' at 0.754, 'g' at 0.787 and 0.811; r09 light none
     * at 0.680, 'g' at 0.803; r09 dark 'h' at 0.773, 't' at 0.803 and 0.834. Then one empty frame, then
     * the ribbon, in each.
     */
    private val onsets = listOf(
        Onset("r08 light", longArrayOf(757, 795, 826, 857, 886, 913), 630, 757, 757, 795, 826),
        Onset("r08 dark", longArrayOf(811, 841, 867, 904, 932, 962), 754, 787, 811, 841, 867),
        Onset("r09 light", longArrayOf(803, 838, 866, 896, 924, 952), 680, 803, 803, 838, 866),
        Onset("r09 dark", longArrayOf(834, 861, 883, 921, 950, 971), 773, 803, 834, 861, 883),
    )

    /**
     * The onset frame by frame against Gboard's four recordings: each shows the key preview until the
     * glide is recognised, exactly one empty recorded frame, then the ribbon. 'hello' is replayed with an
     * event every 41 ms, its second move (where [GestureStartDetector] recognises it) 41 ms after a first
     * move anywhere in the window the recording's previews allow, and after its last preview frame (the
     * preview stays until recognition); Frog draws a frame every 60 Hz vsync, at every phase, with the
     * preview up until the first vsync after recognition and the trail drawn by [TrailPoints.drawFrame],
     * none in the hold after the frame of recognition ([TrailPoints.holdEnd]).
     *
     * Exactly one empty recorded frame in 3 cases of 4 or more over all four (no recording under 3 in 5),
     * Gboard's own frames (preview, empty, ribbon) in more than half. One empty 60 Hz frame (17 ms) would
     * give about 56% and 53%, and only 42% for r08 light.
     */
    @Test fun theOnsetHasOneEmptyRecordedFrameAsGboards() {
        val hello = path("hello")
        val recognised = 2
        val wrong = ArrayList<String>()
        var oneSum = 0.0
        var sameSum = 0.0
        for (o in onsets) {
            var cases = 0
            var one = 0
            var same = 0
            for (rec in max(o.firstMoveAfter + 41L, o.lastPreview) + 1..o.firstMoveBy + 41L) {
                fun time(k: Int) = rec + 41L * (k - recognised)
                for (phase in 0 until 17) {
                    val p = TrailPoints(GlideTrail.CAPACITY)
                    var next = 0
                    val drawn = ArrayList<Pair<Long, Shows>>()
                    var j = 0
                    while (true) {
                        val vsync = 700L + phase + (j++ * 1000L + 30L) / 60L
                        if (vsync > o.frames.last()) break
                        while (next < hello.size && time(next) <= vsync) {
                            if (next == recognised) {
                                p.start()
                                for (k in 0..next) p.add(hello[k][0].toFloat(), hello[k][1].toFloat(), time(k), minStep, subStep)
                            } else if (next > recognised) {
                                p.add(hello[next][0].toFloat(), hello[next][1].toFloat(), time(next), minStep, subStep)
                            }
                            next++
                        }
                        if (next <= recognised) {
                            drawn.add(vsync to Shows.PREVIEW)
                            continue
                        }
                        // No frame in the hold once the frame of recognition set its end (GlideTrail asks for the
                        // one at it): the recording keeps that empty frame until then.
                        if (p.holdEnd != TrailPoints.NO_HOLD_END && vsync < p.holdEnd) continue
                        var any = false
                        p.drawFrame(vsync, head, Theme.LIGHT.headAlpha) { _, _, _, _, _, _ -> any = true }
                        drawn.add(vsync to if (any) Shows.RIBBON else Shows.EMPTY)
                    }
                    val recorded = o.frames.map { f -> drawn.lastOrNull { it.first <= f }?.second ?: Shows.PREVIEW }
                    cases++
                    if (recorded.count { it == Shows.EMPTY } == 1) one++
                    fun at(f: Long) = recorded[o.frames.indexOf(f)]
                    if (at(o.lastPreview) == Shows.PREVIEW && at(o.empty) == Shows.EMPTY && at(o.ribbon) == Shows.RIBBON) same++
                    if (recorded.last() != Shows.RIBBON) wrong.add("${o.name} recognised at $rec, phase $phase: no ribbon by ${o.frames.last()}")
                }
            }
            val oneShare = one.toDouble() / cases
            val sameShare = same.toDouble() / cases
            println("${o.name}: one empty frame in ${"%.2f".format(oneShare)}, Gboard's frames in ${"%.2f".format(sameShare)} of $cases")
            if (oneShare < 0.6) wrong.add("${o.name}: one empty frame in only $oneShare")
            oneSum += oneShare
            sameSum += sameShare
        }
        val one = oneSum / onsets.size
        val same = sameSum / onsets.size
        println("one empty frame in ${"%.2f".format(one)}, Gboard's frames in ${"%.2f".format(same)}")
        assertTrue("$wrong", wrong.isEmpty())
        assertTrue("one empty frame in $one", one >= 0.75)
        assertTrue("Gboard's frames in $same", same > 0.5)
    }

    private companion object {
        /** A frame at 60 Hz. */
        const val FRAME_MS = 17L
    }
}
