package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** C141c: only the first input view a process builds draws the smaller ?123. */
class FirstInputViewTest {
    @Test
    fun onlyTheFirstBuildIsTheFirstInputView() {
        val builds = FirstInputView.BuildCounter()
        assertTrue(builds.next())
        repeat(5) { assertFalse(builds.next()) }
    }

    @Test
    fun countersAreIndependent() {
        val a = FirstInputView.BuildCounter()
        assertTrue(a.next())
        assertFalse(a.next())
        assertTrue(FirstInputView.BuildCounter().next())
    }
}
