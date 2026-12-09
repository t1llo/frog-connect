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
        // Gboard's "e" panel (rec_accent_cursor), one stage per drawn frame in every run: light panel
        // tops 1511, 1464, 1364, 1350 (r12), 1472/1363/1351 (r11), 1471/1364/1350 (r10), 1463/1363/1351
        // (r09); dark widths 259..270, 402..406 and 420 px. Scaled about the "e" key's top (1671) from
        // its full top (1353), Frog's second and third stages land within those.
        val drop = 1_671f - 1_353f
        near(1_350f + 114.5f, 1_350f + drop * (1f - MoreKeysStyle.popInScale(1)), 8f, "second stage's top")
        near(1_350f + 13.5f, 1_350f + drop * (1f - MoreKeysStyle.popInScale(2)), 3f, "third stage's top")
        near(264.5f, 420f * MoreKeysStyle.popInScale(1), 6f, "second stage's dark width")
        near(404f, 420f * MoreKeysStyle.popInScale(2), 3f, "third stage's dark width")
        // The first stage as before (0.43 of the selection circle, r07c), alpha per stage as on the fill (r06).
        near(0.43f, MoreKeysStyle.popInScale(0), 0.01f, "first frame")
        assertEquals(listOf(0.4f, 0.6f, 0.94f, 1f), (0..MoreKeysStyle.POP_IN_STEPS).map { MoreKeysStyle.popInAlpha(it) })
        // Full and at rest in the fourth drawn frame.
        assertEquals(3, MoreKeysStyle.POP_IN_STEPS)
        assertEquals(1f, MoreKeysStyle.popInScale(MoreKeysStyle.POP_IN_STEPS), 0f)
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
        val clock = MoreKeysStyle.PopInClock()
        val first = clock.frame(5_016L)
        assertEquals(0, first)
        near(MoreKeysStyle.POP_IN_FROM_SCALE, MoreKeysStyle.popInScale(first), 0.001f, "first frame scale")
        // The next frame on time shows Gboard's second stage.
        near(0.64f, MoreKeysStyle.popInScale(clock.frame(5_033L)), 0.001f, "second frame scale")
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
        // Light: fitted to Gboard's accent and punctuation panels and its bubbles (r11, 3 px per dp).
        assertEquals(7.0f, ref.glyph(OverlayStyle.SHADOW_KEY_RADIUS_DP), 0.1f)
        assertEquals(-0.29f, ref.glyph(OverlayStyle.SHADOW_KEY_DX_DP), 0.05f)
        assertEquals(1.5f, ref.glyph(OverlayStyle.SHADOW_KEY_DY_DP), 0.1f)
        assertEquals(17, OverlayStyle.SHADOW_KEY_ALPHA)
        assertEquals(15.4f, ref.glyph(OverlayStyle.SHADOW_AMBIENT_RADIUS_DP), 0.1f)
        assertEquals(44, OverlayStyle.SHADOW_AMBIENT_ALPHA)
        // The key layer leans a little left of the panel, like Gboard's, wherever the panel is.
        assertTrue(OverlayStyle.panelKeyShadow(dark = false).dx(ref, 900f, 1_080f) < 0f)
        assertEquals(0f, OverlayStyle.panelKeyShadow(dark = false).lightShiftX)
    }

    @Test fun lightPanelShadowMeetsGboardsEdgePixels() {
        // r11 accent_e, light (strip 237 in green), the "e" panel centred at (271, 1503) on a 1080 px
        // screen, Gboard's pixels within 2 levels. Row 1460: 208 just left of the panel and 216 just right
        // (the r11 layers, cast straight down, read 211 and 210).
        val e = EdgeShadow(dark = false, centreX = 271f, centreY = 1_503f)
        val left = 237f * e.beside(0.5f, right = false)
        val right = 237f * e.beside(0.5f, right = true)
        near(208f, left, 2f, "light strip just left of the panel")
        near(216f, right, 2f, "light strip just right of the panel")
        near(216f - 208f, right - left, 1.5f, "how much darker the left side is")
        // Column 270: 227 just above it (r11 230); 192 right under it, 218 at +12, back to the strip
        // (within half a level) 33 rows down (r11 37).
        near(227f, 237f * e.above(0.5f), 2f, "light strip just above the panel")
        near(192f, 237f * e.below(0.5f), 2f, "light strip right under the panel")
        near(218f, 237f * e.below(12.5f), 2f, "light strip 12 px under the panel")
        val back = (0 until 80).first { 237f * e.below(it + 0.5f) > 236.5f } + 1
        assertTrue("back to the strip after $back rows", back in 32..34)
    }

    @Test fun darkPanelShadowStaysOnR11() {
        // Dark keeps the r11 layers, which sit within a level of Gboard's dark panels: every sampled
        // pixel within a level of the r11 profile, on the 31 strip beside, above and below the panel.
        val key = OverlayStyle.panelKeyShadow(dark = true)
        val ambient = OverlayStyle.panelAmbientShadow(dark = true)
        assertEquals(1.83f, key.radiusDp, 0f)
        assertEquals(0.7f, key.dyDp, 0f)
        assertEquals(0f, key.dxDp, 0f)
        assertEquals(24, key.alpha)
        assertEquals(5.2f, ambient.radiusDp, 0f)
        assertEquals(5.3f, ambient.dyDp, 0f)
        assertEquals(39, ambient.alpha)
        assertEquals(0f, ambient.lightShiftX, 0f)
        assertEquals(0f, ambient.lightShiftY, 0f)
        val r11 = EdgeShadow.fixed(ks = 1.83f, kdy = 0.7f, ka = 24, aS = 5.2f, ady = 5.3f, aa = 39)
        // Anywhere on the screen: dark does not follow the light.
        for ((cx, cy) in listOf(271f to 1_503f, 604f to 1_975f, 1_000f to 2_300f)) {
            val now = EdgeShadow(dark = true, centreX = cx, centreY = cy)
            for (i in 0 until 40) {
                val d = i + 0.5f
                for ((what, a, b) in listOf(
                    Triple("left", now.beside(d, right = false), r11.beside(d, right = false)),
                    Triple("right", now.beside(d, right = true), r11.beside(d, right = true)),
                    Triple("above", now.above(d), r11.above(d)),
                    Triple("below", now.below(d), r11.below(d)),
                )) near(31f * b, 31f * a, 1f, "dark $what $i px out at ($cx, $cy)")
            }
        }
        // Gboard, dark: 25 right under the edge on 30.
        near(25f, 30f * r11.below(0.5f), 1f, "dark strip right under the panel")
    }

    @Test fun theAmbientShadowFallsAwayFromALightAtTheScreensTopCentre() {
        // The ambient layer's best shift at four places on Gboard, each fitted on its own with the old
        // blurs (r11, 1080 x 2412 px): "e" panel (271, 1503) 2.4 px left, 13.2 down; "q" bubble (81, 1572)
        // 3.8 left, 13.8 down; "g" bubble (538.5, 1723) none, 15.1 down; punctuation panel (604, 1975)
        // 1.7 right, 17.2 down. The joint fit's wider blur takes about 1.2 px off every drop.
        val a = OverlayStyle.panelAmbientShadow(dark = false)
        fun dx(x: Float) = a.dx(ref, x, 1_080f)
        fun dy(y: Float) = a.dy(ref, y)
        near(-2.4f, dx(271f), 0.4f, "e panel dx")
        near(-3.8f, dx(81f), 0.5f, "q bubble dx")
        near(0f, dx(538.5f), 0.1f, "g bubble dx")
        assertTrue("punctuation panel leans right", dx(604f) > 0f)
        near(13.2f - 1.2f, dy(1_503f), 0.4f, "e panel dy")
        near(13.8f - 1.2f, dy(1_572f), 0.4f, "q bubble dy")
        near(15.1f - 1.2f, dy(1_723f), 0.4f, "g bubble dy")
        near(17.2f - 1.2f, dy(1_975f), 0.4f, "punctuation panel dy")
        // Mirrored about the centre, and a shape right of it leans right.
        assertEquals(-dx(271f), dx(809f), 1e-4f)
        // Ratios of distances: the same place on a screen of 2.625 instead of 3 px per dp shifts in proportion.
        val dense = KeyboardMetrics(density = 2.625f, widthDp = 360f, heightDp = 804f)
        assertEquals(dx(271f) * 0.875f, a.dx(dense, 271f * 0.875f, 1_080f * 0.875f), 1e-4f)
        // The bubble's wide layer follows the same light.
        val far = OverlayStyle.previewFarShadow(dark = false)
        assertEquals(dx(81f), far.dx(ref, 81f, 1_080f), 1e-4f)
        assertEquals(dy(1_572f), far.dy(ref, 1_572f), 1e-4f)
    }

    @Test fun landscapeShiftsFollowTheSameLight() {
        // Landscape, 2412 x 1080 px: the light still over the display's top centre (x 1206), as the
        // framework's own shadow light. A panel at the far right of the board, centred (2300, 800),
        // leans right 10 px and drops 6.4; one at the far left leans as far left; one in the middle
        // drops straight.
        val a = OverlayStyle.panelAmbientShadow(dark = false)
        near(9.96f, a.dx(ref, 2_300f, 2_412f), 0.05f, "landscape far right dx")
        near(-9.96f, a.dx(ref, 112f, 2_412f), 0.05f, "landscape far left dx")
        near(0f, a.dx(ref, 1_206f, 2_412f), 1e-4f, "landscape centre dx")
        near(6.4f, a.dy(ref, 800f), 0.05f, "landscape dy")
    }

    @Test fun popInMarginHoldsEveryShadowLayersReach() {
        // The pop-in's cached layers keep this much room round the panel. Beyond it, each layer must
        // leave less than half a level on white, sideways and down, wherever the panel sits: the far
        // left and right of the board, its lowest row, the floating keyboard high up, and landscape.
        val places = listOf(
            Triple(60f, 2_300f, 1_080f), Triple(1_020f, 2_300f, 1_080f), Triple(271f, 1_503f, 1_080f),
            Triple(540f, 2_380f, 1_080f), Triple(300f, 400f, 1_080f), Triple(2_350f, 1_000f, 2_412f), Triple(60f, 1_000f, 2_412f),
        )
        for (dark in listOf(false, true)) for ((cx, cy, w) in places) {
            val margin = OverlayStyle.popInMargin(ref, dark, cx, cy, w)
            for (layer in listOf(OverlayStyle.panelKeyShadow(dark), OverlayStyle.panelAmbientShadow(dark))) {
                val s = OverlayStyle.blurSigma(layer.radius(ref))
                val dx = abs(layer.dx(ref, cx, w))
                val dy = abs(layer.dy(ref, cy))
                val leftX = layer.alpha * tail(margin - dx, s)
                val leftY = layer.alpha * tail(margin - dy, s)
                assertTrue("dark=$dark ($cx, $cy) on $w: $leftX levels past the side margin $margin", leftX < 0.5f)
                assertTrue("dark=$dark ($cx, $cy) on $w: $leftY levels past the bottom margin $margin", leftY < 0.5f)
            }
        }
        // And not wastefully large: within the layers' reach plus a few px.
        val e = OverlayStyle.popInMargin(ref, false, 271f, 1_503f, 1_080f)
        assertTrue("e panel margin $e", e in 33..50)
    }

    /**
     * What is left of the background d px beyond a long straight edge of a panel, both layers blurred
     * across that edge and moved out from it (or in) by their offsets: the key layer's ([ks], [kdx],
     * [kdy], [ka]) and the ambient one's ([aS], [adx], [ady], [aa]), radii and offsets px.
     */
    private class EdgeShadow(
        ks: Float, private val kdx: Float, private val kdy: Float, private val ka: Int,
        aS: Float, private val adx: Float, private val ady: Float, private val aa: Int,
    ) {
        private val kSigma = OverlayStyle.blurSigma(ks)
        private val aSigma = OverlayStyle.blurSigma(aS)

        private fun remaining(d: Float, kOut: Float, aOut: Float): Float =
            (1f - ka / 255f * tail(d - kOut, kSigma)) * (1f - aa / 255f * tail(d - aOut, aSigma))

        fun below(d: Float) = remaining(d, kdy, ady)
        fun above(d: Float) = remaining(d, -kdy, -ady)
        fun beside(d: Float, right: Boolean) = if (right) remaining(d, kdx, adx) else remaining(d, -kdx, -adx)

        companion object {
            private val ref = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)

            /** Frog's layers for a panel centred at ([centreX], [centreY]) on a 1080 px screen at 480 dpi. */
            operator fun invoke(dark: Boolean, centreX: Float, centreY: Float): EdgeShadow {
                val k = OverlayStyle.panelKeyShadow(dark)
                val a = OverlayStyle.panelAmbientShadow(dark)
                return EdgeShadow(
                    k.radius(ref), k.dx(ref, centreX, 1_080f), k.dy(ref, centreY), k.alpha,
                    a.radius(ref), a.dx(ref, centreX, 1_080f), a.dy(ref, centreY), a.alpha,
                )
            }

            /** Fixed layers given in dp, cast straight down. */
            fun fixed(ks: Float, kdy: Float, ka: Int, aS: Float, ady: Float, aa: Int) =
                EdgeShadow(ks * 3f, 0f, kdy * 3f, ka, aS * 3f, 0f, ady * 3f, aa)
        }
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
     * A fake frame clock for the long-press panel's close, wired as [KeyOverlay] and the service wire it.
     * Frame callbacks posted before a frame run in it, in order (Choreographer's animation callbacks; one
     * removed before the frame does not run), then the overlay draws if it was invalidated or asked for
     * the frame. The close's bookkeeping is the overlay's own ([LingerClose], posting here instead of on
     * Choreographer), so only the view's glue is copied. Its draw counts the lingering frames
     * ([PanelClose]): after the first it posts the last frame's callback, which opens the strip's gate
     * ([ChoiceCloseGate]) and rebuilds the strip before that frame is drawn (onChoicesLastFrame); after
     * the last it posts the callback that removes the panel (onChoicesClosed). Records per frame what is
     * on screen, P for the panel, then C for the old strip (the clip chip) or W for the new words, and in
     * [log] what ran, by frame number.
     */
    private class CloseTimeline(private var wordsIn: Boolean = true) {
        val gate = ChoiceCloseGate()
        var now = 1_000L
        private var frameNo = 0
        var panelOpen = true
        private var overlayDirty = false
        private var stripWords = false
        /** The strip's own hold: a rebuild found no words in hand and shows them when they come. */
        private var waitingForWords = false
        var rebuilds = 0
        var lastFrameRuns = 0
        var closedRuns = 0
        val log = ArrayList<String>()
        val frames = ArrayList<String>()
        private val callbacks = ArrayList<Runnable>()

        /** The service's rebuildStrip: held while the gate holds; without words in hand it keeps what it shows. */
        private fun rebuild() {
            if (gate.holds(now)) {
                log += "$frameNo held"
                return
            }
            if (!wordsIn) {
                waitingForWords = true
                return
            }
            waitingForWords = false
            rebuilds++
            stripWords = true
            log += "$frameNo rebuild"
        }

        val strip: FrameCoalescer = FrameCoalescer(schedule = { callbacks += Runnable { strip.frame() } }, unschedule = {}, action = { rebuild() })

        /** The service's onChoicesLastFrame and onChoicesClosed: the gate opens and the strip is rebuilt at once. */
        private val onLastFrame = Runnable {
            lastFrameRuns++
            log += "$frameNo lastFrame"
            if (gate.release()) strip.runNow()
        }
        private val onClosed = Runnable {
            closedRuns++
            log += "$frameNo closed"
            if (gate.release()) strip.runNow()
        }

        /** The overlay's frame callbacks for [close]: KeyOverlay's lastFrame and closeFrame (finishClose). */
        private val lastFrame: Runnable = Runnable { close.runLastFrame(panelUp = panelOpen) }
        private val closeFrame: Runnable = Runnable { if (close.closeFrameRan(panelUp = panelOpen)) dropChoices() }

        /** KeyOverlay's own close bookkeeping, posting on this fake clock instead of Choreographer. */
        val close: LingerClose = LingerClose(object : LingerClose.Frames {
            override fun post(last: Boolean) {
                callbacks += if (last) lastFrame else closeFrame
            }
            override fun remove(last: Boolean) {
                val c = if (last) lastFrame else closeFrame
                callbacks.removeAll { it === c }
            }
        })

        /** KeyOverlay.hideChoices; [hook] false passes no onLastFrame. */
        private fun hideChoices(linger: Boolean, hook: Boolean = true): Boolean {
            if (!panelOpen) return false
            if (linger) {
                if (!close.choiceTyped(onClosed, if (hook) onLastFrame else null)) return false
                overlayDirty = true
                return true
            }
            dropChoices()
            return false
        }

        /** KeyOverlay.dropChoices: the panel is forgotten and its close is done ([LingerClose.done]). */
        fun dropChoices() {
            panelOpen = false
            overlayDirty = true
            close.done()
        }

        /**
         * The lift on a text choice: closeMoreKeysAfterChoice (the linger, then onChoicesClosing), then the
         * choice's commit asks for the strip's refresh.
         */
        fun liftOnChoice(hook: Boolean = true) {
            if (hideChoices(linger = true, hook = hook)) gate.closing(now)
            strip.request()
        }

        /** The lift on a shortcut cell or off the panel: hideMoreKeys closes it at once, nothing is typed. */
        fun liftOnShortcut() {
            hideChoices(linger = false)
        }

        /** The typed text's words come in (the service's onWordsAnswer): a strip waiting for them shows them. */
        fun wordsArrive() {
            wordsIn = true
            if (waitingForWords) rebuild()
        }

        /** KeyOverlay.onDraw's panel block: a frame asked for is drawn ([postInvalidateOnAnimation]). */
        private fun draw() {
            log += "$frameNo draw"
            if (close.drawn()) overlayDirty = true
        }

        fun frame() {
            frameNo++
            now += 16L
            val due = ArrayList(callbacks)
            callbacks.clear()
            for (c in due) c.run()
            if (overlayDirty) {
                overlayDirty = false
                if (panelOpen) draw()
            }
            record()
        }

        /** The overlay drawn outside the frame clock (before the next frame's callbacks run). */
        fun strayDraw() {
            if (panelOpen) draw()
            record()
        }

        private fun record() {
            frames += (if (panelOpen) "P" else "") + (if (stripWords) "W" else "C")
        }
    }

    @Test fun aTypedChoiceShowsThePanelOverTheOldStripThenOverTheNewWordsThenGoes() {
        // Gboard 15.1 rec_accent_cursor, releasing on "é", 15 of 20 runs r07c-r15c (r15c light 2.262,
        // 2.296, 2.329 s): the panel over the clip chip, then over the new words, then the words alone.
        val t = CloseTimeline()
        // The panel open over the chip while "é" is held; then the lift.
        t.frame()
        t.liftOnChoice()
        // L1, the lift's frame: the commit's refresh is held, the panel drawn over the old strip.
        t.frame()
        assertEquals(listOf("PC", "PC"), t.frames)
        assertTrue(t.gate.isClosing)
        assertEquals(0, t.rebuilds)
        // L2: the last frame's callback opens the gate and rebuilds the strip before the panel is drawn.
        t.frame()
        assertEquals("PW", t.frames[2])
        assertFalse(t.gate.isClosing)
        assertFalse(t.gate.holds(t.now))
        // L3: the close's callback removes the panel before the draw, and rebuilds nothing more.
        t.frame()
        t.frame()
        assertEquals(listOf("PC", "PC", "PW", "W", "W"), t.frames)
        assertEquals(listOf("2 held", "2 draw", "3 lastFrame", "3 rebuild", "3 draw", "4 closed"), t.log)
        assertEquals(1, t.rebuilds)
        assertEquals(1, t.lastFrameRuns)
        assertEquals(1, t.closedRuns)
        assertEquals(2, OverlayStyle.CLOSE_LINGER_FRAMES)
    }

    @Test fun wordsNotInHandByThePanelsLastFrameKeepTheOldStripUnderIt() {
        // The strip's own hold keeps the chip; the panel still goes in the third frame, as before r16.
        val early = CloseTimeline(wordsIn = false)
        early.frame()
        early.liftOnChoice()
        early.frame()
        early.frame()
        // In before the third frame: they show as the panel goes, never the chip alone.
        early.wordsArrive()
        early.frame()
        early.frame()
        assertEquals(listOf("PC", "PC", "PC", "W", "W"), early.frames)
        assertEquals(1, early.rebuilds)
        assertEquals(1, early.closedRuns)

        // Later still: the chip until they come, as any rebuild waiting for words.
        val late = CloseTimeline(wordsIn = false)
        late.frame()
        late.liftOnChoice()
        repeat(3) { late.frame() }
        late.wordsArrive()
        late.frame()
        assertEquals(listOf("PC", "PC", "PC", "C", "W"), late.frames)
        assertEquals(1, late.rebuilds)
    }

    @Test fun aLingerWithoutTheLastFrameHookChangesTheStripAsThePanelGoes() {
        // No onLastFrame (the pre-r16 path): the close's callback opens the gate, in the third frame.
        val t = CloseTimeline()
        t.frame()
        t.liftOnChoice(hook = false)
        repeat(4) { t.frame() }
        assertEquals(listOf("PC", "PC", "PC", "W", "W"), t.frames)
        assertEquals(listOf("2 held", "2 draw", "3 draw", "4 closed", "4 rebuild"), t.log)
        assertEquals(0, t.lastFrameRuns)
        assertEquals(1, t.rebuilds)
    }

    @Test fun aPanelDroppedBeforeItsLastFrameNeverRunsTheHook() {
        // A key typed (or a new panel, a reset) after the lift's frame drops the lingering panel: its close
        // runs once then, the last frame's callback is removed unrun.
        val t = CloseTimeline()
        t.frame()
        t.liftOnChoice()
        t.frame()
        t.dropChoices()
        assertEquals(1, t.closedRuns)
        assertEquals(1, t.rebuilds)
        repeat(3) { t.frame() }
        assertEquals(listOf("PC", "PC", "W", "W", "W"), t.frames)
        assertEquals(0, t.lastFrameRuns)
        assertEquals(1, t.closedRuns)
        assertEquals(1, t.rebuilds)
        assertFalse(t.gate.isClosing)
    }

    @Test fun aShortcutChoiceClosesAtOnceWithoutTheHook() {
        // The comma panel's emoji, one-handed and settings cells, and a lift off the panel: gone in the
        // next frame, nothing typed, nothing held.
        val t = CloseTimeline()
        t.frame()
        t.liftOnShortcut()
        assertFalse(t.panelOpen)
        repeat(3) { t.frame() }
        assertEquals(listOf("PC", "C", "C", "C"), t.frames)
        assertEquals(0, t.lastFrameRuns)
        assertEquals(0, t.closedRuns)
        assertFalse(t.gate.isClosing)
        assertTrue(t.log.none { it.endsWith("draw") })
    }

    @Test fun aDrawAfterTheLastLingeringFrameKeepsThePanelAndRebuildsNothingMore() {
        // A draw outside the frame clock after the panel's last lingering frame neither drops the panel
        // nor rebuilds the strip inside the draw: the close's callback removes it in the next frame.
        val t = CloseTimeline()
        t.frame()
        t.liftOnChoice()
        t.frame()
        t.frame()
        t.strayDraw()
        t.strayDraw()
        assertTrue(t.frames.takeLast(2).all { it == "PW" })
        assertEquals(1, t.rebuilds)
        repeat(3) { t.frame() }
        assertEquals(listOf("PC", "PC", "PW", "PW", "PW", "W", "W", "W"), t.frames)
        assertEquals(1, t.rebuilds)
        assertEquals(1, t.closedRuns)
    }

    @Test fun aDrawBetweenTheLiftsFrameAndTheNextChangesStripAndPanelTogether() {
        // A stray draw uses up the last lingering frame early: the last frame's callback and the close's
        // run in the same frame, so the words show as the panel goes, never under it for two frames.
        val t = CloseTimeline()
        t.frame()
        t.liftOnChoice()
        t.frame()
        t.strayDraw()
        repeat(2) { t.frame() }
        assertEquals(listOf("PC", "PC", "PC", "W", "W"), t.frames)
        assertEquals(1, t.lastFrameRuns)
        assertEquals(1, t.closedRuns)
        assertEquals(1, t.rebuilds)
    }

    /** Records [LingerClose]'s posts and removals: "+last", "+close", "-last", "-close". */
    private class RecordingFrames : LingerClose.Frames {
        val ops = ArrayList<String>()
        override fun post(last: Boolean) {
            ops += if (last) "+last" else "+close"
        }
        override fun remove(last: Boolean) {
            ops += if (last) "-last" else "-close"
        }
    }

    @Test fun aLingeringCloseRunsEachHookOnceAndPostsEachCallbackOnce() {
        val frames = RecordingFrames()
        val close = LingerClose(frames)
        val ran = ArrayList<String>()
        val onLast = Runnable { ran += "last" }
        val onClosed = Runnable { ran += "closed" }
        // An open panel posts nothing and asks for no frame of its own.
        assertFalse(close.drawn())
        assertTrue(close.choiceTyped(onClosed, onLast))
        // A second typed choice while closing keeps the first close's hooks.
        assertFalse(close.choiceTyped(Runnable { ran += "other" }, Runnable { ran += "other" }))
        // The lift's frame: the last frame's callback is posted, the next frame asked for.
        assertTrue(close.drawn())
        assertEquals(listOf("+last"), frames.ops)
        close.runLastFrame(panelUp = true)
        assertEquals(listOf("last"), ran)
        // Run once only, even if its callback came again.
        close.runLastFrame(panelUp = true)
        assertEquals(listOf("last"), ran)
        // The last frame: the close's callback is posted once, however often it is drawn again.
        assertFalse(close.drawn())
        assertFalse(close.drawn())
        assertEquals(listOf("+last", "+close"), frames.ops)
        assertTrue(close.closeFrameRan(panelUp = true))
        close.done()
        assertEquals(listOf("last", "closed"), ran)
        // Nothing was left posted to remove; a later done runs nothing more.
        close.done()
        assertEquals(listOf("+last", "+close"), frames.ops)
        assertEquals(listOf("last", "closed"), ran)
        assertFalse(close.isClosing)
    }

    @Test fun aLingeringCloseDroppedEarlyRemovesItsCallbackAndNeverRunsTheLastFrameHook() {
        val frames = RecordingFrames()
        val close = LingerClose(frames)
        val ran = ArrayList<String>()
        close.choiceTyped(Runnable { ran += "closed" }, Runnable { ran += "last" })
        close.drawn()
        // Dropped (a key typed, a new panel, a reset) before the last frame's callback ran.
        close.done()
        assertEquals(listOf("+last", "-last"), frames.ops)
        assertEquals(listOf("closed"), ran)
        // A callback already on its way finds nothing to run.
        close.runLastFrame(panelUp = true)
        assertFalse(close.closeFrameRan(panelUp = false))
        assertEquals(listOf("closed"), ran)

        // A panel gone without done (its view detached): the hook is forgotten unrun.
        val gone = LingerClose(RecordingFrames())
        gone.choiceTyped(null, Runnable { ran += "last2" })
        gone.drawn()
        gone.runLastFrame(panelUp = false)
        gone.runLastFrame(panelUp = true)
        assertEquals(listOf("closed"), ran)

        // No hook passed: nothing is posted before the last frame, the close's callback still is.
        val plain = RecordingFrames()
        val noHook = LingerClose(plain)
        noHook.choiceTyped(Runnable { ran += "closed3" }, null)
        assertTrue(noHook.drawn())
        // A close callback before the last frame was drawn leaves the panel up.
        assertFalse(noHook.closeFrameRan(panelUp = true))
        assertFalse(noHook.drawn())
        assertEquals(listOf("+close"), plain.ops)
        // Its last frame drawn, the close's callback takes the panel.
        assertTrue(noHook.closeFrameRan(panelUp = true))
    }

    @Test fun aClosingPanelCountsFramesAndCanBeReset() {
        val close = PanelClose()
        // An open panel is in every frame, and has no last frame to tell.
        assertTrue(close.frame())
        assertTrue(close.frame())
        assertFalse(close.takeLastFrame())
        close.choiceTyped()
        assertTrue(close.isClosing)
        assertFalse(close.takeLastFrame())
        // A second close while closing changes nothing.
        close.choiceTyped()
        // The lift's frame: the next is the last, told once.
        assertTrue(close.frame())
        assertTrue(close.takeLastFrame())
        assertFalse(close.takeLastFrame())
        // The last frame itself tells nothing more.
        assertTrue(close.frame())
        assertFalse(close.takeLastFrame())
        assertFalse(close.frame())
        assertFalse(close.isClosing)
        assertFalse(close.takeLastFrame())
        // A new panel, or one closed at once, drops a pending close and its untold last frame.
        close.choiceTyped()
        assertTrue(close.frame())
        close.reset()
        assertFalse(close.isClosing)
        assertFalse(close.takeLastFrame())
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

/** Fraction of a Gaussian (sigma [s]) past [d]: a blurred edge's shadow [d] px beyond it. */
private fun tail(d: Float, s: Float): Float {
    // Abramowitz-Stegun erf approximation, ample for a few levels of 255.
    val z = d / (s * kotlin.math.sqrt(2f))
    val t = 1f / (1f + 0.3275911f * abs(z))
    val y = 1f - (((((1.061405429f * t - 1.453152027f) * t) + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f) * t * kotlin.math.exp(-z * z)
    return 0.5f * (1f - if (z >= 0f) y else -y)
}
