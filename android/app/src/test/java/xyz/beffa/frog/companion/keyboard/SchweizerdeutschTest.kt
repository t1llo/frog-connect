package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.ui.autocorrectCaption
import java.util.Locale

/**
 * Schweizerdeutsch (gsw) as a language: its definition, how it is read from and saved to the prefs, its keys
 * and subtype, and the per-language auto-correction switch it brought (off for it, on for the others).
 */
class SchweizerdeutschTest {
    private val gsw = SuggestionLanguage.GSW
    private val de = SuggestionLanguage.DE
    private val en = SuggestionLanguage.EN

    @Test fun isSwissGermanOnQwertzReadingGermansDictionary() {
        assertEquals(gsw, SuggestionLanguage.byId("gsw"))
        assertEquals("Schweizerdeutsch", gsw.label)
        assertEquals("GSW", gsw.shortCode)
        assertEquals(Locale.forLanguageTag("de-CH"), gsw.locale)
        assertEquals(KeyLayout.QWERTZ, KeyLayout.defaultFor(gsw.locale))
        assertEquals(KeyLayout.QWERTZ, KeyboardPrefs(MemoryPrefs()).layoutFor(gsw))
        assertEquals("de", gsw.dictionary)
        assertTrue(gsw.ownWordsFirst)
        assertFalse(gsw.autocorrectByDefault)
        // Every other language reads its own dictionary and corrects by default, as before.
        for (lang in SuggestionLanguage.entries - gsw) {
            assertEquals(lang.id, lang.dictionary)
            assertFalse(lang.ownWordsFirst)
            assertTrue(lang.autocorrectByDefault)
        }
    }

    @Test fun readsAndSavesWithTheOtherLanguages() {
        val raw = MemoryPrefs("suggestion_languages" to "gsw,de,xx")
        val prefs = KeyboardPrefs(raw)
        assertEquals(listOf(gsw, de), prefs.suggestionLanguages)
        prefs.suggestionLanguages = listOf(de, gsw, en)
        assertEquals("de,gsw,en", raw.values["suggestion_languages"])
        assertEquals(listOf(de, gsw, en), prefs.suggestionLanguages)
    }

    /** The old "de_ch" was German typed on the Swiss keys, not this language: it stays German. */
    @Test fun theOldSwissLayoutStaysGerman() {
        assertEquals(listOf(de, en), KeyboardPrefs(MemoryPrefs("languages" to "de_ch,en")).suggestionLanguages)
        val prefs = KeyboardPrefs(MemoryPrefs("suggestion_languages" to "de", "active_language" to "de_ch"))
        assertEquals(KeyLayout.QWERTZ, prefs.layoutFor(de))
        assertEquals(KeyLayout.QWERTZ, prefs.layoutFor(gsw))
    }

    @Test fun switchesWithTheGlobeAndTheChangeKeyboardDialog() {
        assertEquals(listOf(de, gsw), SuggestionLanguage.afterGlobe(listOf(gsw, de)))
        assertEquals(listOf(gsw, de), SuggestionLanguage.afterGlobe(listOf(de, gsw)))
        assertEquals("GSW • DE", SuggestionLanguage.spaceLabel(listOf(gsw, de)))
        val spec = LanguageSubtypes.specFor(gsw, KeyLayout.QWERTZ, "CH")
        assertEquals("de_CH", spec.locale)
        assertEquals("de-CH", spec.languageTag)
        assertEquals("Schweizerdeutsch", spec.displayName)
        assertEquals(spec, LanguageSubtypes.byId(spec.id))
        // Germany's German stays German, also on a phone in Switzerland.
        assertEquals("de_DE", LanguageSubtypes.localeOf(de, "CH"))
        val rows = ChangeKeyboardModel.rows(listOf(de, gsw), { KeyLayout.QWERTZ }, de, "CH", emptyList(), "self")
        assertEquals(listOf("Deutsch (Deutschland)" to "QWERTZ", "Schweizerdeutsch" to "QWERTZ"), rows.map { it.title to it.subtitle })
        assertEquals(listOf(gsw, de), ChangeKeyboardModel.languagesAfter(listOf(de, gsw), rows[1].target as ChangeKeyboardModel.Target.Language))
    }

    @Test fun itsLettersHaveUmlautsAndNoSharpS() {
        val keys = Layouts.letters(FieldKind.TEXT, false, KeyLayout.QWERTZ, listOf(gsw), showLanguageKey = true).rows.flatten()
        fun popup(letter: String) = keys.first { it.type == KeyType.CHAR && it.text == letter }.popup
        assertTrue("ä" in popup("a"))
        assertTrue("ö" in popup("o"))
        assertTrue("ü" in popup("u"))
        assertFalse("ß" in popup("s"))
        assertEquals("z", keys.filter { it.type == KeyType.CHAR }[5].text)
    }

