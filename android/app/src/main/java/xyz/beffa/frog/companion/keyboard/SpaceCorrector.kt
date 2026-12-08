package xyz.beffa.frog.companion.keyboard

/**
 * The autocorrection a word gets as it is finished, without the main thread waiting for the suggestion
 * worker at Space: [decide] takes the answer in hand for exactly that word and context
 * ([SuggestionEngine.spaceAnswer], asked for at the word's last key); without one the word is committed as
 * typed, and [committed] has its answer applied in place when it comes ([LateCorrection]), with the learning
 * a correction at Space gets (the typed word unlearned, the fix learned, once: [Host.relearn]) and Delete's undo while it is
 * still right before the cursor. Marks, spaces and emoji committed right after the word meanwhile are kept
 * after it ([followedBy]), so "teh." ends as "the." as on a keyboard that waits.
 *
 * Enter alone may wait, at most [waitMs] ([decide]): what it sends cannot be corrected after it.
 *
 * Pure apart from [SuggestionEngine], which runs on any executor: FrogKeyboardService runs it on the main
 * thread, SpaceNeverWaitsTest on a virtual clock. Main thread only.
 */
class SpaceCorrector(private val engine: SuggestionEngine, private val host: Host) {
    /** What the keyboard around the corrector knows and does. */
    interface Host {
        /** The keyboard's copy of the text before the cursor. */
        val mirror: BeforeCursorMirror

        /** The word being typed now; empty when none is. */
        val composing: CharSequence

        /** The editor to correct in, or null without a connection. */
        fun editor(): LateCorrection.Editor?

        /** The editor's [length] chars before the cursor, read when the [mirror] does not know them. */
        fun textBeforeCursor(length: Int): CharSequence?

        /**
         * The typed word was learned at Space and is now [fix]: unlearn [typed], learn [fix], in [context], as
         * a correction at Space is learned (if this field learns).
         */
        fun relearn(typed: String, fix: String, context: TypingContext)

        /**
         * [late]'s word is now [fix] in the field. [undoable]: it is right before the cursor, so Delete's
         * first press may bring the typed word back, as after a correction at Space.
         */
        fun corrected(late: LateCorrection, fix: String, undoable: Boolean)
    }

    /** The question [decide] found no answer to, for [committed]. */
    private var missed: SuggestionEngine.Query? = null

    /** The word committed as typed whose correction is still coming, if any. */
    var pending: LateCorrection? = null
        private set

    /**
     * The answer that decides how the word of [query] is committed: the one in hand, never waited for
     * ([waitMs] 0, Space, a mark, an emoji pick), or one that comes within [waitMs] (Enter). Null: the word
     * is committed as typed, and [committed] corrects it when the answer comes.
     */
    fun decide(query: SuggestionEngine.Query, waitMs: Long = 0L): SuggestionEngine.Answer? {
        val answer = if (waitMs <= 0L) engine.spaceAnswer(query) else engine.await(query, waitMs)
        missed = if (answer == null) query else null
        return answer
    }

    /**
     * The word [typed] and its [separator] were just committed in [context], right before the cursor: when
     * [decide] had no answer for it, its correction is applied when it comes.
     */
    fun committed(typed: String, separator: String, context: TypingContext) {
        val query = missed ?: return
        missed = null
        val mirror = host.mirror
        if (!mirror.tracking) return
        val late = LateCorrection(typed, separator, context, mirror.expectedStart)
        pending = late
        engine.answerLate(query) { answer -> answered(late, answer.result.autoCorrection) }
    }

    /**
     * [text] was just committed at the cursor, right after the pending word (a mark, a space, an emoji): the
     * correction keeps it after the word. Anything else committed there ends the wait.
     */
    fun followedBy(text: String) {
        val late = pending ?: return
        val mirror = host.mirror
        if (!mirror.tracking || host.composing.isNotEmpty() || !late.followedBy(text, mirror.expectedStart)) pending = null
    }

    /** A new field: no correction comes for a word of the last one. */
    fun clear() {
        missed = null
        pending = null
    }

    /** [late]'s answer came: [fix] is applied in place if the person has not moved on. */
    private fun answered(late: LateCorrection, fix: String?) {
        val stats = engine.spaceWaits
        if (pending !== late) {
            // The wait ended before the answer came (another word, a jump of the cursor, a new field).
            if (fix != null && fix != late.typed) stats.lateLost()
            return
        }
        pending = null
        val editor = host.editor() ?: return
        val mirror = host.mirror
        val tracking = mirror.tracking
        // The next word may already be under way right after it: that word is kept as it is.
        val word = host.composing
        val replacement = late.replacement(
            fix,
            word,
            selStart = if (tracking) mirror.expectedStart else -1,
            selEnd = if (tracking) mirror.expectedEnd else -1,
        ) {
            if (word.isEmpty()) {
                mirror.at(late.at, late.at) ?: host.textBeforeCursor(late.committed.length + 1)
            } else {
                mirror.known() ?: LateCorrection.beforeWord(host.textBeforeCursor(late.committed.length + word.length + 1), word)
            }
        }
        if (replacement == null || fix == null) {
            if (fix != null && fix != late.typed) stats.lateLost()
            return
        }
        late.apply(replacement, word, editor, mirror)
        host.relearn(late.typed, fix, late.context)
        stats.lateApplied()
        // Delete undoes it only as it would have at Space: right after it, with nothing typed since.
        host.corrected(late, fix, undoable = word.isEmpty() && late.after.isEmpty())
    }
}
