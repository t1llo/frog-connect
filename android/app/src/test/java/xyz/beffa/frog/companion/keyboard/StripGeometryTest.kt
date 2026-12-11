package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The strip's layout against Gboard's captures: a 1080 x 2412 px phone at 3 px per dp (360 dp wide),
 * the strip's top at y = 1515 px, its content row centred 65.5 px below that.
 */
class StripGeometryTest {
    private val stripTop = 1515f
    private val g = StripGeometry(
        width = 1080f,
        height = 156f,
        density = 3f,
        widthScale = 360f / 411f,
        rowCenter = 65.5f,
        keySidePad = 6f,
    )

    private fun near(expected: Float, actual: Float, tolerance: Float = 4f) =
        assertTrue("expected $expected±$tolerance, was $actual", abs(expected - actual) <= tolerance)

    @Test fun numberRowDigitsSitOverTheTopRowKeys() {
        for (i in 0 until 10) {
            val x = 58f + 107f * i
            assertEquals("tap at $x", "1234567890"[i], g.digitAt(x))
            assertEquals(i, g.digitSlotAt(x))
        }
        // Gboard's digit centres (rest_password): 57, 163.5, 271 … 1020.
        val gboard = floatArrayOf(57f, 163.5f, 271f, 377.5f, 484.5f, 592f, 698.5f, 805.5f, 913f, 1020f)
        for (i in gboard.indices) near(gboard[i], g.digitCenterX(i))
        // Taps beyond the outer keys still type the outer digits.
        assertEquals('1', g.digitAt(0f))
        assertEquals('0', g.digitAt(1080f))
    }

    @Test fun dockedNumberRowSitsOnTheKeysWholePixelCells() {
        // The docked top row's cells are 106, 106, then eight 107 px from x 6 (KeyboardGeometry.cellEdges),
        // so its key faces centre on 59, 165, 271.5 … 1020.5; Gboard's rest_password digits are centred
        // there (ink 48-64, 150-179, 256-286 … 1001-1038), where an even split put them up to 1.5 px right.
        val docked = StripGeometry(1080f, 156f, 3f, 360f / 411f, 65.5f, 6f, wholePixelCells = true)
        val centres = floatArrayOf(59f, 165f, 271.5f, 378.5f, 485.5f, 592.5f, 699.5f, 806.5f, 913.5f, 1020.5f)
        for (i in centres.indices) assertEquals("digit $i", centres[i], docked.digitCenterX(i), 0.001f)
        // Taps follow the same cells: 112 is the second key's first column, 1073 the last key's last.
        assertEquals(0, docked.digitSlotAt(111.9f))
        assertEquals(1, docked.digitSlotAt(112f))
        assertEquals(9, docked.digitSlotAt(1073f))
        assertEquals('1', docked.digitAt(-10f))
        assertEquals('0', docked.digitAt(1080f))
        // The even split stays for one-handed and floating keys, which are not on whole pixels.
        assertEquals(6f + 0.5f * 106.8f, g.digitCenterX(0), 0.001f)
    }

    @Test fun chipMatchesGboardsMeasuredBox() {
        // Gboard's chip for a long clip: x 345..733, y 1533..1628 (389 x 96 px).
        val w = g.chipWidth(1000f)!!
        near(389f, w, 0.5f)
        val left = g.chipLeft(w)
        assertEquals(345f, left)
        assertEquals(733f, left + Math.round(w) - 1f)
        assertEquals(1533f, stripTop + g.chipTop)
        assertEquals(96f, g.chipBottom - g.chipTop)
        assertEquals(24f, g.chipRadius)
        assertFalse(g.chipFits(1000f))
    }

    @Test fun chipTextStartsAndEndsWhereGboardsDoes() {
        val left = 345f
        val right = 734f
        // First glyph ink at 431 px, about 2 px of it side bearing.
        near(86f, g.chipTextX(left) - left)
        // A long clip's label may run to 32 px before the chip's edge: room for "Call Anna b…" (261 px
        // advance at 14.9 sp with its letter spacing, its ink ending at 683 like Gboard's) but not for
        // "Call Anna ba…" (285 px), with 8 px to spare either way for a device's rounding.
        val avail = g.chipTextLimit(right, fits = false) - g.chipTextX(left)
        assertTrue("room $avail", avail >= 260.7f + 8f && avail < 285.3f - 8f)
        // A label that fits keeps 12 dp after it: Gboard's "Undo" chip is 225 px for 106 px of text.
        near(225f, g.chipWidth(106f)!!, 2f)
        assertTrue(g.chipFits(106f))
        assertEquals(right - 36f, g.chipTextLimit(right, fits = true))
        // "Call Anna back" (294 px) does not fit and gets the widest chip.
        assertFalse(g.chipFits(294f))
    }

