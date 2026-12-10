package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The "theme page opened since the app's data was cleared" flag: only `pm clear` may reset it, as it
 * resets Gboard's, so the debug playground's kbreset (which clears the "keyboard" file) must not.
 */
class ThemePageSeenTest {

    @Test
    fun freshStorageHasNotSeenTheThemePage() {
        assertFalse(ThemePageSeen.seen(MemoryPrefs()))
        assertFalse(ThemePageSeen.lastKnown)
    }

    @Test
    fun openingTheThemePageSticks() {
        val state = MemoryPrefs()
        ThemePageSeen.markSeen(state)
        assertTrue(ThemePageSeen.seen(state))
        assertTrue(ThemePageSeen.lastKnown)
        // Opening it again writes nothing new.
        ThemePageSeen.markSeen(state)
        assertEquals(mapOf(ThemePageSeen.KEY to true), state.values)
    }

    @Test
    fun clearingTheKeyboardSettingsKeepsIt() {
        // kbreset clears the keyboard's own settings file; the flag lives in a file of its own.
        assertNotEquals("keyboard", ThemePageSeen.FILE)
        val keyboard = MemoryPrefs("vibrate" to true)
        val state = MemoryPrefs()
        ThemePageSeen.markSeen(state)
        keyboard.edit().clear().commit()
        assertTrue(keyboard.values.isEmpty())
        assertTrue(ThemePageSeen.seen(state))
        // Only clearing the app's data (every file) resets it.
        state.edit().clear().commit()
        assertFalse(ThemePageSeen.seen(state))
    }
}
