package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillLayoutTest {
    @Test fun chipSitsInGboardsSlotOnTheStripRow() {
        // 1080 px at density 3: the strip starts at y 1515 and its content row is centred 65.5 px
        // below; Gboard's password chip (like the clip chip) spans y 1533 to 1628, 96 px tall.
        val top = AutofillLayout.chipTop(KeyboardGeometry.STRIP_ROW_CENTER_DP * 3f, 96)
        assertEquals(1533, 1515 + top)
        assertEquals(1628, 1515 + top + 96 - 1)
    }

    @Test fun chipStaysCentredAtOtherDensities() {
        // 2.625 (a 411 dp phone): row centre 57.3 px, chip 84 px.
        assertEquals(15, AutofillLayout.chipTop(KeyboardGeometry.STRIP_ROW_CENTER_DP * 2.625f, 84))
    }

    @Test fun dockedRowKeepsItsSizeAndInset() {
        // extras_autofill docked at 1080 px: a 96 px chip, 138 px in from each side, up to 804 px wide.
        assertEquals(96, AutofillLayout.chipHeight(3f, 1f))
        assertEquals(138, AutofillLayout.side(3f, 1f))
        assertEquals(804, AutofillLayout.maxChipWidth(1080, 3f, 1f))
    }

    @Test fun floatingRowFitsTheCardAndScalesWithItsControls() {
        // The floating card is 743 px wide with its controls at 80 / 102 (Gboard's 75 px chip): the row
        // sits between the scaled side buttons, so "demo@frog.example" is no longer cut by the card.
        val k = FloatingGeometry.BAR_CONTROL_SCALE
        assertEquals(75, AutofillLayout.chipHeight(3f, k))
        assertEquals(108, AutofillLayout.side(3f, k))
        assertEquals(743 - 2 * 108, AutofillLayout.maxChipWidth(743, 3f, k))
        // Never wider than the strip it sits in.
        assertTrue(AutofillLayout.maxChipWidth(743, 3f, k) + 2 * AutofillLayout.side(3f, k) <= 743)
    }

    @Test fun chipTextIsTheClipChipsStyleInAFamilyTheServiceCanResolve() {
        // The clip chip's 14.9 sp.
        assertEquals(StripGeometry.CHIP_TEXT_SP, AutofillLayout.TITLE_SP, 0f)
        assertEquals(14.9f, AutofillLayout.TITLE_SP, 0f)
        // Google Sans Text where the phone has it (the clip chip's face on a Pixel), else the system
        // sans: the service cannot load Frog's bundled faces.
        assertEquals("google-sans-text", AutofillLayout.chipFamily(systemHasClipChipFace = true))
        assertEquals("sans-serif", AutofillLayout.chipFamily(systemHasClipChipFace = false))
    }
}
