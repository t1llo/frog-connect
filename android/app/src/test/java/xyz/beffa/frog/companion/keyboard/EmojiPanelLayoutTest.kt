package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Positions measured on Gboard's emoji panel captures (1080 x 2412 px, 360 dp at density 3). */
class EmojiPanelLayoutTest {
    private val eps = 1f

    @Test fun panelRisesGboardsHeightAboveTheKeyboard() {
        // 1080 px at density 2.625 (411 dp) and at density 3 (360 dp): Gboard's +372 px either way.
        val m411 = KeyboardMetrics(2.625f, 411f, 870f)
        assertEquals(372, EmojiPanelLayout.extraHeight(m411.density, m411.rowScale, 753, m411.maxBodyPx / m411.maxBodyFraction, m411.landscape))
        val m360 = KeyboardMetrics(3f, 360f, 780f)
        assertEquals(372, EmojiPanelLayout.extraHeight(m360.density, m360.rowScale, 753, m360.maxBodyPx / m360.maxBodyFraction, m360.landscape))
        // With 45 dp (135 px) rows under a 25 dp label, the 859 px grid shows about 5.5 rows of emoji.
        val gridPx = 753 + 372 - 132 - 132
        val rows = (gridPx - 75) / 135f
        assertTrue("rows $rows", rows in 5.3f..6f)
    }

    @Test fun extraHeightFollowsAResizedKeyboard() {
        val tall = KeyboardMetrics(2.625f, 411f, 870f, heightFactor = 1.2f)
        assertEquals(446, EmojiPanelLayout.extraHeight(tall.density, tall.rowScale, 800, Float.MAX_VALUE, false))
        val short = KeyboardMetrics(2.625f, 411f, 870f, heightFactor = 0.8f)
        assertEquals(297, EmojiPanelLayout.extraHeight(short.density, short.rowScale, 700, Float.MAX_VALUE, false))
    }

    @Test fun extraHeightStaysWithinTheWindow() {
        // A short window leaves only what fits under 60 % of it; landscape gets nothing.
        assertEquals(1200 * 6 / 10 - 600, EmojiPanelLayout.extraHeight(3f, 1f, 600, 1200f, false))
        assertEquals(0, EmojiPanelLayout.extraHeight(3f, 1f, 900, 1200f, false))
        assertEquals(0, EmojiPanelLayout.extraHeight(3f, 1f, 500, 1080f, true))
    }

    @Test fun headerMatchesGboardPositions() {
        val h = EmojiPanelLayout.header(3f, 1f, titleWidth = 150f)
        // The back arrow's ink spans x 57-105 on emoji__gboard: centred on the whole pixel 81.
        assertEquals(81f, h.backCx, 0.01f)
        assertEquals(162f, h.titleX, eps)
        assertEquals(376f, h.pillLeft, eps)
        assertEquals(706f, h.pillRight, eps)
        assertEquals(786.5f, h.tabCenter(0), eps)
        assertEquals(888.5f, h.tabCenter(1), eps)
        assertEquals(990.5f, h.tabCenter(2), eps)
        // The fourth tab is cut by the screen edge, so the row visibly scrolls (icons are 46 px wide).
        val fourth = h.tabCenter(3)
        assertTrue(fourth - 23f < 1080f && fourth + 23f > 1080f)
    }

    @Test fun headerScalesWithWidthAndMakesRoomForALongTitle() {
        val wide = EmojiPanelLayout.header(2.625f, 411f / 360f, titleWidth = 150f)
        assertEquals(376f, wide.pillLeft, eps) // the same 1080 px screen at another density
        val long = EmojiPanelLayout.header(3f, 1f, titleWidth = 300f)
        assertEquals(162f + 300f + 36f, long.pillLeft, eps)
        // Pill and tabs move together.
        assertEquals(long.pillLeft + 330f, long.pillRight, eps)
        assertEquals(786.5f + (long.pillLeft - 376f), long.tabCenter(0), eps)
    }

    @Test fun tabRowOnlyScrollsForATabOutOfView() {
        // Gboard at 1080 px: Recent, Smileys and People show whole unscrolled, so selecting People
        // (as when its skin-tone popup opens) leaves the search pill in view; Animals peeks past the edge.
        val h = EmojiPanelLayout.header(3f, 1f, titleWidth = 150f)
        val r = EmojiPanelLayout.TAB_RADIUS_DP * 3f
        for (tab in 0..2) assertTrue("tab $tab", EmojiPanelLayout.tabInView(h.tabCenter(tab), r, 0f, 1080f))
        assertFalse(EmojiPanelLayout.tabInView(h.tabCenter(3), r, 0f, 1080f))
        // Scrolled far right (Flags), going back to Smileys needs a scroll again.
        assertFalse(EmojiPanelLayout.tabInView(h.tabCenter(1), r, 900f, 1080f))
    }

