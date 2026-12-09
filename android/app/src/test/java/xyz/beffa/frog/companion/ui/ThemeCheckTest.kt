package xyz.beffa.frog.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The selected theme card's check against Gboard's (theme_panel r09 at 1080 px): a 96 px disc at
 * (172,1269)-(267,1364) holds check ink at (195,1298)-(245,1336), 51 x 39 px.
 */
class ThemeCheckTest {

    @Test
    fun checkInksGboardsBoxInTheDisc() {
        val badge = 96f
        val cx = 220f
        val cy = 1317f
        val p = ThemeCheck.points(badge)
        val r = ThemeCheck.stroke(badge) / 2f
        val xs = floatArrayOf(p[0], p[2], p[4])
        val ys = floatArrayOf(p[1], p[3], p[5])
        // Round caps and join: the stroke's outline is the points' box grown by half the stroke. Its
        // edges sit within a pixel's tone of Gboard's ink box, pixel edges 195-246 x 1298-1337 (a
        // platform render of this check at 1080 px inks Gboard's box exactly, 2.9 % / 0.3 % more ink
        // than Gboard's light / dark one).
        val outline = listOf(cx + xs.min() - r, cy + ys.min() - r, cx + xs.max() + r, cy + ys.max() + r)
        val gboard = listOf(195f, 1298f, 246f, 1337f)
        for (i in outline.indices) assertEquals("edge $i", gboard[i], outline[i], 0.6f)
        // Gboard's stroke, fitted to its coverage: about 6 px.
        assertEquals(6.05f, ThemeCheck.stroke(badge), 0.05f)
    }

    @Test
    fun checkScalesWithTheBadge() {
        val small = ThemeCheck.points(48f)
        val big = ThemeCheck.points(96f)
        for (i in small.indices) assertEquals(big[i] / 2f, small[i], 1e-4f)
        assertEquals(ThemeCheck.stroke(96f) / 2f, ThemeCheck.stroke(48f), 1e-4f)
    }

    /**
     * The check's ink, rasterised with 8 x 8 samples a pixel (round caps and join: within half the
     * stroke of either segment), against Gboard's coverage on theme_panel r09: 412.6 px of ink light,
     * 412.7 dark, the half-covered pixels' box (195,1298)-(246,1337).
     */
    @Test
    fun checkInksGboardsWeight() {
        val badge = 96f
        val cx = 220f
        val cy = 1317f
        val p = ThemeCheck.points(badge)
        val r = ThemeCheck.stroke(badge) / 2f
        var ink = 0.0
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var rt = Int.MIN_VALUE; var b = Int.MIN_VALUE
        for (y in 1280..1355) for (x in 180..260) {
            var n = 0
            for (sy in 0 until 8) for (sx in 0 until 8) {
                val px = x + (sx + 0.5f) / 8f - cx
                val py = y + (sy + 0.5f) / 8f - cy
                val d = minOf(segment(px, py, p[0], p[1], p[2], p[3]), segment(px, py, p[2], p[3], p[4], p[5]))
                if (d <= r) n++
            }
            val c = n / 64.0
            ink += c
            if (c > 0.5) { l = minOf(l, x); t = minOf(t, y); rt = maxOf(rt, x); b = maxOf(b, y) }
        }
        for (want in doubleArrayOf(412.6, 412.7)) assertEquals(1.0, ink / want, 0.05)
        val gboard = listOf(195, 1298, 246, 1337)
        val got = listOf(l, t, rt, b)
        for (i in got.indices) assertEquals("edge $i", gboard[i].toFloat(), got[i].toFloat(), 1f)
    }

    /** Distance from ([px], [py]) to the segment ([ax], [ay])-([bx], [by]). */
    private fun segment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val k = (((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
        return kotlin.math.hypot(px - ax - k * dx, py - ay - k * dy)
    }
}
