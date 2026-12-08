package xyz.beffa.frog.companion.keyboard

import android.view.HapticFeedbackConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How many haptics a touch asks for ([KeyTouchMachine]), pinned against Gboard 15.1: one per key press
 * on touch-down and none on release, one long-press haptic when a letter's accents (or, with 2+
 * languages, the language card) open, every other repeat of a held Delete (LatinIME's thinning), one
 * tick per word a Delete swipe marks, and the space trackpad's cursor steps with no haptic of the
 * machine's own (the view ticks once per touch event that moved the cursor). With Frog's vibrate setting
 * off, the default, none of them reaches a vibrator ([KeyHaptics.play]).
 */
class KeyHapticCountTest {
    private val board = RowKeys.standard()
    private val out = RecordingOutput()
    private val config = TouchConfig(density = 1f)
    private val machine = KeyTouchMachine(board, out, config)
    private var now = 1_000L

    /** Everything that buzzes when vibration is on: press feedback, ticks, long-press and repeat feedback. */
    private fun haptics(): List<String> =
        out.events.filter { it.startsWith("feedback:") || it.startsWith("haptic:") || it == "deleteFeedback" }

    /** Runs the machine's timers until [until], as the view's looper would, and moves the clock there. */
    private fun advanceTo(until: Long) {
        while (true) {
            val at = machine.nextDeadline()
            if (at == KeyTouchMachine.NO_DEADLINE || at > until) break
            machine.onTimer(at)
        }
        now = until
    }

    @Test fun everyKeyPressBuzzesOnceOnTouchDownAndNeverOnRelease() {
        for (slot in board.keys.indices) {
            val type = board.keyOf(slot).type
            val x = board.faceCenterX(slot)
            out.events.clear()
            machine.down(0, x, RowKeys.Y, now)
            assertEquals("$type down", listOf("feedback:${KeyTouchMachine.feedbackOf(type)}"), haptics())
            advanceTo(now + 80)
            machine.up(0, x, RowKeys.Y, now)
            assertEquals("$type release", 1, haptics().size)
            // Apart from the double-tap that locks caps, nothing here depends on the key before.
            advanceTo(now + 400)
        }
    }

    @Test fun rolloverTypingBuzzesOncePerFinger() {
        val a = board.x(KeyType.CHAR, "a")
        val e = board.x(KeyType.CHAR, "e")
        val space = board.x(KeyType.SPACE)
        machine.down(0, a, RowKeys.Y, now)
        machine.down(1, e, RowKeys.Y, now + 30)
        machine.up(0, a, RowKeys.Y, now + 60)
        machine.down(0, space, RowKeys.Y, now + 70)
        machine.up(1, e, RowKeys.Y, now + 90)
        machine.up(0, space, RowKeys.Y, now + 120)
        assertEquals(listOf("feedback:STANDARD", "feedback:STANDARD", "feedback:SPACE"), haptics())
        assertEquals(2, out.count("commit"))
        assertEquals(1, out.count("space"))
    }

    @Test fun aLetterLongPressBuzzesOnceMoreWhenItsAccentsOpen() {
        val e = board.x(KeyType.CHAR, "e")
        val downAt = now
        machine.down(0, e, RowKeys.Y, downAt)
        advanceTo(downAt + TouchConfig.LONG_PRESS_MS - 1)
        assertEquals(listOf("feedback:STANDARD"), haptics())
        advanceTo(downAt + TouchConfig.LONG_PRESS_MS)
        assertEquals(listOf("feedback:STANDARD", "haptic:LONG_PRESS"), haptics())
        assertEquals(1, out.count("moreKeys"))
        // Holding on does not buzz again, and lifting types the choice without a buzz.
        advanceTo(downAt + 1_500)
        machine.up(0, e, RowKeys.Y, now)
        assertEquals(listOf("feedback:STANDARD", "haptic:LONG_PRESS"), haptics())
        assertEquals(1, out.countStarting("choice:"))
    }

    @Test fun aLetterWithoutAccentsNeverBuzzesForItsHold() {
        val a = board.x(KeyType.CHAR, "a")
        machine.down(0, a, RowKeys.Y, now)
        advanceTo(now + 1_500)
        machine.up(0, a, RowKeys.Y, now)
        assertEquals(listOf("feedback:STANDARD"), haptics())
        assertEquals(1, out.count("commit"))
    }

    @Test fun spaceLongPressBuzzesOnceOnlyWithTwoOrMoreLanguages() {
        val space = board.x(KeyType.SPACE)
        machine.down(0, space, RowKeys.Y, now)
        advanceTo(now + 1_500)
        machine.up(0, space, RowKeys.Y, now)
        assertEquals("one language", listOf("feedback:SPACE"), haptics())

        out.events.clear()
        config.spaceLongPressEnabled = true
        val downAt = now + 500
        machine.down(0, space, RowKeys.Y, downAt)
        advanceTo(downAt + config.spaceLongPressMs - 1)
        assertEquals(listOf("feedback:SPACE"), haptics())
        advanceTo(downAt + config.spaceLongPressMs)
        assertEquals(listOf("feedback:SPACE", "haptic:LONG_PRESS"), haptics())
        assertEquals(1, out.count("spaceLongPress"))
        advanceTo(downAt + 1_500)
        machine.up(0, space, RowKeys.Y, now)
        assertEquals(listOf("feedback:SPACE", "haptic:LONG_PRESS"), haptics())
    }

    @Test fun aHeldDeleteBuzzesOnEveryOtherRepeat() {
        val delete = board.x(KeyType.DELETE)
        val downAt = now
        machine.down(0, delete, RowKeys.Y, downAt)
        // Ten repeats: at 400 ms, then every 51 ms.
        advanceTo(downAt + TouchConfig.REPEAT_START_MS + 9 * (TouchConfig.REPEAT_INTERVAL_MS + TouchConfig.REPEAT_LAG_MS))
        machine.up(0, delete, RowKeys.Y, now)
        val feedbackAndDeletes = out.events.filter { it == "feedback:DELETE" || it == "deleteFeedback" || it.startsWith("delete:") }
        val expected = mutableListOf("feedback:DELETE")
        for (repeat in 1..10) {
            if (repeat % 2 == 1) expected += "deleteFeedback"
            expected += "delete:$repeat"
        }
        assertEquals(expected, feedbackAndDeletes)
        assertEquals(1 + 5, haptics().size)
        assertEquals("deleteRelease", out.events.last())
    }

    @Test fun aDeleteTapBuzzesOnceOnTouchDown() {
        val delete = board.x(KeyType.DELETE)
        machine.down(0, delete, RowKeys.Y, now)
        advanceTo(now + 100)
        machine.up(0, delete, RowKeys.Y, now)
        assertEquals(listOf("feedback:DELETE"), haptics())
        assertEquals(1, out.count("delete:0"))
    }

    @Test fun aDeleteSwipeTicksOncePerWordItMarks() {
        val delete = board.x(KeyType.DELETE)
        machine.down(0, delete, RowKeys.Y, now)
        // Left across the keys in 1 px steps, 1 ms apart, well before the first repeat would be due.
        for (dx in 1..130) machine.move(0, delete - dx, RowKeys.Y, now + dx)
        // And back a little: un-marking a word ticks too.
        for (dx in 129 downTo 90) machine.move(0, delete - dx, RowKeys.Y, now + 260 - dx)
        machine.up(0, delete - 90, RowKeys.Y, now + 200)
        val swipes = out.countStarting("swipe:")
        assertTrue("words marked: $swipes", swipes >= 4)
        assertEquals(listOf("feedback:DELETE") + List(swipes) { "haptic:TICK" }, haptics())
        // Each tick comes with its word count, never on its own.
        for (i in out.events.indices) {
            if (out.events[i] == "haptic:TICK") assertTrue(out.events[i + 1].startsWith("swipe:"))
        }
        assertEquals(0, out.countStarting("delete:"))
    }

    @Test fun theSpaceTrackpadStepsTheCursorAsTodayWithNoHapticOfItsOwn() {
        val space = board.x(KeyType.SPACE)
        val downAt = now
        machine.down(0, space, RowKeys.Y, downAt)
        advanceTo(downAt + TouchConfig.TRACKPAD_MIN_MS)
        val dxEnd = 70
        for (dx in 1..dxEnd) machine.move(0, space + dx, RowKeys.Y, now + dx)
        machine.up(0, space + dxEnd, RowKeys.Y, now + dxEnd + 10)
        val steps = out.events.filter { it.startsWith("cursor:") }
        // The first character at trackpadStart (17 dp), then one per cursorStep (12.6 dp): 5 at 70 dp.
        assertEquals(TouchRules.cursorSteps(dxEnd.toFloat(), config), steps.size)
        assertEquals(5, steps.size)
        assertTrue(steps.all { it == "cursor:1" })
        // The machine asks for no haptic: the view ticks once per touch event that moved the cursor.
        assertEquals(listOf("feedback:SPACE"), haptics())
        assertEquals(0, out.count("space"))
    }

    @Test fun vibrationIsOffByDefaultAndThenNoVibratorIsTouched() {
        assertFalse(KeyboardPrefs(MemoryPrefs()).vibrate)
        val output = CountingOutput()
        val constants = listOf(
            HapticFeedbackConstants.KEYBOARD_PRESS,
            HapticFeedbackConstants.KEYBOARD_TAP,
            HapticFeedbackConstants.LONG_PRESS,
            HapticFeedbackConstants.CLOCK_TICK,
        )
        for (sdk in 29..37) for (constant in constants) KeyHaptics.play(vibrate = false, sdk, constant, output)
        assertEquals(0, output.calls)
    }

    @Test fun withVibrationOnEachHapticPlaysExactlyOnce() {
        val output = CountingOutput()
        // A typed word with a held Delete: every haptic the machine asked for is one buzz, no more.
        val a = board.x(KeyType.CHAR, "a")
        val delete = board.x(KeyType.DELETE)
        for (i in 0 until 4) {
            machine.down(0, a, RowKeys.Y, now)
            advanceTo(now + 60)
            machine.up(0, a, RowKeys.Y, now)
            advanceTo(now + 60)
        }
        machine.down(0, delete, RowKeys.Y, now)
        advanceTo(now + TouchConfig.REPEAT_START_MS + 3 * TouchConfig.REPEAT_INTERVAL_MS)
        machine.up(0, delete, RowKeys.Y, now)
        for (event in haptics()) {
            val constant = if (event == "haptic:LONG_PRESS") HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_PRESS
            KeyHaptics.play(vibrate = true, sdk = 35, constant, output)
        }
        assertEquals(4 + 1 + 2, haptics().size)
        assertEquals(haptics().size, output.vibrations)
        assertEquals(0, output.viewHaptics)
    }

    private class CountingOutput : KeyHaptics.Output {
        var calls = 0
        var vibrations = 0
        var viewHaptics = 0
        override fun hasVibrator(): Boolean { calls++; return true }
        override fun isPowerSave(): Boolean { calls++; return false }
        override fun vibrate(effect: Int) { calls++; vibrations++ }
        override fun viewHaptic(constant: Int) { calls++; viewHaptics++ }
    }
}
