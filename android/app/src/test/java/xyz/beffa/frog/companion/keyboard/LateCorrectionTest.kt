package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LateCorrectionTest {
    /** "hello teh " typed fast: Space committed "teh " as typed, the cursor at 10. */
    private val late = LateCorrection("teh", " ", TypingContext("hello"), at = 10)

    private fun replacement(
        fix: String? = "the",
        composing: Boolean = false,
        selStart: Int = 10,
        selEnd: Int = 10,
        before: CharSequence? = "hello teh ",
    ) = late.replacement(fix, composing, selStart, selEnd) { before }

    @Test fun appliesWhileNothingHappenedSince() {
        assertEquals("the ", replacement())
        assertEquals("the ", replacement(before = "teh "))
        assertEquals("the ", replacement(before = "Hi, teh "))
    }

    @Test fun leavesTheWordWhenThereIsNothingToApply() {
        assertNull(replacement(fix = null))
        assertNull(replacement(fix = "teh"))
    }

    /** The person moved on: a new word begun, the cursor moved or a selection made, the text changed. */
    @Test fun leavesTheWordOnceThePersonMovedOn() {
        assertNull(replacement(composing = true))
        assertNull(replacement(selStart = 11, selEnd = 11))
        assertNull(replacement(selStart = 6, selEnd = 10))
        assertNull(replacement(selStart = -1, selEnd = -1))
        assertNull(replacement(before = "hello teh"))
        assertNull(replacement(before = "hello the "))
        assertNull(replacement(before = null))
        // Only a whole word: "teh " that ends a longer word is not the one Space committed.
        assertNull(replacement(before = "hello xteh "))
    }

    @Test fun readsTheTextOnlyWhenTheRestFits() {
        var reads = 0
        late.replacement("the", composing = true, selStart = 10, selEnd = 10) { reads++; "hello teh " }
        late.replacement("the", composing = false, selStart = 3, selEnd = 3) { reads++; "hello teh " }
        assertEquals(0, reads)
    }

    @Test fun keepsTheSeparator() {
        val comma = LateCorrection("dont", "", TypingContext.NONE, at = 4)
        assertEquals("don't", comma.replacement("don't", false, 4, 4) { "dont" })
    }
}
