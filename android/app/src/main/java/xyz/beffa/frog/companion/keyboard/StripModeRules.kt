package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.round

/**
 * What the strip shows; exactly one at a time, decided by [StripModeRules]. [StripModeRules] never resolves
 * to [EMPTY] (Gboard's strip goes from one kind of content to the next in one frame); it stays for
 * callers that handle every mode. [RESTORE] is the text a swipe across Delete took, plain and centred
 * ([Strip.ChipKind.RESTORE]); [UNDO] is a paste's Undo pill.
 */
enum class StripMode { PANEL_HEADER, AUTOFILL, SUGGESTIONS, CHIP, UNDO, RESTORE, NUMBER_ROW, TOOLBAR, EMPTY }

/** Which keyboard the strip tops: its measured nudges differ per mode ([StripGeometry.layout]). */
enum class StripLayout { DOCKED, ONE_HANDED, FLOATING }

/**
 * The strip around a space-bar cursor drag, as in Gboard's rec_accent_cursor: [FROZEN] while the space
 * bar is a trackpad (the strip keeps what it showed when the drag began: no rebuild, taps ignored), then
 * [SETTLING] from the lift until the strip for the new cursor position is ready (it still shows what it
 * held, at most [StripModeRules.SETTLE_MS]), then [LIVE] again: one frame from the old to the new content.
 */
enum class StripHold { LIVE, FROZEN, SETTLING }

/**
 * The single place that decides what the strip shows, as Gboard does:
 * an open panel's header first, then a password manager's chips, then suggestions while there are
 * words to show (the word being typed, else next-word predictions), then the text a swipe across Delete
 * took or a paste's Undo, then the centred chip (a recent clip), then the number row of a password field,
 * and otherwise the toolbar. While a finger swipes across Delete the strip is idle (the clip on offer,
 * the number row or the toolbar), never words. A space-bar cursor drag holds the strip ([StripHold]).
 * Pure, so every captured scene is a JVM test.
 */
object StripModeRules {
    /**
     * Longest the strip keeps what it shows while words it needs are computed: a cursor drag's content
     * after the lift, or a chip, Undo or the toolbar while the first letter's words come; then it shows
     * the new state without them (they follow when ready). Gboard switches in one frame, its words 0 to
     * 126 ms after the letter (r06, r07, r07c), so nothing waits on purpose and nothing blocks.
     */
    const val SETTLE_MS = 150L

    /** The field as far as the strip cares: its [inputType] (EditorInfo.inputType). */
    data class FieldInfo(val inputType: Int) {
        val password: Boolean get() = isPassword(inputType)
        val pad: Boolean get() = isPad(inputType)
    }

    /**
     * What else is going on: a panel is open, autofill chips came in, the suggestion slots hold at least
     * one word or emoji, and which chip (if any) is on offer.
     */
    data class State(
        val panelOpen: Boolean = false,
        val autofill: Boolean = false,
        val words: Boolean = false,
        val chip: Strip.ChipKind? = null,
        /** A cursor drag's hold, and what the strip showed when the drag began ([held]). */
        val hold: StripHold = StripHold.LIVE,
        val held: StripMode = StripMode.TOOLBAR,
        /** A finger swipes across Delete: the strip is idle until the lift ([resolve]). */
        val deleteSwiping: Boolean = false,
    )

    fun resolve(field: FieldInfo, state: State): StripMode =
        resolve(field.password, state.panelOpen, state.autofill, state.words, state.chip, state.hold, state.held, state.deleteSwiping)

    /**
     * Allocation-free form for drawing. While a cursor drag [hold]s the strip (frozen or settling) it
     * keeps [held]; an open panel and a password manager's chips are never held back. While a finger
     * is [deleteSwiping], the strip is idle as Gboard's is from the drag's start to the lift (rec_undo_chip
     * r18c: the clip chip, centred, from 17-72 px of travel on, also after a committed word hid it): the
     * chip on offer ([ClipChipState.chip] with deleteSwiping), else the number row of a password field,
     * else the toolbar; never words, nor the text an earlier swipe took.
     */
    fun resolve(
        password: Boolean,
        panelOpen: Boolean,
        autofill: Boolean,
        words: Boolean,
        chip: Strip.ChipKind?,
        hold: StripHold = StripHold.LIVE,
        held: StripMode = StripMode.TOOLBAR,
        deleteSwiping: Boolean = false,
    ): StripMode {
        val live = when {
            panelOpen -> StripMode.PANEL_HEADER
            autofill -> StripMode.AUTOFILL
            deleteSwiping -> when (chip) {
                null, Strip.ChipKind.RESTORE -> if (password) StripMode.NUMBER_ROW else StripMode.TOOLBAR
                Strip.ChipKind.UNDO -> StripMode.UNDO
                else -> StripMode.CHIP
            }
            words -> StripMode.SUGGESTIONS
            chip == Strip.ChipKind.RESTORE -> StripMode.RESTORE
            chip == Strip.ChipKind.UNDO -> StripMode.UNDO
            chip != null -> StripMode.CHIP
            password -> StripMode.NUMBER_ROW
            else -> StripMode.TOOLBAR
        }
        if (hold == StripHold.LIVE || !holdable(live)) return live
        // Only content the strip still has is held: never an empty strip, nor logins or a panel gone meanwhile.
        return if (holdable(held)) held else live
    }

    /** Panel headers and logins are never held back, and there is nothing to hold in an empty strip. */
    private fun holdable(mode: StripMode): Boolean =
        mode != StripMode.PANEL_HEADER && mode != StripMode.AUTOFILL && mode != StripMode.EMPTY

    /**
     * The chip a password manager's row leads with ([AutofillRow.setLeadingChip]): the strip's [chip]
     * while its logins are [autofillShowing], whatever its kind (a clip, link, Mac clip or Undo) and
     * masked as it is (in password fields), else none. [resolve] still puts the logins above the chip;
     * the row draws the chip with the strip's own renderer before them, so a login never takes the
     * place of the chip Gboard shows there (extras_autofill, r03 to r11: the masked clip chip). The text
     * a swipe across Delete took is no chip: it never leads the logins, which cover it.
     */
    fun autofillLead(chip: Strip.Chip?, autofillShowing: Boolean): Strip.Chip? =
        if (autofillShowing && chip?.kind != Strip.ChipKind.RESTORE) chip else null

    /**
     * How long a rebuild keeps the strip as it is, untouched and asking for no words, after a swipe across
     * Delete lifted: until its text shows ([DeleteUndo.msUntilSwipeShows], about a frame), so the strip goes
     * from the swipe's idle look to that text in one frame, never through next-word predictions or the
     * toolbar. An answer that comes meanwhile is not needed: the rebuild when the text shows asks for none.
     * Null when the rebuild goes ahead: no swipe's text to come, or an emoji search, whose strip is its own.
     */
    fun holdsForSwipeText(msUntilSwipeShows: Long?, emojiSearch: Boolean): Long? =
        if (emojiSearch || msUntilSwipeShows == null || msUntilSwipeShows <= 0L) null else msUntilSwipeShows

    /**
     * Whether a rebuild keeps the strip as it is while words not computed yet come ([Words.Hold]): only
     * for a word being [typed] while the strip [showing] is something its words replace, so the first
     * letter never shows a frame of another state (Undo, then the toolbar, then words). Suggestions
     * already showing stay until the new ones come anyway, and words never cover a panel header or a
     * password manager's logins.
     */
    fun waitsForWords(typed: Boolean, showing: StripMode): Boolean = typed && when (showing) {
        StripMode.CHIP, StripMode.UNDO, StripMode.RESTORE, StripMode.NUMBER_ROW, StripMode.TOOLBAR, StripMode.EMPTY -> true
        StripMode.SUGGESTIONS, StripMode.AUTOFILL, StripMode.PANEL_HEADER -> false
    }

    /** What a rebuild does with the strip's words ([planWords]). */
    sealed class Words<out A> {
        /** The new state has no words to compute (a glide, or nothing to suggest): apply it now. */
        object None : Words<Nothing>()

        /** The words are in: apply them with the rest of the new state, in this frame. */
        data class Ready<A>(val answer: A) : Words<A>()

        /**
         * Not in yet: ask for them and apply the rest of the new state now; they follow when they arrive.
         * The strip keeps the words it shows until then (never an empty strip).
         */
        object Pending : Words<Nothing>()

        /**
         * Not in yet while a cursor drag settles, or for a word typed over a state its words replace: ask
         * for them and keep what the strip shows, so it goes from that to the new state in one frame when
         * they arrive (or [SETTLE_MS] gives up on them).
         */
        object Hold : Words<Nothing>()
    }

