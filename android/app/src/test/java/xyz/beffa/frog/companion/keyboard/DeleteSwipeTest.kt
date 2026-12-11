package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max

/**
 * A swipe across Delete on Gboard's phone (1080 px wide, 3 px per dp), driven through [KeyTouchMachine]
 * as the lead's uinput scripts drive both keyboards: when the swipe starts (18 dp) and the strip goes
 * idle (27 dp), how many words it selects, and what its lift takes from the text.
 */
class DeleteSwipeTest {
    /** The bottom letter row's right end: "m" up to x 940, Delete from there to the edge, y 1960-2100. */
    private class Board : KeyBoard<Int> {
        private val keys = listOf(Key.char("m"), Key(KeyType.DELETE, width = 1.5f))
        private val left = floatArrayOf(0f, 940f)
        private val right = floatArrayOf(940f, 1080f)

        override val shiftState = ShiftState.OFF
        override val boardWidth = 1080f
        override val popupMinTop = 1500f

        override fun slotAt(x: Float, y: Float): Int = if (x < 940f) 0 else 1
        override fun keyOf(slot: Int): Key = keys[slot]
        override fun faceDistanceSq(slot: Int, x: Float, y: Float): Float {
            val dx = max(0f, max(left[slot] + 6f - x, x - (right[slot] - 6f)))
            val dy = max(0f, max(1966f - y, y - 2094f))
            return dx * dx + dy * dy
        }
        override fun faceCenterX(slot: Int): Float = (left[slot] + right[slot]) / 2f
        override fun faceTop(slot: Int): Float = 1966f
    }

    /**
     * What the service does with the swipe: the words it marks, and on a committing lift the text before
     * the cursor without them ([TouchRules.spanForWordsFromEnd], as onDeleteSwipeCommit takes them).
     */
    private class Field(var text: String) : RecordingOutput() {
        var marked = 0

        override fun deleteSwipeStart() {
            events += "swipeStart"
        }

        override fun deleteSwipe(words: Int) {
            super.deleteSwipe(words)
            marked = words
        }

        override fun deleteSwipeEnd(commit: Boolean) {
            super.deleteSwipeEnd(commit)
            if (commit) text = text.dropLast(TouchRules.spanForWordsFromEnd(text, marked))
        }
    }

    private val deleteX = 993f
    private val deleteY = 2033f

    private fun machine(out: Field) = KeyTouchMachine(Board(), out, TouchConfig(density = 3f))

    /** Runs the long-presses and repeats due by [t], as the view's timer does. */
    private fun KeyTouchMachine<Int>.runTo(t: Long) {
        while (nextDeadline() <= t) onTimer(nextDeadline())
    }

    /**
     * ts_tool.py's rec_undo_chip swipe: Delete down at (993, 2033), 100 ms still, [length] px straight
     * left over 500 ms in 8 ms samples, 300 ms still at the end, then the lift.
     */
    private fun swipe(text: String, length: Float): Field {
        val out = Field(text)
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        var t = 108L
        while (t < 600L) {
            m.runTo(t)
            m.move(0, deleteX - length * (t - 100L) / 500f, deleteY, t)
            t += 8L
        }
        m.runTo(600L)
        m.move(0, deleteX - length, deleteY, 600L)
        m.runTo(900L)
        m.up(0, deleteX - length, deleteY, 900L)
        return out
    }

    @Test fun recUndoChipsSwipeTakesOneWord() {
        val out = swipe("hello how are you ", 230f)
        assertEquals(1, out.count("swipeStart"))
        assertEquals(listOf("swipe:1"), out.events.filter { it.startsWith("swipe:") })
        // The swipe starts before its first word, and the lift commits exactly that word.
        assertTrue(out.events.indexOf("swipeStart") < out.events.indexOf("swipe:1"))
        assertEquals(listOf("swipeEnd:true"), out.events.filter { it.startsWith("swipeEnd") })
        assertEquals("hello how are ", out.text)
        // Nothing was deleted on the way, and the press never repeated.
        assertEquals(0, out.countStarting("delete"))
    }

    @Test fun theSameSwipe380PxLongTakesThreeWords() {
        val out = swipe("hello how are you ", 380f)
        assertEquals(1, out.count("swipeStart"))
        assertEquals(listOf("swipe:1", "swipe:2", "swipe:3"), out.events.filter { it.startsWith("swipe:") })
        assertEquals("hello ", out.text)
    }

