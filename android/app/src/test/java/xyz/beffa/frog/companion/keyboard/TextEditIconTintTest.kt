package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/** The text-editing panel's greyed icons against Gboard's panel_textedit r09 (every icon, core colour). */
class TextEditIconTintTest {

    @Test
    fun lightMaterialKeyIconsAreGboardsBlueGrey() {
        val light = KeyboardPalettes.fixedPalette(KeyboardThemeStyle.CLEAN, dark = false)
        assertEquals(0xFFD9DCDD.toInt(), TextEditIconTint.keyDisabled(light.key, light.onSpecialKey, materialLight = true))
    }

    @Test
    fun darkAndOtherThemesKeepTheInkMix() {
        val dark = KeyboardPalettes.fixedPalette(KeyboardThemeStyle.CLEAN, dark = true)
        // Gboard's dark icons, (85,85,91) on #33343A, were already Frog's mix of the ink.
        val icon = TextEditIconTint.keyDisabled(dark.key, dark.ink, materialLight = false)
        assertEquals(KeyboardPalettes.mix(dark.key, dark.ink, TextEditIconTint.DISABLED), icon)
        for ((shift, want) in listOf(16 to 85, 8 to 85, 0 to 91)) assertEquals(want.toDouble(), ((icon shr shift) and 0xFF).toDouble(), 1.0)
        val paper = KeyboardPalettes.fixedPalette(KeyboardThemeStyle.PAPER, dark = false)
        assertEquals(
            KeyboardPalettes.mix(paper.key, paper.onSpecialKey, TextEditIconTint.DISABLED),
            TextEditIconTint.keyDisabled(paper.key, paper.onSpecialKey, materialLight = false),
        )
    }
}