    /**
     * The words part of a rebuild, decided in one place and never waiting: for [query] (null when the
     * state has none), an answer that is [ready] (arrived, or computed before) is used at once. Missing,
     * they are [Words.Hold] while a cursor drag is [settling] or for a word being [typed] over a state its
     * words replace ([waitsForWords]), unless the hold already [gaveUp] after [SETTLE_MS]; otherwise
     * [Words.Pending]. Either way the caller asks for them and they follow when they arrive.
     */
    inline fun <Q : Any, A : Any> planWords(
        query: Q?,
        typed: Boolean,
        showing: StripMode,
        settling: Boolean,
        gaveUp: Boolean = false,
        ready: (Q) -> A?,
    ): Words<A> {
        if (query == null) return Words.None
        val answer = ready(query)
        return when {
            answer != null -> Words.Ready(answer)
            settling -> Words.Hold
            !gaveUp && waitsForWords(typed, showing) -> Words.Hold
            else -> Words.Pending
        }
    }

    /**
     * Where the strip's words come from: an answer already in ([latest]) or one asked for and delivered
     * later ([request]). It has no way to wait for one, so a rebuild built on it ([wordsFor]) never blocks
     * the main thread.
     */
    interface WordSource<Q : Any, A : Any> {
        /** The newest answer, when it answers [query]. */
        fun latest(query: Q): A?

        /** Whether [answer] (one just delivered) answers [query]. */
        fun answers(answer: A, query: Q): Boolean

        /** Computes [query] off the main thread; [onAnswer] runs when it is in. */
        fun request(query: Q, onAnswer: (A) -> Unit)
    }

    /**
     * The words step of a strip rebuild: [planWords] for [query] with the answer that just [arrived] or
     * the [source]'s latest, and, when they are not in ([Words.Pending], [Words.Hold]), a request whose
     * answer goes to [onAnswer]. Only [source] is used, so nothing here waits.
     */
    fun <Q : Any, A : Any> wordsFor(
        query: Q?,
        typed: Boolean,
        showing: StripMode,
        settling: Boolean,
        gaveUp: Boolean,
        arrived: A?,
        source: WordSource<Q, A>,
        onAnswer: (A) -> Unit,
    ): Words<A> {
        val words = planWords(query, typed, showing, settling, gaveUp) { q ->
            arrived?.takeIf { source.answers(it, q) } ?: source.latest(q)
        }
        if (query != null && (words == Words.Pending || words == Words.Hold)) source.request(query, onAnswer)
        return words
    }

    /** Text password fields (plain, visible and web): Gboard puts a 1-0 number row in the strip. */
    fun isPassword(inputType: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    }

    /** Number, phone and date fields get a stand-alone pad. */
    fun isPad(inputType: Int): Boolean = when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> true
        else -> false
    }

    /**
     * Whether a run of deletes may offer Undo here: not in passwords (no copy of them is kept) and not
     * on the stand-alone pads, which have no strip to offer it in.
     */
    fun deleteUndoAllowed(inputType: Int): Boolean = !isPassword(inputType) && !isPad(inputType)

    /** Grid and Mac buttons: hidden in password fields (Gboard shows only the digits or the chip there). */
    fun showsSideButtons(mode: StripMode, password: Boolean): Boolean = mode == StripMode.PANEL_HEADER || !password

    /**
     * Stand-alone pads show only the keys unless a login is waiting: Gboard's number and phone pads
     * offer no clip, number row or toolbar (rest_number, rest_phone with a clip on offer).
     */
    fun collapses(mode: StripMode, pad: Boolean): Boolean =
        pad && mode != StripMode.AUTOFILL && mode != StripMode.PANEL_HEADER

    /**
     * How a word picked from the strip is learned ([UserHistory.learn]). [completed] is what the strip
     * completed: the word being typed, a held Delete's fragment as it stood ([DeleteSettle.Behind.typed],
     * "f" though nothing of it is left in the field), or "" for a next-word prediction. That word picked
     * as it stands is kept ([UserHistory.EXPLICIT]); only a next-word prediction counts as picked.
     */
    fun pickWeight(completed: String, word: String): Int =
        if (completed.isNotEmpty() && word == completed) UserHistory.EXPLICIT else 1

    /** A next-word prediction was picked ([pickWeight]): nothing was being completed. */
    fun pickIsPrediction(completed: String): Boolean = completed.isEmpty()

    /** True when the slots hold something to draw: a toolbar shows instead of three empty slots. */
    fun hasWords(words: List<String>, emoji: List<String>): Boolean {
        if (emoji.isNotEmpty()) return true
        for (i in words.indices) if (words[i].isNotEmpty()) return true
        return false
    }
}

/**
 * When the strip goes from a chip, Undo or the toolbar to the words of the first letter typed over it
 * ([StripModeRules.waitsForWords]). Gboard's rec_typing, first key to chip gone over ten runs (r07c to
 * r11, both themes): 41 to 122 ms, median about 57, never in the key's own frame; Frog's was 0 to 82 ms
 * and in the key's frame in four runs, whenever its words were in before the next frame. Gboard also
 * shows the words of an earlier prefix while the word goes on (r11 light at 0.737 s: "how | hey" for "h"
 * with "hel" typed).
 *
 * So, counted from the first letter's commit ([decide]'s heldSinceMs): the word's own words, or those of
 * an earlier prefix of the same word, show no sooner than [MIN_MS]; before that they [Decision.Wait] for
 * it. An earlier prefix's words ([Decision.Show] stale) show only over a state the words replace, never
 * over words, never bold, and the word's own replace them when they come. [StripModeRules.SETTLE_MS]
 * stays the cap. Pure, so it is tested on the JVM.
 */
object FirstLetterSwitch {
    /** The earliest the first letter's words replace the state the strip holds, after the letter's commit. */
    const val MIN_MS = 45L

    sealed class Decision {
        /** Switch to these words now; [stale] when they answer an earlier prefix of the word (never bold). */
        data class Show(val stale: Boolean) : Decision()

        /** Keep the state the strip holds until [untilMs], then switch to these words (or newer ones). */
        data class Wait(val untilMs: Long) : Decision()

        /** These words are not for the strip: it keeps what it holds. */
        object Drop : Decision()
    }

    private val SHOW = Decision.Show(stale = false)
    private val SHOW_STALE = Decision.Show(stale = true)

    /**
     * What to do with words that answer [answerQuery] at [nowMs] while the strip, holding [holdingOver]
     * since the first letter's commit at [heldSinceMs], waits for [currentQuery]'s (both the word as
     * typed). The word's own words always qualify; an earlier prefix's only inside the same word
     * ([sameWordPrefix]) and only over a state its words replace.
     */
    fun decide(heldSinceMs: Long, nowMs: Long, answerQuery: String, currentQuery: String, holdingOver: StripMode): Decision {
        val stale = answerQuery != currentQuery
        if (stale && (!sameWordPrefix(answerQuery, currentQuery) || !staleShowsOver(holdingOver))) return Decision.Drop
        val until = heldSinceMs + MIN_MS
        if (nowMs < until) return Decision.Wait(until)
        return if (stale) SHOW_STALE else SHOW
    }

    /**
     * True when [prefix] is a non-empty start of [word] with only word characters after it: the same
     * word typed on ("h" of "hel"), not one ended by a space or a mark ("he" of "he ").
     */
    fun sameWordPrefix(prefix: String, word: String): Boolean {
        if (prefix.isEmpty() || !word.startsWith(prefix)) return false
        for (i in prefix.length until word.length) if (!TextRules.isWordChar(word[i])) return false
        return true
    }

    /** States an earlier prefix's words may replace: those the first letter's words replace. */
    private fun staleShowsOver(mode: StripMode): Boolean = when (mode) {
        StripMode.CHIP, StripMode.UNDO, StripMode.RESTORE, StripMode.TOOLBAR, StripMode.NUMBER_ROW, StripMode.EMPTY -> true
        StripMode.SUGGESTIONS, StripMode.AUTOFILL, StripMode.PANEL_HEADER -> false
    }

    /**
     * The strip for an earlier prefix's [suggestions] while [typed] is the word ([Decision.Show] stale):
     * the word as typed on the left, as a pick of it commits it, never the prefix ("hel", not "h", so a
     * tap there never cuts the word back to it); the prefix's words after it but the prefix itself and
     * anything else the word already goes past ("h", "he" with "hel" typed), none of them bold and no
     * emoji (both were the prefix's, not the word's).
     */
    fun staleSlots(typed: String, suggestions: List<String>): TextRules.StripSlots =
        TextRules.arrangeStrip(typed, suggestions.filter { !typed.startsWith(it, ignoreCase = true) }, autoCorrection = null)
}

