package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LateCorrectionTest {
    /** "hello teh " typed fast: Space committed "teh " as typed, the cursor at 10. */
    private val late = LateCorrection("teh", " ", TypingContext("hello"), at = 10)

    private fun replacement(
        fix: String? = "the",
        word: String = "",
        selStart: Int = 10 + word.length,
        selEnd: Int = selStart,
        before: CharSequence? = "hello teh ",
    ) = late.replacement(fix, word, selStart, selEnd) { before }

    @Test fun appliesWhileNothingHappenedSince() {
        assertEquals("the ", replacement())
        assertEquals("the ", replacement(before = "teh "))
        assertEquals("the ", replacement(before = "Hi, teh "))
    }

    /** Space followed at once by the next word's letters: the correction still lands, before the word. */
    @Test fun appliesWhileTheNextWordIsTypedRightAfterIt() {
        assertEquals("the ", replacement(word = "w"))
        assertEquals("the ", replacement(word = "wor"))
        // The cursor is no longer at the word's end: it moved.
        assertNull(replacement(word = "w", selStart = 10))
        assertNull(replacement(word = "wo", selStart = 11))
        // The word began somewhere else: the text before it is not what Space committed.
        assertNull(replacement(word = "w", before = "hello teh a "))
        assertNull(replacement(word = "w", before = "hello teh"))
    }

    @Test fun leavesTheWordWhenThereIsNothingToApply() {
        assertNull(replacement(fix = null))
        assertNull(replacement(fix = "teh"))
        assertNull(replacement(fix = null, word = "w"))
    }

    /** The person moved on: the cursor moved or a selection made, the text changed, another word finished. */
    @Test fun leavesTheWordOnceThePersonMovedOn() {
        assertNull(replacement(selStart = 11, selEnd = 11))
        assertNull(replacement(selStart = 6, selEnd = 10))
        assertNull(replacement(selStart = -1, selEnd = -1))
        assertNull(replacement(before = "hello teh"))
        assertNull(replacement(before = "hello the "))
        assertNull(replacement(before = null))
        // Only a whole word: "teh " that ends a longer word is not the one Space committed.
        assertNull(replacement(before = "hello xteh "))
        // A whole word and its space typed after it ("teh a |"): the cursor is past it.
        assertNull(replacement(selStart = 12, before = "hello teh a "))
    }

    @Test fun readsTheTextOnlyWhenTheRestFits() {
        var reads = 0
        late.replacement("the", "", selStart = 3, selEnd = 3) { reads++; "hello teh " }
        late.replacement("the", "w", selStart = 10, selEnd = 10) { reads++; "hello teh " }
        late.replacement(null, "", selStart = 10, selEnd = 10) { reads++; "hello teh " }
        assertEquals(0, reads)
    }

    @Test fun keepsTheSeparator() {
        val comma = LateCorrection("dont", "", TypingContext.NONE, at = 4)
        assertEquals("don't", comma.replacement("don't", "", 4, 4) { "dont" })
    }

    /** "hello teh " + "wo" being typed: one batch, the word kept composing, the cursor at its end. */
    @Test fun appliesBeforeTheWordBeingTypedAndKeepsIt() {
        val (editor, mirror) = typed("hello teh ", word = "wo")
        val calls = ArrayList<String>()
        val replacement = late.replacement("the", "wo", mirror.expectedStart, mirror.expectedEnd) { mirror.known() }
        assertEquals("the ", replacement)
        late.apply(replacement!!, "wo", recording(editor, calls), mirror)
        assertEquals("hello the wo", editor.text.toString())
        assertEquals("wo", editor.composingText)
        assertEquals(12, editor.selStart)
        assertEquals(listOf("begin", "compose:", "delete:4", "commit:the ", "compose:wo", "end"), calls)
        // Selection and composing region end where they were, so the editor reports nothing; the mirror
        // follows the edit and knows the new text before the word.
        assertEquals(0, editor.reports.size)
        assertEquals(12, mirror.expectedStart)
        assertEquals("hello the ", mirror.known().toString())
        assertEquals(SelectionReport.CURRENT, mirror.onSelection(12, 12, 10, 12))
    }

    /** A fix of another length moves the word: the editor reports the batch once, as the mirror expects. */
    @Test fun aLongerFixMovesTheWordBeingTyped() {
        val dont = LateCorrection("dont", " ", TypingContext("I"), at = 7)
        val (editor, mirror) = typed("I dont ", word = "k")
        val replacement = dont.replacement("don't", "k", mirror.expectedStart, mirror.expectedEnd) { mirror.known() }!!
        dont.apply(replacement, "k", recording(editor, ArrayList()), mirror)
        assertEquals("I don't k", editor.text.toString())
        assertEquals("k", editor.composingText)
        assertEquals(9, mirror.expectedStart)
        val r = editor.reports.single()
        assertEquals(SelectionReport.CURRENT, mirror.onSelection(r[2], r[3], r[4], r[5]))
        assertEquals("I don't ", mirror.known().toString())
    }

    @Test fun appliesRightBeforeTheCursor() {
        val (editor, mirror) = typed("hello teh ", word = "")
        val replacement = late.replacement("the", "", mirror.expectedStart, mirror.expectedEnd) { mirror.at(10, 10) }!!
        late.apply(replacement, "", recording(editor, ArrayList()), mirror)
        assertEquals("hello the ", editor.text.toString())
        assertEquals(10, editor.selStart)
        assertEquals("hello the ", mirror.at(10, 10).toString())
    }

    @Test fun theNextWordsContextFollowsTheCorrection() {
        val typedThen = late.context.then("teh")
        assertEquals(late.context.then("the"), late.corrected(typedThen, "the"))
        assertEquals(TypingContext("you"), late.corrected(TypingContext("you"), "the"))
        assertNull(late.corrected(null, "the"))
        // After punctuation the word was not followed by a space: nothing follows it to fix.
        val comma = LateCorrection("teh", "", TypingContext("hello"), at = 9)
        assertEquals(typedThen, comma.corrected(typedThen, "the"))
    }

    @Test fun theTextBeforeTheWordFromARead() {
        assertEquals("hello teh ", LateCorrection.beforeWord("hello teh wo", "wo").toString())
        assertNull(LateCorrection.beforeWord("hello teh w", "wo"))
        assertNull(LateCorrection.beforeWord(null, "wo"))
    }

    /** A field holding [committed] as the keyboard typed it (the mirror following), then [word] being composed. */
    private fun typed(committed: String, word: String): Pair<FakeEditor, BeforeCursorMirror> {
        val editor = FakeEditor()
        val mirror = BeforeCursorMirror { 0L }
        mirror.restart(0, 0)
        mirror.remember("", 64, 0)
        editor.commitText(committed)
        mirror.committed(committed)
        if (word.isNotEmpty()) {
            editor.setComposingText(word)
            mirror.composing(word.length)
        }
        editor.reports.clear()
        // The editor's reports of those edits came.
        mirror.onSelection(editor.selStart, editor.selEnd, editor.compStart, editor.compEnd)
        return editor to mirror
    }

    private fun recording(editor: FakeEditor, calls: MutableList<String>) = object : LateCorrection.Editor {
        override fun beginBatchEdit() {
            calls += "begin"
            editor.beginBatchEdit()
        }
        override fun endBatchEdit() {
            calls += "end"
            editor.endBatchEdit()
        }
        override fun compose(text: CharSequence) {
            calls += "compose:$text"
            editor.setComposingText(text)
        }
        override fun deleteSurroundingText(beforeLength: Int) {
            calls += "delete:$beforeLength"
            editor.deleteSurroundingText(beforeLength)
        }
        override fun commitText(text: CharSequence) {
            calls += "commit:$text"
            editor.commitText(text)
        }
    }
}
