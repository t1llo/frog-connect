package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertTrue
import org.junit.Test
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
 * [TrailPoints.forEachPiece] at [TrailPoints.widthAt] and [TrailPoints.alphaAt] of its age, each
 * replacing what is under it (SRC, anti-aliased by coverage).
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

        private fun points(now: Long): TrailPoints {
            val p = TrailPoints(GlideTrail.CAPACITY)
            for ((k, s) in path.withIndex()) {
                val t = theme.firstEventMs + 41L * k
                if (t <= now) p.add(s[0].toFloat(), s[1].toFloat(), t, minStep, subStep)
            }
            if (now >= lift) p.finish(subStep)
            return p
        }

        /** The opacity along a cut 53 px long (or 7 for [half] = 3) through [cut]. */
        fun profile(now: Long, cut: Cut, half: Int = 26): FloatArray {
            val layer = FloatArray(2 * half + 1)
            points(now).forEachPiece { x0, y0, x1, y1, time ->
                val age = now - time
                val w = TrailPoints.widthAt(age, head)
                if (w > 0f) {
                    val a = (TrailPoints.alphaAt(age, theme.headAlpha) * 255f).toInt() / 255f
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
            }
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
}
