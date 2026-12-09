package xyz.beffa.frog.companion.keyboard

/**
 * An editor as BaseInputConnection edits it, minus the IPC: each edit is applied at once, and the selection
 * report the app's InputMethodManager would send for it is queued (none inside a batch edit, none when
 * nothing changed) until the test delivers it, as late as it likes.
 */
class FakeEditor(initial: String = "") {
    val text = StringBuilder(initial)
    var selStart = initial.length
        private set
    var selEnd = initial.length
        private set
    var compStart = -1
        private set
    var compEnd = -1
        private set

    /** Reports owed to the keyboard, oldest first: old start, old end, new start, new end, candidates start, end. */
    val reports = ArrayDeque<IntArray>()
    private val last = intArrayOf(selStart, selEnd, -1, -1)
    private var batch = 0

    val composingText: String get() = if (compStart < 0) "" else text.substring(compStart, compEnd)

    fun beginBatchEdit() {
        batch++
    }

    fun endBatchEdit() {
        batch--
        if (batch == 0) changed()
    }

    fun commitText(t: CharSequence) = replace(t, composing = false)

    fun setComposingText(t: CharSequence) = replace(t, composing = true)

    fun finishComposingText() {
        compStart = -1
        compEnd = -1
        changed()
    }

    /** deleteSurroundingText(n, 0): before the selection, or before the composing region when it starts earlier. */
    fun deleteSurroundingText(n: Int) {
        var a = minOf(selStart, selEnd)
        if (compStart in 0 until a) a = compStart
        val from = (a - n).coerceAtLeast(0)
        val gone = a - from
        text.delete(from, a)
        selStart -= gone
        selEnd -= gone
        if (compStart >= a) {
            compStart -= gone
            compEnd -= gone
        }
        changed()
    }

    fun textBeforeCursor(n: Int): String = text.substring((selStart - n).coerceAtLeast(0), selStart)

    fun textAfterCursor(n: Int): String = text.substring(selEnd, (selEnd + n).coerceAtMost(text.length))

    /** setComposingRegion(start, end): the text there becomes the composing region; nothing else changes. */
    fun setComposingRegion(start: Int, end: Int) {
        compStart = start
        compEnd = end
        changed()
    }

    /** The person taps at [cursor]: the selection moves, the composing region stays where it was (TextView). */
    fun tap(cursor: Int) {
        selStart = cursor
        selEnd = cursor
        changed()
    }

    private fun replace(t: CharSequence, composing: Boolean) {
        val a = if (compStart >= 0) compStart else minOf(selStart, selEnd)
        val b = if (compStart >= 0) compEnd else maxOf(selStart, selEnd)
        text.replace(a, b, t.toString())
        selStart = a + t.length
        selEnd = selStart
        if (composing && t.isNotEmpty()) {
            compStart = a
            compEnd = a + t.length
        } else {
            compStart = -1
            compEnd = -1
        }
        changed()
    }

    private fun changed() {
        if (batch > 0) return
        if (last[0] == selStart && last[1] == selEnd && last[2] == compStart && last[3] == compEnd) return
        reports.addLast(intArrayOf(last[0], last[1], selStart, selEnd, compStart, compEnd))
        last[0] = selStart
        last[1] = selEnd
        last[2] = compStart
        last[3] = compEnd
    }
}

/**
 * FrogKeyboardService's composing path on a [FakeEditor], call for call: onText for letters and
 * punctuation, onSpace ([CommitFirst], its read made right after the commit as the posted one is), a
 * Delete tap or hold and its settle ([DeleteSettle], [HeldDeleteWord]), a strip pick and
 * onUpdateSelection, with the real [BeforeCursorMirror] and [SelectionReport] deciding (the service itself
 * is an InputMethodService). No autocorrection; the strip is only what it asks words for ([stripAsks]).
 * [mirrorKeepsReads]: the mirror keeps what the keyboard reads (a word's context, a delete's text), as in
 * the service; false keeps the mirror's text unknown throughout, its cursor still followed.
 */
class TypingRig(val editor: FakeEditor = FakeEditor(), private val mirrorKeepsReads: Boolean = true) {
    /** The rig's clock in milliseconds: it moves only when a test waits ([idle]). */
    var now = 0L
        private set
    val mirror = BeforeCursorMirror { now }
    val composing = StringBuilder()
    var selStart = editor.selStart
        private set
    var selEnd = editor.selEnd
        private set
    var lastCommittedWord: TypingContext? = null
        private set
    private var composingContext: TypingContext? = null
    private var composingAfterSpace = false

