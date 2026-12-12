package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Partway through a word that is not one yet, the strip completes it before offering the words it might be
 * a slip for: Gboard shows "te | telling | texting" after "you", where Frog showed the slips "te | to | the".
 * Space's decisions (the auto-correction, bold in the centre) are left as they were.
 */
class MidWordCompletionTest {
    private val en = WordPredictor(listOf(Dictionaries.lexicon("en")), UserHistory(), KeyLayout.QWERTY)
    private val afterYou = TypingContext.START.then("you")

    private fun strip(typed: String, context: TypingContext, p: WordPredictor = en): TextRules.StripSlots {
        val r = p.suggest(typed, context)
        val emoji = if (r.typedIsValid && r.autoCorrection == null) r.emoji.firstOrNull() else null
        return TextRules.arrangeStrip(r.typed, r.suggestions, r.autoCorrection, emoji, r.besideEmoji)
    }

    @Test fun oneLetterIsCompleted() {
        // Frog "t | to | think", Gboard "t | today | this".
        val words = strip("t", afterYou).words
        assertTrue(words.toString(), words[1].startsWith("t") && words[2].startsWith("t"))
    }

    @Test fun twoLettersWithCommonCompletionsAreCompletedNotCorrected() {
        // Was "te | to | the"; now "te | tell | team" (Gboard "te | telling | texting").
        val words = strip("te", afterYou).words
        assertEquals("te", words[0])
        for (w in words.drop(1)) {
            assertTrue(words.toString(), w.startsWith("te"))
            assertFalse(words.toString(), w == "to" || w == "the")
        }
        // The same without context and at a sentence start ("te | tell | team").
        for (context in listOf(TypingContext.NONE, TypingContext.START)) {
            val plain = strip("te", context).words
            assertTrue(plain.toString(), plain.drop(1).all { it.startsWith("te") })
        }
    }

    @Test fun aSlipWithNoCommonCompletionKeepsItsCorrection() {
        val r = en.suggest("teh", afterYou)
        assertEquals("the", r.autoCorrection)
        val slots = strip("teh", afterYou)
        assertEquals("the", slots.words[slots.autoIndex])
        assertEquals(1, slots.autoIndex)
        assertEquals(listOf("teh", "the", "they"), slots.words)
    }

    @Test fun correctionsAndTheirAlternativesStay() {
        val autos = mapOf(
            "helo" to "hello", "hte" to "the", "adn" to "and", "jsut" to "just", "wprld" to "world", "thw" to "the",
        )
        val wrong = ArrayList<String>()
        for (context in listOf(TypingContext.NONE, afterYou)) {
            for ((typed, want) in autos) {
                val slots = strip(typed, context)
                if (slots.autoIndex != 1 || slots.words[1] != want) wrong.add("$typed $context -> ${slots.words}")
            }
            if ("help" !in strip("helo", context).words) wrong.add("helo $context lacks help")
            if ("brown" !in strip("brow", context).words) wrong.add("brow $context lacks brown")
            if ("quick" !in strip("quic", context).words) wrong.add("quic $context lacks quick")
        }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
    }

    /** "sa": the slips "as" and "a" no longer take a slot from "say" ("sa | said | say"). */
    @Test fun shortSlipsFollowCommonCompletions() {
        assertEquals(listOf("sa", "said", "say"), strip("sa", TypingContext.NONE).words)
        assertEquals(listOf("kn", "know", "knew"), strip("kn", afterYou).words)
        // A word typed right is untouched: "he | her | here" after "you".
        assertEquals(listOf("he", "her", "here"), strip("he", afterYou).words)
    }

    /**
     * A shorter word the letters type past ("he" for "hee") stays behind the slips as well as the completions:
     * the rule never lets it climb into a slot the base gave a slip or a completion.
     */
    @Test fun aWordTypedPastStaysBehindSlipsAndCompletions() {
        assertEquals(listOf("hee", "her", "heel"), strip("hee", afterYou).words)
        assertEquals(listOf("dor", "door", "dorsal"), strip("dor", TypingContext.START.then("the")).words)
        assertEquals(listOf("soo", "soon", "some"), strip("soo", TypingContext.START).words)
        assertEquals(listOf("ir", "it", "iron"), strip("ir", TypingContext.NONE).words)
        assertEquals(listOf("ar", "are", "area"), strip("ar", TypingContext.START.then("what")).words)
        // At a sentence start "he" and "I" are the base's own picks for "hee" and "ir", left as they were.
        for ((typed, past) in listOf("hee" to "he", "dor" to "do", "soo" to "so", "ir" to "I", "irr" to "I", "tor" to "to")) {
            for (context in listOf(TypingContext.NONE, afterYou)) {
                assertFalse("$typed $context", past in strip(typed, context).words)
            }
        }
    }

    /** An apostrophe form or another case of the typed word is not a slip: Space and the strip keep them. */
    @Test fun apostropheAndCaseFormsAreNotSlips() {
        assertEquals("don't", en.suggest("dont", TypingContext.NONE).autoCorrection)
        assertEquals("I'm", en.suggest("im", TypingContext.NONE).autoCorrection)
        assertEquals("Monday", en.suggest("monday", TypingContext.NONE).suggestions.first())
    }

    /**
     * Schweizerdeutsch (own words first) keeps the order it had: the rule is never applied there. The lists
     * are gboard/r23-base's own output (this test passes against the base WordPredictor unchanged).
     */
    @Test fun ownWordsFirstOrderIsUnchanged() {
        val own = WordPredictor(listOf(Dictionaries.lexicon("en")), UserHistory(), KeyLayout.QWERTY, ownWordsFirst = true)
        assertEquals(listOf("to", "the", "tell", "team"), own.suggest("te", afterYou).suggestions)
        val gsw = WordPredictor(
            listOf(Dictionaries.lexicon("de")), UserHistory().apply { learn("chunsch", null) }, KeyLayout.QWERTZ, ownWordsFirst = true,
        )
        assertEquals(listOf("chunsch", "China", "Chance", "Chor"), gsw.suggest("ch", TypingContext.START).suggestions)
        assertEquals(listOf("teil", "Tee", "Team", "Teile"), gsw.suggest("te", TypingContext.START).suggestions)
    }
}
