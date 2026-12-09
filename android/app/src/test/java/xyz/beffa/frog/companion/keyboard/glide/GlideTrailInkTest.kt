package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideTrail
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The trail's ink as the recordings count it, for tools/keyboard_capture.py's rec_glide strokes.
 *
 * trail.py (round 5) takes the key area of the 1080 x 2412 capture (y 1650 to 2150), every second
 * pixel each way, and counts the pixels whose blue minus red rose by more than 25 from the frame before
 * the glide, times 4. r7_glide2.py (round 7) takes y 1680 to 2000 every third pixel each way and counts
 * the pixels clearly in the trail's colour (blue 235 or more, red over 120, blue minus red over 30): on
 * the light keys (252,252,254) and between them (237,237,240) that is the trail at more than 36% of its
 * colour.
 *
 * The trail is drawn here as [GlideTrail] draws it: the samples smoothed by [TrailPoints], one round-capped
 * stroke per [TrailPoints.forEachPiece] at [TrailPoints.pieceWidth] and [TrailPoints.alphaAt] of its
 * length behind the fingertip, each replacing what is under it (SRC, anti-aliased by coverage), in the
 * enter key's #B0C6FF, whose blue minus red is 79; after the lift times [TrailPoints.liftWidth] and
 * [TrailPoints.liftAlpha]. For trail.py only blue minus red of what is under it matters: 0 on the light
 * keys, 3 between them, 6 on and between the dark ones. The same model in Python, over the recorded
 * frames, matched Frog's own recording pixel for pixel across the ribbon (round 5).
 *
 * The strokes come as Gboard got them, one `input motionevent` every 33 ms.
 */
class GlideTrailInkTest {
    private val paceMs = 33L
    private val headWidth = 39f // GlideTrail.HEAD_WIDTH_DP on the 1080 px capture (TrailPointsTest)
    private val widthTaper = GlideTrail.WIDTH_TAPER_DP * 3f
    private val alphaTaper = GlideTrail.ALPHA_TAPER_DP * 3f
    private val minStep = 2.625f // GlideTrail's dp(1) and dp(3) at the capture's 420 dpi
    private val subStep = 7.875f

    private enum class Theme(val headAlpha: Float, val keys: Int, val gaps: Int) {
        LIGHT(GlideTrail.HEAD_ALPHA, keys = 0, gaps = 3),
        DARK(GlideTrail.HEAD_ALPHA_DARK, keys = 6, gaps = 6),
    }

    /** keyboard_capture.py's key centres on the 1080 px capture. */
    private fun key(c: Char): IntArray {
        for ((row, y, x0) in listOf(Triple("qwertyuiop", 1726, 58), Triple("asdfghjkl", 1877, 112), Triple("zxcvbnm", 2033, 218))) {
            val i = row.indexOf(c)
            if (i >= 0) return intArrayOf(x0 + 107 * i, y)
        }
        error("no key $c")
    }

    /** keyboard_capture.py's glide_path: six MOVEs per pair of letters, the coordinates truncated, then the last key. */
    private fun stroke(word: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        for (k in 0 until word.length - 1) {
            val a = key(word[k])
            val b = key(word[k + 1])
            for (s in 0 until 6) out.add(intArrayOf(a[0] + (b[0] - a[0]) * s / 6, a[1] + (b[1] - a[1]) * s / 6))
        }
        out.add(key(word.last()))
        return out
    }

    private val cols = 540
    private val rows = 250
    private val top = 1650

