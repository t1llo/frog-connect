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
}
