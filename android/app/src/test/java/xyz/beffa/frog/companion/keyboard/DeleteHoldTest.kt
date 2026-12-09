package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The emoji panel's Delete ([DeleteHold]) sends what the keys' Delete sends ([KeyTouchMachine]): the
 * delete events (their repeat numbers, with the time each is sent) for a tap, a 1 s hold and a release
 * in the middle of the repeats, driven the way EmojiPanel posts them.
 */
class DeleteHoldTest {

    /** Down at [down], timers run [lateMs] late, up at [up]; the deletes sent, as (time, repeat). */
    private fun press(down: Long, up: Long, lateMs: Long = 0L): List<Pair<Long, Int>> {
        val hold = DeleteHold()
        val sent = ArrayList<Pair<Long, Int>>()
        hold.down(down)
        while (hold.nextAt != DeleteHold.NONE && hold.nextAt + lateMs < up) {
            val at = hold.nextAt + lateMs
            val r = hold.fire(at)
            sent += at to r
        }
        val r = hold.up()
        if (r != DeleteHold.NO_DELETE) sent += up to r
        return sent
    }

    @Test
    fun aTapDeletesOnRelease() {
        assertEquals(listOf(1_080L to 0), press(down = 1_000L, up = 1_080L))
        // Released just before the first repeat: still a tap.
        assertEquals(listOf(1_399L to 0), press(down = 1_000L, up = 1_399L))
    }

    @Test
    fun aOneSecondHoldRepeatsLikeTheKeys() {
        val sent = press(down = 1_000L, up = 2_000L)
        // First at 400 ms after the handled down, then every 51 ms (TouchConfig.nextRepeatAt), one character each.
        val times = sent.map { it.first }
        assertEquals(1_400L, times.first())
        assertEquals(List(sent.size) { it + 1 }, sent.map { it.second })
        for (i in 1 until times.size) assertEquals(TouchConfig.REPEAT_INTERVAL_MS + TouchConfig.REPEAT_LAG_MS, times[i] - times[i - 1])
        // 1.400 to 1.961 s: 12 deletes, and the release adds none.
        assertEquals(12, sent.size)
        for (r in sent.map { it.second }) assertEquals(false, TouchRules.deletesWord(r))
    }

    @Test
    fun releaseMidRepeatSendsNothingMore() {
        val sent = press(down = 1_000L, up = 1_475L)
        assertEquals(listOf(1_400L to 1, 1_451L to 2), sent)
        // A timer running 30 ms late is not made up for: the next is due 50 ms after one is handled, as on the keys.
        val late = press(down = 1_000L, up = 1_520L, lateMs = 30L)
        assertEquals(listOf(1_430L to 1, 1_510L to 2), late)
    }

    @Test
    fun cancelAndTheNextPressStartAfresh() {
        val hold = DeleteHold()
        hold.down(0L)
        hold.fire(400L)
        hold.cancel()
        assertEquals(DeleteHold.NONE, hold.nextAt)
        assertEquals(DeleteHold.NO_DELETE, hold.fire(500L))
        assertEquals(DeleteHold.NO_DELETE, hold.up())
        hold.down(1_000L)
        assertEquals(0, hold.repeats)
        assertEquals(1_000L + TouchConfig.REPEAT_START_MS, hold.nextAt)
        assertEquals(0, hold.up())
    }

    @Test
    fun heldRepeatsClickEveryOtherOneAsTheKeysDo() {
        val sent = press(down = 1_000L, up = 2_000L).map { it.second }
        // The keys' rule (KeyTouchMachine.fireRepeat): repeats 1, 3, 5, … play the Delete feedback.
        assertEquals(listOf(1, 3, 5, 7, 9, 11), sent.filter { DeleteHold.feedback(it) })
        // A tap's delete clicked on the touch-down already; it plays none of its own.
        assertEquals(false, DeleteHold.feedback(0))
    }
}
