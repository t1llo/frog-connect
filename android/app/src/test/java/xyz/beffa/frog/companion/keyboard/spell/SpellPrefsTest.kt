package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.KeyboardPrefs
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

    @Test fun readsTheKeyLayoutWithoutMigratingIt() {
        // An older version's one layout for every language, not yet moved to the primary language's own key.
        val prefs = MemoryPrefs("suggestion_languages" to "de,en", "key_layout" to KeyLayout.QWERTY.id)
        val spell = SpellPrefs(prefs)
        assertEquals(KeyLayout.QWERTY, spell.keyLayout)
        // The keyboard moves it, once; the spell checker leaves that to it.
        assertEquals(KeyLayout.QWERTY.id, prefs.values["key_layout"])
        assertFalse(prefs.values.containsKey("key_layout_de"))
        // After the keyboard's migration it reads the same.
        assertEquals(KeyLayout.QWERTY, KeyboardPrefs(prefs).keyLayout)
        assertFalse(prefs.values.containsKey("key_layout"))
        assertEquals(KeyLayout.QWERTY, spell.keyLayout)
        // A layout picked for the language wins over the old one.
        val picked = MemoryPrefs("suggestion_languages" to "de", "key_layout" to KeyLayout.QWERTY.id, "key_layout_de" to KeyLayout.QWERTZ_UMLAUT.id)
        assertEquals(KeyLayout.QWERTZ_UMLAUT, SpellPrefs(picked).keyLayout)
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
