package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StripModeRulesTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val message = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val search = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
    private val email = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    private val url = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val visiblePassword = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    private val webPassword = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    private val number = InputType.TYPE_CLASS_NUMBER
    private val numberPassword = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    private val phone = InputType.TYPE_CLASS_PHONE

    private fun mode(inputType: Int, state: StripModeRules.State = StripModeRules.State()) =
        StripModeRules.resolve(StripModeRules.FieldInfo(inputType), state)

    private val clip = StripModeRules.State(chip = Strip.ChipKind.CLIP)
    private val autofill = StripModeRules.State(autofill = true)
    private val both = StripModeRules.State(autofill = true, chip = Strip.ChipKind.CLIP)

    // The chip an autofill row leads with (R12-01) --------------------------------------------------------

    @Test fun anAutofillRowLeadsWithTheStripsChipAsItIs() {
        // extras_autofill: Gboard shows its masked clip chip in the password field in every round (r03 to
        // r11); Frog's logins come after that same chip instead of taking its place.
        val masked = Strip.Chip("••••••••••••••", Strip.ChipKind.CLIP, masked = true)
        assertEquals(masked, StripModeRules.autofillLead(masked, autofillShowing = true))
        assertTrue(StripModeRules.autofillLead(masked, autofillShowing = true)!!.masked)
        // Any kind: a link, the Mac's clip, Undo after a paste from the row.
        for (kind in Strip.ChipKind.entries - Strip.ChipKind.RESTORE) {
            val chip = Strip.Chip("Call Anna back", kind)
            assertEquals(chip, StripModeRules.autofillLead(chip, autofillShowing = true))
        }
        // The text a swipe across Delete took is no chip: the logins cover it.
        assertNull(StripModeRules.autofillLead(Strip.Chip("you ", Strip.ChipKind.RESTORE), autofillShowing = true))
        assertNull(StripModeRules.autofillLead(null, autofillShowing = true))
        assertNull(StripModeRules.autofillLead(masked, autofillShowing = false))
    }

    @Test fun theLoginsStillOutrankTheChipInTheStripsOwnMode() {
        // The row draws the chip; the strip's own state order is unchanged.
        assertEquals(StripMode.AUTOFILL, mode(password, both))
        assertEquals(StripMode.AUTOFILL, mode(text, both))
        assertEquals(StripMode.CHIP, mode(password, clip))
        assertEquals(StripMode.CHIP, mode(text, clip))
    }

    // Field x clip x autofill -----------------------------------------------------------------------------

    @Test fun everyFieldWithAndWithoutClipAndAutofill() {
        val atRest = mapOf(
            "text" to (text to StripMode.TOOLBAR),
            "email" to (email to StripMode.TOOLBAR),
            "url" to (url to StripMode.TOOLBAR),
            "password" to (password to StripMode.NUMBER_ROW),
            "visible-password" to (visiblePassword to StripMode.NUMBER_ROW),
            "web-password" to (webPassword to StripMode.NUMBER_ROW),
            "number" to (number to StripMode.TOOLBAR),
            "phone" to (phone to StripMode.TOOLBAR),
        )
        for ((name, pair) in atRest) {
            val (type, rest) = pair
            assertEquals("$name at rest", rest, mode(type))
            assertEquals("$name with a clip", StripMode.CHIP, mode(type, clip))
            assertEquals("$name with autofill", StripMode.AUTOFILL, mode(type, autofill))
            assertEquals("$name with a clip and autofill", StripMode.AUTOFILL, mode(type, both))
        }
    }

    @Test fun passwordVariationsAreTextPasswordsOnly() {
        assertTrue(StripModeRules.isPassword(password))
        assertTrue(StripModeRules.isPassword(visiblePassword))
        assertTrue(StripModeRules.isPassword(webPassword))
        assertFalse(StripModeRules.isPassword(text))
        assertFalse(StripModeRules.isPassword(email))
        // A PIN gets the stand-alone pad, not a number row.
        assertFalse(StripModeRules.isPassword(numberPassword))
        assertTrue(StripModeRules.isPad(numberPassword))
        assertTrue(StripModeRules.isPad(phone))
        assertTrue(StripModeRules.isPad(InputType.TYPE_CLASS_DATETIME))
        assertFalse(StripModeRules.isPad(text))
    }

    @Test fun precedencePanelAutofillWordsUndoChipNumberRowToolbar() {
        fun r(panel: Boolean = false, auto: Boolean = false, words: Boolean = false, chip: Strip.ChipKind? = null, pw: Boolean = true) =
            StripModeRules.resolve(pw, panel, auto, words, chip)
        assertEquals(StripMode.PANEL_HEADER, r(panel = true, auto = true, words = true, chip = Strip.ChipKind.UNDO))
        assertEquals(StripMode.AUTOFILL, r(auto = true, words = true, chip = Strip.ChipKind.UNDO))
        assertEquals(StripMode.SUGGESTIONS, r(words = true, chip = Strip.ChipKind.UNDO))
        assertEquals(StripMode.UNDO, r(chip = Strip.ChipKind.UNDO))
        assertEquals(StripMode.CHIP, r(chip = Strip.ChipKind.MAC))
        assertEquals(StripMode.NUMBER_ROW, r())
        assertEquals(StripMode.TOOLBAR, r(pw = false))
        // Autofill wins over the number row and the toolbar.
        assertEquals(StripMode.AUTOFILL, r(auto = true))
        assertEquals(StripMode.AUTOFILL, r(auto = true, pw = false))
    }

    @Test fun everyCombinationResolvesToTheHighestPresent() {
        // Panel header > autofill > suggestions (typing or next-word) > a swipe's deleted text or a paste's
        // Undo > chip > number row > toolbar; while a finger swipes across Delete, the idle strip under the
        // panel and the logins: the clip (or a paste's Undo), else the number row or the toolbar.
        val chips = listOf(null) + Strip.ChipKind.entries
        for (pw in listOf(false, true)) for (panel in listOf(false, true)) for (auto in listOf(false, true))
            for (words in listOf(false, true)) for (chip in chips) for (swiping in listOf(false, true)) {
                val idle = when (chip) {
                    null, Strip.ChipKind.RESTORE -> if (pw) StripMode.NUMBER_ROW else StripMode.TOOLBAR
                    Strip.ChipKind.UNDO -> StripMode.UNDO
                    else -> StripMode.CHIP
                }
                val expected = when {
                    panel -> StripMode.PANEL_HEADER
                    auto -> StripMode.AUTOFILL
                    swiping -> idle
                    words -> StripMode.SUGGESTIONS
                    chip == Strip.ChipKind.RESTORE -> StripMode.RESTORE
                    chip == Strip.ChipKind.UNDO -> StripMode.UNDO
                    chip != null -> StripMode.CHIP
                    pw -> StripMode.NUMBER_ROW
                    else -> StripMode.TOOLBAR
                }
                val what = "pw=$pw panel=$panel auto=$auto words=$words chip=$chip swiping=$swiping"
                assertEquals(what, expected, StripModeRules.resolve(pw, panel, auto, words, chip, deleteSwiping = swiping))
                // The data-class form agrees.
                val type = if (pw) password else text
                assertEquals(what, expected, mode(type, StripModeRules.State(panelOpen = panel, autofill = auto, words = words, chip = chip, deleteSwiping = swiping)))
            }
    }

    @Test fun aSwipesDeletedTextComesWhereADeletesUndoCame() {
        // After a swipe across Delete: the text it took, plain and centred, over the clip, the number row and
        // the toolbar; under a panel, the logins and words, as a paste's Undo pill is.
        val restore = Strip.ChipKind.RESTORE
        assertEquals(StripMode.RESTORE, mode(text, StripModeRules.State(chip = restore)))
        assertEquals(StripMode.RESTORE, mode(message, StripModeRules.State(chip = restore)))
        assertEquals(StripMode.SUGGESTIONS, mode(text, StripModeRules.State(words = true, chip = restore)))
        assertEquals(StripMode.AUTOFILL, mode(text, StripModeRules.State(autofill = true, chip = restore)))
        assertEquals(StripMode.PANEL_HEADER, mode(text, StripModeRules.State(panelOpen = true, chip = restore)))
        // The paste's Undo stays its own pill.
        assertEquals(StripMode.UNDO, mode(text, StripModeRules.State(chip = Strip.ChipKind.UNDO)))
        // A first letter over it waits for its words, as over Undo; a tap anywhere between the buttons restores.
        assertTrue(StripModeRules.waitsForWords(typed = true, showing = StripMode.RESTORE))
        assertTrue(FirstLetterSwitch.decide(0L, 60L, "h", "he", StripMode.RESTORE) is FirstLetterSwitch.Decision.Show)
    }

    @Test fun aSwipeAcrossDeleteKeepsTheIdleStripUntilTheLift() {
        // rec_undo_chip r18c: after 'you ' (a committed word hid the clip, next-word words showing), Gboard's
        // strip shows the clip chip from 17-72 px of travel to the lift. The service passes the clip on offer
        // ([ClipChipState.chip] with deleteSwiping) and the strip ignores its words.
        val swiping = StripModeRules.State(words = true, chip = Strip.ChipKind.CLIP, deleteSwiping = true)
        assertEquals(StripMode.CHIP, mode(text, swiping))
        assertEquals(StripMode.CHIP, mode(password, swiping))
        // No clip: the toolbar, or a password field's number row; never words.
        assertEquals(StripMode.TOOLBAR, mode(text, StripModeRules.State(words = true, deleteSwiping = true)))
        assertEquals(StripMode.NUMBER_ROW, mode(password, StripModeRules.State(words = true, deleteSwiping = true)))
        // Never an earlier swipe's deleted text.
        assertEquals(StripMode.TOOLBAR, mode(text, StripModeRules.State(chip = Strip.ChipKind.RESTORE, deleteSwiping = true)))
        // An open panel and the logins still come first.
        assertEquals(StripMode.PANEL_HEADER, mode(text, StripModeRules.State(panelOpen = true, chip = Strip.ChipKind.CLIP, deleteSwiping = true)))
        assertEquals(StripMode.AUTOFILL, mode(text, StripModeRules.State(autofill = true, chip = Strip.ChipKind.CLIP, deleteSwiping = true)))
        // The lift ends it: the usual order again.
        assertEquals(StripMode.SUGGESTIONS, mode(text, StripModeRules.State(words = true, chip = Strip.ChipKind.CLIP)))
    }

    @Test fun nextWordPredictionsComeBeforeTheChip() {
        // rec_typing: "helo" deleted back to "teh ", Gboard shows "I | doing | in" with its clip on offer.
        for (chip in listOf(Strip.ChipKind.CLIP, Strip.ChipKind.LINK, Strip.ChipKind.MAC)) {
            assertEquals("$chip", StripMode.SUGGESTIONS, mode(text, StripModeRules.State(words = StripModeRules.hasWords(listOf("I", "doing", "in"), emptyList()), chip = chip)))
            // Nothing predicted there: the chip, not three empty slots.
            assertEquals("$chip", StripMode.CHIP, mode(text, StripModeRules.State(words = StripModeRules.hasWords(listOf("", "", ""), emptyList()), chip = chip)))
            assertEquals("$chip", StripMode.CHIP, mode(password, StripModeRules.State(chip = chip)))
        }
        // An emoji alone counts as a prediction.
        assertEquals(StripMode.SUGGESTIONS, mode(text, StripModeRules.State(words = StripModeRules.hasWords(listOf("", "", ""), listOf("👋")), chip = Strip.ChipKind.MAC)))
    }

    @Test fun aCommittedWordLeavesTheToolbarOrTheNumberRow() {
        // Gboard's "sentence" scene: after "I think it's fine. " the toolbar shows, not the copy (a password
        // field's number row there); the copy offered before the word, also in a password field.
        val s = ClipChipState()
        s.onLocalCopy("Call Anna back", historyOn = true, now = 0L)
        s.onInput()
        val after = mapOf(text to StripMode.TOOLBAR, message to StripMode.TOOLBAR, password to StripMode.NUMBER_ROW)
        for (type in after.keys) {
            val pw = StripModeRules.FieldInfo(type).password
            assertEquals(StripMode.CHIP, mode(type, StripModeRules.State(chip = s.chip(1_000L, password = pw)?.kind)))
        }
        s.onWordCommitted()
        for ((type, expected) in after) {
            val pw = StripModeRules.FieldInfo(type).password
            assertEquals(expected, mode(type, StripModeRules.State(chip = s.chip(1_000L, password = pw)?.kind)))
        }
        // A Mac clip that came before the word goes with it too.
        s.onMacClip("Dinner at 8?", at = 2_000L)
        s.onWordCommitted()
        assertEquals(StripMode.TOOLBAR, mode(text, StripModeRules.State(chip = s.chip(3_000L, password = false)?.kind)))
    }

    // After a delete ------------------------------------------------------------------------------------------

    @Test fun aHeldDeleteThatStopsAfterAWordAndItsSpacePredictsTheNextWord() {
        // rec_delete_hold: Gboard shows "bag | is | and" at "The quick brown |" from the first frames after the lift.
        val settle = DeleteSettle.after("The quick brown ", null)
        assertTrue("$settle", settle is DeleteSettle.Predict)
        assertEquals("brown", (settle as DeleteSettle.Predict).context.previous)
        assertEquals("quick", settle.context.beforePrevious)
        assertFalse(settle.context.sentenceStart)
    }

    @Test fun aHeldDeleteThatStopsRightAfterAWordPredictsTheWordsAfterIt() {
        // r06 rec_delete_hold (light): Gboard held Delete back to "The quick brown|" and showed "bag | is | and"
        // with no word composing.
        val settle = DeleteSettle.after("The quick brown", null, held = true, lastDeleted = ' ')
        assertTrue("$settle", settle is DeleteSettle.Predict)
        settle as DeleteSettle.Predict
        assertTrue(settle.afterWord)
        assertEquals("brown", settle.context.previous)
        assertEquals("quick", settle.context.beforePrevious)
        assertEquals("The", settle.context.third)
        assertFalse(settle.context.sentenceStart)
        // The same at the field end with an empty "after", and before a space.
        assertTrue(DeleteSettle.after("The quick brown", "", held = true, lastDeleted = ' ') is DeleteSettle.Predict)
        assertTrue(DeleteSettle.after("The quick brown", " fox", held = true, lastDeleted = ' ') is DeleteSettle.Predict)
        // A word alone in the field: the words after it.
        assertEquals("Hi", (DeleteSettle.after("Hi", null, held = true, lastDeleted = ' ') as DeleteSettle.Predict).context.previous)
        // After its space, as after a tap.
        assertEquals(false, (DeleteSettle.after("The quick brown ", null, held = true, lastDeleted = ' ') as DeleteSettle.Predict).afterWord)
    }

    @Test fun aHeldDeleteThatStopsOnAWholeWordOrAfterASpaceKeepsTheR7Rules() {
        // Unknown where it stopped: as after a tap.
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick brown", null, held = true))
        // A whole word ends at punctuation or an emoji just as at a space.
        assertTrue(DeleteSettle.after("The quick brown", null, held = true, lastDeleted = ',') is DeleteSettle.Predict)
        assertTrue(DeleteSettle.after("The quick brown", null, held = true, lastDeleted = '\uD83D') is DeleteSettle.Predict)
    }

    @Test fun aHeldDeleteKeepsTheIdleRulesAndTakesUpTokensThatAreNoWords() {
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("", null, held = true, lastDeleted = ' '))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("Hi. ", null, held = true, lastDeleted = ' '))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("Hi.", null, held = true, lastDeleted = ' '))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("The quick bro", "wn", held = true, lastDeleted = ' '))
        // "me@gm" or "abc123" stand for no word: taken up again, as after a tap.
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("me@gm", null, held = true, lastDeleted = ' '))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("abc123", null, held = true, lastDeleted = ' '))
    }

    @Test fun aDeleteThatStopsRightAfterWordCharactersRecomposesTheWord() {
        // A tap: the word is taken up again for its completions.
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick brown", null, held = false))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick bro", null))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick bro", ""))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick bro", " fox"))
        // Inside a word (a word character after the cursor): nothing to take up.
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("The quick bro", "wn"))
    }

    @Test fun anEmptyFieldOrASentenceStartLeavesTheStripIdle() {
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("", null))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("Hi. ", null))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("Line one\n", null))
        // Mid-token there is no next word to predict.
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("me@", null))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("(", null))
        // Before a word: a predicted word would glue onto it.
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("The quick ", "brown"))
    }

    @Test fun aLetterRightWhereAHeldDeleteStoppedTakesTheWordUpAgain() {
        val before = "The quick brown"
        val settle = DeleteSettle.after(before, null, held = true, lastDeleted = ' ') as DeleteSettle.Predict
        val word = HeldDeleteWord()
        word.settled(before.length, settle.context)
        // The strip predicts after "brown" while nothing else happened; a pick puts its space first.
        assertTrue(word.showing(15, 15, composing = false, shown = settle.context))
        // "s" typed there: "brown" is taken up again, so "browns" is composed.
        assertTrue(word.takeForLetter(15, 15))
        assertEquals("brown", TextRules.wordBefore(before))
        assertEquals("browns", TextRules.wordBefore(before) + "s")
        // Once only.
        assertFalse(word.takeForLetter(15, 15))
        assertFalse(word.showing(15, 15, composing = false, shown = settle.context))
    }

    @Test fun aTapOnlyRunFollowsTheTextAsItIsNow() {
        // Taps never show the strip one behind, whatever their last delete took (r7's tap rule).
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick brown", null, held = false, lastDeleted = ' '))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("The quick bro", null, held = false, lastDeleted = 'w'))
        val afterSpace = DeleteSettle.after("The quick brown ", null, held = false, lastDeleted = 'f')
        assertTrue("$afterSpace", afterSpace is DeleteSettle.Predict)
        assertEquals("brown", (afterSpace as DeleteSettle.Predict).context.previous)
        assertFalse(afterSpace.afterWord)
        // A press with one repeat is held; DeleteUndo tells a tap from a hold by its last press.
        val run = DeleteUndo()
        run.record("x", 0L, held = false, cursorBefore = 5)
        run.released(10L)
        run.record("f", 500L, held = false, cursorBefore = 4)
        assertFalse(run.heldPress)
        assertEquals('f', run.lastDeleted)
    }

    /** rec_delete_hold's text: a 4 s hold from its end stops 71 or 72 deletes back (one delete of jitter). */
    private val holdText = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"

    /** Where a held run [deleted] chars long from the end of [holdText] settles. */
    private fun heldBack(deleted: Int): DeleteSettle {
        val cursor = holdText.length - deleted
        return DeleteSettle.after(holdText.substring(0, cursor), null, held = true, lastDeleted = holdText[cursor])
    }

    @Test fun bothStopsOfTheHeldSentenceShowGboardsStripOneBehind() {
        // 71 deleted, "The quick brown |", the last delete took the "f" of "fox": Gboard (r07c and r09, light
        // and dark) shows f | for | fine, the completions of "f" after "The quick brown", nothing composed.
        val f = heldBack(71)
        assertEquals(DeleteSettle.Behind("f", TextRules.typingContext("The quick brown ")), f)
        f as DeleteSettle.Behind
        assertEquals("", f.left)
        assertEquals("brown", f.context.previous)
        assertEquals("quick", f.context.beforePrevious)
        assertEquals("The", f.context.third)
        assertFalse(f.context.sentenceStart)
        // Never the words after "brown" for the text as it stands (r09's eyes | hair | is).
        assertNotEquals(DeleteSettle.after("The quick brown ", null), f)
        // 72 deleted, "The quick brown|", the last delete took the space: Gboard (r06, r07, r08) shows
        // bag | is | and, the words after "brown"; a pick puts its space first, a letter takes "brown" up again.
        val brown = heldBack(72)
        assertTrue("$brown", brown is DeleteSettle.Predict)
        brown as DeleteSettle.Predict
        assertTrue(brown.afterWord)
        assertEquals("brown", brown.context.previous)
        assertEquals("quick", brown.context.beforePrevious)
        assertEquals("The", brown.context.third)
        assertFalse(brown.context.sentenceStart)
    }

    @Test fun aHeldRunThatTookALetterLastCompletesTheWordAsItStood() {
        // "The quick bro|", the "w" last: the completions of "brow" after "The quick", one behind; "bro" is
        // what is left in the field, nothing composed.
        val settle = heldBack(holdText.length - "The quick bro".length)
        assertEquals(DeleteSettle.Behind("brow", TextRules.typingContext("The quick ")), settle)
        settle as DeleteSettle.Behind
        assertEquals("bro", settle.left)
        assertEquals("quick", settle.context.previous)
        // Its first letters, a word alone, at a sentence start, or after an apostrophe: as the word stood.
        assertEquals(DeleteSettle.Behind("br", TextRules.typingContext("The quick ")), DeleteSettle.after("The quick b", null, held = true, lastDeleted = 'r'))
        assertEquals(DeleteSettle.Behind("The", TypingContext.START), DeleteSettle.after("Th", null, held = true, lastDeleted = 'e'))
        assertTrue((DeleteSettle.after("Hi. Th", null, held = true, lastDeleted = 'e') as DeleteSettle.Behind).context.sentenceStart)
        val sentence = DeleteSettle.after("Hi. ", null, held = true, lastDeleted = 'H') as DeleteSettle.Behind
        assertEquals("H", sentence.typed)
        assertEquals("", sentence.left)
        assertTrue(sentence.context.sentenceStart)
        val quoted = DeleteSettle.after("say 'he", null, held = true, lastDeleted = 'y') as DeleteSettle.Behind
        assertEquals("hey", quoted.typed)
        assertEquals("he", quoted.left)
        assertEquals("say", quoted.context.previous)
        // At the field end the same with an empty "after"; before a word character the cursor is inside a
        // word: idle, as after a tap.
        assertEquals(settle, DeleteSettle.after("The quick bro", "", held = true, lastDeleted = 'w'))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("The quick bro", "wn", held = true, lastDeleted = 'x'))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("The quick ", "brown", held = true, lastDeleted = 'f'))
        // A token that is no word on its own: as after a tap.
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("me@gm", null, held = true, lastDeleted = 'a'))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("abc12", null, held = true, lastDeleted = '3'))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("me@", null, held = true, lastDeleted = 'g'))
    }

    @Test fun aHeldRunThatEmptiesTheFieldOrTookASeparatorAfterOneFollowsTheTapRules() {
        // The whole sentence gone: chip or toolbar.
        assertEquals(DeleteSettle.Idle, heldBack(holdText.length))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("", null, held = true, lastDeleted = 'T'))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("", null, held = true, lastDeleted = ' '))
        // A separator after a separator ("Hi. |" after its second space): as after a tap.
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("Hi. ", null, held = true, lastDeleted = ' '))
        assertEquals(DeleteSettle.after("The quick brown ", null), DeleteSettle.after("The quick brown ", null, held = true, lastDeleted = ' '))
    }

    @Test fun everyStopOfTheHoldSettlesOnTheTextBeforeItsLastDelete() {
        // Every stop of the hold, whatever its last delete took: the strip is Gboard's one behind, for the
        // text before the cursor as it stood before the run's last delete ([before] + [gone]).
        for (deleted in 1..holdText.length) {
            val before = holdText.substring(0, holdText.length - deleted)
            val gone = holdText[holdText.length - deleted]
            val stood = before + gone
            when (val settle = heldBack(deleted)) {
                is DeleteSettle.Behind -> {
                    assertTrue("$deleted", TextRules.isWordChar(gone))
                    // The word as it stood, and the words before it; what is left is in the field.
                    assertEquals("$deleted", TextRules.wordBefore(stood), settle.typed)
                    assertEquals("$deleted", TextRules.typingContext(stood.substring(0, stood.length - settle.typed.length)), settle.context)
                    assertTrue("$deleted", before.endsWith(settle.left))
                    assertEquals("$deleted", gone, settle.typed.last())
                }
                is DeleteSettle.Predict -> {
                    // The words after the word the separator followed: what "brown " would predict.
                    assertFalse("$deleted", TextRules.isWordChar(gone))
                    assertTrue("$deleted", settle.afterWord)
                    assertEquals("$deleted", TextRules.typingContext(stood), settle.context)
                }
                DeleteSettle.Recompose -> fail("$deleted: a held run in plain words never recomposes")
                DeleteSettle.Idle -> assertEquals("$deleted", "", before)
            }
        }
    }

    @Test fun aPickFromAFragmentsCompletionsReplacesWhatIsLeftOfTheWord() {
        // "The quick bro|" held back from "brow": "bro" is still in the field, so a pick ("brown") replaces
        // it with its space ("The quick brown "), never goes in after it ("The quick brobrown ").
        val inWord = DeleteSettle.after("The quick bro", null, held = true, lastDeleted = 'w') as DeleteSettle.Behind
        assertEquals("bro", inWord.left)
        assertEquals("The quick brown ", pickBehind("The quick bro", inWord, "brown"))
        // The whole fragment went ("f" of "fox"): nothing is left, the pick goes in at the cursor.
        val gone = DeleteSettle.after("The quick brown ", null, held = true, lastDeleted = 'f') as DeleteSettle.Behind
        assertEquals("", gone.left)
        assertEquals("The quick brown for ", pickBehind("The quick brown ", gone, "for"))
        // A word after an apostrophe: what is left still ends the text before the cursor.
        val quoted = DeleteSettle.after("say 'he", null, held = true, lastDeleted = 'y') as DeleteSettle.Behind
        assertEquals("say 'hey ", pickBehind("say 'he", quoted, "hey"))
    }

    /**
     * The one-behind completions are asked without the words before the fragment: Gboard r23c showed
     * "fo | for | football" (light, 70 deleted) and "f | for | from" (dark, 71) after "The quick brown",
     * though its rec_rollover shows "f | fox | for" there. Only a sentence start stays; Schweizerdeutsch
     * keeps the context. The settle itself still carries the words, for the pick and learning.
     */
    @Test fun aFragmentsCompletionsAreAskedWithoutTheWordsBeforeIt() {
        val fo = DeleteSettle.after("The quick brown f", "", held = true, lastDeleted = 'o')
        assertEquals(heldBack(70), fo)
        fo as DeleteSettle.Behind
        assertEquals("fo", fo.typed)
        assertEquals("brown", fo.context.previous)
        val asked = fo.queryContext(listOf(SuggestionLanguage.EN))
        assertNull(asked.previous)
        assertNull(asked.beforePrevious)
        assertNull(asked.third)
        assertEquals(0, asked.firstOfSentence)
        assertEquals(fo.context.sentenceStart, asked.sentenceStart)
        assertEquals(TypingContext.NONE, asked)
        assertEquals(TypingContext.NONE, (heldBack(71) as DeleteSettle.Behind).queryContext(listOf(SuggestionLanguage.EN, SuggestionLanguage.DE)))
        // Schweizerdeutsch, alone or with another language, asks in the context as it is.
        assertEquals(fo.context, fo.queryContext(listOf(SuggestionLanguage.GSW)))
        assertEquals(fo.context, fo.queryContext(listOf(SuggestionLanguage.EN, SuggestionLanguage.GSW)))
        assertEquals(fo.context, fo.queryContext(listOf(SuggestionLanguage.GSW, SuggestionLanguage.DE)))
        // A sentence start stays one.
        val sentence = DeleteSettle.after("Hi. Th", null, held = true, lastDeleted = 'e') as DeleteSettle.Behind
        assertTrue(sentence.context.sentenceStart)
        assertTrue(sentence.queryContext(listOf(SuggestionLanguage.EN)).sentenceStart)
        assertEquals(TypingContext.START, DeleteSettle.after("Th", null, held = true, lastDeleted = 'e').let { it as DeleteSettle.Behind }.queryContext(listOf(SuggestionLanguage.EN)))
    }

    /** What FrogKeyboardService.pickAfterHeldDelete and onPick leave before the cursor: [DeleteSettle.Behind.left] taken up and replaced. */
    private fun pickBehind(before: String, behind: DeleteSettle.Behind, word: String): String {
        assertTrue(before.endsWith(behind.left))
        return before.substring(0, before.length - behind.left.length) + word + " "
    }

    @Test fun theChipStaysThroughTheHoldThenTheStripSettlesOneBehind() {
        // rec_delete_hold: the clip chip during the whole 4 s hold, then at the lift f | for | fine (71) or
        // bag | is | and (72).
        for (deleted in listOf(71, 72)) {
            val clip = ClipChipState()
            clip.onLocalCopy("Call Anna back", historyOn = true, now = 0L)
            clip.onNewField(80_000L)
            var cursor = holdText.length
            var t = 80_000L
            while (cursor > holdText.length - deleted) {
                clip.deleteUndo.record(holdText.substring(cursor - 1, cursor), t, held = cursor < holdText.length, cursorBefore = cursor)
                cursor--
                t += 50L
                // Words never show during the hold: the strip keeps the chip.
                val chip = clip.chip(t, password = false, selStart = cursor, selEnd = cursor)?.kind
                assertEquals(StripMode.CHIP, mode(text, StripModeRules.State(chip = chip)))
            }
            clip.deleteUndo.released(t)
            val settle = DeleteSettle.after(holdText.substring(0, cursor), null, held = clip.deleteUndo.heldPress, lastDeleted = clip.deleteUndo.lastDeleted)
            assertEquals(heldBack(deleted), settle)
            if (deleted == 71) {
                assertEquals(DeleteSettle.Behind("f", TextRules.typingContext("The quick brown ")), settle)
                val word = HeldDeleteWord()
                word.settled(cursor, settle as DeleteSettle.Behind)
                assertEquals(settle, word.behindAt(cursor, cursor, composing = false))
            } else {
                assertEquals("brown", (settle as DeleteSettle.Predict).context.previous)
            }
            // The words take the strip; the chip waits behind them, nothing composes.
            val chip = clip.chip(t + 600, password = false, selStart = cursor, selEnd = cursor)?.kind
            assertEquals(Strip.ChipKind.CLIP, chip)
            assertEquals(StripMode.SUGGESTIONS, mode(text, StripModeRules.State(words = true, chip = chip)))
        }
        // A fragment's completions are computed like a first letter's: the chip stays until they come.
        assertEquals(
            StripModeRules.Words.Hold,
            StripModeRules.planWords("f", typed = true, showing = StripMode.CHIP, settling = false, ready = { null as String? }),
        )
    }

    @Test fun aFragmentsCompletionsEndWithAnyMoveAndNeverPutASpaceFirst() {
        val behind = DeleteSettle.Behind("f", TextRules.typingContext("The quick brown "))
        val word = HeldDeleteWord()
        word.settled(16, behind)
        // A pick from these completions goes in at the cursor: no space before it.
        assertFalse(word.showing(16, 16, composing = false, shown = null))
        assertEquals(behind, word.behindAt(16, 16, composing = false))
        // A letter typed there starts a new word: there is no word before the cursor to take up.
        assertTrue(word.takeForLetter(16, 16))
        assertEquals("", TextRules.wordBefore("The quick brown "))
        assertNull(word.behindAt(16, 16, composing = false))
        // Inside a word a letter takes up what is left ("bro" + "w" composes "brow").
        word.settled(13, DeleteSettle.Behind("brow", TextRules.typingContext("The quick ")))
        assertTrue(word.takeForLetter(13, 13))
        assertEquals("brow", TextRules.wordBefore("The quick bro") + "w")
        // A Delete tap (the cursor moved), a word composing or a selection ends it.
        word.settled(16, behind)
        assertNull(word.behindAt(15, 15, composing = false))
        assertNull(word.behindAt(16, 16, composing = false))
        word.settled(16, behind)
        assertNull(word.behindAt(16, 16, composing = true))
        word.settled(16, behind)
        assertNull(word.behindAt(14, 16, composing = false))
        // After a whole word the r7 state is unchanged, and the two never mix.
        val context = TextRules.typingContext("The quick brown")
        word.settled(15, context)
        assertNull(word.behindAt(15, 15, composing = false))
        assertTrue(word.showing(15, 15, composing = false, shown = context))
    }

    @Test fun anythingElseEndsTheHeldDeletesWord() {
        val context = TextRules.typingContext("The quick brown")
        val word = HeldDeleteWord()
        // A cursor moved elsewhere (a tap, a Delete tap that took the "n"): a letter starts a new word.
        word.settled(15, context)
        assertFalse(word.takeForLetter(14, 14))
        word.settled(15, context)
        assertFalse(word.takeForLetter(15, 16))
        // The strip moved on: a word composing, another cursor, or another context (Space typed, a pick).
        word.settled(15, context)
        assertFalse(word.showing(15, 15, composing = true, shown = context))
        assertEquals(-1, word.cursor)
        word.settled(15, context)
        assertFalse(word.showing(16, 16, composing = false, shown = context))
        word.settled(15, context)
        assertFalse(word.showing(15, 15, composing = false, shown = context.copy()))
        word.settled(15, context)
        assertFalse(word.showing(15, 15, composing = false, shown = null))
        // A new field.
        word.settled(15, context)
        word.clear()
        assertFalse(word.takeForLetter(15, 15))
    }

    // A held Delete on the typing rig ---------------------------------------------------------------------

    /** rec_delete_hold on the rig: Delete held [deleted] times from the end of [holdText], then let go. */
    private fun heldRig(deleted: Int): TypingRig {
        val rig = TypingRig(FakeEditor(holdText))
        rig.holdDelete(deleted)
        rig.releaseDelete()
        assertEquals(holdText.substring(0, holdText.length - deleted), rig.editor.text.toString())
        // Nothing composed and nothing underlined at the end of a hold.
        assertEquals("", rig.editor.composingText)
        return rig
    }

    /** No report the editor owes shows a composing region: no frame with an underline. */
    private fun assertNoUnderline(rig: TypingRig) {
        for (r in rig.editor.reports) assertEquals(-1, r[4])
    }

    @Test fun rigAWordEndThenAPickPutsItsSpaceFirst() {
        val rig = heldRig(72)
        assertEquals("", rig.stripAsks)
        assertEquals("brown", rig.stripContext?.previous)
        rig.pick("bag")
        assertNoUnderline(rig)
        rig.deliverAll()
        assertEquals("The quick brown bag ", rig.editor.text.toString())
        assertEquals("bag", rig.nextWordContext?.previous)
        assertEquals("brown", rig.nextWordContext?.beforePrevious)
    }

    @Test fun rigAWordEndThenALetterTakesTheWordUpAgain() {
        val rig = heldRig(72)
        rig.letter('s')
        rig.deliverAll()
        assertEquals("The quick browns", rig.editor.text.toString())
        assertEquals("browns", rig.editor.composingText)
        assertEquals("browns", rig.stripAsks)
    }

    @Test fun rigAWordEndThenADeleteTapFollowsTheTap() {
        val rig = heldRig(72)
        rig.delete()
        rig.releaseDelete()
        assertEquals("The quick brow", rig.editor.text.toString())
        assertEquals(DeleteSettle.Recompose, rig.settle)
        assertEquals("brow", rig.editor.composingText)
        assertEquals("brow", rig.stripAsks)
    }

    @Test fun rigAWordEndThenSpacePredictsAfterTheWord() {
        val rig = heldRig(72)
        rig.space()
        rig.deliverAll()
        assertEquals("The quick brown ", rig.editor.text.toString())
        assertEquals("", rig.stripAsks)
        assertEquals("brown", rig.stripContext?.previous)
        // The held state is over: a pick now goes in after the space, with no space before it.
        rig.pick("bag")
        rig.deliverAll()
        assertEquals("The quick brown bag ", rig.editor.text.toString())
    }

    @Test fun rigAtTheFStopAPickGoesInAtTheCursorAndALetterStartsANewWord() {
        // 71 deleted: the completions of the "f" already gone, nothing composed, nothing underlined.
        val picked = heldRig(71)
        assertEquals(DeleteSettle.Behind("f", TextRules.typingContext("The quick brown ")), picked.settle)
        assertEquals("f", picked.stripAsks)
        assertEquals("brown", picked.stripContext?.previous)
        picked.pick("for")
        assertNoUnderline(picked)
        picked.deliverAll()
        assertEquals("The quick brown for ", picked.editor.text.toString())
        assertEquals("for", picked.nextWordContext?.previous)
        assertEquals("brown", picked.nextWordContext?.beforePrevious)
        // A letter there starts a new word: nothing is left of the "f" to take up.
        val typed = heldRig(71)
        typed.letter('x')
        typed.deliverAll()
        assertEquals("The quick brown x", typed.editor.text.toString())
        assertEquals("x", typed.editor.composingText)
        assertEquals("x", typed.stripAsks)
        assertEquals("brown", typed.stripContext?.previous)
    }

    @Test fun aPickFromAHeldDeletesFragmentIsLearnedAsACompletionEvenWithNothingLeft() {
        // 71 deleted: "for" completes the "f" already gone, so it is not learned as a next-word pick.
        val gone = heldRig(71)
        gone.pick("for")
        assertEquals(listOf(TypingRig.Learned("for", 1, picked = false)), gone.learned)
        // "brow" with "bro" left: the same, and "brow" itself picked as it stood is kept.
        val left = heldRig(holdText.length - "The quick bro".length)
        left.pick("brown")
        assertEquals(listOf(TypingRig.Learned("brown", 1, picked = false)), left.learned)
        val verbatim = heldRig(71)
        verbatim.pick("f")
        assertEquals(listOf(TypingRig.Learned("f", UserHistory.EXPLICIT, picked = false)), verbatim.learned)
        // A next-word prediction after the word a run stopped right after still counts as picked.
        val after = heldRig(72)
        after.pick("bag")
        assertEquals(listOf(TypingRig.Learned("bag", 1, picked = true)), after.learned)
    }

    @Test fun pickLearningFollowsWhatTheStripCompleted() {
        assertEquals(1, StripModeRules.pickWeight("f", "for"))
        assertEquals(UserHistory.EXPLICIT, StripModeRules.pickWeight("brow", "brow"))
        assertEquals(1, StripModeRules.pickWeight("", "the"))
        assertFalse(StripModeRules.pickIsPrediction("f"))
        assertTrue(StripModeRules.pickIsPrediction(""))
    }

    @Test fun rigAfterTheSpaceADeleteTapOrSpaceFollowsTheText() {
        val tapped = heldRig(71)
        tapped.delete()
        tapped.releaseDelete()
        assertEquals("The quick brown", tapped.editor.text.toString())
        assertEquals("brown", tapped.editor.composingText)
        val spaced = heldRig(71)
        spaced.space()
        spaced.deliverAll()
        assertEquals("The quick brown  ", spaced.editor.text.toString())
        assertEquals("", spaced.editor.composingText)
    }

    @Test fun rigInsideAWordThenAPickReplacesWhatIsLeftWithNoUnderline() {
        val rig = heldRig(holdText.length - "The quick bro".length)
        assertEquals(DeleteSettle.Behind("brow", TextRules.typingContext("The quick ")), rig.settle)
        assertEquals("brow", rig.stripAsks)
        assertEquals("quick", rig.stripContext?.previous)
        rig.pick("brown")
        assertNoUnderline(rig)
        rig.deliverAll()
        assertEquals("The quick brown ", rig.editor.text.toString())
        assertEquals("", rig.editor.composingText)
        assertEquals("brown", rig.nextWordContext?.previous)
        assertEquals("quick", rig.nextWordContext?.beforePrevious)
    }

    @Test fun rigInsideAWordThenALetterDeleteOrSpaceFollowsTheText() {
        val typed = heldRig(holdText.length - "The quick bro".length)
        typed.letter('w')
        typed.deliverAll()
        assertEquals("The quick brow", typed.editor.text.toString())
        assertEquals("brow", typed.editor.composingText)
        val tapped = heldRig(holdText.length - "The quick bro".length)
        tapped.delete()
        tapped.releaseDelete()
        assertEquals("The quick br", tapped.editor.text.toString())
        assertEquals("br", tapped.stripAsks)
        val spaced = heldRig(holdText.length - "The quick bro".length)
        spaced.space()
        spaced.deliverAll()
        assertEquals("The quick bro ", spaced.editor.text.toString())
        assertEquals("", spaced.stripAsks)
        assertEquals("bro", spaced.stripContext?.previous)
    }

    @Test fun rigSpaceOrAMarkEndsTheHeldStripBeforeTheEditorReportsIt() {
        // The strip is rebuilt in the next frame, before the editor's report of the key: the fragment's
        // completions must already be gone, and a pick must not take up what is left of a word no longer last.
        val fragment = holdText.length - "The quick bro".length
        val spaced = heldRig(fragment)
        spaced.space()
        assertTrue(spaced.editor.reports.isNotEmpty())
        assertEquals("", spaced.stripAsks)
        assertEquals("bro", spaced.stripContext?.previous)
        spaced.pick("brown")
        spaced.deliverAll()
        assertEquals("The quick bro brown ", spaced.editor.text.toString())
        val marked = heldRig(fragment)
        marked.symbol(",")
        assertTrue(marked.editor.reports.isNotEmpty())
        assertNull(marked.stripAsks)
        marked.deliverAll()
        assertEquals("The quick bro,", marked.editor.text.toString())
        // At a word's end: after a mark the words after it go, and with them the space before a pick.
        val ended = heldRig(72)
        ended.symbol(",")
        assertNull(ended.stripAsks)
        assertEquals(-1, ended.heldWord.cursor)
        // A Delete tap ends it at its press, before its own release settles the strip again.
        val tapped = heldRig(fragment)
        tapped.delete()
        assertNotEquals("brow", tapped.stripAsks)
        assertEquals(-1, tapped.heldWord.cursor)
        // The same at the "f" stop: Space, a mark or a Delete press ends the completions of the "f" at once.
        for (key in listOf<(TypingRig) -> Unit>({ it.space() }, { it.symbol(",") }, { it.delete() })) {
            val f = heldRig(71)
            key(f)
            assertNotEquals("f", f.stripAsks)
            assertEquals(-1, f.heldWord.cursor)
        }
    }

    @Test fun rigAHoldThatEmptiesTheFieldLeavesTheStripIdle() {
        val rig = heldRig(holdText.length)
        assertEquals(DeleteSettle.Idle, rig.settle)
        assertNull(rig.stripAsks)
        rig.pick("The")
        rig.deliverAll()
        assertEquals("The ", rig.editor.text.toString())
    }

    @Test fun theStripSettlesAtTheLiftOnlyOnceTheEditorReportedTheLastDelete() {
        // A held run's last report arrived during the hold: the strip settles as the key goes up.
        assertEquals(DeleteSettle.Wait.NONE, DeleteSettle.waitAtRelease(tracking = true, expectedStart = 16, expectedEnd = 16, selStart = 16, selEnd = 16))
        // A tap deletes at the lift: its report is still on its way, so the strip settles when it comes.
        assertEquals(DeleteSettle.Wait.REPORT, DeleteSettle.waitAtRelease(tracking = true, expectedStart = 15, expectedEnd = 15, selStart = 16, selEnd = 16))
    }

    @Test fun anUntrackedDeleteSettlesOnItsReportOrOnceTheEditorIsQuiet() {
        // After key events the keyboard did not follow (no text from the editor, or a cleared mirror),
        // nothing says whether a report is still coming: the next one settles the strip, and when none
        // comes in time the last report (from the hold) is where the deletes left the cursor. A later
        // report, a tap elsewhere, never settles it.
        assertEquals(DeleteSettle.Wait.REPORT_OR_QUIET, DeleteSettle.waitAtRelease(tracking = false, expectedStart = -1, expectedEnd = -1, selStart = 16, selEnd = 16))
        assertTrue(DeleteSettle.QUIET_MS in 50L..200L)
    }

    // Words for a rebuild -----------------------------------------------------------------------------------

    @Test fun onlyAWordTypedOverAnotherStateWaitsForItsWords() {
        val replacedByWords = setOf(StripMode.CHIP, StripMode.UNDO, StripMode.RESTORE, StripMode.NUMBER_ROW, StripMode.TOOLBAR, StripMode.EMPTY)
        for (m in StripMode.entries) {
            // Suggestions stay until the new ones come; a panel header or logins are never covered by words.
            assertEquals("$m", m in replacedByWords, StripModeRules.waitsForWords(typed = true, showing = m))
            // Next-word predictions never hold: the strip keeps its words until they come.
            assertFalse("$m", StripModeRules.waitsForWords(typed = false, showing = m))
        }
    }

    private class NoHistory : SuggestionEngine.HistoryStore {
        override fun load() = UserHistory()
        override fun save(history: UserHistory) {}
    }

    /**
     * A suggestion engine as the strip uses it, that answers only when told to ([answer]) and fails the
     * test if anything awaits it: the strip's rebuild runs on the main thread and must never block.
     */
    /** Words that come only when [answer] is called; the strip's rebuild sees it only as a [StripModeRules.WordSource]. */
    private class SlowEngine : StripModeRules.WordSource<String, String> {
        private val answers = HashMap<String, String>()
        private val asked = ArrayList<Pair<String, (String) -> Unit>>()
        val requests = ArrayList<String>()
        override fun latest(query: String): String? = answers[query]
        override fun answers(answer: String, query: String) = answer == "$query-words"
        override fun request(query: String, onAnswer: (String) -> Unit) {
            requests += query
            asked += query to onAnswer
        }
        fun answer() {
            val pending = ArrayList(asked)
            asked.clear()
            for ((q, cb) in pending) {
                answers[q] = "$q-words"
                cb(answers.getValue(q))
            }
        }
    }

    @Test fun aFirstLetterOverUndoKeepsUndoUntilItsWordsComeThenShowsThemInOneFrame() {
        // rec_typing frame 73: 'w' typed while the strip showed Undo. r7 awaited the words for 12 ms on the
        // main thread; now the rebuild never waits: the strip keeps Undo (Hold), the words are asked for,
        // and their answer finishes the rebuild (Ready), so Undo goes straight to the words.
        val engine = SlowEngine()
        val frames = ArrayList<StripMode>()
        var showing = mode(text, StripModeRules.State(chip = Strip.ChipKind.UNDO))
        fun rebuild(arrived: String? = null) {
            val words = StripModeRules.wordsFor("w", typed = true, showing = showing, settling = false, gaveUp = false, arrived = arrived, source = engine) { rebuild(it) }
            // Held: nothing applied, the strip shows what it showed.
            if (words != StripModeRules.Words.Hold) {
                // 'w' ended the Undo; the clip on offer waits behind the words.
                showing = mode(text, StripModeRules.State(words = words is StripModeRules.Words.Ready, chip = Strip.ChipKind.CLIP))
            }
            frames += showing
        }
        rebuild()
        assertEquals(listOf(StripMode.UNDO), frames)
        assertEquals(listOf("w"), engine.requests)
        engine.answer()
        assertEquals(listOf(StripMode.UNDO, StripMode.SUGGESTIONS), frames)
        // Ready: nothing more is asked.
        assertEquals(listOf("w"), engine.requests)
    }

    @Test fun wordsForAsksOnlyWhenTheWordsAreNotIn() {
        val engine = SlowEngine()
        fun run(query: String?, arrived: String? = null) =
            StripModeRules.wordsFor(query, typed = true, showing = StripMode.SUGGESTIONS, settling = false, gaveUp = false, arrived = arrived, source = engine) {}
        assertEquals(StripModeRules.Words.None, run(null))
        assertEquals(StripModeRules.Words.Pending, run("a"))
        assertEquals(listOf("a"), engine.requests)
        // An answer that arrived for another question is not used.
        assertEquals(StripModeRules.Words.Pending, run("b", arrived = "a-words"))
        assertEquals(StripModeRules.Words.Ready("b-words"), run("b", arrived = "b-words"))
        assertEquals(listOf("a", "b"), engine.requests)
    }

    @Test fun theStripsRebuildHasNoPathThatWaitsForWords() {
        // The rebuild gets its words only through StripModeRules.wordsFor and its WordSource, which has no
        // way to wait; this guards against a wait coming back into rebuildStrip or the code around it.
        val src = java.io.File("src/main/java/xyz/beffa/frog/companion/keyboard/FrogKeyboardService.kt").readText()
        fun body(start: String): String {
            val i = src.indexOf(start)
            assertTrue("$start not found", i >= 0)
            var depth = 0
            val from = src.indexOf('{', i)
            var j = from
            while (true) {
                when (src[j]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) return src.substring(from, j + 1)
                }
                j++
            }
        }
        val wait = Regex("\\bawait\\w*\\(")
        for (part in listOf("private fun rebuildStrip(", "private val stripWords = object", "private fun onStripAnswer(", "private val wordsCap = Runnable")) {
            assertFalse("$part waits for words", wait.containsMatchIn(body(part)))
        }
        assertTrue(body("private fun rebuildStrip(").contains("StripModeRules.wordsFor("))
        assertFalse(src.contains("WORDS_WAIT_MS"))
    }

    @Test fun nextWordsArePendingWhileTheStripKeepsItsWords() {
        // After Space the next words are asked for; the strip keeps the words it shows (never empty).
        val engine = SlowEngine()
        val first = StripModeRules.planWords("", typed = false, showing = StripMode.SUGGESTIONS, settling = false) { engine.latest(it) }
        assertEquals(StripModeRules.Words.Pending, first)
        engine.request("") {}
        engine.answer()
        assertEquals(StripModeRules.Words.Ready("-words"), StripModeRules.planWords("", typed = false, showing = StripMode.SUGGESTIONS, settling = false) { engine.latest(it) })
    }

    @Test fun theRebuildNeverAwaitsWords() {
        // A real engine whose predictor takes 200 ms: the plan comes back at once, whatever the strip shows.
        val worker = Executors.newSingleThreadExecutor()
        val slow = object : SuggestionEngine.Predictor {
            override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): WordPredictor.Result {
                Thread.sleep(200)
                return WordPredictor.Result(typed, listOf("${typed}ay"), null, false, emptyList())
            }
            override fun predict(context: TypingContext, limit: Int): List<String> = emptyList()
            override fun noteCommitted(word: String) {}
        }
        val engine = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = NoHistory(),
            deliver = Executor { it.run() },
            worker = worker,
            newPredictor = { _, _, _ -> slow },
        )
        engine.prepare(listOf("en"), KeyLayout.QWERTY)
        worker.submit {}.get(10, TimeUnit.SECONDS)
        val q = SuggestionEngine.Query("w", TypingContext.NONE, listOf("en"), KeyLayout.QWERTY, autoCorrect = true)
        for (m in StripMode.entries) {
            val started = System.nanoTime()
            val words = StripModeRules.planWords(q, typed = true, showing = m, settling = false) { engine.latest(it) }
            assertTrue("$m: ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 50_000_000L)
            assertTrue("$m $words", words == StripModeRules.Words.Hold || words == StripModeRules.Words.Pending)
        }
        var got: SuggestionEngine.Answer? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        engine.request(q) {
            got = it
            latch.countDown()
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(StripModeRules.Words.Ready(got!!), StripModeRules.planWords(q, typed = true, showing = StripMode.UNDO, settling = false) { engine.latest(it) })
        engine.close()
        assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
    }

    /** [StripModeRules.planWords] with a fixed [ready] answer. */
    private class Plan(val ready: String? = null) {
        fun run(query: String? = "q", typed: Boolean = true, showing: StripMode = StripMode.TOOLBAR, settling: Boolean = false, gaveUp: Boolean = false) =
            StripModeRules.planWords(query, typed, showing, settling, gaveUp) { ready }
    }

    @Test fun planWordsWithNoQueryAppliesTheStateWithoutAsking() {
        val p = Plan(ready = "words")
        assertEquals(StripModeRules.Words.None, p.run(query = null))
        assertEquals(StripModeRules.Words.None, p.run(query = null, settling = true))
    }

    @Test fun planWordsUsesAReadyAnswerAtOnce() {
        val p = Plan(ready = "words")
        for (settling in listOf(false, true)) for (m in StripMode.entries) {
            assertEquals("$m $settling", StripModeRules.Words.Ready("words"), p.run(showing = m, settling = settling))
        }
    }

    @Test fun planWordsHoldsOnlyForAWordTypedOverAnotherStateUntilItGivesUp() {
        for (m in StripMode.entries) {
            val p = Plan()
            val holds = StripModeRules.waitsForWords(typed = true, showing = m)
            assertEquals("$m", if (holds) StripModeRules.Words.Hold else StripModeRules.Words.Pending, p.run(showing = m))
            // Next-word predictions never hold.
            assertEquals("$m", StripModeRules.Words.Pending, p.run(typed = false, showing = m))
            // After SETTLE_MS the state shows without them; they follow (requested).
            assertEquals("$m", StripModeRules.Words.Pending, p.run(showing = m, gaveUp = true))
        }
    }

    @Test fun planWordsHoldsADragUntilItsWordsArriveOrTheCap() {
        // rec_accent_cursor: the lift's rebuild has no words yet, so the held words stay.
        val f = StripFreeze()
        f.dragStart(StripMode.SUGGESTIONS)
        assertTrue(f.dragEnd())
        val afterDrag = StripModeRules.State(chip = Strip.ChipKind.CLIP)
        val frames = ArrayList<StripMode>()
        fun rebuild(ready: String?): StripModeRules.Words<String> {
            val w = Plan(ready = ready).run(typed = false, showing = shown(f, afterDrag), settling = f.hold == StripHold.SETTLING)
            // Hold applies nothing; anything else applies the new state and ends the hold in that frame.
            if (w != StripModeRules.Words.Hold) f.settle()
            frames += shown(f, afterDrag.copy(words = w is StripModeRules.Words.Ready))
            return w
        }
        assertEquals(StripModeRules.Words.Hold, rebuild(ready = null))
        assertEquals(StripHold.SETTLING, f.hold)
        // The words arrive (onStripAnswer): that rebuild applies them and ends the hold.
        assertEquals(StripModeRules.Words.Ready("words"), rebuild(ready = "words"))
        assertEquals(listOf(StripMode.SUGGESTIONS, StripMode.SUGGESTIONS), frames)
        assertTrue(f.live)

        // The cap: stripSettle ends the hold first, so its rebuild applies the new state without words...
        val g = StripFreeze()
        g.dragStart(StripMode.SUGGESTIONS)
        g.dragEnd()
        assertEquals(StripModeRules.Words.Hold, Plan().run(typed = false, showing = StripMode.SUGGESTIONS, settling = g.hold == StripHold.SETTLING))
        assertEquals(StripMode.SUGGESTIONS, mode(text, afterDrag.copy(hold = g.hold, held = g.held)))
        assertTrue(g.settle())
        assertEquals(StripModeRules.Words.Pending, Plan().run(typed = false, showing = StripMode.SUGGESTIONS, settling = g.hold == StripHold.SETTLING))
        assertEquals(StripMode.CHIP, mode(text, afterDrag.copy(hold = g.hold, held = g.held)))
        // ...and the late words replace the chip when they come (showAnswer), with no empty frame between.
        assertEquals(StripMode.SUGGESTIONS, mode(text, afterDrag.copy(words = true, hold = g.hold, held = g.held)))
    }

    @Test fun passwordFieldsHideTheSideButtonsButPanelsKeepTheirBack() {
        assertFalse(StripModeRules.showsSideButtons(StripMode.NUMBER_ROW, password = true))
        assertFalse(StripModeRules.showsSideButtons(StripMode.CHIP, password = true))
        assertFalse(StripModeRules.showsSideButtons(StripMode.AUTOFILL, password = true))
        assertTrue(StripModeRules.showsSideButtons(StripMode.PANEL_HEADER, password = true))
        assertTrue(StripModeRules.showsSideButtons(StripMode.TOOLBAR, password = false))
        assertTrue(StripModeRules.showsSideButtons(StripMode.CHIP, password = false))
    }

    @Test fun padsCollapseTheStripEvenWithAClipOnOfferButNotForALogin() {
        assertTrue(StripModeRules.collapses(mode(number), pad = true))
        // Gboard's rest_number and rest_phone show nothing while its clip is offered everywhere else.
        assertTrue(StripModeRules.collapses(mode(number, clip), pad = true))
        assertTrue(StripModeRules.collapses(mode(phone, clip), pad = true))
        assertTrue(StripModeRules.collapses(mode(phone, StripModeRules.State(chip = Strip.ChipKind.MAC)), pad = true))
        assertFalse(StripModeRules.collapses(mode(phone, autofill), pad = true))
        assertFalse(StripModeRules.collapses(mode(number, both), pad = true))
        assertFalse(StripModeRules.collapses(StripMode.PANEL_HEADER, pad = true))
        assertFalse(StripModeRules.collapses(mode(text), pad = false))
        assertFalse(StripModeRules.collapses(mode(text, clip), pad = false))
    }

    @Test fun passwordFieldsShowTheMaskedChipOverTheNumberRow() {
        assertEquals(StripMode.CHIP, mode(password, clip))
        assertEquals(StripMode.CHIP, mode(webPassword, StripModeRules.State(chip = Strip.ChipKind.MAC)))
        assertEquals(StripMode.NUMBER_ROW, mode(password))
        // A login from the password manager wins over the clip.
        assertEquals(StripMode.AUTOFILL, mode(password, both))
    }

    @Test fun suggestionsHideTheChipAndItComesBackWhenTheStripIsIdle() {
        // "i think its fine. " in Gboard's dark run: the chip, suggestions while typing, the chip again.
        assertEquals(StripMode.CHIP, mode(message, clip))
        assertEquals(StripMode.SUGGESTIONS, mode(message, clip.copy(words = true)))
        assertEquals(StripMode.CHIP, mode(message, clip.copy(words = false)))
        // An Undo chip shows instead of the clip.
        assertEquals(StripMode.UNDO, mode(text, StripModeRules.State(chip = Strip.ChipKind.UNDO)))
    }

    // Space-bar cursor drag ------------------------------------------------------------------------------------

    /** What the strip draws for the live state [live] while [f] holds it. */
    private fun shown(f: StripFreeze, live: StripModeRules.State = StripModeRules.State()) =
        mode(text, live.copy(hold = f.hold, held = f.held))

    @Test fun aCursorDragHoldsTheWordsThenSwitchesInOneStep() {
        val f = StripFreeze()
        // rec_accent_cursor: "é | eat | everything" when the space bar becomes a trackpad.
        val typing = StripModeRules.State(words = true)
        f.dragStart(mode(text, typing))
        assertEquals(StripHold.FROZEN, f.hold)
        assertFalse(f.live)
        // The drag finished the word: live, the strip would be the clip chip, but it keeps the words.
        val afterDrag = StripModeRules.State(chip = Strip.ChipKind.CLIP)
        assertEquals(StripMode.SUGGESTIONS, shown(f, afterDrag))
        // A second start while frozen keeps what the strip showed first.
        f.dragStart(StripMode.TOOLBAR)
        assertEquals(StripMode.SUGGESTIONS, f.held)
        // The lift: the strip is rebuilt now and still shows the words until the new state is applied...
        assertTrue(f.dragEnd())
        assertEquals(StripHold.SETTLING, f.hold)
        assertEquals(StripMode.SUGGESTIONS, shown(f, afterDrag))
        assertFalse(f.dragEnd())
        // ...then goes straight to the chip, as Gboard does (4.168 s words, 4.197 s chip): no empty frame.
        assertTrue(f.settle())
        assertTrue(f.live)
        assertEquals(StripMode.CHIP, shown(f, afterDrag))
        assertFalse(f.settle())
    }

    @Test fun theDragEndSequenceGoesFromHeldToNewWithNothingBetween() {
        // Every frame from the drag start to after the lift, for each content held and each new state.
        val held = listOf(StripMode.SUGGESTIONS, StripMode.CHIP, StripMode.UNDO, StripMode.NUMBER_ROW, StripMode.TOOLBAR)
        val after = listOf(
            StripModeRules.State(),
            StripModeRules.State(words = true),
            StripModeRules.State(chip = Strip.ChipKind.CLIP),
            StripModeRules.State(chip = Strip.ChipKind.MAC),
            StripModeRules.State(chip = Strip.ChipKind.UNDO),
        )
        for (h in held) for (a in after) for (type in listOf(text, password)) {
            val f = StripFreeze()
            f.dragStart(h)
            val frames = ArrayList<StripMode>()
            frames += mode(type, a.copy(hold = f.hold, held = f.held))
            f.dragEnd()
            // The rebuild waits for words still being computed: the held content stays.
            frames += mode(type, a.copy(hold = f.hold, held = f.held))
            f.settle()
            frames += mode(type, a.copy(hold = f.hold, held = f.held))
            val live = mode(type, a)
            assertEquals("held $h then $a", listOf(h, h, live), frames)
        }
    }

    @Test fun aHoldNeverShowsAnEmptyStrip() {
        val inputs = listOf(
            StripModeRules.State(),
            StripModeRules.State(words = true),
            StripModeRules.State(chip = Strip.ChipKind.CLIP),
            StripModeRules.State(chip = Strip.ChipKind.UNDO),
        )
        for (hold in listOf(StripHold.FROZEN, StripHold.SETTLING)) for (h in StripMode.entries) for (i in inputs) {
            val m = mode(text, i.copy(hold = hold, held = h))
            assertTrue("$hold $h with $i", m != StripMode.EMPTY)
            // Real content is held as it was; what cannot be held resolves live.
            val expected = if (h == StripMode.EMPTY || h == StripMode.PANEL_HEADER || h == StripMode.AUTOFILL) mode(text, i) else h
            assertEquals("$hold $h with $i", expected, m)
        }
        // An open panel and a password manager's logins are never held back.
        assertEquals(StripMode.PANEL_HEADER, mode(text, StripModeRules.State(panelOpen = true, hold = StripHold.FROZEN, held = StripMode.SUGGESTIONS)))
        assertEquals(StripMode.AUTOFILL, mode(text, StripModeRules.State(autofill = true, hold = StripHold.SETTLING, held = StripMode.CHIP)))
    }

    @Test fun noTransitionEverResolvesToEmpty() {
        val chips = listOf(null) + Strip.ChipKind.entries
        for (pw in listOf(false, true)) for (panel in listOf(false, true)) for (auto in listOf(false, true))
            for (words in listOf(false, true)) for (chip in chips) for (hold in StripHold.entries) for (held in StripMode.entries) {
                val m = StripModeRules.resolve(pw, panel, auto, words, chip, hold, held)
                assertTrue("pw=$pw panel=$panel auto=$auto words=$words chip=$chip $hold $held", m != StripMode.EMPTY)
            }
    }

    @Test fun aSecondDragWhileSettlingKeepsTheWords() {
        val f = StripFreeze()
        f.dragStart(StripMode.SUGGESTIONS)
        f.dragEnd()
        // While the strip still waits for the new words, a quick second drag keeps the first one's.
        f.dragStart(shown(f))
        assertEquals(StripHold.FROZEN, f.hold)
        assertEquals(StripMode.SUGGESTIONS, shown(f))
        assertTrue(f.dragEnd())
        assertTrue(f.settle())
        // Live again: the next drag holds what the strip shows then.
        f.dragStart(StripMode.CHIP)
        assertEquals(StripMode.CHIP, f.held)
    }

    @Test fun aNewFieldDropsTheHold() {
        val f = StripFreeze()
        assertFalse(f.reset())
        f.dragStart(StripMode.SUGGESTIONS)
        assertTrue(f.reset())
        assertTrue(f.live)
        f.dragStart(StripMode.CHIP)
        f.dragEnd()
        assertTrue(f.reset())
        assertFalse(f.settle())
    }

    @Test fun theWaitAfterADragIsCapped() {
        // Gboard switches in one frame; words slower than this are not waited for.
        assertTrue(StripModeRules.SETTLE_MS in 1L..150L)
    }

    @Test fun deleteUndoNeverInPasswordsOrPads() {
        assertTrue(StripModeRules.deleteUndoAllowed(text))
        assertTrue(StripModeRules.deleteUndoAllowed(message))
        assertFalse(StripModeRules.deleteUndoAllowed(password))
        assertFalse(StripModeRules.deleteUndoAllowed(webPassword))
        assertFalse(StripModeRules.deleteUndoAllowed(numberPassword))
        assertFalse(StripModeRules.deleteUndoAllowed(phone))
        // So the pads, which collapse the strip, never have a delete's Undo to lose.
        assertFalse(StripModeRules.deleteUndoAllowed(number))
    }

    @Test fun wordsMeansAnyFilledSlotOrEmoji() {
        assertFalse(StripModeRules.hasWords(emptyList(), emptyList()))
        assertFalse(StripModeRules.hasWords(listOf("", "", ""), emptyList()))
        assertTrue(StripModeRules.hasWords(listOf("", "the", ""), emptyList()))
        assertTrue(StripModeRules.hasWords(listOf("", "", ""), listOf("🍕")))
    }

    // Captured scenes ---------------------------------------------------------------------------------------

    private fun words(vararg w: String, emoji: List<String> = emptyList()) =
        StripModeRules.State(words = StripModeRules.hasWords(w.toList(), emoji))

    @Test fun restScenesShowTheToolbar() {
        assertEquals("rest_text", StripMode.TOOLBAR, mode(text))
        assertEquals("rest_message", StripMode.TOOLBAR, mode(message))
        assertEquals("rest_search", StripMode.TOOLBAR, mode(search))
        assertEquals("rest_email", StripMode.TOOLBAR, mode(email))
        assertEquals("rest_url", StripMode.TOOLBAR, mode(url))
    }

    @Test fun darkRunScenesWithACopyOnOffer() {
        // Gboard's dark run, after one copy: the chip at rest in every text field and on every page,
        // masked in the password field, nothing on the pads.
        val onOffer = listOf(
            "rest_text" to text, "rest_message" to message, "rest_email" to email, "rest_url" to url,
            "rest_search" to search, "shift" to text, "capslock" to text, "symbols" to text,
            "symbols2" to text, "preview_q" to text, "space_hold" to text,
        )
        for ((scene, type) in onOffer) {
            assertEquals(scene, StripMode.CHIP, mode(type, clip))
            assertFalse(scene, StripModeRules.collapses(mode(type, clip), pad = false))
        }
        assertEquals("sentence", StripMode.CHIP, mode(message, clip.copy(words = StripModeRules.hasWords(listOf("", "", ""), emptyList()))))
        assertEquals("rest_password", StripMode.CHIP, mode(password, clip))
        assertTrue("rest_number", StripModeRules.collapses(mode(number, clip), pad = true))
        assertTrue("rest_phone", StripModeRules.collapses(mode(phone, clip), pad = true))
        assertEquals("nextword", StripMode.SUGGESTIONS, mode(text, clip.copy(words = true)))
    }

    @Test fun typingScenesShowSuggestions() {
        assertEquals("typing_partial", StripMode.SUGGESTIONS, mode(text, words("hel", "hello", "help")))
        assertEquals("typo_helo", StripMode.SUGGESTIONS, mode(text, words("helo", "hello", "help")))
        assertEquals("nextword", StripMode.SUGGESTIONS, mode(text, words("I", "the", "a")))
        assertEquals("emoji_suggest", StripMode.SUGGESTIONS, mode(text, words("pizza", "pizza", "", emoji = listOf("🍕"))))
        assertEquals("glide", StripMode.SUGGESTIONS, mode(text, words("hello", "hellos", "")))
    }

    @Test fun otherScenes() {
        // After a sentence's period nothing is predicted: the toolbar, not three empty slots.
        assertEquals("sentence", StripMode.TOOLBAR, mode(text, words("", "", "")))
        assertEquals("clip_strip", StripMode.CHIP, mode(text, clip))
        assertEquals("rest_password", StripMode.NUMBER_ROW, mode(password))
        assertEquals("word delete", StripMode.UNDO, mode(text, StripModeRules.State(chip = Strip.ChipKind.UNDO)))
    }

    // Frame coalescing -----------------------------------------------------------------------------------------

    private class Frames {
        var scheduled = 0
        var unscheduled = 0
        var runs = 0
        val coalescer = FrameCoalescer({ scheduled++ }, { unscheduled++ }, { runs++ })
    }

    @Test fun manyRequestsBeforeAFrameGiveOneRefresh() {
        val f = Frames()
        repeat(12) { f.coalescer.request() }
        // Nothing runs inside the key handler: the refresh waits for the frame.
        assertEquals(0, f.runs)
        assertEquals(1, f.scheduled)
        assertTrue(f.coalescer.pending)
        f.coalescer.frame()
        assertEquals(1, f.runs)
        assertFalse(f.coalescer.pending)
        f.coalescer.frame()
        assertEquals(1, f.runs)
        f.coalescer.request()
        f.coalescer.frame()
        assertEquals(2, f.runs)
        assertEquals(2, f.scheduled)
    }

    @Test fun runNowDropsTheQueuedFrame() {
        val f = Frames()
        f.coalescer.request()
        f.coalescer.runNow()
        assertEquals(1, f.runs)
        assertEquals(1, f.unscheduled)
        f.coalescer.frame()
        assertEquals(1, f.runs)
        // Without a queued frame there is nothing to remove.
        f.coalescer.runNow()
        assertEquals(2, f.runs)
        assertEquals(1, f.unscheduled)
    }

    @Test fun cancelDropsTheQueuedFrameWithoutRunning() {
        val f = Frames()
        f.coalescer.request()
        f.coalescer.cancel()
        assertEquals(1, f.unscheduled)
        assertFalse(f.coalescer.pending)
        // A frame callback that still comes (or a late one) does nothing after the service went away.
        f.coalescer.frame()
        assertEquals(0, f.runs)
        f.coalescer.cancel()
        assertEquals(1, f.unscheduled)
    }
}
