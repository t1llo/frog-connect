package xyz.beffa.frog.companion.keyboard

/** How a selection report from the editor relates to the keyboard's own edits ([ExpectedSelections]). */
enum class SelectionReport {
    /** The cursor is where the keyboard's latest edit leaves it: the editor has caught up. */
    CURRENT,

    /** Where an earlier edit of the keyboard's left it: the editor is still catching up with the ones after. */
    BELATED,

    /** Anywhere else: the person moved the cursor, or the app changed the text. */
    FOREIGN,
    ;

    /**
     * Whether this report ends the word being composed: the cursor left it (a selection, a tap elsewhere)
     * or the editor dropped its composing region. A late report of the keyboard's own edit never does,
     * though it shows the cursor before the word and no composing region ("love " reported after "p"
     * already started the next word).
     */
    fun endsComposing(composing: Boolean, selStart: Int, selEnd: Int, candidatesStart: Int, candidatesEnd: Int): Boolean =
        composing && this != BELATED && (selStart != selEnd || candidatesEnd != selEnd || candidatesStart < 0)
}

/**
 * Where the keyboard's own edits leave the editor's selection, after LatinIME's expected selection. The
 * editor reports every edit in onUpdateSelection, in order but late while typing is fast: the report for
 * "love " can arrive after "p" is already composing, showing the cursor before the "p" and no composing
 * region. Each own edit moves the expected selection by its own delta, without needing the text, and
 * waits in a queue until the editor reports it. A report is then [SelectionReport.CURRENT] at the latest
 * edit's position, [SelectionReport.BELATED] at an earlier one's (the edits up to it are confirmed), or
 * [SelectionReport.FOREIGN] anywhere else, which starts over from the reported selection.
 *
 * Each queued edit also holds the composing region it leaves (the word before the cursor, or none). A
 * report that carries a region must show the same one, so a tap inside the word being typed (the cursor
 * before the region's end) never passes for an own edit, even at a position an earlier edit had. A
 * report without one is matched on the cursor alone: some editors drop the region in their reports.
 *
 * Editors that merge their reports (one per frame) skip some, so after a repeated position (a delete and
 * the letter retyped) older entries can stay queued that no report will ever confirm. Once the keyboard
 * has made no edit for [SETTLE_MS] the editor has caught up: only the latest edit's position is then its
 * own, and anything else is a move by someone else.
 *
 * After an edit whose effect the keyboard does not follow (a key event, a restored run of deletes) the
 * selection is unknown until the next report, which then counts as foreign.
 */
class ExpectedSelections(private val clock: () -> Long = ::monotonicMillis) {
    /** The selection once the editor has applied every own edit; -1 while unknown. */
    var start = -1
        private set
    var end = -1
        private set

    /** Length of the word being composed, which ends at [start]. */
    var composingLength = 0
        private set

    /**
     * Selections that own edits lead to and the editor has not reported yet, oldest first, as
     * start, end, composing start, composing end (-1, -1 for none).
     */
    private val queue = IntArray(ENTRY * MAX_PENDING)
    private var count = 0

    /** When the latest own edit was queued, on [clock]. */
    private var lastEditAt = 0L

    val known: Boolean get() = start >= 0

    /** Own edits the editor has not reported yet (some never are: one that changed nothing, a batch's inner steps). */
    val pending: Int get() = count

    /**
     * The editor's selection is [selStart]..[selEnd] with the composing region [candidatesStart]..
     * [candidatesEnd] (-1 for none), and none of the keyboard's edits is on its way.
     */
    fun reset(selStart: Int, selEnd: Int, candidatesStart: Int = -1, candidatesEnd: Int = -1) {
        if (selStart < 0 || selEnd < 0) {
            lose()
            return
        }
        start = selStart
        end = selEnd
        count = 0
        composingLength = if (selStart == selEnd && candidatesEnd == selEnd && candidatesStart in 0 until candidatesEnd) {
            candidatesEnd - candidatesStart
        } else {
            0
        }
    }

    /** An edit the keyboard does not follow: unknown until the editor reports a selection. */
    fun lose() {
        start = -1
        end = -1
        composingLength = 0
        count = 0
    }

