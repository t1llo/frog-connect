package xyz.beffa.frog.companion.keyboard.glide

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.BeforeCursorMirror
import xyz.beffa.frog.companion.keyboard.TextRules
import xyz.beffa.frog.companion.keyboard.TypingContext
import java.lang.reflect.Proxy

/** [GlideContextRead]: where a glide's next-word context comes from at its touch-down. */
class GlideContextReadTest {
    /** An editor connection that counts its getTextBeforeCursor calls and answers them with [text]. */
    private class CountingConnection(private val text: String) {
        var reads = 0
        val connection: InputConnection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getTextBeforeCursor" -> {
                    reads++
                    val n = args[0] as Int
                    text.substring((text.length - n).coerceAtLeast(0))
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    Integer.TYPE -> 0
                    else -> null
                }
            }
        } as InputConnection
    }

    /**
     * r22: while the keyboard's mirror follows the cursor and knows the text before it, a glide's
     * touch-down asks the editor nothing (no getTextBeforeCursor, a blocking call into the app).
     */
    @Test fun whileTheMirrorTracksTheGlideAsksTheEditorNothing() {
        val text = "see you "
        val ic = CountingConnection(text)
        val mirror = BeforeCursorMirror()
        mirror.restart(text.length, text.length)
        mirror.remember(text, requested = 64, cursor = text.length)
        // The keyboard's own edits keep it known: a word typed after it, as the mirror follows commits.
        mirror.committed("there ")
        repeat(3) { assertEquals("see you there ", GlideContextRead.atStart(mirror).toString()) }
        assertEquals(0, ic.reads)
    }

    /**
     * r22 review: when the mirror tracks the cursor but does not know the text (a report of someone
     * else's edit dropped it, a new field not read yet), the touch-down still reads nothing: the editor is
     * read once the glide shows ([GlideContextRead.late]), and that read warms the mirror, so the next
     * glide reads nothing again. No editor, no context.
     */
    @Test fun aMirrorWithoutTextReadsTheEditorAfterTheShowOnce() {
        val text = "see you "
        val ic = CountingConnection(text)
        val mirror = BeforeCursorMirror()
        mirror.restart(text.length, text.length)
        mirror.remember(text, requested = 64, cursor = text.length)
        // A report of someone else's edit drops the mirror's text, the cursor still known.
        mirror.onSelection(text.length, text.length, -1, -1)
        mirror.onSelection(text.length - 1, text.length - 1, -1, -1)
        assertTrue(mirror.tracking)
        assertNull(GlideContextRead.atStart(mirror))
        assertEquals(0, ic.reads)
        assertEquals(text, GlideContextRead.late(mirror, ic.connection, 64).toString())
        assertEquals(1, ic.reads)
        // Warm now: the next glide's touch-down finds the text.
        assertEquals(text, GlideContextRead.atStart(mirror).toString())
        assertEquals(1, ic.reads)

        // A new field, its text not read yet: nothing at the touch-down, one read after the show.
        val fresh = BeforeCursorMirror()
        fresh.restart(0, 0)
        assertNull(GlideContextRead.atStart(fresh))
        assertEquals(1, ic.reads)
        assertEquals(text, GlideContextRead.late(fresh, ic.connection, 64).toString())
        assertEquals(2, ic.reads)
        assertNull(GlideContextRead.late(fresh, null, 64))
    }

    /**
     * What FrogKeyboardService.onGlideEnd works out from the text before the cursor: the leading space
     * ([GlideRules.needsLeadingSpace] of the composing word, else of that text), and the glided word's
     * context for the history (TextRules.typingContext, with the space when one goes in).
     */
    private fun lift(raw: CharSequence, composing: String): Pair<Boolean, TypingContext> {
        val before: CharSequence = if (composing.isNotEmpty()) composing else raw
        val space = GlideRules.needsLeadingSpace(before)
        return space to TextRules.typingContext(if (space) "$raw " else raw)
    }

    /**
     * r23: at the lift, while the mirror tracks the cursor and knows the text, the glide asks the editor
     * nothing: the text is the mirror's, exactly what getTextBeforeCursor(64) returns (its last 64 chars,
     * the word being composed on the end), so the leading space and the glided word's context come out the
     * same as from the editor.
     */
    @Test fun atTheLiftTheMirrorStandsInForTheEditorRead() {
        val cases = listOf(
            // A glide after a glide: the last glided word, no space yet.
            "Hi there. see you" to "",
            // After a space, and at the start of a sentence.
            "see you " to "",
            "Done. " to "",
            // Text longer than one read: the read's last 64 chars.
            "This is a rather long line of text that goes on well past one read of sixty four chars, then some" to "",
            // A word being composed when the glide went down ("we" then a glide).
            "and so " to "we",
            "a much longer sentence typed before the composed word, more than sixty four chars " to "therefo",
            // After "@": glued to the text before it.
            "mail me@" to "",
        )
        for ((text, composing) in cases) {
            val editor = text + composing
            val ic = CountingConnection(editor)
            val mirror = BeforeCursorMirror()
            mirror.restart(text.length, text.length)
            mirror.remember(text, requested = 64, cursor = text.length)
            // The mirror follows the keyboard's own edits from there: more typed text, then the composing word.
            if (composing.isNotEmpty()) mirror.composing(composing.length)
            val read = GlideContextRead.atLift(mirror, ic.connection, composing, 64)
            val label = "'$text' + '$composing'"
            assertEquals(label, 0, ic.reads)
            val expected = editor.substring((editor.length - 64).coerceAtLeast(0))
            assertEquals(label, expected, read.toString())
            assertEquals(label, lift(expected, composing), lift(read!!, composing))
        }
        // Known across the keyboard's own commits: the glided word and its space.
        val ic = CountingConnection("")
        val mirror = BeforeCursorMirror()
        mirror.restart(0, 0)
        mirror.remember("", requested = 64, cursor = 0)
        mirror.committed("hello")
        mirror.committed(" ")
        mirror.committed("world")
        assertEquals("hello world", GlideContextRead.atLift(mirror, ic.connection, "", 64).toString())
        assertEquals(0, ic.reads)
    }

    /**
     * When the mirror does not track the cursor, or tracks it without its text, the lift reads the editor
     * once, as before r23, and the mirror keeps that read, so the next glide asks nothing; a word being
     * composed is the mirror's too then (the text before it). No editor, no text.
     */
    @Test fun withoutTheTextTheLiftReadsTheEditorOnceAndWarmsTheMirror() {
        val text = "see you "
        val ic = CountingConnection(text)
        val mirror = BeforeCursorMirror()
        mirror.restart(text.length, text.length)
        assertNull(GlideContextRead.atStart(mirror))
        assertEquals(text, GlideContextRead.atLift(mirror, ic.connection, "", 64).toString())
        assertEquals(1, ic.reads)
        assertEquals(text, GlideContextRead.atLift(mirror, ic.connection, "", 64).toString())
        assertEquals(1, ic.reads)

        // Not tracking (an own edit it did not follow): the editor every time.
        val lost = BeforeCursorMirror()
        lost.restart(text.length, text.length)
        lost.remember(text, requested = 64, cursor = text.length)
        lost.clear()
        assertEquals(text, GlideContextRead.atLift(lost, ic.connection, "", 64).toString())
        assertEquals(2, ic.reads)

        // A word being composed over unknown text: the read covers it, and the mirror keeps what is before it.
        val composed = CountingConnection("see you th")
        val m = BeforeCursorMirror()
        m.restart(8, 8)
        m.composing(2)
        assertEquals("see you th", GlideContextRead.atLift(m, composed.connection, "th", 64).toString())
        assertEquals(1, composed.reads)
        assertEquals("see you ", m.known().toString())

        // A selection: the editor (the mirror holds the text before a collapsed cursor).
        val selected = BeforeCursorMirror()
        selected.restart(4, 8)
        assertEquals(text, GlideContextRead.atLift(selected, ic.connection, "", 64).toString())
        assertEquals(3, ic.reads)
        assertNull(GlideContextRead.atLift(BeforeCursorMirror().apply { restart(0, 0) }, null, "", 64))
    }

    /**
     * r23 review: the mirror's text ends before the word it counts as being composed. When that count is
     * not the service's composing word (a word finished without the mirror being told, or one composed it
     * did not follow), the mirror's text plus the service's word is not what precedes the cursor: the lift
     * reads the editor then, so the leading space is decided on the real text ("hello" + glide gives
     * "hello there", never "hellothere").
     */
    @Test fun aComposingWordTheMirrorCountsOtherwiseReadsTheEditor() {
        val text = "This is a sentence long enough for the mirror to know it. "
        // The mirror counts "hello" as being composed; the service composes nothing.
        val ic = CountingConnection(text + "hello")
        val mirror = BeforeCursorMirror()
        mirror.restart(text.length, text.length)
        mirror.remember(text, requested = 64, cursor = text.length)
        mirror.composing(5)
        assertEquals(5, mirror.composingLength)
        val read = GlideContextRead.atLift(mirror, ic.connection, "", 64)
        assertEquals(1, ic.reads)
        assertEquals((text + "hello").takeLast(64), read.toString())
        assertEquals(true, lift(read!!, "").first)

        // The service composes "we", the mirror counts another length: the editor, its text kept before the word.
        val ic2 = CountingConnection(text + "we")
        val m2 = BeforeCursorMirror()
        m2.restart(text.length, text.length)
        m2.remember(text, requested = 64, cursor = text.length)
        m2.composing(3)
        assertEquals((text + "we").takeLast(64), GlideContextRead.atLift(m2, ic2.connection, "we", 64).toString())
        assertEquals(1, ic2.reads)

        // The counts agree: the mirror stands in, no read.
        val ic3 = CountingConnection(text + "we")
        val m3 = BeforeCursorMirror()
        m3.restart(text.length, text.length)
        m3.remember(text, requested = 64, cursor = text.length)
        m3.composing(2)
        assertEquals((text + "we").takeLast(64), GlideContextRead.atLift(m3, ic3.connection, "we", 64).toString())
        assertEquals(0, ic3.reads)
    }

    /**
     * r24: [GlideContextRead.liftPath] names the way the last [GlideContextRead.atLift] took, for the strip
     * trace's `glideRead` line: the mirror (no editor call), a blocking editor read, or neither (no editor);
     * what atLift returns is unchanged.
     */
    @Test fun theLiftReportsWhichWayItReadTheText() {
        val text = "see you "
        val ic = CountingConnection(text)
        val cold = BeforeCursorMirror()
        cold.restart(text.length, text.length)
        assertEquals(text, GlideContextRead.atLift(cold, ic.connection, "", 64).toString())
        assertEquals(GlideContextRead.Path.EDITOR, GlideContextRead.liftPath)
        assertEquals("editor", GlideContextRead.liftPath.trace)
        // Warm now: the mirror.
        assertEquals(text, GlideContextRead.atLift(cold, ic.connection, "", 64).toString())
        assertEquals(GlideContextRead.Path.MIRROR, GlideContextRead.liftPath)
        assertEquals("mirror", GlideContextRead.liftPath.trace)
        assertEquals(1, ic.reads)
        // No editor, no text it knows: neither.
        val none = BeforeCursorMirror()
        none.restart(0, 0)
        assertNull(GlideContextRead.atLift(none, null, "", 64))
        assertEquals(GlideContextRead.Path.NONE, GlideContextRead.liftPath)
        assertEquals("none", GlideContextRead.liftPath.trace)
    }
}
