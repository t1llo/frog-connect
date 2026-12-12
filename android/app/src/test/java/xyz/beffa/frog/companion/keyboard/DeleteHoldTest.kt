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
        // Released just before the first repeat (394 ms): still a tap.
        assertEquals(listOf(1_393L to 0), press(down = 1_000L, up = 1_393L))
    }

    @Test
    fun aOneSecondHoldRepeatsLikeTheKeys() {
        val sent = press(down = 1_000L, up = 2_000L)
        // First at 394 ms after the handled down (400 less REPEAT_ANCHOR_LEAD_MS), then 51.55 ms apart on
        // the series anchored there (RepeatSchedule, as the keys), one character each.
        val times = sent.map { it.first }
        assertEquals(1_394L, times.first())
        assertEquals(List(sent.size) { it + 1 }, sent.map { it.second })
        for (i in times.indices) assertEquals(TouchConfig.repeatDueAt(1_394L, i), times[i])
        // 1.394 to 1.961 s: 12 deletes, and the release adds none.
        assertEquals(12, sent.size)
        for (r in sent.map { it.second }) assertEquals(false, TouchRules.deletesWord(r))
    }

    @Test
    fun releaseMidRepeatSendsNothingMore() {
        val sent = press(down = 1_000L, up = 1_469L)
        assertEquals(listOf(1_394L to 1, 1_446L to 2), sent)
        // A timer running 30 ms late does not push the rest back: they stay on the series anchored at the
        // first's due time (1446 + 30), as on the keys.
        val late = press(down = 1_000L, up = 1_514L, lateMs = 30L)
        assertEquals(listOf(1_424L to 1, 1_476L to 2), late)
    }

    @Test
    fun aFourSecondHoldStopsWhereTheKeysAndGboardDo() {
        // rec_delete_hold: a 4.0 s hold deletes 70 or 71, as Gboard's does (70 in r20c and r22c, 71 in r22d),
        // however late the bar's timer runs (0 to 3 ms a repeat) and its down and lift are handled (0 to 8 ms
        // each, apart): the 70th is due 3951 ms after the handled down, the 71st 4003, so the 71st only when
        // the lift is handled more than 3 ms (plus the timer's lateness) later after its event than the down.
        val counts = HashSet<Int>()
        for (lateMs in 0L..3L) {
            for (downLate in 0L..8L) {
                for (upLate in 0L..8L) {
                    val down = 1_000L + downLate
                    val sent = press(down = down, up = 1_000L + 4_000L + upLate, lateMs = lateMs)
                    val what = "late $lateMs, down +$downLate, up +$upLate"
                    assertEquals(what, if (upLate - downLate > 3 + lateMs) 71 else 70, sent.size)
                    counts += sent.size
                    val times = sent.map { it.first }
                    val first = down + TouchConfig.REPEAT_START_MS - TouchConfig.REPEAT_ANCHOR_LEAD_MS
                    for (i in times.indices) assertEquals(what, TouchConfig.repeatDueAt(first, i) + lateMs, times[i])
                }
            }
            // Any lift from 3.952 s (3.951 + the lateness) to 4.003 s after the handled down.
            for (hold in 3_952L + lateMs..4_003L) assertEquals("late $lateMs, hold $hold", 70, press(down = 1_000L, up = 1_000L + hold, lateMs = lateMs).size)
        }
        assertEquals(setOf(70, 71), counts)
    }

    @Test
    fun aTimerAWholePeriodLateStartsTheScheduleAgainWithoutABurst() {
        val hold = DeleteHold()
        hold.down(1_000L)
        assertEquals(1_394L, hold.nextAt)
        assertEquals(1, hold.fire(1_394L))
        assertEquals(1_446L, hold.nextAt)
        // Handled 154 ms late: one repeat now, the next 52 ms (51.55 rounded) after it, none in between.
        assertEquals(2, hold.fire(1_600L))
        assertEquals(1_652L, hold.nextAt)
        assertEquals(3, hold.fire(1_652L))
        assertEquals(1_703L, hold.nextAt)
    }

    @Test
    fun cancelAndTheNextPressStartAfresh() {
        val hold = DeleteHold()
        hold.down(0L)
        hold.fire(394L)
        hold.cancel()
        assertEquals(DeleteHold.NONE, hold.nextAt)
        assertEquals(DeleteHold.NO_DELETE, hold.fire(500L))
        assertEquals(DeleteHold.NO_DELETE, hold.up())
        hold.down(1_000L)
        assertEquals(0, hold.repeats)
        assertEquals(1_000L + TouchConfig.REPEAT_START_MS - TouchConfig.REPEAT_ANCHOR_LEAD_MS, hold.nextAt)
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
