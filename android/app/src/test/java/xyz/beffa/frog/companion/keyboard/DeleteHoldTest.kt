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
        // First at 400 ms after the handled down, then 51.55 ms apart on the series anchored there
        // (RepeatSchedule, as the keys), one character each.
        val times = sent.map { it.first }
        assertEquals(1_400L, times.first())
        assertEquals(List(sent.size) { it + 1 }, sent.map { it.second })
        for (i in times.indices) assertEquals(TouchConfig.repeatDueAt(1_400L, i), times[i])
        // 1.400 to 1.967 s: 12 deletes, and the release adds none.
        assertEquals(12, sent.size)
        for (r in sent.map { it.second }) assertEquals(false, TouchRules.deletesWord(r))
    }

    @Test
    fun releaseMidRepeatSendsNothingMore() {
        val sent = press(down = 1_000L, up = 1_475L)
        assertEquals(listOf(1_400L to 1, 1_452L to 2), sent)
        // A timer running 30 ms late does not push the rest back: they stay on the series anchored at the
        // first's due time (1452 + 30), as on the keys.
        val late = press(down = 1_000L, up = 1_520L, lateMs = 30L)
        assertEquals(listOf(1_430L to 1, 1_482L to 2), late)
    }

    @Test
    fun aFourSecondHoldStopsWhereTheKeysAndGboardDo() {
        // rec_delete_hold: a 4.0 s hold deletes 70 (Gboard r20c, 51.55 ms apart), however late the bar's
        // timer runs (0 to 3 ms a repeat) and its down and lift are handled (0 to 8 ms each, apart): the
        // 70th is due 3957 ms after the handled down, the 71st 4009.
        for (lateMs in 0L..3L) {
            for (downLate in 0L..8L) {
                for (upLate in 0L..8L) {
                    val down = 1_000L + downLate
                    val sent = press(down = down, up = 1_000L + 4_000L + upLate, lateMs = lateMs)
                    val what = "late $lateMs, down +$downLate, up +$upLate"
                    assertEquals(what, 70, sent.size)
                    val times = sent.map { it.first }
                    for (i in times.indices) assertEquals(what, TouchConfig.repeatDueAt(down + TouchConfig.REPEAT_START_MS, i) + lateMs, times[i])
                }
            }
            // Any lift from 3.958 s (3.957 + the lateness) to 4.009 s after the handled down.
            for (hold in 3_958L + lateMs..4_009L) assertEquals("late $lateMs, hold $hold", 70, press(down = 1_000L, up = 1_000L + hold, lateMs = lateMs).size)
        }
    }

    @Test
    fun aTimerAWholePeriodLateStartsTheScheduleAgainWithoutABurst() {
        val hold = DeleteHold()
        hold.down(1_000L)
        assertEquals(1, hold.fire(1_400L))
        assertEquals(1_452L, hold.nextAt)
        // Handled 148 ms late: one repeat now, the next 52 ms (51.55 rounded) after it, none in between.
        assertEquals(2, hold.fire(1_600L))
        assertEquals(1_652L, hold.nextAt)
        assertEquals(3, hold.fire(1_652L))
        assertEquals(1_703L, hold.nextAt)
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
