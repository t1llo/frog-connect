package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Label fitting against Gboard's measured ink boxes (reference pixels at 1080 px, 3 px = 1 dp): the
 * fit maths, checked by laying glyph boxes out the way Android applies letter spacing.
 */
class LabelMetricsTest {

    /** A glyph's ink and advance at the reference size, relative to its origin (y down). */
    private class Glyph(val left: Float, val top: Float, val right: Float, val bottom: Float, val advance: Float)

    /** Ink box of [glyphs] drawn centred at x = 0 (Paint.Align.CENTER) on baseline y = 0, scaled by [k]. */
    private fun inkBox(glyphs: List<Glyph>, k: Float, spacingPx: Float, originX: Float, baseline: Float): FloatArray {
        // Android: every glyph's advance grows by the spacing, half of it before the glyph.
        val total = glyphs.sumOf { (it.advance * k + spacingPx).toDouble() }.toFloat()
        var x = originX - total / 2f
        var l = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (g in glyphs) {
            val gx = x + spacingPx / 2f
            l = minOf(l, gx + g.left * k)
            r = maxOf(r, gx + g.right * k)
            t = minOf(t, baseline + g.top * k)
            b = maxOf(b, baseline + g.bottom * k)
            x += g.advance * k + spacingPx
        }
        return floatArrayOf(l, t, r, b)
    }

    /** "=\<" at 1000 px, roughly as a medium sans draws it: the backslash reaches below the baseline. */
    private val moreSymbols = listOf(
        Glyph(60f, -470f, 520f, -150f, 580f),
        Glyph(20f, -740f, 380f, 90f, 400f),
        Glyph(70f, -560f, 520f, -40f, 590f),
    )

    private fun boundsOf(glyphs: List<Glyph>): FloatArray = inkBox(glyphs, 1f, 0f, 0f, 0f).let { box ->
        // Bounds relative to the label's own origin (its left edge), as Paint.getTextBounds reports them.
        val advance = glyphs.sumOf { it.advance.toDouble() }.toFloat()
        floatArrayOf(box[0] + advance / 2f, box[1], box[2] + advance / 2f, box[3], advance)
    }

    @Test
    fun fitReachesTheTargetBoxCentredOnTheKey() {
        val b = boundsOf(moreSymbols)
        val fit = LabelFitter.fit(b[0], b[1], b[2], b[3], b[4], 1000f, glyphs = 3, targetWidth = 73f, targetHeight = 37f)
        val k = fit.textSize / 1000f
        val cx = 85.5f
        val cy = 2033.5f
        val box = inkBox(moreSymbols, k, fit.letterSpacing * fit.textSize, cx + fit.dx, cy + fit.baselineDy)
        assertEquals("width", 73f, box[2] - box[0], 1e-3f)
        assertEquals("height", 37f, box[3] - box[1], 1e-3f)
        assertEquals("ink centred horizontally", cx, (box[0] + box[2]) / 2f, 1e-3f)
        assertEquals("ink centred vertically", cy, (box[1] + box[3]) / 2f, 1e-3f)
    }

    @Test
    fun narrowerTargetTightensTheSpacing() {
        // ?123 is 90 px wide on the bottom row and 96 px on symbols page 2, at about the same height.
        val glyphs = listOf(
            Glyph(40f, -740f, 470f, 10f, 520f), Glyph(60f, -720f, 330f, 0f, 520f),
            Glyph(40f, -730f, 470f, 0f, 520f), Glyph(35f, -730f, 480f, 10f, 520f),
        )
        val b = boundsOf(glyphs)
        val bottom = KeyLabels.SYMBOLS_KEY
        val row3 = KeyLabels.SYMBOLS_KEY_ROW3
        val tight = LabelFitter.fit(b[0], b[1], b[2], b[3], b[4], 1000f, 4, bottom.width, bottom.height)
        val wide = LabelFitter.fit(b[0], b[1], b[2], b[3], b[4], 1000f, 4, row3.width - row3.stroke, row3.height - row3.stroke)
        assertEquals(bottom.width, inkWidth(glyphs, tight), 1e-3f)
        assertEquals(row3.width - row3.stroke, inkWidth(glyphs, wide), 1e-3f)
        assert(wide.letterSpacing > tight.letterSpacing)
    }

    private fun inkWidth(glyphs: List<Glyph>, fit: LabelFit): Float {
        val box = inkBox(glyphs, fit.textSize / 1000f, fit.letterSpacing * fit.textSize, 0f, 0f)
        return box[2] - box[0]
    }