    @Test fun chipGlyphBox() {
        // The glyph's 54 px box is centred 41.5 px into the chip and on its middle (y 1581).
        near(386.5f, g.chipIconCenterX(345f), 0.01f)
        assertEquals(54f, g.chipIconBox)
        val chipCenterY = stripTop + (g.chipTop + g.chipBottom) / 2f
        assertEquals(1581f, chipCenterY)
        // Every part of Frog's clipboard within 1 px of Gboard's (clip_strip, 3x): its x and y in px.
        val c = ClipBoardShape
        val x0 = g.chipIconCenterX(345f) - g.chipIconBox / 2f
        val y0 = chipCenterY - g.chipIconBox / 2f
        val s = g.chipIconBox / 54f
        fun x(px: Float) = x0 + px * s
        fun y(px: Float) = y0 + px * s
        val half = c.STROKE / 2f
        // The board's outline: x 365.75..408.25, y 1561..1606, a 4.5 px line.
        near(365.75f, x(c.BOARD_LEFT - half), 1f)
        near(408.25f, x(c.BOARD_RIGHT + half), 1f)
        near(1561f, y(c.BOARD_TOP - half), 1f)
        near(1606f, y(c.BOARD_BOTTOM + half), 1f)
        near(4.5f, c.STROKE * s, 0.5f)
        near(6f, (c.BOARD_RADIUS + half) * s, 1f)
        // The clip: a dome x 380..394 up to y 1556 over a bar x 377..397 down to y 1571, a 4.9 px hole.
        near(380f, x(c.CLIP_X - c.DOME_RADIUS), 1f)
        near(394f, x(c.CLIP_X + c.DOME_RADIUS), 1f)
        near(1556f, y(c.DOME_Y - c.DOME_RADIUS), 1f)
        near(377f, x(c.BAR_LEFT), 1f)
        near(397f, x(c.BAR_RIGHT), 1f)
        near(1571f, y(c.BAR_BOTTOM), 1f)
        near(4.9f, 2f * c.HOLE_RADIUS * s, 0.5f)
        near(1563.5f, y(c.HOLE_Y), 1f)
        // The board's top edge stops clear of the hole on both sides, under the bar.
        assertTrue(c.TOP_GAP_LEFT + half <= c.CLIP_X - c.HOLE_RADIUS && c.TOP_GAP_LEFT - half >= c.BAR_LEFT)
        assertTrue(c.TOP_GAP_RIGHT - half >= c.CLIP_X + c.HOLE_RADIUS && c.TOP_GAP_RIGHT + half <= c.BAR_RIGHT)
        // Three 4.25 px lines from x 377, 20, 20 and 14 px long, 8 px apart from y 1576.75.
        near(377f, x(c.LINE_LEFT), 1f)
        near(397f, x(c.LINE_RIGHT), 1f)
        near(391f, x(c.SHORT_LINE_RIGHT), 1f)
        near(1576.75f, y(c.LINE_TOP), 1f)
        near(1592.75f, y(c.LINE_TOP + 2 * c.LINE_PITCH), 1f)
        near(4.25f, c.LINE_HEIGHT * s, 0.5f)
        // One-handed the box scales with the chip (Gboard's 96 / 102 controls).
        assertEquals(54f * OneHandedGeometry.STRIP_CONTROL_SCALE, oneHanded.chipIconBox, 0.01f)
    }

    // The chip one-handed and floating -----------------------------------------------------------------------

    /** One-handed: a 948 px keyboard, the full keyboard's 6 px key side pad (93.6 px key columns). */
    private val oneHanded = StripGeometry(
        948f, 143f, 3f, 330f / 411f, 61.5f, 6f,
        controlScale = OneHandedGeometry.STRIP_CONTROL_SCALE, layout = StripLayout.ONE_HANDED,
    )

    /**
     * Floating: a 743 px keyboard with 14.3 px key side pads (71.4 px key columns), controls and text
     * at 80 / 102, as the strip builds it.
     */
    private val floating = StripGeometry(
        743f, 120f, 3f, 250f / 411f, 51f, 14.3f,
        controlScale = 80f / 102f, textScale = 80f / 102f, layout = StripLayout.FLOATING,
    )

    // Advances of the labels in Frog Strip Sans Chip (res/font/strip_chip.ttf, with kerning): one-handed
    // (42.07 px) with the cut label's 0.007 em letter spacing (0.29 px a character), floating (35.06 px)
    // without.
    private val ohSpacing = StripGeometry.CHIP_ONE_HANDED_LETTER_SPACING * 42.07f
    private val ohCallAnnaSpace = 214.7f + 11 * ohSpacing
    private val ohCallAnnaB = 238.9f + 12 * ohSpacing
    private val callAnn = 152.6f
    private val callAnnaDot = 171.1f

    @Test fun oneHandedChipScalesWithTheControls() {
        // Gboard one-handed: a 342 x 89 px chip whose label reads "Call Anna …".
        val w = oneHanded.chipWidth(1000f)!!
        near(343f, Math.round(w).toFloat(), 2f)
        near(89f, oneHanded.chipBottom - oneHanded.chipTop, 1f)
        near(24f * OneHandedGeometry.STRIP_CONTROL_SCALE, oneHanded.chipRadius, 0.01f)
        val left = oneHanded.chipLeft(w)
        val avail = oneHanded.chipTextLimit(left + Math.round(w), fits = false) - oneHanded.chipTextX(left)
        // Room for "Call Anna …" but not "Call Anna b…", with at least 5 px either way.
        assertTrue("room $avail", avail >= ohCallAnnaSpace + 5f && avail < ohCallAnnaB - 5f)
        assertEquals(StripGeometry.CHIP_ONE_HANDED_LETTER_SPACING, oneHanded.chipTextLetterSpacing(fits = false))
    }

