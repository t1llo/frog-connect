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

    /** The file's lines that are code, as "Name.kt:line: text"; whole-line comments and KDoc are left out. */
    private fun codeLines(name: String, lines: List<String>): List<Pair<String, String>> =
        lines.mapIndexedNotNull { i, line ->
            val t = line.trim()
            if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) null else "$name:${i + 1}: $t" to t
        }

    private fun code(): List<Pair<String, String>> = sources().flatMap { codeLines(it.name, it.readLines()) }

    @Test fun onlyKeyHapticsCallsTheViewHapticDirectly() {
        val offenders = code().filter { (at, t) -> !at.startsWith("KeyHaptics.kt:") && "performHapticFeedback(" in t }.map { it.first }
        assertEquals("use View.keyHaptic(constant, theme.vibrateEnabled) instead", emptyList<String>(), offenders)
    }

    @Test fun everyKeyHapticFollowsFrogsVibrateSetting() {
        // Off by default, so each surface must pass the setting, never a constant true. The floor only
        // proves the guard sees the call sites; merging some of them into a helper stays above it.
        val calls = code().filter { (_, t) -> Regex("""\bkeyHaptic\(""").containsMatchIn(t) && "fun " !in t }.map { it.first }
        assertTrue("expected the panels' haptics to go through keyHaptic, found ${calls.size}", calls.size >= 10)
        val unguarded = calls.filterNot { it.contains(Regex("""keyHaptic\([^,]+,\s*theme\.vibrateEnabled\)""")) }
        assertEquals(emptyList<String>(), unguarded)
    }

    @Test fun commentsThatNameTheCallsAreNotCode() {
        val src = listOf(
            "/**",
            " * Unlike View.performHapticFeedback(KEYBOARD_TAP), this follows the setting;",
            " */",
            "    // was performHapticFeedback(LONG_PRESS); see keyHaptic(constant, vibrate)",
            "    /* performHapticFeedback(X) */",
            "    keyHaptic(HapticFeedbackConstants.KEYBOARD_TAP, theme.vibrateEnabled)",
        )
        assertEquals(listOf("Strip.kt:6: keyHaptic(HapticFeedbackConstants.KEYBOARD_TAP, theme.vibrateEnabled)"),
            codeLines("Strip.kt", src).map { it.first })
    }
}