    /** setComposingText: the word being composed is now [length] chars long, with the cursor after it. */
    fun composing(length: Int) {
        if (!known) return
        val at = minOf(start, end) - composingLength
        composingLength = length
        moveTo(at + length)
    }

    /**
     * commitText of [length] chars in place of the word being composed (or the selection), after
     * deleteSurroundingText of [deletedBefore] chars before it.
     */
    fun committed(length: Int, deletedBefore: Int = 0) {
        if (!known) return
        val at = minOf(start, end) - composingLength - deletedBefore
        composingLength = 0
        moveTo(at + length)
    }

    /** finishComposingText: the word stays as text; only the composing region goes. */
    fun finishedComposing() {
        if (!known) return
        composingLength = 0
        expect(start, end)
    }

    /** setComposingRegion over the [length] chars before the cursor. */
    fun recomposed(length: Int) {
        if (!known) return
        composingLength = length
        expect(start, end)
    }

    /** setSelection to [selStart]..[selEnd] while no word is being composed. */
    fun selected(selStart: Int, selEnd: Int) {
        if (!known) return
        if (selStart < 0 || selEnd < 0) {
            lose()
            return
        }
        start = selStart
        end = selEnd
        composingLength = 0
        expect(selStart, selEnd)
    }

    /** The editor reported its selection: whose edit put it there (see [SelectionReport]). */
    fun onSelection(selStart: Int, selEnd: Int, candidatesStart: Int, candidatesEnd: Int): SelectionReport {
        if (known) {
            if (count > 0 && clock() - lastEditAt >= SETTLE_MS) {
                // Settled: the editor has reported every edit it is going to. Entries an editor that
                // merges its reports skipped would otherwise let a tap at one of their positions pass.
                if (queued(count - 1, selStart, selEnd, candidatesStart, candidatesEnd)) {
                    count = 0
                    return SelectionReport.CURRENT
                }
            } else {
                // The editor reports in order, so the oldest match is the one meant; a step it never
                // reported (inside a batch edit, or one that changed nothing) is confirmed by a later one.
                // Edits that left the selection as it was (a swap of the same length) are reported with
                // the one before.
                for (i in 0 until count) {
                    if (!queued(i, selStart, selEnd, candidatesStart, candidatesEnd)) continue
                    var last = i + 1
                    while (last < count && queued(last, selStart, selEnd, candidatesStart, candidatesEnd)) last++
                    if (last == count) {
                        count = 0
                        return SelectionReport.CURRENT
                    }
                    drop(i + 1)
                    return SelectionReport.BELATED
                }
            }
            if (count == 0 && selStart == start && selEnd == end && regionFits(regionStart(), regionEnd(), candidatesStart, candidatesEnd)) {
                return SelectionReport.CURRENT
            }
        }
        reset(selStart, selEnd, candidatesStart, candidatesEnd)
        return SelectionReport.FOREIGN
    }

    private fun queued(i: Int, selStart: Int, selEnd: Int, candidatesStart: Int, candidatesEnd: Int): Boolean {
        val o = ENTRY * i
        return queue[o] == selStart && queue[o + 1] == selEnd && regionFits(queue[o + 2], queue[o + 3], candidatesStart, candidatesEnd)
    }

    /** A reported composing region fits the expected one when it is the same, or when the report shows none. */
    private fun regionFits(expectedStart: Int, expectedEnd: Int, candidatesStart: Int, candidatesEnd: Int): Boolean =
        candidatesStart < 0 || (candidatesStart == expectedStart && candidatesEnd == expectedEnd)

    /** The composing region the edits so far leave: the word right before a collapsed cursor, or -1 for none. */
    private fun regionStart(): Int = if (composingLength > 0 && start == end) start - composingLength else -1

    private fun regionEnd(): Int = if (composingLength > 0 && start == end) start else -1

    private fun moveTo(cursor: Int) {
        if (cursor < 0) {
            lose()
            return
        }
        start = cursor
        end = cursor
        expect(cursor, cursor)
    }

    private fun expect(selStart: Int, selEnd: Int) {
        if (count == MAX_PENDING) drop(1)
        val o = ENTRY * count
        queue[o] = selStart
        queue[o + 1] = selEnd
        queue[o + 2] = regionStart()
        queue[o + 3] = regionEnd()
        count++
        lastEditAt = clock()
    }

