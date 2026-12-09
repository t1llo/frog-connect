package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The emoji panel's own shadow: Gboard's rows above the panel top (r07c, r08 and r09 alike, mean of
 * x300-800 at 1080 px), reproduced over Clean's background in both themes. The letters and pad
 * profiles stay as [KeyPaletteTest] pins them.
 */
class TopShadowTest {

    private fun shade(c: Int, a: Int): Int {
        fun ch(s: Int) = (((c shr s) and 0xFF) * (255 - a) + 127) / 255
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    @Test
    fun emojiShadowMatchesGboardsSeventeenRowsInLight() {
        val light = KeyboardPalettes.fixedPalette(KeyboardThemeStyle.CLEAN, dark = false).background
        val gboard = listOf(237, 237, 237, 237, 237, 237, 236, 236, 235, 235, 234, 232, 231, 231, 229, 228, 227)
        val alphas = TopShadow.alphas(TopShadow.Profile.EMOJI, scale = 1f)
        assertEquals(gboard, alphas.map { shade(light, it) shr 16 })
    }

    @Test
    fun emojiShadowMatchesGboardsRowsInDark() {
        val dark = KeyboardPalettes.fixedPalette(KeyboardThemeStyle.CLEAN, dark = true).background
        // y1126-1142 in r09's dark emoji capture: ten rows of the background, then these.
        val tail = listOf(0x1E1F24, 0x1D1E24, 0x1D1E24, 0x1D1E24, 0x1D1E24, 0x1D1E23, 0x1D1E23)
        val gboard = List(10) { dark and 0xFFFFFF } + tail
        assertEquals(gboard, TopShadow.alphas(TopShadow.Profile.EMOJI, scale = 1f).map { shade(dark, it) })
    }

    @Test
    fun resampledEmojiShadowKeepsItsLengthAndStrength() {
        val big = TopShadow.alphas(TopShadow.Profile.EMOJI, scale = 1.5f)
        assertEquals(26, big.size)
        assertEquals(1, big.first())
        assertEquals(12, big.last())
        // Never lighter towards the edge.
        for (i in 1 until big.size) assert(big[i] >= big[i - 1]) { "row $i" }
        val small = TopShadow.alphas(TopShadow.Profile.EMOJI, scale = 2f / 3f)
        assertEquals(11, small.size)
        assertEquals(11, small.last())
    }

    @Test
    fun theOldProfilesAreUnchanged() {
        assertEquals(listOf(1, 1, 2, 2, 3, 4, 5, 7, 8, 9, 10), TopShadow.alphas(TopShadow.Profile.LETTERS, 1f).toList())
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 9, 10), TopShadow.alphas(TopShadow.Profile.PAD, 1f).toList())
        assertEquals(TopShadow.alphas(pad = false, scale = 1.5f).toList(), TopShadow.alphas(TopShadow.Profile.LETTERS, 1.5f).toList())
    }
}