/**
 * The service's wait for a first letter's words ([FirstLetterSwitch]), over answers of type [A]: when the
 * letter was committed ([since]), the words kept for the switch at the floor ([buffered]), and what an
 * answer in hand does ([offer]). Pure, so the service's steps are tested on the JVM with a fake clock.
 */
class FirstLetterHold<A : Any> {
    /** When the first letter was committed (uptime ms); -1 when no first letter waits. */
    var since = -1L
        private set

    /** The best words in hand for the switch at the floor ([Step.Wait]); a newer one replaces them. */
    var buffered: A? = null
        private set

    val active: Boolean get() = since >= 0

    /**
     * A key made the word [wordLength] letters long at [nowMs]; [replacesShowing] when the strip shows a
     * state its words replace ([StripModeRules.waitsForWords]). A first letter there starts the clock. A
     * clock older than [StripModeRules.SETTLE_MS] is an earlier word's whose hold never reached its end
     * (a rebuild a space-bar drag froze): it restarts, so this word never switches in its key's frame.
     *
     * [choiceClosing]: the letter is a long-press panel's choice, typed as the panel starts to linger
     * ([ChoiceCloseGate.isClosing]). It starts no clock and ends any an earlier word left: the lingering
     * panel already covers the key's own frame, and the strip goes from it straight to the words in the
     * panel's last frame (KeyboardView.Listener.onChoicesLastFrame), or in the frame the panel goes when
     * they come late, as Gboard's does (rec_accent_cursor r09-r12, eight runs: never the chip alone after
     * the panel; r16, r07c-r15c: 15 of 20 runs show the panel's last frame over the words). A clock there
     * kept the chip on screen for the rest of [FirstLetterSwitch.MIN_MS]
     * once the panel was gone (r12, both themes: one frame of the chip alone between panel and words).
     */
    fun noteLetter(nowMs: Long, wordLength: Int, replacesShowing: Boolean, choiceClosing: Boolean = false) {
        if (wordLength != 1) return
        if (choiceClosing) {
            end()
            return
        }
        if (!replacesShowing) return
        if (since >= 0 && nowMs - since <= StripModeRules.SETTLE_MS) return
        since = nowMs
        buffered = null
    }

    /** What the strip does with an answer while a first letter waits ([offer]). */
    sealed class Step<out A> {
        /** Show [answer] now; [stale] when it is not the word's own ([FirstLetterSwitch.staleSlots]). */
        data class Show<A>(val answer: A, val stale: Boolean) : Step<A>()

        /** Keep the state shown; switch at [untilMs] to [buffered]. */
        data class Wait(val untilMs: Long) : Step<Nothing>()

        /** Not for this wait: the strip goes on as it would without one. */
        object Pass : Step<Nothing>()
    }

    /**
     * [candidate], answering [candidateTyped] ([exact] when it answers the strip's question itself, its
     * context included), offered at [nowMs] while [currentTyped] is the word and the strip shows [showing].
     */
    fun offer(nowMs: Long, candidate: A, candidateTyped: String, exact: Boolean, currentTyped: String, showing: StripMode): Step<A> {
        if (!active) return Step.Pass
        return when (val d = FirstLetterSwitch.decide(since, nowMs, candidateTyped, currentTyped, showing)) {
            is FirstLetterSwitch.Decision.Show -> Step.Show(candidate, d.stale || !exact)
            is FirstLetterSwitch.Decision.Wait -> {
                buffered = candidate
                Step.Wait(d.untilMs)
            }
            FirstLetterSwitch.Decision.Drop -> Step.Pass
        }
    }

    /** The wait is over: the words showed, the cap gave up on them, or the strip went elsewhere. */
    fun end() {
        since = -1L
        buffered = null
    }
}

/**
 * What the strip shows once Delete is up, from the text before the cursor ([before]), the first
 * character after it ([after], null or empty at the field end), whether the press was [held] and the
 * first character its last delete took ([lastDeleted]).
 *
 * A tap follows the text as it is now ([Recompose], [Predict], [Idle]). After a held run Gboard's strip
 * is one update behind: it shows the strip for the text as it stood before the run's last delete (the
 * text now and [lastDeleted]), with nothing composed and nothing put back. Seven runs of rec_delete_hold
 * (a 4 s hold from the end of "The quick brown fox … dinner"), the clip chip up throughout the hold and
 * the strip updated once, about 56 ms after the last delete:
 * - r06, r07 and r08 stopped at "The quick brown|" (72 deleted, the last delete took the space before
 *   "fox") and showed the words after "brown" ("bag | is | and"): [Predict] with afterWord.
 * - r07c and r09, light and dark, stopped at "The quick brown |" (71 deleted, the last delete took the
 *   "f" of "fox") and showed the completions of "f" ("f | for | fine"): [Behind].
 * Round 9 settled on the text as it stands instead and showed "eyes | hair | is" at 71, another kind of
 * content than Gboard's; round 10 goes back to one behind.
 *
 * Those one-behind completions ignore the words before the fragment. In r23c Gboard light stopped at
 * "The quick brown f|" (70 deleted) and showed "fo | for | football", dark at "The quick brown |" (71)
 * and showed "f | for | from", while its rec_rollover, "f" typed after "brown ", shows "f | fox | for":
 * the model knows brown -> fox, the one-behind strip does not use it. So [DeleteSettle.Behind.queryContext]
 * asks without the words before (Frog had shown "fo | fox | for"), except in Schweizerdeutsch.
 */
sealed interface DeleteSettle {
    /**
     * A tap that leaves the cursor right after word characters, with no word character after it: the
     * word is taken up again for its completions. Also a held run whose fragment is no word on its own
     * ("me@gm", "abc123").
     */
    object Recompose : DeleteSettle

    /**
     * The next word is predicted in [context]: after a word and a separator ("The quick brown "), or, when
     * a held run stopped right after a whole word ([afterWord], "The quick brown|"), after that word. The word is
     * left as it is; the next letter takes it up again ([HeldDeleteWord]).
     */
    data class Predict(val context: TypingContext, val afterWord: Boolean = false) : DeleteSettle

    /**
     * A held run whose last delete took a letter of a word ("The quick brown f" held back to
     * "The quick brown |"): the strip shows the completions of that word as it stood before the last
     * delete ([typed], "f") after the words before it ([context]), as Gboard's one-behind strip does:
     * [typed] verbatim in the left slot, nothing composed, nothing underlined, nothing corrected. A pick
     * replaces what is [left] of the word in the field ("The quick bro|" from "brow" picks "brown" as
     * "The quick brown ") and goes in with its space; when nothing is left ("f" gone) it goes in at the
     * cursor ("The quick brown for "). A letter takes [left] up again ("bro" + "w" composes "brow") or,
     * with nothing left, starts a new word; anything else ends it ([HeldDeleteWord.behindAt]).
     */
    data class Behind(val typed: String, val context: TypingContext) : DeleteSettle {
        /** What of the word is still in the field, right before the cursor: [typed] without the letter the last delete took. */
        val left: String get() = typed.substring(0, typed.length - 1)

        /**
         * The context the strip's completions of [typed] are asked in: [context] without its words (only
         * whether a sentence starts stays), as Gboard's one-behind strip shows the same words after
         * "The quick brown " as anywhere ("fo | for | football", r23c). With Schweizerdeutsch among
         * [languages] it is [context] as it is: there the person's own next words lead, and its behaviour
         * stays as it was. A pick still goes in, and is learned, after [context]'s words.
         */
        fun queryContext(languages: List<SuggestionLanguage>): TypingContext =
            if (SuggestionLanguage.GSW in languages) context
            else context.copy(previous = null, beforePrevious = null, third = null, firstOfSentence = 0)
    }

    /** An empty field, a sentence start ("Hi. "), mid-token ("me@") or inside a word: the strip is idle (chip or toolbar). */
    object Idle : DeleteSettle