    @Test fun oneHandedChipThatFitsKeepsItsPillAndText() {
        // Only the cut label was measured: a short one-handed label ("Undo", "Paste", a short clip) is
        // measured, sized, spaced and placed as before the cut label took its spacing.
        assertEquals(0f, oneHanded.chipLetterSpacing)
        assertEquals(0f, oneHanded.chipTextLetterSpacing(fits = true))
        val text = 120f
        assertTrue(oneHanded.chipFits(text))
        val s = OneHandedGeometry.STRIP_CONTROL_SCALE
        val w = oneHanded.chipWidth(text)!!
        assertEquals(3f * (28f + 12f) * s + text, w, 0.01f)
        val left = oneHanded.chipLeft(w)
        assertEquals(oneHanded.chipTextX(left), oneHanded.chipLabelX(left, fits = true), 0f)
        assertEquals(left + 3f * 28f * s, oneHanded.chipTextX(left), 0.01f)
    }

    @Test fun oneHandedChipTextSpreadsToGboardsEllipsis() {
        // r10 panel_onehanded: Gboard's "Call Anna …" starts 1 px left of Frog's and its ellipsis sits
        // 2 px right, on the same baseline. Android puts half the letter spacing before each glyph.
        val left = 429f
        val dx = oneHanded.chipLabelX(left, fits = false) - oneHanded.chipTextX(left)
        assertEquals(-1.35f, dx, 0.01f)
        val firstMove = dx + ohSpacing / 2f
        val ellipsisMove = dx + ohSpacing / 2f + 10 * ohSpacing
        assertTrue("C moves $firstMove", firstMove in -1.5f..-0.9f)
        assertTrue("… moves $ellipsisMove", ellipsisMove in 1.5f..2.2f)
        // The baseline, the room and the disc stay as they were.
        assertEquals(66.5f - (-40f + 10f) / 2f, oneHanded.chipTextBaseline(66.5f, -40f, 10f), 0f)
        assertEquals(oneHanded.leftAnchorX, oneHanded.menuDiscCenterX, 0f)
        assertEquals(61.5f, oneHanded.menuDiscCenterY(61.5f), 0f)
        assertEquals(oneHanded.leftAnchorX, oneHanded.menuGlyphX, 0f)
    }

    @Test fun floatingChipScalesWithTheControls() {
        // Gboard floating: a 261 x 75 px chip whose label reads "Call Ann…".
        val w = floating.chipWidth(1000f)!!
        near(261f, Math.round(w).toFloat(), 3f)
        near(75f, floating.chipBottom - floating.chipTop, 1f)
        val left = floating.chipLeft(w)
        val avail = floating.chipTextLimit(left + Math.round(w), fits = false) - floating.chipTextX(left)
        // Room for "Call Ann…" but not "Call Anna…", with at least 5 px either way.
        assertTrue("room $avail", avail >= callAnn + 5f && avail < callAnnaDot - 5f)
        // Without the docked letter spacing the label's ink is Gboard's 148-149 px (153 with it).
        assertEquals(0f, floating.chipLetterSpacing)
    }

    @Test fun floatingChipTextAndDiscSitWhereGboardsDo() {
        // r10 panel_floating: Gboard's "Call Ann…" 2 px left of Frog's and 1 px lower; its ⊞ disc and
        // glyph best matched 0.75 px right and down.
        val left = 578f
        assertEquals(-2f, floating.chipLabelX(left, fits = false) - floating.chipTextX(left), 1e-4f)
        assertEquals(-2f, floating.chipLabelX(left, fits = true) - floating.chipTextX(left), 1e-4f)
        assertEquals(1f, floating.chipTextBaseline(37.5f, -30f, 8f) - (37.5f - (-30f + 8f) / 2f), 1e-4f)
        assertEquals(0.75f, floating.menuDiscCenterX - floating.leftAnchorX, 1e-4f)
        assertEquals(0.75f, floating.menuDiscCenterY(51f) - 51f, 1e-4f)
        assertEquals(floating.menuDiscCenterX, floating.menuGlyphX, 0f)
        assertEquals(floating.menuDiscCenterY(51f), floating.menuGlyphY(51f), 0f)
        // The room the cut measures is unchanged: it starts at chipTextX, not where the text is drawn.
        assertEquals(left + 28f * 3f * 80f / 102f, floating.chipTextX(left), 1e-3f)
    }

    @Test fun nudgesFollowTheLayoutNotTheScales() {
        // The floating and one-handed nudges are the theme's mode, never read off textScale or controlScale.
        val k = 80f / 102f
        val scaledDocked = StripGeometry(743f, 120f, 3f, 250f / 411f, 51f, 14.3f, controlScale = k, textScale = k)
        assertEquals(scaledDocked.chipTextX(578f), scaledDocked.chipLabelX(578f, fits = false), 0f)
        assertEquals(scaledDocked.discY(51f), scaledDocked.menuDiscCenterY(51f), 0f)
        assertEquals(scaledDocked.leftDiscX, scaledDocked.menuDiscCenterX, 0f)
        assertEquals(scaledDocked.menuDiscCenterX, scaledDocked.menuGlyphX, 0f)
        assertEquals(scaledDocked.menuDiscCenterY(51f), scaledDocked.menuGlyphY(51f), 0f)
        assertEquals(0f, scaledDocked.chipTextLetterSpacing(fits = false))
        // A floating card whose controls were not scaled still takes its nudges.
        val unscaledCard = StripGeometry(743f, 120f, 3f, 250f / 411f, 51f, 14.3f, layout = StripLayout.FLOATING)
        assertEquals(-2f, unscaledCard.chipLabelX(578f, fits = true) - unscaledCard.chipTextX(578f), 1e-4f)
        assertEquals(0.75f, unscaledCard.menuDiscCenterY(51f) - 51f, 1e-4f)
        // One-handed spacing is the one-handed layout's, not any strip with smaller controls.
        assertEquals(StripGeometry.CHIP_ONE_HANDED_LETTER_SPACING, oneHanded.chipTextLetterSpacing(fits = false))
        assertEquals(0f, floating.chipTextLetterSpacing(fits = false))
    }

