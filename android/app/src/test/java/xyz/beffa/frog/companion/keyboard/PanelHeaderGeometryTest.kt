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
}