    companion object {
        fun after(before: CharSequence, after: CharSequence?, held: Boolean = false, lastDeleted: Char? = null): DeleteSettle {
            val wordAfter = !after.isNullOrEmpty() && TextRules.isWordChar(after[0])
            if (held && lastDeleted != null && !wordAfter) heldRun(before, lastDeleted)?.let { return it }
            if (before.isNotEmpty() && TextRules.isWordChar(before[before.length - 1])) {
                return if (wordAfter) Idle else Recompose
            }
            if (wordAfter) return Idle
            val context = BeforeCursorMirror.nextWordContext(before) ?: return Idle
            return if (TextRules.showsToolbarAt(context)) Idle else Predict(context)
        }

        /**
         * A held run's strip, one behind: for the text before its last delete ([before] and [lastDeleted]).
         * Null where that is what a tap gives: once the field is empty, after a separator that follows a
         * separator ("Hi. " after its space), or for a token that is no word on its own ("me@gm", "abc123").
         */
        private fun heldRun(before: CharSequence, lastDeleted: Char): DeleteSettle? {
            if (before.isEmpty()) return null
            if (!TextRules.isWordChar(lastDeleted)) {
                // It took the separator after a word: the words after that word, the word left as it is.
                if (!TextRules.isWordChar(before[before.length - 1])) return null
                return TextRules.typingContext(before).takeIf { it.previous != null }?.let { Predict(it, afterWord = true) }
            }
            // It took a letter: the completions of the word it was part of, as that word stood.
            var start = before.length
            while (start > 0 && TextRules.isWordChar(before[start - 1])) start--
            val head = before.subSequence(0, start)
            val typed = TextRules.wordBefore(StringBuilder(before.length - start + 1).append(before, start, before.length).append(lastDeleted))
            // A token glued to the text before it ("me@gm") or with digits ("abc123") is no word.
            if (typed.isEmpty() || typed.any { it.isDigit() } || TextRules.inhibitsAutocorrect(head)) return null
            return Behind(typed, TextRules.typingContext(head))
        }

        /**
         * When the strip settles as Delete goes up. The editor has already reported where the last delete
         * left the cursor when the keyboard follows its own edits ([tracking]) and the reported selection
         * [selStart]..[selEnd] is where they lead ([expectedStart]..[expectedEnd]): a held run's reports
         * arrive during the hold, so it settles [Wait.NONE]. A tap's report comes after the release
         * ([Wait.REPORT]). After a key event the keyboard did not follow (an editor that gives no text,
         * or after the mirror was cleared) nothing says whether its report is still on its way: the strip
         * settles on the next report or, when none comes within [QUIET_MS], on the last one
         * ([Wait.REPORT_OR_QUIET]), so a later, unrelated report (a tap elsewhere) never settles it.
         */
        fun waitAtRelease(tracking: Boolean, expectedStart: Int, expectedEnd: Int, selStart: Int, selEnd: Int): Wait = when {
            !tracking -> Wait.REPORT_OR_QUIET
            expectedStart == selStart && expectedEnd == selEnd -> Wait.NONE
            else -> Wait.REPORT
        }

        /** How long after the release a report of an untracked delete is still waited for. */
        const val QUIET_MS = 100L
    }

    /** What the strip waits for before it settles after Delete goes up ([waitAtRelease]). */
    enum class Wait { NONE, REPORT, REPORT_OR_QUIET }
}

/**
 * Where a held Delete left the strip one behind ([DeleteSettle]), nothing composed: right after a word
 * ([DeleteSettle.Predict] with afterWord: the words after it while the word stays as it is) or after a
 * fragment's last letter went ([DeleteSettle.Behind]: that fragment's completions as it stood). The next
 * letter typed right there takes the word before the cursor up again ("brown" + "s" composes "browns",
 * "bro" + "w" composes "brow"; after a space there is none, so it starts a new word). A suggestion
 * picked after a word puts its space after the word first; one picked from a fragment's completions
 * replaces what is left of the fragment and goes in with its space. Anything else (another key, a cursor
 * move, a new context, a new field) ends it. Pure, so it is tested on the JVM.
 */
class HeldDeleteWord {
    /** Where the run left the cursor; -1 when there is no such word. */
    var cursor = -1
        private set

    /** The context the strip predicts in, as handed to the strip ([showing] compares it by identity). */
    private var context: TypingContext? = null

    /** The fragment whose completions the strip shows ([behindAt]); null after a whole word. */
    private var behind: DeleteSettle.Behind? = null

    /** The run left the cursor at [cursor], right after the word that ends [context]. */
    fun settled(cursor: Int, context: TypingContext) {
        this.cursor = cursor
        this.context = context
        behind = null
    }

    /** The run left the cursor at [cursor], one behind: the strip completes [behind]'s fragment. */
    fun settled(cursor: Int, behind: DeleteSettle.Behind) {
        this.cursor = cursor
        this.context = null
        this.behind = behind
    }

    fun clear() {
        cursor = -1
        context = null
        behind = null
    }

    /**
     * Whether the strip still predicts after the word: nothing [composing], the cursor still where the run
     * left it, and the context it predicts in ([shown]) the one set for it. Ends it otherwise. Never for a
     * fragment's completions ([behindAt]).
     */
    fun showing(selStart: Int, selEnd: Int, composing: Boolean, shown: TypingContext?): Boolean {
        if (cursor < 0 || behind != null) return false
        if (composing || selStart != cursor || selEnd != cursor || shown !== context) {
            clear()
            return false
        }
        return true
    }

    /**
     * The fragment whose completions the strip shows while nothing is [composing] and the cursor is still
     * where the run left it; null otherwise, and then it ends.
     */
    fun behindAt(selStart: Int, selEnd: Int, composing: Boolean): DeleteSettle.Behind? {
        val b = behind ?: return null
        if (composing || selStart != cursor || selEnd != cursor) {
            clear()
            return null
        }
        return b
    }

    /** A letter typed at [selStart]..[selEnd]: true when it takes the word up again. Ends it either way. */
    fun takeForLetter(selStart: Int, selEnd: Int): Boolean {
        val resumes = cursor >= 0 && selStart == cursor && selEnd == cursor
        clear()
        return resumes
    }
}

/**
 * The hold a space-bar cursor drag puts on the strip ([StripHold]): [dragStart] freezes what the strip
 * shows, [dragEnd] starts settling (the strip is rebuilt for the new cursor at once and keeps the held
 * content only while words it needs are computed), [settle] makes it live again in the frame the new
 * content is applied. While not [live] the strip ignores taps.
 */
class StripFreeze {
    var hold: StripHold = StripHold.LIVE
        private set

    /** What the strip showed when the drag began, kept while the hold lasts. */
    var held: StripMode = StripMode.TOOLBAR
        private set

    val live: Boolean get() = hold == StripHold.LIVE

    /**
     * The space bar became a trackpad while the strip showed [showing]. A drag that starts while the
     * last one is still settling keeps what that one held: the strip was not rebuilt in between, so a
     * quick second drag still shows the words.
     */
    fun dragStart(showing: StripMode) {
        if (hold == StripHold.LIVE) held = showing
        hold = StripHold.FROZEN
    }

    /**
     * The drag ended: true when the strip must now be rebuilt for the new cursor position (it keeps
     * the held content until that rebuild [settle]s it, at most [StripModeRules.SETTLE_MS]).
     */
    fun dragEnd(): Boolean {
        if (hold != StripHold.FROZEN) return false
        hold = StripHold.SETTLING
        return true
    }

    /** The new content is applied: true when the strip turned live again. */
    fun settle(): Boolean {
        if (hold != StripHold.SETTLING) return false
        hold = StripHold.LIVE
        return true
    }

    /** A new field: live again at once. True when a hold was dropped. */
    fun reset(): Boolean {
        if (hold == StripHold.LIVE) return false
        hold = StripHold.LIVE
        return true
    }
}

/** What a touch on the strip's content row lands on, before the strip refines it (which tool, slot or digit). */
enum class StripHit { NONE, MENU, MAC, CHIP, DIGIT, TOOLS, SUGGESTIONS }

/**
 * The strip's measured layout in px, plain Kotlin so it is unit-tested. Numbers are Gboard's on a
 * 1080 px, 360 dp screen (3 px per dp): side anchors 22.8 / 23.2 dp in, the chip 32 dp tall and at
 * most 129.7 dp wide with its glyph centred 13.8 dp in and its text starting 28 dp in, the three
 * suggestion slots and their dividers, digits of the password number row over the top-row key centres.
 */