    @Test fun aCutLabelKeepsItsSpaceBeforeTheEllipsis() {
        // Ten px per character, the ellipsis too.
        val w: (String) -> Float = { it.length * 10f }
        assertEquals("Call Anna back", StripGeometry.cutLabel("Call Anna back", 140f, w))
        // One-handed Gboard: "Call Anna ..." keeps the space TextUtils.ellipsize trims.
        assertEquals("Call Anna …", StripGeometry.cutLabel("Call Anna back", 110f, w))
        assertEquals("Call Anna b…", StripGeometry.cutLabel("Call Anna back", 129f, w))
        assertEquals("Call Ann…", StripGeometry.cutLabel("Call Anna back", 95f, w))
        // Never half an emoji.
        assertEquals("ab…", StripGeometry.cutLabel("ab\uD83D\uDE00cd", 40f, w))
        // Only the ellipsis, or nothing at all.
        assertEquals("…", StripGeometry.cutLabel("Call Anna back", 12f, w))
        assertEquals("", StripGeometry.cutLabel("Call Anna back", 5f, w))
    }

    @Test fun dockedChipIsUnchanged() {
        val w = g.chipWidth(1000f)!!
        assertEquals(389, Math.round(w))
        assertEquals(345f, g.chipLeft(w))
        assertEquals(44.7f, g.chipTextSize(44.7f), 0f)
        assertEquals(StripGeometry.CHIP_LETTER_SPACING, g.chipLetterSpacing)
        // The docked label room is unchanged: 389 - 84 - 32 px.
        assertEquals(273f, g.chipTextLimit(734f, fits = false) - g.chipTextX(345f), 0.01f)
        // Its text and baseline are where they were: the text 84 px in, centred on the chip; the ⊞ glyph
        // is on its disc's centre.
        assertEquals(345f + 84f, g.chipTextX(345f), 0f)
        assertEquals(g.chipTextX(345f), g.chipLabelX(345f, fits = false), 0f)
        assertEquals(g.chipTextX(345f), g.chipLabelX(345f, fits = true), 0f)
        assertEquals(StripGeometry.CHIP_LETTER_SPACING, g.chipTextLetterSpacing(fits = false))
        assertEquals(StripGeometry.CHIP_LETTER_SPACING, g.chipTextLetterSpacing(fits = true))
        assertEquals(80.5f - (-41f + 11f) / 2f, g.chipTextBaseline(80.5f, -41f, 11f), 0f)
        assertEquals(g.menuDiscCenterX, g.menuGlyphX, 0f)
        assertEquals(g.menuDiscCenterY(65.5f), g.menuGlyphY(65.5f), 0f)
    }

    // The masked chip ----------------------------------------------------------------------------------------

    @Test fun maskedChipIsGboardsDots() {
        // rest_password: 14 dots for "Call Anna back", 10.3 px across on an 18 px pitch, a 372 px chip at x 354.
        val label = g.maskLabelWidth(14)
        val w = g.chipWidth(label)!!
        near(372f, w, 2f)
        assertTrue(g.chipFits(label))
        val left = g.chipLeft(w)
        assertEquals(354f, left)
        near(18f, g.maskDotPitch, 0.3f)
        near(10.33f, 2f * g.maskDotRadius, 0.2f)
        val textX = g.chipTextX(left)
        // Dot centres 447, 465 … 681, a little below the chip's middle.
        near(447f, g.maskDotCenterX(textX, 0), 0.5f)
        near(681f, g.maskDotCenterX(textX, 13), 0.5f)
        near(1582.4f, g.maskDotCenterY(1581f), 0.3f)
        // All of them fit before the chip's end padding; a narrow chip draws as many as fit.
        val limit = g.chipTextLimit(left + Math.round(w), fits = true)
        assertEquals(14, g.maskDotsThatFit(14, limit - textX))
        assertEquals(3, g.maskDotsThatFit(14, 60f))
        assertEquals(0, g.maskDotsThatFit(14, -5f))
    }

    @Test fun scaledMaskedChipDrawsEveryDotDespiteItsRoundedWidth() {
        // One-handed, 8 dots: the chip's width is 248.47 px, drawn 248 px wide, which leaves 0.47 px
        // less label room than 8 pitches; the rounding must not cost the last dot.
        for (n in 1..ClipChipState.MAX_MASK) {
            val label = oneHanded.maskLabelWidth(n)
            if (!oneHanded.chipFits(label)) {
                assertTrue("8 dots fit", n > 8)
                break
            }
            val w = oneHanded.chipWidth(label)!!
            val left = oneHanded.chipLeft(w)
            val avail = oneHanded.chipTextLimit(left + Math.round(w), fits = true) - oneHanded.chipTextX(left)
            assertEquals("$n dots", n, oneHanded.maskDotsThatFit(n, avail))
        }
        // Still never one more than the room holds.
        assertEquals(3, oneHanded.maskDotsThatFit(14, 3.9f * oneHanded.maskDotPitch))
    }

