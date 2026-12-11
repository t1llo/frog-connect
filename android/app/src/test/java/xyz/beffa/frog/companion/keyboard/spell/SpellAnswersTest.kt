package xyz.beffa.frog.companion.keyboard.spell

import android.view.textservice.SuggestionsInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.Dictionaries
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.UserHistory
import java.util.concurrent.Executor

/** What the spell checker's session hands Android: attributes, corrections, cookie, sequence, offsets. */
class SpellAnswersTest {
    private val checker = FrogSpellChecker(
        { SpellSettings(languages = listOf("de")) },
        { false },
        SpellModels({ if (it == "de") Dictionaries.lexicon(it) else null }, { KeyLayout.QWERTZ }, { UserHistory() }, Executor { it.run() }),
    )

    @Test fun aWordAnswer() {
        val typo = SpellAnswer.of(FrogSpellChecker.Verdict(true, listOf("Haus", "Hause")), cookie = 7, sequence = 3)
        assertEquals(SpellAnswer(SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO, listOf("Haus", "Hause"), 7, 3), typo)
        val right = SpellAnswer.of(FrogSpellChecker.Verdict.RIGHT, cookie = 7, sequence = 4)
        assertEquals(SpellAnswer(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyList(), 7, 4), right)
    }

    @Test fun aSentenceAnswersEachWordAtItsOffset() {
        val text = "Das ist ein Hauss, oder?"
        val answer = SentenceAnswer.of(checker.checkSentence(text, 5, false), text.length, cookie = 11, sequence = 2)
        assertArrayEquals(intArrayOf(0, 4, 8, 12, 19), answer.offsets)
        assertArrayEquals(intArrayOf(3, 3, 3, 5, 4), answer.lengths)
        assertEquals(
            listOf(false, false, false, true, false),
            answer.answers.map { it.attributes == SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO },
        )
        // Every answer carries the sentence's cookie and sequence; only the typo has corrections.
        assertEquals(setOf(11 to 2), answer.answers.map { it.cookie to it.sequence }.toSet())
        assertEquals("Haus", answer.answers[3].suggestions.first())
        assertEquals(listOf(true, true, true, false, true), answer.answers.map { it.suggestions.isEmpty() })
    }

    @Test fun aSentenceWithoutWordsIsAnsweredWhole() {
        val text = "https://frog.app 🐸 !!"
        val answer = SentenceAnswer.of(checker.checkSentence(text, 5, false), text.length, cookie = 5, sequence = 9)
        assertArrayEquals(intArrayOf(0), answer.offsets)
        assertArrayEquals(intArrayOf(text.length), answer.lengths)
        assertEquals(listOf(SpellAnswer(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyList(), 5, 9)), answer.answers)
        assertEquals(1, SentenceAnswer.of(emptyList(), 0, 0, 0).answers.size)
    }
}