    /** Every report delivered so far, as the keyboard classified it. */
    val classified = ArrayList<SelectionReport>()

    /** Where a held Delete settled with nothing composed (the service's heldDeleteWord). */
    val heldWord = HeldDeleteWord()

    /** How each pick was learned (the service's learn in onPick): the word, its weight, and whether it was a next-word pick. */
    data class Learned(val word: String, val weight: Int, val picked: Boolean)
    val learned = ArrayList<Learned>()

    /** The held Delete's fragment a pick completes (the service's behindPickTyped). */
    private var behindPickTyped: String? = null

    /** The settle the last Delete release reached, for tests to look at. */
    var settle: DeleteSettle? = null
        private set

    /** The press being handled repeats (a held Delete), and the first character its last delete took. */
    private var deleteHeld = false
    private var lastDeleted: Char? = null

    private val commitFirstEditor = object : CommitFirst.Editor {
        override fun commitText(text: CharSequence) = editor.commitText(text)
        override fun deleteSurroundingText(beforeLength: Int) = editor.deleteSurroundingText(beforeLength)
        override fun textBeforeCursor(length: Int): CharSequence = editor.textBeforeCursor(length)
    }
    val commitFirst = CommitFirst(mirror)

    init {
        // onStartInputView
        mirror.restart(selStart, selEnd)
    }

    /** The service's cursorStart/cursorEnd: where the keyboard's own edits leave the cursor, reported or not. */
    private val cursorStart: Int get() = if (mirror.tracking) mirror.expectedStart else selStart
    private val cursorEnd: Int get() = if (mirror.tracking) mirror.expectedEnd else selEnd

    /** suggestionQuery(""): the context the strip predicts the next word in, or null for its toolbar. */
    val nextWordContext: TypingContext? get() = lastCommittedWord?.takeUnless(TextRules::showsToolbarAt)

    fun type(s: String) {
        for (c in s) {
            when {
                c == ' ' -> space()
                TextRules.isWordChar(c) -> letter(c)
                else -> symbol(c.toString())
            }
        }
    }

    /** onText, word branch. */
    fun letter(c: Char) {
        // resumeWordAfterHeldDelete: right where a held Delete settled, the word before the cursor goes on.
        if (heldWord.takeForLetter(cursorStart, cursorEnd) && composing.isEmpty()) recomposeWordBeforeCursor()
        if (composing.isEmpty()) startWord()
        lastCommittedWord = null
        composing.append(c)
        editor.setComposingText(composing)
        mirror.composing(composing.length)
        // contextRead, posted after the key.
        if (composingContext == null) readComposingContext(composing.toString())
    }

    /** onText, other branch (no pick's space to take). */
    fun symbol(text: String) {
        heldWord.clear()
        if (composing.isEmpty()) mirror.notComposing()
        editor.beginBatchEdit()
        if (composing.isNotEmpty()) finishWord(separator = "")
        editor.commitText(text)
        mirror.committed(text)
        editor.endBatchEdit()
        lastCommittedWord = null
    }

    /** onSpace (no double-space period): it commits first; with the mirror cold, its read follows the commit. */
    fun space() {
        heldWord.clear()
        editor.beginBatchEdit()
        if (composing.isNotEmpty()) {
            finishWord(separator = " ")
        } else {
            when (val press = commitFirst.space(commitFirstEditor, doubleSpace = false)) {
                is CommitFirst.Space.After -> lastCommittedWord = TextRules.typingContext("${press.before} ")
                else -> lastCommittedWord = null
            }
        }
        editor.endBatchEdit()
        // readAfterCommit, posted: the next word's context from one read after the commit.
        val found = commitFirst.read(commitFirstEditor, composing.isNotEmpty(), keep = mirrorKeepsReads)
        if (found?.nextWord != null && lastCommittedWord == null) lastCommittedWord = found.nextWord
    }

    /**
     * Delete held for [count] deletes: the press deletes once, its repeats the rest (the press's own
     * delete is a tap's; [releaseDelete] settles).
     */
    fun holdDelete(count: Int) {
        heldWord.clear()
        for (i in 0 until count) {
            deleteHeld = i > 0
            delete()
            // A held run's reports arrive during the hold.
            deliverAll()
        }
    }

