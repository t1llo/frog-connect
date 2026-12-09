package xyz.beffa.frog.companion.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [ComposingTaps]: each tapped letter's offset follows it in the composing word, and only it. */
class ComposingTapsTest {
    private val word = StringBuilder()

    @Before fun start() = ComposingTaps.clear()

    @After fun end() = ComposingTaps.clear()

    private fun tap(letter: String, x: Float, y: Float) {
        ComposingTaps.tapped(x, y)
        ComposingTaps.append(word, letter)
        ComposingTaps.tapped(Float.NaN, Float.NaN)
    }

    @Test fun eachLetterKeepsItsTap() {
        tap("h", 0.1f, -0.2f)
        tap("e", 0.4f, 0f)
        assertEquals("he", word.toString())
        val taps = ComposingTaps.of("he")!!
        assertEquals(2, taps.size)
        assertEquals(0.1f, taps.dx(0), 0f)
        assertEquals(-0.2f, taps.dy(0), 0f)
        assertEquals(0.4f, taps.dx(1), 0f)
        // The worker may ask for the word a letter earlier.
        assertEquals(0.1f, ComposingTaps.of("h")!!.dx(0), 0f)
    }

    @Test fun aLetterTypedWithoutATapHasNone() {
        tap("h", 0.1f, 0f)
        ComposingTaps.append(word, "é") // a long-press choice: no tap announced
        val taps = ComposingTaps.of("hé")!!
        assertTrue(taps.known(0))
        assertFalse(taps.known(1))
    }

    @Test fun aRetypedLetterReplacesTheOldTap() {
        tap("c", 0f, 0f)
        tap("a", 0.3f, 0f)
        tap("t", 0f, 0f)
        word.setLength(2) // Delete, done by the keyboard without telling the taps
        tap("r", -0.2f, 0.1f)
        val taps = ComposingTaps.of("car")!!
        assertEquals(-0.2f, taps.dx(2), 0f)
        // "cat" is no longer the word: its "t" has no tap.
        assertFalse(ComposingTaps.of("cat")!!.known(2))
    }

    @Test fun aNewWordForgetsTheLastOnesLetters() {
        tap("o", 0.2f, 0f)
        tap("n", 0.2f, 0f)
        word.clear()
        tap("o", -0.1f, 0f)
        val taps = ComposingTaps.of("on")!!
        assertEquals(-0.1f, taps.dx(0), 0f)
        assertFalse(taps.known(1))
    }

    @Test fun aWordNeverTappedHasNoTaps() {
        assertNull(ComposingTaps.of("hello"))
        tap("x", 0f, 0f)
        assertNull(ComposingTaps.of("hello"))
    }
}
