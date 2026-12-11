package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The Frog spell checker's word rules: splitting, the words never underlined, and the verdict. */
class SpellRulesTest {
    private fun split(text: String): List<Pair<Int, String>> = SpellRules.words(text).map { it.start to it.text }

    @Test fun splitsASentenceWithEachWordsOffset() {
        assertEquals(
            listOf(0 to "Hallo", 6 to "Welt", 12 to "wie", 16 to "geht's"),
            split("Hallo Welt, wie geht's?"),
        )
    }

    @Test fun offsetsAndLengthsPointBackIntoTheText() {
        val text = "  „Grüezi“ mitenand!\n(Wie gaht’s?) E-Mail-Adresse… 👍toll"
        for (w in SpellRules.words(text)) {
            assertEquals(w.text, text.substring(w.start, w.start + w.length))
        }
        assertEquals(listOf("Grüezi", "mitenand", "Wie", "gaht’s", "E-Mail-Adresse", "toll"), SpellRules.words(text).map { it.text })
    }

    @Test fun emojiAndOtherSymbolsSeparateWords() {
        // The emoji is two chars (a surrogate pair): "toll" starts after both.
        assertEquals(listOf(0 to "super", 7 to "toll"), split("super👍toll"))
        assertEquals(listOf(0 to "und", 4 to "oder"), split("und/oder"))
        assertEquals(listOf(0 to "Hallo", 6 to "Wie"), split("Hallo.Wie"))
    }

    @Test fun nonBreakingSpacesSeparateWords() {
        assertEquals(listOf(0 to "zwei", 5 to "Wörter"), split("zwei Wörter"))
        assertEquals(listOf(0 to "10", 3 to "km"), split("10 km"))
    }

    @Test fun hyphensAndApostrophesJoinOnlyBetweenLetters() {
        assertEquals(listOf(1 to "foo"), split("-foo-"))
        assertEquals(listOf(0 to "rock'n'roll"), split("rock'n'roll"))
        assertEquals(listOf(1 to "s"), split("'s"))
        assertEquals(listOf(0 to "Ende"), split("Ende--"))
        assertEquals(listOf(0 to "a", 3 to "b"), split("a--b"))
    }

    @Test fun urlsAddressesMentionsAndTagsGiveNoWords() {
        val text = "Schau frog.app und https://example.com/a?b=c, schreib an info@example.org, @frogkeyboard oder #frösche www.example.com photo.jpg."
        assertEquals(listOf("Schau", "und", "schreib", "an", "oder"), SpellRules.words(text).map { it.text })
    }

    @Test fun abbreviationsAndNumbersStillSplit() {
        assertEquals(listOf("z", "B", "usw"), SpellRules.words("z.B. usw.").map { it.text })
        assertEquals(listOf("1", "000", "50", "Fr"), SpellRules.words("1.000,50 Fr.").map { it.text })
    }

    @Test fun emptyAndPunctuationOnlyTextHasNoWords() {
        assertTrue(SpellRules.words("").isEmpty())
        assertTrue(SpellRules.words("  ... !? — ").isEmpty())
    }

    @Test fun skipsWhole() {
        for (chunk in listOf("frog.app", "beffa.xyz/frog", "a@example.com", "@frog", "#tag", "http://x", "WWW.example.com", "notes.txt", "ende.dann")) {
            assertTrue(chunk, SpellRules.skipsWhole(chunk))
        }
        for (chunk in listOf("Hallo.Wie", "z.B", "und/oder", "hallo", "3.5", "e.g")) {
            assertFalse(chunk, SpellRules.skipsWhole(chunk))
        }
    }