    // Suggestion slots ---------------------------------------------------------------------------------------

    @Test fun suggestionSlotsAndDividersMatchGboards() {
        // typing_partial / typo_helo: slots 129.5..943.4 px, 260 | 293 | 260 wide; dividers from the
        // slot's left edge, left pixels 390 and 683, 1 dp wide.
        near(129.5f, g.slotEdge(0), 0.5f)
        near(943.4f, g.slotEdge(3), 0.5f)
        near(260f, g.slotEdge(1) - g.slotEdge(0), 1f)
        near(293f, g.slotEdge(2) - g.slotEdge(1), 1f)
        near(260f, g.slotEdge(3) - g.slotEdge(2), 1f)
        assertEquals(390f, g.dividerLeft(1))
        assertEquals(683f, g.dividerLeft(2))
        assertEquals(393f, g.dividerRight(1))
        assertEquals(686f, g.dividerRight(2))
        // The slots' centres, where the words are centred: Gboard's word centres within a pixel.
        near(259.8f, (g.slotEdge(0) + g.slotEdge(1)) / 2f, 1f)
        near(536.5f, (g.slotEdge(1) + g.slotEdge(2)) / 2f, 1f)
        near(813.2f, (g.slotEdge(2) + g.slotEdge(3)) / 2f, 1f)
    }

    @Test fun chipTextMatchesGboardsCapHeight() {
        // Gboard's "Call" is 69 x 34 px; the key face makes it 34 px tall at 44.7 px (14.9 sp at 3x),
        // where r2's 13.6 sp drew 61 x 31.
        assertEquals(14.9f, StripGeometry.CHIP_TEXT_SP)
        near(34f, 31f * StripGeometry.CHIP_TEXT_SP / 13.6f, 0.5f)
        near(69f, 61f * StripGeometry.CHIP_TEXT_SP / 13.6f + 3 * StripGeometry.CHIP_LETTER_SPACING * 44.7f, 2f)
    }

    @Test fun suggestionWordsMatchGboardAndEmojiStay48px() {
        val s = 360f / 411f
        // r2 drew "helo" 85 x 37 px at 18.6 dp where Gboard draws 98 x 43: x1.16.
        near(43f, 37f * StripGeometry.SUGGESTION_TEXT_DP / 18.6f, 0.5f)
        near(98f, 85f * StripGeometry.SUGGESTION_TEXT_DP / 18.6f, 1.5f)
        near(56.8f, StripGeometry.suggestionTextSize(3f, s), 0.1f)
        // Emoji keep the size that drew Gboard's 48 px glyphs: 48/43 of the old 18.6 dp words.
        assertEquals(3f * 18.6f * s * 48f / 43f, StripGeometry.emojiTextSize(3f, s), 0.01f)
        // The floating card scales its words and emoji with its controls, as its chip text (25 px caps for 32).
        val k = 80f / 102f
        val card = StripGeometry(743f, 120f, 3f, s, 51f, 14.3f, controlScale = k, textScale = k)
        assertEquals(StripGeometry.suggestionTextSize(3f, s) * k, StripGeometry.suggestionTextSize(3f, s, card.textScale), 0.01f)
        assertEquals(StripGeometry.emojiTextSize(3f, s) * k, StripGeometry.emojiTextSize(3f, s, card.textScale), 0.01f)
        assertEquals(1f, g.textScale)
    }

    @Test fun stripEmojiSitsOneReferencePixelLower() {
        // r11 emoji_suggest (🍕), emoji_search (😺) and glide_hello_world (🌍): Gboard's emoji inks 1 px
        // below Frog's centred one in both themes; the size stays Gboard's 48 px glyph.
        assertEquals(1f, StripGeometry.EMOJI_DY_DP * 3f, 1e-6f)
        assertEquals(3f * 18.6f * (360f / 411f) * 48f / 43f, StripGeometry.emojiTextSize(3f, 360f / 411f), 0.01f)
    }

    @Test fun hitTestFindsChipAndMacButton() {
        val y = 1579f - stripTop
        val w = g.chipWidth(300f)!!
        val left = g.chipLeft(w)
        val right = left + w
        assertEquals(StripHit.CHIP, g.hit(540f, y, StripMode.CHIP, sides = true, chipLeft = left, chipRight = right))
        assertEquals(StripHit.CHIP, g.hit(540f, y, StripMode.UNDO, sides = true, chipLeft = left, chipRight = right))
        assertEquals(StripHit.MAC, g.hit(1010f, y, StripMode.CHIP, sides = true, chipLeft = left, chipRight = right))
        assertEquals(StripHit.MENU, g.hit(60f, y, StripMode.TOOLBAR, sides = true))
        // Beside the chip is no tap target: the Mac panel opens only from the Mac button.
        assertEquals(StripHit.NONE, g.hit(right + 40f, y, StripMode.CHIP, sides = true, chipLeft = left, chipRight = right))
        // A password field has no side buttons: the whole row is digits.
        assertEquals(StripHit.DIGIT, g.hit(1010f, y, StripMode.NUMBER_ROW, sides = false))
        assertEquals(StripHit.DIGIT, g.hit(30f, y, StripMode.NUMBER_ROW, sides = false))
        assertEquals(StripHit.SUGGESTIONS, g.hit(540f, y, StripMode.SUGGESTIONS, sides = true))
        assertEquals(StripHit.TOOLS, g.hit(540f, y, StripMode.TOOLBAR, sides = true))
        assertEquals(StripHit.NONE, g.hit(540f, y, StripMode.AUTOFILL, sides = true))
        assertEquals(StripHit.NONE, g.hit(540f, 400f, StripMode.CHIP, sides = true, chipLeft = left, chipRight = right))
    }