    /**
     * onDeleteRelease and settleAfterDelete, once the editor reported the last delete: a tap's strip
     * follows the text as it stands, a held run's is one behind ([DeleteSettle]).
     */
    fun releaseDelete() {
        heldWord.clear()
        deliverAll()
        val held = deleteHeld
        val stop = lastDeleted
        deleteHeld = false
        lastDeleted = null
        settle = null
        if (composing.isNotEmpty() || selStart != selEnd) return
        val before = mirror.at(selStart, selEnd) ?: editor.textBeforeCursor(64).also { if (mirrorKeepsReads) mirror.remember(it, 64, selStart) }
        val s = DeleteSettle.after(before, editor.textAfterCursor(1), held, stop)
        settle = s
        when (s) {
            DeleteSettle.Recompose -> {
                lastCommittedWord = null
                recomposeWordBeforeCursor()
            }
            is DeleteSettle.Predict -> {
                lastCommittedWord = s.context
                if (s.afterWord) heldWord.settled(selStart, s.context)
            }
            is DeleteSettle.Behind -> {
                lastCommittedWord = null
                heldWord.settled(selStart, s)
            }
            DeleteSettle.Idle -> lastCommittedWord = null
        }
    }

    /**
     * What the strip asks words for (rebuildStrip): the word being typed, a held Delete's fragment as it
     * stood before its last delete ([DeleteSettle.Behind.typed]), or "" for the next word; null when it
     * shows none (chip or toolbar).
     */
    val stripAsks: String?
        get() = when {
            composing.isNotEmpty() -> composing.toString()
            else -> heldWord.behindAt(cursorStart, cursorEnd, composing = false)?.typed ?: nextWordContext?.let { "" }
        }

    /** The context the strip's words are asked in: the word's, the fragment's or the next word's. */
    val stripContext: TypingContext?
        get() = when {
            composing.isNotEmpty() -> composingContext
            else -> heldWord.behindAt(cursorStart, cursorEnd, composing = false)?.context ?: nextWordContext
        }

    /** A suggestion tapped: Strip.spaceBeforePick, onSpaceBeforePick, onPick and pickAfterHeldDelete. */
    fun pick(word: String) {
        if (heldWord.showing(cursorStart, cursorEnd, composing.isNotEmpty(), lastCommittedWord)) {
            // Words after a word a held Delete stopped at: the space after it goes first, in one batch.
            heldWord.clear()
            editor.beginBatchEdit()
            editor.commitText(" ")
            mirror.committed(" ")
            onPick(word)
            editor.endBatchEdit()
            return
        }
        onPick(word)
    }

    private fun onPick(word: String) {
        val cursor = cursorStart
        val behind = if (composing.isEmpty()) heldWord.behindAt(cursor, cursorEnd, composing = false) else null
        if (behind != null) {
            // pickAfterHeldDelete: what is left of the word is taken up and replaced in the pick's own batch;
            // with nothing left the pick goes in at the cursor after the words before the fragment.
            heldWord.clear()
            val left = behind.left
            editor.beginBatchEdit()
            if (left.isEmpty()) {
                lastCommittedWord = behind.context
            } else {
                editor.setComposingRegion(cursor - left.length, cursor)
                mirror.recomposed(left.length)
                composing.append(left)
                composingContext = behind.context
            }
            behindPickTyped = behind.typed
            onPick(word)
            behindPickTyped = null
            editor.endBatchEdit()
            return
        }
        val typed = composing.toString()
        val context = (if (typed.isNotEmpty()) composingContext else lastCommittedWord) ?: TypingContext.NONE
        composing.clear()
        editor.beginBatchEdit()
        editor.commitText("$word ")
        editor.endBatchEdit()
        mirror.committed("$word ")
        val completed = behindPickTyped ?: typed
        learned += Learned(word, StripModeRules.pickWeight(completed, word), StripModeRules.pickIsPrediction(completed))
        lastCommittedWord = context.then(word)
    }

