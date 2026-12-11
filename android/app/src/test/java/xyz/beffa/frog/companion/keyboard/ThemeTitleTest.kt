package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.ui.ThemeCardSpec
import xyz.beffa.frog.companion.ui.ThemeTitleFit
import kotlin.math.abs

/**
 * r18 (C84, 'r18 title'): the Theme page's title "Theme", r17c theme_panel. Gboard's left ink edges
 * T74 h122 e167 m216 e287 light (boxes T74-114 h122-159 e167-207 m216-279 e287-327) and T73 h122
 * e167 m216 e287 dark (T73-114, e167-208, e287-328); the bundled Frog Sans at 0.035 em from 2/3 dp
 * inside the page padding inked T72 h121 e168 m218 e290 in both (T72-110 h121-156 e168-206
 * m218-278 e290-328).
 */
class ThemeTitleTest {
    private val px = 3f
    private val titlePx = ThemeCardSpec.TITLE_SP * px

    @Test fun bundledTitleStartsOnePixelRightAndTracksOnePixelTighter() {
        assertEquals(84f, titlePx, 0f)
        assertEquals(1f, (ThemeTitleFit.FLEX_DX_DP - ThemeTitleFit.SYSTEM_DX_DP) * px, 1e-4f)
        assertEquals(-1f, (ThemeTitleFit.FLEX_TRACKING_EM - 0.035f) * titlePx, 1e-4f)
        // Whole pixels at 3x: 71 px bundled, 70 px (unchanged) with the system Google Sans.
        assertEquals(71f, ThemeTitleFit.startDp(bundled = true) * px, 1e-4f)
        assertEquals(70f, ThemeTitleFit.startDp(bundled = false) * px, 1e-4f)
        assertEquals(ThemeCardSpec.PAGE_PADDING_DP - 2f / 3f, ThemeTitleFit.startDp(bundled = false), 1e-6f)
    }

    @Test fun bundledTitleLandsWithinAPixelOfGboards() {
        val frogR17 = intArrayOf(72, 121, 168, 218, 290)
        val light = intArrayOf(74, 122, 167, 216, 287)
        val dark = intArrayOf(73, 122, 167, 216, 287)
        // The line's start carries no tracking on the device (r17c: T at the start plus its 2.1 px side
        // bearing), so glyph k moves by the start's move plus k tracking steps.
        val startMove = (ThemeTitleFit.FLEX_DX_DP - ThemeTitleFit.SYSTEM_DX_DP) * px
        val step = (ThemeTitleFit.FLEX_TRACKING_EM - 0.035f) * titlePx
        val before = IntArray(5) { abs(frogR17[it] - dark[it]) }
        for (k in frogR17.indices) {
            val left = Math.round(frogR17[k] + startMove + k * step)
            assertEquals("glyph $k", intArrayOf(73, 121, 167, 216, 287)[k], left)
            assertTrue("light $k", abs(left - light[k]) <= 1)
            assertTrue("dark $k", abs(left - dark[k]) <= 1)
        }
        assertEquals(3, before.max())
        // Rendered (tools/render_probe: RenderProbeTest.panels draws the Compose page at sdk 35, the base
        // commit's title at r17c's Frog edges exactly; text_edges.py), light and dark alike.
        val rendered = intArrayOf(73, 121, 167, 216, 287)
        for (k in rendered.indices) {
            assertTrue("rendered light $k", abs(rendered[k] - light[k]) <= 1)
            assertTrue("rendered dark $k", abs(rendered[k] - dark[k]) <= 1)
        }
    }

    /**
     * r21 (R21-06a): the title's ink centroid, r20c theme_panel, sat at x 201.05 light and 201.16 dark
     * against Gboard's 202.81 and 202.80. The bundled title is drawn 1.7 px further right, sub-pixel
     * (a translation, so the layout's whole-pixel start of 71 px stays): within 0.3 px of Gboard's.
     */
    @Test fun bundledTitleCentroidMovesOntoGboards() {
        val dx = ThemeTitleFit.subpixelDxDp(bundled = true) * px
        assertEquals(1.7f, dx, 1e-4f)
        assertEquals(0f, ThemeTitleFit.subpixelDxDp(bundled = false), 0f)
        assertEquals(71f, ThemeTitleFit.startDp(bundled = true) * px, 1e-4f)
        val frog = mapOf("light" to 201.05f, "dark" to 201.16f)
        val gboard = mapOf("light" to 202.81f, "dark" to 202.80f)
        for ((theme, x) in frog) {
            assertEquals("$theme centroid", gboard.getValue(theme), x + dx, 0.3f)
        }
        // The start the title's ink begins from: T at 73 becomes 74.7, Gboard's T at 74 (light) and 73 (dark).
        assertTrue(abs(73f + dx - 74f) <= 1f)
    }
}
