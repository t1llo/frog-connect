package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every keyboard haptic goes the keys' way ([KeyHapticPlayer], via [keyHaptic] outside the service): a
 * direct View.performHapticFeedback would be silent on Android 13+ with the system's touch feedback off
 * while the keys still buzz, and would play a different effect strength. Source guard.
 */
class KeyHapticRoutingTest {
    private val dir = File("src/main/java/xyz/beffa/frog/companion/keyboard")

    private fun sources(): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList().also {
            assertTrue("keyboard sources not found from ${File(".").absolutePath}", it.size > 20)
        }

    @Test fun onlyKeyHapticsCallsTheViewHapticDirectly() {
        val offenders = sources().filter { it.name != "KeyHaptics.kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                if ("performHapticFeedback(" in line) "${f.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertEquals("use View.keyHaptic(constant, theme.vibrateEnabled) instead", emptyList<String>(), offenders)
    }

    @Test fun everyKeyHapticFollowsFrogsVibrateSetting() {
        // Off by default, so each surface must pass the setting, never a constant true.
        val calls = sources().flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                if (Regex("""\bkeyHaptic\(""").containsMatchIn(line) && "fun " !in line) "${f.name}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("expected the panels' haptics to go through keyHaptic, found ${calls.size}", calls.size >= 15)
        val unguarded = calls.filterNot { it.contains(Regex("""keyHaptic\([^,]+,\s*theme\.vibrateEnabled\)""")) }
        assertEquals(emptyList<String>(), unguarded)
    }
}
