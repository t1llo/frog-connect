package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.MemoryPrefs

/** The spell checker's switch and what it reads of the keyboard's settings. */
class SpellPrefsTest {
    @Test fun underlinesByDefault() {
        val prefs = MemoryPrefs()
        val spell = SpellPrefs(prefs)
        assertTrue(spell.underline)
        spell.underline = false
        assertEquals(false, prefs.values[SpellPrefs.KEY_UNDERLINE])
        assertFalse(SpellPrefs(prefs).underline)
    }

    @Test fun readsTheKeyboardsLanguages() {
        val spell = SpellPrefs(MemoryPrefs("suggestion_languages" to "de,en"))
        assertEquals(SpellSettings(underline = true, swissGerman = false, languages = listOf("de", "en")), spell.settings())
        assertEquals(KeyLayout.QWERTZ, spell.keyLayout)
    }

    @Test fun swissGermanAmongTheLanguages() {
        val spell = SpellPrefs(MemoryPrefs("suggestion_languages" to "gsw,de"))
        assertTrue(spell.swissGerman)
        // Nothing is underlined, so no dictionary is asked for.
        assertEquals(SpellSettings(underline = true, swissGerman = true, languages = emptyList()), spell.settings())
    }

    @Test fun switchedOffAsksForNoDictionary() {
        val spell = SpellPrefs(MemoryPrefs("suggestion_languages" to "de", SpellPrefs.KEY_UNDERLINE to false))
        assertEquals(SpellSettings(underline = false, swissGerman = false, languages = emptyList()), spell.settings())
    }
}
