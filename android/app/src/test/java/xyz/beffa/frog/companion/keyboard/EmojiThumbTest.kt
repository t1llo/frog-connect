package xyz.beffa.frog.companion.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        // thumbPaintedRows models InsetDrawable (a top inset shrinks the drawn rect from the top of
        // the platform's bounds); that EmojiPanel really uses a top-only InsetDrawable is checked in
        // panelWrapsTheThumbInATopOnlyInset below.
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

    /**
     * The wiring: no Robolectric here, so read EmojiPanel's thumb block (as SelectionRaceTest and
     * StripModeRulesTest do for the service) and check that the drawn thumb is the measured bar
     * wrapped in an inset of [EmojiPanelLayout.thumbTopInsetPx] at the top and nothing elsewhere,
     * behind the API-29 guard that verticalScrollbarThumbDrawable needs.
     */
    @Test fun panelWrapsTheThumbInATopOnlyInset() {
        val src = File("src/main/java/xyz/beffa/frog/companion/keyboard/EmojiPanel.kt").readText()
        val start = src.indexOf("private val scroll = GridScroll().apply {")
        assertTrue("GridScroll block not found", start >= 0)
        val block = src.substring(start, src.indexOf("addView(grid", start))
        val flat = block.replace(Regex("\\s+"), " ")
        assertTrue(flat.contains("if (Build.VERSION.SDK_INT >= 29) {"))
        assertTrue(flat.contains("setColor(EmojiPanelLayout.thumbColor(theme.dark))"))
        assertTrue(flat.contains("dp(EmojiPanelLayout.THUMB_WIDTH_DP).toInt()"))
        assertTrue(flat.contains("dp(EmojiPanelLayout.THUMB_MIN_LENGTH_DP).toInt()"))
        assertTrue(
            "thumb must be the bar with a top-only inset",
            flat.contains(
                "verticalScrollbarThumbDrawable = android.graphics.drawable.InsetDrawable( " +
                    "thumbBar, 0, EmojiPanelLayout.thumbTopInsetPx(theme.density), 0, 0, )",
            ),
        )
        // Exactly one thumb assignment, so nothing later replaces the inset one.
        assertEquals(1, Regex("verticalScrollbarThumbDrawable\\s*=").findAll(src).count())
        // No raw colour literal left beside the measured constants.
        assertTrue(!block.contains("0xFF68696B") && !block.contains("0xFF959595"))
    }
}
