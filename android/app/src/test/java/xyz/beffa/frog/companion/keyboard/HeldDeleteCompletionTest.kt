package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The strip a held Delete settles on one behind ([DeleteSettle.Behind]), as FrogKeyboardService asks for it
 * (behindQuery: [DeleteSettle.Behind.queryContext], no auto-correction) and lays it out ([TextRules.arrangeStrip]),
 * against the real English dictionary.
 *
 * Gboard r23c, rec_delete_hold (a 4 s hold from the end of "The quick brown fox … dinner"): light stopped
 * at "The quick brown f|" (70 deleted) and showed "fo | for | football", dark at "The quick brown |" (71)
 * and showed "f | for | from". Its rec_rollover shows "f | fox | for" for "f" typed after "brown ", so the
 * model knows brown -> fox; its one-behind strip just does not ask with the words before. Frog asked with
 * them and showed "fo | fox | for".
 */
class HeldDeleteCompletionTest {
    private val text = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"
    private val en = listOf(SuggestionLanguage.EN)

    private fun english(history: UserHistory = UserHistory()) =
        WordPredictor(listOf(Dictionaries.lexicon("en")), history, KeyLayout.QWERTY)

    /** Where a held run [deleted] chars long from the end of [text] settles, one behind. */
    private fun heldBack(deleted: Int): DeleteSettle.Behind {
        val cursor = text.length - deleted
        return DeleteSettle.after(text.substring(0, cursor), null, held = true, lastDeleted = text[cursor]) as DeleteSettle.Behind
    }

    /** The strip's three slots for [behind], as the service shows its answer. */
    private fun strip(behind: DeleteSettle.Behind, p: WordPredictor = english(), languages: List<SuggestionLanguage> = en): List<String> {
        val r = p.suggest(behind.typed, behind.queryContext(languages), false)
        val emoji = if (r.typedIsValid && r.autoCorrection == null) ShippedEmoji.pick(r.typed, r.emoji) else null
        val slots = TextRules.arrangeStrip(r.typed, r.suggestions, r.autoCorrection, emoji, r.besideEmoji)
        return slots.words.mapIndexed { i, w -> if (i == 1 && slots.emoji != null) slots.emoji else w }
    }

    @Test fun seventyDeletedShowsForInTheCentreNotFox() {
        val fo = heldBack(70)
        assertEquals("fo", fo.typed)
        assertEquals("brown", fo.context.previous)
        val slots = strip(fo)
        assertEquals("fo", slots[0])
        assertEquals("for", slots[1])
        assertNotEquals("fox", slots[1])
    }

    @Test fun seventyOneDeletedShowsGboardsStrip() {
        val f = heldBack(71)
        assertEquals("f", f.typed)
        assertEquals(listOf("f", "for", "from"), strip(f))
    }

    /** Learning does not bring the context back: "fox" used 4 times after "The quick brown" still leaves "for" in the centre. */
    @Test fun learnedFoxStaysOutOfTheCentre() {
        val history = UserHistory()
        repeat(4) { history.learn("fox", "brown", 1, false, "quick") }
        assertEquals(4, history.count("fox"))
        val p = english(history)
        assertEquals("for", strip(heldBack(70), p)[1])
        assertEquals("for", strip(heldBack(71), p)[1])
    }

    /** With the words before it (as typing "f" after "brown " asks), "fox" still leads, as on Gboard's rec_rollover. */
    @Test fun typedAfterBrownFoxStillLeads() {
        val r = english().suggest("fo", TextRules.typingContext("The quick brown "), false)
        assertEquals("fox", r.suggestions.first { it != "fo" })
    }

    /** Schweizerdeutsch asks in the context as it stood: its behaviour is unchanged. */
    @Test fun schweizerdeutschKeepsTheContext() {
        val fo = heldBack(70)
        assertTrue(fo.queryContext(listOf(SuggestionLanguage.GSW, SuggestionLanguage.DE)) === fo.context)
    }
}