    /** tryRecomposeWordBeforeCursor: the word right before the cursor becomes the word being typed. */
    private fun recomposeWordBeforeCursor() {
        if (composing.isNotEmpty() || selStart != selEnd || selStart <= 0) return
        val before = mirror.at(selStart, selEnd) ?: editor.textBeforeCursor(64)
        val word = TextRules.wordBefore(before)
        if (word.isEmpty()) return
        editor.setComposingRegion(selStart - word.length, selStart)
        mirror.recomposed(word.length)
        composing.append(word)
        composingContext = null
        // contextRead, posted after the key.
        readComposingContext(word)
    }

    /** onDelete(0): the composing word's last letter, or one grapheme before the cursor. */
    fun delete() {
        // A new press ends what the last held run left on the strip (holdDelete clears it too).
        heldWord.clear()
        if (mirror.tracking) {
            selStart = mirror.expectedStart
            selEnd = mirror.expectedEnd
        }
        lastCommittedWord = null
        if (composing.isNotEmpty()) {
            lastDeleted = composing[composing.length - Graphemes.lastLength(composing)]
            composing.setLength(composing.length - Graphemes.lastLength(composing))
            editor.setComposingText(composing)
            mirror.composing(composing.length)
            if (composing.isEmpty()) {
                val head = mirror.known()
                lastCommittedWord = if (head != null) BeforeCursorMirror.nextWordContext(head) else composingContext?.takeIf { composingAfterSpace }
            }
            return
        }
        mirror.notComposing()
        val mirrored = mirror.at(selStart, selEnd)
        val before = mirrored ?: editor.textBeforeCursor(64)
        val count = Graphemes.lastLength(before)
        if (count == 0) return
        lastDeleted = before[before.length - count]
        editor.deleteSurroundingText(count)
        if (mirrored != null || !mirrorKeepsReads) mirror.deleted(count) else mirror.deleted(before, count, 64)
    }

    /** The person stops typing for [ms]. */
    fun idle(ms: Long) {
        now += ms
    }

    /** Delivers the oldest [n] reports the editor owes. */
    fun deliver(n: Int = 1) {
        repeat(n) {
            val r = editor.reports.removeFirst()
            onUpdateSelection(r[0], r[1], r[2], r[3], r[4], r[5])
        }
    }

    fun deliverAll() = deliver(editor.reports.size)

    /** The editor lost the reports in between (coalesced): only the latest one comes. */
    fun deliverLatestOnly() {
        while (editor.reports.size > 1) editor.reports.removeFirst()
        deliverAll()
    }

    fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        val report = mirror.onSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        classified.add(report)
        if (report == SelectionReport.BELATED) {
            selStart = mirror.expectedStart
            selEnd = mirror.expectedEnd
            return
        }
        selStart = newSelStart
        selEnd = newSelEnd
        if (report.endsComposing(composing.isNotEmpty(), newSelStart, newSelEnd, candidatesStart, candidatesEnd)) {
            editor.finishComposingText()
            mirror.composingFinished()
            composing.clear()
            lastCommittedWord = null
        } else if (report == SelectionReport.FOREIGN && (newSelStart != oldSelStart || newSelEnd != oldSelEnd)) {
            // recheckNextWordContext
            if (composing.isEmpty() && lastCommittedWord != null) {
                val before = mirror.at(newSelStart, newSelEnd) ?: editor.textBeforeCursor(64).also { if (mirrorKeepsReads) mirror.remember(it, 64, newSelStart) }
                lastCommittedWord = BeforeCursorMirror.nextWordContext(before)
            }
        }
    }

    private fun startWord() {
        mirror.notComposing()
        val head = if (lastCommittedWord == null) mirror.known() else null
        composingContext = lastCommittedWord ?: head?.let(TextRules::typingContext)
        composingAfterSpace = lastCommittedWord != null || (head != null && BeforeCursorMirror.startsWord(head))
    }

    private fun readComposingContext(typed: String) {
        val read = editor.textBeforeCursor(64)
        if (mirrorKeepsReads) mirror.readBeforeComposing(read, typed, 64)
        val head = mirror.known() ?: if (read.endsWith(typed)) read.substring(0, read.length - typed.length) else read
        composingAfterSpace = BeforeCursorMirror.startsWord(head)
        composingContext = TextRules.typingContext(head)
    }

    private fun finishWord(separator: String) {
        val typed = composing.toString()
        composing.clear()
        editor.commitText(typed + separator)
        mirror.committed(typed + separator)
        lastCommittedWord = if (separator == " ") (composingContext ?: TypingContext.NONE).then(typed) else null
    }
}
