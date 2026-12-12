package xyz.beffa.frog.companion.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gboard's emoji search measured on its captures (query "cat", 1080 x 2412 px at density 3): the
 * window starts at y 912 and the keyboard (strip and letters) at y 1515, where it sits when typing.
 */
class EmojiSearchLayoutTest {
    private val d = 3f
    private val top = 912f
    private val eps = 1f

    @Test fun caretSitsRightAfterTheQueryLikeGboards() {
        // emoji_search__gboard: 'cat' from x 145 (text origin 144 = card 24 + 40 dp), caret x 210-215.
        val textX = EmojiSearchLayout.cardLeft(d) + EmojiSearchLayout.QUERY_X_DP * d
        assertEquals(144f, textX, 0.01f)
        // The bundled face's "cat" advances 66.25 px at 16 sp; at QUERY_WIDTH 1.03 it is 68.24 px, and
        // the caret steps 2 px back into it to land on Gboard's x 210.
        val tuck = EmojiSearchLayout.CARET_TUCK_DP * d
        assertEquals(2f, tuck, 0.01f)
        for (advance in listOf(68.1f, 68.24f, 68.9f)) assertEquals(210f, EmojiSearchLayout.caretX(textX, advance, tuck), 0.01f)
        // A face that needs no tuck (the system's Google Sans Text) keeps the caret at its advance.
        assertEquals(210f, EmojiSearchLayout.caretX(textX, 66.25f), 0.01f)
        // An empty query has its caret on the text origin, tucked or not.
        assertEquals(144f, EmojiSearchLayout.caretX(textX, 0f), 0.01f)
        assertEquals(144f, EmojiSearchLayout.caretX(textX, 0f, tuck), 0.01f)
    }

    @Test fun queryIsAsWideAsGboards() {
        // emoji_search__gboard 'cat': ink from x 146 to the caret at 210, which covers the t's end; the
        // bundled face drew it 146-208. Scaled about the origin (144) by 1.03, the word spans 146-210
        // (rendered letters c 146-168, a 171-192, t 196-211 against Gboard's 146-169, 172-193, 195-).
        val w = EmojiSearchLayout.QUERY_WIDTH
        assertEquals(1.03f, w, 0f)
        fun at(x: Float) = 144f + (x - 144f) * w
        assertEquals(146f, at(146f), 0.1f)
        assertEquals(210f, at(208f), 0.5f)
    }

    @Test fun searchAreaEndsAtTheKeyboardsTop() {
        assertEquals(603f, EmojiSearchLayout.HEIGHT_DP * d, eps)
        assertEquals(1515f, top + EmojiSearchLayout.HEIGHT_DP * d, eps)
    }

    @Test fun headerHasTheBackCircleAndTitle() {
        // The back circle spans x 24-125, y 942-1043.
        assertEquals(75f, EmojiSearchLayout.BACK_CX_DP * d, eps)
        assertEquals(993f, top + EmojiSearchLayout.HEADER_DP * d / 2f, eps)
        assertEquals(102f, 2f * EmojiSearchLayout.BACK_RADIUS_DP * d, eps)
        // "Search emoji": S from x 158 (2 px of side bearing), its ink 969-1014, x-height from 980.
        assertEquals(156f, EmojiSearchLayout.TITLE_X_DP * d, eps)
        assertEquals(1012.5f, top + EmojiSearchLayout.TITLE_BASELINE_DP * d, 0.01f)
    }

    @Test fun titleWordsCloseTheBundledFacesWordGap() {
        // r11 emoji_search: Frog's title inked 158-518 against Gboard's 158-515; "Search" wants +1 px.
        assertEquals(1f, EmojiSearchLayout.TITLE_SEARCH_DX_DP * d, 1e-4f)
    }

