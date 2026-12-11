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
        // A timer running 30 ms late does not push the rest back: they stay 51 ms apart from the first's
        // due time (1451 + 30), as on the keys.
        val late = press(down = 1_000L, up = 1_520L, lateMs = 30L)
        assertEquals(listOf(1_430L to 1, 1_481L to 2), late)
    }

    @Test
    fun aFourSecondHoldStopsWhereTheKeysAndGboardDo() {
        // rec_delete_hold: a 4.0 s hold deletes 71 (Gboard, r07c and r19c), 51 ms apart, however late the
        // bar's timer runs (0 to 3 ms a repeat), for lifts from 3.972 s (3.971 + the lateness) to 4.020 s.
        for (lateMs in 0L..3L) {
            for (hold in maxOf(3_972L, 3_971L + lateMs)..4_020L) {
                val sent = press(down = 1_000L, up = 1_000L + hold, lateMs = lateMs)
                assertEquals("late $lateMs, hold $hold", 71, sent.size)
                val times = sent.map { it.first }
                for (i in 1 until times.size) assertEquals(TouchConfig.REPEAT_PERIOD_MS, times[i] - times[i - 1])
            }
        }
    }

    @Test
    fun aTimerAWholePeriodLateStartsTheScheduleAgainWithoutABurst() {
        val hold = DeleteHold()
        hold.down(1_000L)
        assertEquals(1, hold.fire(1_400L))
        assertEquals(1_451L, hold.nextAt)
        // Handled 149 ms late: one repeat now, the next 51 ms after it, none in between.
        assertEquals(2, hold.fire(1_600L))
        assertEquals(1_651L, hold.nextAt)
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
