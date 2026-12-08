package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        // Panel header > autofill > suggestions (typing or next-word) > chip (clip or Undo) > number row > toolbar.
        val chips = listOf(null) + Strip.ChipKind.entries
        for (pw in listOf(false, true)) for (panel in listOf(false, true)) for (auto in listOf(false, true))
            for (words in listOf(false, true)) for (chip in chips) {
                val expected = when {
                    panel -> StripMode.PANEL_HEADER
                    auto -> StripMode.AUTOFILL
                    words -> StripMode.SUGGESTIONS
                    chip == Strip.ChipKind.UNDO -> StripMode.UNDO
                    chip != null -> StripMode.CHIP
                    pw -> StripMode.NUMBER_ROW
                    else -> StripMode.TOOLBAR
                }
                assertEquals("pw=$pw panel=$panel auto=$auto words=$words chip=$chip", expected, StripModeRules.resolve(pw, panel, auto, words, chip))
                // The data-class form agrees.
                val type = if (pw) password else text
                assertEquals(expected, mode(type, StripModeRules.State(panelOpen = panel, autofill = auto, words = words, chip = chip)))
            }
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

    @Test fun aHeldDeleteThatTookALetterLastCompletesTheFragmentAsItStood() {
        // r06/r07 dark and r07c light and dark: held back to "The quick brown |", the last delete took the
        // "f" of "fox"; Gboard shows the completions of "f" (f | for | fine) after "The quick brown", with
        // nothing composing and the "f" not put back.
        val settle = DeleteSettle.after("The quick brown ", null, held = true, lastDeleted = 'f')
        assertTrue("$settle", settle is DeleteSettle.Behind)
        settle as DeleteSettle.Behind
        assertEquals("f", settle.typed)
        assertEquals("brown", settle.context.previous)
        assertEquals("quick", settle.context.beforePrevious)
        assertEquals("The", settle.context.third)
        assertFalse(settle.context.sentenceStart)
        assertEquals(settle, DeleteSettle.after("The quick brown ", "", held = true, lastDeleted = 'f'))
        // Held back into a word ("The quick bro|", the "w" last): the word as it stood, "brow", one behind,
        // not taken up again (r7 recomposed "bro").
        assertEquals(
            DeleteSettle.Behind("brow", TextRules.typingContext("The quick ")),
            DeleteSettle.after("The quick bro", null, held = true, lastDeleted = 'w'),
        )
        // At a sentence start the context says so.
        assertTrue((DeleteSettle.after("Hi. ", null, held = true, lastDeleted = 'H') as DeleteSettle.Behind).context.sentenceStart)
        // Before a word, or once the field is empty, the strip is idle as after a tap.
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("The quick ", "brown", held = true, lastDeleted = 'f'))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("", null, held = true, lastDeleted = 'T'))
        // A token that is no word on its own: as after a tap.
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("me@gm", null, held = true, lastDeleted = 'a'))
        assertEquals(DeleteSettle.Idle, DeleteSettle.after("me@", null, held = true, lastDeleted = 'g'))
        assertEquals(DeleteSettle.Recompose, DeleteSettle.after("abc12", null, held = true, lastDeleted = '3'))
    }

    @Test fun aPickFromAFragmentsCompletionsReplacesWhatIsLeftOfTheWord() {
        // "The quick bro|" held back from "brow": "bro" is still in the field, so a pick ("brown") must
        // replace it ("The quick brown "), never go in after it ("The quick brobrown ").
        val inWord = DeleteSettle.after("The quick bro", null, held = true, lastDeleted = 'w') as DeleteSettle.Behind
        assertEquals("bro", inWord.left)
        assertEquals("The quick brown ", pickBehind("The quick bro", inWord, "brown"))
        // The whole fragment went ("f" of "fox"): nothing is left, the pick goes in at the cursor.
        val gone = DeleteSettle.after("The quick brown ", null, held = true, lastDeleted = 'f') as DeleteSettle.Behind
        assertEquals("", gone.left)
        assertEquals("The quick brown for ", pickBehind("The quick brown ", gone, "for"))
        // A word after an apostrophe: what is left still ends the text before the cursor.
        val quoted = DeleteSettle.after("say 'he", null, held = true, lastDeleted = 'y') as DeleteSettle.Behind
        assertTrue("say 'he".endsWith(quoted.left))
    }

    /** What FrogKeyboardService.pickAfterHeldDelete and onPick leave before the cursor: [DeleteSettle.Behind.left] taken up and replaced. */
    private fun pickBehind(before: String, behind: DeleteSettle.Behind, word: String): String {
        assertTrue(before.endsWith(behind.left))
        return before.substring(0, before.length - behind.left.length) + word + " "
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

    @Test fun theChipStaysThroughTheHoldThenTheStripShowsTheFragmentsCompletions() {
        // r07c rec_delete_hold: the clip chip during the whole 4 s hold, then f | for | fine at the lift.
        val clip = ClipChipState()
        clip.onLocalCopy("Call Anna back", historyOn = true, now = 0L)
        clip.onNewField(80_000L)
        val prefilled = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"
        var cursor = prefilled.length
        var t = 80_000L
        while (cursor > "The quick brown ".length) {
            clip.deleteUndo.record(prefilled.substring(cursor - 1, cursor), t, held = cursor < prefilled.length, cursorBefore = cursor)
            cursor--
            t += 50L
            // Words never show during the hold: the strip keeps the chip.
            val chip = clip.chip(t, password = false, selStart = cursor, selEnd = cursor)?.kind
            assertEquals(StripMode.CHIP, mode(text, StripModeRules.State(chip = chip)))
        }
        clip.deleteUndo.released(t)
        val settle = DeleteSettle.after(prefilled.substring(0, cursor), null, held = clip.deleteUndo.heldPress, lastDeleted = clip.deleteUndo.lastDeleted)
        assertEquals(DeleteSettle.Behind("f", TextRules.typingContext("The quick brown ")), settle)
        // The fragment's completions take the strip; the chip waits behind them, nothing composes.
        val word = HeldDeleteWord()
        word.settled(cursor, settle as DeleteSettle.Behind)
        assertEquals(settle, word.behindAt(cursor, cursor, composing = false))
        val chip = clip.chip(t + 600, password = false, selStart = cursor, selEnd = cursor)?.kind
        assertEquals(Strip.ChipKind.CLIP, chip)
        assertEquals(StripMode.SUGGESTIONS, mode(text, StripModeRules.State(words = true, chip = chip)))
        // While the words are computed the strip keeps the chip (Hold), never an empty frame.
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
        val replacedByWords = setOf(StripMode.CHIP, StripMode.UNDO, StripMode.NUMBER_ROW, StripMode.TOOLBAR, StripMode.EMPTY)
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
