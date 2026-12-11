package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where a held Delete stops, on a model of the device's clock, calibrated to the captures (rec_delete_hold,
 * a 4.0 s hold over [sentence], both themes):
 * - r07c: Gboard deleted 71 characters and stopped at "The quick brown |", its repeats 51.0 ms apart (65
 *   intervals in 3.316 s); Frog (r7) deleted 72 and stopped at "The quick brown|", 50.56 ms apart.
 * - r19c: Gboard deleted 71 again in both themes, 51.2 ms apart. Frog (r19, each repeat chained 50 ms from
 *   when the last was handled, never under 51 from when it was due) took 51.73 ms a character in light
 *   against Gboard's 50.56 (recording_metrics DELETE HOLD; an earlier median of 52.9 ms counted the cursor
 *   blink), its timer about 1-3 ms late a repeat: in light it kept one character more than Gboard (text
 *   edge x 438 against 402), in dark the same (50.64 against 50.68 ms).
 *
 * In the model a touch reaches the keyboard [Device.dispatchMs] after its event time, each repeat's delete
 * takes [Device.workMs] of main-thread time, and the k-th timer fires [Device.late] ms after it is due.
 * LatinIME arms its first repeat 400 ms after it handled the down and each next one 50 ms after it handled
 * the last (PointerTracker.onKeyRepeat): its period is 50 ms plus the looper's lateness, which adds up. Frog
 * keeps Gboard's measured period instead, anchored to the first repeat ([TouchConfig.nextRepeatAt]): repeat
 * n is due at the first + (n - 1) x 51 ms, whatever its timer's lateness or its delete's work.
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
         */
        fun hold(machine: KeyTouchMachine<Int>, holdMs: Long, downAt: Long = 1_000L): List<Int> {
            out.events.clear()
            firedAt.clear()
            val x = board.x(KeyType.DELETE)
            now = downAt + dispatchMs
            machine.down(0, x, RowKeys.Y, downAt)
            val upHandledAt = downAt + holdMs + dispatchMs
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
     * How many characters LatinIME's chain takes when held [holdMs] (r7 Frog's from the down's event time,
     * [fromEvent]): the first 400 ms after the down (+ the timer's lateness), each next 50 ms after the last
     * was handled, before its delete; none once the up is handled. Released before the first, it was a tap,
     * which deletes one on its release.
     */
    private fun latinImeCount(holdMs: Long, dispatchMs: Long, late: (Int) -> Long, fromEvent: Boolean = false): Int {
        val upHandledAt = holdMs + dispatchMs
        var due = (if (fromEvent) 0L else dispatchMs) + TouchConfig.REPEAT_START_MS
        var n = 0
        while (true) {
            val fires = due + late(n)
            if (fires >= upHandledAt) break
            n++
            due = fires + TouchConfig.REPEAT_INTERVAL_MS
        }
        return if (n == 0) 1 else n
    }

    /**
     * How many characters the anchored schedule takes when held [holdMs]: repeat n due 400 ms after the
     * handled down + (n - 1) x 51 ms and run [late] ms after that; none once the up is handled. Released
     * before the first, it was a tap, which deletes one on its release.
     */
    private fun anchoredCount(holdMs: Long, late: (Int) -> Long): Int {
        var n = 0
        while (TouchConfig.REPEAT_START_MS + n * TouchConfig.REPEAT_PERIOD_MS + late(n) < holdMs) n++
        return if (n == 0) 1 else n
    }

    /** Mean ms between the repeats from the 6th on, as the captures measured them. */
    private fun cadence(fired: List<Long>): Double = (fired.last() - fired[5]).toDouble() / (fired.size - 6)

    private val sentence = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"

    @Test fun theModelReproducesBothCaptures() {
        // r7 Frog: 72 characters, 50.56 ms apart; Gboard: 71, 51.0 ms apart. A 10 ms dispatch.
        assertEquals(72, latinImeCount(4_000, 10, FROG_LATE, fromEvent = true))
        assertEquals("The quick brown", sentence.dropLast(72))
        assertEquals(71, latinImeCount(4_000, 10, GBOARD_LATE))
        assertEquals("The quick brown ", sentence.dropLast(71))
        // The r7 cadence, on the same model: 50 ms plus 0.56 ms of lateness.
        val fired = ArrayList<Long>()
        var due = TouchConfig.REPEAT_START_MS
        for (k in 0 until 72) {
            val fires = due + FROG_LATE(k)
            fired += fires
            due = fires + TouchConfig.REPEAT_INTERVAL_MS
        }
        assertEquals(50.56, cadence(fired), 0.02)
    }

    /**
     * The capture's hold stops where Gboard's did, 51.0 ms apart, whatever Frog's own timer lateness (none,
     * r7's 0.56 ms, 1, 2 and 3 ms a repeat: r19c's was about 2-3) and however long its delete takes (0 to
     * 3 ms), for any lift from 3.972 to 4.020 s after the down. The schedule is anchored, so lateness never
     * adds up; it only moves the last repeat by its own ms, so at 2 and 3 ms a repeat the earliest lift that
     * keeps all 71 is 3.973 and 3.974 s (a 51 ms window cannot hold 49 ms of lifts and 3 ms of lateness).
     */
    @Test fun theCapturesHoldStopsWhereGboardsDid() {
        val late2: (Int) -> Long = { 2L }
        val late3: (Int) -> Long = { 3L }
        // Each timer model with its most ms late a repeat.
        for ((most, late) in listOf(0L to NO_LATE, 1L to FROG_LATE, 1L to GBOARD_LATE, 2L to late2, 3L to late3)) {
            for (work in 0L..3L) {
                val device = Device(dispatchMs = 10, workMs = work, late = late)
                val machine = device.machine()
                for (hold in maxOf(3_972L, 3_971L + most)..4_020L) {
                    val deleted = device.hold(machine, hold).size
                    assertEquals("late $most, work $work, hold $hold", 71, deleted)
                    assertEquals("late $most, work $work, hold $hold", "The quick brown ", sentence.dropLast(deleted))
                }
                device.hold(machine, 4_000)
                assertEquals("late $most, work $work", 51.0, cadence(device.firedAt), 0.05)
            }
        }
    }

    /** A chain from the handling falls behind on a late timer; the anchored schedule does not. */
    @Test fun aChainFromTheHandlingFallsBehindOnALateTimer() {
        val late3: (Int) -> Long = { 3L }
        // 3 ms late a repeat: chained, 53 ms apart and 68 by a 4.0 s lift, where Gboard took 71; anchored, 71.
        assertEquals(68, latinImeCount(4_000, 10, late3))
        assertEquals(71, anchoredCount(4_000, late3))
        val device = Device(dispatchMs = 10, workMs = 2, late = late3)
        assertEquals(71, device.hold(device.machine(), 4_000).size)
    }

    /**
     * On a device whose timer runs as Gboard's did on the capture device, the same count as Gboard's chain
     * for every hold, dispatch and delete time.
     */
    @Test fun matchesGboardsChainForEveryHold() {
        for (dispatch in listOf(0L, 4L, 10L, 16L)) {
            for (work in listOf(0L, 1L, 3L)) {
                val device = Device(dispatch, work, GBOARD_LATE)
                val machine = device.machine()
                for (hold in 0L..6_000L step 7L) {
                    assertEquals(
                        "dispatch $dispatch, work $work, hold $hold",
                        latinImeCount(hold, dispatch, GBOARD_LATE),
                        device.hold(machine, hold).size,
                    )
                }
            }
        }
    }

    /**
     * A busy main thread (each timer 3 ms late, deletes of 2 ms): the repeats stay on the anchored 51 ms
     * schedule. LatinIME's chain would stretch to 53 ms there, but Gboard's on-device cadence holds at
     * 51.0-51.2 ms (r07c, r19c), so Frog keeps 51 and stops where Gboard does.
     */
    @Test fun aBusyDeviceKeepsGboardsCadence() {
        val busy: (Int) -> Long = { 3L }
        val device = Device(dispatchMs = 10, workMs = 2, late = busy)
        val machine = device.machine()
        for (hold in 0L..6_000L step 11L) {
            assertEquals("hold $hold", anchoredCount(hold, busy), device.hold(machine, hold).size)
        }
        device.hold(machine, 6_000)
        assertEquals(51.0, cadence(device.firedAt), 0.01)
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
        // Handled a whole period late: the schedule starts again 51 ms from the handling.
        assertEquals(5_700L + TouchConfig.REPEAT_PERIOD_MS, machine.nextDeadline())
    }

    @Test fun theFirstRepeatCountsFromWhenTheDownWasHandled() {
        val device = Device(dispatchMs = 10, workMs = 1)
        val machine = device.machine()
        device.now = 5_010L
        machine.down(0, device.board.x(KeyType.DELETE), RowKeys.Y, 5_000L)
        assertEquals(5_010L + TouchConfig.REPEAT_START_MS, machine.nextDeadline())
        // The next is armed as this one is handled, before its delete's work: 51 ms after it was due.
        device.now = 5_410L
        machine.onTimer(5_410L)
        assertEquals(5_410L + TouchConfig.REPEAT_INTERVAL_MS + TouchConfig.REPEAT_LAG_MS, machine.nextDeadline())
        assertEquals(5_411L, device.now)
    }

    @Test fun theRepeatScheduleIsAnchoredToTheFirst() {
        val period = TouchConfig.REPEAT_PERIOD_MS
        assertEquals(51L, period)
        // Handled on time or late by less than a period: 51 ms after it was due, wherever it was handled.
        assertEquals(1_051L, TouchConfig.nextRepeatAt(due = 1_000L, handledAt = 1_000L))
        assertEquals(1_051L, TouchConfig.nextRepeatAt(due = 1_000L, handledAt = 1_003L))
        assertEquals(1_051L, TouchConfig.nextRepeatAt(due = 1_000L, handledAt = 1_050L))
        // A whole period late (at or after the next one's due time): 51 ms after the handling, no burst.
        assertEquals(1_102L, TouchConfig.nextRepeatAt(due = 1_000L, handledAt = 1_051L))
        assertEquals(1_351L, TouchConfig.nextRepeatAt(due = 1_000L, handledAt = 1_300L))
        // Seventy repeats, each handled 3 ms late: repeat n is still due at the first + (n - 1) x 51 ms.
        val first = 1_410L
        var due = first
        for (n in 1..70) {
            assertEquals("repeat $n", first + (n - 1) * period, due)
            due = TouchConfig.nextRepeatAt(due, handledAt = due + 3)
        }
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
        assertEquals(50L, TouchConfig.REPEAT_INTERVAL_MS)
        assertEquals(300L, TouchConfig.LONG_PRESS_MS)
        // A tap released just before the first repeat deletes once, on its release.
        val device = Device(dispatchMs = 10, workMs = 1)
        assertEquals(listOf(0), device.hold(device.machine(), TouchConfig.REPEAT_START_MS - 1))
        assertTrue(device.out.events.contains("deleteRelease"))
    }

    private companion object {
        val NO_LATE: (Int) -> Long = { 0L }

        /** r7 Frog's timer: 0.56 ms late on average, in whole ms (14 of every 25 fire a ms late). */
        val FROG_LATE: (Int) -> Long = { k -> ((k + 1) * 14 / 25 - k * 14 / 25).toLong() }

        /** Gboard's on the capture device: 1.0 ms late per repeat (51.0 ms apart). */
        val GBOARD_LATE: (Int) -> Long = { 1L }
    }
}
