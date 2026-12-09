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

    @Test fun anEarlierPrefixsWordsKeepTheWordAsTypedOnTheLeft() {
        // "h"'s words with "hel" typed: the left slot is "hel" (a tap there commits the word, never "h"),
        // nothing bold, no emoji, and the prefix itself is not offered.
        val slots = FirstLetterSwitch.staleSlots("hel", listOf("h", "how", "He", "hey", "H"))
        assertEquals(listOf("hel", "how", "hey"), slots.words)
        assertEquals(-1, slots.autoIndex)
        assertEquals(null, slots.emoji)
        // A prefix answer that holds the word itself in another case does not offer it twice.
        assertEquals(listOf("hel", "hello", "help"), FirstLetterSwitch.staleSlots("hel", listOf("Hel", "hello", "help")).words)
        // Nothing but the word: it shows alone, in the centre, not bold.
        assertEquals(TextRules.StripSlots(listOf("", "hel", "")), FirstLetterSwitch.staleSlots("hel", listOf("hel")))
    }

    /** An answer for the service's steps: the word as typed when it was asked, and its words. */
    private data class Ans(val typed: String, val words: List<String>)

    /**
     * The service's first-letter steps ([FirstLetterHold]) on a fake clock: the strip over a clip chip,
     * "h", "e", "l" typed, answers in at set times. What the strip shows after each step is recorded.
     */
    private class StripRig {
        val hold = FirstLetterHold<Ans>()
        var showing = StripMode.CHIP
        var typed = ""
        var slots: TextRules.StripSlots? = null
        var postedAt = -1L
        val modes = ArrayList<StripMode>()

        fun key(now: Long, c: Char) {
            typed += c
            hold.noteLetter(now, typed.length, StripModeRules.waitsForWords(typed = true, showing = showing))
        }

        /** rebuildStrip with [answer] arrived (or the buffered one), as the service runs it. */
        fun rebuild(now: Long, answer: Ans?) {
            val candidate = answer ?: hold.buffered
            if (hold.active && candidate != null && StripModeRules.waitsForWords(typed = true, showing = showing)) {
                when (val step = hold.offer(now, candidate, candidate.typed, candidate.typed == typed, typed, showing)) {
                    is FirstLetterHold.Step.Show -> show(step.answer, step.stale)
                    is FirstLetterHold.Step.Wait -> postedAt = step.untilMs
                    FirstLetterHold.Step.Pass -> Unit
                }
            } else if (answer != null && answer.typed == typed) {
                // Over words only the word's own replace them (onWordsAnswer).
                show(answer, stale = false)
            }
            modes += showing
        }

        /** The switch posted at the floor. */
        fun fire(now: Long) {
            if (postedAt in 0..now) {
                postedAt = -1L
                if (hold.active) rebuild(now, hold.buffered)
            }
        }

        private fun show(a: Ans, stale: Boolean) {
            slots = if (stale) FirstLetterSwitch.staleSlots(typed, a.words) else TextRules.arrangeStrip(typed, a.words, autoCorrection = null)
            showing = StripMode.SUGGESTIONS
            hold.end()
        }
    }

    @Test fun theServiceWaitsForTheFloorShowsThePrefixsWordsThenTheWordsOwn() {
        val rig = StripRig()
        rig.key(0, 'h')
        // "h"'s words in at 10 ms: the chip stays, one switch is posted for 45 ms.
        rig.rebuild(10, Ans("h", listOf("how", "hey", "hi")))
        assertEquals(StripMode.CHIP, rig.showing)
        assertEquals(45L, rig.postedAt)
        // "e" at 30 ms: still the chip, still the one switch at 45 ms, "h"'s words in hand.
        rig.key(30, 'e')
        rig.rebuild(30, null)
        assertEquals(StripMode.CHIP, rig.showing)
        assertEquals(45L, rig.postedAt)
        // At 45 ms: "h"'s words, with "he" on the left and nothing bold.
        rig.fire(45)
        assertEquals(StripMode.SUGGESTIONS, rig.showing)
        assertEquals(listOf("he", "how", "hey"), rig.slots!!.words)
        assertEquals(-1, rig.slots!!.autoIndex)
        assertFalse(rig.hold.active)
        // "l" at 70 ms; "he"'s late words are dropped, "hel"'s replace the stale ones.
        rig.key(70, 'l')
        rig.rebuild(80, Ans("he", listOf("hey", "her")))
        assertEquals(listOf("he", "how", "hey"), rig.slots!!.words)
        rig.rebuild(120, Ans("hel", listOf("hello", "help")))
        assertEquals(listOf("hel", "hello", "help"), rig.slots!!.words)
        // Once the words showed, the chip never came back.
        val first = rig.modes.indexOf(StripMode.SUGGESTIONS)
        assertTrue(first > 0)
        assertTrue(rig.modes.drop(first).all { it == StripMode.SUGGESTIONS })
    }

    @Test fun aNewerExactAnswerReplacesTheBufferedOne() {
        val rig = StripRig()
        rig.key(0, 'h')
        rig.rebuild(5, Ans("h", listOf("how")))
        rig.key(20, 'e')
        rig.rebuild(25, Ans("he", listOf("hey", "her")))
        assertEquals(Ans("he", listOf("hey", "her")), rig.hold.buffered)
        rig.fire(45)
        assertEquals(listOf("he", "hey", "her"), rig.slots!!.words)
    }

    @Test fun aClockAnEarlierWordLeftRestartsAtTheNextFirstLetter() {
        // The cap's rebuild found the strip frozen by a space-bar drag and never reached the end of the
        // hold: the next word's first letter must not run on that old clock (a switch in its own frame).
        val hold = FirstLetterHold<Ans>()
        hold.noteLetter(0, 1, replacesShowing = true)
        hold.noteLetter(500, 1, replacesShowing = true)
        assertEquals(500L, hold.since)
        assertEquals(FirstLetterHold.Step.Wait(545), hold.offer(505, Ans("w", emptyList()), "w", true, "w", StripMode.CHIP))
        // Within the cap the first clock stands (a letter deleted and typed again), and a longer word or a
        // strip showing words starts none.
        val again = FirstLetterHold<Ans>()
        again.noteLetter(0, 1, replacesShowing = true)
        again.noteLetter(100, 1, replacesShowing = true)
        assertEquals(0L, again.since)
        val none = FirstLetterHold<Ans>()
        none.noteLetter(0, 2, replacesShowing = true)
        none.noteLetter(0, 1, replacesShowing = false)
        assertFalse(none.active)
        assertEquals(FirstLetterHold.Step.Pass, none.offer(60, Ans("w", emptyList()), "w", true, "w", StripMode.CHIP))
    }

    @Test fun theCapEndsTheWaitSoTheNextWordStartsItsOwnClock() {
        // wordsCap's finally ends the hold (endWordsHold), whatever its rebuild did.
        val hold = FirstLetterHold<Ans>()
        hold.noteLetter(0, 1, replacesShowing = true)
        hold.offer(10, Ans("h", emptyList()), "h", true, "h", StripMode.CHIP)
        hold.end()
        assertFalse(hold.active)
        assertEquals(null, hold.buffered)
        hold.noteLetter(160, 1, replacesShowing = true)
        assertEquals(160L, hold.since)
    }

    @Test fun aPanelChoiceOverTheChipStartsNoClock() {
        // "é" chosen from the "e" panel over a clip chip (rec_accent_cursor): the panel lingers over the
        // key's own frame, and the strip goes to the words in the frame it goes, not 45 ms after the commit.
        val hold = FirstLetterHold<Ans>()
        hold.noteLetter(0, 1, replacesShowing = true, choiceClosing = true)
        assertFalse(hold.active)
        val e = Ans("é", listOf("everything", "even"))
        // At the panel's close, 33 ms on: the words are not held back for the floor.
        assertEquals(FirstLetterHold.Step.Pass, hold.offer(33, e, "é", true, "é", StripMode.CHIP))
        assertEquals(null, hold.buffered)
    }

    @Test fun aTypedFirstLetterStillWaitsTheFloor() {
        // The same letter typed on its key (no panel closing) keeps the 45 ms floor from its commit.
        val hold = FirstLetterHold<Ans>()
        hold.noteLetter(0, 1, replacesShowing = true, choiceClosing = false)
        assertTrue(hold.active)
        val h = Ans("h", listOf("how"))
        assertEquals(FirstLetterHold.Step.Wait(FirstLetterSwitch.MIN_MS), hold.offer(33, h, "h", true, "h", StripMode.CHIP))
        assertEquals(FirstLetterHold.Step.Show(h, stale = false), hold.offer(FirstLetterSwitch.MIN_MS, h, "h", true, "h", StripMode.CHIP))
    }

    @Test fun aClockFromAnEarlierWordDoesNotLeakIntoAPanelChoice() {
        // A clock an earlier word left (inside the cap, and one older than it): a panel choice as the next
        // first letter ends it, so the strip never waits on it once the panel is gone.
        for (choiceAt in longArrayOf(1_100L, 1_700L)) {
            val hold = FirstLetterHold<Ans>()
            hold.noteLetter(1_000, 1, replacesShowing = true)
            hold.offer(1_010, Ans("w", listOf("we")), "w", true, "w", StripMode.CHIP)
            assertTrue(hold.active)
            hold.noteLetter(choiceAt, 1, replacesShowing = true, choiceClosing = true)
            assertFalse(hold.active)
            assertEquals(null, hold.buffered)
            assertEquals(FirstLetterHold.Step.Pass, hold.offer(choiceAt + 33, Ans("é", emptyList()), "é", true, "é", StripMode.CHIP))
        }
        // Also when the strip already shows words: nothing of the old clock is left for a later chip.
        val overWords = FirstLetterHold<Ans>()
        overWords.noteLetter(0, 1, replacesShowing = true)
        overWords.noteLetter(60, 1, replacesShowing = false, choiceClosing = true)
        assertFalse(overWords.active)
        // A choice that is not the word's first letter ("hé") leaves the word's own clock alone.
        val second = FirstLetterHold<Ans>()
        second.noteLetter(0, 1, replacesShowing = true)
        second.noteLetter(40, 2, replacesShowing = true, choiceClosing = true)
        assertEquals(0L, second.since)
        // And the next word typed on its keys starts its own clock again.
        val next = FirstLetterHold<Ans>()
        next.noteLetter(0, 1, replacesShowing = true, choiceClosing = true)
        next.noteLetter(400, 1, replacesShowing = true)
        assertEquals(400L, next.since)
    }

    @Test fun anAnswerWithTheWordsLettersButAnotherContextShowsStale() {
        // Asked before the word's context was read: shown, but as a prefix's (not bold, word on the left).
        val hold = FirstLetterHold<Ans>()
        hold.noteLetter(0, 1, replacesShowing = true)
        val a = Ans("h", listOf("how"))
        assertEquals(FirstLetterHold.Step.Show(a, stale = true), hold.offer(60, a, "h", exact = false, currentTyped = "h", showing = StripMode.CHIP))
        assertEquals(FirstLetterHold.Step.Show(a, stale = false), hold.offer(60, a, "h", exact = true, currentTyped = "h", showing = StripMode.CHIP))
    }
}
