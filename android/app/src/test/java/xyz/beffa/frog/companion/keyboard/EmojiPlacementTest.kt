package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.floor

/**
 * Where Gboard centres and clips its grid, search and popup glyphs: by their bounds at the raster's
 * 90 px ([EmojiPanelLayout.placementSize]), not at the layout size's 89 px. Bounds below are the
 * system Noto Color Emoji's clip boxes (Android 16 test phone) rounded out at 90 px, as getTextBounds
 * gives them; the layout size's are in EmojiFontTest.
 */
class EmojiPlacementTest {
    private val d = 3f
    private val layout = EmojiPanelLayout.emojiTextSize(32f * d, 107)

    /** 😀's bounds top and bottom at 90 px. */
    private val grinning = intArrayOf(-79, 17)

    private fun drop(top: Int, bottom: Int) = EmojiPanelLayout.cellDrop(grinning[0], grinning[1], top, bottom)

    @Test fun boundsAreReadAtTheRastersWholeNinetyPixels() {
        // The layout size lays text out at its whole 89 px; the raster's size at Gboard's 90.
        assertEquals(89, layout.toInt())
        assertEquals(90, EmojiPanelLayout.placementSize(layout).toInt())
        assertEquals(EmojiPanelLayout.glyphDrawSize(layout), EmojiPanelLayout.placementSize(layout), 0f)
    }

    @Test fun theCryingCatRisesAPixelAsGboardsDoes() {
        // r21c emoji_search, both themes: the crying cat inked at y 1111-1196 in Gboard, 1112-1197 in
        // Frog when it stayed on the shared baseline (bounds -76..14 at 89 px: drop 0).
        assertEquals(0, EmojiFont.cellDrop(-78, 17, -76, 14))
        assertEquals(-1, drop(-76, 15))
        // The other cat faces stay a pixel down, as both keyboards draw them.
        assertEquals(1, drop(-79, 15))
    }

    @Test fun everyOtherCapturedGlyphKeepsItsPixel() {
        // The drops EmojiFontTest pins at 89 px, for the same glyphs read at 90 px.
        assertEquals(0, drop(-79, 17)) // 😀, face savoring food
        assertEquals(0, drop(-82, 20)) // ball of yarn, cat, caterpillar, person bowing
        assertEquals(-2, drop(-79, 20)) // loudly crying, drooling
        assertEquals(-3, drop(-79, 23)) // tongue faces
        assertEquals(-3, drop(-82, 26)) // rolling on the floor laughing
        assertEquals(1, drop(-85, 20)) // smiling face with hearts, party face, tiger face
        assertEquals(4, drop(-85, 15)) // melting face
        assertEquals(-10, drop(-60, 17)) // tiger
        assertEquals(-9, drop(-65, 20)) // leopard
        assertEquals(-4, drop(-74, 20)) // paw prints
        assertEquals(-21, drop(-40, 20)) // person in bed
    }

    @Test fun emptyBoundsDoNotMove() {
        assertEquals(0, drop(0, 0))
        assertEquals(0, EmojiPanelLayout.cellDrop(0, 0, -100, 10))
    }

    /** A clip box's left and right edges for [half] about [cx], as [EmojiFont.drawInCell] cuts them. */
    private fun clipEdges(cx: Float, half: Float) = intArrayOf(floor(cx - half + 0.5f).toInt(), floor(cx + half + 0.5f).toInt())

    @Test fun cutEdgesLandOnGboardsPixel() {
        // skin_tone r21c, both themes. Deaf person, column 0: bounds 16..107 and advance 112 at 90 px
        // (16..106, 111 at 89 px). Gboard's ink runs to x 118, so the box ends at 119.
        val col0 = 15f + 116.666664f / 2f
        val deaf = EmojiFont.cellClipHalfWidth(112f, 16, 107)
        assertEquals(45.5f, deaf, 0f)
        assertEquals(119, clipEdges(col0, deaf)[1])
        assertEquals(118, clipEdges(col0, EmojiFont.cellClipHalfWidth(111f, 16, 106))[1])
        // Person raising hand, column 1: bounds 5..99 (5..98): Gboard's cut arm starts at x 143.
        val col1 = 15f + 1.5f * 116.666664f
        assertEquals(143, clipEdges(col1, EmojiFont.cellClipHalfWidth(112f, 5, 99))[0])
        assertEquals(144, clipEdges(col1, EmojiFont.cellClipHalfWidth(111f, 5, 98))[0])
    }

    @Test fun thePressedTileEndsOnAWholePixel() {
        // skin_tone r21c, both themes: Gboard's held column-0 tile fills x 15-130 (its right edge at
        // 131), the cell running from 15 to 131.67 px. The grid's own arithmetic at 1080 px (EmojiPanel:
        // padding 5 dp, nine columns), whose column-0 left is 14.999996 when taken from its centre.
        val pad = 5f * d
        val cellW = (1080f - pad * 2f) / 9
        val edges = listOf(15f, 131f, 248f, 365f, 481f, 598f, 715f, 831f, 948f, 1065f)
        for (col in 0 until 9) {
            assertEquals("column $col left", edges[col], EmojiPanelLayout.pressedTileLeft(pad, cellW, col), 0f)
            assertEquals("column $col right", edges[col + 1], EmojiPanelLayout.pressedTileRight(pad, cellW, col), 0f)
        }
    }

    @Test fun pressedTileEdgesAreTheCellEdgesCutDownOnOtherScreens() {
        // Each edge is the exact cell edge, cut down to a whole pixel; neighbours share theirs.
        for (density in listOf(2f, 2.625f, 2.75f, 3f, 3.5f, 4f)) {
            for (width in listOf(720, 1080, 1220, 1344, 1440, 1600)) {
                val pad = 5f * density
                val cellW = (width - pad * 2f) / 9
                for (col in 0 until 9) {
                    val exact = 5.0 * density + col * ((width - 10.0 * density) / 9.0)
                    val want = kotlin.math.floor(exact + 1e-6).toFloat()
                    assertEquals("$width px @$density col $col", want, EmojiPanelLayout.pressedTileLeft(pad, cellW, col), 0f)
                    assertEquals(EmojiPanelLayout.pressedTileLeft(pad, cellW, col + 1), EmojiPanelLayout.pressedTileRight(pad, cellW, col), 0f)
                }
            }
        }
    }
}
