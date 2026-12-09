package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the strip leaves a chip, Undo or the toolbar for the first letter's words ([FirstLetterSwitch]).
 * Gboard's rec_typing, ten runs r07c to r11: 41 to 122 ms from the first key to the chip gone, never in
 * the key's own frame, and an earlier prefix's words while the word goes on ("how | hey" for "h" with
 * "hel" typed, r11 light at 0.737 s).
 */
class StripFirstLetterTest {
    private val held = 1_000L
    private fun at(ms: Long) = held + ms

    private fun decide(ms: Long, answer: String, current: String, over: StripMode = StripMode.CHIP) =
        FirstLetterSwitch.decide(held, at(ms), answer, current, over)

    @Test fun theWordsOwnAnswerBeforeTheFloorWaitsForIt() {
        // In by the next frame (Frog's 0 ms runs): kept until 45 ms after the letter.
        assertEquals(FirstLetterSwitch.Decision.Wait(at(45)), decide(10, "h", "h"))
        assertEquals(FirstLetterSwitch.Decision.Wait(at(45)), decide(0, "h", "h"))
        assertEquals(FirstLetterSwitch.Decision.Wait(at(45)), decide(44, "h", "h"))
    }

    @Test fun theWordsOwnAnswerAfterTheFloorShowsAtOnce() {
        assertEquals(FirstLetterSwitch.Decision.Show(stale = false), decide(60, "h", "h"))
        assertEquals(FirstLetterSwitch.Decision.Show(stale = false), decide(45, "hel", "hel"))
    }

    @Test fun anEarlierPrefixsAnswerShowsWhileTheWordGoesOn() {
        // Gboard r11 light: "h"'s words with "hel" typed.
        assertEquals(FirstLetterSwitch.Decision.Show(stale = true), decide(60, "h", "hel"))
        // Before the floor it waits like the word's own.
        assertEquals(FirstLetterSwitch.Decision.Wait(at(45)), decide(20, "h", "hel"))
        // Over Undo, the toolbar and a password field's number row too.
        for (over in listOf(StripMode.UNDO, StripMode.TOOLBAR, StripMode.NUMBER_ROW, StripMode.EMPTY)) {
            assertEquals(FirstLetterSwitch.Decision.Show(stale = true), decide(60, "he", "hel", over))
        }
    }

    @Test fun anAnswerForAWordAlreadyEndedIsDropped() {
        // "he" then Space: its words are not the next word's.
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "he", "he "))
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(10, "he", "he."))
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "he", "he l"))
    }

    @Test fun anotherWordsAnswerIsDropped() {
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "hx", "hel"))
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "help", "hel"))
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "", "hel"))
    }

    @Test fun anEarlierPrefixNeverReplacesWords() {
        // Over words, only the word's own words replace them: never a stale set.
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "h", "hel", StripMode.SUGGESTIONS))
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "h", "hel", StripMode.AUTOFILL))
        assertEquals(FirstLetterSwitch.Decision.Drop, decide(60, "h", "hel", StripMode.PANEL_HEADER))
    }

    @Test fun theFloorIsShortOfGboardsFastestAndTheCapStays() {
        // Gboard's fastest switch was 41 ms with frames 16.7 ms apart: a 45 ms floor lands on the frame
        // after it, about Gboard's median of 57 ms; the 150 ms cap for words that do not come stays.
        assertEquals(45L, FirstLetterSwitch.MIN_MS)
        assertEquals(150L, StripModeRules.SETTLE_MS)
        assertTrue(FirstLetterSwitch.MIN_MS < StripModeRules.SETTLE_MS)
    }

    @Test fun sameWordPrefixesAreStartsOfTheWordTypedOn() {
        assertTrue(FirstLetterSwitch.sameWordPrefix("h", "hel"))
        assertTrue(FirstLetterSwitch.sameWordPrefix("hel", "hel"))
        assertTrue(FirstLetterSwitch.sameWordPrefix("don", "don't"))
        assertFalse(FirstLetterSwitch.sameWordPrefix("", "hel"))
        assertFalse(FirstLetterSwitch.sameWordPrefix("he", "he "))
        assertFalse(FirstLetterSwitch.sameWordPrefix("hel", "he"))
        assertFalse(FirstLetterSwitch.sameWordPrefix("H", "hel"))
    }

    @Test fun aRunOfLettersSwitchesOnceAndNeverBack() {
        // h at 0, e at 30, l at 70; "h"'s words in at 20 and "he"'s at 80, "hel"'s at 120. The strip waits
        // for the floor, shows "h"'s words stale at 45, and from then on shows words: only the word's own
        // replace them (a stale set never over words).
        val shown = ArrayList<String>()
        var showing = StripMode.CHIP
        var buffered: String? = null
        fun deliver(now: Long, answer: String, current: String) {
            val over = showing
            if (over == StripMode.SUGGESTIONS) {
                if (answer == current) shown += answer
                return
            }
            when (val d = FirstLetterSwitch.decide(held, at(now), answer, current, over)) {
                is FirstLetterSwitch.Decision.Show -> {
                    shown += if (d.stale) "$answer (stale)" else answer
                    showing = StripMode.SUGGESTIONS
                }
                is FirstLetterSwitch.Decision.Wait -> buffered = answer
                FirstLetterSwitch.Decision.Drop -> Unit
            }
        }
        deliver(20, "h", "h")
        assertEquals(StripMode.CHIP, showing)
        // The posted switch at the floor, "e" typed meanwhile.
        deliver(45, buffered!!, "he")
        assertEquals(listOf("h (stale)"), shown)
        deliver(80, "he", "hel")
        deliver(120, "hel", "hel")
        assertEquals(listOf("h (stale)", "hel"), shown)
        assertEquals(StripMode.SUGGESTIONS, showing)
    }
}
