package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import xyz.beffa.frog.companion.ui.LanguageSettingsLink
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Frog's languages as system input-method subtypes: the mapping, its ids, method.xml, and the switch bookkeeping. */
class LanguageSubtypesTest {

    private val en = SuggestionLanguage.EN
    private val es = SuggestionLanguage.ES

    @Test fun everySubtypeMapsBothWays() {
        assertEquals(SuggestionLanguage.entries.size, LanguageSubtypes.all.map { it.language }.distinct().size)
        for (spec in LanguageSubtypes.all) {
            assertEquals(spec, LanguageSubtypes.byId(spec.id))
            assertEquals(spec, LanguageSubtypes.find(spec.locale, spec.extraValue))
            assertEquals(spec, LanguageSubtypes.find(spec.languageTag, spec.extraValue))
            assertEquals(spec.layout, KeyLayout.byId(spec.extraValue.substringAfter('=').substringBefore(',')))
        }
        assertNull(LanguageSubtypes.byId(0))
        assertNull(LanguageSubtypes.find("en_US", "AsciiCapable"))
        assertNull(LanguageSubtypes.find("ja_JP", "KeyboardLayoutSet=qwerty,AsciiCapable"))
        assertNull(LanguageSubtypes.find(null, "KeyboardLayoutSet=qwerty,AsciiCapable"))
        assertEquals("es-US", LanguageSubtypes.specFor(es, KeyLayout.QWERTY_ES, "US").languageTag)
        assertEquals("KeyboardLayoutSet=qwerty_es,AsciiCapable", LanguageSubtypes.specFor(es, KeyLayout.QWERTY_ES, "US").extraValue)
    }

