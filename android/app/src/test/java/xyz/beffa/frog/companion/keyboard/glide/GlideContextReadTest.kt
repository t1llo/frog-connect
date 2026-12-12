package xyz.beffa.frog.companion.keyboard.glide

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
     * touch-down asks the editor nothing (no getTextBeforeCursor, a blocking call into the app); once
     * the mirror lost track (another app's edit, a new field not read yet) it reads the editor, once.
     */
    @Test fun whileTheMirrorTracksTheGlideAsksTheEditorNothing() {
        val text = "see you "
        val ic = CountingConnection(text)
        val mirror = BeforeCursorMirror()
        mirror.restart(text.length, text.length)
        mirror.remember(text, requested = 64, cursor = text.length)
        // The keyboard's own edits keep it known: a word typed after it, as the mirror follows commits.
        mirror.committed("there ")
        repeat(3) { assertEquals("see you there ", GlideContextRead.before(mirror, ic.connection, 64).toString()) }
        assertEquals(0, ic.reads)

        // A report of someone else's edit drops the mirror's text: the editor is read.
        mirror.onSelection(2, 2, -1, -1)
        assertEquals(text, GlideContextRead.before(mirror, ic.connection, 64).toString())
        assertEquals(1, ic.reads)

        // A new field, its text not read yet: the editor is read; no editor, no context.
        val fresh = BeforeCursorMirror()
        fresh.restart(0, 0)
        assertEquals(text, GlideContextRead.before(fresh, ic.connection, 64).toString())
        assertEquals(2, ic.reads)
        assertNull(GlideContextRead.before(fresh, null, 64))
    }
}
