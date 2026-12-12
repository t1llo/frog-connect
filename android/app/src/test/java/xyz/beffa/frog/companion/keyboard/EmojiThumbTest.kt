package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/** The emoji grid's scroll thumb against the r23c emoji captures (1080 x 2412 px, density 3). */
class EmojiThumbTest {
    private val density = 3f

    @Test fun thumbTopSitsOnePixelBelowTheGridAtDensityThree() {
        assertEquals(1, EmojiPanelLayout.thumbTopInsetPx(density))
        // Never thinner than a device pixel on other screens.
        assertEquals(1, EmojiPanelLayout.thumbTopInsetPx(2.625f))
        assertEquals(1, EmojiPanelLayout.thumbTopInsetPx(1f))
    }

    @Test fun paintedRowsMatchGboardsAndKeepTheBottomEdge() {
        // r23c: Frog's thumb (no inset) painted rows 1275-1301, so its bounds were 1275 until 1302.
        val rows = EmojiPanelLayout.thumbPaintedRows(1275, 1302, density)
        assertEquals(1276, rows.first) // Gboard's first thumb row
        assertEquals(1301, rows.last) // unchanged bottom, as Gboard's
        assertEquals(26, rows.count())
        // The shortest thumb (8 dp) also loses only its top row.
        val short = EmojiPanelLayout.thumbPaintedRows(1275, 1275 + 24, density)
        assertEquals(1276..1298, short)
        // Degenerate bounds paint nothing rather than an inverted range.
        assertEquals(0, EmojiPanelLayout.thumbPaintedRows(1275, 1275, density).count())
    }

    @Test fun widthStaysFourDpAtTheRightEdge() {
        assertEquals(4f, EmojiPanelLayout.THUMB_WIDTH_DP)
        val w = (EmojiPanelLayout.THUMB_WIDTH_DP * density).toInt()
        assertEquals(12, w)
        // Inside overlay at the 1080 px right edge: x 1068-1079 on both keyboards.
        assertEquals(1068, 1080 - w)
        assertEquals(8f, EmojiPanelLayout.THUMB_MIN_LENGTH_DP)
    }

    @Test fun coloursAreGboardsMeasuredOnes() {
        assertEquals(0xFF959595.toInt(), EmojiPanelLayout.thumbColor(dark = false)) // 149,149,149
        assertEquals(0xFF68696B.toInt(), EmojiPanelLayout.thumbColor(dark = true)) // 104,105,107
    }
}