    /** Ids are saved by the system (enabled subtypes, the last one used): they must never change. */
    @Test fun idsAreStable() {
        val ids = LanguageSubtypes.all.map { it.id }
        assertEquals(8 * KeyLayout.entries.size, ids.size)
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { it != 0 })
        fun id(language: SuggestionLanguage, layout: KeyLayout, country: String) = LanguageSubtypes.specFor(language, layout, country).id
        assertEquals(1179779329, id(en, KeyLayout.QWERTY, "US"))
        assertEquals(1179779589, id(es, KeyLayout.QWERTY_ES, "US"))
        assertEquals(1179779845, id(es, KeyLayout.QWERTY_ES, "ES"))
        assertEquals(1179780098, id(SuggestionLanguage.DE, KeyLayout.QWERTZ, "DE"))
        assertEquals(1179780356, id(SuggestionLanguage.FR, KeyLayout.AZERTY, "FR"))
    }

    @Test fun spanishShowsAsUsSpanishOnlyInTheUnitedStates() {
        assertEquals("es_US", LanguageSubtypes.localeOf(es, "US"))
        assertEquals("es_US", LanguageSubtypes.localeOf(es, "us"))
        assertEquals("es_ES", LanguageSubtypes.localeOf(es, "ES"))
        assertEquals("es_ES", LanguageSubtypes.localeOf(es, "MX"))
        assertEquals("es_ES", LanguageSubtypes.localeOf(es, ""))
        assertEquals("en_US", LanguageSubtypes.localeOf(en, "GB"))
        assertEquals("de_DE", LanguageSubtypes.localeOf(SuggestionLanguage.DE, "CH"))
        assertEquals("pt_BR", LanguageSubtypes.localeOf(SuggestionLanguage.PT, "PT"))
    }

    @Test fun englishAndSpanishTurnOnTheirTwoSubtypesPrimaryFirst() {
        val prefs = KeyboardPrefs(MemoryPrefs())
        prefs.suggestionLanguages = listOf(en, es)
        val enabled = LanguageSubtypes.enabled(prefs.suggestionLanguages, prefs::layoutFor, "US")
        assertEquals(listOf("en_US" to KeyLayout.QWERTY, "es_US" to KeyLayout.QWERTY_ES), enabled.map { it.locale to it.layout })
        assertEquals(listOf(1179779329, 1179779589), enabled.map { it.id })
        val swapped = LanguageSubtypes.enabled(listOf(es, en, es), prefs::layoutFor, "ES")
        assertEquals(listOf("es_ES", "en_US"), swapped.map { it.locale })
    }

    @Test fun aLanguagesOwnLayoutPicksItsMatchingSubtype() {
        val prefs = KeyboardPrefs(MemoryPrefs())
        prefs.suggestionLanguages = listOf(en, es)
        prefs.setLayoutFor(es, KeyLayout.QWERTY)
        val spanish = LanguageSubtypes.enabled(prefs.suggestionLanguages, prefs::layoutFor, "US")[1]
        assertEquals(KeyLayout.QWERTY, spanish.layout)
        assertEquals("es_US", spanish.locale)
        assertEquals(spanish, LanguageSubtypes.find("es-US", "KeyboardLayoutSet=qwerty,AsciiCapable"))
        assertNotEquals(spanish.id, LanguageSubtypes.specFor(es, KeyLayout.QWERTY_ES, "US").id)
    }

    @Test fun aPickInTheSystemDialogLeadsTheLanguages() {
        assertEquals(listOf(es, en), LanguageSubtypes.languagesAfterPick(listOf(en, es), es))
        assertNull(LanguageSubtypes.languagesAfterPick(listOf(en, es), en))
        val de = SuggestionLanguage.DE
        assertEquals(listOf(es, en, de), LanguageSubtypes.languagesAfterPick(listOf(en, de, es), es))
        // A subtype turned on in the system's own settings joins Frog's languages.
        assertEquals(listOf(SuggestionLanguage.FR, en), LanguageSubtypes.languagesAfterPick(listOf(en), SuggestionLanguage.FR))
    }

    @Test fun frogsOwnSwitchesAreNotPicks() {
        val s = SubtypeSwitches(quietMs = 500)
        assertTrue(s.enable(listOf(1, 2), now = 0))
        assertFalse(s.enable(listOf(2, 1), now = 10))
        assertTrue(s.switchTo(1, now = 10))
        assertFalse(s.switchTo(1, now = 20))
        // Its echo arrives, late or not.
        assertFalse(s.onChanged(1, now = 900))
        // A person's pick in the dialog, long after.
        assertTrue(s.onChanged(2, now = 2000))
        assertEquals(2, s.current)

        // The globe twice in a row: both echoes, in order, and a stale one still counts as Frog's.
        assertTrue(s.switchTo(1, now = 3000))
        assertTrue(s.switchTo(2, now = 3010))
        assertFalse(s.onChanged(1, now = 3020))
        assertFalse(s.onChanged(2, now = 3030))
        // The system moving on its own while Frog updates it is not a pick either.
        assertTrue(s.enable(listOf(2, 3), now = 4000))
        assertFalse(s.onChanged(3, now = 4100))
        // Once the dialog opens, a change is the person's, however soon.
        s.pickerOpening()
        assertTrue(s.onChanged(2, now = 4200))
    }

    @Test fun aFreshQueryAndResetForgetWhatFrogAsked() {
        val s = SubtypeSwitches()
        s.actual(7)
        assertFalse(s.switchTo(7, now = 0))
        assertTrue(s.switchTo(8, now = 0))
        s.reset()
        assertNull(s.current)
        assertTrue(s.enable(listOf(1), now = 0))
        assertFalse(s.onChanged(8, now = 100))
        assertTrue(s.onChanged(8, now = SubtypeSwitches.QUIET_MS))
    }

    /** method.xml declares exactly [LanguageSubtypes.all] after Frog's plain subtype, with labels from strings.xml. */
    @Test fun methodXmlDeclaresEverySubtype() {
        val android = "http://schemas.android.com/apk/res/android"
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val method = factory.newDocumentBuilder().parse(File("src/main/res/xml/method.xml")).documentElement
        assertEquals(LanguageSettingsLink.ALIAS, method.getAttributeNS(android, "languageSettingsActivity"))
        val strings = factory.newDocumentBuilder().parse(File("src/main/res/values/strings.xml")).documentElement
            .getElementsByTagName("string").let { list -> (0 until list.length).map { list.item(it) as Element } }
            .associate { it.getAttribute("name") to it.textContent }
        fun label(ref: String): String = strings.getValue(ref.removePrefix("@string/"))

        val subtypes = method.getElementsByTagName("subtype").let { list -> (0 until list.length).map { list.item(it) as Element } }
        val plain = subtypes.first()
        assertEquals("", plain.getAttributeNS(android, "subtypeId"))
        assertEquals("true", plain.getAttributeNS(android, "overridesImplicitlyEnabledSubtype"))
        assertEquals(1, subtypes.count { it.getAttributeNS(android, "overridesImplicitlyEnabledSubtype") == "true" })

        val declared = subtypes.drop(1)
        assertEquals(LanguageSubtypes.all.size, declared.size)
        declared.zip(LanguageSubtypes.all).forEach { (x, spec) ->
            fun attr(name: String) = x.getAttributeNS(android, name)
            assertEquals(spec.id.toString(), attr("subtypeId"))
            assertEquals(spec.locale, attr("imeSubtypeLocale"))
            assertEquals(spec.languageTag, attr("languageTag"))
            assertEquals("keyboard", attr("imeSubtypeMode"))
            assertEquals(spec.extraValue, attr("imeSubtypeExtraValue"))
            assertEquals("true", attr("isAsciiCapable"))
            assertEquals("@string/subtype_${spec.locale.lowercase()}", attr("label"))
            assertEquals(spec.layout.label, label(attr("layoutLabel")))
            assertTrue(label(attr("label")).isNotBlank())
        }
    }

    @Test fun theManifestRoutesLanguageSettingsToTheApp() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val alias = "android:name=\"" + LanguageSettingsLink.ALIAS.removePrefix("xyz.beffa.frog.companion") + "\""
        assertTrue(alias in manifest)
        assertTrue("android.view.inputmethod.action.IME_LANGUAGE_SETTINGS" in manifest)
    }
}