    @Test fun readsOneDictionaryPerLanguageGermanForSchweizerdeutsch() {
        assertEquals(listOf("de", "en"), SuggestionLanguage.dictionariesFor(listOf("gsw", "de", "en")))
        assertEquals(listOf("de"), SuggestionLanguage.dictionariesFor(listOf("gsw")))
        assertEquals(listOf("de", "en"), SuggestionLanguage.dictionariesFor(listOf("gsw", "en")))
        assertEquals(listOf("de"), SuggestionLanguage.dictionariesFor(listOf("de", "gsw")))
        // Behind another language Schweizerdeutsch brings no German of its own: German only if it is on itself.
        assertEquals(listOf("en"), SuggestionLanguage.dictionariesFor(listOf("en", "gsw")))
        assertEquals(listOf("en", "de"), SuggestionLanguage.dictionariesFor(listOf("en", "gsw", "de")))
        assertEquals(listOf("en", "de", "fr"), SuggestionLanguage.dictionariesFor(listOf("en", "de", "fr")))
        assertTrue(SuggestionLanguage.ownWordsFirst(listOf("gsw", "en")))
        assertFalse(SuggestionLanguage.ownWordsFirst(listOf("en", "gsw")))
        assertFalse(SuggestionLanguage.ownWordsFirst(listOf("de")))
        assertFalse(SuggestionLanguage.ownWordsFirst(emptyList()))
    }

    /**
     * A phone set to Swiss German keeps the English it had before Schweizerdeutsch existed (the default is
     * read anew each time, never saved): a language without corrections is the person's own choice.
     */
    @Test fun neverTheDefaultForAPhoneInSwissGerman() {
        assertEquals(listOf(en), SuggestionLanguage.defaultsFor(Locale.forLanguageTag("gsw-CH")))
        assertEquals(listOf(en), SuggestionLanguage.defaultsFor(Locale.forLanguageTag("gsw")))
        assertEquals(listOf(de, en), SuggestionLanguage.defaultsFor(Locale.forLanguageTag("de-CH")))
        assertEquals(listOf(de, en), SuggestionLanguage.defaultsFor(Locale.GERMANY))
    }

    /** A piece of an address ("gmail" of "me@gmail") is no word of Schweizerdeutsch; elsewhere it is learned as before. */
    @Test fun learnsEveryWordButPiecesOfAddressesInSchweizerdeutsch() {
        assertTrue(gsw.learnsWord(glued = false))
        assertFalse(gsw.learnsWord(glued = true))
        for (lang in SuggestionLanguage.entries - gsw) {
            assertTrue(lang.learnsWord(glued = true))
            assertTrue(lang.learnsWord(glued = false))
        }
    }

    @Test fun autoCorrectionIsPerLanguageAndOffForSchweizerdeutsch() {
        val raw = MemoryPrefs()
        val prefs = KeyboardPrefs(raw)
        assertTrue(prefs.autocorrect)
        for (lang in SuggestionLanguage.entries - gsw) {
            assertTrue(lang.name, prefs.autocorrectFor(lang))
            assertTrue(lang.name, prefs.correctsIn(lang))
        }
        assertFalse(prefs.autocorrectFor(gsw))
        assertFalse(prefs.correctsIn(gsw))

        prefs.setAutocorrectFor(gsw, true)
        assertEquals(true, raw.values["autocorrect_gsw"])
        assertTrue(prefs.correctsIn(gsw))
        // Its default is stored as no choice.
        prefs.setAutocorrectFor(gsw, false)
        assertFalse("autocorrect_gsw" in raw.values)
        assertFalse(prefs.correctsIn(gsw))

        prefs.setAutocorrectFor(de, false)
        assertFalse(prefs.correctsIn(de))
        assertTrue(prefs.correctsIn(en))
        prefs.setAutocorrectFor(de, true)
        assertFalse("autocorrect_de" in raw.values)
    }

    /** The one switch older versions had stays the master: their prefs need no moving, and off still means off. */
    @Test fun theOldSwitchIsTheMaster() {
        val off = KeyboardPrefs(MemoryPrefs("autocorrect" to false, "suggestion_languages" to "de,en"))
        for (lang in SuggestionLanguage.entries) assertFalse(lang.name, off.correctsIn(lang))
        // Each language keeps its own switch underneath it.
        assertTrue(off.autocorrectFor(de))
        off.autocorrect = true
        assertTrue(off.correctsIn(de))
        assertFalse(off.correctsIn(gsw))

        val on = KeyboardPrefs(MemoryPrefs("autocorrect" to true, "suggestion_languages" to "de,en"))
        assertTrue(on.correctsIn(de))
        assertTrue(on.correctsIn(en))
    }

    @Test fun settingsSayWhatEachSwitchDoes() {
        assertEquals("Auto-correction is off for every language.", autocorrectCaption(de, on = true, master = false))
        assertEquals("Auto-correction is off for every language.", autocorrectCaption(gsw, on = false, master = false))
        assertNull(autocorrectCaption(de, on = true, master = true))
        assertEquals("Space keeps what you type.", autocorrectCaption(de, on = false, master = true))
        assertTrue(autocorrectCaption(gsw, on = false, master = true)!!.startsWith("Space keeps what you type."))
        assertTrue("never into German" in autocorrectCaption(gsw, on = true, master = true)!!)
    }

    /** First-use learning: "guet" typed once is offered for "gu" from then on, before German's "gut". */
    @Test fun aWordUsedOnceIsSuggestedFromItsFirstLetters() {
        val history = UserHistory()
        history.learn("guet", null)
        val p = WordPredictor(listOf(Dictionaries.lexicon(gsw.dictionary)), history, KeyLayout.QWERTZ, ownWordsFirst = true)
        assertEquals("guet", p.suggest("gu", TypingContext.NONE).suggestions.first())
        assertNull(p.suggest("gu", TypingContext.NONE).autoCorrection)
    }
}
