package xyz.beffa.frog.companion.keyboard.glide

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.BeforeCursorMirror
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
}
