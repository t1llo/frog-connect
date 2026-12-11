package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.CommitRules.OnClose

/**
 * [CommitRules], what the keyboard service decides as a word ends: Schweizerdeutsch commits what was typed
 * and learns no unfinished word, every other language corrects and keeps as before, both switches decide.
 */
class CommitRulesTest {
    private val gsw = SuggestionLanguage.GSW
    private val de = SuggestionLanguage.DE
    private val en = SuggestionLanguage.EN

    private fun prefs(vararg values: Pair<String, Any>) = KeyboardPrefs(MemoryPrefs(*values))

    private fun commits(prefs: KeyboardPrefs, language: SuggestionLanguage, suggestionsOff: Boolean = false, autocorrectOff: Boolean = false) =
        CommitRules.correctsOnCommit(prefs, language, asked = true, suggestionsOff = suggestionsOff, autocorrectOff = autocorrectOff)

    private fun asks(
        prefs: KeyboardPrefs,
        language: SuggestionLanguage,
        typed: String = "hallp",
        autocorrectOff: Boolean = false,
        glued: Boolean = false,
        resumed: Boolean = false,
        rejected: Boolean = false,
    ) = CommitRules.asksCorrection(prefs, language, typed, autocorrectOff, glued, resumed, rejected)

    /** Space, punctuation and Enter commit what was typed in Schweizerdeutsch, with the master switch on. */
    @Test fun spaceCorrectsNothingInSchweizerdeutschByDefault() {
        val on = prefs()
        assertTrue(on.autocorrect)
        assertFalse(commits(on, gsw))
        assertFalse(asks(on, gsw))
        for (lang in SuggestionLanguage.entries - gsw) {
            assertTrue(lang.id, commits(on, lang))
            assertTrue(lang.id, asks(on, lang))
        }
    }

    @Test fun bothSwitchesDecide() {
        val masterOff = prefs("autocorrect" to false)
        assertFalse(commits(masterOff, de))
        assertFalse(asks(masterOff, de))
        val p = prefs()
        p.setAutocorrectFor(gsw, true)
        assertTrue(commits(p, gsw))
        assertTrue(asks(p, gsw))
        p.setAutocorrectFor(de, false)
        assertFalse(commits(p, de))
        assertFalse(asks(p, de))
        assertTrue(commits(p, en))
        p.autocorrect = false
        assertFalse(commits(p, gsw))
    }

    @Test fun theFieldAndTheWordDecideAsBefore() {
        val p = prefs()
        assertFalse(CommitRules.correctsOnCommit(p, de, asked = false, suggestionsOff = false, autocorrectOff = false))
        assertFalse(commits(p, de, suggestionsOff = true))
        assertFalse(commits(p, de, autocorrectOff = true))
        assertFalse(asks(p, de, typed = ""))
        assertFalse(asks(p, de, autocorrectOff = true))
        assertFalse(asks(p, de, glued = true))
        assertFalse(asks(p, de, resumed = true))
        assertFalse(asks(p, de, rejected = true))
    }

    @Test fun piecesOfAddressesAreLearnedOnlyOutsideSchweizerdeutsch() {
        assertTrue(CommitRules.learnsCommitted(gsw, glued = false))
        assertFalse(CommitRules.learnsCommitted(gsw, glued = true))
        for (lang in SuggestionLanguage.entries - gsw) {
            assertTrue(CommitRules.learnsCommitted(lang, glued = true))
            assertTrue(CommitRules.learnsCommitted(lang, glued = false))
        }
    }

    /** A word still being typed as its field closes: kept as typed elsewhere, never a first use in Schweizerdeutsch. */
    @Test fun aWordLeftUnfinishedInAClosingField() {
        fun close(
            p: KeyboardPrefs,
            language: SuggestionLanguage,
            composing: String = "wett",
            learning: Boolean = true,
            resumed: Boolean = false,
            glued: Boolean = false,
            autocorrectOff: Boolean = false,
        ) = CommitRules.onFieldClose(p, language, composing, learning, resumed, glued, autocorrectOff)
        val p = prefs()
        assertEquals(OnClose.NOTHING, close(p, gsw))
        assertEquals(OnClose.NOTHING, close(p, gsw, autocorrectOff = true))
        p.setAutocorrectFor(gsw, true)
        assertEquals(OnClose.NOTHING, close(p, gsw))
        // Every other language as before: kept where Space could correct it, else learned.
        assertEquals(OnClose.KEEP, close(p, de))
        assertEquals(OnClose.LEARN, close(p, de, glued = true))
        assertEquals(OnClose.LEARN, close(p, de, autocorrectOff = true))
        assertEquals(OnClose.NOTHING, close(p, de, composing = ""))
        assertEquals(OnClose.NOTHING, close(p, de, learning = false))
        assertEquals(OnClose.NOTHING, close(p, de, resumed = true))
        p.setAutocorrectFor(de, false)
        assertEquals(OnClose.LEARN, close(p, de))
        assertEquals(OnClose.KEEP, close(p, en))
        p.autocorrect = false
        assertEquals(OnClose.LEARN, close(p, en))
    }
}