    @Test fun wordsNoDictionaryNeedsToConfirm() {
        for (word in listOf("a", "I", "x", "42", "2nd", "10er", "B2B", "iPhone", "eBay", "McDonald's", "USA", "SBB", "HALLO", "OK")) {
            assertTrue(word, SpellRules.alwaysCorrect(word))
        }
        for (word in listOf("Hallo", "hallo", "STRASSE", "E-Mail", "Baden-Württemberg", "geht's", "Helo", "tset")) {
            assertFalse(word, SpellRules.alwaysCorrect(word))
        }
        assertTrue(SpellRules.alwaysCorrect("x".repeat(SpellRules.MAX_WORD + 1)))
    }

    private val on = SpellSettings(underline = true, swissGerman = false, languages = listOf("de"))
    private val nothingKnown: (String) -> Boolean = { false }

    @Test fun anUnknownWordIsMisspelled() {
        assertTrue(SpellRules.isMisspelled("Tset", on, nothingKnown, nothingKnown))
        assertFalse(SpellRules.isMisspelled("Test", on, nothingKnown) { it == "Test" })
    }

    @Test fun theSwitchOffNeverFlags() {
        val off = on.copy(underline = false)
        for (word in listOf("Tset", "qzxv", "helo")) assertFalse(SpellRules.isMisspelled(word, off, nothingKnown, nothingKnown))
    }

    @Test fun swissGermanNeverFlags() {
        val gsw = on.copy(swissGerman = true)
        for (word in listOf("Grüezi", "mitenand", "chunsch", "hüt", "Znacht", "qzxv")) {
            assertFalse(word, SpellRules.isMisspelled(word, gsw, nothingKnown, nothingKnown))
        }
    }

    @Test fun wordsTypedBeforeNeverFlag() {
        val typed = setOf("Grüezi", "Frog")
        assertFalse(SpellRules.isMisspelled("Grüezi", on, { it in typed }, nothingKnown))
        assertTrue(SpellRules.isMisspelled("Grüessli", on, { it in typed }, nothingKnown))
    }

    @Test fun cheapRulesComeFirst() {
        var asked = 0
        val counting: (String) -> Boolean = { asked++; false }
        assertFalse(SpellRules.isMisspelled("iPhone", on, counting, counting))
        assertFalse(SpellRules.isMisspelled("Tset", on.copy(underline = false), counting, counting))
        assertEquals(0, asked)
    }

    @Test fun acceptsTheKeyboardsCases() {
        val de = Locale.GERMANY
        assertTrue(SpellRules.acceptsCase("hallo", "Hallo", lowerCaseEntry = true, locale = de))
        assertTrue(SpellRules.acceptsCase("Berlin", "BERLIN", lowerCaseEntry = false, locale = de))
        assertTrue(SpellRules.acceptsCase("Berlin", "Berlin", lowerCaseEntry = false, locale = de))
        assertFalse(SpellRules.acceptsCase("Berlin", "berlin", lowerCaseEntry = false, locale = de))
        assertFalse(SpellRules.acceptsCase("Haus", "haus", lowerCaseEntry = false, locale = de))
    }

    @Test fun findsSwissGermanInTheSavedLanguages() {
        assertTrue(SpellRules.hasSwissGerman("gsw,de"))
        assertTrue(SpellRules.hasSwissGerman("de, gsw"))
        assertFalse(SpellRules.hasSwissGerman("de,en"))
        assertFalse(SpellRules.hasSwissGerman("gswx"))
        assertFalse(SpellRules.hasSwissGerman(null))
    }

    @Test fun swissSpellingFromTheSessionOrThePhone() {
        assertTrue(SpellRules.swissSpelling("de_CH", Locale.US))
        assertTrue(SpellRules.swissSpelling("de-CH", Locale.US))
        assertTrue(SpellRules.swissSpelling("gsw", Locale.US))
        assertTrue(SpellRules.swissSpelling("de", Locale.forLanguageTag("de-CH")))
        assertTrue(SpellRules.swissSpelling("en_US", Locale.forLanguageTag("en-CH")))
        assertFalse(SpellRules.swissSpelling("de", Locale.GERMANY))
        assertFalse(SpellRules.swissSpelling(null, Locale.US))
    }
}