    // The text a swipe across Delete took (rec_undo_chip r18c, the lead's swp captures) ------------------

    /**
     * A restore line in Frog Strip Sans Word (res/font/strip_word.ttf, hmtx and glyf, unhinted, no kerning)
     * at the docked word size (56.76 px): its [advance] with the trailing space, its ink from [inkLeft] to
     * [inkRight] past the origin and up to [inkTop] above the baseline (12.35 below it, the 'y'); and
     * Gboard's ink, x [gboardLeft]..[gboardRight] at 1080 px. The strip face's ink widths are Gboard's
     * within 2 px, and so are Frog's device-drawn suggestion words (r18c: 'you' 217-300 against 217-299).
     */
    private class RestoreLine(
        val text: String, val advance: Float, val inkLeft: Float, val inkRight: Float, val inkTop: Float,
        val gboardLeft: Float, val gboardRight: Float,
    )

    private val restoreLines = listOf(
        RestoreLine("you ", 102.11f, 0.57f, 85.73f, 30.17f, 487f, 570f),
        RestoreLine("are you ", 194.26f, 2.07f, 177.88f, 30.17f, 442f, 616f),
        RestoreLine("how are you ", 310.36f, 3.83f, 293.98f, 41.12f, 385f, 674f),
        RestoreLine("hello how are you ", 440.05f, 3.83f, 423.68f, 41.12f, 320f, 740f),
    )

    @Test fun restoreLineInksWhereGboardsDoes() {
        val docked = StripGeometry(1080f, 156f, 3f, 360f / 411f, 65.5f, 6f, wholePixelCells = true)
        // The whole advance, the trailing space included, centred between the side buttons: the middle of
        // the suggestion span (129.5-943.4 px).
        assertEquals(536.45f, docked.restoreCenterX, 0.1f)
        for (line in restoreLines) {
            val x = docked.restoreTextX(line.advance)
            assertEquals(line.text, docked.restoreCenterX, x + line.advance / 2f, 1e-3f)
            // Within 2 px of Gboard's ink, as the lead's r19c gate asks of 'you' (3 px of 'how are you').
            near(line.gboardLeft, x + line.inkLeft, 2f)
            near(line.gboardRight, x + line.inkRight, 2f)
        }
        // Centred on the strip's middle instead, every line inked 3.5-4.7 px right of Gboard's.
        val you = restoreLines[0]
        assertTrue(abs(540f - you.advance / 2f + you.inkRight - you.gboardRight) > 4f)
        // One-handed and floating strips centre it the same way, between their own buttons.
        assertEquals((oneHanded.suggestionLeft + oneHanded.suggestionRight) / 2f, oneHanded.restoreCenterX, 1e-3f)
        assertEquals((floating.suggestionLeft + floating.suggestionRight) / 2f, floating.restoreCenterX, 1e-3f)
    }

    @Test fun restoreLineSitsOnTheSuggestionsBaseline() {
        // The strip face's font metrics at the word size (hhea): ascent -54.83, descent 16.23 px.
        val baseline = stripTop + g.wordBaseline(g.rowCenter, -54.83f, 16.23f)
        // Gboard's restore and suggestion words share their ink rows ('you': y 1571-1611 both, r18c):
        // x-height top 1570-1571, ascenders from 1558, the 'y' down to 1611.
        near(1570.5f, baseline - restoreLines[0].inkTop, 1.5f)
        near(1558f, baseline - restoreLines[3].inkTop, 1.5f)
        near(1611f, baseline + 12.35f, 1.5f)
        // The suggestions are drawn on the same baseline: one function for both.
        assertEquals(g.rowCenter - (-54.83f + 16.23f) / 2f, g.wordBaseline(g.rowCenter, -54.83f, 16.23f), 1e-4f)
    }

    @Test fun restoreLineIsOneLineAndCutAtItsEnd() {
        assertEquals("you ", StripGeometry.restoreLine("you "))
        assertEquals("hello how are you ", StripGeometry.restoreLine("hello how are you "))
        // Newlines and runs of spaces are one space; none before the first word.
        assertEquals("dear Anna, see you ", StripGeometry.restoreLine("\n dear Anna,\n\nsee  you\t "))
        // A long text is cut before it is measured, and says so.
        val long = StripGeometry.restoreLine("word ".repeat(100))
        assertTrue(long.endsWith(StripGeometry.ELLIPSIS))
        assertTrue(long.length <= StripGeometry.RESTORE_MAX_CHARS + 1)
        // Never after half a surrogate pair.
        val emoji = StripGeometry.restoreLine("a" + "😀".repeat(StripGeometry.RESTORE_MAX_CHARS))
        assertFalse(Character.isHighSurrogate(emoji[emoji.length - 2]))
        // Wider than the room between the buttons (814 px docked): cut at its end with an ellipsis.
        val docked = StripGeometry(1080f, 156f, 3f, 360f / 411f, 65.5f, 6f, wholePixelCells = true)
        near(813.9f, docked.restoreRoom, 0.5f)
        val perChar = 28f
        val shown = StripGeometry.cutLabel(StripGeometry.restoreLine("hello how are you doing today, my old friend from school "), docked.restoreRoom) { it.length * perChar }
        assertTrue(shown, shown.startsWith("hello how are you doing to"))
        assertTrue(shown.endsWith(StripGeometry.ELLIPSIS))
        assertTrue(shown.length * perChar <= docked.restoreRoom)
    }

