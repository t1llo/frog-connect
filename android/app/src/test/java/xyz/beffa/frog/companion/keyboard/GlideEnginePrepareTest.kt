package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.glide.GestureDecoder
import xyz.beffa.frog.companion.keyboard.glide.GlideLexicon
import java.util.concurrent.Executor

/**
 * [GlideEngine.prepare] builds the index and the main thread's decoders on its background thread; what it
 * posts to the main thread builds nothing, it only swaps them in (r21c: the first letter's words were late
 * while a field start's glide refresh could still build decoders on the main thread).
 */
class GlideEnginePrepareTest {
    /** A thread stand-in: runs what it was given when the test says. */
    private class Queue : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            tasks.addLast(command)
        }
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private val words = GlideLexicon { action ->
        listOf("hello", "help", "hold", "world", "would", "word", "frog").forEachIndexed { rank, w -> action(w, GlideLexicon.frequencyForRank(rank)) }
    }

    @Test fun theMainThreadOnlySwapsInDecodersBuiltInTheBackground() {
        val background = Queue()
        val main = Queue()
        var onMain = false
        var built = 0
        var builtOnMain = 0
        val engine = GlideEngine(background, main) { indexes ->
            built++
            if (onMain) builtOnMain++
            GestureDecoder(indexes)
        }
        var ready = 0
        engine.prepare("qwertyuiopasdfghjklzxcvbnm", listOf("en"), { words }, listOf("frog" to 5)) { ready++ }
        assertFalse(engine.ready)
        background.runAll()
        // The index and both decoders (whole words and word beginnings) are built on the background thread.
        assertTrue(engine.ready)
        assertEquals(2, built)
        assertFalse(engine.mainDecodersReady)
        assertEquals(0, ready)
        onMain = true
        main.runAll()
        onMain = false
        assertEquals(1, ready)
        assertEquals(0, builtOnMain)
        assertTrue(engine.mainDecodersReady)

        // A refresh (the person's words changed): built in the background again, swapped in on the main thread.
        engine.prepare("qwertyuiopasdfghjklzxcvbnm", listOf("en"), { words }, listOf("frog" to 5, "tillo" to 3)) { ready++ }
        background.runAll()
        assertEquals(4, built)
        // Until the swap the main thread still holds the old index's decoders.
        assertFalse(engine.mainDecodersReady)
        onMain = true
        main.runAll()
        onMain = false
        assertEquals(2, ready)
        assertEquals(0, builtOnMain)
        assertTrue(engine.mainDecodersReady)
    }
}
