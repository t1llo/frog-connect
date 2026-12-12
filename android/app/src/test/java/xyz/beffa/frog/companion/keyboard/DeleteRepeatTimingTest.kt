package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Where a held Delete stops, on a model of the device's clock, calibrated to the captures (rec_delete_hold,
 * a 4.0 s hold over [sentence], both themes):
 * - r07c: Gboard deleted 71 characters and stopped at "The quick brown |", its repeats 51.0 ms apart on the
 *   recording clock (65 intervals in 3.316 s); Frog (r7) deleted 72 and stopped at "The quick brown|", 50.56
 *   ms apart.
 * - r19c: Gboard deleted 71 again in both themes, 51.2 ms apart.
 * - r20c: Gboard deleted 70 in both themes and kept "The quick brown f", 51.11 / 51.29 ms apart (light /
 *   dark); Frog, on an anchored 51 ms, deleted 71, 50.68 / 50.64 ms apart. Frog's 51 ms reading 50.66 puts
 *   the recording clock at about 0.9934 of real time: Gboard's true period is about 51.55 ms. Its count
 *   flips between 70 and 71 with its phase; its period does not.
 * - r21c-r22d: Gboard 70 / 71 (r21c), 70 / 70 (r22c), 71 / 71 (r22d); Frog, its first repeat 400 ms after
 *   the handled down, 70 in all six. First change after the press: Gboard a mean 397 ms (r19c-r22d), Frog
 *   403: Gboard's first repeat lands about 6 ms nearer its touch ([TouchConfig.REPEAT_ANCHOR_LEAD_MS]), so
 *   Frog's is due 394 ms after the handled down and Gboard's chain below starts there too.
 *
 * In the model a touch reaches the keyboard [Device.dispatchMs] after its event time, each repeat's delete
 * takes [Device.workMs] of main-thread time, and the k-th timer fires [Device.late] ms after it is due.
 * LatinIME arms its first repeat 400 ms after it handled the down and each next one 50 ms after it handled
 * the last (PointerTracker.onKeyRepeat): its period is 50 ms plus the looper's lateness, which adds up
 * ([GBOARD_LATE], 1.55 ms a repeat, gives Gboard's 51.55). Frog keeps Gboard's measured period instead,
 * anchored to the first repeat ([RepeatSchedule]): repeat k is due at the first + round(k x 51.55) ms,
 * whatever its timer's lateness or its delete's work.
 */
class DeleteRepeatTimingTest {
    private class Device(val dispatchMs: Long, val workMs: Long, val late: (Int) -> Long = { 0L }) {
        var now = 0L
        val clock = TouchConfig.Clock { now }
        val board = RowKeys.standard()
        /** When each repeat's delete started, on the device's clock. */
        val firedAt = ArrayList<Long>()
        val out = object : RecordingOutput() {
            override fun delete(repeat: Int) {
                super.delete(repeat)
                if (repeat > 0) firedAt += now
                now += workMs
            }
        }

        fun machine() = KeyTouchMachine(board, out, TouchConfig(density = 1f, clock = clock))

        /**
         * Holds Delete from event time [downAt] for [holdMs] (the up's event time is [downAt] + [holdMs]),
         * running the machine's timer as the main looper would, and returns the repeats' numbers in order.
         * The down is handled [downLateMs] after its event time and the up [upLateMs] after its own.
         */
        fun hold(
            machine: KeyTouchMachine<Int>,
            holdMs: Long,
            downAt: Long = 1_000L,
            downLateMs: Long = dispatchMs,
            upLateMs: Long = dispatchMs,
        ): List<Int> {
            out.events.clear()
            firedAt.clear()
            val x = board.x(KeyType.DELETE)
            now = downAt + downLateMs
            machine.down(0, x, RowKeys.Y, downAt)
            val upHandledAt = downAt + holdMs + upLateMs
            var k = 0
            while (true) {
                val due = machine.nextDeadline()
                if (due == KeyTouchMachine.NO_DEADLINE) break
                // The timer runs once the looper is free (after the last delete's work) and its lateness.
                val fires = maxOf(due, now) + late(k)
                if (fires >= upHandledAt) break
                now = fires
                machine.onTimer(now)
                k++
            }
            now = maxOf(now, upHandledAt)
            machine.up(0, x, RowKeys.Y, downAt + holdMs)
            return out.events.filter { it.startsWith("delete:") }.map { it.removePrefix("delete:").toInt() }
        }
    }

    /**
     * When LatinIME's chain fires its repeats (r7 Frog's from the down's event time, [fromEvent]): the first
     * 400 ms after the down (+ the timer's lateness; Gboard's, measured, 6 ms nearer the handled down:
     * [TouchConfig.REPEAT_ANCHOR_LEAD_MS]), each next 50 ms after the last was handled, before its delete;
     * [count] of them, on a clock where the down's event is at 0.
     */
    private fun latinImeFires(dispatchMs: Long, late: (Int) -> Long, count: Int, fromEvent: Boolean = false): List<Long> {
        val fires = ArrayList<Long>()
        var due = if (fromEvent) TouchConfig.REPEAT_START_MS else dispatchMs + FIRST_MS
        for (n in 0 until count) {
            val at = due + late(n)
            fires += at
            due = at + TouchConfig.REPEAT_INTERVAL_MS
        }
        return fires
    }

    /**
     * How many characters LatinIME's chain takes when held [holdMs]: none once the up is handled. Released
     * before the first, it was a tap, which deletes one on its release.
     */
    private fun latinImeCount(holdMs: Long, dispatchMs: Long, late: (Int) -> Long, fromEvent: Boolean = false): Int {
        val upHandledAt = holdMs + dispatchMs
        val n = latinImeFires(dispatchMs, late, holdMs.toInt() / 50 + 2, fromEvent).count { it < upHandledAt }
        return if (n == 0) 1 else n
    }

    /**
     * How many characters the anchored schedule takes when held [holdMs]: repeat k due 394 ms after the
     * handled down + round(k x 51.55) ms and run [late] ms after that; none once the up is handled. Released
     * before the first, it was a tap, which deletes one on its release.
     */
    private fun anchoredCount(holdMs: Long, late: (Int) -> Long): Int {
        var n = 0
        while (TouchConfig.repeatDueAt(FIRST_MS, n) + late(n) < holdMs) n++
        return if (n == 0) 1 else n
    }

    /** Mean ms between the repeats from the 6th on, as the captures measured them. */
    private fun cadence(fired: List<Long>): Double = (fired.last() - fired[5]).toDouble() / (fired.size - 6)

    private val sentence = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"

    @Test fun theModelReproducesTheCaptures() {
        // r7 Frog: 72 characters, 50.56 ms apart. A 10 ms dispatch.
        assertEquals(72, latinImeCount(4_000, 10, FROG_LATE, fromEvent = true))
        assertEquals("The quick brown", sentence.dropLast(72))
        assertEquals(50.56, cadence(latinImeFires(10, FROG_LATE, 72, fromEvent = true)), 0.02)
        // Gboard r20c: 70, kept "The quick brown f", 51.55 ms apart (its chain 1.55 ms late a repeat).
        assertEquals(70, latinImeCount(4_000, 10, GBOARD_LATE))
        assertEquals("The quick brown f", sentence.dropLast(70))
        assertEquals(51.55, cadence(latinImeFires(10, GBOARD_LATE, 70)), 0.02)
    }

    /**
     * The capture's 4.0 s hold stops where Gboard's did, 70 or 71 characters 51.55 ms apart (70 on r20c and
     * r22c, 71 on r22d), whatever Frog's own timer lateness (none, r7's 0.56 ms, Gboard's 1.55, 1, 2 and 3 ms
     * a repeat: r19c's was about 2-3), however long its delete takes (0 to 3 ms) and however late its down
     * and its lift are handled (0 to 8 ms each, apart): the 70th is due 3951 ms after the handled down, the
     * 71st 4003, so a lift handled on time (no later after its event than the down) stops at 70 and one
     * handled more than 3 ms (plus the 71st timer's lateness) later than that takes the 71st.
     */
    @Test fun theCapturesHoldStopsWhereGboardsDid() {
        val late1: (Int) -> Long = { 1L }
        val late2: (Int) -> Long = { 2L }
        val late3: (Int) -> Long = { 3L }
        val counts = HashSet<Int>()
        for ((most, late) in listOf(0L to NO_LATE, 1L to FROG_LATE, 2L to GBOARD_LATE, 1L to late1, 2L to late2, 3L to late3)) {
            for (work in 0L..3L) {
                val device = Device(dispatchMs = 0, workMs = work, late = late)
                val machine = device.machine()
                for (downLate in 0L..8L) {
                    for (upLate in 0L..8L) {
                        val deleted = device.hold(machine, 4_000, downLateMs = downLate, upLateMs = upLate).size
                        val what = "late $most, work $work, down +$downLate, up +$upLate"
                        val takes71st = upLate - downLate > 3 + late(70)
                        assertEquals(what, if (takes71st) 71 else 70, deleted)
                        assertEquals(what, if (takes71st) "The quick brown " else "The quick brown f", sentence.dropLast(deleted))
                        counts += deleted
                        // Handled alike, it stops at 70 (r20c, r22c).
                        if (upLate == downLate) assertEquals(what, 70, deleted)
                    }
                }
                // Any lift from 3.952 s + the lateness to 4.003 s, down and up handled alike.
                for (hold in 3_952L + most..4_003L) assertEquals("late $most, work $work, hold $hold", 70, device.hold(machine, hold).size)
                device.hold(machine, 4_000)
                assertEquals("late $most, work $work", 51.55, cadence(device.firedAt), 0.05)
            }
        }
        // Both of Gboard's counts happen, as its lift's handling lag falls.
        assertEquals(setOf(70, 71), counts)
    }

    /**
     * The first change after the press, recording clock: Gboard 398 384 411 380 431 393 406 375 ms (r19c-r22d
     * both themes, mean 397), Frog with its first repeat 400 ms after the handled down 402 401 388 408 410 411
     * (r21c-r22d, mean 403). Frog's first change shows its first repeat's due time plus 3 ms (the input and
     * draw path on that clock), so from 394 it shows at about 397, Gboard's mean.
     */
    @Test fun theFirstRepeatLandsWhereGboardsDid() {
        val gboard = listOf(398, 384, 411, 380, 431, 393, 406, 375).average()
        val frogAt400 = listOf(402, 401, 388, 408, 410, 411).average()
        assertEquals(397.25, gboard, 0.01)
        val path = frogAt400 - TouchConfig.REPEAT_START_MS
        assertEquals(gboard, FIRST_MS + path, 1.0)
        assertEquals(394L, FIRST_MS)
    }

    /** A chain from the handling falls behind on a late timer; the anchored schedule does not. */
    @Test fun aChainFromTheHandlingFallsBehindOnALateTimer() {
        val late3: (Int) -> Long = { 3L }
        // 3 ms late a repeat: chained, 53 ms apart and 68 by a 4.0 s lift, where Gboard took 70; anchored, 70.
        assertEquals(68, latinImeCount(4_000, 10, late3))
        assertEquals(70, anchoredCount(4_000, late3))
        val device = Device(dispatchMs = 10, workMs = 2, late = late3)
        assertEquals(70, device.hold(device.machine(), 4_000).size)
    }

    /**
     * On a device whose timer runs as Gboard's did on the capture device (1.55 ms late a repeat), each repeat
     * comes within 1 ms of Gboard's chain's, so every hold deletes as many as Gboard's chain, but for a lift
     * handled within 1 ms of a repeat, where they differ by one at most.
     */
    @Test fun matchesGboardsChainForEveryHold() {
        for (dispatch in listOf(0L, 4L, 10L, 16L)) {
            val gboard = latinImeFires(dispatch, GBOARD_LATE, 200)
            for (work in listOf(0L, 1L, 3L)) {
                val device = Device(dispatch, work, GBOARD_LATE)
                val machine = device.machine()
                for (hold in 0L..6_000L step 7L) {
                    val what = "dispatch $dispatch, work $work, hold $hold"
                    val upHandledAt = hold + dispatch
                    val frog = device.hold(machine, hold, downAt = 0L).size
                    val expected = latinImeCount(hold, dispatch, GBOARD_LATE)
                    val nearARepeat = gboard.any { abs(it - upHandledAt) <= 1 }
                    if (nearARepeat) assertTrue(what, abs(frog - expected) <= 1) else assertEquals(what, expected, frog)
                }
            }
        }
    }

    /**
     * A busy main thread (each timer 3 ms late, deletes of 2 ms): the repeats stay on the anchored 51.55 ms
     * schedule. LatinIME's chain would stretch to 53 ms there, but Gboard's on-device cadence holds at about
     * 51.55 ms (r20c), so Frog keeps it and stops where Gboard does.
     */
    @Test fun aBusyDeviceKeepsGboardsCadence() {
        val busy: (Int) -> Long = { 3L }
        val device = Device(dispatchMs = 10, workMs = 2, late = busy)
        val machine = device.machine()
        for (hold in 0L..6_000L step 11L) {
            assertEquals("hold $hold", anchoredCount(hold, busy), device.hold(machine, hold).size)
        }
        device.hold(machine, 6_000)
        assertEquals(51.55, cadence(device.firedAt), 0.01)
    }

    /** A timer held up far past its time (a long frame) runs one repeat, never a burst to catch up. */
    @Test fun aLateTimerNeverFiresABurst() {
        val device = Device(dispatchMs = 10, workMs = 1)
        val machine = device.machine()
        val x = device.board.x(KeyType.DELETE)
        device.now = 5_010L
        machine.down(0, x, RowKeys.Y, 5_000L)
        device.now = 5_410L
        machine.onTimer(5_410L)
        device.now = 5_700L
        machine.onTimer(5_700L)
        assertEquals(listOf("delete:1", "delete:2"), device.out.events.filter { it.startsWith("delete:") })
        // Handled a whole period late: the schedule starts again from the handling, 52 ms on.
        assertEquals(5_752L, machine.nextDeadline())
        device.now = 5_752L
        machine.onTimer(5_752L)
        assertEquals(5_803L, machine.nextDeadline())
    }

    @Test fun theFirstRepeatCountsFromWhenTheDownWasHandled() {
        val device = Device(dispatchMs = 10, workMs = 1)
        val machine = device.machine()
        device.now = 5_010L
        machine.down(0, device.board.x(KeyType.DELETE), RowKeys.Y, 5_000L)
        assertEquals(5_010L + FIRST_MS, machine.nextDeadline())
        // The next is armed as this one is handled, before its delete's work: 52 ms (51.55 rounded) after it was due.
        device.now = 5_404L
        machine.onTimer(5_404L)
        assertEquals(5_456L, machine.nextDeadline())
        assertEquals(5_405L, device.now)
    }

    @Test fun repeatKIsDue5155HundredthsOfAMsTimesKRoundedAfterTheFirst() {
        assertEquals(5_155L, TouchConfig.REPEAT_PERIOD_CENTI_MS)
        val due = listOf(0, 1, 2, 3, 20, 69, 70).map { TouchConfig.repeatDueAt(1_000L, it) - 1_000L }
        // 0, 51.55, 103.1, 154.65, 1031, 3556.95, 3608.5 (halves round up).
        assertEquals(listOf(0L, 52L, 103L, 155L, 1_031L, 3_557L, 3_609L), due)
        for (k in 0..10_000) {
            val exact = k * 5_155L
            val ms = TouchConfig.repeatDueAt(0L, k) * 100L
            assertTrue("repeat $k", ms - exact in -50L..50L)
        }
    }

    @Test fun theRepeatScheduleIsAnchoredToTheFirst() {
        // Handled on time or late by less than a period: due on the series, wherever it was handled.
        for (lateMs in 0L..3L) {
            val schedule = RepeatSchedule()
            val first = schedule.start(handledDownAt = 1_010L)
            assertEquals(1_404L, first)
            var due = first
            for (k in 1..70) {
                due = schedule.next(handledAt = due + lateMs)
                assertEquals("late $lateMs, repeat $k", TouchConfig.repeatDueAt(first, k), due)
            }
            // 70 periods after the first: 51.55 ms apart on average, no drift.
            assertEquals("late $lateMs", 51.55, (due - first) / 70.0, 0.01)
        }
        // A whole period late (at or after the next one's due time): a new series from the handling, no burst.
        val schedule = RepeatSchedule()
        assertEquals(1_394L, schedule.start(1_000L))
        assertEquals(1_446L, schedule.next(1_394L))
        assertEquals(1_497L, schedule.next(1_445L))
        assertEquals(1_549L, schedule.next(1_497L))
        assertEquals(1_652L, schedule.next(1_600L))
        assertEquals(1_703L, schedule.next(1_652L))
        // A new press starts a new series.
        assertEquals(2_394L, schedule.start(2_000L))
        assertEquals(2_446L, schedule.next(2_395L))
    }

    @Test fun aClockBehindTheEventKeepsTheEventsTime() {
        val config = TouchConfig(density = 1f, clock = { 0L })
        assertEquals(5_000L, config.handledAt(5_000L))
        assertEquals(5_000L, TouchConfig(density = 1f).handledAt(5_000L))
    }

    @Test fun oneCharacterAtATimeNeverAWord() {
        val device = Device(dispatchMs = 10, workMs = 1)
        val repeats = device.hold(device.machine(), 6_000L)
        assertEquals((1..repeats.size).toList(), repeats)
        for (r in 0..repeats.size + 10) assertFalse(TouchRules.deletesWord(r))
        // Nothing more on release: a hold deletes from its repeats only.
        assertFalse(device.out.events.contains("delete:0"))
        assertEquals(1, device.out.count("deleteRelease"))
    }

    @Test fun theNominalTimingsStay() {
        assertEquals(400L, TouchConfig.REPEAT_START_MS)
        assertEquals(6L, TouchConfig.REPEAT_ANCHOR_LEAD_MS)
        assertEquals(50L, TouchConfig.REPEAT_INTERVAL_MS)
        assertEquals(5_155L, TouchConfig.REPEAT_PERIOD_CENTI_MS)
        assertEquals(300L, TouchConfig.LONG_PRESS_MS)
        // A tap released just before the first repeat deletes once, on its release.
        val device = Device(dispatchMs = 10, workMs = 1)
        assertEquals(listOf(0), device.hold(device.machine(), FIRST_MS - 1))
        // One held to it deletes from its first repeat (the one that undoes an autocorrection), nothing on release.
        assertEquals(listOf(1), device.hold(device.machine(), FIRST_MS + 1))
        assertTrue(TouchRules.isFirstOfPress(1))
        assertTrue(device.out.events.contains("deleteRelease"))
    }

    private companion object {
        /** When a held Delete's first repeat is due after the handled down: 394 ms. */
        const val FIRST_MS = TouchConfig.REPEAT_START_MS - TouchConfig.REPEAT_ANCHOR_LEAD_MS

        val NO_LATE: (Int) -> Long = { 0L }

        /** r7 Frog's timer: 0.56 ms late on average, in whole ms (14 of every 25 fire a ms late). */
        val FROG_LATE: (Int) -> Long = { k -> ((k + 1) * 14 / 25 - k * 14 / 25).toLong() }

        /** Gboard's on the r20c capture device: 1.55 ms late per repeat (51.55 ms apart), in whole ms (11 of every 20 fire 2 ms late). */
        val GBOARD_LATE: (Int) -> Long = { k -> ((k + 1) * 31 / 20 - k * 31 / 20).toLong() }
    }
}
