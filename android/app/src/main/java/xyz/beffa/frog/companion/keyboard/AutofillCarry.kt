package xyz.beffa.frog.companion.keyboard

/**
 * Whether a password manager's logins move to the row of a rebuilt input view (docs/gboard-parity.md,
 * C53c, R24-06).
 *
 * The system sends a field's logins once, as its input starts (onInlineSuggestionsResponse); nothing an
 * input method can do asks for them again. But the input view, the login row in it, is rebuilt while a
 * field stays focused: the system rebuilds it on a configuration change (dark mode switched, InputMethodService
 * resetStateForNewConfiguration), and Frog does when its look changes (onConfigurationChanged, a theme,
 * size, one-handed or floating change, or an appearance change found as input starts). The new row starts
 * empty, so before, the logins were lost there: those shown went with the old row, and those still being
 * revealed ([AutofillReveal]) came on the new, empty row (none). So the rebuild moves them over.
 *
 * How: the old row's login views (InlineContentViews) are moved into the new row ([Carry.carries]) and
 * revealed there as a new response's are (AutofillRow.stage, then [AutofillReveal] under a new
 * generation): moved out of the window their surfaces go, and they ask the autofill service's process for
 * new ones once in the new window, so the reveal waits for those again, and the logins come on with the
 * lead chip and the strip's AUTOFILL mode in one frame. Inflating the response's suggestions again is
 * not an option: an InlineSuggestion inflates once (AOSP InlineSuggestion.inflate throws "Already called
 * #inflate()" the second time).
 *
 * Which logins: the ones still being revealed when there are, as they are the newest response's (the
 * reveal would have replaced the shown ones), else the ones shown (on the strip or kept off it while a
 * panel is open). Only while nothing has happened since their response ([decide]): a newer response
 * (its logins come on the new row themselves, as its inflate lands there) or the field's end
 * (onFinishInputView) moves the service's generation on, and a field started since (another field
 * restarted in one WebView or Compose host) makes the field another ([fieldUnchanged]). Pure, so it is
 * tested on the JVM (AutofillCarryTest).
 */
class AutofillCarry {
    /** What a rebuild does with the old row's logins; [what] and [reason] as AutofillTrace's `carry` line logs them. */
    enum class Carry(val what: String, val reason: String) {
        /** The logins still being revealed move to the new row. */
        STAGED("reparent", "staged"),

        /** The logins shown (or kept off the strip under a panel) move to the new row. */
        SHOWN("reparent", "shown"),

        /** The old row had no logins. */
        EMPTY("none", "noLogins"),

        /** A newer response is on its way, or the field ended: its own path decides. */
        STALE("none", "stale"),

        /** Input started in another field since the logins' response. */
        OTHER_FIELD("none", "otherField"),

        /** The row is the same one: nothing moves. */
        SAME_ROW("none", "sameRow"),
        ;

        val carries: Boolean get() = this == STAGED || this == SHOWN
    }

    /** A field, as told apart for [fieldUnchanged]: its app, its view id and its input type. */
    data class Field(val packageName: String?, val fieldId: Int, val inputType: Int)

    private var shownGeneration = NONE

    /** The field the last response came for. */
    private var responseField: Field? = null

    /** A response came for [field] (null: none started). */
    fun onResponse(field: Field?) {
        responseField = field
    }

    /** The logins of [generation] came on the row ([AutofillReveal.Step.REVEAL]), [count] of them. */
    fun onRevealed(generation: Int, count: Int) {
        shownGeneration = if (count > 0) generation else NONE
    }

    /** The row's logins went (an empty response, the field's end). */
    fun onCleared() {
        shownGeneration = NONE
    }

    /** Whether input is still in the field the last response came for, now in [current]. */
    fun fieldUnchanged(current: Field?): Boolean = current != null && current == responseField

    /**
     * The input view is rebuilt while the service's generation is [current]: the old row holds
     * [stagedCount] logins being revealed for [heldGeneration] ([AutofillReveal.heldGeneration]) and
     * shows [shownCount] (of the last [onRevealed] generation). [fieldUnchanged]: input is still in the field
     * the response came for; [rowReplaced]: the new view has another row. Whatever it answers, the old
     * row's logins are no longer shown: a carry reveals them anew ([onRevealed]).
     */
    fun onRebuild(
        current: Int,
        heldGeneration: Int?,
        stagedCount: Int,
        shownCount: Int,
        fieldUnchanged: Boolean,
        rowReplaced: Boolean = true,
    ): Carry {
        val carry = decide(current, heldGeneration, stagedCount, shownGeneration, shownCount, fieldUnchanged, rowReplaced)
        if (rowReplaced) shownGeneration = NONE
        return carry
    }

    companion object {
        private const val NONE = Int.MIN_VALUE

        /** [onRebuild]'s answer, from the generations and counts alone. */
        fun decide(
            current: Int,
            heldGeneration: Int?,
            stagedCount: Int,
            shownGeneration: Int,
            shownCount: Int,
            fieldUnchanged: Boolean,
            rowReplaced: Boolean = true,
        ): Carry {
            if (!rowReplaced) return Carry.SAME_ROW
            val staged = heldGeneration != null && stagedCount > 0
            val shown = shownGeneration != NONE && shownCount > 0
            if (!staged && !shown) return Carry.EMPTY
            if (!fieldUnchanged) return Carry.OTHER_FIELD
            // Logins being revealed are the newest response's: the shown ones would have gone at their reveal.
            if (staged) return if (heldGeneration == current) Carry.STAGED else Carry.STALE
            return if (shownGeneration == current) Carry.SHOWN else Carry.STALE
        }
    }
}