    @Test fun titleSWidensToGboardsS() {
        // r20, r19c emoji_search (both themes): Gboard's title inks x 158-515, Frog's 159-514, its ink
        // centroid 1.3-1.4 px right of Gboard's. Letter by letter "Search" is e, a 1 px left and c, h
        // 1 px right; the S is the odd one: Gboard's 158-189, the bundled face's 159-189 and lighter
        // (ink 502 against 523 in light), which alone holds the centroid about 0.7 px right. Moving
        // "Search" 1 px left (TITLE_SEARCH_DX_DP 0) reached x 158 but left e and a 2 px off and the
        // centroid 0.8 px right; the S alone is drawn wider about its right ink edge and a little bolder.
        assertEquals("Search", EmojiSearchLayout.TITLE_SEARCH)
        assertEquals(1.045f, EmojiSearchLayout.TITLE_S_WIDEN, 0f)
        assertEquals(158f, 190f - 31f * EmojiSearchLayout.TITLE_S_WIDEN, 0.5f)
        assertEquals(0.15f, EmojiSearchLayout.TITLE_S_STROKE_PX, 0f)
        // Rendered (render_probe, both themes): S 158-189 with ink 521 against 523 (508 against 514
        // dark), the title 158-514 against 158-515, every left edge within 1 px of Gboard's, the centroid
        // 0.20 and 0.19 px left of Gboard's to y 1011 and 0.23 and 0.25 px right with the j's tail.
        // The rest of the title stays where r18 fitted it.
        assertEquals(1f, EmojiSearchLayout.TITLE_SEARCH_DX_DP * d, 1e-4f)
    }

    @Test fun titleEmojiGlyphsLandOnGboardsLeftEdges() {
        // r18, r17c emoji_search (both themes): Gboard's e369 m405 o455 j492 i507, its h ending at 347.
        val gboard = intArrayOf(369, 405, 455, 492, 507)
        // Frog's "emoji" drawn whole 2 px left of its plain run: e366 m403 o456 j494 i510, h ending at 348.
        val frogR17 = intArrayOf(366, 403, 456, 494, 510)
        val plainRun = IntArray(5) { frogR17[it] + 2 }
        assertEquals("emoji", EmojiSearchLayout.TITLE_EMOJI)
        assertEquals(5, EmojiSearchLayout.TITLE_EMOJI_DX_PX.size)
        val drawn = IntArray(5) { plainRun[it] + EmojiSearchLayout.TITLE_EMOJI_DX_PX[it].toInt() }
        for (i in 0 until 5) {
            assertEquals("glyph $i is a whole-pixel move", EmojiSearchLayout.TITLE_EMOJI_DX_PX[i], EmojiSearchLayout.TITLE_EMOJI_DX_PX[i].toInt().toFloat(), 0f)
            assertEquals("glyph $i", gboard[i], drawn[i])
        }
        // The word gap (h's right edge to e's left edge, exclusive) is Gboard's 21 px within 1.
        assertEquals(21f, (drawn[0] - 348 - 1).toFloat(), 1f)
        // "emoji" spans e's left edge to i's right edge: Gboard 369-515 (147 px), i 9 px wide on both.
        assertEquals(147f, (drawn[4] + 8 - drawn[0] + 1).toFloat(), 1f)
    }

    @Test fun cardHoldsResultsDividerAndField() {
        assertEquals(24f, EmojiSearchLayout.cardLeft(d), eps)
        assertEquals(1056f, EmojiSearchLayout.cardRight(1080f, d), eps)
        assertEquals(1074f, top + EmojiSearchLayout.cardTop(d), eps)
        assertEquals(1503f, top + EmojiSearchLayout.cardBottom(d), eps)
        assertEquals(48f, EmojiSearchLayout.CARD_RADIUS_DP * d, eps)
        // Divider at y 1392-1394, the field row below it centred on 1449.
        assertEquals(1392f, top + EmojiSearchLayout.dividerTop(d), eps)
        assertEquals(3f, EmojiSearchLayout.DIVIDER_DP * d, eps)
        assertEquals(1449f, top + EmojiSearchLayout.fieldCenterY(d), eps)
        // Magnifier centred at x 86, the query from x 146, the clear button's 46 px circle at x 999.
        assertEquals(86f, 24f + EmojiSearchLayout.MAGNIFIER_CX_DP * d, eps)
        assertEquals(144f, 24f + EmojiSearchLayout.QUERY_X_DP * d, eps)
        assertEquals(999f, 1056f - EmojiSearchLayout.CLEAR_CX_FROM_RIGHT_DP * d, eps)
        assertEquals(46f, 2f * EmojiSearchLayout.CLEAR_RADIUS_DP * d, eps)
        // The caret: 2 dp wide, 70 px tall; the query's baseline 16 px under the field's centre ('cat'
        // ink ends on row 1465 in both themes).
        assertEquals(6f, EmojiSearchLayout.CARET_WIDTH_DP * d, eps)
        assertEquals(70f, EmojiSearchLayout.CARET_HEIGHT_DP * d, eps)
        assertEquals(1465f, top + EmojiSearchLayout.fieldCenterY(d) + EmojiSearchLayout.QUERY_BASELINE_DP * d, 0.01f)
    }

