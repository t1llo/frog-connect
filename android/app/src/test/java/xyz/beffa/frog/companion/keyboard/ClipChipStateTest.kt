package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipChipStateTest {
    private val t0 = 1_000_000L

    private val min = 60_000L

    @Test fun phoneCopyIsOfferedFor312Seconds() {
        val s = ClipChipState()
        s.onLocalCopy("hello", historyOn = true, now = t0)
        // Gboard's dark r05 run still offered its copy at capslock (about 311 s after it) and showed its
        // toolbar at symbols (about 314 s).
        assertEquals(312_000L, ClipChipState.CHIP_MS)
        assertEquals(Strip.Chip("hello", Strip.ChipKind.CLIP), s.chip(t0 + 289_000, password = false))
        assertEquals(Strip.Chip("hello", Strip.ChipKind.CLIP), s.chip(t0 + 311_000, password = false))
        assertNull(s.chip(t0 + 313_000, password = false))
        assertNull(s.recent)
    }

    @Test fun macClipLivesAsLongAsAPhoneCopy() {
        val s = ClipChipState()
        s.onMacClip("from mac", at = t0)
        assertEquals(ClipChipState.CHIP_MS, ClipChipState.MAC_CHIP_MS)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 311_000, password = false)?.kind)
        assertNull(s.chip(t0 + 313_000, password = false))
    }

    @Test fun expiryCountdownIsTheRemainingLifetime() {
        val s = ClipChipState()
        s.onLocalCopy("x", historyOn = true, now = t0)
        assertEquals(ClipChipState.CHIP_MS - 10_000L, s.msUntilExpiry(t0 + 10_000))
        assertEquals(50L, s.msUntilExpiry(t0 + ClipChipState.CHIP_MS - 10))
        assertNull(s.msUntilExpiry(t0 + ClipChipState.CHIP_MS))
    }

    @Test fun charactersCursorMovesAndNewFieldsKeepTheOffer() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField()
        assertEquals("Call Anna back", s.chip(t0 + 1_000, password = false)?.text)
        // rec_accent_cursor: an "é" typed (a character, no word committed), then a cursor move.
        s.onInput()
        s.endDeleteRun()
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 110_000, password = false))
        // Masked in a password field, never the text.
        assertEquals(true, s.chip(t0 + 110_000, password = true)?.masked)
    }

    @Test fun aRestartIntoAnotherFieldOffersTheClipAgain() {
        val chat = ClipChipState.FieldKey("com.example.chat", 7, null, 0x4001, "Message")
        val webEmail = ClipChipState.FieldKey("com.android.chrome", 0, null, 0x21, null)
        val webPassword = ClipChipState.FieldKey("com.android.chrome", 0, null, 0xe1, null)
        // The same field restarted (an app's setText, a messenger field cleared after Send): kept hidden.
        assertTrue(ClipChipState.sameField(restarting = true, previous = chat, current = chat.copy()))
        // A WebView moves to its next form input through a restart: that is a new field.
        assertTrue(!ClipChipState.sameField(restarting = true, previous = webEmail, current = webPassword))
        assertTrue(!ClipChipState.sameField(restarting = true, previous = chat, current = chat.copy(fieldId = 8)))
        // Not a restart, or nothing opened before: always a new field.
        assertTrue(!ClipChipState.sameField(restarting = false, previous = chat, current = chat))
        assertTrue(!ClipChipState.sameField(restarting = true, previous = null, current = chat))

        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField()
        s.onWordCommitted()
        assertNull(s.chip(t0 + 10_000, password = false))
        s.onNewField(newField = !ClipChipState.sameField(restarting = true, previous = webEmail, current = webPassword))
        assertEquals(true, s.chip(t0 + 11_000, password = true)?.masked)
    }

    @Test fun aWordCommittedWithItsSpaceHidesTheOfferInItsFieldOnly() {
        // r04's sentence scene: after "i think its fine. " the toolbar shows, not the copy.
        val s = ClipChipState()
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 10_000))
        repeat(4) { s.onInput() } // "fine", the clip waiting behind the suggestions
        assertEquals("Call Anna back", s.chip(t0 + 11_000, password = false)?.text)
        s.onWordCommitted() // Space
        assertNull(s.chip(t0 + 11_001, password = false))
        assertTrue(s.endedInField)
        // Still alive, so nothing pastes it here and reading the same clip again does not re-offer it.
        assertEquals("Call Anna back", s.recent?.text)
        assertNull(s.tap(t0 + 11_002))
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 11_500))
        assertNull(s.chip(t0 + 11_500, password = false))
        // The next field offers it again.
        s.onNewField()
        assertEquals("Call Anna back", s.chip(t0 + 12_000, password = false)?.text)
        // A newer copy is a new offer, also in a field where a word hid the older one.
        s.onWordCommitted()
        s.onLocalCopy("later", historyOn = true, now = t0 + 13_000)
        assertEquals("later", s.chip(t0 + 13_000, password = false)?.text)
    }

    @Test fun aWordCommittedHidesAMacClipAndEndsAPastesUndo() {
        val s = ClipChipState()
        s.onMacClip("Dinner at 8?", at = t0)
        s.onWordCommitted()
        assertNull(s.chip(t0 + 1_000, password = false))
        s.onMacClip("Dinner at 8?", at = t0 + 2_000)
        s.tap(t0 + 3_000)
        assertEquals(Strip.ChipKind.UNDO, s.chip(t0 + 3_000, password = false)?.kind)
        s.onWordCommitted()
        assertNull(s.chip(t0 + 3_001, password = false))
    }

    @Test fun aPasteAfterAGlidedWordKeepsItsUndo() {
        // onChip: the tap, the glided word before it finished without a separator (not a word
        // committed, so nothing ends), the paste, its Undo.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna", historyOn = true, now = t0)
        assertTrue(s.tap(t0 + 1_000) is ClipChipState.Tap.Paste)
        assertEquals(Strip.Chip("Call Anna", Strip.ChipKind.UNDO), s.chip(t0 + 1_001, password = false))
        assertEquals(ClipChipState.Tap.Undo("Call Anna"), s.tap(t0 + 2_000))
    }

    @Test fun aSeparatorCommitsAWordOnlyRightAfterOne() {
        assertTrue(ClipChipState.separatorCommitsWord("abc"))
        assertTrue(ClipChipState.separatorCommitsWord("I think it's fine"))
        assertTrue(ClipChipState.separatorCommitsWord("é"))
        assertTrue(ClipChipState.separatorCommitsWord("it'"))
        assertTrue(!ClipChipState.separatorCommitsWord("abc "))
        assertTrue(!ClipChipState.separatorCommitsWord("fine."))
        assertTrue(!ClipChipState.separatorCommitsWord(""))
        assertTrue(!ClipChipState.separatorCommitsWord(null))
    }

    @Test fun aWordTypedInAFieldThatDoesNotComposeEndsTheOfferAtItsSeparator() {
        // A password field: "abc" goes in key by key (input), the Space after it commits the word.
        val s = ClipChipState()
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 10_000))
        val before = "abc"
        repeat(before.length) { s.onInput() }
        assertEquals(true, s.chip(t0 + 11_000, password = true)?.masked)
        if (ClipChipState.separatorCommitsWord(before)) s.onWordCommitted()
        assertNull(s.chip(t0 + 11_001, password = true))
        // A second Space (after a space) has no word to commit; a new field offers the copy again.
        assertTrue(!ClipChipState.separatorCommitsWord("$before "))
        s.onNewField()
        assertEquals(true, s.chip(t0 + 12_000, password = true)?.masked)
    }

    @Test fun aPasteEndsTheOfferAfterItsUndo() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        assertEquals(ClipChipState.Tap.Paste("Call Anna back"), s.tap(t0 + 1_000))
        assertEquals(Strip.ChipKind.UNDO, s.chip(t0 + 1_000 + 7_999, password = false)?.kind)
        // The Undo lasts 8 s, and the clip is not offered again after it.
        assertNull(s.chip(t0 + 1_000 + 8_000, password = false))
        assertNull(s.recent)
    }

    @Test fun typingOrANewFieldEndsAPastesUndo() {
        val s = ClipChipState()
        s.onLocalCopy("x", historyOn = true, now = t0)
        s.tap(t0)
        s.onInput()
        assertNull(s.chip(t0 + 1, password = false))
        s.onLocalCopy("y", historyOn = true, now = t0 + 2)
        s.tap(t0 + 2)
        s.onNewField()
        assertNull(s.chip(t0 + 3, password = false))
    }

    @Test fun linksGetTheLinkGlyph() {
        assertEquals(Strip.ChipKind.LINK, ClipChipState.kindOf(ClipChipState.Recent("  https://frog.example", t0)))
        assertEquals(Strip.ChipKind.LINK, ClipChipState.kindOf(ClipChipState.Recent("www.example.org", t0)))
        assertEquals(Strip.ChipKind.CLIP, ClipChipState.kindOf(ClipChipState.Recent("see https://x", t0)))
    }

    @Test fun passwordFieldsMaskTheClipButNotUndo() {
        val s = ClipChipState()
        s.onLocalCopy("s3cret", historyOn = true, now = t0)
        assertEquals(true, s.chip(t0, password = true)?.masked)
        assertEquals(false, s.chip(t0, password = false)?.masked)
        s.tap(t0)
        assertEquals(Strip.Chip("s3cret", Strip.ChipKind.UNDO, masked = false), s.chip(t0, password = true))
    }

    @Test fun pasteTurnsIntoAnEightSecondUndoChipThenUndoClears() {
        val s = ClipChipState()
        s.onMacClip("hi", at = t0)
        assertEquals(ClipChipState.Tap.Paste("hi"), s.tap(t0 + 1_000))
        assertEquals(Strip.ChipKind.UNDO, s.chip(t0 + 8_999, password = false)?.kind)
        assertEquals(ClipChipState.Tap.Undo("hi"), s.tap(t0 + 8_999))
        assertNull(s.recent)
        assertNull(s.tap(t0 + 9_000))
    }

    @Test fun undoChipExpiresAfterEightSeconds() {
        val s = ClipChipState()
        s.onLocalCopy("x", historyOn = true, now = t0)
        s.tap(t0 + 30_000)
        assertNull(s.chip(t0 + 38_000, password = false))
        assertNull(s.tap(t0 + 38_000))
    }

    @Test fun undoOnlyRemovesThePasteWhileItSitsBeforeTheCursor() {
        assertEquals(5, ClipChipState.undoLength("hello", "hello"))
        assertEquals(0, ClipChipState.undoLength("hello", "hellO"))
        assertEquals(0, ClipChipState.undoLength("hello", "llo"))
        assertEquals(0, ClipChipState.undoLength("hello", null))
    }

    @Test fun localCopyWithHistoryOffKeepsAMacClipAndUndo() {
        val s = ClipChipState()
        s.onMacClip("mac", at = t0)
        s.onLocalCopy("phone", historyOn = false, now = t0 + 1)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 1, password = false)?.kind)
        s.onLocalCopy(null, historyOn = true, now = t0 + 2)
        s.onLocalCopy("  ", historyOn = true, now = t0 + 3)
        assertEquals("mac", s.recent?.text)

        s.tap(t0 + 4)
        s.onLocalCopy("phone", historyOn = false, now = t0 + 5)
        assertEquals(true, s.recent?.undo)
    }

    @Test fun anyNewLocalCopyReplacesTheOlderPhoneClip() {
        val s = ClipChipState()
        s.onLocalCopy("old", historyOn = true, now = t0)
        s.onLocalCopy("new", historyOn = true, now = t0 + 1)
        assertEquals("new", s.recent?.text)
        // A cleared clipboard or a copy made with history off no longer offers the stale phone clip.
        s.onLocalCopy("", historyOn = true, now = t0 + 2)
        assertNull(s.recent)
        s.onLocalCopy("a", historyOn = true, now = t0 + 3)
        s.onLocalCopy("b", historyOn = false, now = t0 + 4)
        assertNull(s.recent)
        // A new phone copy replaces a Mac clip, as the newest clip from either side wins.
        s.onMacClip("mac", at = t0 + 5)
        s.onLocalCopy("c", historyOn = true, now = t0 + 6)
        assertEquals("c", s.recent?.text)
    }

    @Test fun deletingTheClipEndsTheOffer() {
        val s = ClipChipState()
        s.onLocalCopy("x", historyOn = true, now = t0)
        s.onDeleted(null)
        s.onDeleted("y")
        assertEquals("x", s.recent?.text)
        s.onDeleted("x")
        assertNull(s.recent)
        s.onMacClip("m", at = t0)
        s.onDeleted("m")
        assertNull(s.chip(t0, password = false))
    }

    @Test fun previewIsCapped() {
        val s = ClipChipState()
        s.onLocalCopy("a".repeat(500), historyOn = true, now = t0)
        assertEquals(ClipChipState.PREVIEW_CHARS, s.chip(t0, password = false)?.text?.length)
    }

    @Test fun maskedClipIsOneDotPerCharacterAndNeverTheText() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val chip = s.chip(t0, password = true)!!
        // Gboard draws 14 dots for "Call Anna back".
        assertEquals("•".repeat(14), chip.text)
        assertEquals(Strip.ChipKind.CLIP, chip.kind)
        s.onLocalCopy("x".repeat(300), historyOn = true, now = t0)
        assertEquals(ClipChipState.MAX_MASK, s.chip(t0, password = true)!!.text.length)
    }

    @Test fun tapPastesThenUndoTakesItBack() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna", historyOn = true, now = t0)
        assertEquals(ClipChipState.Tap.Paste("Call Anna"), s.tap(t0 + 10))
        assertEquals(Strip.ChipKind.UNDO, s.chip(t0 + 20, password = false)?.kind)
        assertEquals(ClipChipState.Tap.Undo("Call Anna"), s.tap(t0 + 30))
        assertNull(s.chip(t0 + 40, password = false))
    }

    // Undo after deleting ------------------------------------------------------------------------------

    private val settle = DeleteUndo.SETTLE_MS
    private val shows = DeleteUndo.SHOW_MS

    /** Taps Delete once per character of [word], the last tap clearing it. Returns when the last finger lifted. */
    private fun ClipChipState.tapWordAway(word: String, start: Long, gap: Long = 160L): Long {
        var at = start
        for (i in word.length - 1 downTo 0) {
            deleteUndo.record(word.substring(i, i + 1), at, held = false, wordGone = i == 0)
            deleteUndo.released(at + 60)
            at += gap
        }
        return at - gap + 60
    }

    /**
     * Holds Delete over [word]: the touch-down takes the last letter, the repeats the rest, the last one
     * reaching the word's start. Returns when the finger lifted.
     */
    private fun ClipChipState.holdWordAway(word: String, start: Long, gap: Long = 50L): Long {
        var at = start
        for (i in word.length - 1 downTo 0) {
            deleteUndo.record(word.substring(i, i + 1), at, held = i != word.length - 1, wordGone = i == 0)
            at += gap
        }
        val up = at - gap + 30
        deleteUndo.released(up)
        return up
    }

    @Test fun fourTapsOfferNoUndo() {
        // rec_typing: "helo" taken by four single taps; Gboard shows "h | house | hospital", then the next
        // words, never Undo.
        val s = ClipChipState()
        val up = s.tapWordAway("helo", t0)
        assertNull(s.chip(up + settle, password = false))
        assertNull(s.chip(up + 10 * settle, password = false))
        assertNull(s.msUntilChange(up))
        assertNull(s.tap(up + settle))
    }

    @Test fun fourTapsLeaveTheClipOnOffer() {
        val s = ClipChipState()
        s.onMacClip("Dinner at 8?", at = t0)
        val up = s.tapWordAway("helo", t0 + 1_000)
        assertEquals(Strip.Chip("Dinner at 8?", Strip.ChipKind.MAC), s.chip(up + settle, password = false))
        s.onInput()
        assertEquals(Strip.ChipKind.MAC, s.chip(up + 2 * settle, password = false)?.kind)
    }

    @Test fun aHeldDeleteOffersNoUndo() {
        // rec_delete_hold: Delete held 4 s took 71 characters over several words; Gboard offered no Undo.
        val s = ClipChipState()
        val up = s.holdWordAway("helo", t0)
        assertNull(s.chip(up + settle, password = false))
        assertNull(s.msUntilChange(up))
        assertNull(s.tap(up + settle))
        // Nor when the repeats switched to whole words at once.
        val w = ClipChipState()
        w.deleteUndo.record("o", t0)
        w.deleteUndo.record("world", t0 + 50, held = true, wordGone = true)
        w.deleteUndo.record("hello ", t0 + 100, held = true, wordGone = true)
        assertTrue(!w.deleteUndo.released(t0 + 120))
        assertNull(w.chip(t0 + 120 + settle, password = false))
    }

    @Test fun theLastPressOfARunTellsAHoldFromATap() {
        val u = DeleteUndo()
        // A tap.
        u.record("n", t0)
        u.released(t0 + 60)
        assertFalse(u.heldPress)
        // Held: its repeats make it a held press, also read after the lift.
        u.record("w", t0 + 400)
        u.record("o", t0 + 900, held = true)
        assertTrue(u.heldPress)
        u.released(t0 + 1000)
        assertTrue(u.heldPress)
        // A tap after it, in the same run, is a tap again.
        u.record("r", t0 + 1400)
        assertFalse(u.heldPress)
        u.released(t0 + 1460)
        // So is a press after the run ended.
        u.record("b", t0 + 1800, held = true)
        u.end()
        assertFalse(u.heldPress)
        u.record("q", t0 + 2200)
        assertFalse(u.heldPress)
    }

    @Test fun aHeldRunAcrossWordsOffersNoUndo() {
        // "hi there|" held: e, r, e, h, t (reaching the word's start), the space, then "hi".
        val s = ClipChipState()
        val before = "hi there"
        var at = t0
        for (n in before.indices) {
            val text = before.substring(0, before.length - n)
            s.deleteUndo.record(
                text.substring(text.length - 1), at, held = n > 0,
                wordGone = DeleteUndo.reachesWordStart(text, 1, atFieldStart = n == before.length - 1),
            )
            at += 50
        }
        assertTrue(!s.deleteUndo.released(at))
        assertNull(s.chip(at + settle, password = false))
        assertNull(s.chip(at + 10 * settle, password = false))
        assertNull(s.msUntilChange(at))
        // The clip on offer shows the whole time instead.
        val c = ClipChipState()
        c.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = c.holdWordAway("there", t0 + 1_000)
        assertEquals(Strip.ChipKind.CLIP, c.chip(up + settle, password = false)?.kind)
    }

    @Test fun aSwipeOffersUndoOnceTheDeletingPaused() {
        val s = ClipChipState()
        s.deleteUndo.record("o", t0, cursorBefore = 4)
        s.deleteUndo.unrecordLast("o")
        s.deleteUndo.swiped("helo", t0 + 200, cursorBefore = 4)
        // Gboard shows the toolbar first and the Undo chip once the deleting paused.
        assertNull(s.chip(t0 + 200 + settle - 1, password = false))
        assertEquals(1L, s.msUntilChange(t0 + 200 + settle - 1))
        assertEquals(Strip.Chip("helo", Strip.ChipKind.UNDO), s.chip(t0 + 200 + settle, password = false))
        assertEquals(ClipChipState.Tap.Restore("helo"), s.tap(t0 + 200 + settle))
        assertNull(s.chip(t0 + 200 + settle + 1, password = false))
        assertNull(s.tap(t0 + 200 + settle + 2))
    }

    @Test fun oneDeleteOffersNothing() {
        val s = ClipChipState()
        s.deleteUndo.record("o", t0, held = true)
        s.deleteUndo.released(t0)
        assertNull(s.chip(t0 + 10 * settle, password = false))
        assertNull(s.msUntilChange(t0))
        // A one-letter word gone entirely is still a single character.
        val t = ClipChipState()
        t.deleteUndo.record("a", t0, held = true, wordGone = true)
        t.deleteUndo.released(t0)
        assertNull(t.chip(t0 + 10 * settle, password = false))
    }

    @Test fun swipingOverTwoWordsOffersBoth() {
        val s = ClipChipState()
        // The press that started the swipe deleted "!" first; the swipe then took two words before it.
        s.deleteUndo.record("!", t0)
        s.deleteUndo.swiped("hello world", t0 + 200)
        assertEquals(Strip.Chip("hello world!", Strip.ChipKind.UNDO), s.chip(t0 + 200 + settle, password = false))
        assertEquals(ClipChipState.Tap.Restore("hello world!"), s.tap(t0 + 200 + settle))
    }

    @Test fun aSwipeOffersUndoEvenForOneWord() {
        val s = ClipChipState()
        s.deleteUndo.swiped("hi", t0)
        assertEquals("hi", s.chip(t0 + settle, password = false)?.text)
    }

    @Test fun aPressPutBackByTheSwipeIsForgotten() {
        val s = ClipChipState()
        s.deleteUndo.swiped("lo", t0)
        s.deleteUndo.record("e", t0 + 10)
        s.deleteUndo.unrecordLast("e")
        // A second swipe called off: its press ends as a lift, with nothing more taken.
        assertTrue(s.deleteUndo.released(t0 + 20))
        assertEquals("lo", s.chip(t0 + 20 + settle, password = false)?.text)
        // Only the latest delete can be taken back, and only with its own text.
        val t = ClipChipState()
        t.deleteUndo.record("o", t0)
        t.deleteUndo.record("l", t0 + 10)
        t.deleteUndo.unrecordLast("x")
        t.deleteUndo.unrecordLast("l")
        t.deleteUndo.swiped("hel", t0 + 20)
        assertEquals("helo", t.chip(t0 + 20 + settle, password = false)?.text)
    }

    @Test fun typingEndsTheRun() {
        val s = ClipChipState()
        s.deleteUndo.swiped("helo", t0)
        s.onInput()
        assertNull(s.chip(t0 + settle, password = false))
        val t = ClipChipState()
        t.deleteUndo.swiped("helo", t0)
        t.endDeleteRun()
        assertNull(t.chip(t0 + settle, password = false))
        assertTrue(!t.deleteUndo.active)
    }

    /** A swipe across Delete takes [word] at [at]; the Undo is due [settle] later. */
    private fun ClipChipState.swipeWordAway(word: String, at: Long): Long {
        deleteUndo.swiped(word, at)
        return at
    }

    @Test fun anUnusedUndoHidesTheOfferThenGivesItBack() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = s.swipeWordAway("helo", t0 + 1_000)
        // Before the Undo shows, the clip is still on offer; while it shows, the Undo takes the slot.
        assertEquals(Strip.ChipKind.CLIP, s.chip(up + settle - 1, password = false)?.kind)
        assertEquals(Strip.ChipKind.UNDO, s.chip(up + settle, password = false)?.kind)
        assertEquals(Strip.ChipKind.UNDO, s.chip(up + settle + shows - 1, password = false)?.kind)
        assertEquals(1L, s.msUntilChange(up + settle + shows - 1))
        // Unused, the Undo goes after its time and the copy is offered again: it was never consumed.
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(up + settle + shows, password = false))
        assertTrue(!s.deleteUndo.active)
        s.onNewField()
        assertEquals("Call Anna back", s.chip(up + settle + shows + 1, password = false)?.text)
    }

    @Test fun anUndoEndedByTypingGivesTheOfferBack() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = s.swipeWordAway("helo", t0 + 1_000)
        assertEquals(Strip.ChipKind.UNDO, s.chip(up + settle, password = false)?.kind)
        s.onInput()
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(up + settle + 1, password = false))
    }

    @Test fun usingTheUndoConsumesTheOffer() {
        val s = ClipChipState()
        s.onLocalCopy("link", historyOn = true, now = t0)
        val up = s.swipeWordAway("helo", t0 + 1_000)
        assertEquals(ClipChipState.Tap.Restore("helo"), s.tap(up + settle))
        // Gboard: once its Undo was used, the clip is not offered again (also not in a new field).
        assertNull(s.chip(up + settle + 1, password = false))
        s.onNewField()
        assertNull(s.chip(up + settle + 2, password = false))
    }

    @Test fun aNewRunStartsAfterTheOldOneEnded() {
        val s = ClipChipState()
        s.swipeWordAway("one", t0)
        s.endDeleteRun()
        val up = s.swipeWordAway("two", t0 + 5_000)
        assertEquals("two", s.chip(up + settle, password = false)?.text)
    }

    // The cursor where the deletes left it ---------------------------------------------------------------

    /**
     * "I said helo|" (cursor 11): the press takes "o", then turns into a swipe that puts it back and takes
     * "helo", leaving the cursor at 7. Returns when the swipe ended.
     */
    private fun ClipChipState.deleteHeloAt11(start: Long): Long {
        deleteUndo.record("o", start, cursorBefore = 11)
        deleteUndo.unrecordLast("o")
        val end = start + 240L
        deleteUndo.swiped("helo", end, cursorBefore = 11)
        return end
    }

    @Test fun theRunKnowsWhereItLeftTheCursor() {
        val s = ClipChipState()
        val last = s.deleteHeloAt11(t0)
        assertEquals(7, s.deleteUndo.cursor)
        assertEquals(Strip.Chip("helo", Strip.ChipKind.UNDO), s.chip(last + settle, password = false, selStart = 7, selEnd = 7))
        assertEquals(ClipChipState.Tap.Restore("helo"), s.tap(last + settle, selStart = 7, selEnd = 7))
    }

    @Test fun laterReadingsOfTheCursorDoNotShiftTheRun() {
        val s = ClipChipState()
        // A stale cursor (the echo of an earlier delete) on a later delete is ignored: the run counts.
        s.deleteUndo.record("o", t0, cursorBefore = 11)
        s.deleteUndo.record("l", t0 + 50, held = true, cursorBefore = 11)
        assertEquals(9, s.deleteUndo.cursor)
    }

    @Test fun aCursorMovedAwayAfterTheRunDropsTheUndo() {
        val s = ClipChipState()
        val last = s.deleteHeloAt11(t0)
        assertTrue(!s.deleteUndo.onSelection(7, 7, last + settle))
        // A tap earlier in the text, after the deleting settled: the Undo goes and nothing is put back.
        assertTrue(s.deleteUndo.onSelection(2, 2, last + settle + 1_000))
        assertTrue(!s.deleteUndo.active)
        assertNull(s.chip(last + settle + 1_001, password = false, selStart = 2, selEnd = 2))
        assertNull(s.tap(last + settle + 1_002, selStart = 2, selEnd = 2))
    }

    @Test fun theAppClearingTheFieldDropsTheUndo() {
        val s = ClipChipState()
        val last = s.deleteHeloAt11(t0)
        assertTrue(s.deleteUndo.onSelection(0, 0, last + settle + 300))
        assertNull(s.chip(last + settle + 301, password = false, selStart = 0, selEnd = 0))
    }

    @Test fun lateEchoesOfTheDeletesKeepTheRun() {
        val s = ClipChipState()
        val last = s.deleteHeloAt11(t0)
        // The editor reports the cursor of an earlier delete late, right after the swipe.
        assertTrue(!s.deleteUndo.onSelection(9, 9, last + 20))
        assertTrue(s.deleteUndo.active)
        assertEquals("helo", s.chip(last + settle, password = false, selStart = 7, selEnd = 7)?.text)
    }

    @Test fun aCursorMovedWhileDeletingIsCaughtWhenTheChipWouldShow() {
        val s = ClipChipState()
        val last = s.deleteHeloAt11(t0)
        // Moved within the settle time (not acted on then); the chip's own check drops the Undo.
        assertTrue(!s.deleteUndo.onSelection(3, 3, last + 100))
        assertNull(s.chip(last + settle, password = false, selStart = 3, selEnd = 3))
        assertTrue(!s.deleteUndo.active)
    }

    @Test fun aTapOverASelectionPutsNothingBack() {
        val s = ClipChipState()
        val last = s.deleteHeloAt11(t0)
        assertNull(s.tap(last + settle, selStart = 2, selEnd = 7))
        assertTrue(!s.deleteUndo.active)
        assertNull(s.chip(last + settle + 1, password = false, selStart = 7, selEnd = 7))
    }

    @Test fun aMovedCursorBringsBackTheClipNotTheUndo() {
        val s = ClipChipState()
        s.onLocalCopy("link", historyOn = true, now = t0)
        val last = s.deleteHeloAt11(t0 + 1_000)
        assertEquals(Strip.Chip("link", Strip.ChipKind.CLIP), s.chip(last + settle, password = false, selStart = 4, selEnd = 4))
    }

    @Test fun aSwipeCountsFromTheCursorThePressPutBack() {
        val s = ClipChipState()
        // "hello world!|" (cursor 12): the press took "!", the swipe kept it and took "world!" instead.
        s.deleteUndo.record("!", t0, cursorBefore = 12)
        assertEquals(11, s.deleteUndo.cursor)
        s.deleteUndo.unrecordLast("!")
        assertEquals(12, s.deleteUndo.cursor)
        s.deleteUndo.swiped("world!", t0 + 300, cursorBefore = 12)
        assertEquals(6, s.deleteUndo.cursor)
        assertEquals(ClipChipState.Tap.Restore("world!"), s.tap(t0 + 300 + settle, selStart = 6, selEnd = 6))
    }

    @Test fun aPasteEndsTheRun() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna", historyOn = true, now = t0)
        s.deleteUndo.record("o", t0 + 10, cursorBefore = 5)
        assertEquals(ClipChipState.Tap.Paste("Call Anna"), s.tap(t0 + 20, selStart = 4, selEnd = 4))
        assertTrue(!s.deleteUndo.active)
    }

    @Test fun wordStarts() {
        // "there" deleted from "hi there": a space precedes it.
        assertTrue(DeleteUndo.reachesWordStart("hi there", 5, atFieldStart = false))
        assertTrue(!DeleteUndo.reachesWordStart("hi there", 4, atFieldStart = false))
        // At the start of what is known, the field start decides.
        assertTrue(DeleteUndo.reachesWordStart("hi", 2, atFieldStart = true))
        assertTrue(!DeleteUndo.reachesWordStart("hi", 2, atFieldStart = false))
        // A deleted space is no word.
        assertTrue(!DeleteUndo.reachesWordStart("hi ", 1, atFieldStart = false))
    }

    // A clip already on the clipboard when the keyboard opens ---------------------------------------------

    /** The wall clock and the elapsed clock of a phone that booted an hour before [t0]. */
    private val wallAtT0 = 1_765_000_000_000L
    private fun wall(at: Long) = wallAtT0 + (at - t0)

    /** A copy made at [copiedAt] (elapsed clock) while another keyboard was in use, read when a field opens at [now]. */
    private fun ClipChipState.openFieldWith(
        text: String,
        copiedAt: Long,
        now: Long,
        sensitive: Boolean = false,
        historyOn: Boolean = true,
    ): Boolean {
        val stamp = wall(copiedAt)
        return onSystemClip(text, stamp, ClipChipState.ageOf(stamp, wall(now), now), sensitive, historyOn, now)
    }

    @Test fun aCopyMadeEightySecondsBeforeOpeningIsOffered() {
        // Gboard's dark run: "Call Anna back" copied about 80 s before, under another keyboard.
        val s = ClipChipState()
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 80_000))
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 80_000, password = false))
        // Offered from when it was copied: it goes 312 s after the copy, not after the opening.
        assertEquals(ClipChipState.CHIP_MS - 80_000, s.msUntilExpiry(t0 + 80_000))
        assertEquals("Call Anna back", s.chip(t0 + 311_000, password = false)?.text)
        assertNull(s.chip(t0 + 313_000, password = false))
    }

    @Test fun aCopyMadeSixMinutesBeforeIsNotOffered() {
        val s = ClipChipState()
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 6 * min))
        assertNull(s.chip(t0 + 6 * min, password = false))
        // The next field does not read that clip again.
        assertTrue(s.knows(wall(t0)))
        assertTrue(!s.knows(wall(t0 + 1)))
        // Nor with clipboard history off, nor blank text.
        assertTrue(!s.openFieldWith("x", copiedAt = t0, now = t0 + 1_000, historyOn = false))
        assertTrue(!s.openFieldWith("  ", copiedAt = t0, now = t0 + 1_000))
    }

    @Test fun aYoungTextClipWithoutTextIsReadOnceAndNotOffered() {
        // A text/* clip whose item is only a URI or an intent: nothing to offer, and not read again.
        val s = ClipChipState()
        val stamp = wall(t0)
        assertTrue(!s.onSystemClip(null, stamp, ClipChipState.ageOf(stamp, wall(t0 + 1_000), t0 + 1_000), sensitive = false, historyOn = true, now = t0 + 1_000))
        assertNull(s.chip(t0 + 1_000, password = false))
        assertTrue(s.knows(stamp))
    }

    @Test fun aPastedCopyIsNotOfferedAgain() {
        val s = ClipChipState()
        s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 80_000)
        assertEquals(ClipChipState.Tap.Paste("Call Anna back"), s.tap(t0 + 81_000))
        s.onNewField()
        // The next field reads the same clip from the clipboard: its offer is over.
        assertTrue(s.knows(wall(t0)))
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 90_000))
        assertNull(s.chip(t0 + 90_000, password = false))
        // A new copy of the same text is a new offer.
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0 + 100_000, now = t0 + 120_000))
    }

    @Test fun aCopySeenLiveAndPastedIsNotOfferedAgainEvenWithoutItsStamp() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.tap(t0 + 1_000)
        s.onNewField()
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 30_000))
        // With the stamp known, a later copy of the same text is still offered.
        val t = ClipChipState()
        t.onLocalCopy("Call Anna back", historyOn = true, now = t0, copiedAt = wall(t0))
        t.tap(t0 + 1_000)
        t.onNewField()
        assertTrue(!t.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 30_000))
        assertTrue(t.openFieldWith("Call Anna back", copiedAt = t0 + 40_000, now = t0 + 50_000))
    }

    @Test fun aSystemClipIsMaskedInAPasswordFieldAndWhenSensitive() {
        val s = ClipChipState()
        s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 80_000)
        // Gboard's rest_password: one dot per character.
        assertEquals(Strip.Chip("•".repeat(14), Strip.ChipKind.CLIP, masked = true), s.chip(t0 + 80_000, password = true))
        val p = ClipChipState()
        p.openFieldWith("hunter22", copiedAt = t0, now = t0 + 5_000, sensitive = true)
        assertEquals(true, p.chip(t0 + 5_000, password = false)?.masked)
        assertEquals("•".repeat(8), p.chip(t0 + 5_000, password = false)?.text)
        // Pasted, the text goes in; the Undo chip shows no text either way.
        assertEquals(ClipChipState.Tap.Paste("hunter22"), p.tap(t0 + 6_000))
    }

    @Test fun aSystemClipNeverDuplicatesAnOfferFrogHolds() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 10, copiedAt = wall(t0))
        assertTrue(s.knows(wall(t0)))
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 60_000))
        // Kept as it was, from when Frog saw it.
        assertEquals(t0 + 10, s.recent?.at)
        // A live copy whose stamp could not be read is still the same copy.
        val t = ClipChipState()
        t.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 10)
        assertTrue(!t.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 60_000))
        assertEquals(t0 + 10, t.recent?.at)
    }

    @Test fun aNewerOfferStaysOverAnOlderSystemClip() {
        val s = ClipChipState()
        s.onMacClip("from mac", at = t0 + 30_000)
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 60_000))
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 60_000, password = false)?.kind)
        // A copy made after the Mac clip arrived wins, as the newest clip from either side does.
        assertTrue(s.openFieldWith("later", copiedAt = t0 + 40_000, now = t0 + 60_000))
        assertEquals("later", s.chip(t0 + 60_000, password = false)?.text)
        // And a paste's Undo is never replaced.
        s.tap(t0 + 61_000)
        assertTrue(!s.openFieldWith("newest", copiedAt = t0 + 61_500, now = t0 + 62_000))
        assertEquals(Strip.ChipKind.UNDO, s.chip(t0 + 62_000, password = false)?.kind)
    }

    @Test fun anOfferPushedOutByAMacClipIsNotOfferedAgain() {
        val s = ClipChipState()
        s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 10_000)
        s.onMacClip("from mac", at = t0 + 20_000)
        s.tap(t0 + 21_000)
        s.onNewField()
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 30_000))
    }

    @Test fun clipAges() {
        val wallNow = 1_765_000_000_000L
        // Android's stamp is the wall clock.
        assertEquals(80_000L, ClipChipState.ageOf(wallNow - 80_000, wallNow, elapsedNow = 3_600_000))
        // A stamp on the elapsed clock (an hour after boot) is read on that clock.
        assertEquals(80_000L, ClipChipState.ageOf(3_520_000, wallNow, elapsedNow = 3_600_000))
        // A few ms ahead (clocks read apart) is "just now"; far ahead, or no stamp, is unknown.
        assertEquals(0L, ClipChipState.ageOf(wallNow + 5, wallNow, elapsedNow = 3_600_000))
        assertNull(ClipChipState.ageOf(wallNow + 60_000, wallNow, elapsedNow = 3_600_000))
        assertNull(ClipChipState.ageOf(0L, wallNow, elapsedNow = 3_600_000))
    }

    // Gboard's clip-offer lifetime, scene by scene (r05 captures; the copy at t0) ---------------------------

    @Test fun wordsCommittedInOneFieldDoNotEndTheOfferInTheNext() {
        // Light r05: glide_hello_world and rec_typing commit words; rec_accent_cursor (about 66 s after the
        // copy) and rec_delete_hold (about 80 s) open new fields and show the copy again.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField() // field A
        repeat(5) { s.onInput() } // "hello"
        s.onWordCommitted() // its Space
        assertNull(s.chip(t0 + 30_000, password = false))
        // The app restarts the same field: still hidden there.
        s.onNewField(newField = false)
        assertNull(s.chip(t0 + 31_000, password = false))
        s.onNewField() // field B
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 66_000, password = false))
        s.onNewField() // field C
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 80_000, password = false))
    }

    @Test fun aNewFieldOffersTheCopyAt311SecondsAndNotAt313() {
        val live = ClipChipState()
        live.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        live.onNewField()
        assertEquals("Call Anna back", live.chip(t0 + 311_000, password = false)?.text)
        live.onNewField()
        assertNull(live.chip(t0 + 313_000, password = false))
        // The same for a copy made under another keyboard, read when the field opens.
        assertTrue(ClipChipState().openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 311_000))
        assertTrue(!ClipChipState().openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 313_000))
    }

    @Test fun aPastedReplacedOrDeletedClipIsNotOfferedInANewField() {
        val pasted = ClipChipState()
        assertTrue(pasted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 1_000))
        assertTrue(pasted.tap(t0 + 2_000) is ClipChipState.Tap.Paste)
        pasted.onNewField()
        assertTrue(!pasted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 20_000))
        assertNull(pasted.chip(t0 + 20_000, password = false))

        val replaced = ClipChipState()
        replaced.onLocalCopy("Meeting at 5pm", historyOn = true, now = t0, copiedAt = wall(t0))
        replaced.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 1_000, copiedAt = wall(t0 + 1_000))
        replaced.onNewField()
        assertTrue(!replaced.openFieldWith("Meeting at 5pm", copiedAt = t0, now = t0 + 20_000))
        assertEquals("Call Anna back", replaced.chip(t0 + 20_000, password = false)?.text)

        val deleted = ClipChipState()
        deleted.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        deleted.onDeleted("Call Anna back")
        deleted.onNewField()
        assertNull(deleted.chip(t0 + 20_000, password = false))
        assertTrue(!deleted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 20_000))
    }

    @Test fun aCopyMadeBeforeTheProcessStartedIsNotOffered() {
        // r05's lang run came after a force-stop: the copy was 106 s old, the keyboard process 6 s.
        val s = ClipChipState()
        s.processStart = t0 + 100_000
        assertTrue(!s.mayOffer(106_000, now = t0 + 106_000))
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 106_000))
        assertNull(s.chip(t0 + 106_000, password = false))
        // Read once: the next field does not read it again.
        assertTrue(s.knows(wall(t0)))
        // A copy made after the start is offered.
        assertTrue(s.mayOffer(5_000, now = t0 + 106_000))
        assertTrue(s.openFieldWith("Dinner at 8?", copiedAt = t0 + 101_000, now = t0 + 106_000))
        assertEquals("Dinner at 8?", s.chip(t0 + 106_000, password = false)?.text)
        // Live copies are always after the start.
        s.onLocalCopy("later", historyOn = true, now = t0 + 107_000)
        assertEquals("later", s.chip(t0 + 107_000, password = false)?.text)
    }

    @Test fun aDemoMacClipEndsWithTheDemoAndFollowsTheFieldRules() {
        val s = ClipChipState()
        s.onMacClip("Dinner at 8?", at = t0, demo = true)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 1_000, password = false)?.kind)
        // A word committed hides it in this field only.
        s.onWordCommitted()
        assertNull(s.chip(t0 + 2_000, password = false))
        s.onNewField()
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 3_000, password = false)?.kind)
        // 312 s, like a phone copy.
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 311_000, password = false)?.kind)
        // The next field opens with the demo off: the clip goes with it.
        s.onNewField()
        s.onDemoEnded()
        assertNull(s.chip(t0 + 311_500, password = false))
        // A real Mac clip is not the demo's.
        val real = ClipChipState()
        real.onMacClip("from mac", at = t0)
        real.onDemoEnded()
        assertEquals(Strip.ChipKind.MAC, real.chip(t0 + 1_000, password = false)?.kind)
    }

    @Test fun theDemoMacClipStandsInFrontOfThePhoneCopy() {
        // Light extras_mac hands Frog a demo Mac clip; the dark rest scenes after it (demo off) show the
        // phone copy, as Gboard, which has no Mac, still offers it there.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0, copiedAt = wall(t0))
        s.onNewField()
        s.onMacClip("Dinner at 8?", at = t0 + 85_000, demo = true)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 85_000, password = false)?.kind)
        s.onNewField()
        s.onDemoEnded()
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 190_000, password = false))
        assertTrue(s.knows(wall(t0)))
        assertNull(s.chip(t0 + 313_000, password = false))
        // A real Mac clip is newer: the phone copy it replaces is over.
        val t = ClipChipState()
        t.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        t.onMacClip("from mac", at = t0 + 1_000)
        t.onDemoEnded()
        assertEquals("from mac", t.chip(t0 + 2_000, password = false)?.text)
    }

    @Test fun aPasswordFieldGetsTheMaskedChipWhileTheClipLives() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField()
        assertEquals(Strip.Chip("•".repeat(14), Strip.ChipKind.CLIP, masked = true), s.chip(t0 + 300_000, password = true))
        s.onNewField()
        assertNull(s.chip(t0 + 313_000, password = true))
    }

    @Test fun anAccentAndACursorMoveKeepTheOffer() {
        // rec_accent_cursor: "é" from the e key's panel, then a space-bar cursor drag.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField()
        s.onInput()
        s.endDeleteRun()
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 70_000, password = false))
    }

    @Test fun aHeldDeleteKeepsTheChipThroughoutAndAfter() {
        // rec_delete_hold: a 4 s hold from the end of a prefilled field; the chip stays up all along, as
        // held runs never offer Undo.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField()
        val start = t0 + 80_000
        var cursor = 74
        for (i in 0 until 71) {
            val at = start + 400 + 50L * i
            s.deleteUndo.record("x", at, held = i > 0, wordGone = false, cursorBefore = cursor)
            cursor--
            assertEquals("delete $i", "Call Anna back", s.chip(at, password = false, selStart = cursor, selEnd = cursor)?.text)
        }
        s.deleteUndo.released(start + 4_000)
        assertEquals("Call Anna back", s.chip(start + 4_000 + DeleteUndo.SETTLE_MS + 10, password = false, selStart = cursor, selEnd = cursor)?.text)
    }

    @Test fun anEmptiedClipboardEndsThePhonesOfferButNotAMacClip() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onClipboardEmpty()
        assertNull(s.chip(t0 + 1_000, password = false))
        val mac = ClipChipState()
        mac.onMacClip("from mac", at = t0)
        mac.onClipboardEmpty()
        assertEquals(Strip.ChipKind.MAC, mac.chip(t0 + 1_000, password = false)?.kind)
    }
}