    @Test fun bottomBarIsBalancedBetweenGboardsEdgeItems() {
        val c = EmojiPanelLayout.barCenters(1080f, 3f, 1f)
        assertEquals(5, c.size)
        assertEquals(74.5f, c[EmojiPanelLayout.BAR_ABC], eps)
        assertEquals(1001.5f, c[EmojiPanelLayout.BAR_DELETE], eps)
        assertEquals(306.25f, c[EmojiPanelLayout.BAR_SEARCH], eps)
        assertEquals(538f, c[EmojiPanelLayout.BAR_EMOJI], eps)
        assertEquals(769.75f, c[EmojiPanelLayout.BAR_EMOTICON], eps)
        // Gboard's selected tab: 115 x 108 px, fully rounded.
        assertEquals(115f, EmojiPanelLayout.SELECTION_WIDTH_DP * 3f, eps)
        assertEquals(108f, EmojiPanelLayout.SELECTION_HEIGHT_DP * 3f, eps)
    }

    @Test fun bottomBarEmoticonIsGboardsShape() {
        // Gboard's ':-)' on emoji__gboard r13c (both themes), in px from the item's centre (864, 2201):
        // dots x 836.5-845, y 2185-2218; dash x 853.2-869.9, y 2196.3-2203.2; paren x 874-891.5, y 2171-2230.
        val dotR = EmojiPanelLayout.EMOTICON_DOT_RADIUS
        assertEquals(-28f, EmojiPanelLayout.EMOTICON_DOT_X - dotR, 1f)
        assertEquals(-18f, EmojiPanelLayout.EMOTICON_DOT_X + dotR, 1f)
        assertEquals(-16f, EmojiPanelLayout.EMOTICON_DOT_TOP_Y - dotR, 1f)
        assertEquals(17f, EmojiPanelLayout.EMOTICON_DOT_BOTTOM_Y + dotR, 1f)
        assertEquals(-10.8f, EmojiPanelLayout.EMOTICON_DASH_LEFT, 0.5f)
        assertEquals(5.86f, EmojiPanelLayout.EMOTICON_DASH_RIGHT, 0.5f)
        assertEquals(-4.7f, EmojiPanelLayout.EMOTICON_DASH_TOP, 0.5f)
        assertEquals(2.2f, EmojiPanelLayout.EMOTICON_DASH_BOTTOM, 0.5f)
        // The paren's box, sampled at 1/20 px.
        var left = Float.MAX_VALUE; var right = -Float.MAX_VALUE; var top = Float.MAX_VALUE; var bottom = -Float.MAX_VALUE
        var parenInk = 0f
        val step = 0.05f
        for (j in -700..700) for (i in 0..700) {
            val x = i * step
            val y = j * step
            if (!EmojiPanelLayout.inEmoticonParen(x, y)) continue
            left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y)
            parenInk += step * step
        }
        assertEquals(10.5f, left, 1f)
        assertEquals(27.5f, right, 1f)
        assertEquals(-30f, top, 1f)
        assertEquals(30f, bottom, 1f)
        // The wedge the Path is cut with: apex midway between the ovals' centres on the middle, the upper
        // ray first, the rays symmetric and reaching past the ink.
        val w = EmojiPanelLayout.emoticonParenWedge()
        assertEquals(6, w.size)
        assertEquals((EmojiPanelLayout.EMOTICON_PAREN_OUTER_CX + EmojiPanelLayout.EMOTICON_PAREN_INNER_CX) / 2f, w[0], 1e-4f)
        assertEquals(0f, w[1], 0f)
        assertTrue(w[3] < 0f && w[5] > 0f)
        assertEquals(w[2], w[4], 0f)
        assertEquals(-w[3], w[5], 1e-4f)
        assertTrue(w[2] > right + 1f && w[5] > bottom + 1f)
        // The round ends sit midway across the stroke, on the rays.
        val endAngle = Math.toDegrees(atan2(EmojiPanelLayout.EMOTICON_PAREN_END_Y.toDouble(), (EmojiPanelLayout.EMOTICON_PAREN_END_X - w[0]).toDouble()))
        assertEquals(EmojiPanelLayout.EMOTICON_PAREN_HALF_ANGLE.toDouble(), endAngle, 0.1)
        val rayAngle = Math.toDegrees(atan2(w[5].toDouble(), (w[4] - w[0]).toDouble()))
        assertEquals(EmojiPanelLayout.EMOTICON_PAREN_HALF_ANGLE.toDouble(), rayAngle, 0.01)
        // Nothing of the ')' leaks left of the wedge's apex or past the outer oval.
        assertFalse(EmojiPanelLayout.inEmoticonParen(w[0] - 1f, 0f))
        assertFalse(EmojiPanelLayout.inEmoticonParen(EmojiPanelLayout.EMOTICON_PAREN_OUTER_CX + EmojiPanelLayout.EMOTICON_PAREN_OUTER_RX + 0.5f, 0f))
        // The stroke is solid on the middle row: about 7.6 px across at y 0.
        val midInk = (0..600).count { EmojiPanelLayout.inEmoticonParen(it * step, 0f) } * step
        assertEquals(7.6f, midInk, 1f)
        // Ink in full-ink pixels: Gboard's dots 138, dash 116, paren 416 (671 in all; the 20 sp text had 588).
        val dotInk = 2f * PI.toFloat() * dotR * dotR
        val dashInk = (EmojiPanelLayout.EMOTICON_DASH_RIGHT - EmojiPanelLayout.EMOTICON_DASH_LEFT) *
            (EmojiPanelLayout.EMOTICON_DASH_BOTTOM - EmojiPanelLayout.EMOTICON_DASH_TOP)
        assertEquals(138f, dotInk, 138f * 0.03f)
        assertEquals(116f, dashInk, 116f * 0.03f)
        assertEquals(416f, parenInk, 416f * 0.03f)
        assertEquals(671f, dotInk + dashInk + parenInk, 671f * 0.05f)
    }

    @Test fun bottomBarHitsSplitHalfwayBetweenItems() {
        val c = EmojiPanelLayout.barCenters(1080f, 3f, 1f)
        assertEquals(EmojiPanelLayout.BAR_ABC, EmojiPanelLayout.barItemAt(0f, c))
        assertEquals(EmojiPanelLayout.BAR_ABC, EmojiPanelLayout.barItemAt(190f, c))
        assertEquals(EmojiPanelLayout.BAR_SEARCH, EmojiPanelLayout.barItemAt(191f, c))
        assertEquals(EmojiPanelLayout.BAR_EMOJI, EmojiPanelLayout.barItemAt(538f, c))
        assertEquals(EmojiPanelLayout.BAR_EMOTICON, EmojiPanelLayout.barItemAt(880f, c))
        assertEquals(EmojiPanelLayout.BAR_DELETE, EmojiPanelLayout.barItemAt(1079f, c))
    }

    @Test fun opensOnRecentsWhenThereAreAny() {
        // Recently used (tab 0) first, then the nine categories (tabs 1..9).
        val o = EmojiPanelLayout.opening(intArrayOf(0, 1, 2, 3), intArrayOf(5, 120, 300, 90))
        assertEquals(EmojiPanelLayout.TAB_RECENT, o.tab)
        assertEquals(0, o.section)
    }

    @Test fun opensOnSmileysWithoutRecents() {
        // The panel leaves the Recently used section out when it is empty...
        val absent = EmojiPanelLayout.opening(intArrayOf(1, 2, 3), intArrayOf(120, 300, 90))
        assertEquals(EmojiPanelLayout.TAB_SMILEYS, absent.tab)
        assertEquals(0, absent.section)
        // ...and an empty one is skipped as well.
        val empty = EmojiPanelLayout.opening(intArrayOf(0, 1, 2), intArrayOf(0, 120, 300))
        assertEquals(EmojiPanelLayout.TAB_SMILEYS, empty.tab)
        assertEquals(1, empty.section)
    }

    @Test fun opensOnRecentsWhereverTheSectionSits() {
        val o = EmojiPanelLayout.opening(intArrayOf(1, 0, 2), intArrayOf(120, 4, 300))
        assertEquals(EmojiPanelLayout.TAB_RECENT, o.tab)
        assertEquals(1, o.section)
    }

    @Test fun emptyGridHighlightsSmileysAndScrollsNowhere() {
        val o = EmojiPanelLayout.opening(IntArray(0), IntArray(0))
        assertEquals(EmojiPanelLayout.TAB_SMILEYS, o.tab)
        assertEquals(-1, o.section)
    }

    @Test fun gridLandsOnGboardsRowsAndBar() {
        // Header 1143-1275, first label's caps from y 1300, its emoji row 1352-1487, the bar from 2134.
        val sectionTop = 1275f
        assertEquals(77f, EmojiPanelLayout.SECTION_HEIGHT_DP * 3f, 0.01f)
        assertEquals(1352f, sectionTop + EmojiPanelLayout.SECTION_HEIGHT_DP * 3f, eps)
        assertEquals(134f, EmojiPanelLayout.BAR_HEIGHT_DP * 3f, 0.01f)
        // The dark capture with one recent emoji: the next label 212 px lower, rows 135 px apart.
        val second = sectionTop + (EmojiPanelLayout.SECTION_HEIGHT_DP + EmojiPanelLayout.ROW_HEIGHT_DP) * 3f
        assertEquals(1487f, second, eps)
        // Its first row's 93 px emoji are centred in 1564-1699: glyph tops at 1585, as Gboard's.
        assertEquals(1585f, second + EmojiPanelLayout.SECTION_HEIGHT_DP * 3f + (135f - 93f) / 2f, eps)
    }

    @Test fun rowsKeepGboardsWholePixelPitch() {
        // emoji__gboard (both themes): the plain faces' ink tops, 21 px under each 135 px row's top.
        val sectionTop = 1275f
        val inkTops = listOf(1373f, 1508f, 1643f, 1778f, 1913f, 2048f)
        inkTops.forEachIndexed { row, y -> assertEquals(y, EmojiPanelLayout.rowTop(sectionTop, row, 3f) + 21f, 0.5f) }
    }

    @Test fun rowsFollowTheirSectionWhereverItSits() {
        // emoji__gboard__dark from r00-r02 opens with a one-row Recently used section, so Smileys starts
        // 212 px lower (section top 1487). Cell by cell, every glyph keeps the ink offset it has in the
        // first section (r05, top 1275): the plain faces 21-113 px under their row's top, the glyphs
        // Gboard's font draws differently their own (rolling on the floor 27-109, the tongue faces
        // 18-116). Rows are placed by the section's top and a whole-pixel pitch only, never per row.
        val first = 1275f
        val second = first + (EmojiPanelLayout.SECTION_HEIGHT_DP + EmojiPanelLayout.ROW_HEIGHT_DP) * 3f
        assertEquals(1487f, second, 0.01f)
        val firstInk = listOf(1373f, 1508f, 1643f, 1778f)
        val secondInk = listOf(1585f, 1720f, 1855f, 1990f)
        for (row in firstInk.indices) {
            assertEquals("first section row $row", firstInk[row], EmojiPanelLayout.rowTop(first, row, 3f) + 21f, 0.01f)
            assertEquals("second section row $row", secondInk[row], EmojiPanelLayout.rowTop(second, row, 3f) + 21f, 0.01f)
            // Both bands end 113 px under the row's top (93 px glyphs), as in either capture.
            assertEquals(secondInk[row] + 92f, EmojiPanelLayout.rowTop(second, row, 3f) + 113f, 0.01f)
        }
    }

    @Test fun sectionLabelTracksToGboardsWidth() {
        // "SMILEYS AND EMOTIONS" at 12 sp (36 px): Frog's ink ran x 38-540 at 0.102 em, Gboard's 37-529.
        val steps = "SMILEYS AND EMOTIONS".length - 1
        val textPx = 36f
        val oldWidth = 540f - 38f + 1f
        val width = oldWidth - steps * (0.102f - EmojiPanelLayout.LABEL_TRACKING_EM) * textPx
        assertEquals(529f - 37f + 1f, width, 1f)
        // The first glyph starts half a tracking step after the drawing x; it was at 38 with x 12.3 dp.
        val oldStart = 12.3f * 3f + 0.102f * textPx / 2f
        val start = EmojiPanelLayout.LABEL_X_DP * 3f + EmojiPanelLayout.LABEL_TRACKING_EM * textPx / 2f
        assertEquals(37f, 38f + (start - oldStart), 0.5f)
    }

    /**
     * r18 (C42): the label's word gaps. r17c emoji, both themes, glyph left edges of "SMILEYS AND
     * EMOTIONS": Gboard S37 M65 I99 L113 E136 Y159 S184 | A221 N252 D281 | E324 M348 O382 T411 I438
     * O450 N483 S510 (line ends at 529); Frog S37 M63 I99 L113 E136 Y158 S183 | A219 N249 D279 | E320
     * M345 O380 T411 I437 O449 N483 S511 (ends at 529).
     *
     * r20: r19c (r18's fit, both themes) ends at 530 against 529, the ink centroid x 285.95 against
     * Gboard's 284.77. 0.0855 em ended at 529 (centroid 0.44 px right) but rendered N, E and M 3 px
     * left (max 3, sum 25) and the band 25% further from Gboard's pixels (864 to 1079 light), so the
     * r18 tracking stays: the 1 px is the bundled face's letter widths, not their places.
     */
    @Test fun sectionLabelWordGapsOpenToGboards() {
        val textPx = 36f
        assertEquals(0.625f, EmojiPanelLayout.LABEL_WORD_SPACING_EM * textPx, 1e-4f)
        assertEquals(-0.0004f, EmojiPanelLayout.LABEL_TRACKING_EM - 0.0874f, 1e-6f)
        val text = "SMILEYS AND EMOTIONS"
        val gboard = intArrayOf(37, 65, 99, 113, 136, 159, 184, 221, 252, 281, 324, 348, 382, 411, 438, 450, 483, 510)
        val frogR17 = intArrayOf(37, 63, 99, 113, 136, 158, 183, 219, 249, 279, 320, 345, 380, 411, 437, 449, 483, 511)
        // Each glyph moves by the spaces before it times the word spacing, and by its index in the
        // string (spaces are tracked too) times the tracking change.
        val moved = FloatArray(gboard.size)
        var glyph = 0
        var spaces = 0
        for ((i, ch) in text.withIndex()) {
            if (ch == ' ') { spaces++; continue }
            moved[glyph] = frogR17[glyph] + spaces * EmojiPanelLayout.LABEL_WORD_SPACING_EM * textPx +
                i * (EmojiPanelLayout.LABEL_TRACKING_EM - 0.0874f) * textPx
            glyph++
        }
        var before = 0f
        var after = 0f
        for (k in gboard.indices) {
            before += abs(frogR17[k] - gboard[k]).toFloat()
            after += abs(moved[k] - gboard[k])
            // As continuous positions, before the pixel edges round (E's 321.1 inks from 322).
            assertEquals("glyph $k", gboard[k].toFloat(), moved[k], 3f)
        }
        assertEquals(23f, before, 0f)
        assertTrue("sum of left-edge errors falls", after < before)
        // Rendered with Robolectric's native graphics (sdk 35, pixel for pixel the device's r17c Frog
        // edges before the change), light and dark alike: every left edge within 2 px of Gboard's.
        val rendered = intArrayOf(37, 63, 99, 113, 136, 158, 183, 219, 250, 280, 322, 346, 381, 412, 438, 450, 484, 512)
        var sum = 0
        for (k in gboard.indices) {
            assertTrue("rendered glyph $k", abs(rendered[k] - gboard[k]) <= 2)
            sum += abs(rendered[k] - gboard[k])
        }
        assertEquals(18, sum)
        // r20 render (and r19c on the device), both themes: the line ends at 530, 1 px past Gboard's
        // 529; text_edges.py checks that right edge too, allowing the caption 2 px.
    }

    @Test fun sectionLabelFitAppliesToTheBundledFaceOnly() {
        // r17c measured the bundled medium face; the system Google Sans Text is Gboard's own face.
        assertEquals(EmojiPanelLayout.LABEL_TRACKING_EM, EmojiPanelLayout.labelTrackingEm(bundledFace = true), 0f)
        assertEquals(EmojiPanelLayout.LABEL_WORD_SPACING_EM, EmojiPanelLayout.labelWordSpacingEm(bundledFace = true), 0f)
        assertEquals(0.0874f, EmojiPanelLayout.labelTrackingEm(bundledFace = false), 0f)
        assertEquals(0f, EmojiPanelLayout.labelWordSpacingEm(bundledFace = false), 0f)
    }

    @Test fun skinToneMarkSitsInGboardsCorner() {
        // skin_tone__gboard: marks 12.5 px a side, right edges 129.75 / 246.75 / 362.75 for the first three
        // columns, bottoms 1485.75 for the row from 1352 (and every 135 px below it).
        assertEquals(12.5f, EmojiPanelLayout.MARK_SIZE_DP * 3f, 0.01f)
        val cellW = (1080f - 2 * 15f) / 9f
        listOf(129.75f, 246.75f, 362.75f).forEachIndexed { col, right ->
            assertEquals(right, EmojiPanelLayout.markRight(15f + (col + 0.5f) * cellW, 3f), 0.7f)
        }
        for (row in 0 until 5) {
            val cy = EmojiPanelLayout.rowTop(1275f, row, 3f) + 67.5f
            assertEquals(1485.75f + row * 135f, EmojiPanelLayout.markBottom(cy, 3f), 0.5f)
        }
    }

    @Test fun scrollThumbShowsOnOpeningThenFadesLikeThePlatforms() {
        // Opening holds it past Gboard's 1.2 s capture; a scroll later gets the platform's own delay.
        assertEquals(EmojiPanelLayout.OPEN_THUMB_MS.toInt(), EmojiPanelLayout.thumbDelay(1200, 0L))
        assertTrue(EmojiPanelLayout.thumbDelay(300, 1200L) + 1200L >= 1500L)
        assertTrue(EmojiPanelLayout.OPEN_THUMB_MS + 250L < 2000L)
        assertEquals(300, EmojiPanelLayout.thumbDelay(300, 5000L))
        assertEquals(300, EmojiPanelLayout.thumbDelay(300, -1L))
    }

    @Test fun tabJumpNeverWakesTheThumbEvenOnItsFlingFrame() {
        val gate = EmojiPanelLayout.ThumbGate()
        gate.jumpStarted()
        assertEquals("scrollTo's wake-up", -1, gate.delayFor(300, 10_000L))
        gate.jumpEnded()
        // ScrollView.computeScroll calls awakenScrollBars() before the override's scrollComputed() runs.
        assertEquals("the zero-velocity fling's first computeScroll", -1, gate.delayFor(300, 10_016L))
        gate.scrollComputed()
        // After that frame the jump is over: a finger scroll gets the platform's delay again.
        assertEquals(300, gate.delayFor(300, 10_200L))
    }

    @Test fun openingShowsTheThumbEvenRightAfterItsOwnJump() {
        val gate = EmojiPanelLayout.ThumbGate()
        // open() rebuilds (a jump to the opening section), then shows the thumb.
        gate.jumpStarted()
        gate.jumpEnded()
        assertEquals(EmojiPanelLayout.OPEN_THUMB_MS.toInt(), gate.opened(5_000L))
        assertEquals(-1, gate.delayFor(300, 5_016L))
        gate.scrollComputed()
        // A drag soon after opening keeps the opening hold; later ones get the platform's delay.
        assertEquals((EmojiPanelLayout.OPEN_THUMB_MS - 500L).toInt(), gate.delayFor(300, 5_500L))
        assertEquals(300, gate.delayFor(300, 9_000L))
    }

    @Test fun aTouchEndsAJumpsQuietWhenItsFlingWasNeverComputed() {
        val gate = EmojiPanelLayout.ThumbGate()
        gate.jumpStarted()
        gate.jumpEnded()
        // The finger's ACTION_DOWN aborts the fling before any frame computed it.
        gate.touched()
        assertEquals(300, gate.delayFor(300, 1_000L))
        // A computeScroll with no jump pending changes nothing.
        gate.scrollComputed()
        assertEquals(300, gate.delayFor(300, 1_100L))
    }

    /** The People tab's first cell, long-pressed at (71, 1413) in the captures: Gboard's popup. */
    private fun topRowPopup(anchorTop: Float = 1352f, rows: Int = 3, cols: Int = 6): EmojiPanelLayout.PopupBox {
        val density = 3f
        val gridCellW = (1080f - 2f * 5f * density) / 9f
        val frameTop = 1143f - KeyboardGeometry.OVERLAY_HEADROOM_DP * density
        return EmojiPanelLayout.variantPopup(
            anchorCx = 5f * density + gridCellW / 2f,
            anchorTop = anchorTop,
            rows = rows,
            cols = cols,
            cellW = EmojiPanelLayout.popupCellWidth(gridCellW),
            cellH = EmojiPanelLayout.ROW_HEIGHT_DP * density,
            pad = EmojiPanelLayout.POPUP_PAD_DP * density,
            margin = EmojiPanelLayout.POPUP_MARGIN_DP * density,
            width = 1080f,
            minTop = frameTop + EmojiPanelLayout.POPUP_MARGIN_DP * density,
            maxBottom = 2412f,
        )
    }

    @Test fun skinTonePopupSitsAboveTheCellLikeGboards() {
        val p = topRowPopup()
        assertEquals(6f, p.left, eps)
        assertEquals(863f, p.top, eps)
        assertEquals(786f, p.right, eps)
        assertEquals(1352f, p.bottom, eps)
        assertEquals(1f, p.scale, 0f)
        // 3 x 6 cells: centres 116 px apart from x 106, 135 px apart from y 972.5.
        assertEquals(106f, p.cellCenterX(0, 6, 6), eps)
        assertEquals(686f, p.cellCenterX(5, 6, 6), eps)
        assertEquals(972.5f, p.cellCenterY(0), eps)
        assertEquals(1242.5f, p.cellCenterY(2), eps)
    }

    @Test fun skinTonePopupFitsTheHeadroomBand() {
        // The window reaches 288 px above the panel's top (1143); the popup rises 280 px of it.
        val headroom = KeyboardGeometry.OVERLAY_HEADROOM_DP * 3f
        assertEquals(288f, headroom, eps)
        val p = topRowPopup()
        assertTrue(1143f - p.top <= headroom)
        assertEquals(280f, 1143f - p.top, eps)
    }

    @Test fun lowerRowPopupStillGoesAboveTheCell() {
        val p = topRowPopup(anchorTop = 1352f + 2 * 135f)
        assertEquals(1622f, p.bottom, eps)
        assertEquals(1133f, p.top, eps)
        // A single row of tones (waving hand) is one cell row tall, still above the cell.
        val one = topRowPopup(anchorTop = 1622f, rows = 1)
        assertEquals(1622f, one.bottom, eps)
        assertEquals(1622f - 135f - 84f, one.top, eps)
    }

    @Test fun popupNeverPreselectsAVariant() {
        // It opens above the finger, not under it, and a finger held still selects nothing.
        val p = topRowPopup()
        val fingerY = 1413f
        assertTrue(fingerY > p.bottom)
        val gesture = VariantPopupGesture(slop = 24f)
        gesture.start(71f, fingerY)
        assertTrue(!gesture.move(73f, fingerY - 5f))
        assertEquals(VariantPopupGesture.Release.STAY_OPEN, gesture.release(73f, fingerY - 5f, -1))
    }

    @Test fun popupKeepsInsideTheScreenAndShrinksWhenTooTall() {
        // A cell at the right edge: the popup stops 2 dp from it.
        val right = EmojiPanelLayout.variantPopup(1006f, 1352f, 3, 6, 116f, 135f, 42f, 6f, 1080f, 861f, 2412f)
        assertEquals(1074f, right.right, eps)
        // Six rows (people facing a direction) cannot fit above a top-row cell: they cover it, inside the window.
        val tall = topRowPopup(rows = 6)
        assertEquals(861f, tall.top, eps)
        assertTrue(tall.bottom > 1352f && tall.bottom <= 2412f)
        // Taller than the whole window: the cells shrink to fit.
        val huge = EmojiPanelLayout.variantPopup(540f, 900f, 6, 6, 116f, 135f, 42f, 6f, 1080f, 100f, 700f)
        assertTrue(huge.scale < 1f)
        assertEquals(100f, huge.top, eps)
        assertEquals(700f, huge.bottom, eps)
    }

    @Test fun everyVariantPopupKeepsFullSizeInASmallHost() {
        // A 430 dp host at 360 dp: every cell's popup, the three-form wrestlers and bunny ears
        // included, fits without shrinking its emoji.
        val density = 3f
        val gridCellW = (1080f - 2f * 5f * density) / 9f
        val catalog = EmojiCatalog.parse(java.io.File("src/main/assets/emoji/emoji.txt").readText())
        for (cat in catalog.categories) for (cell in cat.cells) {
            if (!cell.hasVariants) continue
            val shape = VariantLayout.shape(cell.variants)
            val p = EmojiPanelLayout.variantPopup(
                540f, 2412f - 100f * density, shape.rows, shape.cols,
                EmojiPanelLayout.popupCellWidth(gridCellW), EmojiPanelLayout.ROW_HEIGHT_DP * density,
                EmojiPanelLayout.POPUP_PAD_DP * density, EmojiPanelLayout.POPUP_MARGIN_DP * density,
                1080f, 2412f - 430f * density, 2412f,
            )
            assertEquals(cell.emoji, 1f, p.scale, 0f)
        }
    }

    @Test fun heldCellIsTheWholeGridCell() {
        // skin_tone__gboard: the long-pressed cell's state layer spans x 15-130 and y 1352-1486, the
        // whole 116.7 x 135 px cell (rows at y 1380 and 1440 run from x 15 to 130), its top on the
        // popup's bottom edge. The rounded corners make it look narrower near its top and bottom.
        val cellW = (1080f - 2 * 15f) / 9f
        assertEquals(116f, EmojiPanelLayout.popupCellWidth(cellW), eps)
        assertEquals(130f - 15f + 1f, cellW, eps)
        assertEquals(1486f - 1352f + 1f, EmojiPanelLayout.ROW_HEIGHT_DP * 3f, eps)
    }

    @Test fun skinTonePopupGlyphsSitOnTheirCellsLikeGboards() {
        // skin_tone__gboard: every 🙇 form's ink centred on x 106, 222, ... 686 (both themes, all rows),
        // the cell centres; the bundled glyphs drew 1 px right of them. Only the glyphs move.
        val p = topRowPopup()
        val dx = EmojiPanelLayout.POPUP_GLYPH_DX_DP * 3f
        assertEquals(-1f, dx, 0.01f)
        for (col in 0 until 6) {
            assertEquals(106f + 116f * col, p.cellCenterX(col, 6, 6), 0.01f)
            assertEquals(107f + 116f * col + dx, 106f + 116f * col, 0.01f)
        }
        assertEquals(780f, p.right - p.left, 0.01f)
    }

    @Test fun searchHintLandsOnGboardsLetters() {
        // The pill starts at x 376; Gboard's "Search" ink starts at 489 and sits 1 px under the bundled
        // face's centred baseline, its letters narrower (1.05 of the face, was 1.08) and its h taller.
        assertEquals(488.5f, 376f + EmojiPanelLayout.HINT_X_DP * 3f, 0.01f)
        assertEquals(1f, EmojiPanelLayout.HINT_DROP_DP * 3f, 0.01f)
        assertEquals(1.05f, EmojiPanelLayout.HINT_WIDTH, 0f)
        // The h rises 35 px over the baseline in the bundled face, 37 px in Gboard's: 1.05 gives 36.75.
        assertEquals(37f, 35f * EmojiPanelLayout.HINT_H_STRETCH, 0.3f)
        // Those apply to the bundled face only; the system Google Sans Text keeps 111 px, undropped.
        assertEquals(EmojiPanelLayout.HINT_X_DP, EmojiPanelLayout.hintXDp(bundled = true), 0f)
        assertEquals(EmojiPanelLayout.HINT_DROP_DP, EmojiPanelLayout.hintDropDp(bundled = true), 0f)
        assertEquals(111f, EmojiPanelLayout.hintXDp(bundled = false) * 3f, 0.01f)
        assertEquals(0f, EmojiPanelLayout.hintDropDp(bundled = false), 0f)
    }

    @Test fun searchHintSWidensToGboardsS() {
        // r20, r19c emoji (both themes): Gboard's "Search" inks x 489-636, centroid x 560.84 light and
        // 561.75 dark (inkbox.py); Frog's 491-636, 1.4 and 1.2 px right of it. Letter by letter only the
        // S differs: Gboard's 489-513, the bundled face's 491-513 (e518 a545 r572 h615 match). Widening
        // the whole word (1.064, from 110.5 px) left e to c 1-2 px off; the S alone is drawn wider
        // about its right ink edge instead: 23 columns become 24.6 and the S inks from 489.
        assertEquals(1.07f, EmojiPanelLayout.HINT_S_WIDEN, 0f)
        assertEquals(489f, 514f - 23f * EmojiPanelLayout.HINT_S_WIDEN, 0.5f)
        // Rendered (render_probe, both themes): ink 489-636, S 489-513 with Gboard's ink, the centroid
        // 0.34 px (light) and 0.21 px (dark) right of Gboard's in the same box; the rest of the word
        // and the h's height ([HINT_H_STRETCH] 1.05: 1.075 reaches y 1188 but takes the centroid past
        // half a pixel) unchanged.
        assertEquals(112.5f, EmojiPanelLayout.HINT_X_DP * 3f, 0.01f)
        assertEquals(1.05f, EmojiPanelLayout.HINT_WIDTH, 0f)
        assertEquals(1.05f, EmojiPanelLayout.HINT_H_STRETCH, 0f)
    }

    @Test fun skinTonePopupCellsAre116PxApartInEveryRow() {
        // skin_tone__gboard: the tone forms' ink centres step 116 px, both themes. Frog's cells keep
        // that pitch for every row length a variant shape uses, full rows and short centred ones.
        for (cols in 1..6) {
            val p = topRowPopup(cols = cols)
            for (rowSize in 1..cols) {
                for (col in 0 until rowSize - 1) {
                    assertEquals("cols $cols row $rowSize col $col", 116f, p.cellCenterX(col + 1, rowSize, cols) - p.cellCenterX(col, rowSize, cols), 0.01f)
                }
            }
        }
    }

    @Test fun abcIsGboardsNarrowerHeavierLabel() {
        // emoji__gboard: A 31-60, C ends at 119 (88 px); the bundled medium face ran 29-121 (92 px) and
        // light. Narrowed about its centre (74.5) and emboldened by a quarter pixel at 45 px.
        assertEquals(0.97f, EmojiPanelLayout.ABC_WIDTH, 0f)
        assertEquals(0.25f, 45f * EmojiPanelLayout.ABC_STROKE_EM, 0.001f)
        val half = (121f - 29f) / 2f * EmojiPanelLayout.ABC_WIDTH
        assertEquals(31f, 75f - half, 1f)
        assertEquals(119f, 75f + half, 1f)
    }

    @Test fun abcSitsOnePixelRightOfItsItem() {
        // r18 (C26a), r17c emoji: Gboard's A 31-59, B 64-87, C 91-118 light, A 30-59, B 64-87, C 91-119
        // dark; Frog's A 30-58, B 63-85, C 90-118 in both. One reference pixel right of the item's centre.
        assertEquals(1f, EmojiPanelLayout.ABC_DX_PX, 0f)
        val frogR17 = intArrayOf(30, 63, 90)
        val light = intArrayOf(31, 64, 91)
        val dark = intArrayOf(30, 64, 91)
        for (k in 0 until 3) {
            val left = frogR17[k] + EmojiPanelLayout.ABC_DX_PX.toInt()
            assertEquals("light $k", light[k], left)
            assertTrue("dark $k", abs(left - dark[k]) <= 1)
        }
        // Only in the bundled face: the system Google Sans Text keeps the item's centre.
        assertEquals(EmojiPanelLayout.ABC_DX_PX, EmojiPanelLayout.abcDxPx(bundledFace = true), 0f)
        assertEquals(0f, EmojiPanelLayout.abcDxPx(bundledFace = false), 0f)
        // The item, its pill and its touch span keep the old centre: only the label moves.
        assertEquals(74.5f, EmojiPanelLayout.barCenters(1080f, 3f, 1f)[EmojiPanelLayout.BAR_ABC], 1e-4f)
    }

    @Test fun fittedTitleLettersLandOnGboardsInk() {
        // At 3x the title is drawn from x 162 (TITLE_X_DP) on the baseline y 1229, 60 px tall.
        val f = EmojiPanelLayout.TitleFit
        val x = EmojiPanelLayout.TITLE_X_DP * 3f
        val base = 1229f
        assertEquals(162f, x, 0.01f)
        // E: ink columns 167-194 and cap top 1186, as on emoji__gboard (Frog's font drew 167-191).
        val r = f.E_RECTS
        var left = Float.MAX_VALUE; var right = -Float.MAX_VALUE; var top = Float.MAX_VALUE; var bottom = -Float.MAX_VALUE
        for (i in r.indices step 4) {
            left = minOf(left, r[i]); top = minOf(top, r[i + 1]); right = maxOf(right, r[i + 2]); bottom = maxOf(bottom, r[i + 3])
        }
        assertEquals(167, (x + left).toInt())
        assertEquals(194, (x + right).toInt())
        assertEquals(1186, (base + top).toInt())
        assertEquals(0f, bottom, 0f)
        // m: the font's m (left side bearing 138 of 2000 units) at 0.96 x M_SCALE, grown by half the
        // stroke, starts on Gboard's column 202 (Frog's font drew it from 200).
        val mLeft = x + f.M_X + 138f / 2000f * 60f * 0.96f * f.M_SCALE - f.M_STROKE / 2f
        assertEquals(202, mLeft.toInt())
        // The dots: tops on row 1182 (Frog's font: 1184), right edges in columns 297 and 312.
        assertEquals(1182, (base + f.DOT_Y - f.DOT_RADIUS).toInt())
        assertEquals(297, (x + f.J_DOT_X + f.DOT_RADIUS).toInt())
        assertEquals(312, (x + f.I_DOT_X + f.DOT_RADIUS).toInt())
    }

    @Test fun emojiLayoutSizeStaysAtTheFittedWholePixelSize() {
        // The device's 😀 is 107 px tall at text size 100 (EmojiMetricsDump, sdk 36): 32 dp at
        // density 3 lays out at 9600 / 107 = 89.72 px, the size the drops, clips and baselines were
        // calibrated at, whose whole-pixel layout size is 89 (measureText 111 = round(1275 x 89 / 1024)).
        val layout = EmojiPanelLayout.emojiTextSize(96f, 107)
        assertEquals(9600f / 107f, layout, 1e-4f)
        assertEquals(89, layout.toInt())
        // No emoji font measured: Noto Color Emoji's 1.17 em, as before.
        assertEquals(96f / 1.17f, EmojiPanelLayout.emojiTextSize(96f, 0), 1e-4f)
        assertEquals(96f / 1.17f, EmojiPanelLayout.emojiTextSize(96f, 200), 1e-4f)
    }

    @Test fun emojiRasterIsDrawnAtGboardsThirtyDp() {
        assertEquals(1.0032f, EmojiPanelLayout.GLYPH_SIZE_FACTOR, 0f)
        // Gboard draws at 30 dp, 90 px: the raster lands within 0.09 px of it.
        val draw = EmojiPanelLayout.glyphDrawSize(EmojiPanelLayout.emojiTextSize(96f, 107))
        assertEquals(90f, draw, 0.09f)
        // r20c: Frog's glyph radius 0.9967-0.9971 of Gboard's; the factor brings it within 0.001.
        for (ratio in listOf(0.9967f, 0.9970f, 0.9971f)) {
            assertEquals(1f, ratio * EmojiPanelLayout.GLYPH_SIZE_FACTOR, 0.001f)
        }
    }

    @Test fun emojiPenStaysOnTheCentredDrawsPixel() {
        // The grid's first three column centres at density 3 and the advance at the layout size
        // (111 px): the pen lands on the whole pixels r20c has both keyboards' glyphs on.
        val advance = 111f
        val pens = listOf(73.33333f, 190f, 306.66666f).map { floor(EmojiPanelLayout.glyphPenX(it, advance) + 0.5f).toInt() }
        assertEquals(listOf(18, 135, 251), pens)
        // At the scaled size the advance would be 112 px, and the pen of the 190 column a pixel left.
        assertEquals(134, floor(EmojiPanelLayout.glyphPenX(190f, 112f) + 0.5f).toInt())
    }
}
