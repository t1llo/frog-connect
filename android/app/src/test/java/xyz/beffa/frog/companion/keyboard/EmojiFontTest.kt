package xyz.beffa.frog.companion.keyboard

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
}