    @Test fun aTapAnywhereBetweenTheButtonsRestores() {
        val y = 1579f - stripTop
        for (x in listOf(130f, 300f, 540f, 800f, 930f)) assertEquals("$x", StripHit.CHIP, g.hit(x, y, StripMode.RESTORE, sides = true))
        // The side buttons keep their own taps.
        assertEquals(StripHit.MENU, g.hit(60f, y, StripMode.RESTORE, sides = true))
        assertEquals(StripHit.MAC, g.hit(1010f, y, StripMode.RESTORE, sides = true))
        assertEquals(StripHit.NONE, g.hit(540f, 400f, StripMode.RESTORE, sides = true))
    }

    @Test fun noChipWhenTheStripIsTooNarrow() {
        val narrow = StripGeometry(400f, 156f, 3f, 360f / 411f, 65.5f, 6f)
        assertNull(narrow.chipWidth(10f))
    }


    @Test fun panelHeaderGlyphsAndTitleSitOneReferencePixelOff() {
        // r10 clipboard / panel_textedit / menu: Gboard's back arrow 1 px right of Frog's, its title
        // 1 px right; the circles were right and stay. The switch glyph stays centred (r12).
        assertEquals(68.49f, g.leftAnchorX, 0.01f)
        assertEquals(1f, g.headerBackGlyphX - g.leftAnchorX, 1e-4f)
        assertEquals(87f + 1f, g.headerTitleX - g.leftAnchorX, 1e-4f)
        assertEquals(0f, g.headerToggleGlyphY(65.5f) - 65.5f, 1e-4f)
        assertEquals(g.rightAnchorX - 150f, g.clipToggleX, 1e-4f)
    }

    @Test fun clipboardSwitchAndPointer() {
        // Gboard's switch circle is centred at x 861; the pointer's tip is at y 1647..1649.
        near(861f, g.clipToggleX, 1f)
        near(1648f, stripTop + g.clipPointerTipY, 2f)
        near(69f, g.leftAnchorX, 1f)
        near(1010.5f, g.rightAnchorX, 1f)
    }

    @Test fun menuDiscMatchesGboards() {
        // Gboard's ⊞ disc: 102 px at x 18-120, y 1530-1632 (centre 69, 1581), in every bar state.
        assertEquals(51f, g.menuDiscRadius, 0.01f)
        // On Gboard's whole-pixel centre, and the glyph with it.
        assertEquals(69f, g.menuDiscCenterX, 1e-4f)
        assertEquals(1581f, stripTop + g.menuDiscCenterY(g.rowCenter), 1e-4f)
        // One-handed it follows the bar's control scale: Gboard's 95-96 px disc centred 64.5 px in.
        val s = OneHandedGeometry.STRIP_CONTROL_SCALE
        val oh = StripGeometry(948f, 143f, 3f, 330f / 411f, 60f, 6f, controlScale = s)
        near(48f, oh.menuDiscRadius, 0.5f)
        assertEquals(51f * s, oh.menuDiscRadius, 0.01f)
        near(64.5f, oh.menuDiscCenterX, 0.5f)
    }

    // Round buttons' discs ----------------------------------------------------------------------------------

    @Test fun dockedMenuGlyphIsCentredOnItsDisc() {
        // r11-r14c rest_text (both themes): Gboard's ⊞ inks x 45-93, y 1557-1605, centred on its disc's
        // whole-pixel centre (69, 1581); Frog's sat on the anchor and row centre, (68.5, 1580.5).
        assertEquals(69f, g.menuGlyphX, 1e-4f)
        assertEquals(1581f, stripTop + g.menuGlyphY(g.rowCenter), 1e-4f)
        assertEquals(g.menuDiscCenterX, g.menuGlyphX, 0f)
        assertEquals(g.menuDiscCenterY(g.rowCenter), g.menuGlyphY(g.rowCenter), 0f)
        // Floating keeps the nudged anchor for disc and glyph; one-handed is still the anchor and row centre.
        assertEquals(floating.leftAnchorX + 0.75f, floating.menuGlyphX, 1e-4f)
        assertEquals(51.75f, floating.menuGlyphY(51f), 1e-4f)
        assertEquals(oneHanded.leftAnchorX, oneHanded.menuGlyphX, 0f)
        assertEquals(51f, oneHanded.menuGlyphY(51f), 0f)
    }

