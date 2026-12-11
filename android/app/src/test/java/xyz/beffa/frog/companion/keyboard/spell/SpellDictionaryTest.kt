package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.Dictionaries

/** What the bundled dictionaries say about spelling, through [SpellDictionary]. */
class SpellDictionaryTest {
    private val en = SpellDictionary(listOf(Dictionaries.lexicon("en")))
    private val de = SpellDictionary(listOf(Dictionaries.lexicon("de")))
    private val deEn = SpellDictionary(listOf(Dictionaries.lexicon("de"), Dictionaries.lexicon("en")))

    @Test fun knowsWordsInEveryCaseTheKeyboardAccepts() {
        for (word in listOf("hello", "Hello", "HELLO", "Berlin", "BERLIN", "don't", "don’t", "I'm", "I’m", "iPhone")) {
            assertTrue(word, en.knows(word))
        }
        for (word in listOf("helo", "recieve", "berlin", "qzxv")) assertFalse(word, en.knows(word))
    }

    @Test fun germanNounsAreWrittenWithACapital() {
        assertTrue(de.knows("Haus"))
        assertTrue(de.knows("HAUS"))
        assertFalse(de.knows("haus"))
        assertTrue(de.knows("geht"))
        assertTrue(de.knows("Geht"))
    }

    @Test fun anyOfTheLanguagesWillDo() {
        assertFalse(de.knows("weekend"))
        assertTrue(deEn.knows("weekend"))
        assertTrue(deEn.knows("Wochenende"))
    }

    @Test fun partsAroundHyphensAndApostrophes() {
        assertTrue(de.knows("E-Mail-Adresse"))
        assertTrue(de.knows("geht's"))
        assertTrue(de.knows("gibt’s"))
        assertTrue(en.knows("rock'n'roll"))
        assertFalse(de.knows("E-Mial"))
        val fr = SpellDictionary(listOf(Dictionaries.lexicon("fr")))
        assertTrue(fr.knows("qu'il"))
        assertTrue(fr.knows("l'ordinateur"))
        assertFalse(fr.knows("l'ordinatuer"))
    }

    @Test fun germanCompoundsOfCommonWords() {
        for (word in listOf("Frühlingsferien", "Spielplatzregeln", "Kindergartenkinder", "Bahnhofsuhr", "himmelblau", "Sommerferienplanung")) {
            assertTrue(word, de.knows(word))
        }
        // Typos stay typos, and a noun compound written small is a slip like "haus".
        for (word in listOf("Hausaufgabem", "Spielpaltz", "Frühlingsfrien", "kindergartenkinder", "Qxzhaus")) {
            assertFalse(word, de.knows(word))
        }
    }

    @Test fun compoundsOnlyWithAGermanDictionary() {
        assertFalse(en.knows("Frühlingsferien"))
        assertFalse(en.knows("houseworkplanning"))
    }

    @Test fun swissSpellingWritesSsForSharpS() {
        assertFalse(de.knows("grüssen"))
        assertTrue(de.knows("grüssen", swissSpelling = true))
        assertTrue(de.knows("Grüsse", swissSpelling = true))
        assertTrue(de.knows("GRÜSSEN", swissSpelling = true))
        assertTrue(de.knows("Fussballplatz", swissSpelling = true))
        assertFalse(de.knows("grüssem", swissSpelling = true))
    }

    @Test fun sharpSVariants() {
        assertEquals(listOf("Straße"), SpellDictionary.sharpSVariants("Strasse"))
        assertEquals(listOf("STRAẞE"), SpellDictionary.sharpSVariants("STRASSE"))
        assertEquals(listOf("Großstraße", "Großstrasse", "Grossstraße"), SpellDictionary.sharpSVariants("Grossstrasse"))
        assertTrue(SpellDictionary.sharpSVariants("Haus").isEmpty())
    }

    @Test fun wordsNoDictionaryCanJudgeAreRight() {
        // Scripts none of the active languages is written in.
        for (word in listOf("привет", "мир", "日本語のテキスト", "مرحبا", "שלום", "Ελλάδα")) assertTrue(word, deEn.knows(word))
        // A Latin letter neither German nor English has.
        assertTrue(deEn.knows("Smørrebrød"))
        // Still a typo in letters the dictionaries have.
        assertFalse(deEn.knows("Hauss"))
        assertFalse(deEn.knows("qzxv"))
    }