    private fun drop(n: Int) {
        System.arraycopy(queue, ENTRY * n, queue, 0, ENTRY * (count - n))
        count -= n
    }

    companion object {
        /**
         * Quiet time after the keyboard's latest edit by which the editor has reported all of them: far
         * longer than a report takes, and about as long as a hand takes from the keys to a tap in the text.
         */
        const val SETTLE_MS = 1000L

        /** Own edits the editor may still owe a report for: far more than a burst of fast typing. */
        private const val MAX_PENDING = 64

        /** Ints per queued entry: selection start and end, composing region start and end. */
        private const val ENTRY = 4
    }
}

/** A monotonic clock in milliseconds that runs on the JVM as on Android. */
internal fun monotonicMillis(): Long = System.nanoTime() / 1_000_000

/**
 * The text right before the cursor as the keyboard last read it, kept up to date across the keyboard's
 * own edits, so the key path needs no blocking editor read: a Delete tap removes a whole emoji
 * ([Graphemes]), a new word takes the words before it as its context, punctuation finds the space it
 * replaces. Like LatinIME's RichInputConnection it is filled from reads the keyboard makes anyway (the
 * next-word context after a commit, the word's context, the previous delete) and follows each commit
 * and composing change.
 *
 * Where the cursor is comes from [ExpectedSelections], which follows every own edit even while the text
 * is unknown. While a word is being composed the mirror holds the text before that word. A report of
 * anything but the keyboard's own edits drops the text (it may have changed); an own edit the mirror
 * does not follow ([clear]) drops the cursor too, until the next report.
 */
class BeforeCursorMirror(clock: () -> Long = ::monotonicMillis) {
    private val expected = ExpectedSelections(clock)
    private var text: String? = null

    /** The read reached the start of the field, so a short [text] is still all there is. */
    private var complete = false

    /** True while the keyboard knows where its own edits leave the cursor, reported or not. */
    val tracking: Boolean get() = expected.known

    /**
     * Counts the keyboard's own edits and the reports of anyone else's, cursor followed or not: the same
     * count twice means nothing touched the text in between ([CommitFirst]'s double-space period).
     */
    var edits = 0
        private set

    /** The selection once the editor has applied the keyboard's edits; -1 while not [tracking]. */
    val expectedStart: Int get() = expected.start
    val expectedEnd: Int get() = expected.end

    /** The length of the word being composed as the keyboard's own edits left it (0 for none): [known] is the text before it. */
    val composingLength: Int get() = expected.composingLength

    /** A new field, with its selection at [selStart]..[selEnd] and its text not read yet. */
    fun restart(selStart: Int, selEnd: Int) {
        edits++
        dropText()
        expected.reset(selStart, selEnd)
    }

    /** [read] is what the editor returned for [requested] chars before a cursor at [cursor]. */
    fun remember(read: CharSequence?, requested: Int, cursor: Int) {
        if (!expected.known && cursor >= 0) expected.reset(cursor, cursor)
        if (read == null || !expected.known || expected.start != cursor || expected.end != cursor || expected.composingLength != 0) {
            dropText()
            return
        }
        keep(read, read.length, requested)
    }

    /**
     * [read] is what the editor returned for [requested] chars before the cursor while [word] was being
     * composed (the word's context, read once): the text before the word, unless the mirror already
     * knows it. An editor read follows every edit sent before it, so it is where [expected] says.
     */
    fun readBeforeComposing(read: CharSequence, word: CharSequence, requested: Int) {
        if (text != null || !expected.known || expected.composingLength != word.length || !read.endsWith(word)) return
        keep(read, read.length - word.length, requested)
    }

    /**
     * The text before a collapsed cursor at [selStart]..[selEnd], or null when the mirror doesn't know
     * it (another position, a selection, a word being composed, or too little left to hold a whole emoji
     * sequence).
     */
    fun at(selStart: Int, selEnd: Int): CharSequence? {
        if (selStart != selEnd || selStart != expected.start || selEnd != expected.end || expected.composingLength != 0) return null
        return known()
    }

    /**
     * The text before the cursor, or before the word being composed, as the keyboard's own edits left it,
     * even before the editor has reported them. Null when unknown.
     */
    fun known(): CharSequence? {
        val t = text ?: return null
        if (!complete && t.length < MIN_KNOWN) return null
        return t
    }

