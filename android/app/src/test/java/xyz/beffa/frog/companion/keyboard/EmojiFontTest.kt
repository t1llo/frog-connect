package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiFontTest {
    @Test fun onlyASpanOverTheWholeEmojiDrawsItFromTheNewerFont() {
        assertTrue(EmojiFont.coversWhole(0, 2, 2))
        assertTrue(EmojiFont.coversWhole(0, 11, 11))
        // A ZWJ sequence the font only partly knows (its first person matched alone) keeps the system font.
        assertFalse(EmojiFont.coversWhole(0, 2, 11))
        assertFalse(EmojiFont.coversWhole(3, 11, 11))
        assertFalse(EmojiFont.coversWhole(0, 0, 0))
    }

    @Test fun systemFontUntilTheNewerOneHasLoaded() {
        // Nothing loads in a JVM test: every emoji falls back to the system font.
        assertFalse(EmojiFont.active)
    }

    // Bounds below are getTextBounds' top and bottom on the Android 16 test phone at the grid's text
    // size (89.72 px); the expected drops are the whole-pixel offsets emoji__gboard and
    // emoji_search__gboard show against the shared baseline.
    private val grinning = intArrayOf(-78, 17)

    private fun drop(top: Int, bottom: Int) = EmojiFont.cellDrop(grinning[0], grinning[1], top, bottom)

    @Test fun aGlyphWithTheReferenceBoundsStaysOnTheSharedBaseline() {
        // Also the face savoring food: its tongue stays inside 😀's box, and Gboard does not move it.
        assertEquals(0, drop(-78, 17))
        // Ball of yarn and cat: other bounds, the same centre once rounded.
        assertEquals(0, drop(-81, 20))
    }

    @Test fun glyphsReachingLowerMoveUp() {
        assertEquals(-2, drop(-78, 20)) // loudly crying, drooling
        assertEquals(-3, drop(-78, 23)) // tongue faces
        assertEquals(-3, drop(-81, 26)) // rolling on the floor laughing
    }

    @Test fun glyphsReachingHigherMoveDown() {
        assertEquals(1, drop(-84, 20)) // smiling face with hearts, party face, tiger face
        assertEquals(4, drop(-89, 20)) // melting face
        assertEquals(1, drop(-78, 14)) // cat face
    }

    @Test fun flatGlyphsRiseToTheCentre() {
        assertEquals(-10, drop(-59, 17)) // tiger
        assertEquals(-9, drop(-64, 20)) // leopard
        assertEquals(-4, drop(-73, 20)) // paw prints
        assertEquals(-21, drop(-39, 20)) // person in bed
    }

    @Test fun emptyBoundsDoNotMove() {
        assertEquals(0, drop(0, 0))
        assertEquals(0, EmojiFont.cellDrop(0, 0, -100, 10))
    }
}