    @Test fun decomposedTextIsLookedUpComposed() {
        val decomposed = "Mu\u0308nchen" // "München" with a combining diaeresis
        assertTrue(de.knows(decomposed))
        assertTrue(de.knows("Gru\u0308sse", swissSpelling = true))
        assertFalse(de.knows("Mu\u0308nchem"))
    }

    @Test fun thePersonsWordsCountForParts() {
        val mine = setOf("zorbix", "grüezi")
        val own = { word: String -> word.lowercase() in mine }
        for (word in listOf("Zorbix's", "Zorbix’s", "Zorbixs", "Grüezi-Tastatur", "Zorbix-Haus", "Grüezis")) {
            assertTrue(word, deEn.knows(word, alsoKnown = own))
            assertFalse(word, deEn.knows(word))
        }
        // The other part must still be right.
        assertFalse(deEn.knows("Grüezi-Tastatru", alsoKnown = own))
    }

    @Test fun elisionsOfListedWords() {
        val it = SpellDictionary(listOf(Dictionaries.lexicon("it")))
        for (word in listOf("all'università", "dell'anno", "nell'acqua", "sull'isola", "neanch'io", "un'altra")) assertTrue(word, it.knows(word))
        assertFalse(it.knows("all'universtià"))
        assertFalse(it.knows("qzxv'anno"))
        val fr = SpellDictionary(listOf(Dictionaries.lexicon("fr")))
        for (word in listOf("jusqu'ici", "lorsqu'il", "quelqu'un")) assertTrue(word, fr.knows(word))
    }

    @Test fun germanSeparablePrefixes() {
        for (word in listOf("zuschicken", "anschicken", "umschreiben")) assertTrue(word, de.knows(word))
        // Only before a small word, and only for a word typed small.
        assertFalse(de.knows("zuhaus"))
        assertFalse(de.knows("zuschickem"))
    }

    @Test fun spanishAndItalianVerbsWithPronouns() {
        val es = SpellDictionary(listOf(Dictionaries.lexicon("es")))
        for (word in listOf("dime", "déjame", "ayúdame", "cuéntame", "mírame", "dejame", "Dime")) assertTrue(word, es.knows(word))
        assertFalse(es.knows("ayúdamr"))
        assertFalse(es.knows("qzxvme"))
        val it = SpellDictionary(listOf(Dictionaries.lexicon("it")))
        for (word in listOf("dammelo", "vederla", "guardatelo", "dimmelo")) assertTrue(word, it.knows(word))
        assertFalse(it.knows("qzxvlo"))
        // Only with a Spanish or Italian dictionary.
        assertFalse(de.knows("dime"))
    }

    @Test fun britishSpellings() {
        for (word in listOf("colour", "Colour", "centre", "theatre", "favourite", "organise", "realised", "travelling", "grey", "neighbours", "catalogue", "defence", "analyse")) {
            assertTrue(word, en.knows(word))
        }
        for (word in listOf("colourr", "centrr", "organisse", "greyy")) assertFalse(word, en.knows(word))
        assertEquals(listOf("color"), SpellDictionary.britishToAmerican("colour"))
        assertEquals(listOf("colorise", "colourize", "colorize"), SpellDictionary.britishToAmerican("colourise"))
        assertTrue(SpellDictionary.britishToAmerican("house").isEmpty())
        // Only with an English dictionary.
        assertFalse(de.knows("colour"))
    }

    @Test fun lookupsAreQuick() {
        val words = "Morgen gehen wir mit den Kindern auf den Spielplatz und danach essen wir Frühlingsrollen im Restaurant".split(' ')
        repeat(200) { for (w in words) deEn.knows(w) }
        val started = System.nanoTime()
        repeat(200) { for (w in words) deEn.knows(w) }
        val perWord = (System.nanoTime() - started) / 1_000.0 / (200 * words.size)
        assertTrue("$perWord µs a word", perWord < 200)
    }
}