    /**
     * R12-06: the lower-case "i"'s dot a pixel lower, docked with the bundled face; its stem, every
     * other letter and every corner hint (the "8" on the same key included) stay where r11 put them.
     */
    @Test
    fun theIDotDropsAPixelAndTheHintsStay() {
        assertEquals(1f, KeyLabels.tittleDy("i", KeyArea.DOCKED, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.tittleDy("i", KeyArea.DOCKED, fittedFace = false), 0f)
        assertEquals(0f, KeyLabels.tittleDy("i", KeyArea.FLOATING, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.tittleDy("i", KeyArea.ONE_HANDED, fittedFace = true), 0f)
        for (label in listOf("I", "j", "J", "l", "!", "ï")) assertEquals(label, 0f, KeyLabels.tittleDy(label, KeyArea.DOCKED, true), 0f)
        // Cut between the dot (ending 1705.7 once moved) and the stem (from 1714): 4 px above the x-height.
        assertEquals(4f, KeyLabels.TITTLE_CUT, 0f)
        for (hint in (0..9).map { it.toString() }) {
            assertEquals(hint, 0f, KeyLabels.hintAreaDy(hint, KeyArea.DOCKED, fittedFace = true), 0f)
            assertEquals(hint, 0f, KeyLabels.hintAreaDx(hint, KeyArea.DOCKED, fittedFace = true), 0f)
        }
        assertEquals(0f, KeyLabels.hintDx("8"), 0f)
        assertEquals(0.95f, KeyLabels.hintScaleX("8", fittedFace = true), 0f)
        assertEquals(0.3f, KeyLabels.hintStroke("8", fittedFace = true), 0f)
    }

    @Test
    fun singleGlyphNeedsNoSpacing() {
        val fit = LabelFitter.fit(10f, -700f, 410f, 0f, 420f, 1000f, glyphs = 1, targetWidth = 30f, targetHeight = 35f)
        assertEquals(0f, fit.letterSpacing, 0f)
        assertEquals(50f, fit.textSize, 1e-3f)
        assertEquals(17.5f, fit.baselineDy, 1e-3f)
    }

    @Test
    fun blankLabelKeepsItsSize() {
        val fit = LabelFitter.fit(0f, 0f, 0f, 0f, 0f, 46f, glyphs = 1, targetWidth = 30f, targetHeight = 35f)
        assertEquals(46f, fit.textSize, 0f)
        assertEquals(0f, fit.letterSpacing, 0f)
    }

    @Test
    fun modifierBoxesAreGboards() {
        val more = KeyLabels.modifierBox(KeyType.TO_MORE_SYMBOLS, "=\\<", bottomRow = false)
        assertNotNull(more)
        assertEquals(73f, more!!.width, 0f)
        assertEquals(37f, more.height, 0f)
        // Gboard 15.1's bottom-row ?123 is 90 x 34 px in both themes on its own mode key (#151B2C on
        // #C0C6DC); themes that draw it on their function key keep the older 86 x 33. Symbols page 2's is
        // 96 px (asked 1 px wider: hinted at key size it draws up to 1 px narrower).
        val own = KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true)!!
        assertEquals(90.5f, own.width, 0f)
        assertEquals(34f, own.height, 0f)
        assertSame(own, KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true, ownModeKey = true))
        val onFunction = KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true, ownModeKey = false)!!
        assertEquals(86f, onFunction.width, 0f)
        assertEquals(33f, onFunction.height, 0f)
        assertEquals(97f, KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = false)!!.width, 0f)
        assertEquals(97f, KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = false, ownModeKey = false)!!.width, 0f)
        // ABC is 88 x 34 in both themes: asked half a pixel taller, its outline adding to the face.
        val abc = KeyLabels.modifierBox(KeyType.TO_LETTERS, "ABC", bottomRow = true)!!
        assertEquals(34.5f, abc.height, 0f)
        assertSame(abc, KeyLabels.modifierBox(KeyType.TO_LETTERS, "ABC", bottomRow = true, ownModeKey = false))
        // Labels Gboard has no measurement for keep the plain modifier size.
        assertNull(KeyLabels.modifierBox(KeyType.TO_LETTERS, "123", bottomRow = true))
        assertNull(KeyLabels.modifierBox(KeyType.TO_MORE_SYMBOLS, "*#", bottomRow = true))
    }

    @Test
    fun onlyAModeKeyOfItsOwnTakesGboards15QuestionLabel() {
        fun own(style: KeyboardThemeStyle, dark: Boolean): Boolean {
            val p = KeyboardPalettes.fixedPalette(style, dark)
            return KeyLabels.ownModeKey(p.modeKey, p.specialKey)
        }
        // Gboard 15.1 draws ?123 90 x 34 in both of Clean's themes (and Dynamic Color reads the same roles).
        assertTrue(own(KeyboardThemeStyle.CLEAN, dark = true))
        assertTrue(own(KeyboardThemeStyle.CLEAN, dark = false))
        // Every other theme, light or dark, draws ?123 on its function key and keeps its measured box.
        val others = KeyboardThemeStyle.entries.filter { it != KeyboardThemeStyle.CLEAN && it != KeyboardThemeStyle.DYNAMIC && !it.isMine }
        for (style in others) {
            for (dark in listOfNotNull(style.fixedDark).ifEmpty { listOf(false, true) }) {
                assertFalse("${style.id} dark=$dark", own(style, dark))
            }
        }
        val mine = KeyboardPalettes.customPalette(MyTheme(0xFFF1F3F4.toInt(), 0xFFFFFFFF.toInt(), 0xFF1A73E8.toInt()))
        assertFalse(KeyLabels.ownModeKey(mine.modeKey, mine.specialKey))
    }

    /**
     * C141c: Gboard 15.1 draws the docked bottom-row ?123 at 86 x 33 px (0.913x the ink) on the first
     * input view its process builds, in light and dark, and at 15.1's 90 x 34 on every later one.
     */
    @Test
    fun firstInputViewDrawsTheOlderQuestionLabelInBothThemes() {
        fun box(first: Boolean, ownModeKey: Boolean = true, area: KeyArea = KeyArea.DOCKED, bottomRow: Boolean = true) =
            KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = bottomRow, ownModeKey = ownModeKey, area = area, fresh = first)
        for (dark in listOf(false, true)) {
            // The same box in both themes (neither has a light-theme stroke of its own).
            assertSame(KeyLabels.SYMBOLS_KEY_FRESH, box(first = true)?.forTheme(dark))
            assertSame(KeyLabels.SYMBOLS_KEY, box(first = false)?.forTheme(dark))
        }
        // Floating, one-handed, function-key themes and symbols page 2's third row keep their boxes either way.
        for (first in listOf(false, true)) {
            assertSame(KeyLabels.FLOATING_SYMBOLS_KEY, box(first, area = KeyArea.FLOATING))
            assertSame(KeyLabels.ONE_HANDED_SYMBOLS_KEY, box(first, area = KeyArea.ONE_HANDED))
            assertSame(KeyLabels.FLOATING_SYMBOLS_KEY_ON_FUNCTION, box(first, ownModeKey = false, area = KeyArea.FLOATING))
            assertSame(KeyLabels.ONE_HANDED_SYMBOLS_KEY_ON_FUNCTION, box(first, ownModeKey = false, area = KeyArea.ONE_HANDED))
            assertSame(KeyLabels.SYMBOLS_KEY_ON_FUNCTION, box(first, ownModeKey = false))
            assertSame(KeyLabels.SYMBOLS_KEY_ROW3, box(first, bottomRow = false))
        }
        // ABC and =\< do not change with the state.
        assertSame(KeyLabels.LETTERS_KEY, KeyLabels.modifierBox(KeyType.TO_LETTERS, "ABC", bottomRow = true, fresh = true))
        assertSame(KeyLabels.MORE_SYMBOLS_KEY, KeyLabels.modifierBox(KeyType.TO_MORE_SYMBOLS, "=\\<", bottomRow = false, fresh = true))
        // Narrower and shorter than 15.1's, centred within half a pixel of it and of the key.
        val fresh = KeyLabels.SYMBOLS_KEY_FRESH
        val normal = KeyLabels.SYMBOLS_KEY
        assertTrue(fresh.width < normal.width)
        assertTrue(fresh.height < normal.height)
        assertEquals(normal.dx, fresh.dx, 0.5f)
        assertEquals(0f, fresh.dx, 0.5f)
        assertEquals(normal.dy, fresh.dy, 0.5f)
        // Drawn as a whole label: Gboard's fresh "1" and "3" do not sit a pixel left like 15.1's.
        assertFalse(KeyLabels.symbolsKeyPens(ownModeKey = true, area = KeyArea.DOCKED, fresh = true))
        assertTrue(KeyLabels.symbolsKeyPens(ownModeKey = true, area = KeyArea.DOCKED, fresh = false))
    }

    @Test
    fun floatingAndOneHandedPageKeysHaveGboardsSizes() {
        // Gboard's ?123 is 64 x 25 px on the floating card and 78 x 30 one-handed, in both themes: neither
        // is the docked 90 x 34 at the letters' scale (0.7 floating gave 62 x 24, 0.92 one-handed 83 x 31).
        val floating = KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true, area = KeyArea.FLOATING)!!
        val oneHanded = KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true, area = KeyArea.ONE_HANDED)!!
        assertSame(KeyLabels.FLOATING_SYMBOLS_KEY, floating)
        assertSame(KeyLabels.ONE_HANDED_SYMBOLS_KEY, oneHanded)
        // In each area's own reference pixels: larger than the docked box floating, smaller one-handed.
        assertTrue(floating.width * FloatingGeometry.LABEL_SCALE in 63f..65f)
        assertTrue(oneHanded.width * OneHandedGeometry.LAYOUT_WIDTH_FRACTION in 77f..79f)
        // ABC follows ?123 there; symbols page 2's third-row ?123 keeps its docked box.
        assertSame(KeyLabels.FLOATING_LETTERS_KEY, KeyLabels.modifierBox(KeyType.TO_LETTERS, "ABC", bottomRow = true, area = KeyArea.FLOATING))
        assertSame(KeyLabels.ONE_HANDED_LETTERS_KEY, KeyLabels.modifierBox(KeyType.TO_LETTERS, "ABC", bottomRow = true, area = KeyArea.ONE_HANDED))
        assertSame(KeyLabels.SYMBOLS_KEY_ROW3, KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = false, area = KeyArea.FLOATING))
        // ?123 on a function key shrinks there too, in its docked proportion to Clean's (floating 61 x 24).
        val floatingFn = KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true, ownModeKey = false, area = KeyArea.FLOATING)!!
        val oneHandedFn = KeyLabels.modifierBox(KeyType.TO_SYMBOLS, "?123", bottomRow = true, ownModeKey = false, area = KeyArea.ONE_HANDED)!!
        assertSame(KeyLabels.FLOATING_SYMBOLS_KEY_ON_FUNCTION, floatingFn)
        assertSame(KeyLabels.ONE_HANDED_SYMBOLS_KEY_ON_FUNCTION, oneHandedFn)
        assertEquals(86f / 90.5f, floatingFn.width / floating.width, 1e-5f)
        assertEquals(33f / 34f, oneHandedFn.height / oneHanded.height, 1e-5f)
        assertEquals(floating.dy, floatingFn.dy, 0f)
    }

    @Test
    fun functionGlyphsShrinkMoreThanLettersOffTheDockedKeyboard() {
        // Docked, Shift, Delete, emoji and Enter keep the letters' unit.
        assertEquals(1f, KeyLabels.functionGlyphScale(KeyArea.DOCKED), 0f)
        // Floating, Gboard draws them at 0.60 of docked (Shift 41 x 39 px of 68 x 65) and its letters at 0.70.
        val floating = KeyLabels.functionGlyphScale(KeyArea.FLOATING) * FloatingGeometry.LABEL_SCALE
        assertEquals(0.6f, floating, 1e-4f)
        assertEquals(41f, 68f * floating, 1f)
        assertEquals(39f, 65f * floating, 1f)
        // One-handed at 0.87 (Shift 60 x 56, Delete 66 x 52), its letters at 330/360.
        val oneHanded = KeyLabels.functionGlyphScale(KeyArea.ONE_HANDED) * OneHandedGeometry.LAYOUT_WIDTH_FRACTION
        assertEquals(0.87f, oneHanded, 1e-4f)
        assertEquals(66f, 76f * oneHanded, 1f)
        assertEquals(52f, 60f * oneHanded, 1f)
        assertTrue(KeyLabels.functionGlyphScale(KeyArea.FLOATING) < 1f && KeyLabels.functionGlyphScale(KeyArea.ONE_HANDED) < 1f)
    }

    @Test
    fun moreSymbolsLabelIsAsLargeAsGboards() {
        // keys_look 8: '=\<' within 10% of Gboard's 73 x 37 px (it was 62 x 33 at the plain modifier size).
        val box = KeyLabels.MORE_SYMBOLS_KEY
        val plain = KeyLabels.SYMBOLS_KEY
        assert(box.height / plain.height > 1.08f)
        // Its '=' and '<' sit 2 px higher and 1 px further right than a centred box (the '\' tops
        // out level with them): best unaligned IoU at this offset, 0.61 -> 0.77 on r04.
        assertEquals(1f, box.dx, 0f)
        assertEquals(-2f, box.dy, 0f)
    }

    @Test
    fun strokedBoxIsReachedWithItsOutline() {
        // An outline [stroke] wide adds half of it on every side, so the fill aims at the box less one
        // stroke; the offsets move the ink centre and everything scales with the view's unit.
        val unit = 2.5f
        val box = LabelBox(96f, 34f, stroke = 0.75f, dx = -0.5f, dy = -0.5f)
        val glyphs = listOf(
            Glyph(40f, -740f, 470f, 10f, 520f), Glyph(60f, -720f, 330f, 0f, 520f),
            Glyph(40f, -730f, 470f, 0f, 520f), Glyph(35f, -730f, 480f, 10f, 520f),
        )
        val b = boundsOf(glyphs)
        val fit = LabelFitter.fit(b[0], b[1], b[2], b[3], b[4], 1000f, 4, box, unit)
        assertEquals(0.75f * unit, fit.stroke, 1e-4f)
        val ink = inkBox(glyphs, fit.textSize / 1000f, fit.letterSpacing * fit.textSize, fit.dx, fit.baselineDy)
        assertEquals("width with the outline", 96f * unit, ink[2] - ink[0] + fit.stroke, 1e-3f)
        assertEquals("height with the outline", 34f * unit, ink[3] - ink[1] + fit.stroke, 1e-3f)
        assertEquals("x offset", -0.5f * unit, (ink[0] + ink[2]) / 2f, 1e-3f)
        assertEquals("y offset", -0.5f * unit, (ink[1] + ink[3]) / 2f, 1e-3f)
    }

    @Test
    fun fittedLabelsMatchGboardsBoxes() {
        // Gboard's ink boxes (px at 1080 px): 12 / 34 lines and the phone pad's "* #".
        assertEquals(50f, KeyLabels.NUM_KEY_TOP.width, 0f)
        assertEquals(29f, KeyLabels.NUM_KEY_TOP.height, 0f)
        assertEquals(51f, KeyLabels.NUM_KEY_BOTTOM.width, 0f)
        assertEquals(30f, KeyLabels.NUM_KEY_BOTTOM.height, 0f)
        // The lines' centres are 39.5 px apart, the pair centred on the key.
        assertEquals(39.5f, KeyLabels.NUM_KEY_BOTTOM.dy - KeyLabels.NUM_KEY_TOP.dy, 0f)
        // "* #" is asked 77 x 42 px for Gboard's 75 x 41: its hinted glyphs draw 76 x 40-42.
        assertEquals(77f, KeyLabels.PAD_SYMBOLS_KEY.width, 0f)
        assertEquals(42f, KeyLabels.PAD_SYMBOLS_KEY.height, 0f)
    }

    @Test
    fun spacingIsCorrectedAtTheDrawnSize() {
        // "=\<" at its fitted size measured 2 px narrower than the scaled 1000 px bounds predict
        // (Robolectric's native renderer, as on the device): the spacing makes up the 2 px over 2 gaps.
        val box = KeyLabels.MORE_SYMBOLS_KEY
        val fit = LabelFit(textSize = 51.46f, letterSpacing = -0.02f, dx = 1f, baselineDy = 18f)
        val target = box.width + LabelFitter.EDGE_FRINGE
        val fixed = LabelFitter.respace(fit, measuredWidth = target - 2f, box = box, unit = 1f, glyphs = 3)
        assertEquals(-0.02f + 2f / 2f / 51.46f, fixed.letterSpacing, 1e-6f)
        // Only the spacing changes.
        assertEquals(fit.textSize, fixed.textSize, 0f)
        assertEquals(fit.dx, fixed.dx, 0f)
        assertEquals(fit.baselineDy, fixed.baselineDy, 0f)
        // Measured at the box (plus its fringe) already: nothing to correct.
        assertEquals(fit.letterSpacing, LabelFitter.respace(fit, target, box, 1f, 3).letterSpacing, 1e-7f)
    }

    @Test
    fun respacingScalesWithTheUnitAndLeavesRoomForTheOutline() {
        val box = LabelBox(51f, 30f, stroke = 1f)
        val unit = 2f
        val fit = LabelFit(textSize = 100f, letterSpacing = 0.05f, dx = 0f, baselineDy = 0f, stroke = box.stroke * unit)
        // The fill aims at the box less one outline width (the outline adds half of it each side).
        val target = box.width * unit - fit.stroke + LabelFitter.EDGE_FRINGE
        val fixed = LabelFitter.respace(fit, measuredWidth = target + 4f, box = box, unit = unit, glyphs = 2)
        assertEquals(0.05f - 4f / 100f, fixed.letterSpacing, 1e-6f)
        assertEquals(fit.stroke, fixed.stroke, 0f)
    }

    @Test
    fun singleGlyphOrUnmeasuredLabelsAreNotRespaced() {
        val fit = LabelFit(40f, 0.01f, 0f, 0f)
        val box = LabelBox(30f, 30f)
        assertEquals(0.01f, LabelFitter.respace(fit, 20f, box, 1f, glyphs = 1).letterSpacing, 0f)
        assertEquals(0.01f, LabelFitter.respace(fit, 0f, box, 1f, glyphs = 3).letterSpacing, 0f)
        assertEquals(0.01f, LabelFitter.respace(LabelFit(0f, 0.01f, 0f, 0f), 20f, box, 1f, glyphs = 3).letterSpacing, 0f)
    }

    @Test
    fun textStandInGlyphsAreHeavierOnDark() {
        // Gboard draws , ✓ π ∆ _ and the pads' comma and dash as text, which renders heavier light on dark than a path does.
        val standIns = listOf(
            KeyGlyphs.Glyph.COMMA, KeyGlyphs.Glyph.CHECK, KeyGlyphs.Glyph.PI, KeyGlyphs.Glyph.DELTA,
            KeyGlyphs.Glyph.PAD_COMMA, KeyGlyphs.Glyph.PAD_DASH, KeyGlyphs.Glyph.PERIOD,
        )
        for (g in standIns) {
            val light = KeyLabels.textGlyphWeight(g, dark = false)
            val dark = KeyLabels.textGlyphWeight(g, dark = true)
            assert(dark > light) { "$g: dark $dark, light $light" }
            // Under a pixel: the glyph's box grows by at most half a pixel each side.
            assert(dark < 1f) { "$g: $dark" }
        }
        // Icons Gboard draws as vectors too keep their weight in both themes.
        for (g in listOf(KeyGlyphs.Glyph.DELETE, KeyGlyphs.Glyph.SHIFT, KeyGlyphs.Glyph.ENTER)) {
            assertEquals(0f, KeyLabels.textGlyphWeight(g, dark = true), 0f)
            assertEquals(0f, KeyLabels.textGlyphWeight(g, dark = false), 0f)
        }
    }

    @Test
    fun cornerHintOneSitsFurthestIn() {
        // Gboard's "1" ends 2.75 px short of the other hints' flush-right ink, "5" and "7" a little;
        // "3", "4" and "6" reach a pixel past it (r06 rest_text, every hint's box within a pixel).
        assertEquals(-2.75f, KeyLabels.hintDx("1"), 0f)
        for (h in listOf("2", "3", "4", "5", "6", "7", "8", "9", "0", "é")) {
            val dx = KeyLabels.hintDx(h)
            assert(dx > KeyLabels.hintDx("1") && dx <= 1f) { "$h: $dx" }
        }
        for (h in listOf("3", "6")) assertEquals(h, 1f, KeyLabels.hintDx(h), 0f)
        assertEquals(0f, KeyLabels.hintDx("0"), 0f)
        // r08 rest_text: the narrowed "4" drawn a pixel past the others sat a pixel right of Gboard's
        // (its box 404..419 against 403..418, IoU 0.76 / 0.77); a quarter pixel past puts it on
        // Gboard's box in both themes (IoU 0.86 / 0.86), its ink unchanged (1.005 / 1.001).
        assertEquals(0.25f, KeyLabels.hintDx("4"), 0f)
        assertEquals(0.17f, KeyLabels.hintStroke("4", fittedFace = true), 0f)
    }

    @Test
    fun vectorHintDigitsAreHeavierInTheDarkTheme() {
        // Gboard's light-on-dark hints carry about 1.05x the ink of its light-theme ones (r08 rest_text).
        for (g in listOf(KeyGlyphs.Glyph.HINT_DIGIT_2, KeyGlyphs.Glyph.HINT_DIGIT_6, KeyGlyphs.Glyph.HINT_DIGIT_7, KeyGlyphs.Glyph.HINT_DIGIT_9)) {
            assert(KeyLabels.hintDigitWeight(g, dark = true) in 0.15f..0.3f) { g.name }
            assertEquals(g.name, 0f, KeyLabels.hintDigitWeight(g, dark = false), 0f)
        }
        assertEquals(0f, KeyLabels.hintDigitWeight(KeyGlyphs.Glyph.DIGIT_6, dark = true), 0f)
    }

    @Test
    fun cornerHintsTakeGboardsTabularWidths() {
        // r06 rest_text: the bundled face's 1, 4, 7 and 8 were a pixel or two wider than Gboard's
        // (its 4 17 px against 16, its 7 16 against 14); narrowed, the outline restores their ink.
        assertEquals(0.93f, KeyLabels.hintScaleX("4", fittedFace = true), 0f)
        assertEquals(0.9f, KeyLabels.hintScaleX("7", fittedFace = true), 0f)
        for (h in listOf("2", "3", "5", "6", "9", "0")) assertEquals(h, 1f, KeyLabels.hintScaleX(h, fittedFace = true), 0f)
        for (h in listOf("2", "5", "6", "9", "0")) assertEquals(h, 0f, KeyLabels.hintStroke(h, fittedFace = true), 0f)
        // The face's 3 carried 0.97-0.985x Gboard's ink at Gboard's 15 x 24 px box; a 0.1 px outline
        // brings it to 1.00-1.01x in both themes without moving its box.
        assertEquals(0.1f, KeyLabels.hintStroke("3", fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.hintStroke("3", fittedFace = false), 0f)
        for (h in listOf("1", "4", "7", "8")) {
            assert(KeyLabels.hintScaleX(h, fittedFace = true) in 0.85f..0.99f) { h }
            assert(KeyLabels.hintStroke(h, fittedFace = true) in 0.1f..0.4f) { h }
            // Gboard's own face draws its own figures.
            assertEquals(h, 1f, KeyLabels.hintScaleX(h, fittedFace = false), 0f)
            assertEquals(h, 0f, KeyLabels.hintStroke(h, fittedFace = false), 0f)
        }
    }

    @Test
    fun copyrightIsAsTallAsTheRegisteredSign() {
        // Gboard draws both 34 px tall on r04's symbols page 2; with the key font's copyright.alt the
        // © matched its box exactly at ®'s height (it overshot a pixel at 1.03x).
        assertEquals(1f, KeyLabels.COPYRIGHT_GROW, 0f)
    }

    @Test
    fun emailAtIsLargerThanTheOtherBottomSymbols() {
        assertEquals(KeyLabels.BOTTOM_SYMBOL_SCALE, KeyLabels.bottomSymbolScale("/"), 0f)
        assertEquals(KeyLabels.BOTTOM_SYMBOL_SCALE, KeyLabels.bottomSymbolScale("<"), 0f)
        assert(KeyLabels.bottomSymbolScale("@") > KeyLabels.BOTTOM_SYMBOL_SCALE)
    }

    @Test
    fun inkIsCentredNotTheAdvance() {
        // A "k"-like glyph: stem at the left, 20 units of right bearing; its ink must move left.
        assertEquals(-25f, KeyLabels.inkCentreDx(left = 70f, right = 500f, advance = 520f), 1e-4f)
        // A symmetric glyph stays where its advance puts it.
        assertEquals(0f, KeyLabels.inkCentreDx(left = 40f, right = 480f, advance = 520f), 1e-4f)
        val k = Glyph(70f, -760f, 500f, 0f, 520f)
        val dx = KeyLabels.inkCentreDx(k.left, k.right, k.advance) * 0.05f
        val ink = inkBox(listOf(k), 0.05f, 0f, dx, 0f)
        assertEquals(0f, (ink[0] + ink[2]) / 2f, 1e-4f)
    }

    /**
     * Rendered against r04's rest_text (both themes), every letter's ink centre lands within a pixel
     * of Gboard's once these shifts are added: r and k were 1.4-1.7 px left. The capitals were
     * re-measured on r06's shift and capslock: G had sat 2.5 px right of Gboard's, C 1.5 px, J a pixel left.
     */
    @Test
    fun lettersShiftToGboardsInkCentres() {
        assertEquals(1.5f, KeyLabels.letterGlyphDx("r"), 0f)
        assertEquals(1.5f, KeyLabels.letterGlyphDx("k"), 0f)
        assertEquals(0f, KeyLabels.letterGlyphDx("G"), 0f)
        assertEquals(0.25f, KeyLabels.letterGlyphDx("C"), 0f)
        assertEquals(0.75f, KeyLabels.letterGlyphDx("J"), 0f)
        assertEquals(-1.25f, KeyLabels.letterGlyphDx("j"), 0f)
        // R and H: the face's are 1.4-1.7 px narrower than Gboard's, so their stems sit 1.0 px right
        // (Gboard R 361-395, H 627-663; Frog 362-395, 628-663, the same in both themes). Labels draw
        // at whole pixels: a pixel further left would leave the right edges 1.4-1.7 px short.
        assertEquals(1f, KeyLabels.letterGlyphDx("R"), 0f)
        assertEquals(0.75f, KeyLabels.letterGlyphDx("H"), 0f)
        // Symmetric glyphs and everything unmeasured stay ink-centred.
        for (s in listOf("o", "w", "m", "O", "@", "1", "")) assertEquals(s, 0f, KeyLabels.letterGlyphDx(s), 0f)
        // Never more than Gboard's largest measured offset.
        for (c in ('a'..'z') + ('A'..'Z')) assert(kotlin.math.abs(KeyLabels.letterGlyphDx(c.toString())) <= 2.5f)
    }

    /**
     * r10 docked, both themes, moves of at least 30% in each: "c" a pixel left (rest_text, rest_url,
     * rest_password), "L" and "V" a pixel left (shift, capslock), symbols "4" and the row-2 "/" a pixel
     * lower, symbols page 2's "√", "[" and bottom-row "<" a pixel right. Robolectric renders move exactly
     * these glyphs by exactly a pixel on the docked pages; the letter, digit and symbol tables also move
     * the same glyphs one-handed and floating (a pixel there too, as rendered).
     */
    @Test
    fun r10DockedGlyphMoves() {
        assertEquals(0f, KeyLabels.letterGlyphDx("c"), 0f)
        assertEquals(1f, KeyLabels.letterGlyphDx("e"), 0f)
        assertEquals(-1f, KeyLabels.letterGlyphDx("L"), 0f)
        assertEquals(0.5f, KeyLabels.letterGlyphDx("V"), 0f)
        // G a pixel right would gain only 27-28%: it stays.
        assertEquals(0f, KeyLabels.letterGlyphDx("G"), 0f)
        assertEquals(1f, KeyLabels.glyphShiftDy("4", "symbols", fittedFace = true), 0f)
        assertEquals(1f, KeyLabels.glyphShiftDy("/", "symbols", fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.glyphShiftDy("4", "letters", fittedFace = true), 0f)
        assertEquals(1f, KeyLabels.glyphShiftDx("√", "more", pad = false, fittedFace = true), 0f)
        assertEquals(1f, KeyLabels.glyphShiftDx("[", "more", pad = false, fittedFace = true), 0f)
        assertEquals(1f, KeyLabels.bottomSymbolShiftDx("<", KeyArea.DOCKED, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.bottomSymbolShiftDx(">", KeyArea.DOCKED, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.bottomSymbolShiftDx("<", KeyArea.ONE_HANDED, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.bottomSymbolShiftDx("<", KeyArea.DOCKED, fittedFace = false), 0f)
        // The URL field's bottom-row "/" is a bottom symbol, which takes none of the symbols page's dy.
        assertEquals(0f, KeyLabels.bottomSymbolShiftDx("/", KeyArea.DOCKED, fittedFace = true), 0f)
    }

    /**
     * r10 preview_g and preview_q, both themes: the bubble's "g" a pixel right of its ink-centred place,
     * its "q" a pixel left. A Robolectric render moves exactly these bubble glyphs by exactly a pixel;
     * the keys' own labels and every other preview stay.
     */
    @Test
    fun previewGAndQMoveAPixel() {
        assertEquals(1f, OverlayStyle.previewGlyphShiftDx("g", fittedFace = true, area = KeyArea.DOCKED), 0f)
        assertEquals(-1f, OverlayStyle.previewGlyphShiftDx("q", fittedFace = true, area = KeyArea.DOCKED), 0f)
        for (s in listOf("G", "Q", "c", "a", "1", "")) assertEquals(s, 0f, OverlayStyle.previewGlyphShiftDx(s, true, KeyArea.DOCKED), 0f)
        for (area in listOf(KeyArea.ONE_HANDED, KeyArea.FLOATING)) assertEquals(0f, OverlayStyle.previewGlyphShiftDx("g", true, area), 0f)
        assertEquals(0f, OverlayStyle.previewGlyphShiftDx("q", fittedFace = false, area = KeyArea.DOCKED), 0f)
    }

    /**
     * r10 panel_floating, both themes. Robolectric renders of the card (717 px wide at 480 dpi, as on
     * the device): "r", "i", "o", "k", "x", "b" and "n" move exactly a pixel left, "a" and "m" a pixel
     * right, the z-to-m row a pixel up, the comma two pixels down and the period two down and one right,
     * the hints a pixel right and up (the 2, 4 and 7 two right, the 5 three); the docked and one-handed
     * keyboards stay pixel-identical.
     */
    @Test
    fun floatingCardGlyphsMoveByCardPixels() {
        val fl = KeyArea.FLOATING
        val fitted = true
        // One card pixel: the card's labels are 0.7 of the docked ones, its reference px 0.7 px.
        assertEquals(1f, KeyLabels.FLOATING_PX * FloatingGeometry.LABEL_SCALE, 1e-6f)
        val px = KeyLabels.FLOATING_PX
        for (l in listOf("r", "i", "o", "k", "x", "b", "n")) assertEquals(l, -px, KeyLabels.charLetterDx(l, fl, fitted), 1e-6f)
        // "c": two card pixels, less the reference pixel r11 took out of letterGlyphDx (cMovesOncePerArea).
        assertEquals(-2f * px + 1f, KeyLabels.charLetterDx("c", fl, fitted), 1e-6f)
        for (l in listOf("a", "m")) assertEquals(l, px, KeyLabels.charLetterDx(l, fl, fitted), 1e-6f)
        for (l in listOf("q", "w", "e", "t", "z", "v", "R", "M")) assertEquals(l, 0f, KeyLabels.charLetterDx(l, fl, fitted), 0f)
        // The third letter row (above the bottom row, with or without a number row), on the letters page only.
        assertEquals(-px, KeyLabels.charRowDy(fl, "letters", row = 2, rows = 4, fittedFace = true), 1e-6f)
        assertEquals(-px, KeyLabels.charRowDy(fl, "letters", row = 3, rows = 5, fittedFace = true), 1e-6f)
        assertEquals(0f, KeyLabels.charRowDy(fl, "letters", row = 1, rows = 4, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.charRowDy(fl, "symbols", row = 2, rows = 4, fittedFace = true), 0f)
        assertEquals(2f * px, KeyLabels.bottomPunctuationDy(",", fl, fitted), 1e-6f)
        assertEquals(2f * px, KeyLabels.bottomPunctuationDy(".", fl, fitted), 1e-6f)
        assertEquals(0f, KeyLabels.bottomPunctuationDx(",", fl, fitted), 0f)
        assertEquals(px, KeyLabels.bottomPunctuationDx(".", fl, fitted), 1e-6f)
        // r21: re-derived after the floating hints' shrink, the 1 a pixel right, the 4 back and the 8 a pixel left.
        assertEquals(2f * px, KeyLabels.hintAreaDx("1", fl, fitted), 1e-6f)
        assertEquals(px, KeyLabels.hintAreaDx("4", fl, fitted), 1e-6f)
        assertEquals(0f, KeyLabels.hintAreaDx("8", fl, fitted), 1e-6f)
        assertEquals(2f * px, KeyLabels.hintAreaDx("7", fl, fitted), 1e-6f)
        assertEquals(3f * px, KeyLabels.hintAreaDx("5", fl, fitted), 1e-6f)
        assertEquals(px, KeyLabels.hintAreaDx("9", fl, fitted), 1e-6f)
        assertEquals(-px, KeyLabels.hintAreaDy("1", fl, fitted), 1e-6f)
        // The vector 2, 6, 7 and 9 a pixel higher still.
        for (hint in listOf("2", "6", "7", "9")) assertEquals(hint, -2f * px, KeyLabels.hintAreaDy(hint, fl, fitted), 1e-6f)
        // None of it docked or one-handed.
        for (area in listOf(KeyArea.DOCKED, KeyArea.ONE_HANDED)) {
            assertEquals(0f, KeyLabels.charRowDy(area, "letters", row = 2, rows = 4, fittedFace = true), 0f)
            assertEquals(0f, KeyLabels.bottomPunctuationDy(".", area, fitted), 0f)
            assertEquals(0f, KeyLabels.bottomPunctuationDx(".", area, fitted), 0f)
            assertEquals(0f, KeyLabels.hintAreaDx("5", area, fitted), 0f)
            assertEquals(0f, KeyLabels.hintAreaDy("2", area, fitted), 0f)
        }
        for (l in listOf("r", "i", "a", "x", "b", "m")) assertEquals(l, 0f, KeyLabels.charLetterDx(l, KeyArea.DOCKED, fitted), 0f)
        // Measured with the bundled face: Gboard's own face takes none of it.
        for (l in listOf("r", "c", "a", "n")) assertEquals(l, 0f, KeyLabels.charLetterDx(l, fl, fittedFace = false), 0f)
        assertEquals(0f, KeyLabels.charRowDy(fl, "letters", row = 2, rows = 4, fittedFace = false), 0f)
        assertEquals(0f, KeyLabels.bottomPunctuationDy(".", fl, fittedFace = false), 0f)
        assertEquals(0f, KeyLabels.bottomPunctuationDx(".", fl, fittedFace = false), 0f)
        assertEquals(0f, KeyLabels.hintAreaDx("5", fl, fittedFace = false), 0f)
        assertEquals(0f, KeyLabels.hintAreaDy("2", fl, fittedFace = false), 0f)
    }

    /** A key area's units at 1080 px and 480 dpi, as the captures were taken: px per reference px of the label tables. */
    private class AreaUnits(m: KeyboardMetrics, keysWidth: Int, val area: KeyArea, oneHanded: Boolean = false) {
        private val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), keysWidth, m, oneHanded = oneHanded)
        val glyphUnit = m.glyph(1f / 3f)
        private val faceH = grid.rows[grid.rows.size / 2][0].face.let { it.bottom - it.top }
        val charScale = KeyLabels.charScale(glyphUnit, KeyLabels.letterCap(glyphUnit, faceH, pad = false), area, pad = false)

        /** Screen px a letter moves by [table] reference px of [KeyLabels.glyphShiftDx] and [own] of [KeyLabels.charLetterDx] (KeyboardView.drawCharKey). */
        fun px(table: Float, own: Float) = table * glyphUnit * charScale + own * glyphUnit * KeyLabels.charLabelScale(area)
    }

    private val docked = AreaUnits(KeyboardMetrics.forScreen(3f, 360f, 804f, 360f), 1080, KeyArea.DOCKED)
    private val oneHanded = AreaUnits(
        KeyboardMetrics.forScreen(3f, 360f, 804f, 360f, oneHandedWidthDp = OneHandedGeometry.layoutWidthDp(360)),
        OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90).keysWidth, KeyArea.ONE_HANDED, oneHanded = true,
    )
    private val floating = AreaUnits(FloatingGeometry.metrics(3f, 360f, 804f), 717, KeyArea.FLOATING)

    /**
     * The composition rule for "c", measured in all three areas on r10: docked a pixel left, one-handed a
     * pixel left, floating two left. The letters page's table (letterGlyphDx 1 -> 0) moves it in every
     * area, at each area's own scale, and each area's table adds only what is still missing. Asserted in
     * screen pixels, each table at the scale KeyboardView draws it with:
     * - docked: the table's reference pixel is a screen pixel, so exactly 1.
     * - floating: both tables share the card's 0.7 px reference pixel, so the card's own table gives back
     *   the table's 0.7 px and makes the whole move, exactly 2.
     * - one-handed: the table's change is 0.9 px and the area adds nothing. One-handed labels are placed at
     *   fractions of a pixel throughout (its r09 -1.25, the r11 "o" and "n" 0.87 px each) and drawn at whole
     *   pixels; the Robolectric render of panel_onehanded shows the "c" exactly a pixel left.
     */
    @Test
    fun cMovesOncePerArea() {
        val fitted = true
        // r10's tables: letterGlyphDx "c" 1, one-handed's own -1.25 (r09), none floating.
        val r10Table = 1f
        val r10Own = mapOf(KeyArea.DOCKED to 0f, KeyArea.ONE_HANDED to -1.25f, KeyArea.FLOATING to 0f)
        val table = KeyLabels.glyphShiftDx("c", "letters", pad = false, fittedFace = true)
        assertEquals(0f, table, 0f)
        fun move(u: AreaUnits, label: String, table: Float, r10Table: Float, r10Own: Float) =
            u.px(table - r10Table, KeyLabels.charLetterDx(label, u.area, fitted) - r10Own)

        assertEquals(1f, docked.glyphUnit, 1e-6f)
        assertEquals(1f, docked.charScale, 0f)
        assertEquals(-1f, move(docked, "c", table, r10Table, r10Own.getValue(KeyArea.DOCKED)), 1e-5f)
        // The card's labels: one 0.7 px reference pixel for both tables.
        assertEquals(FloatingGeometry.LABEL_SCALE, floating.glyphUnit, 1e-6f)
        assertEquals(1f, floating.charScale, 0f)
        assertEquals(1f, KeyLabels.charLabelScale(KeyArea.FLOATING), 0f)
        assertEquals(-2f, move(floating, "c", table, r10Table, r10Own.getValue(KeyArea.FLOATING)), 1e-5f)
        // One-handed: its own table is r09's, untouched; only the letters' table moves it, 0.9 px.
        assertEquals(r10Own.getValue(KeyArea.ONE_HANDED), KeyLabels.charLetterDx("c", KeyArea.ONE_HANDED, fitted), 0f)
        assertEquals(-0.903f, move(oneHanded, "c", table, r10Table, r10Own.getValue(KeyArea.ONE_HANDED)), 1e-3f)

        // "o" and "n": the letters' table is unchanged (none for "o", r04's 0.5 for "n", already in the r10
        // captures), so each area's own table carries the whole move measured there.
        assertEquals(0f, KeyLabels.glyphShiftDx("o", "letters", pad = false, fittedFace = true), 0f)
        assertEquals(0.5f, KeyLabels.glyphShiftDx("n", "letters", pad = false, fittedFace = true), 0f)
        for (l in listOf("o", "n")) {
            val t = KeyLabels.glyphShiftDx(l, "letters", pad = false, fittedFace = true)
            assertEquals(l, 0f, move(docked, l, t, t, 0f), 0f)
            assertEquals(l, -0.865f, move(oneHanded, l, t, t, 0f), 1e-3f)
            assertEquals(l, -1f, move(floating, l, t, t, 0f), 1e-5f)
        }
    }

    @Test
    fun onlyTheBundledFacesQTailIsCut() {
        // r06 shift: the bundled face's Q tail reached 2 px below Gboard's, whose ink ends 2.7 px
        // under the baseline; cut 3.5 px under it, the Q's box matches in both themes.
        assertEquals(KeyLabels.Q_TAIL_CLIP, KeyLabels.tailClip("Q", fittedFace = true))
        assert(KeyLabels.Q_TAIL_CLIP in 2.7f..4f)
        assertEquals(null, KeyLabels.tailClip("Q", fittedFace = false))
        for (s in listOf("q", "G", "O", "J", "Y")) assertEquals(s, null, KeyLabels.tailClip(s, fittedFace = true))
    }

    /**
     * Symbols-page and pad glyphs move whole pixels onto Gboard's ink (r04 symbols, symbols2,
     * rest_number and rest_phone, both themes): "#" 0.84 -> 0.90 unaligned IoU, "®" 0.59 -> 0.79,
     * pad "3" 0.76 -> 0.89. Labels draw at whole pixels, so anything smaller would be lost.
     */
    @Test
    fun symbolsAndPadDigitsShiftToGboardsInk() {
        assertEquals(-1f, KeyLabels.symbolsGlyphDx("8"), 0f)
        assertEquals(1f, KeyLabels.symbolsGlyphDx("#"), 0f)
        assertEquals(0f, KeyLabels.symbolsGlyphDx("1"), 0f)
        assertEquals(-1f, KeyLabels.padGlyphDx("3"), 0f)
        assertEquals(0f, KeyLabels.padGlyphDx("9"), 0f)
        // Pads don't take the letters' and symbols' table, nor the symbols' theirs.
        assertEquals(0f, KeyLabels.padGlyphDx("k"), 0f)
        assertEquals(1f, KeyLabels.glyphDy("("), 0f)
        assertEquals(2f, KeyLabels.glyphDy("®"), 0f)
        assertEquals(-1f, KeyLabels.glyphDy("\""), 0f)
        assertEquals(KeyLabels.CENT_DY, KeyLabels.glyphDy("¢"), 0f)
        for (s in listOf("a", "A", "1", "?", "")) assertEquals(s, 0f, KeyLabels.glyphDy(s), 0f)
        for (s in "1234567890@#\$_&-+()/*\"':;!?~`|•√π÷×§∆£¢€¥^°={}\\%©®™✓[]".map { it.toString() }) {
            assert(kotlin.math.abs(KeyLabels.symbolsGlyphDx(s)) <= 1f && kotlin.math.abs(KeyLabels.glyphDy(s)) <= 2f) { s }
        }
    }

    /**
     * Each table applies only where it was measured: letters on the letters page, symbols on the two
     * symbols pages (the letters page's number row keeps its digits ink-centred), digits on the pads.
     */
    @Test
    fun glyphShiftsApplyOnlyOnTheirOwnPage() {
        assertEquals(1.5f, KeyLabels.glyphShiftDx("k", "letters", pad = false, fittedFace = true), 0f)
        assertEquals(-1f, KeyLabels.glyphShiftDx("8", "symbols", pad = false, fittedFace = true), 0f)
        assertEquals(1f, KeyLabels.glyphShiftDx("®", "more", pad = false, fittedFace = true), 0f)
        assertEquals(-1f, KeyLabels.glyphShiftDx("3", "numbers", pad = true, fittedFace = true), 0f)
        for (d in "1234567890".map { it.toString() }) {
            assertEquals(d, 0f, KeyLabels.glyphShiftDx(d, "letters", pad = false, fittedFace = true), 0f)
        }
        assertEquals(1f, KeyLabels.glyphShiftDy("(", "symbols", fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.glyphShiftDy("(", "letters", fittedFace = true), 0f)
        assertEquals(KeyLabels.CENT_DY, KeyLabels.glyphShiftDy("¢", "more", fittedFace = true), 0f)
        assertTrue(KeyLabels.vectorSemicolon(pad = false, fittedFace = true))
        assertFalse(KeyLabels.vectorSemicolon(pad = true, fittedFace = true))
    }

    /**
     * The bundled face's © (Flex's copyright.alt, scaled) sits above cap height, so the key and its
     * preview both place it by [KeyLabels.copyrightBaseline]: its ink is ®'s height with its top on
     * ®'s, at the key's size and at the preview's alike (key_label_regular at 1000 px: ® -750..-271.5,
     * © -905.5..-148.5, cap 716). The plain cap rule would draw it 1.6x too tall in the bubble.
     */
    @Test
    fun copyrightPreviewIsTheKeysRaisedGlyphScaledUp() {
        val regTop = -750f
        val regBottom = -271.5f
        val copyTop = -905.5f
        val copyBottom = -148.5f
        val cap = 716f
        // As KeyboardView.computeTextMetrics.
        val scale = (regBottom - regTop) / (copyBottom - copyTop) * KeyLabels.COPYRIGHT_GROW
        val rise = (regTop - copyTop * scale) / 1000f
        for (letterSize in listOf(60f, 60f * 1.167f, 100f)) {
            val letterCap = cap / 1000f * letterSize
            val baseline = KeyLabels.copyrightBaseline(letterCap, letterSize, rise)
            val size = letterSize * scale
            val inkTop = baseline + copyTop / 1000f * size
            val inkBottom = baseline + copyBottom / 1000f * size
            val regInkTop = letterCap / 2f + regTop / 1000f * letterSize
            val regInkBottom = letterCap / 2f + regBottom / 1000f * letterSize
            assertEquals(regInkTop, inkTop, 1e-3f)
            assertEquals(regInkBottom - regInkTop, inkBottom - inkTop, 1e-3f)
        }
    }

    /**
     * With the device's own Google Sans Text (Pixel firmware, Gboard's face) the keys draw Gboard's
     * glyphs as they are: no shift, and ';' goes through drawText, not the fitted vector.
     */
    @Test
    fun gboardsOwnFaceTakesNoGlyphCorrections() {
        val labels = (('a'..'z') + ('A'..'Z')).map { it.toString() } +
            "1234567890@#\$_&-+()/*\"':;!?~`|•√π÷×§∆£¢€¥^°={}\\%©®™✓[]".map { it.toString() }
        for (page in listOf("letters", "symbols", "more", "numbers")) for (s in labels) {
            assertEquals("$page $s", 0f, KeyLabels.glyphShiftDx(s, page, pad = page == "numbers", fittedFace = false), 0f)
            assertEquals("$page $s", 0f, KeyLabels.glyphShiftDy(s, page, fittedFace = false), 0f)
        }
        assertFalse(KeyLabels.vectorSemicolon(pad = false, fittedFace = false))
    }

    /**
     * ABC on the docked bottom row and symbols page 2's third-row ?123 are drawn glyph by glyph in the
     * bundled face (row 3 with pens per theme, as its fit is); floating, one-handed, Gboard's own face,
     * the bottom row's ?123 (its own pens) and other labels keep the whole label.
     */
    @Test
    fun abcAndRowThreeQuestionLabelTakeGlyphPens() {
        fun pens(type: KeyType, label: String, bottomRow: Boolean, area: KeyArea = KeyArea.DOCKED, fitted: Boolean = true, dark: Boolean = false) =
            KeyLabels.modifierPens(type, label, bottomRow, area, fitted, dark)
        for (dark in listOf(false, true)) {
            assertSame(KeyLabels.LETTERS_KEY_PENS, pens(KeyType.TO_LETTERS, "ABC", bottomRow = true, dark = dark))
            assertSame(
                if (dark) KeyLabels.SYMBOLS_KEY_ROW3_PENS else KeyLabels.SYMBOLS_KEY_ROW3_LIGHT_PENS,
                pens(KeyType.TO_SYMBOLS, "?123", bottomRow = false, dark = dark),
            )
            assertNull(pens(KeyType.TO_SYMBOLS, "?123", bottomRow = true, dark = dark))
            for (area in listOf(KeyArea.ONE_HANDED, KeyArea.FLOATING)) {
                assertNull(pens(KeyType.TO_LETTERS, "ABC", bottomRow = true, area = area, dark = dark))
                assertNull(pens(KeyType.TO_SYMBOLS, "?123", bottomRow = false, area = area, dark = dark))
            }
            assertNull(pens(KeyType.TO_LETTERS, "ABC", bottomRow = true, fitted = false, dark = dark))
            assertNull(pens(KeyType.TO_SYMBOLS, "?123", bottomRow = false, fitted = false, dark = dark))
            assertNull(pens(KeyType.TO_MORE_SYMBOLS, "=\\<", bottomRow = true, dark = dark))
        }
        for ((label, p) in listOf(
            "ABC" to KeyLabels.LETTERS_KEY_PENS, "?123" to KeyLabels.SYMBOLS_KEY_ROW3_PENS, "?123" to KeyLabels.SYMBOLS_KEY_ROW3_LIGHT_PENS,
        )) {
            assertEquals(label, label.length, p.size)
            for (a in listOf(p.scaleX.size, p.anchorRight.size, p.stroke.size, p.dy.size)) assertEquals(label, label.length, a)
            // The extras move glyphs within the label and keep its centre where the fit puts it.
            assertEquals(label, 0f, p.extra.sum() + 2f * p.dx, 1e-6f)
        }
    }

    /**
     * r17c symbols and symbols2, both themes alike: Gboard's ABC is A 41-69, B 74-97, C 101-128 where the
     * fitted label drew A 41-70, B 73-96, C 99-128. No glyph moves; A is 29/30 as wide about its left
     * edge, B 1.027 as wide about its left edge (24 px reach 24.6, so its right edge goes a pixel right),
     * C 28/30 as wide about its right edge (its left edge two pixels right).
     */
    @Test
    fun abcGlyphsTakeGboardsWidths() {
        val p = KeyLabels.LETTERS_KEY_PENS
        assertTrue(penShifts("ABC", floatArrayOf(31f, 27f, 30f), p.dx, p::extraAfter).all { it == 0f })
        val ink = listOf(41f to 70f, 73f to 96f, 99f to 128f)
        val gboard = listOf(41f to 69f, 74f to 97f, 101f to 128f)
        for (i in 0..2) {
            // Ink edges relative to an origin at 0, scaled about the origin and moved by anchorDx.
            val (l, r) = ink[i]
            val dx = p.anchorDx(i, l, r + 1f)
            val left = dx + p.scaleX[i] * l
            val right = dx + p.scaleX[i] * (r + 1f)
            assertEquals("ABC"[i].toString(), gboard[i].first, left, 1f)
            assertEquals("ABC"[i].toString(), gboard[i].second + 1f, right, 1f)
        }
        // C keeps its right edge exactly; A its left.
        assertEquals(129f, p.anchorDx(2, 99f, 129f) + p.scaleX[2] * 129f, 1e-3f)
        assertEquals(41f, p.anchorDx(0, 41f, 71f) + p.scaleX[0] * 41f, 1e-3f)
        assertEquals(28f / 30f, p.scaleX[2], 0.001f)
        // Each glyph outlined on its own, lighter than the whole label's 0.3 px where it drew heavier.
        assertTrue(p.stroke[0] < KeyLabels.LETTERS_KEY.stroke)
        assertTrue(p.stroke[1] < KeyLabels.LETTERS_KEY.stroke)
        assertTrue(p.stroke[2] > KeyLabels.LETTERS_KEY.stroke)
    }

    /**
     * r17c symbols2: the whole fitted row-3 ?123 drew its "1" two pixels right of Gboard's on dark and
     * one on light (the light fit, outlined wider, is a little smaller), its "2" three pixels narrower and
     * a pixel high, and its "?" with 1.08x Gboard's ink in both themes.
     */
    @Test
    fun rowThreeQuestionLabelGlyphsMoveOntoGboards() {
        val widths = floatArrayOf(22f, 20f, 25f, 25f)
        for ((p, one) in listOf(KeyLabels.SYMBOLS_KEY_ROW3_PENS to -2f, KeyLabels.SYMBOLS_KEY_ROW3_LIGHT_PENS to -1f)) {
            val shifts = penShifts("?123", widths, p.dx, p::extraAfter)
            assertTrue(shifts.contentToString(), shifts.contentEquals(floatArrayOf(0f, one, 0f, 0f)))
            // "2" 24 px wide like Gboard's (21 drawn), about its left edge, and a pixel lower.
            assertEquals(24f, 21f * p.scaleX[2], 0.1f)
            assertFalse(p.anchorRight[2])
            assertEquals(1f, p.dy[2], 0f)
            for (i in listOf(0, 1, 3)) assertEquals(0f, p.dy[i], 0f)
            // "?" lighter than the label's outline in its theme, "2" lighter still for its width.
            val box = KeyLabels.SYMBOLS_KEY_ROW3.forTheme(dark = p === KeyLabels.SYMBOLS_KEY_ROW3_PENS)
            assertTrue(p.stroke[0] < box.stroke)
            assertTrue(p.stroke[2] < p.stroke[0])
        }
        // The light theme's outlines are heavier, as the label's are.
        for (i in 0..3) assertTrue(KeyLabels.SYMBOLS_KEY_ROW3_LIGHT_PENS.stroke[i] > KeyLabels.SYMBOLS_KEY_ROW3_PENS.stroke[i])
    }

    /** Pens of [label] with [extra], less the pens Paint itself would use (no extra, no shift). */
    private fun penShifts(label: String, widths: FloatArray, dx: Float, extra: (CharSequence, Int) -> Float): FloatArray {
        val plain = FloatArray(label.length)
        val fitted = FloatArray(label.length)
        KeyLabels.layoutPens(label, widths, 0.5f, 1f, 0f, plain) { _, _ -> 0f }
        KeyLabels.layoutPens(label, widths, 0.5f, 1f, dx, fitted, extra)
        return FloatArray(label.length) { fitted[it] - plain[it] }
    }

    @Test
    fun pensWithoutExtrasAreWherePaintCentresTheLabel() {
        val widths = floatArrayOf(10f, 20f, 5f)
        val pens = FloatArray(3)
        KeyLabels.layoutPens("abc", widths, 0f, 3f, 0f, pens) { _, _ -> 0f }
        assertEquals(-17.5f, pens[0], 1e-4f)
        assertEquals(-7.5f, pens[1], 1e-4f)
        assertEquals(12.5f, pens[2], 1e-4f)
        // Extras and the shift scale with the unit.
        KeyLabels.layoutPens("abc", widths, 0f, 3f, 1f, pens) { _, i -> if (i == 0) 2f else 0f }
        assertEquals(-17.5f - 3f + 3f, pens[0], 1e-4f)
        assertEquals(-7.5f + 6f - 3f + 3f, pens[1], 1e-4f)
    }

    /**
     * With letter spacing, Paint centres a run on its spaced advances and draws each glyph half a
     * spacing into its cell (Robolectric native graphics, API 35, whose keyboard matches the r07c device
     * captures): at 0.0125 em of 39 px "EN • ES" (advances 23 27 9 14 9 23 22 px, 130.41 spaced) its
     * E's origin is 65.21 - 0.24 = 64.96 px left of the centre.
     */
    @Test
    fun spacedPensMatchPaintsCentredRun() {
        val spacing = 0.0125f * 39f
        val widths = floatArrayOf(23f, 27f, 9f, 14f, 9f, 23f, 22f).map { it + spacing }.toFloatArray()
        val pens = FloatArray(7)
        KeyLabels.layoutPens("EN • ES", widths, spacing, 1f, 0f, pens) { _, _ -> 0f }
        assertEquals(-64.9625f, pens[0], 1e-3f)
        // Each next glyph one spaced advance on, and the run centred: its cells span -65.21 to 65.21.
        for (i in 1 until 7) assertEquals(pens[i - 1] + widths[i - 1], pens[i], 1e-4f)
        assertEquals(0f, (pens[0] - spacing / 2f) + (pens[6] - spacing / 2f + widths[6]), 1e-3f)
    }

    /**
     * r07c lang_rest / lang_globe: Gboard's "EN • ES" glyphs sit at x 530 552 589 615 635 (ink left
     * edges), Frog's were 530 554 590 614 636; "ES • EN" 530 550 584 610 632 against 530 552 585 609
     * 633. The extras move each glyph by whole pixels onto Gboard's, the first one not at all.
     */
    @Test
    fun spaceLabelGlyphsMoveOntoGboards() {
        // Frog Key Sans advances at the label's 39 px, letter spacing included (E, N, space, bullet, S).
        val adv = mapOf('E' to 23.24f, 'N' to 27.94f, ' ' to 9.18f, '•' to 14.37f, 'S' to 22.76f)
        for ((label, moves) in listOf(
            "EN • ES" to floatArrayOf(0f, -2f, 0f, -1f, 0f, 1f, -1f),
            "ES • EN" to floatArrayOf(0f, -2f, 0f, -1f, 0f, 1f, -1f),
        )) {
            val widths = FloatArray(label.length) { adv.getValue(label[it]) }
            val shifts = penShifts(label, widths, KeyLabels.SPACE_LABEL_DX, KeyLabels::spaceLabelExtra)
            for (i in label.indices) {
                if (label[i] == ' ') continue
                assertEquals("$label ${label[i]} at $i", moves[i], shifts[i], 1e-4f)
            }
        }
        // Other codes keep their own letter pairs; only the separator is wider.
        assertEquals(0f, KeyLabels.spaceLabelExtra("DE • FR", 0), 0f)
        assertEquals(0f, KeyLabels.spaceLabelExtra("DE • FR", 1), 0f)
        assertEquals(1f, KeyLabels.spaceLabelExtra("DE • FR", 3), 0f)
        assertEquals(0f, KeyLabels.spaceLabelExtra("ES • EN", 6), 0f)
    }

    /**
     * r07c rest_phone: Frog's G, H, I sat +1.5, -0.5, -1 px from Gboard's; D, E, F -1, -0.5, +1.5; P, Q,
     * R, S +1, +1, +1, -1. The pair extras move them whole pixels; the other groups stay.
     */
    @Test
    fun padCaptionLettersMoveOntoGboards() {
        val widths = floatArrayOf(25f, 26f, 22f, 24f)
        fun shifts(caption: String) = penShifts(caption, widths, 0f, KeyLabels::padCaptionExtra)
        assertTrue(shifts("GHI").contentEquals(floatArrayOf(-1f, 1f, 1f)))
        assertTrue(shifts("DEF").contentEquals(floatArrayOf(1f, 1f, -1f)))
        assertTrue(shifts("PQRS").contentEquals(floatArrayOf(-1f, -1f, -1f, 1f)))
        for (c in listOf("ABC", "JKL", "MNO", "TUV", "WXYZ")) {
            assertTrue(c, shifts(c).all { it == 0f })
        }
    }

    @Test
    fun padStarMovesAPixelRightAndTheHashAPixelLeft() {
        // r07c: the * a pixel right; r10 rest_phone, both themes: the # a pixel left and both a pixel up.
        val shifts = penShifts("* #", floatArrayOf(17f, 9f, 27f), KeyLabels.PAD_SYMBOLS_DX, KeyLabels::padSymbolsExtra)
        assertEquals(1f, shifts[0], 1e-4f)
        assertEquals(-1f, shifts[2], 1e-4f)
        assertEquals(-1f, KeyLabels.PAD_SYMBOLS_DY, 0f)
    }

    /**
     * r10 rest_number and rest_phone, both themes, on top of the r04 table: each move takes the glyph's
     * ink 32-66% closer to Gboard's. A Robolectric render moves exactly these glyphs by exactly these
     * pixels (the number pad's 4 (-1, +1), the phone pad's (0, +1), both pads' 5 (-1, 0), 0 (0, -1) and
     * . (-1, -1), the phone pad's TUV (-1, 0), * (0, -1) and # (-1, -1)) and nothing else on either pad.
     */
    @Test
    fun padGlyphsMoveByPadKind() {
        fun dx(label: String, phone: Boolean) = KeyLabels.glyphShiftDx(label, KeyLabels.PAD_PAGE, pad = true, fittedFace = true, phone = phone)
        fun dy(label: String) = KeyLabels.padGlyphShiftDy(label, KeyLabels.PAD_PAGE, fittedFace = true)
        // The number pad's 4 two pixels left of its advance-centred ink centre, the phone pad's one.
        assertEquals(-2f, dx("4", phone = false), 0f)
        assertEquals(-1f, dx("4", phone = true), 0f)
        for (phone in listOf(false, true)) {
            for (d in listOf("1", "3", "8", "0", "5", ".")) assertEquals("$d phone=$phone", -1f, dx(d, phone), 0f)
            for (d in listOf("2", "6", "7", "9")) assertEquals("$d phone=$phone", 0f, dx(d, phone), 0f)
        }
        assertEquals(1f, dy("4"), 0f)
        assertEquals(-1f, dy("0"), 0f)
        assertEquals(-1f, dy("."), 0f)
        for (d in listOf("1", "2", "3", "5", "6", "7", "8", "9")) assertEquals(d, 0f, dy(d), 0f)
        // Only on the pads ("numbers"), in the bundled face: the phone pad's second page and Gboard's face keep theirs.
        assertEquals(0f, KeyLabels.glyphShiftDx(".", "phone_symbols", pad = true, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.padGlyphShiftDy(".", "phone_symbols", fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.padGlyphShiftDy("4", KeyLabels.PAD_PAGE, fittedFace = false), 0f)
        // The 8's TUV a pixel left; the other letter groups stay.
        assertEquals(-1f, KeyLabels.padCaptionDx("TUV"), 0f)
        for (c in listOf("ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "WXYZ")) assertEquals(c, 0f, KeyLabels.padCaptionDx(c), 0f)
    }

    /**
     * r10 rest_text, shift, capslock, rest_url, rest_password, lang_globe and panel_resize, both themes:
     * Gboard's bottom-row "?" sits where Frog's does (x 41-60), its "1", "2" and "3" a pixel left of
     * Frog's. A Robolectric render of the glyph-by-glyph label with no extra is pixel-identical to the
     * whole label; with these pens the "?" is unchanged and "123" exactly a pixel left.
     */
    @Test
    fun bottomRowQuestionLabelMovesItsDigitsAPixelLeft() {
        // Frog Key Sans Medium advances of "?123" at the fitted size, letter spacing included.
        val shifts = penShifts(KeyLabels.SYMBOLS_LABEL, floatArrayOf(19.6f, 13.9f, 21.2f, 21.5f), KeyLabels.SYMBOLS_KEY_PENS_DX, KeyLabels::symbolsKeyExtra)
        assertEquals(0f, shifts[0], 1e-4f)
        for (i in 1..3) assertEquals("${KeyLabels.SYMBOLS_LABEL[i]}", -1f, shifts[i], 1e-4f)
        // Only the docked keyboard's own mode key, the box measured (Clean and Dynamic Color).
        assertTrue(KeyLabels.symbolsKeyPens(ownModeKey = true, area = KeyArea.DOCKED))
        assertFalse(KeyLabels.symbolsKeyPens(ownModeKey = false, area = KeyArea.DOCKED))
        assertFalse(KeyLabels.symbolsKeyPens(ownModeKey = true, area = KeyArea.ONE_HANDED))
        assertFalse(KeyLabels.symbolsKeyPens(ownModeKey = true, area = KeyArea.FLOATING))
    }

    /**
     * r10 rest_password, both themes: the number row's "1", "4", "5" and "0" a pixel left of where it
     * draws them, "6" and "8" two, "4" a pixel lower too; "2", "3", "7" and "9" stay. A Robolectric
     * render moves exactly these digits by exactly these pixels and nothing else in the strip.
     */
    @Test
    fun passwordNumberRowDigitsMoveOntoGboards() {
        val digits = "1234567890".map { it.toString() }
        val dx = mapOf("1" to -1f, "4" to -1f, "5" to -1f, "6" to -2f, "8" to -2f, "0" to -1f)
        for (i in digits.indices) {
            assertEquals(digits[i], dx[digits[i]] ?: 0f, KeyLabels.numberRowDx(i), 0f)
            assertEquals(digits[i], if (digits[i] == "4") 1f else 0f, KeyLabels.numberRowDy(i), 0f)
        }
        // Docked, in the bundled face only.
        assertTrue(KeyLabels.numberRowShifts(fittedFace = true, area = KeyArea.DOCKED))
        assertFalse(KeyLabels.numberRowShifts(fittedFace = false, area = KeyArea.DOCKED))
        assertFalse(KeyLabels.numberRowShifts(fittedFace = true, area = KeyArea.ONE_HANDED))
        assertFalse(KeyLabels.numberRowShifts(fittedFace = true, area = KeyArea.FLOATING))
    }

    @Test
    fun onlyTheBundledFacesPadOneIsCut() {
        // At the pads' 65 px caps (90.8 px text) the cut falls 4 px right of the glyph's origin, where
        // Gboard's flag ends; the flag tip starts 2 px right of it.
        assertEquals(4f, KeyLabels.PAD_ONE_CLIP * 65f / 0.716f, 0.05f)
        assertEquals(KeyLabels.PAD_ONE_CLIP, KeyLabels.padLeftClip("1", pad = true, fittedFace = true))
        assertNull(KeyLabels.padLeftClip("1", pad = false, fittedFace = true))
        assertNull(KeyLabels.padLeftClip("1", pad = true, fittedFace = false))
        for (s in listOf("2", "7", "4", "0")) assertNull(s, KeyLabels.padLeftClip(s, pad = true, fittedFace = true))
    }

    @Test
    fun oneHandedLettersAndHintsShrinkLikeTheRows() {
        // r09 panel_onehanded: Gboard's one-handed "q" is 29 x 45 px against 34 x 52 docked, its "i" 46
        // px tall against 53, its hints 19-20 px against 22-23: 0.866 of docked, the layout's 0.917
        // times the rows' 0.944. Docked and floating keep their labels.
        assertEquals(OneHandedGeometry.ROW_SCALE, KeyLabels.charLabelScale(KeyArea.ONE_HANDED), 0f)
        for (area in listOf(KeyArea.DOCKED, KeyArea.FLOATING)) {
            assertEquals(1f, KeyLabels.charLabelScale(area), 0f)
            assertEquals(1f, KeyLabels.charLetterScale(area), 0f)
            assertEquals(0f, KeyLabels.charLabelDy(area), 0f)
            assertEquals(0f, KeyLabels.vectorDigitDy(area), 0f)
            assertEquals(0f, KeyLabels.bottomSymbolDy(area), 0f)
            assertEquals(0f, KeyLabels.periodWeight(area), 0f)
            for (l in listOf("h", "e", "q")) assertEquals(l, 0f, KeyLabels.charLetterDx(l, area, fittedFace = true), 0f)
            for (h in listOf("1", "3", "4", "5", "7", "8", "0")) {
                assertEquals(h, KeyLabels.hintStroke(h, fittedFace = true), KeyLabels.hintStroke(h, true, area), 0f)
                assertEquals(h, KeyLabels.hintScaleX(h, fittedFace = true), KeyLabels.hintScaleX(h, true, area), 0f)
            }
        }
        // The letters' 50 px caps one-handed, against the docked keyboard's: within a pixel of Gboard's
        // 0.866 on the 53 px "i" (the face's 0.42 rule alone drew 0.88: 3-5% more ink than Gboard's).
        val letters = KeyLabels.charLetterScale(KeyArea.ONE_HANDED) * OneHandedGeometry.LAYOUT_WIDTH_FRACTION
        assertEquals(0.866f, letters, 1f / 53f)
        assert(letters < 0.42f * 105f / 50f) { "$letters" }
        // A pixel higher; the bottom row's punctuation back down to the docked rule's height.
        assertEquals(-1f, KeyLabels.charLabelDy(KeyArea.ONE_HANDED), 0f)
        // The symbols page's vector digits get the text digits' lift once, from drawCharKey, and their own
        // pixel on top for those digits' whole-pixel baselines: 2 px in all, never a third from the lift twice.
        assertEquals(-1f, KeyLabels.vectorDigitDy(KeyArea.ONE_HANDED), 0f)
        assert(KeyLabels.bottomSymbolDy(KeyArea.ONE_HANDED) in 1f..2f)
        assert(KeyLabels.periodWeight(KeyArea.ONE_HANDED) < 0f)
    }

    @Test
    fun oneHandedHintsAndLettersTakeTheirOwnCorrections() {
        val oh = KeyArea.ONE_HANDED
        // Shrunk, "r", "k", "h" and "c" sat 1.5 px right of Gboard's; the other letters stay.
        for (l in listOf("r", "k", "h", "c")) assert(KeyLabels.charLetterDx(l, oh, fittedFace = true) in -2f..-1f) { l }
        // r10 panel_onehanded, both themes: "o" and "n" a pixel left (rendered: exactly a pixel each).
        for (l in listOf("o", "n")) assertEquals(l, -1f, KeyLabels.charLetterDx(l, oh, fittedFace = true), 0f)
        // Measured with the bundled face: Gboard's own face takes none of the r10 moves (r09's stay as they were).
        for (l in listOf("o", "n")) assertEquals(l, 0f, KeyLabels.charLetterDx(l, oh, fittedFace = false), 0f)
        assertEquals(-2f, KeyLabels.charLetterDx("k", oh, fittedFace = false), 0f)
        for (l in listOf("q", "e", "b", "R", "K", "O", "N")) assertEquals(l, 0f, KeyLabels.charLetterDx(l, oh, fittedFace = true), 0f)
        // The small 8 drew 1.16x Gboard's ink with its docked outline, the 5 1.07x, the 0 0.97x.
        assertEquals(0f, KeyLabels.hintStroke("8", true, oh), 0f)
        assert(KeyLabels.hintScaleX("8", true, oh) < KeyLabels.hintScaleX("8", fittedFace = true))
        assert(KeyLabels.hintScaleX("5", true, oh) < 1f)
        assert(KeyLabels.hintStroke("0", true, oh) > 0f)
        for (h in listOf("1", "3", "4", "7")) {
            assertEquals(h, KeyLabels.hintStroke(h, fittedFace = true), KeyLabels.hintStroke(h, true, oh), 0f)
            assertEquals(h, KeyLabels.hintScaleX(h, fittedFace = true), KeyLabels.hintScaleX(h, true, oh), 0f)
        }
        // Gboard's own face takes none of it.
        for (h in listOf("5", "8", "0")) {
            assertEquals(h, 0f, KeyLabels.hintStroke(h, false, oh), 0f)
            assertEquals(h, 1f, KeyLabels.hintScaleX(h, false, oh), 0f)
        }
    }

    @Test
    fun underscoreIsDrawnTallerNotOutlinedOnDark() {
        // r09 symbols, dark: outlined 0.2 px the device drew the bar a pixel taller each side with 1.05x
        // Gboard's ink; a fill a little taller draws Gboard's box with its ink, and a pixel right of the
        // fitted bar it lands on Gboard's 362-394 in both themes.
        assertEquals(0f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.UNDERSCORE, dark = true), 0f)
        assertEquals(0f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.UNDERSCORE, dark = false), 0f)
        assertEquals(1f, KeyLabels.underscoreScaleY(dark = false), 0f)
        assert(KeyLabels.underscoreScaleY(dark = true) in 1.01f..1.08f)
        assertEquals(1f, KeyLabels.UNDERSCORE_DX, 0f)
    }

    @Test
    fun singleSymbolsSitOnGboardsInk() {
        // r09 symbols: "*" a pixel left sat 1-2 px left of Gboard's, so it takes no shift; the other
        // glyphs of the table keep theirs.
        assertEquals(0f, KeyLabels.symbolsGlyphDx("*"), 0f)
        assertEquals(1f, KeyLabels.symbolsGlyphDx("§"), 0f)
        assertEquals(-1f, KeyLabels.symbolsGlyphDx("/"), 0f)
        assertEquals(1f, KeyLabels.glyphDy("°"), 0f)
        // r10's "§" on the cap-centred baseline was further from Gboard's than r09's a pixel lower: back to r09.
        assertEquals(1f, KeyLabels.glyphDy("§"), 0f)
        // The pads' vector 2 is its plain fit again (r10's shrink moved it away from Gboard's), outlined on dark only.
        assertEquals(0f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.PAD_DIGIT_2, dark = false), 0f)
        assertEquals(0.39f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.PAD_DIGIT_2, dark = true), 0f)
    }

    @Test
    fun phonePadVectorDigitsMoveTowardGboardsInkInQuarterPixels() {
        // r14c-r16c rest_phone: the 2 and 7 sat left of Gboard's ink, the 6 and 9 right; each moves in
        // quarter pixels only as far as no edge at thresholds 30, 60 or 100 widens in either theme.
        assertEquals(0.5f, KeyLabels.phoneVectorDigitDx(KeyGlyphs.Glyph.PAD_DIGIT_2), 0f)
        assertEquals(-0.25f, KeyLabels.phoneVectorDigitDx(KeyGlyphs.Glyph.PAD_DIGIT_6), 0f)
        assertEquals(0.25f, KeyLabels.phoneVectorDigitDx(KeyGlyphs.Glyph.PAD_DIGIT_7), 0f)
        assertEquals(-0.25f, KeyLabels.phoneVectorDigitDx(KeyGlyphs.Glyph.PAD_DIGIT_9), 0f)
        // Every nudge is a whole number of quarter pixels and under a pixel.
        for (g in listOf(KeyGlyphs.Glyph.PAD_DIGIT_2, KeyGlyphs.Glyph.PAD_DIGIT_6, KeyGlyphs.Glyph.PAD_DIGIT_7, KeyGlyphs.Glyph.PAD_DIGIT_9)) {
            val dx = KeyLabels.phoneVectorDigitDx(g)
            assertEquals(g.name, 0f, (dx * 4f) % 1f, 0f)
            assert(kotlin.math.abs(dx) < 1f)
        }
        // The letters page's and symbols page's vector digits are not phone pad digits and take none.
        assertEquals(0f, KeyLabels.phoneVectorDigitDx(KeyGlyphs.Glyph.DIGIT_2), 0f)
        assertEquals(0f, KeyLabels.phoneVectorDigitDx(KeyGlyphs.Glyph.DIGIT_9), 0f)
    }

    @Test
    fun urlSlashIsAPixelHigherDockedOnly() {
        // r10 rest_url, both themes: the bottom row's "/" a pixel up lands on Gboard's (difference 81% lower).
        assertEquals(-1f, KeyLabels.bottomSymbolShiftDy("/", KeyArea.DOCKED, fittedFace = true), 0f)
        // Only docked was measured; Gboard's own face needs none; the other bottom-row symbols stay.
        assertEquals(0f, KeyLabels.bottomSymbolShiftDy("/", KeyArea.ONE_HANDED, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.bottomSymbolShiftDy("/", KeyArea.FLOATING, fittedFace = true), 0f)
        assertEquals(0f, KeyLabels.bottomSymbolShiftDy("/", KeyArea.DOCKED, fittedFace = false), 0f)
        for (l in listOf("@", "<", ">")) assertEquals(l, 0f, KeyLabels.bottomSymbolShiftDy(l, KeyArea.DOCKED, fittedFace = true), 0f)
        // Its size is the other bottom-row symbols' again (r10's 41/40 larger "/" was further from Gboard's).
        assertEquals(KeyLabels.BOTTOM_SYMBOL_SCALE, KeyLabels.bottomSymbolScale("/"), 0f)
    }

    /**
     * The bottom row's comma, period and URL "/" moves ([KeyLabels.bottomPunctuationDx],
     * [KeyLabels.bottomPunctuationDy], [KeyLabels.bottomSymbolShiftDy]) hold on the symbols page too, not
     * only on the letters page where they were measured: Gboard draws these keys pixel-identically on both
     * pages (r10 rest_text against symbols, docked, both themes: comma and period, difference 0), and so
     * does Frog, its keys having the same faces there (below) and the same label sizes (the same
     * middle-row face). Robolectric renders, both themes: the floating card's comma and period and the
     * URL field's "/" are pixel-identical on the two pages; only the page key and the emoji/1234 key
     * differ. Limited to the letters page, the glyphs would jump on a page switch where Gboard's do not.
     */
    @Test
    fun bottomRowMovesHoldOnTheSymbolsPage() {
        fun faces(m: KeyboardMetrics, width: Int, field: FieldKind, labels: List<String>) {
            val letters = Layouts.letters(field, numberRow = false)
            val symbols = Layouts.symbols(field)
            val a = KeyboardGeometry.layout(letters, width, m, KeyboardGeometry.referenceWeights(letters, letters))
            val b = KeyboardGeometry.layout(symbols, width, m, KeyboardGeometry.referenceWeights(symbols, letters))
            assertEquals(a.rows[a.rows.size / 2][0].face.bottom - a.rows[a.rows.size / 2][0].face.top,
                b.rows[b.rows.size / 2][0].face.bottom - b.rows[b.rows.size / 2][0].face.top, 0f)
            for (l in labels) {
                val i = letters.rows.last().indexOfFirst { it.type == KeyType.CHAR && it.text == l }
                val j = symbols.rows.last().indexOfFirst { it.type == KeyType.CHAR && it.text == l }
                assertTrue("$field $l", i >= 0 && j >= 0)
                assertEquals("$field $l", a.rows.last()[i].face, b.rows.last()[j].face)
            }
        }
        faces(KeyboardMetrics.forScreen(3f, 360f, 804f, 360f), 1080, FieldKind.URL, listOf("/", "."))
        faces(KeyboardMetrics.forScreen(3f, 360f, 804f, 360f), 1080, FieldKind.TEXT, listOf(",", "."))
        faces(FloatingGeometry.metrics(3f, 360f, 804f), 717, FieldKind.TEXT, listOf(",", "."))
        // Neither move takes a page: the same key draws the same glyph on both.
        assertEquals(-1f, KeyLabels.bottomSymbolShiftDy("/", KeyArea.DOCKED, fittedFace = true), 0f)
        assertEquals(2f * KeyLabels.FLOATING_PX, KeyLabels.bottomPunctuationDy(",", KeyArea.FLOATING, fittedFace = true), 1e-6f)
    }

    @Test
    fun equalsIsTwoVectorBarsWithTheBundledFaceOnly() {
        // r10 symbols2: the bundled face's "=" is 29.5 px wide with its bars 12.6 px apart, Gboard's 30.6 and
        // 14.6. Rendered, the vector's edges land within 0.05 px of Gboard's light, 0.1 px dark (28348 -> 811 light).
        assertTrue(KeyLabels.vectorEquals(pad = false, fittedFace = true))
        assertFalse(KeyLabels.vectorEquals(pad = true, fittedFace = true))
        assertFalse(KeyLabels.vectorEquals(pad = false, fittedFace = false))
        // Gboard's dark bars are a quarter pixel heavier all round, as its other dark text ink.
        assertEquals(KeyLabels.EQUALS_DARK_WEIGHT, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.EQUALS, dark = true), 0f)
        assertTrue(KeyLabels.EQUALS_DARK_WEIGHT in 0.2f..0.4f)
        assertEquals(0f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.EQUALS, dark = false), 0f)
    }
}
