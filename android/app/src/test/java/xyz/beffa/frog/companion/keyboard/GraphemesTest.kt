package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphemesTest {
    /** What is left after one backspace. */
    private fun backspace(text: String): String = text.substring(0, text.length - Graphemes.lastLength(text))

    @Test fun plainTextLosesOneCharacter() {
        assertEquals("hell", backspace("hello"))
        assertEquals("", backspace("a"))
        assertEquals(0, Graphemes.lastLength(""))
        assertEquals("ab", backspace("ab "))
    }

    @Test fun skinToneEmojiGoesAsOne() {
        assertEquals("hi ", backspace("hi 👍🏽"))
        assertEquals("", backspace("🧑🏿"))
    }

    @Test fun presentationSelectorGoesWithItsEmoji() {
        assertEquals("I ", backspace("I ❤️"))
        assertEquals("", backspace("☺️"))
    }

    @Test fun flagsPairRegionalIndicators() {
        assertEquals("go ", backspace("go 🇨🇭"))
        assertEquals("🇩🇪", backspace("🇩🇪🇨🇭"))
        // An odd run ends in a lone indicator, which goes by itself.
        assertEquals("🇩🇪", backspace("🇩🇪🇨"))
    }

    @Test fun keycapGoesAsOne() {
        assertEquals("x", backspace("x1️⃣"))
        assertEquals("", backspace("#️⃣"))
        assertEquals("", backspace("*️⃣"))
    }

    @Test fun zwjSequencesGoAsOne() {
        assertEquals("", backspace("👨‍👩‍👧‍👦"))
        assertEquals("a", backspace("a🏳️‍🌈"))
        assertEquals("👍", backspace("👍👩‍💻"))
        assertEquals("", backspace("🧑🏻‍❤️‍💋‍🧑🏼"))
        assertEquals("", backspace("🙋🏽‍♀️"))
        assertEquals("", backspace("🐦‍🔥"))
        assertEquals("", backspace("🏃🏾‍♂️‍➡️"))
    }

    @Test fun tagSequenceFlagGoesAsOne() {
        assertEquals("x", backspace("x🏴󠁧󠁢󠁳󠁣󠁴󠁿"))
    }

    @Test fun combiningMarksAndIndicSignsGoOneAtATime() {
        // Like Android's text fields: fix an accent or a vowel sign without retyping the letter.
        assertEquals("e", backspace("é"))
        assertEquals("क", backspace("कि"))
    }

    @Test fun crLfGoesAsOne() {
        assertEquals("a", backspace("a\r\n"))
        assertEquals("a", backspace("a\n"))
    }

    @Test fun strayModifiersAfterTextGoAlone() {
        assertEquals("a", backspace("a🏽"))
        assertEquals("a", backspace("a️"))
    }

    @Test fun readCutInsideASurrogatePairIsSafe() {
        // getTextBeforeCursor can start in the middle of an emoji.
        val cut = "👍🏽".substring(1) // low surrogate of 👍, then 🏽
        assertEquals(2, Graphemes.lastLength(cut))
        assertEquals(1, Graphemes.lastLength("\uDC4D"))
    }

    // region CursorTrack: the space-bar trackpad's whole-character steps

    private val thumb = "👍🏽"
    private val family = "👨‍👩‍👧"
    private val swiss = "🇨🇭"
    private val text = "a${thumb}b${family}c${swiss}d"

    /** Every place the cursor may stop in [text]: between whole characters. */
    private val stops = run {
        val out = ArrayList<Int>()
        var at = 0
        out += at
        for (unit in listOf("a", thumb, "b", family, "c", swiss, "d")) {
            at += unit.length
            out += at
        }
        out
    }

    @Test fun aDragLeftAcrossEmojiNeverLandsInsideThem() {
        val track = CursorTrack()
        track.start(before = text, after = "", selStart = text.length, selEnd = text.length)
        assertTrue(track.known)
        assertEquals(7, track.stopsLeft)
        assertEquals(0, track.stopsRight)
        val seen = (1..7).map { track.positionAt(-it) }
        assertEquals(stops.reversed().drop(1), seen)
        // Past the start it stays at the start.
        assertEquals(0, track.positionAt(-20))
        assertEquals(-7, track.clamp(-20))
    }

    @Test fun aDragRightAcrossEmojiNeverLandsInsideThem() {
        val track = CursorTrack()
        track.start(before = "", after = text, selStart = 0, selEnd = 0)
        assertEquals(7, track.stopsRight)
        assertEquals(stops.drop(1), (1..7).map { track.positionAt(it) })
        assertEquals(text.length, track.positionAt(99))
    }

    @Test fun everyStepOfABackAndForthDragIsAWholeCharacterStop() {
        // The cursor in the middle of the family: left from the selection's start, right from its end.
        val selStart = "a${thumb}b".length
        val selEnd = selStart + family.length
        val track = CursorTrack()
        track.start(before = text.substring(0, selStart), after = text.substring(selEnd), selStart = selStart, selEnd = selEnd)
        for (steps in -10..10) {
            val at = track.positionAt(steps)
            if (steps == 0) {
                // Back where the drag began: the selection as it was.
                assertEquals(-1, at)
                assertEquals(selStart, track.originStart)
                assertEquals(selEnd, track.originEnd)
            } else {
                assertTrue("$steps -> $at", at in stops)
            }
        }
        assertEquals("a".length, track.positionAt(-2))
        assertEquals(selEnd + 1, track.positionAt(1))
        assertEquals(selEnd + 1 + swiss.length, track.positionAt(2))
    }

    @Test fun aDragThatOvershootsBothEndsTurnsBackAtOnceAndRestoresTheSelection() {
        // The family selected; the drag runs past the right end, turns back, crosses where it began and
        // runs past the left end: the same calls the service makes per trackpad step.
        val selStart = "a${thumb}b".length
        val selEnd = selStart + family.length
        val track = CursorTrack()
        track.start(before = text.substring(0, selStart), after = text.substring(selEnd), selStart = selStart, selEnd = selEnd)
        val moves = ArrayList<Pair<Int, Int>>()
        fun step(delta: Int): Boolean {
            val moved = track.move(delta)
            if (moved) moves += track.targetStart to track.targetEnd
            return moved
        }

        assertTrue(step(1))
        assertEquals(selEnd + 1 to selEnd + 1, moves.last())
        // Overshoot: 3 stops on the right, the finger goes 6 further; only the first 2 move.
        assertTrue(step(6))
        assertEquals(text.length to text.length, moves.last())
        assertEquals(3, track.steps)
        assertFalse(step(1))
        // Turning back moves at once, not after the overshoot is undone.
        assertTrue(step(-1))
        assertEquals(text.length - 1 to text.length - 1, moves.last())
        // Back to where it began: the selection as it was, not a collapsed cursor.
        assertTrue(step(-2))
        assertEquals(selStart to selEnd, moves.last())
        assertEquals(0, track.steps)
        // Left from the selection's start, then past the left end.
        assertTrue(step(-1))
        assertEquals(selStart - 1 to selStart - 1, moves.last())
        assertTrue(step(-9))
        assertEquals(0 to 0, moves.last())
        assertEquals(-3, track.steps)
        assertFalse(step(-1))
        assertTrue(step(1))
        assertEquals("a".length to "a".length, moves.last())

        for ((s, e) in moves) {
            if (s == selStart && e == selEnd) continue
            assertEquals(s, e)
            assertTrue("$s is inside a character", s in stops)
        }
        // A cleared (or never started) track never moves: the caller falls back to arrow keys.
        track.clear()
        assertFalse(track.move(1))
        assertEquals(0, track.steps)
    }

    @Test fun lettersWithCombiningMarksAreOneStep() {
        val word = "cafe\u0301s"
        val track = CursorTrack()
        track.start(before = word, after = "", selStart = word.length, selEnd = word.length)
        assertEquals(listOf(word.length - 1, word.length - 3, 2, 1, 0), (1..5).map { track.positionAt(-it) })
    }

    @Test fun aReadCutInsideASurrogatePairAndUnknownTextFallBack() {
        // getTextBeforeCursor cut 👍's high surrogate off: the lone low half is skipped, never a stop inside.
        val cut = thumb.substring(1) + "x"
        val track = CursorTrack()
        track.start(before = cut, after = "", selStart = 40, selEnd = 40)
        assertEquals(39, track.positionAt(-1))
        // The next stop is before the skin tone or before the lone half, never between 🏽's halves (38).
        assertTrue(track.positionAt(-2) in listOf(36, 37))
        // No text read, or no cursor position: the caller uses arrow keys.
        track.start(before = null, after = "abc", selStart = 3, selEnd = 3)
        assertFalse(track.known)
        track.start(before = "abc", after = "", selStart = -1, selEnd = -1)
        assertFalse(track.known)
    }

    @Test fun lastLengthCanStopShortOfTheEnd() {
        val s = "hi ${thumb}!"
        assertEquals(thumb.length, Graphemes.lastLength(s, s.length - 1))
        assertEquals(1, Graphemes.lastLength(s, 3))
        assertEquals(0, Graphemes.lastLength(s, 0))
    }

    // endregion
}
