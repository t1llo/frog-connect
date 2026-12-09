package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The panel header's glyphs against Gboard's r09-r11 clipboard captures (1080 px, 3 px per dp): the
 * edit pencil inks a pixel under its circle's centre, the on/off switch on it.
 */
class PanelHeaderGeometryTest {
    private val g = StripGeometry(
        width = 1080f,
        height = 156f,
        density = 3f,
        widthScale = 360f / 411f,
        rowCenter = 65.5f,
        keySidePad = 6f,
    )

    @Test fun switchGlyphSitsOnItsCircle() {
        assertEquals(65.5f, g.headerToggleGlyphY(65.5f), 1e-4f)
    }

    @Test fun pencilGlyphSitsOnePixelUnderItsCircle() {
        assertEquals(66.5f, g.headerPencilGlyphY(65.5f), 1e-4f)
    }

    @Test fun backArrowAndTitleKeepTheirPlaces() {
        assertEquals(1f, g.headerBackGlyphX - g.leftAnchorX, 1e-4f)
        assertEquals(88f, g.headerTitleX - g.leftAnchorX, 1e-4f)
    }

    @Test fun circlesSitOnGboardsWholePixels() {
        // r11/r12 clipboard, panel_textedit and menu: Gboard's back circle at x 18-120, the switch's at
        // 810-912 and the pencil's at 960-1062, all y 1530-1632 (the strip's top at 1515).
        assertEquals(69f, g.leftDiscX, 1e-4f)
        assertEquals(861f, g.clipToggleDiscX, 1e-3f)
        assertEquals(1011f, g.rightDiscX, 1e-3f)
        assertEquals(66f, g.discY(65.5f), 1e-4f)
        // Their glyphs stay where r11 and r12 fitted them, on the anchors.
        assertEquals(g.leftAnchorX + 1f, g.headerBackGlyphX, 1e-4f)
        assertEquals(65.5f, g.headerToggleGlyphY(65.5f), 1e-4f)
        assertEquals(66.5f, g.headerPencilGlyphY(65.5f), 1e-4f)
        assertEquals(g.rightAnchorX - 150f, g.clipToggleX, 1e-4f)
    }
}