    @Test fun resultsFillTwoRowsColumnByColumn() {
        val cardLeft = EmojiSearchLayout.cardLeft(d)
        val cardTop = top + EmojiSearchLayout.cardTop(d)
        // Gboard's first column is centred on x 92.5, the next ones 137 px apart; rows on y 1154.25 and 1313.75.
        assertEquals(92.5f, cardLeft + EmojiSearchLayout.resultCenterX(0, d), eps)
        assertEquals(92.5f, cardLeft + EmojiSearchLayout.resultCenterX(1, d), eps)
        assertEquals(229.5f, cardLeft + EmojiSearchLayout.resultCenterX(2, d), eps)
        assertEquals(914.5f, cardLeft + EmojiSearchLayout.resultCenterX(12, d), eps)
        assertEquals(1154.25f, cardTop + EmojiSearchLayout.resultCenterY(0, d), 0.01f)
        assertEquals(1313.75f, cardTop + EmojiSearchLayout.resultCenterY(1, d), 0.01f)
        assertEquals(1154.25f, cardTop + EmojiSearchLayout.resultCenterY(2, d), 0.01f)
        assertEquals(0, EmojiSearchLayout.resultColumn(1))
        assertEquals(1, EmojiSearchLayout.resultRow(1))
        assertEquals(8, EmojiSearchLayout.columns(16))
        assertEquals(8, EmojiSearchLayout.columns(15))
        // Seven and a half columns show in the 1032 px card, so the strip visibly scrolls.
        val shown = (EmojiSearchLayout.cardRight(1080f, d) - cardLeft) / (EmojiSearchLayout.RESULT_PITCH_DP * d)
        assertTrue("columns shown $shown", shown in 7.2f..7.8f)
        assertEquals(8 * 137f, EmojiSearchLayout.contentWidth(16, d), eps)
    }

    @Test fun resultColumnsAre137PxApartAsMeasured() {
        // Ink centres on both captures: 92.5, 229, 366.5, 503, 640.5, 776, 914.5 (137.0 apart, not 137.5).
        val cardLeft = EmojiSearchLayout.cardLeft(d)
        val measured = floatArrayOf(92.5f, 229f, 366.5f, 503f, 640.5f, 776f, 914.5f)
        for (col in measured.indices) {
            assertEquals("column $col", measured[col], cardLeft + EmojiSearchLayout.resultCenterX(col * 2, d), 1.5f)
        }
        // Without a measured strip the eighth column keeps the plain step...
        assertEquals(1051.5f, cardLeft + EmojiSearchLayout.resultCenterX(14, d), eps)
    }

