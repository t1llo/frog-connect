// Adapted from Hex (https://github.com/anomalyco/hex), Copyright (c) 2026 Christopher Langton, MIT License.
// The field types and what Gboard does in each are Hex's black-box measurements (FieldTypingTest, SpaceRules).
package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldTypingTest {
    private fun text(variation: Int = InputType.TYPE_TEXT_VARIATION_NORMAL, flags: Int = 0, options: Int = 0) =
        FieldTyping.of(InputType.TYPE_CLASS_TEXT or variation or flags, options)

    @Test fun aPlainTextFieldGetsWordsAutocorrectionAndThePeriod() {
        val plain = text()
        assertEquals(FieldTyping.TEXT, plain)
        assertTrue(plain.periodOnDoubleSpace)
        val message = text(InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertEquals(FieldTyping.TEXT, message)
    }

    @Test fun noPersonalisedLearningKeepsWordsAndAutocorrectionButLearnsNothing() {
        // A browser's incognito tab: the flag only says that nothing typed there is learned.
        val private = text(options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertTrue(private.words)
        assertTrue(private.corrects)
        assertFalse(private.learns)
    }

    /** The hard rule: no autocorrection and no double-space period in an address, ever. */
    @Test fun urlFieldsOfferWordsButChangeNothingTyped() {
        val url = text(InputType.TYPE_TEXT_VARIATION_URI)
        assertTrue(url.words)
        assertFalse(url.corrects)
        assertTrue(url.exact)
        assertFalse(url.periodOnDoubleSpace)
        // Addresses and searches are nobody's vocabulary: nothing typed there is learned.
        assertFalse(url.learns)
        // Chrome's address bar (a web search field too): URI | NO_SUGGESTIONS, imeOptions 0x12000002.
        val omnibox = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertEquals(0x80011, omnibox)
        for (options in listOf(0x12000002, 0x12000002 or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)) {
            val chrome = FieldTyping.of(omnibox, options)
            assertTrue(chrome.words)
            assertFalse(chrome.corrects)
            assertTrue(chrome.exact)
            assertFalse(chrome.periodOnDoubleSpace)
            assertFalse(chrome.learns)
        }
    }

    @Test fun fieldsThatAskForNoSuggestionsKeepWordsWithoutAutocorrection() {
        // A search box or a filter: the app offers no suggestions of its own, the keyboard still offers words.
        val filter = text(InputType.TYPE_TEXT_VARIATION_FILTER)
        assertTrue(filter.words)
        assertFalse(filter.corrects)
        for (flags in listOf(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)) {
            val field = text(flags = flags)
            assertTrue("flags $flags", field.words)
            assertFalse("flags $flags", field.corrects)
            assertFalse("flags $flags", field.exact)
            assertTrue("flags $flags", field.learns)
        }
        // The Google app's search box: TEXT | MULTI_LINE | NO_SUGGESTIONS, where Gboard keeps its words and swipes.
        val search = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertEquals(0xa0001, search)
        val google = FieldTyping.of(search, 0)
        assertTrue(google.words)
        assertFalse(google.corrects)
        assertFalse(google.exact)
        assertTrue(google.periodOnDoubleSpace)
    }

    @Test fun secretsAddressesNumbersAndRawEditorsTakeNoWords() {
        val none = listOf(
            text(InputType.TYPE_TEXT_VARIATION_PASSWORD),
            text(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            text(InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
            text(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
            text(InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS),
            FieldTyping.of(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 0),
            FieldTyping.of(InputType.TYPE_CLASS_NUMBER, 0),
            FieldTyping.of(InputType.TYPE_CLASS_PHONE, 0),
            FieldTyping.of(InputType.TYPE_CLASS_DATETIME, 0),
            // TYPE_NULL (a terminal), with or without a flag.
            FieldTyping.of(InputType.TYPE_NULL, 0),
            FieldTyping.of(InputType.TYPE_NULL or InputType.TYPE_TEXT_FLAG_MULTI_LINE, 0),
        )
        for (field in none) {
            assertFalse("$field", field.words)
            assertFalse("$field", field.corrects)
            assertFalse("$field", field.exact)
            assertFalse("$field", field.learns)
            assertFalse("$field", field.periodOnDoubleSpace)
        }
    }

    @Test fun aMarkAfterAPickedWordTakesItsSpace() {
        // Anywhere: punctuation that attaches to the word takes the space and puts it back after itself.
        for (mark in listOf(".", ",", "!", "?", ";", ":", ")", "…")) {
            assertTrue(mark, TextRules.takesPickedSpace(mark, exact = false))
            assertTrue(mark, TextRules.movesPickedSpace(mark, exact = false))
        }
        for (mark in listOf("/", "-", "'", "@", "(", "a")) assertFalse(mark, TextRules.takesPickedSpace(mark, exact = false))
        // In an address: "github" picked, then "." or "/" gives "github." or "github/", with no space after.
        for (mark in listOf(".", "/", "-", ",", ")", "?")) {
            assertTrue(mark, TextRules.takesPickedSpace(mark, exact = true))
            assertFalse(mark, TextRules.movesPickedSpace(mark, exact = true))
        }
        for (mark in listOf("@", "(", "#", "a", "./")) assertFalse(mark, TextRules.takesPickedSpace(mark, exact = true))
    }
}
