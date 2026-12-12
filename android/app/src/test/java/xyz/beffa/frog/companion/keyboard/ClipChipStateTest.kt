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
        // Gboard's dark r06 run still offered its copy in the capslock field (opened about 311 s after it)
        // and showed its toolbar in the symbols field (opened about 314 s after it).
        assertEquals(312_000L, ClipChipState.CHIP_MS)
        s.onNewField(t0 + 289_000)
        assertEquals(Strip.Chip("hello", Strip.ChipKind.CLIP), s.chip(t0 + 289_000, password = false))
        s.onNewField(t0 + 311_000)
        assertEquals(Strip.Chip("hello", Strip.ChipKind.CLIP), s.chip(t0 + 311_000, password = false))
        s.onNewField(t0 + 313_000)
        assertNull(s.chip(t0 + 313_000, password = false))
        assertNull(s.recent)
    }

    @Test fun macClipLivesAsLongAsAPhoneCopy() {
        val s = ClipChipState()
        s.onMacClip("from mac", at = t0)
        assertEquals(ClipChipState.CHIP_MS, ClipChipState.MAC_CHIP_MS)
        s.onNewField(t0 + 311_000)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 311_000, password = false)?.kind)
        s.onNewField(t0 + 313_000)
        assertNull(s.chip(t0 + 313_000, password = false))
    }

    @Test fun aShownChipStaysForTheRestOfItsField() {
        // r06 dark capslock: its field opened 311 s after the copy and still showed the chip at 313.7 s.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField(t0 + 311_000)
        assertEquals("Call Anna back", s.chip(t0 + 313_700, password = false)?.text)
        assertEquals("Call Anna back", s.chip(t0 + 3_600_000, password = false)?.text)
        // No timer takes it away: only a paste's Undo changes by itself.
        assertNull(s.msUntilChange(t0 + 311_000))
        s.tap(t0 + 400_000)
        assertEquals(ClipChipState.UNDO_CHIP_MS, s.msUntilChange(t0 + 400_000))
        assertEquals(50L, s.msUntilChange(t0 + 400_000 + ClipChipState.UNDO_CHIP_MS - 10))
        // The next field judges its lifetime.
        s.onLocalCopy("later", historyOn = true, now = t0 + 500_000)
        s.onNewField(t0 + 500_000 + ClipChipState.CHIP_MS)
        assertNull(s.chip(t0 + 500_000 + ClipChipState.CHIP_MS, password = false))
    }

    @Test fun charactersCursorMovesAndNewFieldsKeepTheOffer() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField(t0 + 1_000)
        assertEquals("Call Anna back", s.chip(t0 + 1_000, password = false)?.text)
        // rec_accent_cursor: an "é" typed (a character, no word committed), then a cursor move.
        s.onInput()
        s.endDeleteRun()
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 110_000, password = false))
        // Masked in a password field, never the text.
        assertEquals(true, s.chip(t0 + 110_000, password = true)?.masked)
    }

    private val chat = ClipChipState.FieldKey("com.example.chat", 7, null, 0x4001, "Message")

    /** A copy on offer, then a word committed in the [chat] field opened at t0 + 1 s: hidden there. */
    private fun hiddenInChat(): ClipChipState {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onFieldStart(restarting = false, key = chat, now = t0 + 1_000)
        s.onWordCommitted()
        assertNull(s.chip(t0 + 2_000, password = false))
        return s
    }

    @Test fun aRestartOfTheSameFieldWithoutACloseKeepsTheOfferHidden() {
        // The same field restarted (an app's setText, a messenger field cleared after Send): kept hidden.
        val s = hiddenInChat()
        s.onFieldStart(restarting = true, key = chat.copy(), now = t0 + 3_000)
        assertNull(s.chip(t0 + 3_000, password = false))
        assertTrue(s.endedInField)
    }

    @Test fun aRestartAfterACloseOffersTheClipAgain() {
        // r06: every scene pressed Home and opened the playground again, the very same field each time;
        // after glide_hello_world committed words, rec_typing opened with the chip.
        val s = hiddenInChat()
        s.onFieldClosed()
        s.onFieldStart(restarting = true, key = chat.copy(), now = t0 + 10_000)
        assertEquals("Call Anna back", s.chip(t0 + 10_000, password = false)?.text)
        // Closed by onFinishInputView or onFinishInput alike, and not a restart at all: a new field too.
        val t = hiddenInChat()
        t.onFieldStart(restarting = false, key = chat, now = t0 + 10_000)
        assertEquals("Call Anna back", t.chip(t0 + 10_000, password = false)?.text)
    }

    @Test fun aRestartIntoAnotherFieldOffersTheClipAgain() {
        val webEmail = ClipChipState.FieldKey("com.android.chrome", 0, null, 0x21, null)
        val webPassword = ClipChipState.FieldKey("com.android.chrome", 0, null, 0xe1, null)
        // A WebView moves to its next form input through a restart: that is a new field.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onFieldStart(restarting = false, key = webEmail, now = t0 + 1_000)
        s.onWordCommitted()
        assertNull(s.chip(t0 + 10_000, password = false))
        s.onFieldStart(restarting = true, key = webPassword, now = t0 + 11_000)
        assertEquals(true, s.chip(t0 + 11_000, password = true)?.masked)
        // Another field id of the same app too.
        val t = hiddenInChat()
        t.onFieldStart(restarting = true, key = chat.copy(fieldId = 8), now = t0 + 11_000)
        assertEquals("Call Anna back", t.chip(t0 + 11_000, password = false)?.text)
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
        s.onNewField(t0 + 12_000)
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
        s.onNewField(t0 + 12_000)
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
        s.onNewField(t0 + 3)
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
    /** A swipe's text shows this long after its lift (r22: about a frame, as Gboard's). */
    private val swipeSettle = DeleteUndo.SWIPE_SETTLE_MS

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

    @Test fun theRunKeepsWhatItsLastDeleteStartedWith() {
        val u = DeleteUndo()
        assertNull(u.lastDeleted)
        // "brown fox|" held back to "brown|": the last delete took the space before "fox".
        u.record("x", t0, held = true)
        u.record("o", t0 + 50, held = true)
        u.record("f", t0 + 100, held = true)
        assertEquals('f', u.lastDeleted)
        u.record(" ", t0 + 150, held = true)
        assertEquals(' ', u.lastDeleted)
        u.end()
        assertNull(u.lastDeleted)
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

    @Test fun aSwipeShowsWhatItTookFromItsLift() {
        val s = ClipChipState()
        s.deleteUndo.record("o", t0, cursorBefore = 4)
        s.deleteUndo.unrecordLast("o")
        s.deleteUndo.swiped("helo", t0 + 200, cursorBefore = 4)
        // Gboard 15.1 (rec_undo_chip r21c): the deleted text about a frame after the lift (r22: was at the lift).
        assertNull(s.chip(t0 + 200 + swipeSettle - 1, password = false))
        assertEquals(Strip.Chip("helo", Strip.ChipKind.RESTORE), s.chip(t0 + 200 + swipeSettle, password = false))
        assertEquals(ClipChipState.Tap.Restore("helo"), s.tap(t0 + 200 + settle))
        assertNull(s.chip(t0 + 200 + settle + 1, password = false))
        assertNull(s.tap(t0 + 200 + settle + 2))
    }

    @Test fun aSwipeOfYouShowsItPlainFromTheLiftForEightSeconds() {
        // 'hello how are you |' (cursor 18): a swipe takes 'you ' and lifts at `up`, leaving the cursor at 14.
        val s = ClipChipState()
        val up = t0 + 900
        // While the finger is down nothing is taken yet: no restore, the strip is idle.
        assertNull(s.chip(up - 100, password = false, deleteSwiping = true))
        assertNull(s.chip(up - 1, password = false, selStart = 14, selEnd = 18))
        s.deleteUndo.swiped("you ", up, cursorBefore = 18)
        val restore = Strip.Chip("you ", Strip.ChipKind.RESTORE)
        // r22: shown about a frame after the lift (was at the lift), the strip woken for it.
        assertEquals(swipeSettle, s.msUntilChange(up))
        assertEquals(restore, s.chip(up + swipeSettle, password = false, selStart = 14, selEnd = 14))
        // The strip looks again once the editor's echoes are in, then when it goes.
        assertEquals(settle - swipeSettle, s.msUntilChange(up + swipeSettle))
        assertEquals(shows - settle, s.msUntilChange(up + settle))
        assertEquals(restore, s.chip(up + shows - 1, password = false, selStart = 14, selEnd = 14))
        assertEquals(1L, s.msUntilChange(up + shows - 1))
        // Unused, it is gone after 8 s.
        assertNull(s.chip(up + shows, password = false, selStart = 14, selEnd = 14))
        assertFalse(s.deleteUndo.active)
        assertNull(s.msUntilChange(up + shows))
    }

    /**
     * r22 (UNDO AFTER LIFT): a swipe's text shows [DeleteUndo.SWIPE_SETTLE_MS] after the lift, about a frame
     * as Gboard's (r21c: Gboard +25 / +5 ms, Frog +3 / -12 with the text in the lift's own frame). Until then
     * the strip is woken for it and keeps the swipe's look ([DeleteUndo.msUntilSwipeShows]); the restore still
     * goes [DeleteUndo.SHOW_MS] after the lift, and the editor's echoes are still waited for from the lift.
     */
    @Test fun aSwipesTextShowsAFrameAfterTheLift() {
        assertEquals(15L, DeleteUndo.SWIPE_SETTLE_MS)
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = t0 + 900
        s.deleteUndo.swiped("you ", up, cursorBefore = 18)
        for (dt in 0L until swipeSettle) {
            assertNull(s.deleteUndo.text(up + dt))
            assertEquals(swipeSettle - dt, s.deleteUndo.msUntilSwipeShows(up + dt))
            assertEquals(swipeSettle - dt, s.msUntilChange(up + dt))
            assertTrue(s.deleteUndo.echoing(up + dt))
        }
        // Meanwhile the chip is what the strip had before: here the clip on offer.
        assertEquals(Strip.ChipKind.CLIP, s.chip(up, password = false, selStart = 14, selEnd = 14)?.kind)
        assertTrue(s.deleteUndo.active)
        assertEquals("you ", s.deleteUndo.text(up + swipeSettle))
        assertNull(s.deleteUndo.msUntilSwipeShows(up + swipeSettle))
        assertEquals(Strip.Chip("you ", Strip.ChipKind.RESTORE), s.chip(up + swipeSettle, password = false, selStart = 14, selEnd = 18))
        // The echoes are waited for from the lift, the swipe's own selection still counts until then.
        assertTrue(s.deleteUndo.echoing(up + settle - 1))
        assertFalse(s.deleteUndo.echoing(up + settle))
        assertTrue(s.deleteUndo.swipeEcho(14, 18, up + settle - 1))
        assertFalse(s.deleteUndo.swipeEcho(14, 18, up + settle))
        // Gone SHOW_MS after the lift, as before.
        assertEquals("you ", s.deleteUndo.text(up + shows - 1))
        assertNull(s.deleteUndo.text(up + shows))
        assertFalse(s.deleteUndo.active)
    }

    /** A run that went on with taps after its swipe keeps its settle of [DeleteUndo.SETTLE_MS] from the release. */
    @Test fun aTapRunAfterASwipeKeepsItsSettle() {
        val s = ClipChipState()
        s.deleteUndo.swiped("you ", t0, cursorBefore = 18)
        s.deleteUndo.record(" ", t0 + 300, cursorBefore = 14)
        assertTrue(s.deleteUndo.released(t0 + 340))
        assertNull(s.deleteUndo.msUntilSwipeShows(t0 + 340))
        assertEquals(settle, s.msUntilChange(t0 + 340))
        assertNull(s.deleteUndo.text(t0 + 340 + settle - 1))
        assertEquals(" you ", s.deleteUndo.text(t0 + 340 + settle))
        assertEquals(1L, s.msUntilChange(t0 + 340 + settle + shows - 1))
        assertNull(s.deleteUndo.text(t0 + 340 + settle + shows))
    }

    /**
     * The strip through a swipe's settle ([StripModeRules.holdsForSwipeText]): from the lift until the text
     * shows, a rebuild keeps the strip as the swipe left it (here the clip on offer) and asks for no words,
     * woken again when the text is due; then the strip shows the text, in one frame. An emoji search's strip
     * is never held.
     */
    @Test fun theStripHoldsThroughASwipesSettleThenShowsItsText() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = t0 + 900
        val showing = StripModeRules.resolve(false, panelOpen = false, autofill = false, words = false, chip = s.chip(up - 1, password = false)?.kind, deleteSwiping = true)
        assertEquals(StripMode.CHIP, showing)
        s.deleteUndo.swiped("you ", up, cursorBefore = 18)
        for (dt in 0L until swipeSettle) {
            val ms = s.deleteUndo.msUntilSwipeShows(up + dt)
            assertEquals(swipeSettle - dt, StripModeRules.holdsForSwipeText(ms, emojiSearch = false))
            assertNull(StripModeRules.holdsForSwipeText(ms, emojiSearch = true))
        }
        val due = up + swipeSettle
        assertNull(StripModeRules.holdsForSwipeText(s.deleteUndo.msUntilSwipeShows(due), emojiSearch = false))
        val chip = s.chip(due, password = false, selStart = 14, selEnd = 14)
        assertEquals(Strip.Chip("you ", Strip.ChipKind.RESTORE), chip)
        assertEquals(StripMode.RESTORE, StripModeRules.resolve(false, panelOpen = false, autofill = false, words = false, chip = chip?.kind))
        // No swipe: nothing is held.
        assertNull(StripModeRules.holdsForSwipeText(ClipChipState().deleteUndo.msUntilSwipeShows(due), emojiSearch = false))
    }

    @Test fun theEditorsEchoesOfTheSwipeDoNotEndIt() {
        val s = ClipChipState()
        val up = t0 + 900
        s.deleteUndo.swiped("you ", up, cursorBefore = 18)
        // Right after the lift the keyboard still holds the swipe's own selection (14-18) until the editor
        // reports the delete: the text shows all the same, and a late report of that selection keeps it.
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + 16, password = false, selStart = 14, selEnd = 18)?.kind)
        assertFalse(s.deleteUndo.onSelection(14, 18, up + 20))
        assertFalse(s.deleteUndo.onSelection(14, 14, up + 40))
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + 40, password = false, selStart = 14, selEnd = 14)?.kind)
        assertEquals(ClipChipState.Tap.Restore("you "), s.tap(up + 2_000, selStart = 14, selEnd = 14))
    }

    @Test fun aTapBeforeTheEditorReportsTheDeletePutsTheTextBack() {
        // 'hello how are you |': the swipe selected 14-18 and lifted at `up`; the editor has not yet
        // reported the delete, so the keyboard still holds 14-18 when the restore line is tapped.
        val s = ClipChipState()
        val up = t0 + 900
        s.deleteUndo.swiped("you ", up, cursorBefore = 18)
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + 16, password = false, selStart = 14, selEnd = 18)?.kind)
        assertEquals(ClipChipState.Tap.Restore("you "), s.tap(up + 30, selStart = 14, selEnd = 18))
        assertFalse(s.deleteUndo.active)
        // Once the echoes are due, that selection is a real one: the text never goes over it.
        val t = ClipChipState()
        t.deleteUndo.swiped("you ", up, cursorBefore = 18)
        assertNull(t.tap(up + settle, selStart = 14, selEnd = 18))
        assertFalse(t.deleteUndo.active)
        // Nor does a selection elsewhere, or longer than what was taken, count as the swipe's own.
        val u = ClipChipState()
        u.deleteUndo.swiped("you ", up, cursorBefore = 18)
        assertNull(u.tap(up + 30, selStart = 14, selEnd = 19))
        val v = ClipChipState()
        v.deleteUndo.swiped("you ", up, cursorBefore = 18)
        assertNull(v.tap(up + 30, selStart = 10, selEnd = 14))
    }

    @Test fun aCursorMovedRightAfterTheSwipeEndsItOnceTheEchoesAreIn() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = t0 + 900
        s.deleteUndo.swiped("you ", up, cursorBefore = 18)
        // A tap at 3 within the echo time is not acted on then; the strip's look at its end drops the text.
        assertFalse(s.deleteUndo.onSelection(3, 3, up + 200))
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + 200, password = false, selStart = 3, selEnd = 3)?.kind)
        assertEquals(settle - 200, s.msUntilChange(up + 200))
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(up + settle, password = false, selStart = 3, selEnd = 3))
        assertFalse(s.deleteUndo.active)
        // Nor does a tap put it back at another spot meanwhile.
        val t = ClipChipState()
        t.deleteUndo.swiped("you ", up, cursorBefore = 18)
        assertNull(t.tap(up + 200, selStart = 3, selEnd = 3))
        assertFalse(t.deleteUndo.active)
    }

    @Test fun typingOrACursorMoveEndsTheSwipesText() {
        val s = ClipChipState()
        s.deleteUndo.swiped("you ", t0, cursorBefore = 18)
        s.onInput()
        assertNull(s.chip(t0 + 1, password = false))
        val t = ClipChipState()
        t.deleteUndo.swiped("you ", t0, cursorBefore = 18)
        assertTrue(t.deleteUndo.onSelection(2, 2, t0 + 3_000))
        assertNull(t.chip(t0 + 3_001, password = false, selStart = 2, selEnd = 2))
    }

    @Test fun theWholeDeletedTextIsOfferedNotACutOfIt() {
        // The strip cuts its line to fit ([StripGeometry.restoreLine], [StripGeometry.cutLabel]); the chip
        // and the tap keep all of it.
        val long = "word ".repeat(80)
        val s = ClipChipState()
        s.deleteUndo.swiped(long, t0)
        assertEquals(long, s.chip(t0 + swipeSettle, password = false)?.text)
        assertEquals(ClipChipState.Tap.Restore(long), s.tap(t0 + 100))
    }

    @Test fun deleteTapsOrAHeldDeleteNeverShowARestore() {
        // C99: only a swipe across Delete offers its text back (rec_typing, rec_delete_hold).
        val s = ClipChipState()
        val up = s.tapWordAway("you ", t0)
        for (dt in listOf(0L, settle, 10 * settle)) assertNull(s.chip(up + dt, password = false))
        val h = ClipChipState()
        val held = h.holdWordAway("hello how are you ", t0)
        for (dt in listOf(0L, settle, 10 * settle)) assertNull(h.chip(held + dt, password = false))
    }

    @Test fun aPasteStillGivesItsUndoPill() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        assertEquals(ClipChipState.Tap.Paste("Call Anna back"), s.tap(t0 + 100))
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.UNDO), s.chip(t0 + 100, password = false))
        // A swipe after the paste: its text comes first, the paste's Undo pill waits behind it.
        s.deleteUndo.swiped("back", t0 + 1_000, cursorBefore = 14)
        assertEquals(Strip.ChipKind.RESTORE, s.chip(t0 + 1_000 + swipeSettle, password = false)?.kind)
    }

    @Test fun whileSwipingTheStripShowsTheClipOnOffer() {
        // rec_undo_chip: after 'you ' was committed (the clip hidden in this field), Gboard's strip shows
        // 'Call Anna b…' from the drag's start to the lift.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onWordCommitted()
        assertNull(s.chip(t0 + 100, password = false))
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 100, password = false, deleteSwiping = true))
        // Masked in a password field, as always.
        assertTrue(s.chip(t0 + 100, password = true, deleteSwiping = true)!!.masked)
        // Never an earlier swipe's text while the next swipe runs; it is back after a lift that takes nothing.
        s.deleteUndo.swiped("you ", t0 + 200, cursorBefore = 18)
        assertEquals(Strip.ChipKind.RESTORE, s.chip(t0 + 200 + swipeSettle, password = false)?.kind)
        assertEquals(Strip.ChipKind.CLIP, s.chip(t0 + 1_000, password = false, deleteSwiping = true)?.kind)
        assertEquals(Strip.ChipKind.RESTORE, s.chip(t0 + 1_100, password = false, selStart = 14, selEnd = 14)?.kind)
        // No clip on offer: nothing, so the strip shows its toolbar.
        assertNull(ClipChipState().chip(t0, password = false, deleteSwiping = true))
        // A paste's Undo is the idle strip's chip too.
        val p = ClipChipState()
        p.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        p.tap(t0 + 10)
        assertEquals(Strip.ChipKind.UNDO, p.chip(t0 + 20, password = false, deleteSwiping = true)?.kind)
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
        assertEquals(Strip.Chip("hello world!", Strip.ChipKind.RESTORE), s.chip(t0 + 200 + swipeSettle, password = false))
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

    /** A swipe across Delete takes [word] at [at], its lift; its text shows [swipeSettle] later. */
    private fun ClipChipState.swipeWordAway(word: String, at: Long): Long {
        deleteUndo.swiped(word, at)
        return at
    }

    @Test fun anUnusedUndoHidesTheOfferThenGivesItBack() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        // Before the swipe's lift, the clip is still on offer.
        assertEquals(Strip.ChipKind.CLIP, s.chip(t0 + 999, password = false)?.kind)
        val up = s.swipeWordAway("helo", t0 + 1_000)
        // While the deleted text shows, it takes the slot.
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + swipeSettle, password = false)?.kind)
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + shows - 1, password = false)?.kind)
        assertEquals(1L, s.msUntilChange(up + shows - 1))
        // Unused, it goes after its time and the copy is offered again: it was never consumed.
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(up + shows, password = false))
        assertTrue(!s.deleteUndo.active)
        s.onNewField(up + shows + 1)
        assertEquals("Call Anna back", s.chip(up + shows + 1, password = false)?.text)
    }

    @Test fun anUndoEndedByTypingGivesTheOfferBack() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        val up = s.swipeWordAway("helo", t0 + 1_000)
        assertEquals(Strip.ChipKind.RESTORE, s.chip(up + swipeSettle, password = false)?.kind)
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
        s.onNewField(up + settle + 2)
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
        assertEquals(Strip.Chip("helo", Strip.ChipKind.RESTORE), s.chip(last + swipeSettle, password = false, selStart = 7, selEnd = 7))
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
        withWall: Boolean = false,
    ): Boolean {
        val stamp = wall(copiedAt)
        val age = ClipChipState.ageOf(stamp, wall(now), now)
        return onSystemClip(text, stamp, age, sensitive, historyOn, now, wallNow = if (withWall) wall(now) else now)
    }

    @Test fun aCopyMadeEightySecondsBeforeOpeningIsOffered() {
        // Gboard's dark run: "Call Anna back" copied about 80 s before, under another keyboard.
        val s = ClipChipState()
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 80_000))
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 80_000, password = false))
        // Offered from when it was copied: it goes 312 s after the copy, not after the opening.
        assertEquals(t0, s.recent?.at)
        s.onNewField(t0 + 311_000)
        assertEquals("Call Anna back", s.chip(t0 + 311_000, password = false)?.text)
        s.onNewField(t0 + 313_000)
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
        s.onNewField(t0 + 90_000)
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
        s.onNewField(t0 + 30_000)
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 30_000))
        // With the stamp known, a later copy of the same text is still offered.
        val t = ClipChipState()
        t.onLocalCopy("Call Anna back", historyOn = true, now = t0, copiedAt = wall(t0))
        t.tap(t0 + 1_000)
        t.onNewField(t0 + 30_000)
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
        s.onNewField(t0 + 30_000)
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
        s.onNewField(t0 + 20_000) // field A
        repeat(5) { s.onInput() } // "hello"
        s.onWordCommitted() // its Space
        assertNull(s.chip(t0 + 30_000, password = false))
        // The app restarts the same field: still hidden there.
        s.onNewField(t0 + 31_000, newField = false)
        assertNull(s.chip(t0 + 31_000, password = false))
        s.onNewField(t0 + 66_000) // field B
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 66_000, password = false))
        s.onNewField(t0 + 80_000) // field C
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 80_000, password = false))
    }

    @Test fun aNewFieldOffersTheCopyAt311SecondsAndNotAt313() {
        val live = ClipChipState()
        live.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        live.onNewField(t0 + 311_000)
        assertEquals("Call Anna back", live.chip(t0 + 311_000, password = false)?.text)
        live.onNewField(t0 + 313_000)
        assertNull(live.chip(t0 + 313_000, password = false))
        // The same for a copy made under another keyboard, read when the field opens.
        assertTrue(ClipChipState().openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 311_000))
        assertTrue(!ClipChipState().openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 313_000))
    }

    @Test fun aPastedReplacedOrDeletedClipIsNotOfferedInANewField() {
        val pasted = ClipChipState()
        assertTrue(pasted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 1_000))
        assertTrue(pasted.tap(t0 + 2_000) is ClipChipState.Tap.Paste)
        pasted.onNewField(t0 + 20_000)
        assertTrue(!pasted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 20_000))
        assertNull(pasted.chip(t0 + 20_000, password = false))

        val replaced = ClipChipState()
        replaced.onLocalCopy("Meeting at 5pm", historyOn = true, now = t0, copiedAt = wall(t0))
        replaced.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 1_000, copiedAt = wall(t0 + 1_000))
        replaced.onNewField(t0 + 20_000)
        assertTrue(!replaced.openFieldWith("Meeting at 5pm", copiedAt = t0, now = t0 + 20_000))
        assertEquals("Call Anna back", replaced.chip(t0 + 20_000, password = false)?.text)

        val deleted = ClipChipState()
        deleted.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        deleted.onDeleted("Call Anna back")
        deleted.onNewField(t0 + 20_000)
        assertNull(deleted.chip(t0 + 20_000, password = false))
        assertTrue(!deleted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 20_000))
    }

    @Test fun aCopyMadeBeforeTheProcessStartedIsOfferedWhileYoung() {
        // r06's Frog runs force-stopped the keyboard after panel_floating; Gboard, never stopped, offered the
        // copy in the scenes after it. A phone copy has no process-start rule, only its lifetime.
        val s = ClipChipState()
        s.processStart = t0 + 100_000
        assertTrue(s.young(106_000))
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 106_000))
        assertEquals("Call Anna back", s.chip(t0 + 106_000, password = false)?.text)
        assertTrue(!s.young(ClipChipState.CHIP_MS))
        assertTrue(!s.young(null))
        // A Mac clip read again from the stored history keeps it: one that arrived before the start is not
        // offered again, one after it is.
        assertTrue(!s.mayOffer(106_000, now = t0 + 106_000))
        assertTrue(s.mayOffer(5_000, now = t0 + 106_000))
    }

    @Test fun aDemoMacClipEndsWithTheDemoAndFollowsTheFieldRules() {
        val s = ClipChipState()
        s.onMacClip("Dinner at 8?", at = t0, demo = true)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 1_000, password = false)?.kind)
        // A word committed hides it in this field only.
        s.onWordCommitted()
        assertNull(s.chip(t0 + 2_000, password = false))
        s.onNewField(t0 + 3_000)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 3_000, password = false)?.kind)
        // 312 s, like a phone copy.
        s.onNewField(t0 + 311_000)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 311_000, password = false)?.kind)
        // The next field opens with the demo off: the clip goes with it.
        s.onNewField(t0 + 311_500)
        s.onDemoEnded(t0 + 311_500)
        assertNull(s.chip(t0 + 311_500, password = false))
        // A real Mac clip is not the demo's.
        val real = ClipChipState()
        real.onMacClip("from mac", at = t0)
        real.onDemoEnded(t0 + 1_000)
        assertEquals(Strip.ChipKind.MAC, real.chip(t0 + 1_000, password = false)?.kind)
    }

    @Test fun theDemoMacClipStandsInFrontOfThePhoneCopy() {
        // Light extras_mac hands Frog a demo Mac clip; the dark rest scenes after it (demo off) show the
        // phone copy, as Gboard, which has no Mac, still offers it there.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0, copiedAt = wall(t0))
        s.onNewField(t0 + 85_000)
        s.onMacClip("Dinner at 8?", at = t0 + 85_000, demo = true)
        assertEquals(Strip.ChipKind.MAC, s.chip(t0 + 85_000, password = false)?.kind)
        s.onNewField(t0 + 190_000)
        s.onDemoEnded(t0 + 190_000)
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 190_000, password = false))
        assertTrue(s.knows(wall(t0)))
        s.onNewField(t0 + 313_000)
        assertNull(s.chip(t0 + 313_000, password = false))
        // A demo that ends once the copy behind it is too old leaves nothing, and that copy is over.
        val old = ClipChipState()
        old.onLocalCopy("Call Anna back", historyOn = true, now = t0, copiedAt = wall(t0))
        old.onMacClip("Dinner at 8?", at = t0 + 85_000, demo = true)
        old.onNewField(t0 + 313_000)
        old.onDemoEnded(t0 + 313_000)
        assertNull(old.chip(t0 + 313_000, password = false))
        assertEquals(wall(t0), old.ended?.copiedAt)
        // A real Mac clip is newer: the phone copy it replaces is over.
        val t = ClipChipState()
        t.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        t.onMacClip("from mac", at = t0 + 1_000)
        t.onDemoEnded(t0 + 2_000)
        assertEquals("from mac", t.chip(t0 + 2_000, password = false)?.text)
    }

    @Test fun aPasswordFieldGetsTheMaskedChipWhileTheClipLives() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField(t0 + 300_000)
        assertEquals(Strip.Chip("•".repeat(14), Strip.ChipKind.CLIP, masked = true), s.chip(t0 + 300_000, password = true))
        s.onNewField(t0 + 313_000)
        assertNull(s.chip(t0 + 313_000, password = true))
    }

    @Test fun anAccentAndACursorMoveKeepTheOffer() {
        // rec_accent_cursor: "é" from the e key's panel, then a space-bar cursor drag.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField(t0 + 70_000)
        s.onInput()
        s.endDeleteRun()
        assertEquals(Strip.Chip("Call Anna back", Strip.ChipKind.CLIP), s.chip(t0 + 70_000, password = false))
    }

    @Test fun aHeldDeleteKeepsTheChipThroughoutAndAfter() {
        // rec_delete_hold: a 4 s hold from the end of a prefilled field; the chip stays up all along, as
        // held runs never offer Undo.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        s.onNewField(t0 + 80_000)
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

    // The first copy of a text anchors its offer ([CopyAnchors]) ---------------------------------------------

    @Test fun anIdenticalCopyWithinTheLifetimeKeepsTheFirstCopysAnchor() {
        // r06: "Call Anna back" copied at T0 and again 6 s later; Gboard's offer still ran from T0.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0, wallNow = wall(t0))
        s.onLocalCopy("Meeting at 5pm in room 4", historyOn = true, now = t0 + 5_000, wallNow = wall(t0 + 5_000))
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 6_000, wallNow = wall(t0 + 6_000))
        assertEquals(t0, s.recent?.at)
        assertEquals(t0 + 6_000, s.recent?.copied)
        s.onNewField(t0 + 311_000)
        assertEquals("Call Anna back", s.chip(t0 + 311_000, password = false)?.text)
        s.onNewField(t0 + 314_000)
        assertNull(s.chip(t0 + 314_000, password = false))
        // A copy made once that offer is over starts a new one (r06 dark clip_strip, 376 s after T0).
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 376_000, wallNow = wall(t0 + 376_000))
        assertEquals(t0 + 376_000, s.recent?.at)
        s.onNewField(t0 + 376_000 + 311_000)
        assertEquals("Call Anna back", s.chip(t0 + 687_000, password = false)?.text)
    }

    @Test fun aCopyFoundOnTheClipboardRunsFromTheAnchorOfItsText() {
        // r06: Frog's light run copied the text again at T0+187 s while Gboard was not in use; Gboard's
        // dark rest_text opened at T0+288 s found that copy and still offered it from T0.
        val store = MemoryStore()
        val gboard = ClipChipState().apply { anchors.store = store }
        gboard.onLocalCopy("Call Anna back", historyOn = true, now = t0, wallNow = wall(t0))
        val dark = ClipChipState().apply { anchors.store = store } // the keyboard came back: a new service
        assertTrue(dark.openFieldWith("Call Anna back", copiedAt = t0 + 192_000, now = t0 + 288_000, withWall = true))
        assertEquals(t0, dark.recent?.at)
        // A copy found on the clipboard sets no anchor of its own.
        val fresh = ClipChipState()
        assertTrue(fresh.openFieldWith("Dinner at 8?", copiedAt = t0, now = t0 + 10_000, withWall = true))
        assertEquals(0, fresh.anchors.size)
        // Copied again after the anchor's offer was over: it runs from its own copy.
        val later = ClipChipState().apply { anchors.store = store }
        assertTrue(later.openFieldWith("Call Anna back", copiedAt = t0 + 380_000, now = t0 + 474_000, withWall = true))
        assertEquals(t0 + 380_000, later.recent?.at)
    }

    @Test fun aCopyFoundOnceItsAnchorsOfferIsOverIsNotOffered() {
        val store = MemoryStore()
        ClipChipState().apply { anchors.store = store }
            .onLocalCopy("Call Anna back", historyOn = true, now = t0, wallNow = wall(t0))
        // Copied again 200 s later (another keyboard in use), found 120 s after that: its offer started at t0.
        val s = ClipChipState().apply { anchors.store = store }
        assertTrue(!s.openFieldWith("Call Anna back", copiedAt = t0 + 200_000, now = t0 + 320_000, withWall = true))
        assertNull(s.chip(t0 + 320_000, password = false))
    }

    @Test fun anchorsSurviveARestartAndKeepOnlyAHashOfTheText() {
        val store = MemoryStore()
        val s = ClipChipState().apply { anchors.store = store }
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0, wallNow = wall(t0))
        val saved = store.value.orEmpty()
        assertTrue(saved, !saved.contains("Call") && !saved.contains("Anna"))
        assertTrue(saved, saved.startsWith(CopyAnchors.keyOf("Call Anna back") + ":"))
        // A new process copies the same text again 100 s later: still the first copy's offer.
        val t = ClipChipState().apply { anchors.store = store }
        t.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 100_000, wallNow = wall(t0 + 100_000))
        assertEquals(t0, t.recent?.at)
        // Prefs reset: no anchor, a new offer.
        store.value = null
        val u = ClipChipState().apply { anchors.store = store }
        u.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 100_000, wallNow = wall(t0 + 100_000))
        assertEquals(t0 + 100_000, u.recent?.at)
    }

    @Test fun anchorsAreFewAndShortLived() {
        val a = CopyAnchors()
        val w = wall(t0)
        for (i in 0 until 20) a.copied("clip $i", w + i)
        assertEquals(CopyAnchors.MAX_ENTRIES, a.size)
        // The oldest went first.
        assertEquals(w + 100, a.copied("clip 0", w + 100))
        assertEquals(w + 19, a.copied("clip 19", w + 100))
        // Two lifetimes later nothing is left but the newest copy.
        a.copied("new", w + CopyAnchors.KEEP_MS + 100)
        assertEquals(1, a.size)
        // A clock set back far behind an anchor does not keep it.
        assertEquals(w + 10, a.copied("new", w + 10))
        // Unreadable stored values are skipped.
        val b = CopyAnchors().apply { store = MemoryStore("junk,:5,abc:x,${CopyAnchors.keyOf("ok")}:$w") }
        assertEquals(w, b.found("ok", w + 1_000))
        assertEquals(1, b.size)
    }

    @Test fun historyTurnedOffForgetsTheAnchors() {
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0)
        assertEquals(1, s.anchors.size)
        s.onHistoryOff()
        assertEquals(0, s.anchors.size)
        // Copies with history off set none.
        s.onLocalCopy("Call Anna back", historyOn = false, now = t0 + 1_000)
        assertEquals(0, s.anchors.size)
        // An emptied clipboard keeps them.
        s.onLocalCopy("x", historyOn = true, now = t0 + 2_000)
        s.onClipboardEmpty()
        assertEquals(1, s.anchors.size)
    }

    @Test fun aPastedCopyIsNotOfferedAgainAfterARestart() {
        // The copy is found on the clipboard, pasted through the chip, and the keyboard's process restarts
        // (an update, a kill, the capture's force-stop) while the copy is still young and on the clipboard.
        val endedStore = MemoryStore()
        val s = ClipChipState().apply { this.endedStore = endedStore }
        assertTrue(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 1_000))
        assertTrue(s.tap(t0 + 2_000) is ClipChipState.Tap.Paste)
        assertTrue(endedStore.value.orEmpty().isNotEmpty())
        assertTrue(endedStore.value.orEmpty(), !endedStore.value.orEmpty().contains("Call"))
        val restarted = ClipChipState().apply { this.endedStore = endedStore }
        restarted.onNewField(t0 + 30_000)
        assertTrue(!restarted.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 30_000))
        assertNull(restarted.chip(t0 + 30_000, password = false))
        // A new copy of the same text is a new copy: offered.
        assertTrue(restarted.openFieldWith("Call Anna back", copiedAt = t0 + 40_000, now = t0 + 50_000))
        // Without the store (a prefs reset) the old copy is offered again.
        val reset = ClipChipState().apply { this.endedStore = MemoryStore() }
        assertTrue(reset.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 30_000))
        // An unreadable stored key is ignored.
        assertNull(ClipChipState().apply { this.endedStore = MemoryStore("x:1") }.ended)
        assertEquals(ClipChipState.ClipKey(5, -7), ClipChipState.ClipKey.decode(ClipChipState.ClipKey(5, -7).encode()))
    }

    // r8: the offer survives a restart of the keyboard's process ------------------------------------------

    /** The keyboard's one prefs file, holding both the anchors and the ended copy, as on the phone. */
    private class Prefs {
        val values = HashMap<String, String>()
        fun store(key: String) = object : CopyAnchors.Store {
            override fun read(): String? = values[key]
            override fun write(value: String) {
                values[key] = value
            }
        }
    }

    /** A keyboard process starting with [prefs] (onCreate). */
    private fun started(prefs: Prefs) = ClipChipState().apply {
        anchors.store = prefs.store(PrefsCopyAnchorStore.KEY)
        endedStore = prefs.store(PrefsCopyAnchorStore.ENDED_KEY)
    }

    private val field = ClipChipState.FieldKey("app", 1, null, 0x1, null)

    /** A copy made at [at] (elapsed clock), told [times] times as Android 12+ tells a text copy (set, then classified). */
    private fun ClipChipState.copied(text: String, at: Long, times: Int = 2) {
        for (i in 0 until times) onLocalCopy(text, historyOn = true, now = at + 150L * i, copiedAt = wall(at), wallNow = wall(at + 150L * i))
    }

    /** A field opened at [now] with the copy [text] made at [copiedAt] on the clipboard, read as the service reads it. */
    private fun ClipChipState.fieldWith(text: String?, copiedAt: Long, now: Long): Strip.Chip? {
        onFieldClosed()
        onFieldStart(restarting = false, key = field, now = now)
        if (text == null) {
            onClipboardEmpty()
        } else {
            val stamp = wall(copiedAt)
            val age = ClipChipState.ageOf(stamp, wall(now), now)
            if (young(age) && !knows(stamp)) onSystemClip(text, stamp, age, sensitive = false, historyOn = true, now = now, wallNow = wall(now))
        }
        return chip(now, password = false)
    }

    @Test fun theSameCopyToldAgainChangesNothing() {
        // (b) Android 12+ tells clipboard listeners about a text copy twice: when it is set and again once
        // its text is classified. The second notice is no new copy: no drop, no new anchor, no new offer.
        val prefs = Prefs()
        val s = started(prefs)
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0, copiedAt = wall(t0), wallNow = wall(t0))
        val offered = s.recent
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 300, copiedAt = wall(t0), wallNow = wall(t0 + 300))
        assertTrue(offered === s.recent)
        assertNull(s.ended)
        assertNull(prefs.values[PrefsCopyAnchorStore.ENDED_KEY])
        // A word committed hid it in this field: told again, it stays hidden here.
        s.onWordCommitted()
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 400, copiedAt = wall(t0), wallNow = wall(t0 + 400))
        assertTrue(s.endedInField)
        assertNull(s.chip(t0 + 400, password = false))
        // Pasted: told again, the paste's Undo stays and the copy is not offered again.
        s.onNewField(t0 + 1_000)
        assertTrue(s.tap(t0 + 1_100) is ClipChipState.Tap.Paste)
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 1_200, copiedAt = wall(t0), wallNow = wall(t0 + 1_200))
        assertEquals(Strip.ChipKind.UNDO, s.chip(t0 + 1_200, password = false)?.kind)
        // A sensitive copy comes without its text: the same stamp is the same copy.
        val m = ClipChipState()
        assertTrue(m.openFieldWith("hunter22", copiedAt = t0, now = t0 + 100, sensitive = true))
        m.onLocalCopy(null, historyOn = true, now = t0 + 200, copiedAt = wall(t0))
        assertEquals("•".repeat(8), m.chip(t0 + 200, password = false)?.text)
        // A new copy of the same text (a new stamp) is a new copy, and one without a stamp too.
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 2_000, copiedAt = wall(t0 + 2_000), wallNow = wall(t0 + 2_000))
        assertEquals(Strip.ChipKind.CLIP, s.chip(t0 + 2_000, password = false)?.kind)
        assertEquals(wall(t0 + 2_000), s.recent?.key?.copiedAt)
        s.onLocalCopy("Call Anna back", historyOn = true, now = t0 + 3_000)
        assertEquals(ClipChipState.ClipKey.UNKNOWN, s.recent?.key?.copiedAt)
    }

    @Test fun endedNeverNamesTheCopyOnTheClipboardWhileItsOfferRuns() {
        // (a) The capture's clip_strip and clipboard scenes: three copies each, every one told twice.
        val s = started(Prefs())
        for ((i, text) in listOf("Meeting at 5pm in room 4", "https://example.com/docs", "Call Anna back").withIndex()) {
            s.copied(text, t0 + 1_200 + 700L * i)
            assertTrue(text, s.ended == null || s.ended?.textHash != text.hashCode())
        }
        // Copies pushed out by newer ones are off the clipboard: nothing recorded.
        assertNull(s.ended)
        // Nor for an emptied clipboard (an empty answer may also be a read the system refused).
        s.onClipboardEmpty()
        assertNull(s.ended)
        // Real ends are recorded: a paste, a deletion, history turned off, the lifetime over.
        val pasted = started(Prefs()).apply { copied("a", t0); tap(t0 + 1_000) }
        assertEquals(ClipChipState.ClipKey.of(wall(t0), "a"), pasted.ended)
        val deleted = started(Prefs()).apply { copied("b", t0); onDeleted("b") }
        assertEquals(ClipChipState.ClipKey.of(wall(t0), "b"), deleted.ended)
        val off = started(Prefs()).apply { copied("c", t0); onHistoryOff() }
        assertEquals(ClipChipState.ClipKey.of(wall(t0), "c"), off.ended)
        val expired = started(Prefs()).apply { copied("d", t0); onNewField(t0 + ClipChipState.CHIP_MS) }
        assertEquals(ClipChipState.ClipKey.of(wall(t0), "d"), expired.ended)
    }

    @Test fun anEndedCopyIsKnownByItsStampAndItsTextHash() {
        // (c) The pasted copy's stamp alone does not hide a clip: it is compared with the text read.
        val s = started(Prefs())
        s.copied("Call Anna back", t0)
        s.tap(t0 + 1_000)
        s.onNewField(t0 + 10_000)
        assertFalse(s.knows(wall(t0)))
        assertFalse(s.openFieldWith("Call Anna back", copiedAt = t0, now = t0 + 10_000, withWall = true))
        // Once read, that copy is not read again in this run.
        assertTrue(s.knows(wall(t0)))
        // The same stamp with another text is another copy.
        val other = started(Prefs()).apply { copied("Call Anna back", t0); tap(t0 + 1_000); onNewField(t0 + 10_000) }
        assertTrue(other.openFieldWith("Dinner at 8?", copiedAt = t0, now = t0 + 10_000, withWall = true))
        val a = ClipChipState.ClipKey.of(5L, "a")
        assertTrue(a.sameCopy(ClipChipState.ClipKey.of(5L, "a")))
        assertFalse(a.sameCopy(ClipChipState.ClipKey.of(5L, "b")))
        assertFalse(a.sameCopy(ClipChipState.ClipKey.of(6L, "a")))
        // Only a stamp that could not be read matches any stamp of the same text.
        assertTrue(a.sameCopy(ClipChipState.ClipKey.of(ClipChipState.ClipKey.UNKNOWN, "a")))
        assertFalse(a.sameCopy(ClipChipState.ClipKey.of(ClipChipState.ClipKey.UNKNOWN, "b")))
    }

    @Test fun aYoungCopyIsOfferedAgainAfterAProcessRestartFromItsFirstCopy() {
        // (d) r07c, Frog's runs: copies in clip_strip (each told twice), the same three again in the
        // clipboard scene, a few fields, then capture.py force-stops Frog after panel_floating, rewrites its
        // prefs from a copy, sets the keyboard again and opens a text field. Before the fix the second
        // notice of the last copy recorded it as ended, and every field after the restart showed the toolbar.
        val prefs = Prefs()
        val s = started(prefs)
        s.fieldWith(null, 0, t0 - 500)
        s.copied("Meeting at 5pm in room 4", t0 + 1_200)
        s.copied("https://example.com/docs", t0 + 1_900)
        s.copied("Call Anna back", t0 + 2_600)
        val first = s.recent!!.at
        s.fieldWith("Call Anna back", t0 + 2_600, now = t0 + 8_000)
        s.copied("Meeting at 5pm in room 4", t0 + 9_200)
        s.copied("https://example.com/docs", t0 + 9_900)
        s.copied("Call Anna back", t0 + 10_600)
        assertEquals("the offer runs from the first copy", first, s.recent?.at)
        for (t in listOf(15_000L, 21_000L, 27_000L, 33_000L, 39_000L)) {
            assertEquals("Call Anna back", s.fieldWith("Call Anna back", t0 + 10_600, now = t0 + t)?.text)
        }
        assertNull(prefs.values[PrefsCopyAnchorStore.ENDED_KEY])

        // The restart: a new process, the same prefs.
        val r = started(Prefs().apply { values.putAll(prefs.values) })
        assertNull(r.ended)
        assertEquals("Call Anna back", r.fieldWith("Call Anna back", t0 + 10_600, now = t0 + 44_000)?.text)
        assertEquals("anchored at the first copy, as before the restart", first, r.recent?.at)
        // glide_hello_world commits words: hidden there, offered again in the next field.
        assertEquals("Call Anna back", r.fieldWith("Call Anna back", t0 + 10_600, now = t0 + 48_000)?.text)
        r.onInput()
        r.onWordCommitted()
        assertNull(r.chip(t0 + 50_000, password = false))
        assertEquals("Call Anna back", r.fieldWith("Call Anna back", t0 + 10_600, now = t0 + 58_000)?.text)
        // Its lifetime still runs from that first copy.
        assertEquals("Call Anna back", r.fieldWith("Call Anna back", t0 + 10_600, now = first + ClipChipState.CHIP_MS - 1)?.text)
        assertNull(r.fieldWith("Call Anna back", t0 + 10_600, now = first + ClipChipState.CHIP_MS))
        // And a copy whose offer really ended (pasted) stays ended after a restart.
        val p = started(prefs)
        assertEquals("Call Anna back", p.fieldWith("Call Anna back", t0 + 10_600, now = t0 + 60_000)?.text)
        assertTrue(p.tap(t0 + 61_000) is ClipChipState.Tap.Paste)
        val q = started(Prefs().apply { values.putAll(prefs.values) })
        assertNull(q.fieldWith("Call Anna back", t0 + 10_600, now = t0 + 70_000))
    }

    @Test fun macClipRulesKeepTheProcessStart() {
        // (e) A Mac clip read again from the stored history after a restart is offered only when it came
        // after the process started; a phone copy has no such rule (it is on the clipboard).
        val s = started(Prefs())
        s.processStart = t0 + 40_000
        assertFalse(s.mayOffer(age = 45_000, now = t0 + 50_000))
        assertTrue(s.mayOffer(age = 5_000, now = t0 + 50_000))
        assertFalse(s.mayOffer(age = ClipChipState.CHIP_MS, now = t0 + ClipChipState.CHIP_MS + 50_000))
        assertEquals("Call Anna back", s.fieldWith("Call Anna back", t0, now = t0 + 50_000)?.text)
    }

    private class MemoryStore(var value: String? = null) : CopyAnchors.Store {
        override fun read(): String? = value
        override fun write(value: String) {
            this.value = value
        }
    }
}