    @Test fun theCutColumnIsCentredOnTheStripsEdge() {
        // emoji_search__gboard, both themes: the eighth column's crying cat starts at x 1006 and the
        // caterpillar at 1013, 5 and 4 px right of Frog's plain 137 px step (1001, 1009): Gboard
        // centres the column the strip's end (x 1056) cuts on that edge, so half of it shows.
        val cardLeft = EmojiSearchLayout.cardLeft(d)
        val strip = (EmojiSearchLayout.cardRight(1080f, d) - cardLeft).toInt()
        assertEquals(1032, strip)
        val cols = EmojiSearchLayout.Columns(d, strip)
        assertEquals(7, cols.peekColumn)
        assertEquals(4.5f, cols.peekGap, 0.01f)
        val eighth = cardLeft + EmojiSearchLayout.resultCenterX(14, d, columns = cols)
        assertEquals(1056f, eighth, 0.01f)
        // The first seven columns keep Gboard's measured centres.
        val measured = floatArrayOf(92.5f, 229f, 366.5f, 503f, 640.5f, 776f, 914.5f)
        for (col in measured.indices) {
            assertEquals("column $col", measured[col], cardLeft + EmojiSearchLayout.resultCenterX(col * 2, d, columns = cols), 1.5f)
        }
        // Columns past the cut one keep the gap; the strip is that much wider; taps follow.
        assertEquals(8 * 137f + 4.5f, EmojiSearchLayout.contentWidth(16, d, columns = cols), 0.01f)
        assertEquals(cols.centerX(7) + 137f, cols.centerX(8), 0.01f)
        assertEquals(6, cols.columnAt(7 * 137f + 2f))
        assertEquals(7, cols.columnAt(7 * 137f + 5f))
        assertEquals(14, EmojiSearchLayout.resultAt(7 * 137f + 10f, 50f, 16, d, columns = cols))
        assertEquals(12, EmojiSearchLayout.resultAt(7 * 137f + 3f, 50f, 16, d, columns = cols))
        assertEquals(-1, cols.columnAt(-1f))
    }

    @Test fun theCutColumnPlacesItsGlyphsAsTheGridDoes() {
        // r21c emoji_search, both themes: only the cut column's crying cat sat 1 px low. Draw it, and
        // a glyph without a placement, through EmojiFont.drawInCell in every result cell, the cut
        // column's included, and in every grid column: each lands at the same offset from the centre
        // and baseline its view passes, its own drop (-1 px at 90 px bounds, EmojiPlacementTest) applied.
        val cat = "\uD83D\uDE3F"
        val size = EmojiPanelLayout.emojiTextSize(32f * d, 107)
        EmojiFont.install(size, mapOf(cat to -1), emptyMap())
        val paint = PenPaint(size, 111f)
        val cardLeft = EmojiSearchLayout.cardLeft(d)
        val strip = (EmojiSearchLayout.cardRight(1080f, d) - cardLeft).toInt()
        val cols = EmojiSearchLayout.Columns(d, strip)
        assertEquals(7, cols.peekColumn)
        assertTrue("column 7 is cut", cols.left(7) + cols.pitch > strip)
        val pad = 5f * d
        val cellW = (1080f - pad * 2f) / 9
        for (glyph in listOf(cat, "\uD83D\uDE00")) {
            val grid = (0 until 9).map { col -> offset(glyph, pad + (col + 0.5f) * cellW, 1846f, paint) }
            val want = grid[0]
            for ((col, o) in grid.withIndex()) {
                assertEquals("grid $col x", want[0], o[0], 0.01f)
                assertEquals("grid $col y", want[1], o[1], 0.01f)
            }
            assertEquals(if (glyph == cat) -1f else 0f, want[1], 0.01f)
            for (i in 0 until 18) {
                val o = offset(glyph, EmojiSearchLayout.resultCenterX(i, d, columns = cols), EmojiSearchLayout.resultCenterY(i, d) + 40f, paint)
                assertEquals("result $i x", want[0], o[0], 0.01f)
                assertEquals("result $i y", want[1], o[1], 0.01f)
            }
        }
    }

    @After fun clearPlacements() {
        EmojiFont.clearPlacements()
    }

    /** Where drawInCell puts [glyph]'s pen for a cell centred on [cx] with its baseline at [baseline], relative to both. */
    private fun offset(glyph: String, cx: Float, baseline: Float, paint: Paint): FloatArray {
        val canvas = PenCanvas()
        EmojiFont.drawInCell(canvas, glyph, cx, baseline, paint)
        assertEquals(1, canvas.pens.size)
        return floatArrayOf(canvas.pens[0][0] - cx, canvas.pens[0][1] - baseline)
    }

    /** The grid's and search's emoji paint at [size], measuring [advance]. The mockable android.jar is empty. */
    private class PenPaint(private var size: Float, private val advance: Float) : Paint() {
        private var align: Align = Align.LEFT
        override fun getTextSize(): Float = size
        override fun setTextSize(textSize: Float) {
            size = textSize
        }
        override fun measureText(text: String): Float = advance
        override fun getTextAlign(): Align = align
        override fun setTextAlign(align: Align) {
            this.align = align
        }
    }

