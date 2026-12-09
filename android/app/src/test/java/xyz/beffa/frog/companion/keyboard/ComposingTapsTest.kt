package xyz.beffa.frog.companion.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [ComposingTaps]: each tapped letter's offset follows it in the composing word, and only it. */
class ComposingTapsTest {
    private val word = StringBuilder()

    @Before fun start() = ComposingTaps.forget()

    @After fun end() = ComposingTaps.forget()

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

    /**
     * A word taken up again from the text ("hel" after "hello" was typed and committed) or met in a new field
     * was not tapped here: it has none of the last word's taps, and a letter typed onto it has only its own.
     */
    @Test fun aResumedWordHasNoneOfTheLastWordsTaps() {
        for (letter in "hello") tap(letter.toString(), 0.3f, 0f)
        word.clear()
        ComposingTaps.forget()
        word.append("hel") // the keyboard resumes composing the word before the cursor
        assertNull(ComposingTaps.of("hel"))
        tap("p", -0.2f, 0f)
        val taps = ComposingTaps.of("help")!!
        assertFalse((0..2).any { taps.known(it) })
        assertEquals(-0.2f, taps.dx(3), 0f)
    }

    /** The keyboard asks several times per key: the same answer, until a letter changes it. */
    @Test fun theAnswerIsKeptUntilTheWordChanges() {
        tap("o", 0.1f, 0f)
        val first = ComposingTaps.of("o")
        assertSame(first, ComposingTaps.of("o"))
        tap("n", 0.2f, 0f)
        val again = ComposingTaps.of("o")
        assertNotSame(first, again)
        // Equal by content, as a question's part ([SuggestionEngine.Query.taps]).
        assertEquals(first, again)
        assertEquals(first.hashCode(), again.hashCode())
        assertFalse(again == ComposingTaps.of("on"))
    }

    /**
     * Across in key widths, down in rows of [ErrorModel.ROW_ASPECT] key widths: half a row up leans as far on a
     * portrait key (107 px keys, 151 px rows) as on a landscape one (90 px keys, 50 px rows).
     */
    @Test fun offsetsAreInKeyWidthsAcrossAndRowsDown() {
        assertEquals(0.25f, ComposingTaps.across(126.75f, 100f, 107f), 1e-6f)
        assertEquals(-0.5f * ErrorModel.ROW_ASPECT, ComposingTaps.down(100f - 75.5f, 100f, 151f), 1e-6f)
        assertEquals(-0.5f * ErrorModel.ROW_ASPECT, ComposingTaps.down(100f - 25f, 100f, 50f), 1e-6f)
        assertTrue(ComposingTaps.across(10f, 0f, 0f).isNaN())
        assertTrue(ComposingTaps.down(10f, 0f, 0f).isNaN())
    }
}