    @Test fun dockedDiscsSitOnGboardsWholePixels() {
        // r11/r12 rest_text, clip_strip, typing_partial, clipboard (both themes): Gboard's discs at
        // x 18-120 and 960-1062, y 1530-1632, no partial edge pixel; Frog's anchors put them half a
        // pixel left and up (17.5-119.5, 959.5-1061.5, 1529.5-1631.5).
        assertEquals(69f, g.leftDiscX, 1e-4f)
        assertEquals(1080f - 69f, g.rightDiscX, 1e-4f)
        assertEquals(65.5f + 0.5f, g.discY(65.5f), 1e-4f)
        val r = g.menuDiscRadius
        assertEquals(18f, g.leftDiscX - r, 1e-3f)
        assertEquals(120f, g.leftDiscX + r, 1e-3f)
        assertEquals(960f, g.rightDiscX - r, 1e-3f)
        assertEquals(1062f, g.rightDiscX + r, 1e-3f)
        assertEquals(1530f, stripTop + g.discY(g.rowCenter) - r, 1e-3f)
        assertEquals(1632f, stripTop + g.discY(g.rowCenter) + r, 1e-3f)
        // The clipboard's switch circle: Gboard's x 810-912.
        assertEquals(861f, g.clipToggleDiscX, 1e-3f)
        // The glyphs keep their anchors.
        assertEquals(68.49f, g.leftAnchorX, 0.01f)
        assertEquals(1010.49f, g.rightAnchorX, 0.01f)
        assertEquals(g.rightAnchorX - 150f, g.clipToggleX, 1e-4f)
    }

    @Test fun oneHandedAndFloatingDiscsKeepTheAnchors() {
        // Gboard's own one-handed and floating disc edges fall on fractions, so nothing moves there.
        for (s in listOf(oneHanded, floating)) {
            assertEquals(s.leftAnchorX, s.leftDiscX, 0f)
            assertEquals(s.rightAnchorX, s.rightDiscX, 0f)
            assertEquals(51f, s.discY(51f), 0f)
            assertEquals(s.clipToggleX, s.clipToggleDiscX, 0f)
        }
        assertEquals(oneHanded.leftAnchorX, oneHanded.menuDiscCenterX, 0f)
        assertEquals(floating.leftAnchorX + 0.75f, floating.menuDiscCenterX, 1e-4f)
    }

    @Test fun dockedDiscsSnapToThePixelGridAtOtherDensities() {
        // 2.625 px per dp (420 dpi): 23 dp is 60.375 px and the 17 dp radius 44.625 px, so no centre puts
        // both edges on whole pixels; the left and top edges still land on one, under half a pixel off.
        val d = 2.625f
        for (rowCenter in listOf(57f, 57.3f, 57.5f)) {
            val s = StripGeometry(945f, 136.5f, d, 360f / 411f, rowCenter, 5.25f)
            val r = s.menuDiscRadius
            assertEquals(44.625f, r, 1e-4f)
            for (edge in listOf(s.leftDiscX - r, s.rightDiscX - r, s.discY(rowCenter) - r, s.clipToggleDiscX - r)) {
                assertEquals("edge $edge", Math.round(edge).toFloat(), edge, 1e-3f)
            }
            assertTrue(abs(s.leftDiscX - 23f * d) <= 0.5f)
            assertTrue(abs(s.rightDiscX - (945f - 23f * d)) <= 0.5f)
            assertTrue(abs(s.discY(rowCenter) - (rowCenter + d / 6f)) <= 0.5f)
            // The docked ⊞ glyph stays on its disc's snapped centre at every density.
            assertEquals(s.menuDiscCenterX, s.menuGlyphX, 0f)
            assertEquals(s.menuDiscCenterY(rowCenter), s.menuGlyphY(rowCenter), 0f)
        }
        // 2x with a whole radius (34 px): a row centre already on a whole pixel keeps its disc crisp,
        // where the bare 1/6 dp drop would have put both edges a third of a pixel off.
        val two = StripGeometry(720f, 104f, 2f, 360f / 411f, 44f, 4f)
        val r2 = two.menuDiscRadius
        assertEquals(34f, r2, 1e-4f)
        for (edge in listOf(two.leftDiscX - r2, two.leftDiscX + r2, two.rightDiscX - r2, two.rightDiscX + r2,
            two.discY(44f) - r2, two.discY(44f) + r2)) {
            assertEquals("edge $edge", Math.round(edge).toFloat(), edge, 1e-3f)
        }
        assertEquals(44f, two.discY(44f), 1e-4f)
        assertEquals(46f, two.leftDiscX, 1e-4f)
        assertEquals(674f, two.rightDiscX, 1e-4f)
    }

    // Panel titles ------------------------------------------------------------------------------------------

    @Test fun textEditingTitleIsDrawnInRunsOnlyInTheBundledFace() {
        assertTrue(StripGeometry.splitsTitle("Text editing", bundledFace = true))
        assertFalse(StripGeometry.splitsTitle("Text editing", bundledFace = false))
        assertFalse(StripGeometry.splitsTitle("Clipboard", bundledFace = true))
        assertFalse(StripGeometry.splitsTitle("Search emoji", bundledFace = true))
        // "T", "ext " and "editing": "ext " 3 px right at 3x, the rest where the one run puts them.
        val starts = StripGeometry.TEXT_EDIT_TITLE_RUN_STARTS
        assertEquals(listOf("T", "ext ", "editing"), starts.indices.map {
            StripGeometry.TEXT_EDIT_TITLE.substring(starts[it], if (it + 1 < starts.size) starts[it + 1] else StripGeometry.TEXT_EDIT_TITLE.length)
        })
        assertEquals(0f, g.titleRunDx(0), 1e-4f)
        assertEquals(3f, g.titleRunDx(1), 1e-4f)
        assertEquals(0f, g.titleRunDx(2), 1e-4f)
    }
}