class StripGeometry(
    val width: Float,
    val height: Float,
    private val density: Float,
    /** Width scale against a 411 dp phone ([KeyboardTheme.widthScale]). */
    private val widthScale: Float,
    /** Centre of the content row below the strip top ([KeyboardTheme.stripRowCenter]). */
    val rowCenter: Float,
    /** Key area side padding ([KeyboardMetrics.sidePad]): the number row follows the key columns. */
    private val keySidePad: Float,
    /**
     * Scale of the round side buttons and their anchors' inset, and of the chip
     * ([KeyboardTheme.stripControlScale]): one-handed, Gboard's 96 px circles instead of 102.
     */
    private val controlScale: Float = 1f,
    /**
     * Scale of the suggestion words and emoji: [KeyboardTheme.stripControlScale] on the floating card,
     * which scales its strip text with its controls, as its chip text (25 px caps for the docked 32).
     */
    val textScale: Float = 1f,
    /**
     * The keys sit on whole-pixel cells ([KeyboardGeometry.cellEdges]): docked. One-handed and floating
     * cells fall where they fall, so the number row splits the key area evenly there.
     */
    private val wholePixelCells: Boolean = false,
    /**
     * The keyboard this strip tops, set from the theme ([KeyboardTheme.floating],
     * [KeyboardTheme.widthDpOverride]), never inferred from the scales: the floating and one-handed
     * chip-text and ⊞-disc nudges apply only to their own mode.
     */
    val layout: StripLayout = StripLayout.DOCKED,
) {
    private fun dp(v: Float) = v * density

    private val floatingStrip: Boolean get() = layout == StripLayout.FLOATING
    private val oneHandedStrip: Boolean get() = layout == StripLayout.ONE_HANDED

    val leftAnchorX: Float get() = dp(22.83f) * controlScale
    val rightAnchorX: Float get() = width - dp(23.17f) * controlScale
    val sideHit: Float get() = dp(46f * widthScale)

    // Round buttons' discs ----------------------------------------------------------------------------
    // Docked, Gboard draws the discs of its round buttons (⊞, the mic where Frog has its Mac button, a
    // panel header's back, switch and pencil circles) on whole pixels: 102 px across at x 18-120 and
    // 960-1062 (the switch's 810-912), y 1530-1632, with no partial edge pixel in r11 or r12, both
    // themes. That is 23 dp in from each edge and half a pixel under the row centre at 3x. The anchors
    // above, 22.83 and 23.17 dp in on a row centre that falls on a half pixel, put Frog's discs at
    // x 17.5-119.5 with every edge pixel half covered. The docked ⊞ glyph follows its disc
    // ([menuGlyphX]); the Mac and header glyphs keep the anchors. One-handed and floating Gboard's own
    // disc edges fall on fractions (one-handed x 143.2-238.1, floating 364.9-443.9), so the discs keep
    // the anchors there.

    private val wholePixelDiscs: Boolean get() = layout == StripLayout.DOCKED

    /** Centre of the left disc (⊞, a header's back circle): [dockedLeftDiscX] docked, else the anchor. */
    val leftDiscX: Float get() = if (wholePixelDiscs) dockedLeftDiscX(density, controlScale) else leftAnchorX

    /** Centre of the right disc (the Mac button, a header's pencil or settings circle). */
    val rightDiscX: Float get() = if (wholePixelDiscs) dockedRightDiscX(width, density, controlScale) else rightAnchorX

    /** Centre line of the discs on a row centred on [rowCenterY]: [dockedDiscY] docked. */
    fun discY(rowCenterY: Float): Float = if (wholePixelDiscs) dockedDiscY(rowCenterY, density, controlScale) else rowCenterY

    /**
     * Centre of a header switch's circle: docked, [clipToggleX] moved as the right disc is (Gboard's
     * x 810-912 at 3x) and put on the pixel grid ([wholePixelDiscCenter]).
     */
    val clipToggleDiscX: Float get() = if (!wholePixelDiscs) clipToggleX else
        wholePixelDiscCenter(clipToggleX + (width - dp(DISC_INSET_DP) * controlScale - rightAnchorX), menuDiscRadius)

    // Features (⊞) button ----------------------------------------------------------------------------

    /** Gboard's accent disc behind the ⊞ glyph: 102 px (x 18-120) at 3x, 96 px one-handed. */
    val menuDiscRadius: Float get() = dp(MENU_DISC_DP) * controlScale

    /**
     * The ⊞ glyph's centre. Floating, Gboard's disc and ⊞ sit [FLOATING_MENU_DISC_NUDGE_DP] right of and
     * below the bar's anchor and row centre: on r10's panel_floating its disc edges are 0.2 px right and
     * 0.6 px lower than Frog's, its ⊞ ink 1 px right and 0.5 px lower, and the pair matches best moved
     * (0.75, 0.75) px in both themes. Elsewhere it is the disc's centre, [leftDiscX] and [discY]: docked,
     * Gboard's ⊞ (x 45-93, y 1557-1605 at 3x) is centred on its whole-pixel disc at (69, 1581), where the
     * anchor and row centre put Frog's half a pixel up and left, every edge smeared over two pixels.
     * One-handed those are still the anchor and the row centre.
     */
    val menuGlyphX: Float get() = if (floatingStrip) leftAnchorX + dp(FLOATING_MENU_DISC_NUDGE_DP) else leftDiscX
    fun menuGlyphY(rowCenterY: Float): Float =
        if (floatingStrip) rowCenterY + dp(FLOATING_MENU_DISC_NUDGE_DP) else discY(rowCenterY)

    /** The disc's centre: floating, the glyph's (nudged with it); elsewhere [leftDiscX], [discY]. */
    val menuDiscCenterX: Float get() = if (floatingStrip) menuGlyphX else leftDiscX
    fun menuDiscCenterY(rowCenterY: Float): Float = if (floatingStrip) menuGlyphY(rowCenterY) else discY(rowCenterY)

    // Chip ------------------------------------------------------------------------------------------
    // Gboard scales the whole chip (height, radius, glyph, text and its paddings) like its round side
    // buttons ([controlScale]): one-handed a 89 x 342 px chip, floating a 75 x 261 px one, its text
    // 30 and 25 px tall instead of 32.

    val chipHeight: Float get() = dp(CHIP_HEIGHT_DP) * controlScale
    val chipTop: Float get() = round(rowCenter - chipHeight / 2f)
    val chipBottom: Float get() = chipTop + round(chipHeight)
    val chipRadius: Float get() = dp(8f) * controlScale
    /** Square the chip glyph is drawn in ([ChipGlyphs]: its board is 43 x 45 px of a 54 px box at 3x). */
    val chipIconBox: Float get() = dp(CHIP_ICON_BOX_DP) * controlScale

    /** The label's text size for [textSize], the unscaled [CHIP_TEXT_SP] in px. */
    fun chipTextSize(textSize: Float): Float = textSize * controlScale

    /**
     * The letter spacing the label is measured with for the pill's width and [chipFits]:
     * [CHIP_LETTER_SPACING] docked, where it takes the face to Gboard's "Call Anna b..." (253 px of
     * ink). A scaled chip's, none: Gboard's one-handed "Call Anna ..." and floating "Call Ann..."
     * (148 px) are near the face's own advances at the scaled size, where the docked spacing drew 216
     * and 153.
     */
    val chipLetterSpacing: Float get() = if (controlScale < 1f) 0f else CHIP_LETTER_SPACING

    /**
     * The letter spacing the label is drawn and cut with: [chipLetterSpacing], except a one-handed label
     * cut to the widest pill ([fits] false), which takes [CHIP_ONE_HANDED_LETTER_SPACING]: Gboard's
     * "Call Anna ..." (210-211 px) is between the face's own 208 and the docked spacing's 216, its
     * ellipsis 2 px right of where none puts it. Only that cut label was measured, so a label that fits
     * keeps its pill and text as they were; a cut label's pill is the widest either way.
     */
    fun chipTextLetterSpacing(fits: Boolean): Float =
        if (oneHandedStrip && !fits) CHIP_ONE_HANDED_LETTER_SPACING else chipLetterSpacing

    private val chipTextStart: Float get() = dp(CHIP_TEXT_DP) * controlScale
    private val chipTextEnd: Float get() = dp(CHIP_END_DP) * controlScale

    /**
     * Widest chip this strip allows. Gboard's spans the same 3.64 key columns in every mode: 389 px
     * over 106.8 px columns docked, 342 over 93.6 one-handed and 261 over 71.4 floating. At most its
     * 129.7 dp (a wider phone keeps that), and clear of the side buttons.
     */
    private val chipMaxWidth: Float
        get() = min(dp(CHIP_MAX_DP) * min(1f, keyColumn / dp(CHIP_REF_COLUMN_DP)), width - 2f * (sideHit + dp(4f)))

    /** True when text [textWidth] px wide fits the chip without an ellipsis. */
    fun chipFits(textWidth: Float): Boolean = chipTextStart + textWidth + chipTextEnd <= chipMaxWidth

    /** Chip width for a label [textWidth] px wide (null when the strip is too narrow for any chip). */
    fun chipWidth(textWidth: Float): Float? {
        val max = chipMaxWidth
        val least = dp(CHIP_MIN_DP) * controlScale
        if (max < least) return null
        return (chipTextStart + textWidth + chipTextEnd).coerceIn(least, max)
    }

    /** Gboard centres the chip on its left pixel column: 345..733 for its 389 px chip. */
    fun chipLeft(chipWidth: Float): Float = floor((width - chipWidth) / 2f)
    fun chipIconCenterX(chipLeft: Float): Float = chipLeft + dp(CHIP_ICON_DP) * controlScale
    fun chipTextX(chipLeft: Float): Float = chipLeft + chipTextStart

    /**
     * Where the label's text is drawn: [chipTextX] docked. Floating, its text sits
     * [FLOATING_CHIP_TEXT_DX_DP] left of its room's start; one-handed, a cut label ([fits] false, drawn
     * with [chipTextLetterSpacing]) [ONE_HANDED_CHIP_TEXT_DX_DP]. The cut and the masked dots keep the
     * room's start, so the cut is the same.
     */
    fun chipLabelX(chipLeft: Float, fits: Boolean): Float = chipTextX(chipLeft) + when {
        floatingStrip -> dp(FLOATING_CHIP_TEXT_DX_DP)
        oneHandedStrip && !fits -> dp(ONE_HANDED_CHIP_TEXT_DX_DP)
        else -> 0f
    }

    /**
     * The label's baseline in a chip centred on [chipCenterY], for a face whose metrics are [ascent] and
     * [descent]: the text's box centred on the chip, and floating [FLOATING_CHIP_TEXT_DY_DP] lower.
     */
    fun chipTextBaseline(chipCenterY: Float, ascent: Float, descent: Float): Float =
        chipCenterY - (ascent + descent) / 2f + if (floatingStrip) dp(FLOATING_CHIP_TEXT_DY_DP) else 0f

    /**
     * Right edge the label may reach. A long clip's label (with its ellipsis) may run to 32 px before
     * the edge: 273 px of the widest chip, between "Call Anna b…" (about 265 px at 14.9 sp with its
     * letter spacing) and "Call Anna ba…" (about 289 px), so a sub-pixel difference on a device cannot
     * move the cut. "Call Anna back" is cut to Gboard's "Call Anna b…", whose ink ends 50 px before the
     * edge. A scaled chip keeps [CHIP_SCALED_ELLIPSIS_END_DP] (scaled) instead, the middle of the room
     * between Gboard's cut and the next longer one in both modes: one-handed "Call Anna …" (215 px of
     * advance) but not "Call Anna b…" (239), floating "Call Ann…" (153) but not "Call Anna…" (171).
     */
    fun chipTextLimit(chipRight: Float, fits: Boolean): Float {
        val end = when {
            fits -> CHIP_END_DP
            controlScale < 1f -> CHIP_SCALED_ELLIPSIS_END_DP
            else -> CHIP_ELLIPSIS_END_DP
        }
        return chipRight - dp(end) * controlScale
    }

    // Masked chip: Gboard draws a password field's or a sensitive clip's label as one round dot per
    // character, 10.3 px across on an 18 px pitch, each centred in its 18 px (rest_password: 14 dots for
    // "Call Anna back", a 372 px chip).

    /** Width of a masked label of [count] dots. */
    fun maskLabelWidth(count: Int): Float = count * maskDotPitch

    val maskDotPitch: Float get() = dp(MASK_DOT_PITCH_DP) * controlScale
    val maskDotRadius: Float get() = dp(MASK_DOT_DIAMETER_DP) * controlScale / 2f

    /**
     * How many of [count] dots fit in [avail] px of label. The chip is drawn [round]ed to whole pixels,
     * which can take up to half a pixel off the room its unrounded width was sized for, so half a pixel
     * of slack keeps a scaled chip's last dot (one-handed, 8 dots: 135.06 px of room for 135.53).
     */
    fun maskDotsThatFit(count: Int, avail: Float): Int =
        min(count, floor((avail + 0.5f) / maskDotPitch).toInt()).coerceAtLeast(0)

    /** Centre of dot [i] of a label starting at [textX]. */
    fun maskDotCenterX(textX: Float, i: Int): Float = textX + maskDotPitch * (i + 0.5f)

    /** The dots' centre line, a little below the chip's middle like a bullet's. */
    fun maskDotCenterY(chipCenterY: Float): Float = chipCenterY + dp(MASK_DOT_DY_DP) * controlScale

    // Suggestions ------------------------------------------------------------------------------------

    /** Left edge of the suggestion slots (Gboard: 129.5 px of 1080). */
    val suggestionLeft: Float get() = dp(SUGGESTION_LEFT_DP * widthScale)

    /** Right edge of the suggestion slots (Gboard: 943.4 px of 1080). */
    val suggestionRight: Float get() = width - dp(SUGGESTION_RIGHT_DP * widthScale)

    /**
     * Left edge of suggestion slot [i] (0..2); [i] = 3 gives the right edge of the last slot. The side
     * slots are equally wide and the centre one takes [CENTRE_SHARE] (Gboard: 260 | 293 | 260 px).
     */
    fun slotEdge(i: Int): Float {
        val side = (suggestionRight - suggestionLeft) * (1f - CENTRE_SHARE) / 2f
        return when (i) {
            0 -> suggestionLeft
            1 -> suggestionLeft + side
            2 -> suggestionRight - side
            else -> suggestionRight
        }
    }

    /**
     * The divider before slot [i] (1 or 2), as Gboard draws it: 1 dp wide, starting at the slot's left
     * edge (x 390..392 and 683..685 at 1080 px), not centred on it.
     */
    fun dividerLeft(i: Int): Float = round(slotEdge(i))
    fun dividerRight(i: Int): Float = round(slotEdge(i) + dp(DIVIDER_DP * widthScale))

    /**
     * The baseline of the strip's words: their text box ([ascent]..[descent], Paint.getFontMetrics at the
     * word size) centred on the content row's centre [rowCenterY]. The suggestions and the restore line
     * share it (Gboard: both on y 1611 at 3x).
     */
    fun wordBaseline(rowCenterY: Float, ascent: Float, descent: Float): Float = rowCenterY - (ascent + descent) / 2f

    // The text a swipe across Delete took ---------------------------------------------------------------

    /**
     * Where the restore line ([StripMode.RESTORE]) is centred: the middle of the suggestion span, between
     * the side buttons (536.45 px at 1080, the span being 129.5-943.4). Gboard 15.1 (rec_undo_chip r18c and
     * the lead's swp captures, light): 'you' inks x 487-570, 'are you' 442-616, 'how are you' 385-674,
     * 'hello how are you' 320-740, all y 1571-1611 as its suggestion words. The strip face's advances
     * (res/font/strip_word.ttf at the 56.76 px word size, whose ink widths are Gboard's within 2 px: 85,
     * 176, 290, 420) put each line's ink within 1.2 px of those spans when the whole advance, the trailing
     * space included ('you ', 102.1 px), is centred here; centred on the strip's middle (540) every line
     * inked 3.5-4.7 px right of Gboard's.
     */
    val restoreCenterX: Float get() = (suggestionLeft + suggestionRight) / 2f

    /**
     * Widest the restore line may be: the suggestion span, inside the side buttons and their margins
     * (814 px at 1080). Gboard's longest measured line, 'hello how are you' (420 px of ink), fits; how
     * Gboard cuts a longer one is unmeasured, so Frog cuts its end with an ellipsis ([cutLabel]).
     */
    val restoreRoom: Float get() = (suggestionRight - suggestionLeft).coerceAtLeast(0f)

    /** Where the restore line starts: its whole [advance], a trailing space included, centred on [restoreCenterX]. */
    fun restoreTextX(advance: Float): Float = restoreCenterX - advance / 2f

    // Password number row ------------------------------------------------------------------------------

    private val keyColumn: Float get() = (width - 2f * keySidePad) / 10f

    /**
     * Edges of the top row's ten key cells, which the digits sit over. Docked they are the keyboard's
     * whole-pixel cells ([KeyboardGeometry.cellEdges] for ten equal keys: 106, 106, then eight 107 px at
     * 1080 px), whose faces centre on 59, 165, 271.5 … 1020.5 px; Gboard's rest_password digits sit
     * there, where an even split put them up to 1.5 px right. Elsewhere the key area splits evenly.
     */
    private val digitEdges: FloatArray = FloatArray(11).also { e ->
        if (wholePixelCells) {
            val left = ceil(keySidePad - 1e-3f)
            var remaining = (floor(width - keySidePad + 1e-3f) - left).coerceAtLeast(0f).toInt()
            e[0] = left
            for (i in 0 until 10) {
                val share = if (i == 9) remaining else floor(remaining / (10f - i) + 1e-4f).toInt()
                remaining -= share
                e[i + 1] = e[i] + share
            }
        } else {
            for (i in 0..10) e[i] = keySidePad + i * keyColumn
        }
    }

    /** Centre of digit slot [i] (0 = "1" … 9 = "0"), over the top-row key centres. */
    fun digitCenterX(i: Int): Float = (digitEdges[i] + digitEdges[i + 1]) / 2f

    /** Slot under [x] (0..9); taps beyond the outer cells go to the outer digits. */
    fun digitSlotAt(x: Float): Int {
        for (i in 1 until 10) if (x < digitEdges[i]) return i - 1
        return 9
    }

    /** The digit typed for a tap at [x]: "1".."9", then "0". */
    fun digitAt(x: Float): Char = DIGITS[digitSlotAt(x)]

    // Panel header ----------------------------------------------------------------------------------------
    // The back arrow and the switch are placed from [leftAnchorX] and [clipToggleX] (their circles on
    // [leftDiscX] and [clipToggleDiscX]); the back arrow's glyph and the title are drawn a reference pixel off: on r10's clipboard, panel_textedit and menu captures
    // Gboard's back arrow inks 1 px right of Frog's (44 % better moved) and its "Clipboard" title
    // 1 px right (30 %; "Text editing" 2 px), in both themes. The 1 px drop r10 measured on the
    // right-hand icons belongs to the pencil (r09-r11: (0, +1), 34 %), not the switch, which r11's
    // nudge made worse (SAD 39930 vs 39310 unmoved).

    /** Centre of the back arrow's glyph, [HEADER_NUDGE_DP] right of its circle's. */
    val headerBackGlyphX: Float get() = leftAnchorX + dp(HEADER_NUDGE_DP)

    /** Where a panel title starts: [HEADER_TITLE_DP] past the back circle's centre. */
    val headerTitleX: Float get() = leftAnchorX + dp(HEADER_TITLE_DP)

    /**
     * How far run [run] of a title drawn in runs ([splitsTitle]) moves from its place in the one run:
     * [TEXT_EDIT_TITLE_RUN_DX_DP].
     */
    fun titleRunDx(run: Int): Float = dp(TEXT_EDIT_TITLE_RUN_DX_DP[run])

    /** Centre line of a header switch's glyph (clipboard on/off, the Mac page's): its circle's [cy]. */
    fun headerToggleGlyphY(cy: Float): Float = cy

    /** Centre line of the clipboard header's edit pencil, [HEADER_NUDGE_DP] under its circle's [cy]. */
    fun headerPencilGlyphY(cy: Float): Float = cy + dp(HEADER_NUDGE_DP)

    // Clipboard header -----------------------------------------------------------------------------------

    /** Centre of the clipboard's on/off switch circle (Gboard: 861 px of 1080, 50 dp left of the pencil). */
    val clipToggleX: Float get() = rightAnchorX - dp(50f)

    /** Tip of the pointer joining the "turn on" card to the switch, below the strip top. */
    val clipPointerTipY: Float get() = rowCenter + dp(22.2f)

    // Hit test ---------------------------------------------------------------------------------------------

    /**
     * What a touch at ([x], [y]) hits in [mode]; [sides] says whether the grid and Mac buttons are shown,
     * [chipLeft]..[chipRight] is the chip when one is drawn. Panel headers are hit-tested by the strip.
     * The text a swipe across Delete took ([StripMode.RESTORE]) takes the whole row between the buttons.
     */
    fun hit(x: Float, y: Float, mode: StripMode, sides: Boolean, chipLeft: Float = 0f, chipRight: Float = 0f): StripHit {
        if (y < -dp(8f) || y > height + dp(8f)) return StripHit.NONE
        if (sides && x < sideHit) return StripHit.MENU
        if (sides && x > width - sideHit) return StripHit.MAC
        return when (mode) {
            StripMode.PANEL_HEADER, StripMode.AUTOFILL, StripMode.EMPTY -> StripHit.NONE
            StripMode.NUMBER_ROW -> StripHit.DIGIT
            StripMode.SUGGESTIONS -> StripHit.SUGGESTIONS
            StripMode.CHIP, StripMode.UNDO ->
                if (chipRight > chipLeft && x >= chipLeft - dp(6f) && x <= chipRight + dp(6f)) StripHit.CHIP else StripHit.NONE
            StripMode.RESTORE -> StripHit.CHIP
            StripMode.TOOLBAR -> StripHit.TOOLS
        }
    }

    companion object {
        /**
         * "Text editing" in the bundled medium face (r10-r12 panel_textedit, both themes, ink columns):
         * Gboard's e starts at x 190, its t ends at 272 and "editing" starts at 292; the face's one run
         * (its "Te" kerning and advances) puts "Text" 3 px short (e from 187, t to 269) and "editing" at
         * 293. Drawn as the runs "T", "ext " and "editing" ([TEXT_EDIT_TITLE_RUN_STARTS]) at their
         * one-run places, "ext " 3 px right: e from 190, t to 272, "editing" kept at 293 (1 px left put
         * its later letters further off). Over the title box (x 150-490, y 1545-1625) that takes the
         * difference to Gboard from 403k to 267k light and 372k to 246k dark; +2 px gave 297k and 274k,
         * +4 px 290k and 268k. The device's Google Sans Text medium keeps the one run ([splitsTitle]).
         */
        const val TEXT_EDIT_TITLE = "Text editing"
        val TEXT_EDIT_TITLE_RUN_STARTS = intArrayOf(0, 1, 5)
        val TEXT_EDIT_TITLE_RUN_DX_DP = floatArrayOf(0f, 1f, 0f)

        /** Whether [title] is drawn in runs ([TEXT_EDIT_TITLE_RUN_STARTS]): "Text editing" in the bundled face. */
        fun splitsTitle(title: String, bundledFace: Boolean): Boolean = bundledFace && title == TEXT_EDIT_TITLE

        /** One reference pixel (1080 px at 360 dp) that the header's glyphs and title sit off their circles. */
        const val HEADER_NUDGE_DP = 1f / 3f
        /** The title's start from the back circle's centre: 29 dp, and Gboard's one reference pixel more. */
        const val HEADER_TITLE_DP = 29f + HEADER_NUDGE_DP

        const val MENU_DISC_DP = 17f
        /** Docked, the round buttons' discs' centres from the strip's sides: Gboard's 69 px at 3x. */
        const val DISC_INSET_DP = 23f
        /** Docked, how far the discs sit under the row centre: Gboard's half pixel at 3x. */
        const val DISC_DY_DP = 1f / 6f

        /**
         * [c] moved by under half a pixel so a disc of [radius] around it starts on a whole pixel, and so
         * ends on one when the radius is whole (Gboard's 51 px at 3x, where [DISC_INSET_DP] and
         * [DISC_DY_DP] already land there). At other densities the dp offsets alone fall on fractions
         * (23 dp is 60.375 px at 2.625x), and a row centre already on a whole pixel would be pushed off it.
         */
        fun wholePixelDiscCenter(c: Float, radius: Float): Float = floor(c - radius + 0.5f) + radius

        /** Docked discs' radius at [density] px per dp: [MENU_DISC_DP] scaled by [controlScale]. */
        private fun dockedDiscRadius(density: Float, controlScale: Float): Float = density * MENU_DISC_DP * controlScale

        /** Docked, the left disc's centre: [DISC_INSET_DP] in, on the pixel grid. Shared with [FeaturesMenu]. */
        fun dockedLeftDiscX(density: Float, controlScale: Float): Float =
            wholePixelDiscCenter(density * DISC_INSET_DP * controlScale, dockedDiscRadius(density, controlScale))

        /** Docked, the right disc's centre in a [width] px row: [DISC_INSET_DP] in from the right, on the grid. */
        fun dockedRightDiscX(width: Float, density: Float, controlScale: Float): Float =
            wholePixelDiscCenter(width - density * DISC_INSET_DP * controlScale, dockedDiscRadius(density, controlScale))

        /** Docked, the discs' centre line on a row centred on [rowCenterY]: [DISC_DY_DP] lower, on the grid. */
        fun dockedDiscY(rowCenterY: Float, density: Float, controlScale: Float): Float =
            wholePixelDiscCenter(rowCenterY + density * DISC_DY_DP, dockedDiscRadius(density, controlScale))
        /** How far a pressed ⊞ disc is blended toward the ink. */
        const val MENU_DISC_PRESSED_TINT = 0.12f

        const val CHIP_HEIGHT_DP = 32f
        /** Gboard's widest chip: 389 px (x 345..733) at 3 px per dp. */
        const val CHIP_MAX_DP = 389f / 3f
        const val CHIP_ICON_DP = 41.5f / 3f
        const val CHIP_ICON_BOX_DP = 18f
        /** Text origin: Gboard's first glyph ink sits 86 px in, 2 px of it side bearing. */
        const val CHIP_TEXT_DP = 28f
        /** Room after a label that fits ("Undo": 225 px chip). */
        const val CHIP_END_DP = 12f
        const val CHIP_ELLIPSIS_END_DP = 32f / 3f
        /** Room after a scaled chip's ellipsis, in dp before [controlScale] ([chipTextLimit]). */
        const val CHIP_SCALED_ELLIPSIS_END_DP = 13f
        /**
         * Floating chip text (r10 panel_floating, both themes): Gboard's "Call Ann…" glyphs start 2 px
         * left of Frog's (C at 644 against 646, A 710 against 712, the dots 772 against 775) and sit on a
         * baseline 1 px lower (1532 against 1531), so it is drawn 2 px left and 1 px lower.
         */
        const val FLOATING_CHIP_TEXT_DX_DP = -2f / 3f
        const val FLOATING_CHIP_TEXT_DY_DP = 1f / 3f
        /**
         * One-handed chip text (r10 panel_onehanded, both themes): Gboard's "Call Anna …" is on Frog's
         * baseline, but its glyphs drift from 1 px left of Frog's at "C" to 2 px right at the ellipsis
         * (C 509 against 510, A 588 on 588, the last a 662 against 661, the dots 695 against 693): its
         * advances are about 0.3 px wider per character, 0.007 em of the 42 px text, and it starts
         * 1.35 px further left, as Frog draws it now (less half the spacing Android adds before "C").
         * Both apply to a cut label only ([chipTextLetterSpacing]): a label that fits was not measured.
         */
        const val ONE_HANDED_CHIP_TEXT_DX_DP = -0.45f
        const val CHIP_ONE_HANDED_LETTER_SPACING = 0.007f
        /** Floating, the ⊞ disc's move right and down ([menuDiscCenterX]): 0.75 px at 3 px per dp. */
        const val FLOATING_MENU_DISC_NUDGE_DP = 0.25f
        /** Narrowest chip ("Undo" and short clips are wider). */
        const val CHIP_MIN_DP = 64f
        /** The key column the widest chip is measured against: a 360 dp phone's, (360 - 2 x 2) / 10 dp. */
        const val CHIP_REF_COLUMN_DP = 35.6f

        /** Masked label dots (rest_password): 18 px apart, 10.3 px across, centred 1.4 px below the chip's middle. */
        const val MASK_DOT_PITCH_DP = 6f
        const val MASK_DOT_DIAMETER_DP = 10.33f / 3f
        const val MASK_DOT_DY_DP = 1.38f / 3f

        /**
         * Gboard's chip text: "Call" 69 x 34 px and "Call Anna b…" 253 px and 2014 of ink at 3x, which
         * Frog Strip Sans (res/font/strip_chip.ttf) draws at 14.9 sp with 0.0125 em between letters.
         */
        const val CHIP_TEXT_SP = 14.9f
        const val CHIP_LETTER_SPACING = 0.0125f

        /**
         * The suggestion slots at 411 dp ([KeyboardTheme.widthScale]): Gboard's divider left pixels are
         * x 390 and 683 and its outer words centre on 259.8 and 813.2 at 1080 px, so the slots run from
         * 129.5 to 943.4 px with the centre one 36% of that.
         */
        const val SUGGESTION_LEFT_DP = 49.3f
        const val SUGGESTION_RIGHT_DP = 52f
        const val CENTRE_SHARE = 0.36f
        /** Gboard's 3 px divider at 1080 px. */
        const val DIVIDER_DP = 1.1f

        /**
         * Suggestion words, scaled by [KeyboardTheme.widthScale]: "helo" 98 x 43 px and "th" 44 x 42 px in
         * Gboard's typo_helo and typing_partial at 360 dp.
         */
        const val SUGGESTION_TEXT_DP = 21.6f

        /**
         * Emoji suggestions keep Gboard's 48 px glyphs: 48/43 of the 18.6 dp word size they were fitted to,
         * now independent of the larger words.
         */
        const val EMOJI_TEXT_DP = 18.6f * 48f / 43f

        /** Suggestion words in px; [scale] is the floating card's ([textScale]). */
        fun suggestionTextSize(density: Float, widthScale: Float, scale: Float = 1f): Float =
            SUGGESTION_TEXT_DP * widthScale * density * scale

        /** Emoji suggestions in px; [scale] is the floating card's ([textScale]). */
        fun emojiTextSize(density: Float, widthScale: Float, scale: Float = 1f): Float = EMOJI_TEXT_DP * widthScale * density * scale

        /**
         * How far below the centred baseline (the text box centred on the row) a strip emoji is drawn: one
         * reference pixel. In r11's emoji_suggest (🍕), emoji_search (😺) and glide_hello_world (🌍) Gboard's
         * emoji inks 1 px lower than Frog's in both themes (63 to 75 % of its ink matches better moved
         * (0, +1)); its size and x were already Gboard's.
         */
        const val EMOJI_DY_DP = 1f / 3f

        /** Gboard's ellipsis after a cut chip label. */
        const val ELLIPSIS = "…"

        /** The most of a restore's text its line is made from: far more than any strip fits. */
        const val RESTORE_MAX_CHARS = 200

        /**
         * The restore line for [text] ([restoreTextX]): one line, each run of whitespace (a newline too) one
         * space and none before the first word, the trailing space kept, as Gboard centres 'you ' with it.
         * Text beyond [RESTORE_MAX_CHARS] ends in [ELLIPSIS] there, never after half a surrogate pair.
         */
        fun restoreLine(text: String): String {
            val out = StringBuilder(minOf(text.length, RESTORE_MAX_CHARS) + 1)
            var space = false
            for (c in text) {
                if (c.isWhitespace()) {
                    space = out.isNotEmpty()
                    continue
                }
                if (out.length + (if (space) 2 else 1) > RESTORE_MAX_CHARS) {
                    if (out.isNotEmpty() && Character.isHighSurrogate(out[out.length - 1])) out.setLength(out.length - 1)
                    return out.append(ELLIPSIS).toString()
                }
                if (space) out.append(' ')
                space = false
                out.append(c)
            }
            if (space) out.append(' ')
            return out.toString()
        }

        /**
         * A chip label cut to [avail] px as Gboard cuts it: the longest start of [text] that fits with
         * [ELLIPSIS] after it, spaces kept (one-handed "Call Anna …", where TextUtils.ellipsize trims the
         * space to "Call Anna…"), never half a surrogate pair. [text] whole when it fits; "" when not even
         * the ellipsis does. [width] measures a string in px; it is called about log2(length) times.
         */
        fun cutLabel(text: String, avail: Float, width: (String) -> Float): String {
            if (width(text) <= avail) return text
            var lo = 0
            var hi = text.length - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (width(text.substring(0, mid) + ELLIPSIS) <= avail) lo = mid else hi = mid - 1
            }
            if (lo > 0 && Character.isHighSurrogate(text[lo - 1])) lo--
            if (lo == 0 && width(ELLIPSIS) > avail) return ""
            return text.substring(0, lo) + ELLIPSIS
        }

        private val DIGITS = charArrayOf('1', '2', '3', '4', '5', '6', '7', '8', '9', '0')
    }
}

/**
 * Runs [action] once on the next frame however often it is asked for before then, so the strip is
 * rebuilt after a key's edit reached the app instead of inside the key handler. [schedule] posts the
 * frame callback that calls [frame]; [unschedule] removes it.
 */
class FrameCoalescer(
    private val schedule: () -> Unit,
    private val unschedule: () -> Unit,
    private val action: () -> Unit,
) {
    var pending = false
        private set

    /** Asks for one run on the next frame. */
    fun request() {
        if (pending) return
        pending = true
        schedule()
    }

    /** The frame came: runs the action if it is still wanted. */
    fun frame() {
        if (!pending) return
        pending = false
        action()
    }

    /** Drops a queued run (the service is going away). */
    fun cancel() {
        if (!pending) return
        pending = false
        unschedule()
    }

    /** Runs the action now, for paths that must show the result before returning; a queued run is dropped. */
    fun runNow() {
        if (pending) {
            pending = false
            unschedule()
        }
        action()
    }
}
