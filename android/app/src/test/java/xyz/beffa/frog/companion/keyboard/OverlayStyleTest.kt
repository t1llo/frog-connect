package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The long-press panel's shape against Gboard's at 1080 px wide: a 420 x 300 px accent panel with
 * 91 px corners and a 120 px round selection (the capture device is 480 dpi, 360 dp).
 */
class OverlayStyleTest {

    private val ref = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)

    private fun near(expected: Float, actual: Float, tolerance: Float, what: String) =
        assertTrue("$what: expected $expected ±$tolerance, was $actual", abs(expected - actual) <= tolerance)

    /** Gboard's "e" panel: 3 and five accents, two rows of three, above the key. */
    private fun accentPanel(density: Float): MoreKeysPanel = MoreKeysPanel().apply {
        layout(6, keyCenterX = 271f, keyTop = 1000f, boardWidth = 1080f, minTop = -1000f, metrics = MoreKeysMetrics.forDensity(density))
    }

    /**
     * Where a rounded rectangle with whole-pixel edges and corner [radius] first covers half of a
     * pixel, counted in from its straight side, in the pixel row [depth] rows in from its top or
     * bottom edge (8 x 8 samples per pixel, as the captures were measured).
     */
    private fun cornerInset(radius: Float, depth: Int): Int {
        for (x in 0 until 200) {
            var inside = 0
            for (i in 0 until 8) for (j in 0 until 8) {
                val px = x + (i + 0.5f) / 8f
                val py = depth + (j + 0.5f) / 8f
                val dx = radius - px
                val dy = radius - py
                if (px >= radius || py >= radius || dx * dx + dy * dy <= radius * radius) inside++
            }
            if (inside >= 32) return x
        }
        return -1
    }

    @Test fun panelCornersMatchGboard() {
        // Gboard 15.1 (r06 accent_e and accent_period, light and dark alike): the fill starts 66, 55 and
        // 37 px in from the straight side 3, 7 and 17 px in from the top or bottom edge of the "e"
        // panel, and 59, 48 and 31 px in on the period panel.
        val accent = accentPanel(3f)
        assertEquals(300f, accent.bottom - accent.top, 0.5f)
        assertEquals(91f, accent.cornerRadius, 0.01f)
        val period = MoreKeysPanel().apply {
            layout(16, keyCenterX = 859f, keyTop = 2125f, boardWidth = 1080f, minTop = -1000f, metrics = MoreKeysMetrics.forDensity(3f))
        }
        assertEquals(82f, period.cornerRadius, 0.01f)
        for ((panel, insets) in listOf(accent to listOf(66, 55, 37), period to listOf(59, 48, 31))) {
            for ((k, depth) in listOf(3, 7, 17).withIndex()) {
                val inset = cornerInset(panel.cornerRadius, depth)
                assertTrue("inset at depth $depth of a ${panel.cornerRadius} px corner: $inset, Gboard ${insets[k]}", abs(inset - insets[k]) <= 1)
            }
        }
        // The old fixed 81 px radius was 6 px short on the "e" panel.
        assertTrue(cornerInset(81f, 3) < 66 - 1)
    }

    @Test fun cornersAreConcentricWithTheCornerCells() {
        // Half a cell, the padding and a third of a dp, in pixels at any density.
        assertEquals(60f + 30f + 1f, MoreKeysStyle.panelRadius(300f, cellHeight = 120f, padding = 30f, extra = 1f), 0f)
        val pixel = MoreKeysMetrics.forDensity(2.625f)
        val panel = MoreKeysPanel().apply {
            layout(6, keyCenterX = 271f, keyTop = 1000f, boardWidth = 1080f, minTop = -1000f, metrics = pixel)
        }
        assertEquals((20f + 10f + 1f / 3f) * 2.625f, panel.cornerRadius, 0.01f)
    }

    @Test fun shortPanelsBecomePills() {
        assertEquals(50f, MoreKeysStyle.panelRadius(100f, cellHeight = 120f, padding = 30f, extra = 1f), 0f)
        // A one-row panel (120 px cells + padding) is a pill: its 91 px corners are capped at half its height.
        val oneRow = MoreKeysPanel().apply {
            layout(3, keyCenterX = 540f, keyTop = 1000f, boardWidth = 1080f, minTop = -1000f, metrics = MoreKeysMetrics.forDensity(3f))
        }
        val h = oneRow.bottom - oneRow.top
        assertEquals(180f, h, 0.5f)
        assertEquals(90f, oneRow.cornerRadius, 0.01f)
    }

    @Test fun selectionIsACircleAsWideAsACell() {
        val panel = accentPanel(3f)
        val d = MoreKeysStyle.highlightDiameter(panel.cellWidth, panel.cellHeight)
        near(120f, d, 3f, "selection diameter")
        // The cell pitch: neighbouring cells start one diameter apart.
        assertEquals(d, abs(panel.cellLeft(1) - panel.cellLeft(0)), 0.5f)
        assertEquals(80f, MoreKeysStyle.highlightDiameter(80f, 120f), 0f)
    }

    @Test fun panelPopsInLikeGboards() {
        // Gboard's "e" panel (r07c rec_accent_cursor), its selection circle's diameter over the full
        // 119 px: 0.44, 0.62, 0.97 and full in light frames 0, 24, 46 and 64 ms after its first; 0.65 at
        // 27 and 0.97 at 52 ms in dark. Alpha grows on the same curve (r06: 0.40, 0.6, 0.94, 1).
        near(0.43f, MoreKeysStyle.popInScale(0), 0.01f, "first frame")
        near(0.4f, MoreKeysStyle.popInAlpha(0), 0.01f, "alpha in the first frame")
        near(0.62f, MoreKeysStyle.popInScale(24), 0.02f, "scale at 24 ms")
        near(0.65f, MoreKeysStyle.popInScale(27), 0.02f, "scale at 27 ms")
        near(0.966f, MoreKeysStyle.popInScale(46), 0.02f, "scale at 46 ms")
        near(0.967f, MoreKeysStyle.popInScale(52), 0.025f, "scale at 52 ms")
        near(0.6f, MoreKeysStyle.popInAlpha(24), 0.05f, "alpha at 24 ms")
        near(0.94f, MoreKeysStyle.popInAlpha(48), 0.03f, "alpha at 48 ms")
        // The brief's window: about 0.6 at 20 to 25 ms, about 0.95 at 45 to 55 ms, full by 65 ms.
        for (t in 20L..25L) near(0.6f, MoreKeysStyle.popInScale(t), 0.035f, "scale at $t ms")
        for (t in 45L..55L) near(0.965f, MoreKeysStyle.popInScale(t), 0.03f, "scale at $t ms")
        assertTrue(MoreKeysStyle.POP_IN_MS <= 65L)
        // At 60 Hz Frog's frames come 16.7, 33.3, 50 and 66.7 ms after the first: full in the fourth.
        near(0.543f, MoreKeysStyle.popInScale(17), 0.01f, "scale one frame in")
        near(0.763f, MoreKeysStyle.popInScale(33), 0.015f, "scale two frames in")
        near(0.979f, MoreKeysStyle.popInScale(50), 0.01f, "scale three frames in")
        assertEquals(1f, MoreKeysStyle.popInScale(67), 0f)
        assertEquals(1f, MoreKeysStyle.popInScale(MoreKeysStyle.POP_IN_MS), 0f)
        assertEquals(1f, MoreKeysStyle.popInScale(500), 0f)
        assertEquals(1f, MoreKeysStyle.popInAlpha(MoreKeysStyle.POP_IN_MS), 0f)
        // Scale and alpha grow on the same curve, steadily: never backwards, and every frame moves.
        var last = -1f
        for (t in 0L..MoreKeysStyle.POP_IN_MS) {
            val p = MoreKeysStyle.popInProgress(t)
            assertTrue("progress at $t ms", p > last)
            last = p
        }
    }

    @Test fun thePopInEasingIsTheCubicBezier() {
        // Ends and a straight line.
        assertEquals(0f, MoreKeysStyle.cubicBezier(0f, 0.55f, 0.6f, 0.5f, 1f), 0f)
        assertEquals(1f, MoreKeysStyle.cubicBezier(1f, 0.55f, 0.6f, 0.5f, 1f), 0f)
        for (x in listOf(0.1f, 0.37f, 0.8f)) assertEquals(x, MoreKeysStyle.cubicBezier(x, 1f / 3f, 1f / 3f, 2f / 3f, 2f / 3f), 0.001f)
        // CSS "ease-out" (0, 0, 0.58, 1) at x = 0.5 is about 0.684.
        assertEquals(0.684f, MoreKeysStyle.cubicBezier(0.5f, 0f, 0f, 0.58f, 1f), 0.005f)
    }

    @Test fun thePanelPopsInFromThePressedKeysTopCentre() {
        // Gboard's selection circle centre runs 1624, 1604, 1567 and 1563 px at 0.43, 0.62, 0.95 and full
        // size: on the line from the full panel's to the "e" key's top centre (271, 1671).
        val panel = MoreKeysPanel().apply {
            layout(6, keyCenterX = 271f, keyTop = 1671f, boardWidth = 1080f, minTop = -1000f, metrics = MoreKeysMetrics.forDensity(3f))
        }
        assertEquals(271f, panel.pivotX, 0f)
        assertEquals(1671f, panel.pivotY, 0f)
        val circleY = panel.cellCenterY(0)
        near(1563f, circleY, 1.5f, "circle centre at full size")
        for ((scale, gboard) in listOf(0.433f to 1624f, 0.617f to 1604f, 0.95f to 1567f)) {
            near(gboard, panel.pivotY + (circleY - panel.pivotY) * scale, 2f, "circle centre at $scale")
        }
        // An edge key pops its panel in from the key, not from the panel's (shifted) centre.
        val edge = MoreKeysPanel().apply {
            layout(8, keyCenterX = 113f, keyTop = 1822f, boardWidth = 1080f, minTop = -1000f, metrics = MoreKeysMetrics.forDensity(3f))
        }
        assertEquals(113f, edge.pivotX, 0f)
        assertTrue(edge.pivotX < (edge.left + edge.right) / 2f)
    }

    @Test fun panelSitsWhereGboardsDoes() {
        // Gboard's "e" panel covers rows 1353..1652. Frog's r02 panel ended at 1651 with the 19.5 px
        // gap, so its "e" face top is at 1670.5; the 17.5 px gap puts the edges where Gboard's are.
        val panel = MoreKeysPanel().apply {
            layout(6, keyCenterX = 271f, keyTop = 1670.5f, boardWidth = 1080f, minTop = -1000f, metrics = MoreKeysMetrics.forDensity(3f))
        }
        near(1653f, panel.bottom, 0.5f, "panel bottom")
        near(1353f, panel.top, 0.5f, "panel top")
    }

    @Test fun selectionEnlargesItsGlyphAndTheDefaultCellKeepsItsLook() {
        // A selected "3" or "é" is 62 px tall against 49 unselected.
        near(62f / 49f, MoreKeysStyle.SELECTED_GLYPH_SCALE, 0.02f, "selected glyph scale")
        // Default selected: only it is enlarged, in the selection ink.
        assertTrue(MoreKeysStyle.isEnlarged(0, selected = 0))
        assertTrue(MoreKeysStyle.usesAccentInk(0, selected = 0))
        assertTrue(!MoreKeysStyle.isEnlarged(2, selected = 0))
        // "é" selected: it is enlarged in the panel ink, and "3" keeps its selection-ink look without the
        // circle (navy on Gboard's light panel, r03 frames 11-14).
        assertTrue(MoreKeysStyle.isEnlarged(2, selected = 2))
        assertTrue(!MoreKeysStyle.usesAccentInk(2, selected = 2))
        assertTrue(MoreKeysStyle.isEnlarged(0, selected = 2))
        assertTrue(MoreKeysStyle.usesAccentInk(0, selected = 2))
        assertTrue(!MoreKeysStyle.isEnlarged(1, selected = 2))
    }

    @Test fun withNothingSelectedTheDefaultCellStaysVisible() {
        // Past the slide allowance lifting types nothing: no cell is enlarged or drawn in the selection
        // ink, so the default digit does not vanish.
        for (i in 0 until 6) {
            assertTrue("cell $i enlarged", !MoreKeysStyle.isEnlarged(i, selected = -1))
            assertTrue("cell $i on-accent", !MoreKeysStyle.usesAccentInk(i, selected = -1))
        }
    }

    @Test fun thePopInStartsOnTheFirstDrawnFrame() {
        // However late the first frame is drawn after the long-press, it shows the pop-in's start.
        val first = MoreKeysStyle.popInElapsed(0L, MoreKeysStyle.POP_IN_NOT_DRAWN, now = 5_016L, frameMs = 17L)
        assertEquals(0L, first)
        near(MoreKeysStyle.POP_IN_FROM_SCALE, MoreKeysStyle.popInScale(first), 0.001f, "first frame scale")
        // Later frames on time run on the frame clock.
        val next = MoreKeysStyle.popInElapsed(first, lastFrame = 5_016L, now = 5_033L, frameMs = 17L)
        assertEquals(17L, next)
        near(0.62f, MoreKeysStyle.popInScale(next + 7L), 0.02f, "scale 24 ms after the first frame")
    }

    @Test fun widePanelGlyphsAreSmaller() {
        // Gboard's period panel: "&" 43 px, "%" 42, "?" 42, "(" 54 tall against 49, 49, 48 and 60 at the accent size.
        for ((gboard, full) in listOf(43f to 49f, 42f to 49f, 42f to 48f, 54f to 60f)) {
            near(gboard, full * MoreKeysStyle.glyphScale(wide = true), 1.5f, "wide glyph of $full px")
        }
        assertEquals(1f, MoreKeysStyle.glyphScale(wide = false), 0f)
    }

    @Test fun panelGlyphsAreALittleSmallerThanKeyLetters() {
        // 47 px caps against the key's 50 at 1080 px.
        assertEquals(47f, ref.glyph(MoreKeysStyle.GLYPH_CAP_DP), 0.01f)
        assertTrue(MoreKeysStyle.TEXT_CHOICE_SCALE < 1f)
    }

    private val ink = 0xFF1B1C1F.toInt()
    private val navy = 0xFF001945.toInt()

    private val gboardInks = OverlayStyle.choiceInks(
        panel = 0xFFFFFFFF.toInt(), ink = ink, circle = 0xFFB0C6FF.toInt(), circleInk = navy, gboardScheme = true,
    )

    @Test fun selectionUsesTheEnterKeyColoursAndTheDefaultStaysVisible() {
        // Gboard, both themes: a #B0C6FF circle (the Enter key's fill) with the default "3" in #001945.
        assertEquals(navy, OverlayStyle.cellInk(0, selected = 0, ink = ink, inks = gboardInks))
        assertEquals(ink, OverlayStyle.cellInk(2, selected = 0, ink = ink, inks = gboardInks))
        // After sliding to "é" (r03 rec_accent_cursor, light): "é" in the panel ink on the circle, the "3"
        // still navy, which shows on the white panel (Frog's white on-accent ink used to vanish there).
        assertEquals(ink, OverlayStyle.cellInk(2, selected = 2, ink = ink, inks = gboardInks))
        assertEquals(navy, OverlayStyle.cellInk(0, selected = 2, ink = ink, inks = gboardInks))
        for (i in 0 until 6) assertEquals(ink, OverlayStyle.cellInk(i, selected = -1, ink = ink, inks = gboardInks))
    }

    @Test fun gboardsSchemeKeepsItsExactRolesInTheDarkToo() {
        // r03 rec_accent_cursor dark: the "3" left behind stays navy on the dark panel and "é" is drawn in
        // the light panel ink on the #B0C6FF circle, faint as both are on Gboard.
        val light = 0xFFE2E2E9.toInt()
        val dark = OverlayStyle.choiceInks(panel = 0xFF33343A.toInt(), ink = light, circle = 0xFFB0C6FF.toInt(), circleInk = navy, gboardScheme = true)
        assertEquals(navy, OverlayStyle.cellInk(0, selected = 2, ink = light, inks = dark))
        assertEquals(light, OverlayStyle.cellInk(2, selected = 2, ink = light, inks = dark))
        assertEquals(navy, OverlayStyle.cellInk(0, selected = 0, ink = light, inks = dark))
    }

    @Test fun otherPalettesFallBackWhereTheEnterInkWouldVanish() {
        // Default light: a white panel, #0B57D0 circle with white ink. The "3" left behind would be
        // white-on-white, so it takes the panel ink; "é" on the blue circle takes the white Enter ink.
        val white = 0xFFFFFFFF.toInt()
        val grey = 0xFF1F1F1F.toInt()
        val inks = OverlayStyle.choiceInks(panel = white, ink = grey, circle = 0xFF0B57D0.toInt(), circleInk = white, gboardScheme = false)
        assertEquals(white, OverlayStyle.cellInk(0, selected = 0, ink = grey, inks = inks))
        assertEquals(grey, OverlayStyle.cellInk(0, selected = 2, ink = grey, inks = inks))
        assertEquals(white, OverlayStyle.cellInk(2, selected = 2, ink = grey, inks = inks))
        assertEquals(grey, OverlayStyle.cellInk(1, selected = 2, ink = grey, inks = inks))
        // Where Gboard's roles read, a palette keeps them.
        val clean = OverlayStyle.choiceInks(panel = white, ink = ink, circle = 0xFFB0C6FF.toInt(), circleInk = navy, gboardScheme = false)
        assertEquals(navy, clean.leftBehind)
        assertEquals(ink, clean.selected)
    }

    @Test fun everyPaletteKeepsPanelGlyphsLegible() {
        // Every shipped palette but Gboard's own scheme (Clean, Dynamic Color, which keeps Gboard's faint
        // dark pairing), light and dark, and the solid recipe My themes use: the default cell on its
        // circle, the default left behind on the panel and any other selected cell on the circle read at
        // 3:1 or better, or at least as well as the palette's own labels there (Green's white letters on
        // its #56A95A keys are 2.9:1).
        val customs = listOf(
            MyTheme(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF202020.toInt()),
            MyTheme(0xFFF2F2F2.toInt(), 0xFFFFFFFF.toInt(), 0xFF3050C0.toInt()),
            MyTheme(0xFFF2F2F2.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD54F.toInt()),
            MyTheme(0xFF101010.toInt(), 0xFF202020.toInt(), 0xFFE0E0E0.toInt()),
            MyTheme(0xFF101010.toInt(), 0xFF202020.toInt(), 0xFF303A60.toInt()),
        )
        val fixed = KeyboardThemeStyle.entries.filter { it != KeyboardThemeStyle.DYNAMIC && it != KeyboardThemeStyle.CLEAN && !it.isMine }
        val palettes = fixed.flatMap { style -> listOf(false, true).map { dark -> "$style dark=$dark" to KeyboardPalettes.fixedPalette(style, dark) } } +
            customs.map { "custom $it" to KeyboardPalettes.customPalette(it) }
        for ((name, p) in palettes) {
            val inks = OverlayStyle.choiceInks(p.key, p.ink, p.enterKey, p.onEnterKey, gboardScheme = false)
            fun legible(what: String, fg: Int, bg: Int, label: Int) {
                val c = OverlayStyle.contrast(fg, bg)
                val floor = minOf(OverlayStyle.MIN_CHOICE_CONTRAST, OverlayStyle.contrast(label, bg))
                assertTrue("$name: $what at $c:1", c >= floor)
            }
            legible("default on the circle", inks.onCircle, p.enterKey, p.onEnterKey)
            legible("default left behind", inks.leftBehind, p.key, p.ink)
            legible("selected on the circle", inks.selected, p.enterKey, p.onEnterKey)
            // And no glyph is ever drawn in its own background's colour.
            assertTrue("$name: left behind", OverlayStyle.contrast(inks.leftBehind, p.key) >= 2f)
            assertTrue("$name: selected", OverlayStyle.contrast(inks.selected, p.enterKey) >= 2f)
        }
    }

    @Test fun contrastIsWcags() {
        assertEquals(21f, OverlayStyle.contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01f)
        assertEquals(1f, OverlayStyle.contrast(0xFF777777.toInt(), 0xFF777777.toInt()), 0.001f)
        // #767676 on white is the classic 4.54:1.
        assertEquals(4.54f, OverlayStyle.contrast(0xFF767676.toInt(), 0xFFFFFFFF.toInt()), 0.01f)
    }

    @Test fun panelShadowIsGboardsTwoLayers() {
        // Fitted to Gboard's accent and punctuation panels and its bubbles, both themes (3 px per dp).
        assertEquals(4.7f, ref.glyph(OverlayStyle.SHADOW_KEY_RADIUS_DP), 0.1f)
        assertEquals(0.8f, ref.glyph(OverlayStyle.SHADOW_KEY_DY_DP), 0.1f)
        assertEquals(0f, OverlayStyle.SHADOW_KEY_DX_DP)
        assertEquals(20, OverlayStyle.SHADOW_KEY_ALPHA)
        assertEquals(14.9f, ref.glyph(OverlayStyle.SHADOW_AMBIENT_RADIUS_DP), 0.1f)
        assertEquals(46, OverlayStyle.SHADOW_AMBIENT_ALPHA)
        // r11 accent_e, light (strip 237 in green), the "e" panel centred at (271, 1503) on a 1080 px
        // screen: straight under its bottom edge 192, 207 at +6, 218 at +12, 226 at +17, back by +33.
        val e = EdgeShadow(centreX = 271f, centreY = 1_503f)
        near(192f, 237f * e.below(0.5f), 3f, "light strip right under the panel")
        near(207f, 237f * e.below(6.5f), 3f, "light strip 6 px under the panel")
        near(218f, 237f * e.below(12.5f), 3f, "light strip 12 px under the panel")
        near(226f, 237f * e.below(17.5f), 3f, "light strip 17 px under the panel")
        near(237f, 237f * e.below(33.5f), 1f, "light strip 33 px under the panel")
        // 227 just above it (the old layers gave 230), dark 25 under the edge on 30.
        near(227f, 237f * e.above(0.5f), 2f, "light strip just above the panel")
        near(25f, 30f * e.below(0.5f), 1f, "dark strip right under the panel")
        // Gboard's shadow leans left under this panel, left of the screen's centre: 208 just left of it and
        // 216 just right. The old layers, cast straight down, read 211 and 210.
        val left = 237f * e.beside(0.5f, right = false)
        val right = 237f * e.beside(0.5f, right = true)
        near(208f, left, 4f, "light strip just left of the panel")
        near(216f, right, 4f, "light strip just right of the panel")
        near(216f - 208f, right - left, 1.5f, "how much darker the left side is")
    }

    @Test fun theAmbientShadowFallsAwayFromALightAtTheScreensTopCentre() {
        // The ambient layer's best shift at four places on Gboard, each fitted on its own with the old
        // blurs (r11, 1080 x 2412 px): "e" panel (271, 1503) 2.4 px left, 13.2 down; "q" bubble (81, 1572)
        // 3.8 left, 13.8 down; "g" bubble (538.5, 1723) none, 15.1 down; punctuation panel (604, 1975)
        // 17.2 down. The joint fit's wider blur takes about 1.4 px off every drop, in proportion.
        near(-2.4f, OverlayStyle.shadowLightDx(271f, 1_080f), 0.4f, "e panel dx")
        near(-3.8f, OverlayStyle.shadowLightDx(81f, 1_080f), 0.4f, "q bubble dx")
        near(0f, OverlayStyle.shadowLightDx(538.5f, 1_080f), 0.1f, "g bubble dx")
        near(13.2f - 1.4f, OverlayStyle.shadowLightDy(1_503f), 0.4f, "e panel dy")
        near(13.8f - 1.4f, OverlayStyle.shadowLightDy(1_572f), 0.4f, "q bubble dy")
        near(15.1f - 1.4f, OverlayStyle.shadowLightDy(1_723f), 0.4f, "g bubble dy")
        near(17.2f - 1.4f, OverlayStyle.shadowLightDy(1_975f), 0.4f, "punctuation panel dy")
        // Lower on the screen, a longer drop: the four fitted drops grow with the centre's height.
        near(13.2f / 17.2f, OverlayStyle.shadowLightDy(1_503f) / OverlayStyle.shadowLightDy(1_975f), 0.03f, "drop ratio")
        // Mirrored about the centre, and a shape right of it leans right.
        assertEquals(-OverlayStyle.shadowLightDx(271f, 1_080f), OverlayStyle.shadowLightDx(809f, 1_080f), 1e-4f)
        // A ratio of distances: the same place on a screen of 2.625 instead of 3 px per dp shifts in proportion.
        assertEquals(OverlayStyle.shadowLightDx(271f, 1_080f) * 0.875f, OverlayStyle.shadowLightDx(271f * 0.875f, 1_080f * 0.875f), 1e-4f)
    }

    @Test fun shadowExtentCoversTheMoveAndTheBlur() {
        val radius = ref.glyph(OverlayStyle.SHADOW_AMBIENT_RADIUS_DP)
        for ((dx, dy) in listOf(0f to 0f, -2.1f to 11.9f, 3.6f to 17f, -4.3f to 19f)) {
            val extent = OverlayStyle.shadowExtent(radius, dx, dy)
            assertTrue("extent $extent for ($dx, $dy)", extent >= abs(dx) + dy + 3f * OverlayStyle.blurSigma(radius))
        }
        // The "e" panel's ambient layer reaches about 33 px below it, as Gboard's does; the key layer far less.
        val e = OverlayStyle.shadowExtent(radius, OverlayStyle.shadowLightDx(271f, 1_080f), OverlayStyle.shadowLightDy(1_503f))
        assertTrue("e panel's reach $e", e >= 33f)
        val key = OverlayStyle.shadowExtent(
            ref.glyph(OverlayStyle.SHADOW_KEY_RADIUS_DP), ref.glyph(OverlayStyle.SHADOW_KEY_DX_DP), ref.glyph(OverlayStyle.SHADOW_KEY_DY_DP),
        )
        assertTrue(key < e)
    }

    /**
     * What is left of the background d px beyond a long straight edge of a panel centred at
     * ([centreX], [centreY]) on a 1080 px screen at 480 dpi, both layers blurred across that edge and
     * moved out from it (or in) by their offsets.
     */
    private inner class EdgeShadow(centreX: Float, centreY: Float) {
        private val kdx = ref.glyph(OverlayStyle.SHADOW_KEY_DX_DP)
        private val kdy = ref.glyph(OverlayStyle.SHADOW_KEY_DY_DP)
        private val adx = OverlayStyle.shadowLightDx(centreX, 1_080f)
        private val ady = OverlayStyle.shadowLightDy(centreY)
        private val ks = OverlayStyle.blurSigma(ref.glyph(OverlayStyle.SHADOW_KEY_RADIUS_DP))
        private val aS = OverlayStyle.blurSigma(ref.glyph(OverlayStyle.SHADOW_AMBIENT_RADIUS_DP))

        /** [kOut] and [aOut]: how far each layer is moved out past this edge. */
        private fun remaining(d: Float, kOut: Float, aOut: Float): Float =
            (1f - OverlayStyle.SHADOW_KEY_ALPHA / 255f * tail(d - kOut, ks)) *
                (1f - OverlayStyle.SHADOW_AMBIENT_ALPHA / 255f * tail(d - aOut, aS))

        fun below(d: Float) = remaining(d, kdy, ady)
        fun above(d: Float) = remaining(d, -kdy, -ady)
        fun beside(d: Float, right: Boolean) = if (right) remaining(d, kdx, adx) else remaining(d, -kdx, -adx)
    }

    /** Fraction of a Gaussian (sigma [s]) past [d]: a blurred edge's shadow [d] px beyond it. */
    private fun tail(d: Float, s: Float): Float {
        // Abramowitz-Stegun erf approximation, ample for a few levels of 255.
        val z = d / (s * kotlin.math.sqrt(2f))
        val t = 1f / (1f + 0.3275911f * abs(z))
        val y = 1f - (((((1.061405429f * t - 1.453152027f) * t) + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f) * t * kotlin.math.exp(-z * z)
        return 0.5f * (1f - if (z >= 0f) y else -y)
    }

    @Test fun nothingBehindALongPressPanelIsDimmed() {
        // Gboard 15.1 (accent_e, accent_period, rec_accent_cursor; both themes): the keys and the strip
        // behind the panel stay exactly as they were; only the panel and its own shadow are drawn.
        assertFalse(OverlayStyle.DIM_BEHIND)
        // The one exception is the long-pressed key itself, still held under the panel: its label fades.
        assertTrue(PreviewTiming.labelAlpha(press = 1f, underPreview = true) < 255)
        // Every other key keeps its label at full strength, the space bar during a cursor drag too.
        assertEquals(255, PreviewTiming.labelAlpha(press = -1f, underPreview = true))
        assertEquals(255, PreviewTiming.labelAlpha(press = 1f, underPreview = false))
    }

    @Test fun previewBubblesSitWhereGboardsDo() {
        // preview_q, preview_g (r04, both themes, 1080 px): Gboard's bubbles are 162 px across, centred
        // at (81.0, 1572.0) over "q" (face 13..105 x 1671..1792, centre 59 x 1731.5) and at
        // (538.5, 1723.1..1723.3) over "g" (face 492..585 x 1822..1943), their dots' centres 11.5 px
        // apart at 1631.2. Frog's at a 160 px rise sat 0.7-0.8 px higher.
        val d = ref.glyph(OverlayStyle.PREVIEW_DIAMETER_DP)
        assertEquals(162f, d, 0.01f)
        val rise = ref.glyph(OverlayStyle.PREVIEW_RISE_DP)
        near(81f, OverlayStyle.previewCentreX(59f, d, 1080f), 0.5f, "q bubble x (kept on screen)")
        near(1572f, 1731.5f - rise, 0.5f, "q bubble y")
        near(538.5f, OverlayStyle.previewCentreX(538.5f, d, 1080f), 0.5f, "g bubble x")
        near(1723.2f, 1882.5f - rise, 0.5f, "g bubble y")
        near(1631.2f, 1731.5f - rise + ref.glyph(OverlayStyle.PREVIEW_DOT_DY_DP), 0.5f, "q dots y")
        assertEquals(11.5f, ref.glyph(OverlayStyle.PREVIEW_DOT_STEP_DP), 0.01f)
        // The right edge keeps it on screen too ("p").
        assertEquals(999f, OverlayStyle.previewCentreX(1020f, d, 1080f), 0.01f)
    }

    @Test fun previewGlyphsAreCentredByTheirInkLikeGboards() {
        // rec_typing (r04): against Frog's advance-centred glyphs, Gboard's "r" sat 2.35 px left, "q"
        // 0.8 px right (preview_q, both themes), "t" 0.6 px right: it centres the ink. Frog Key Sans at
        // 1000 px: "r" advance 348, ink 64..336; "q" advance 579, ink 39..512. Key labels are 69.8 px
        // (50 px caps), previews 1.167 times that.
        val letterSize = 50f / 0.716f
        val scale = 1.167f
        fun dx(left: Float, right: Float, advance: Float): Float =
            OverlayStyle.previewGlyphDx(KeyLabels.inkCentreDx(left, right, advance) * letterSize / 1000f, scale)
        /** The ink's middle, relative to the bubble centre, of a glyph drawn centre-aligned there plus its dx. */
        fun inkMiddle(left: Float, right: Float, advance: Float): Float {
            val s = letterSize * scale / 1000f
            return dx(left, right, advance) - advance * s / 2f + (left + right) / 2f * s
        }
        assertEquals(0f, inkMiddle(64f, 336f, 348f), 0.01f)
        assertEquals(0f, inkMiddle(39f, 512f, 579f), 0.01f)
        near(-2.35f, dx(64f, 336f, 348f), 0.5f, "r")
        near(0.8f, dx(39f, 512f, 579f), 0.5f, "q")
    }

    @Test fun panelGlyphsSitWhereGboardsDo() {
        // Gboard's accent glyphs end 2 px, its punctuation 1 px above Frog's cap-centred rule (r03).
        assertEquals(-1.5f, ref.glyph(OverlayStyle.CHOICE_GLYPH_DY_DP), 0.01f)
    }

    /**
     * A fake frame clock for the long-press panel's close: frame callbacks posted before a frame run in
     * it, in order (Choreographer's animation callbacks), then the overlay draws if it was invalidated
     * or asked for the frame, as [KeyOverlay] does: after the lingering panel's last frame it posts a
     * frame callback that removes it and opens the strip's gate ([ChoiceCloseGate]). Returns, per frame,
     * whether the strip showed its new words and whether the panel was drawn.
     */
    private class CloseTimeline {
        val panel = PanelClose()
        val gate = ChoiceCloseGate()
        var now = 1_000L
        var panelOpen = true
        var overlayDirty = false
        var stripWords = "old"
        var rebuilds = 0
        private val callbacks = ArrayList<() -> Unit>()
        /** The service's rebuildStrip: held while the gate holds. */
        private fun rebuild() {
            if (gate.holds(now)) return
            rebuilds++
            stripWords = "new"
        }
        val strip: FrameCoalescer = FrameCoalescer(schedule = { callbacks += { strip.frame() } }, unschedule = {}, action = { rebuild() })
        val frames = ArrayList<Pair<String, Boolean>>()

        /**
         * The lift: the close starts (onChoicesClosing), then the choice is typed (the service asks for
         * the strip's refresh).
         */
        fun liftOnChoice() {
            panel.choiceTyped()
            overlayDirty = true
            gate.closing(now)
            strip.request()
        }

        /** KeyOverlay.finishClose: the panel goes, onChoicesClosed rebuilds the strip at once (runNow). */
        private fun finishClose() {
            panelOpen = false
            overlayDirty = true
            if (gate.release()) strip.runNow()
        }

        private var closePosted = false

        /** KeyOverlay.onDraw: a lingering frame is used up; after the last, the close's callback is posted once. */
        private fun draw() {
            if (panel.framesLeft != 0) panel.frame()
            if (!panel.isClosing) return
            if (panel.framesLeft != 0) {
                overlayDirty = true
            } else if (!closePosted) {
                closePosted = true
                callbacks += {
                    closePosted = false
                    finishClose()
                }
            }
        }

        fun frame() {
            now += 16L
            val due = ArrayList(callbacks)
            callbacks.clear()
            for (c in due) c()
            if (overlayDirty && panelOpen) {
                overlayDirty = false
                draw()
            }
            frames += stripWords to panelOpen
        }

        /** The overlay drawn outside the frame clock (before the next frame's callbacks run). */
        fun strayDraw() {
            if (panelOpen) draw()
            frames += stripWords to panelOpen
        }
    }

    @Test fun aTypedChoiceKeepsTheOldStripUnderThePanelAndChangesItInTheFrameThePanelGoes() {
        // Gboard 15.1 (r09 rec_accent_cursor, "é"): the commit's frame and the next show the panel over the
        // old strip; in the third the panel is gone and the new words show, in both themes.
        val t = CloseTimeline()
        t.frame()
        t.frame()
        t.liftOnChoice()
        repeat(5) { t.frame() }
        val stripChanged = t.frames.indexOfFirst { it.first == "new" }
        val panelGone = t.frames.indexOfFirst { !it.second }
        assertEquals(4, panelGone)
        assertEquals(panelGone, stripChanged)
        // Two frames of the panel over the old strip, never one with the panel over the new words.
        assertTrue(t.frames[2].second && t.frames[3].second)
        assertTrue(t.frames.none { it.first == "new" && it.second })
        // The refresh asked for at the commit was held, and the close rebuilt the strip exactly once.
        assertEquals(1, t.rebuilds)
        assertEquals(2, OverlayStyle.CLOSE_LINGER_FRAMES)
    }

    @Test fun aDrawAfterTheLastLingeringFrameKeepsThePanelAndLeavesTheStripToTheCloseCallback() {
        // A draw outside the frame clock after the panel's last lingering frame neither drops the panel
        // nor rebuilds the strip inside the draw: both still change together, in the close's frame.
        val t = CloseTimeline()
        t.frame()
        t.liftOnChoice()
        t.frame()
        t.frame()
        t.strayDraw()
        t.strayDraw()
        assertTrue(t.frames.takeLast(2).all { it.first == "old" && it.second })
        assertEquals(0, t.rebuilds)
        repeat(3) { t.frame() }
        val stripChanged = t.frames.indexOfFirst { it.first == "new" }
        val panelGone = t.frames.indexOfFirst { !it.second }
        assertEquals(panelGone, stripChanged)
        assertEquals(5, panelGone)
        assertTrue(t.frames.none { it.first == "new" && it.second })
        assertEquals(1, t.rebuilds)
    }

    @Test fun aClosingPanelCountsFramesAndCanBeReset() {
        val close = PanelClose()
        // An open panel is in every frame.
        assertTrue(close.frame())
        assertTrue(close.frame())
        close.choiceTyped()
        assertTrue(close.isClosing)
        // A second close while closing changes nothing.
        close.choiceTyped()
        assertTrue(close.frame())
        assertTrue(close.frame())
        assertFalse(close.frame())
        assertFalse(close.isClosing)
        // A new panel, or one closed at once, drops a pending close.
        close.choiceTyped()
        close.reset()
        assertFalse(close.isClosing)
        assertTrue(close.frame())
    }

    @Test fun previewLettersWithADescenderAreCentredByTheirInk() {
        // preview_g (r03): Gboard's "g" (62 px of ink: x-height and descender) spans 1691..1753 and its
        // "h" 1689..1751, in bubbles centred at 1722.5. With ink bounds relative to the baseline, at a
        // 92 px preview text size:
        val size = 92f
        val dy = ref.glyph(OverlayStyle.PREVIEW_INK_DY_DP)
        val shared = 29f
        val g = OverlayStyle.previewBaseline(shared, inkTop = -44f, inkBottom = 18f, textSize = size, dy = dy)
        near(1691f, 1722.5f + g - 44f, 2f, "g top")
        near(1753f, 1722.5f + g + 18f, 2f, "g bottom")
        assertEquals(OverlayStyle.inkCentredBaseline(-44f, 18f, dy), g, 0f)
        // Letters without a descender keep the shared baseline: "h" (which matches Gboard on it) and the
        // x-height letters (m, x, z, v; no capture shows Gboard lifting them), whose round or flat
        // bottoms overshoot the baseline by a pixel or two at most.
        assertEquals(shared, OverlayStyle.previewBaseline(shared, inkTop = -62f, inkBottom = 0f, textSize = size, dy = dy), 0f)
        assertEquals(shared, OverlayStyle.previewBaseline(shared, inkTop = -44f, inkBottom = 1f, textSize = size, dy = dy), 0f)
        assertEquals(shared, OverlayStyle.previewBaseline(shared, inkTop = -44f, inkBottom = 2f, textSize = size, dy = dy), 0f)
    }
}