    /** [count] chars of the mirror's own text right before the cursor were deleted. */
    fun deleted(count: Int) {
        edits++
        expected.committed(0, deletedBefore = count)
        val t = text ?: return
        if (!expected.known || count > t.length) {
            dropText()
            return
        }
        text = t.substring(0, t.length - count)
    }

    /** [count] chars right before the cursor were deleted from [read], the editor's answer for [requested] chars. */
    fun deleted(read: CharSequence, count: Int, requested: Int) {
        edits++
        val composed = expected.composingLength != 0
        expected.committed(0, deletedBefore = count)
        if (composed || !expected.known || count > read.length) {
            dropText()
            return
        }
        keep(read, read.length - count, requested)
    }

    /** The word being composed is now [length] chars long (setComposingText with the cursor after it). */
    fun composing(length: Int) {
        edits++
        expected.composing(length)
        if (!expected.known) dropText()
    }

    /**
     * The keyboard committed [committed] at the cursor, in place of the word being composed if any, after
     * deleting [deletedBefore] chars before it (". " in place of a space).
     */
    fun committed(committed: CharSequence, deletedBefore: Int = 0) {
        edits++
        expected.committed(committed.length, deletedBefore)
        val t = text ?: return
        if (!expected.known || deletedBefore > t.length) {
            dropText()
            return
        }
        val joined = t.substring(0, t.length - deletedBefore) + committed
        text = if (joined.length > MAX_TEXT) joined.substring(joined.length - MAX_TEXT) else joined
        if (joined.length > MAX_TEXT) complete = false
    }

    /**
     * The keyboard replaced [old], right before the cursor, with [new] ("the " back to "teh " on an undone
     * correction, ". " back to two spaces). The cursor may end where it was, so the editor's report alone
     * would not show the change: without this the mirror would keep the old text. The text is dropped when
     * the mirror does not end in [old] (it no longer matches the editor) or a word is being composed.
     */
    fun replaced(old: CharSequence, new: CharSequence) {
        val t = text
        if (t == null || expected.composingLength != 0 || !t.endsWith(old)) {
            edits++
            expected.committed(new.length, deletedBefore = old.length)
            dropText()
            return
        }
        committed(new, deletedBefore = old.length)
    }

    /** The last [length] chars before the cursor became the word being composed (setComposingRegion). */
    fun recomposed(length: Int) {
        edits++
        val t = text
        val wasComposing = expected.composingLength != 0
        expected.recomposed(length)
        if (t == null) return
        if (wasComposing || length > t.length) {
            dropText()
            return
        }
        text = t.substring(0, t.length - length)
    }

    /** finishComposingText after the cursor left the word: the word stays as text the mirror does not hold. */
    fun composingFinished() {
        edits++
        expected.finishedComposing()
        dropText()
    }

    /**
     * The keyboard composes no word now. A word the mirror still counts was finished without it being
     * told (a panel or a language switch finishing it): it stays as text the mirror does not hold.
     */
    fun notComposing() {
        if (expected.composingLength == 0) return
        edits++
        expected.finishedComposing()
        dropText()
    }

    /** The selection the keyboard just cut (commitText of nothing over it): the cursor is where it began. */
    fun selectionDeleted() {
        edits++
        expected.committed(0)
        dropText()
    }

    /** The keyboard moved the selection to [selStart]..[selEnd] (setSelection), with no word being composed. */
    fun selected(selStart: Int, selEnd: Int) {
        edits++
        expected.selected(selStart, selEnd)
        dropText()
    }

    /**
     * The editor reported a selection: whether it is where the keyboard's latest edit leaves the cursor,
     * where an earlier one did (late), or anywhere else, which drops the text (it may have changed).
     */
    fun onSelection(selStart: Int, selEnd: Int, candidatesStart: Int, candidatesEnd: Int): SelectionReport {
        val report = expected.onSelection(selStart, selEnd, candidatesStart, candidatesEnd)
        if (report == SelectionReport.FOREIGN) {
            edits++
            dropText()
        }
        return report
    }

    /** An own edit the mirror does not follow: neither the text nor the cursor is known until the next report. */
    fun clear() {
        edits++
        dropText()
        expected.lose()
    }