    /** Records each draw's pen. */
    private class PenCanvas : Canvas() {
        val pens = ArrayList<FloatArray>()
        override fun save(): Int = 0
        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float): Boolean = true
        override fun restoreToCount(saveCount: Int) {}
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            pens.add(floatArrayOf(x, y))
        }
    }

    @Test fun thePeekGapStaysSmallOnOtherWidths() {
        val pitch = 137f
        // A strip whose cut column already shows less than half gets no gap...
        val narrow = EmojiSearchLayout.Columns(d, (7 * pitch + 40f).toInt())
        assertEquals(0f, narrow.peekGap, 0.01f)
        assertEquals(7 * 137f + 68.5f, narrow.centerX(7), 0.01f)
        // ...a wider one at most 2 dp, and an unmeasured strip none.
        val wide = EmojiSearchLayout.Columns(d, (7 * pitch + 120f).toInt())
        assertEquals(6f, wide.peekGap, 0.01f)
        assertEquals(0f, EmojiSearchLayout.Columns(d, 0).peekGap, 0.01f)
        assertEquals(0f, EmojiSearchLayout.Columns.plain(d).peekGap, 0.01f)
    }

    @Test fun resultRowsLandOnGboardsInk() {
        // Same glyphs, same font: Frog's 159 px rows drew the second row's cat faces at 1265-1355 and the
        // first row's yarn ball at 1104-1202, 160.5 px rows the cats at 1268-1358; Gboard's are at
        // 1267-1357 and 1104-1203.
        val cardTop = top + EmojiSearchLayout.cardTop(d)
        val oldRow = EmojiSearchLayout.RESULT_ROW_DP * d
        val yarnShift = cardTop + EmojiSearchLayout.resultCenterY(0, d) - (cardTop + 0.5f * oldRow)
        val catShift = cardTop + EmojiSearchLayout.resultCenterY(1, d) - (cardTop + 1.5f * oldRow)
        assertEquals(0.5f, yarnShift, 0.5f)
        assertEquals(1.25f, catShift, 0.01f)
        // At density 3 the row centres are 80.25 and 239.75 px from the card's top: the second row a
        // pixel above the 160.5 px pitch's 240.75 (cats at 1268-1358), the first row where it was.
        assertEquals(80.25f, EmojiSearchLayout.resultCenterY(0, d), 0.001f)
        assertEquals(239.75f, EmojiSearchLayout.resultCenterY(1, d), 0.001f)
        assertEquals(80.25f, EmojiSearchLayout.resultCenterY(14, d), 0.001f)
        assertEquals(239.75f, EmojiSearchLayout.resultCenterY(15, d), 0.001f)
        // r20, r19c emoji_search (both themes): the second row's tops are at 1267 in all seven columns
        // on both keyboards (one dark cell of Frog's at 1268), and each cell's ink centroid sits
        // 0.05-0.13 px under Gboard's in both rows alike: the step stays 159.5 px; 158.5 would lift the
        // second row a pixel over Gboard's.
        assertEquals(159.5f, EmojiSearchLayout.RESULT_ROW_STEP_DP * d, 0.001f)
        // The rows still end above the divider at y 1392.
        assertTrue(cardTop + EmojiSearchLayout.resultCenterY(1, d) + 46f < top + EmojiSearchLayout.dividerTop(d))
    }

    @Test fun thePressedHighlightCoversTheRowATapPicks() {
        // Bands split halfway between the row centres (160 px); the highlight follows the hit-test bands
        // and stays inside the 318 px strip.
        val strip = EmojiSearchLayout.resultsDp(2) * d
        assertEquals(318f, strip, 0.01f)
        assertEquals(0f, EmojiSearchLayout.resultTop(0, d), 0.01f)
        assertEquals(160f, EmojiSearchLayout.resultBottom(0, d), 0.01f)
        assertEquals(160f, EmojiSearchLayout.resultTop(1, d), 0.01f)
        assertEquals(318f, EmojiSearchLayout.resultBottom(1, d), 0.01f)
        assertTrue(EmojiSearchLayout.resultBottom(3, d) <= strip)
        // Each row's glyph centre sits inside its band, and a tap anywhere in the band picks that result.
        for (i in 0 until 4) {
            val top = EmojiSearchLayout.resultTop(i, d)
            val bottom = EmojiSearchLayout.resultBottom(i, d)
            assertTrue(EmojiSearchLayout.resultCenterY(i, d) in top..bottom)
            val x = EmojiSearchLayout.resultCenterX(i, d)
            assertEquals(i, EmojiSearchLayout.resultAt(x, top + 0.01f, 16, d))
            assertEquals(i, EmojiSearchLayout.resultAt(x, bottom - 0.01f, 16, d))
        }
        // Contiguous bands: a tap on each side of the 160 px edge picks the row the highlight covers.
        for (col in 0 until 8) {
            val x = EmojiSearchLayout.resultCenterX(col * 2, d)
            assertEquals(EmojiSearchLayout.resultBottom(col * 2, d), EmojiSearchLayout.resultTop(col * 2 + 1, d), 0f)
            assertEquals(col * 2, EmojiSearchLayout.resultAt(x, 159.99f, 16, d))
            assertEquals(col * 2 + 1, EmojiSearchLayout.resultAt(x, 160f, 16, d))
            assertEquals(col * 2 + 1, EmojiSearchLayout.resultAt(x, 317.99f, 16, d))
            assertEquals(-1, EmojiSearchLayout.resultAt(x, 318f, 16, d))
        }
        // The one-row fit: the band is the whole 159 px strip.
        assertEquals(0f, EmojiSearchLayout.resultTop(3, d, rows = 1), 0.01f)
        assertEquals(159f, EmojiSearchLayout.resultBottom(3, d, rows = 1), 0.01f)
    }

    @Test fun theFullSearchFitsAboveAPortraitKeyboard() {
        // Portrait: 603 px of room from y 912 to the keyboard at 1515.
        assertEquals(EmojiSearchLayout.Fit.FULL, EmojiSearchLayout.fit(603, d))
        assertEquals(EmojiSearchLayout.Fit.FULL, EmojiSearchLayout.fit(Int.MAX_VALUE, d))
        assertEquals(603f, EmojiSearchLayout.heightDp(EmojiSearchLayout.Fit.FULL) * d, eps)
        assertEquals(1074f, top + EmojiSearchLayout.cardTop(d, EmojiSearchLayout.Fit.FULL), eps)
    }

    @Test fun aShortWindowDropsTheHeaderThenARow() {
        val card = EmojiSearchLayout.Fit.CARD
        val row = EmojiSearchLayout.Fit.ROW
        // One pixel short of the full search: the card alone, 12 + 429 + 12 px.
        assertEquals(card, EmojiSearchLayout.fit(602, d))
        assertEquals(453f, EmojiSearchLayout.heightDp(card) * d, eps)
        assertEquals(card, EmojiSearchLayout.fit(453, d))
        assertEquals(12f, EmojiSearchLayout.cardTop(d, card), eps)
        assertEquals(441f, EmojiSearchLayout.cardBottom(d, card), eps)
        assertEquals(12f + 318f, EmojiSearchLayout.dividerTop(d, card), eps)
        // Less room still (a landscape phone): one row of results.
        assertEquals(row, EmojiSearchLayout.fit(452, d))
        assertEquals(294f, EmojiSearchLayout.heightDp(row) * d, eps)
        assertEquals(12f + 159f, EmojiSearchLayout.dividerTop(d, row), eps)
        assertEquals(12f + 159f + 3f + 54f, EmojiSearchLayout.fieldCenterY(d, row), eps)
        assertEquals(282f, EmojiSearchLayout.cardBottom(d, row), eps)
        // Nothing fits: the smallest, which the frame then keeps off the keyboard as best it can.
        assertEquals(row, EmojiSearchLayout.fit(100, d))
        assertEquals(row, EmojiSearchLayout.fit(0, d))
        // Every fit ends 4 dp above the keyboard.
        for (f in EmojiSearchLayout.Fit.entries) {
            assertEquals(
                EmojiSearchLayout.heightDp(f) * d - EmojiSearchLayout.BOTTOM_GAP_DP * d,
                EmojiSearchLayout.cardBottom(d, f),
                eps,
            )
        }
    }

    @Test fun oneRowOfResultsFillsColumnsOneByOne() {
        assertEquals(3, EmojiSearchLayout.resultColumn(3, rows = 1))
        assertEquals(0, EmojiSearchLayout.resultRow(3, rows = 1))
        assertEquals(16, EmojiSearchLayout.columns(16, rows = 1))
        assertEquals(16 * 137f, EmojiSearchLayout.contentWidth(16, d, rows = 1), eps)
        assertEquals(80.25f, EmojiSearchLayout.resultCenterY(5, d, rows = 1), 0.01f)
        assertEquals(2, EmojiSearchLayout.resultAt(2 * 137f + 10f, 100f, 16, d, rows = 1))
        // Below the single row is the divider, not a result.
        assertEquals(-1, EmojiSearchLayout.resultAt(10f, 160f, 16, d, rows = 1))
    }

    @Test fun resultHitsFollowTheColumns() {
        assertEquals(0, EmojiSearchLayout.resultAt(60f, 50f, 16, d))
        assertEquals(1, EmojiSearchLayout.resultAt(60f, 200f, 16, d))
        assertEquals(2, EmojiSearchLayout.resultAt(140f, 50f, 16, d))
        assertEquals(15, EmojiSearchLayout.resultAt(7 * 137f + 10f, 300f, 16, d))
        // Past the last result, above or below the rows: nothing.
        assertEquals(-1, EmojiSearchLayout.resultAt(140f, 200f, 3, d))
        assertEquals(-1, EmojiSearchLayout.resultAt(60f, 318f, 16, d))
        assertEquals(-1, EmojiSearchLayout.resultAt(-1f, 10f, 16, d))
    }

    @Test fun searchLettersHaveNoEmojiKey() {
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
        assertTrue(letters.rows.last().any { it.type == KeyType.EMOJI })
        val search = Layouts.emojiSearch(letters)
        val bottom = search.rows.last()
        assertFalse(bottom.any { it.type == KeyType.EMOJI || it.type == KeyType.LANGUAGE })
        // ?123 , space . enter: the space bar takes the emoji key's room, so the row keeps its width.
        assertEquals(
            listOf(KeyType.TO_SYMBOLS, KeyType.CHAR, KeyType.SPACE, KeyType.CHAR, KeyType.ENTER),
            bottom.map { it.type },
        )
        val before = letters.rows.last().sumOf { it.width.toDouble() }
        assertEquals(before, bottom.sumOf { it.width.toDouble() }, 1e-4)
        val space = { l: KeyboardLayout -> l.rows.last().first { it.type == KeyType.SPACE }.width }
        assertEquals(space(letters) + 1f, space(search), 1e-4f)
        // Same letters, same name (Shift and the symbol pages treat it as the letters page).
        assertEquals("letters", search.name)
        assertEquals(letters.rows.dropLast(1), search.rows.dropLast(1))
        assertEquals(letters.units, search.units, 1e-4f)
    }

    @Test fun searchLettersDropTheGlobeAndTheCommasEmojiShortcut() {
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = true, showLanguageKey = true)
        val emojiShortcut = Choice.shortcut(ShortcutKind.EMOJI)
        assertTrue(letters.rows.last().any { emojiShortcut in it.more })
        val search = Layouts.emojiSearch(letters)
        val bottom = search.rows.last()
        assertFalse(bottom.any { it.type == KeyType.LANGUAGE })
        assertFalse(bottom.any { emojiShortcut in it.more })
        // The comma keeps its other shortcuts.
        val comma = bottom.first { it.text == "," }
        assertTrue(comma.more.contains(Choice.shortcut(ShortcutKind.SETTINGS)))
        assertTrue(search.hasNumberRow)
    }

    @Test fun dockedScrimStartsAtTheWindowTop() {
        // The window lies under the status bar while searching: the scrim covers it from y 0 (the
        // screen's top) to the search's top, the whole width, so (540,60) dims like Gboard's.
        val r = FloatArray(4)
        EmojiSearchLayout.dockedScrim(1080, 912, r)
        assertEquals(0f, r[0], 0f)
        assertEquals(0f, r[1], 0f)
        assertEquals(1080f, r[2], 0f)
        assertEquals(912f, r[3], 0f)
        assertTrue(60f >= r[1] && 60f < r[3])
        // A search laid out at the very top (no room) leaves no scrim, never a negative one.
        EmojiSearchLayout.dockedScrim(1080, -4, r)
        assertEquals(0f, r[3], 0f)
    }

    @Test fun theDockedSearchStaysBelowTheStatusBarItsScrimCovers() {
        // Portrait at 1080 x 2412: the window lies under the 132 px status bar while searching, the
        // keyboard's top at 1515. The search keeps its full fit and its place on the keyboard's top.
        assertEquals(1515 - 132, EmojiSearchLayout.dockedRoom(1515, 132))
        assertEquals(EmojiSearchLayout.Fit.FULL, EmojiSearchLayout.fit(EmojiSearchLayout.dockedRoom(1515, 132), d))
        assertEquals(912, EmojiSearchLayout.dockedTop(1515, 603, 132))
        // A window that stops below the bar (before API 30, floating's sibling path): nothing changes.
        assertEquals(1515, EmojiSearchLayout.dockedRoom(1515, 0))
        assertEquals(912, EmojiSearchLayout.dockedTop(1515, 603, 0))
    }

    @Test fun aLandscapeSearchNeverRisesUnderTheStatusBar() {
        // Landscape phone, 360 dp tall (1080 px) with a 24 dp (72 px) status bar the window now lies
        // under, the keyboard's top at 650 px: 650 px of window above the keys but only 578 below the
        // bar. Counting the bar would pick the full search (603 px), its header rising 25 px under
        // the bar; the room below the bar picks the card, which stays on the bar's bottom or lower.
        val bar = 72
        val panelTop = 650
        assertEquals(EmojiSearchLayout.Fit.FULL, EmojiSearchLayout.fit(panelTop, d))
        val room = EmojiSearchLayout.dockedRoom(panelTop, bar)
        assertEquals(578, room)
        assertEquals(EmojiSearchLayout.Fit.CARD, EmojiSearchLayout.fit(room, d))
        // With a taller keyboard preset (top at 500), only one row fits below the bar.
        val tight = EmojiSearchLayout.dockedRoom(500, bar)
        assertEquals(EmojiSearchLayout.Fit.ROW, EmojiSearchLayout.fit(tight, d))
        for (f in EmojiSearchLayout.Fit.entries) {
            val h = Math.round(EmojiSearchLayout.heightDp(f) * d)
            for (top in listOf(EmojiSearchLayout.dockedTop(panelTop, h, bar), EmojiSearchLayout.dockedTop(500, h, bar))) {
                assertTrue("$f at $top", top >= bar)
            }
        }
        // Even a search that cannot fit is held at the bar's bottom, never above it.
        assertEquals(bar, EmojiSearchLayout.dockedTop(300, 603, bar))
        // A keyboard reaching past the bar's bottom: no room, the search on the keyboard's top.
        assertEquals(0, EmojiSearchLayout.dockedRoom(60, bar))
        assertEquals(60, EmojiSearchLayout.dockedTop(60, 294, bar))
    }

    @Test fun titleAndQueryBaselinesAreFittedOnlyForTheBundledFaces() {
        // The bundled faces take the baselines fitted to emoji_search__gboard; the system Google Sans
        // Text keeps the ones it had (101.5 px title, 17 px under the field's centre).
        assertEquals(EmojiSearchLayout.TITLE_BASELINE_DP, EmojiSearchLayout.titleBaselineDp(bundled = true), 0f)
        assertEquals(101.5f, EmojiSearchLayout.titleBaselineDp(bundled = false) * d, 0.01f)
        assertEquals(EmojiSearchLayout.QUERY_BASELINE_DP, EmojiSearchLayout.queryBaselineDp(bundled = true), 0f)
        assertEquals(17f, EmojiSearchLayout.queryBaselineDp(bundled = false) * d, 0.01f)
    }
}