    /** [word] glided as rec_glide does, one event every [eventMs]; the trail as drawn at any time ([draw]). */
    private inner class Glide(word: String, private val theme: Theme, private val eventMs: Long = paceMs) {
        private val path = stroke(word)
        val up = path.size * eventMs
        private val under = IntArray(cols * rows) { i ->
            val x = (i % cols) * 2 + 0.5f
            val y = top + (i / cols) * 2 + 0.5f
            if (onKey(x, y)) theme.keys else theme.gaps
        }
        /** The trail's opacity over every second pixel of the key area. */
        val layer = FloatArray(cols * rows)

        private fun onKey(x: Float, y: Float): Boolean {
            if (abs(y - 1731f) <= 60f) return (x - 15f).mod(107f) <= 86f && x < 1070f
            if (abs(y - 1882f) <= 60f) return (x - 69f).mod(107f) <= 86f && x >= 69f && x < 1030f
            return false
        }

        /** Draws the trail as it is [now] ms after the down into [layer]; false when nothing is drawn. */
        fun draw(now: Long): Boolean {
            layer.fill(0f)
            val points = TrailPoints(GlideTrail.CAPACITY)
            for ((k, p) in path.withIndex()) {
                if (k * eventMs <= now) points.add(p[0].toFloat(), p[1].toFloat(), minStep, subStep)
            }
            val lifted = now >= up
            if (lifted) points.finish(subStep)
            val widthFade = if (lifted) TrailPoints.liftWidth(now - up) else 1f
            val alphaFade = if (lifted) TrailPoints.liftAlpha(now - up) else 1f
            val n = points.drawnSize
            if (n == 0 || widthFade <= 0f || alphaFade <= 0f) return false
            val head = points.headDistance
            if (n == 1) {
                stroke(points.pointX(0), points.pointY(0), points.pointX(0), points.pointY(0), 0f, 0f, widthFade, alphaFade)
            } else {
                points.forEachPiece { x0, y0, d0, x1, y1, d1 -> stroke(x0, y0, x1, y1, head - d0, head - d1, widthFade, alphaFade) }
            }
            return true
        }

        private fun stroke(x0: Float, y0: Float, x1: Float, y1: Float, olderFromHead: Float, newerFromHead: Float, widthFade: Float, alphaFade: Float) {
            val w = TrailPoints.pieceWidth(olderFromHead, newerFromHead, widthTaper, headWidth) * widthFade
            if (w <= 0f) return
            val a = (TrailPoints.alphaAt(newerFromHead, alphaTaper, theme.headAlpha) * alphaFade * 255f).toInt().coerceIn(0, 255) / 255f
            val r = w / 2f
            val dx = x1 - x0
            val dy = y1 - y0
            val len2 = dx * dx + dy * dy
            val c0 = max(0, ((min(x0, x1) - r - 1.5f) / 2f).toInt())
            val c1 = min(cols - 1, ((max(x0, x1) + r + 1.5f) / 2f).toInt())
            val r0 = max(0, ((min(y0, y1) - r - 1.5f - top) / 2f).toInt())
            val r1 = min(rows - 1, ((max(y0, y1) + r + 1.5f - top) / 2f).toInt())
            for (row in r0..r1) {
                val py = top + row * 2 + 0.5f
                for (col in c0..c1) {
                    val px = col * 2 + 0.5f
                    val t = if (len2 > 0f) (((px - x0) * dx + (py - y0) * dy) / len2).coerceIn(0f, 1f) else 0f
                    val ex = px - (x0 + t * dx)
                    val ey = py - (y0 + t * dy)
                    val cover = (r - sqrt(ex * ex + ey * ey) + 0.5f).coerceIn(0f, 1f)
                    if (cover > 0f) {
                        val i = row * cols + col
                        layer[i] += cover * (a - layer[i])
                    }
                }
            }
        }

        /** trail.py's count for the trail as it is [now] ms after the down. */
        fun ink(now: Long): Int {
            if (!draw(now)) return 0
            var n = 0
            for (i in layer.indices) if (layer[i] * (79 - under[i]) > 25f) n++
            return n * 4
        }

        /**
         * r7_glide2.py's count for the trail as it is [now] ms after the down: y 1680 to 2000 and x every
         * third pixel (the nearest of [layer]'s), the trail at more than [R7_ALPHA] of its colour.
         */
        fun r7(now: Long): Int {
            if (!draw(now)) return 0
            var n = 0
            for (y in 1680 until 2000 step 3) {
                val row = (y - top) / 2
                for (x in 0 until 1080 step 3) if (layer[row * cols + x / 2] > R7_ALPHA) n++
            }
            return n
        }
    }