    private fun keep(read: CharSequence, length: Int, requested: Int) {
        val t = read.subSequence(0, length).toString()
        text = if (t.length > MAX_TEXT) t.substring(t.length - MAX_TEXT) else t
        complete = read.length < requested && t.length <= MAX_TEXT
    }

    private fun dropText() {
        text = null
        complete = false
    }

    companion object {
        /** The longest emoji sequences (tag flags, families) are under 32 UTF-16 units. */
        private const val MIN_KNOWN = 32

        /** Text kept before the cursor: enough for a few words of context. */
        private const val MAX_TEXT = 256

        /**
         * The context the strip predicts the next word in, with [before] the text before the cursor: only
         * right after a space or at the field start ("are you " -> after "you", "Hi. " -> a sentence
         * start). Mid-token ("me@", "(") there is none.
         */
        fun nextWordContext(before: CharSequence): TypingContext? = if (startsWord(before)) TextRules.typingContext(before) else null

        /** A word typed after [before] stands on its own: [before] is empty or ends in a space or a new line. */
        fun startsWord(before: CharSequence): Boolean = before.isEmpty() || before.last().isWhitespace()
    }
}

/**
 * Space with no word being composed commits before it reads anything, so a cold [BeforeCursorMirror]
 * never puts an editor read in front of the commit (LatinIME's rule: a key's own edit goes first). What
 * Space used to read the text for comes from one read after the commit ([read], posted by the service or
 * done as the strip rebuilds): the context the next word is predicted in, and whether the space followed
 * a word, which ends the clip on offer in a field that composes no words ([ClipChipState.separatorCommitsWord]).
 * A mark typed with the mirror cold can wait for the same read ([unread]). The double-space period needs the
 * text before the first space: the read after the first Space leaves the mirror warm for the second, and
 * where the mirror cannot keep it (a cursor it does not follow) the read notes that the space it found
 * followed a word, which holds while [BeforeCursorMirror.edits] does not change. A second tap before that
 * read lands is a plain space.
 *
 * Positions are absolute ([BeforeCursorMirror.expectedStart]), so the read still finds each separator when
 * more keys went in before it ran.
 */
class CommitFirst(private val mirror: BeforeCursorMirror, private val readChars: Int = 64) {
    /** The editor calls Space makes: the InputConnection in the service, a recording fake in tests. */
    interface Editor {
        fun beginBatchEdit() {}
        fun endBatchEdit() {}
        fun commitText(text: CharSequence)
        fun deleteSurroundingText(beforeLength: Int)
        fun textBeforeCursor(length: Int): CharSequence?
    }

    /** What a Space press did ([space]). */
    sealed interface Space {
        /** ". " in place of the space before it (a double space after a word): a sentence starts. */
        object Period : Space

        /** A space after [before], the text before it as the mirror knew it. */
        data class After(val before: CharSequence) : Space

        /** A space after text nobody has read yet: [read] tells what it followed. */
        object Unread : Space
    }

    /**
     * What the read after the commit found: whether an unread separator followed a word ([wordEnded]),
     * and the context after the unread space while the cursor is still right after it and nothing is
     * being composed ([nextWord]; null otherwise).
     */
    class Found(val wordEnded: Boolean, val nextWord: TypingContext?)

    /** Where unread separators went in, oldest first. */
    private val at = IntArray(MAX_UNREAD)
    private var count = 0

    /** Where the latest unread space went in; [NONE], or [UNTRACKED] when the cursor was not followed. */
    private var spaceAt = NONE

    /** [BeforeCursorMirror.edits] right after the latest unread space went in. */
    private var spaceEdits = 0

    /**
     * The read found the latest unread space right after a word, with nothing typed since: while
     * [BeforeCursorMirror.edits] is still [periodEdits], a second tap makes the period without a read.
     */
    private var periodReady = false
    private var periodEdits = 0

    /** True while a separator waits for [read]. */
    val pending: Boolean get() = count > 0 || spaceAt != NONE

    /**
     * Space with nothing composed as the editor sees it: one batch around [space], then [committed] (the
     * key's latency mark) right after it, before anything else runs. What follows the press (the read
     * after the commit, the clip on offer) is the caller's, outside the batch.
     */
    fun spaceKey(editor: Editor, doubleSpace: Boolean, committed: () -> Unit): Space {
        editor.beginBatchEdit()
        val press = space(editor, doubleSpace)
        editor.endBatchEdit()
        committed()
        return press
    }

