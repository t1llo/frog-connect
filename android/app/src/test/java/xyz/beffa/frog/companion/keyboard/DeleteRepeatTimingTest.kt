package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where a held Delete stops, on a model of the device's clock: a touch reaches the keyboard [Device.dispatchMs]
 * after its event time, each repeat's delete takes [Device.workMs] on the main thread, and the timer runs
 * [Device.lateMs] after its deadline. Gboard (r07c rec_delete_hold, both themes) arms its first repeat
 * [TouchConfig.REPEAT_START_MS] after it handled the touch-down, as AOSP LatinIME does, and each next one
 * [TouchConfig.REPEAT_INTERVAL_MS] after the previous one was handled: 51.0 ms apart on the emulator (65
 * intervals in 3.316 s). Its 4.0 s hold over "The quick brown fox jumps over the lazy dog and then runs back
 * home again before dinner" took 71 characters and stopped at "The quick brown |"; Frog, timing from the
 * event and from the timer's start, took 72 and stopped at "The quick brown|".
 */
class DeleteRepeatTimingTest {
    private class Device(val dispatchMs: Long, val workMs: Long, val lateMs: Long = 0L) {
        var now = 0L
        val clock = TouchConfig.Clock { now }
        val board = RowKeys.standard()
        val out = object : RecordingOutput() {
            override fun delete(repeat: Int) {
                super.delete(repeat)
                now += workMs
            }
        }

        fun machine(withClock: Boolean = true) =
            KeyTouchMachine(board, out, TouchConfig(density = 1f, clock = if (withClock) clock else null))

        /**
         * Holds Delete from event time [downAt] for [holdMs] (the up's event time is [downAt] + [holdMs]),
         * running the machine's timer as a looper would, and returns the repeats' numbers in order.
         */
        fun hold(machine: KeyTouchMachine<Int>, holdMs: Long, downAt: Long = 1_000L): List<Int> {
            out.events.clear()
            val x = board.x(KeyType.DELETE)
            now = downAt + dispatchMs
            machine.down(0, x, RowKeys.Y, downAt)
            val upHandledAt = downAt + holdMs + dispatchMs
            while (true) {
                val at = machine.nextDeadline()
                if (at == KeyTouchMachine.NO_DEADLINE || at + lateMs >= upHandledAt) break
                now = at + lateMs
                machine.onTimer(now)
            }
            now = upHandledAt
            machine.up(0, x, RowKeys.Y, downAt + holdMs)
            return out.events.filter { it.startsWith("delete:") }.map { it.removePrefix("delete:").toInt() }
        }
    }

    /**
     * How many characters Gboard's Delete takes when held [holdMs]: the first at dispatch + 400 ms (+ the
     * timer's lateness), each next 50 ms after the previous one's work is done, none once the up is handled;
     * released before the first, it was a tap, which deletes one on its release.
     */
    private fun gboardCount(holdMs: Long, dispatchMs: Long, workMs: Long, lateMs: Long = 0L): Int {
        val upHandledAt = holdMs + dispatchMs
        var at = dispatchMs + TouchConfig.REPEAT_START_MS + lateMs
        var n = 0
        while (at < upHandledAt) {
            n++
            at += workMs + TouchConfig.REPEAT_INTERVAL_MS + lateMs
        }
        return if (n == 0) 1 else n
    }

    private val sentence = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"

    @Test fun theCapturesHoldStopsWhereGboardsDid() {
        val device = Device(dispatchMs = 10, workMs = 1)
        val machine = device.machine()
        // r07c: down, 4.0 s, up, as capture.py sends them; any up handled from 3.971 s to 4.020 s alike.
        for (hold in 3_971L..4_020L) {
            val deleted = device.hold(machine, hold).size
            assertEquals("hold $hold ms", gboardCount(hold, 10, 1), deleted)
            assertEquals("hold $hold ms", "The quick brown ", sentence.dropLast(deleted))
        }
    }

    @Test fun timedFromTheEventAndTheTimersStartItRanAhead() {
        // What Frog did before: the first repeat 400 ms after the event time, each next 50 ms after the timer
        // fired, before the delete's work. On this device that is two characters more than Gboard over 4 s.
        val device = Device(dispatchMs = 10, workMs = 1)
        val deleted = device.hold(device.machine(withClock = false), 4_000L).size
        assertEquals(73, deleted)
        assertEquals("The quick brow", sentence.dropLast(deleted))
    }

    @Test fun matchesGboardsChainForEveryHoldAndDevice() {
        for (dispatch in listOf(0L, 4L, 10L, 16L)) {
            for (work in listOf(0L, 1L, 3L)) {
                for (late in listOf(0L, 1L)) {
                    val device = Device(dispatch, work, late)
                    val machine = device.machine()
                    for (hold in 0L..6_000L step 7L) {
                        assertEquals(
                            "dispatch $dispatch, work $work, late $late, hold $hold",
                            gboardCount(hold, dispatch, work, late),
                            device.hold(machine, hold).size,
                        )
                    }
                }
            }
        }
    }

    @Test fun theFirstRepeatCountsFromWhenTheDownWasHandled() {
        val device = Device(dispatchMs = 10, workMs = 1)
        val machine = device.machine()
        device.now = 5_010L
        machine.down(0, device.board.x(KeyType.DELETE), RowKeys.Y, 5_000L)
        assertEquals(5_010L + TouchConfig.REPEAT_START_MS, machine.nextDeadline())
        // The next one counts from the end of the first one's delete.
        device.now = 5_410L
        machine.onTimer(5_410L)
        assertEquals(5_411L + TouchConfig.REPEAT_INTERVAL_MS, machine.nextDeadline())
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
}