    @Test fun atGboardsPaceThePeakInkIsGboards() {
        // trail.py's largest count while 'world' is drawn on rec_glide (the finger reaching 'd').
        val wrong = ArrayList<String>()
        for ((theme, gboard) in listOf(Theme.LIGHT to 46_208, Theme.DARK to 48_178)) {
            val glide = Glide("world", theme)
            var peak = 0
            for (now in 0L until glide.up step 4) peak = max(peak, glide.ink(now))
            println("peak ink $theme: $peak, Gboard $gboard (${"%+.1f".format((peak / gboard.toFloat() - 1f) * 100)}%)")
            if (abs(peak / gboard.toFloat() - 1f) > 0.05f) wrong.add("$theme peak ink $peak, Gboard $gboard")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * Round 7: Frog's trail aged while the finger was down, its ink shrinking before the lift (2430 at
     * the end of 'hello' from 3871); Gboard's grew to the end of the stroke. Now nothing fades while the
     * finger is down: the ink is at its largest when the finger lifts, a word drawn slowly (up to 1.5 s
     * and more) leaves the very trail a quick one does, and a finger resting on 'l' changes nothing.
     */
    @Test fun whileTheFingerIsDownNothingFades() {
        for (word in listOf("hello", "world")) {
            val glide = Glide(word, Theme.LIGHT)
            val counts = (0L until glide.up step paceMs).map { glide.r7(it) }
            println("while down $word: $counts")
            assertTrue("$word: $counts", counts.last() >= counts.max() * 0.98f)
            // Drawn in 1.9 s instead of 0.8: the same trail at the lift.
            val slow = Glide(word, Theme.LIGHT, eventMs = 75)
            assertTrue("$word drawn in ${slow.up} ms", slow.up >= 1_500)
            glide.draw(glide.up - 1)
            val quick = glide.layer.copyOf()
            slow.draw(slow.up - 1)
            assertTrue("$word: slow and quick strokes draw the same trail", quick.contentEquals(slow.layer))
        }
        val hello = Glide("hello", Theme.LIGHT)
        // Events 12 to 17 are the second l: the finger rests on it.
        assertEquals(hello.r7(13 * paceMs), hello.r7(17 * paceMs))
    }

    /**
     * Gboard's trail after the lift, as a share of r7_glide2.py's count at the lift, on rec_glide's
     * 'world' (round 7, light: the lift between the frames at 3.428 and 3.457 s).
     */
    private val gboardWorldAfterLift = listOf(
        42L to 0.83f, 89L to 0.69f, 159L to 0.54f, 198L to 0.49f, 251L to 0.37f,
        329L to 0.26f, 375L to 0.15f, 424L to 0.10f, 490L to 0.03f, 524L to 0f,
    )

    /**
     * Round 7: Frog's trail had 23% of its pixels left 170 ms after the lift, Gboard's 46 to 70%.
     * Now the whole ribbon, as it was at the lift, narrows and fades together ([TrailPoints.liftWidth],
     * [TrailPoints.liftAlpha]): Gboard's curve within 0.1, about half to two thirds of it left 170 to
     * 200 ms after the lift, none from about 500 ms, light and dark, short word and long.
     */
    @Test fun afterTheLiftTheTrailFadesAsGboardsDoes() {
        val world = Glide("world", Theme.LIGHT)
        val atLift = world.r7(world.up - 1).toFloat()
        val shares = gboardWorldAfterLift.map { (t, _) -> world.r7(world.up + t) / atLift }
        println("after the lift world: ${shares.joinToString(" ") { "%.2f".format(it) }}  Gboard ${gboardWorldAfterLift.joinToString(" ") { "%.2f".format(it.second) }}")
        for ((k, g) in gboardWorldAfterLift.withIndex()) assertEquals("world at +${g.first} ms", g.second, shares[k], 0.1f)

        for (theme in Theme.values()) {
            for (word in listOf("hello", "world", "keyboard")) {
                val glide = Glide(word, theme)
                val lift = glide.r7(glide.up - 1).toFloat()
                println("after the lift $theme $word: ${(0L..500L step 50).joinToString(" ") { "%.2f".format(glide.r7(glide.up + it) / lift) }}")
                for (t in longArrayOf(170, 185, 200)) {
                    val share = glide.r7(glide.up + t) / lift
                    assertTrue("$theme $word at +$t ms: $share", share in 0.5f..0.7f)
                }
                // Never growing back, and gone by 500 ms: nothing drawn from then on.
                var last = Int.MAX_VALUE
                for (t in 0L..520L step 10) {
                    val n = glide.r7(glide.up + t)
                    assertTrue("$theme $word grows back at +$t ms", n <= last)
                    last = n
                }
                assertTrue("$theme $word at +480 ms", glide.r7(glide.up + 480) <= lift * 0.03f)
                assertTrue(glide.draw(glide.up + TrailPoints.LIFT_FADE_MS.toLong() - 10))
                assertFalse(glide.draw(glide.up + TrailPoints.LIFT_FADE_MS.toLong()))
            }
        }
    }

    private companion object {
        /** r7_glide2.py's colour test as the trail's opacity over Gboard's light keys and between them. */
        const val R7_ALPHA = 0.36f
    }
}
