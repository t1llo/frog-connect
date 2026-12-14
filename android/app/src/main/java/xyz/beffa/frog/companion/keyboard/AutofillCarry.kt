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
 * generation). Read in AOSP (frameworks/base main): InlineContentView.onDetachedFromWindow releases its
 * SurfacePackage, and onAttachedToWindow asks for a new one through its SurfacePackageUpdater
 * (InlineSuggestion's InlineContentCallbackImpl -> system_server's InlineContentProviderImpl
 * .requestSurfacePackage -> RemoteInlineSuggestionUi, which hands back a refreshed package of the live
 * remote view, or renders it again when it was released, 200 ms after its last reference). So the reveal
 * waits for the new surfaces, and the logins come on with the lead chip and the strip's AUTOFILL mode in
 * one frame. Not yet seen on a device (docs/gboard-parity.md C53c, lead check). Inflating the response's
 * suggestions again is not an option: AOSP InlineSuggestion.inflate throws "Already called #inflate()"
 * the second time.
 *
 * Only in the look they were drawn in: the password manager draws the chips from the request's style
 * (AutofillLayout.ChipStyle: the theme's key, ink and muted colours, the strip controls' scale), fixed
 * when the request is made. A rebuild for another look (dark mode switched, another theme or scale)
 * would carry light chips onto a dark keyboard, so then nothing moves ([Carry.RESTYLED]): the logins
 * come back at the next field, as before the carry. A rebuild that keeps the chips' look (the keyboard's
 * height, lift, a configuration change that leaves the colours) carries them.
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

        /** The new view asks for another chip look than the logins were drawn in: they would not match it. */
        RESTYLED("none", "restyled"),
        ;

        val carries: Boolean get() = this == STAGED || this == SHOWN

        /** Whether the old row's staged page (else its front page) is the one to take. */
        val takesStaged: Boolean get() = this == STAGED
    }

    /** A field, as told apart for [fieldUnchanged]: its app, its view id and its input type. */
    data class Field(val packageName: String?, val fieldId: Int, val inputType: Int)

    private var shownGeneration = NONE

    /** The field the last response came for. */
    private var responseField: Field? = null

    /** The chip look the last response's chips were drawn in (the request's style). */
    private var responseLook: AutofillLayout.ChipStyle? = null

    /** A response came for [field] (null: none started), its chips drawn in [look] (null: unknown). */
    fun onResponse(field: Field?, look: AutofillLayout.ChipStyle? = null) {
        responseField = field
        responseLook = look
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

    /** Whether a request for the new input view's theme, [current], would ask for the look the last response's chips have. */
    fun lookUnchanged(current: AutofillLayout.ChipStyle?): Boolean = current != null && current == responseLook

    /**
     * The service's side of a rebuild (FrogKeyboardService.takeAutofillForRebuild), shared with the JVM
     * replays: the old row has [stagedCount] logins on its staged page and [shownCount] on its front page;
     * the staged ones count only while [reveal] holds a generation. Whatever it answers, [reveal] ends: the
     * old row's late surface, frame and timeout events change nothing. [Carry.carries]: take the page
     * [Carry.takesStaged] says off the old row and show it under a new generation.
     */
    fun rebuild(
        reveal: AutofillReveal,
        current: Int,
        stagedCount: Int,
        shownCount: Int,
        fieldUnchanged: Boolean,
        lookUnchanged: Boolean,
    ): Carry {
        val held = reveal.heldGeneration
        val carry = onRebuild(current, held, if (held != null) stagedCount else 0, shownCount, fieldUnchanged, lookUnchanged)
        reveal.cancel()
        return carry
    }

    /**
     * The input view is rebuilt while the service's generation is [current]: the old row holds
     * [stagedCount] logins being revealed for [heldGeneration] ([AutofillReveal.heldGeneration]) and
     * shows [shownCount] (of the last [onRevealed] generation). [fieldUnchanged]: input is still in the field
     * the response came for; [lookUnchanged]: the new view's chips would look as the carried ones;
     * [rowReplaced]: the new view has another row. Whatever it answers, the old row's logins are no longer
     * shown: a carry reveals them anew ([onRevealed]).
     */
    fun onRebuild(
        current: Int,
        heldGeneration: Int?,
        stagedCount: Int,
        shownCount: Int,
        fieldUnchanged: Boolean,
        lookUnchanged: Boolean = true,
        rowReplaced: Boolean = true,
    ): Carry {
        val carry = decide(current, heldGeneration, stagedCount, shownGeneration, shownCount, fieldUnchanged, lookUnchanged, rowReplaced)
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
            lookUnchanged: Boolean = true,
            rowReplaced: Boolean = true,
        ): Carry {
            if (!rowReplaced) return Carry.SAME_ROW
            val staged = heldGeneration != null && stagedCount > 0
            val shown = shownGeneration != NONE && shownCount > 0
            if (!staged && !shown) return Carry.EMPTY
            if (!fieldUnchanged) return Carry.OTHER_FIELD
            // Logins being revealed are the newest response's: the shown ones would have gone at their reveal.
            val carry = if (staged) {
                if (heldGeneration == current) Carry.STAGED else Carry.STALE
            } else {
                if (shownGeneration == current) Carry.SHOWN else Carry.STALE
            }
            return if (carry.carries && !lookUnchanged) Carry.RESTYLED else carry
        }
    }
}