    /**
     * Space with nothing being composed: a period in place of the space before it when [doubleSpace] (the
     * second tap in time, the option on) and the mirror shows a word and a space; otherwise a space,
     * committed before any read.
     */
    fun space(editor: Editor, doubleSpace: Boolean): Space {
        mirror.notComposing()
        val period = periodReady && mirror.edits == periodEdits
        periodReady = false
        val before = mirror.known()
        if (before == null && doubleSpace && period) {
            // The read after the first space found it right after a word, and nothing went in since.
            editor.deleteSurroundingText(1)
            editor.commitText(". ")
            mirror.committed(". ", deletedBefore = 1)
            return Space.Period
        }
        if (before != null) {
            if (doubleSpace && TextRules.doubleSpaceMakesPeriod(before)) {
                editor.deleteSurroundingText(1)
                editor.commitText(". ")
                mirror.committed(". ", deletedBefore = 1)
                return Space.Period
            }
            editor.commitText(" ")
            mirror.committed(" ")
            return Space.After(before)
        }
        spaceAt = if (unread()) at[count - 1] else UNTRACKED
        editor.commitText(" ")
        mirror.committed(" ")
        spaceEdits = mirror.edits
        return Space.Unread
    }

    /**
     * A separator is about to go in at the cursor with the text before it unknown: [read] tells whether it
     * followed a word. False when the cursor is not followed, and then the caller reads now.
     */
    fun unread(): Boolean {
        if (!mirror.tracking || mirror.expectedStart != mirror.expectedEnd) return false
        if (count == MAX_UNREAD) {
            System.arraycopy(at, 1, at, 0, MAX_UNREAD - 1)
            count--
        }
        at[count++] = mirror.expectedStart
        return true
    }

    /**
     * One read for the separators committed unread, made after their commit: the mirror's text when it
     * knows it, else the editor's (which the mirror keeps, unless [keep] is false). [composing]: a word is
     * being composed now. Null when nothing waits or the editor gave nothing.
     */
    fun read(editor: Editor, composing: Boolean, keep: Boolean = true): Found? {
        if (!pending) return null
        val space = spaceAt
        val n = count
        count = 0
        spaceAt = NONE
        // Nothing went in after the unread space: the text read ends with it.
        val last = space != NONE && mirror.edits == spaceEdits
        val tracked = mirror.tracking && mirror.expectedStart == mirror.expectedEnd
        val cursor = mirror.expectedStart
        val text = (if (tracked && !composing) mirror.at(cursor, cursor) else null)
            ?: editor.textBeforeCursor(readChars)?.also { if (keep && tracked && !composing) mirror.remember(it, readChars, cursor) }
            ?: return null
        var wordEnded = false
        var nextWord: TypingContext? = null
        if (tracked) {
            for (k in 0 until n) wordEnded = wordEnded || followsWord(text, text.length - (cursor - at[k]))
            if (space >= 0 && !composing && cursor == space + 1 && text.endsWith(' ')) nextWord = TextRules.typingContext(text)
        } else if (space == UNTRACKED && !composing && text.endsWith(' ')) {
            // The cursor was not followed: the space is taken to be the last thing before it.
            wordEnded = followsWord(text, text.length - 1)
            nextWord = TextRules.typingContext(text)
        }
        if (last && !composing && TextRules.doubleSpaceMakesPeriod(text)) {
            periodReady = true
            periodEdits = spaceEdits
        }
        return Found(wordEnded, nextWord)
    }

    /** Nothing waits any more (a new field). */
    fun clear() {
        count = 0
        spaceAt = NONE
        periodReady = false
    }

    /** The separator at [i] in [text] (the text before the cursor) follows a word character. */
    private fun followsWord(text: CharSequence, i: Int): Boolean = i in 1 until text.length && TextRules.isWordChar(text[i - 1])

    private companion object {
        const val NONE = -1
        const val UNTRACKED = -2

        /** Separators waiting for one read: far more than keys typed before a posted read runs. */
        const val MAX_UNREAD = 8
    }
}