    @Test fun everyMeasuredLengthTakesGboardsWords() {
        // Gboard 15.1, the lead's swipes over 'hello how are you ' (4 words): words deleted per length.
        val gboard = mapOf(120f to 0, 170f to 1, 230f to 1, 300f to 2, 380f to 3, 460f to 3, 560f to 4, 680f to 4)
        val text = "hello how are you "
        for ((length, words) in gboard) {
            val out = swipe(text, length)
            assertEquals("$length px", text.dropLast(TouchRules.spanForWordsFromEnd(text, words)), out.text)
            // 120 px is a swipe that selects nothing: it deletes nothing on its lift.
            if (words == 0) assertEquals(listOf("swipeEnd:false"), out.events.filter { it.startsWith("swipeEnd") })
        }
    }

    @Test fun theStripTurnsIdleAt27DpNotAt18Or26() {
        // r19c rec_undo_chip: Gboard's strip changes about 9 dp after the swipe takes over at 18 dp.
        val out = Field("hello how are you ")
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        m.move(0, deleteX - 30f, deleteY, 20L)
        m.move(0, deleteX - 54f, deleteY, 40L)
        m.move(0, deleteX - 55f, deleteY, 50L)
        // 18.3 dp: a swipe now (no repeat comes), but the strip is left alone.
        m.runTo(1_000L)
        assertEquals(0, out.countStarting("delete"))
        m.move(0, deleteX - 78f, deleteY, 60L)
        assertFalse(out.events.any { it.startsWith("swipe") })
        m.move(0, deleteX - 81f, deleteY, 70L)
        assertEquals(listOf("swipeStart"), out.events.filter { it.startsWith("swipe") })
        // Still once, however far it goes; its first word comes after it.
        m.move(0, deleteX - 100f, deleteY, 80L)
        m.move(0, deleteX - 170f, deleteY, 100L)
        m.move(0, deleteX - 40f, deleteY, 120L)
        m.move(0, deleteX - 170f, deleteY, 140L)
        assertEquals(1, out.count("swipeStart"))
        assertEquals(listOf("swipeStart", "swipe:1", "swipe:0", "swipe:1"), out.events.filter { it.startsWith("swipe") })
    }

    @Test fun aSwipeLiftedAt20DpDeletesNothingAndNeverTurnsTheStripIdle() {
        val out = Field("hello how are you ")
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        m.move(0, deleteX - 40f, deleteY, 30L)
        m.move(0, deleteX - 60f, deleteY, 60L)
        m.runTo(1_000L)
        m.up(0, deleteX - 60f, deleteY, 1_000L)
        // The swipe ends as before, with no words and no start: nothing deleted, no repeat, no tap.
        assertEquals(listOf("swipeEnd:false"), out.events.filter { it.startsWith("swipe") })
        assertEquals(0, out.countStarting("delete"))
        assertEquals("hello how are you ", out.text)
    }

    @Test fun theWordThresholdsStay() {
        // 55 dp to the first word, one more per 35 dp: 165, 270 and 375 px at 3 px per dp.
        val out = Field("hello how are you ")
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        val words = ArrayList<Int>()
        var t = 10L
        for (dx in listOf(164f, 165f, 269f, 270f, 374f, 375f)) {
            m.move(0, deleteX - dx, deleteY, t)
            words += out.marked
            t += 10L
        }
        assertEquals(listOf(0, 1, 1, 2, 2, 3), words)
        assertTrue(out.events.indexOf("swipeStart") < out.events.indexOf("swipe:1"))
    }

    @Test fun aFastFirstMoveStartsTheSwipeBeforeItsWord() {
        val out = Field("hello how are you ")
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        m.move(0, deleteX - 200f, deleteY, 16L)
        assertEquals(listOf("swipeStart", "swipe:1"), out.events.filter { it.startsWith("swipe") })
    }

    @Test fun aTapNeverStartsASwipe() {
        val out = Field("hello how are you ")
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        // A finger that drifts a little, or rightwards, is still a tap.
        m.move(0, deleteX - 20f, deleteY, 30L)
        m.move(0, deleteX + 60f, deleteY, 60L)
        m.up(0, deleteX + 60f, deleteY, 90L)
        assertFalse(out.events.any { it.startsWith("swipe") })
        assertEquals(1, out.count("delete:0"))
    }

    @Test fun aHoldThatRepeatsNeverStartsASwipe() {
        val out = Field("hello how are you ")
        val m = machine(out)
        m.down(0, deleteX, deleteY, 0L)
        m.runTo(420L)
        assertEquals(1, out.count("delete:1"))
        m.move(0, deleteX - 300f, deleteY, 430L)
        m.up(0, deleteX - 300f, deleteY, 440L)
        assertFalse(out.events.any { it.startsWith("swipe") })
    }
}
