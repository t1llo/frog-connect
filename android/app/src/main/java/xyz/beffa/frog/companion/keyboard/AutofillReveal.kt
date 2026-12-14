package xyz.beffa.frog.companion.keyboard

/**
 * When a password manager's logins come on the strip (docs/gboard-parity.md, C53, R14-06).
 *
 * The logins are drawn in another process (InlineContentView): the keyboard lays out a surface for each,
 * and the autofill service's process draws the login into it, often some frames later (its first frame
 * after a while idle makes its renderer anew). Put on the strip as soon as its views were inflated, the
 * row moved the strip's chip to its lead and showed an empty login slot beside it until both had
 * happened: one to eleven frames in 68 of 77 recorded opens (extras_autofill), a row Gboard never shows.
 * So a response's logins are laid out off the strip first ([AutofillRow.stage]) and come on with the lead
 * chip and the strip's AUTOFILL mode in one frame ([AutofillRow.reveal]), once
 * 1. their surfaces are made ([onSurfaceCreated]) and one frame went by ([Step.AWAIT_FRAME], [onFrame]),
 * 2. and the service's process drew their next frames on their surfaces, still off the window, so the
 *    keyboard's next frame reveals them drawn ([Step.SYNC], [onSynced], [AutofillRow.awaitFrames]; from
 *    Android 16, where the keyboard can reach them: before, nothing tells when they are drawn, and step 1
 *    alone decides, which still leaves short half-built rows there). The keyboard's own window never
 *    joins that sync, so its frames never wait for the service's process,
 * or [timeoutMs] after the response at the latest, should either never come. Until then the strip keeps
 * what it shows: its own mode, or the logins of the response before.
 *
 * Responses are told apart by the service's generation, which a newer response and the field's end
 * bump: whatever comes for another generation than the one held is stale and changes nothing. Pure,
 * so it is tested on the JVM: the service feeds it the events and does what each answers.
 */
class AutofillReveal(private val timeoutMs: Long = TIMEOUT_MS) {
    /** What the service does next. */
    enum class Step {
        /** Nothing (a stale or repeated event, or still waiting). */
        NONE,

        /** No logins: take the row away now. */
        HIDE,

        /** Lay the logins out off the strip (or keep them there), wait for their surfaces, and call [onTimeout] after [TIMEOUT_MS]. */
        HOLD,

        /** Every surface is made: call [onFrame] on the next frame. */
        AWAIT_FRAME,

        /** Wait for the logins' next frames to be drawn off the window, then call [onSynced] (at once where that can't be told). */
        SYNC,

        /** Put the logins, the lead chip and the strip's mode on screen together, in this frame. */
        REVEAL,
    }

    private var held = NONE_HELD
    private var made = BooleanArray(0)
    private var left = 0
    private var since = 0L
    private var frameAsked = false
    private var syncAsked = false

    /** Whether a response's logins are being held off the strip. */
    val holding: Boolean get() = held != NONE_HELD

    /** Whether the logins held off the strip are [generation]'s. */
    fun holds(generation: Int) = held != NONE_HELD && held == generation

    /** The generation whose logins are held off the strip, or null ([AutofillCarry]: what a rebuild moves). */
    val heldGeneration: Int? get() = if (held == NONE_HELD) null else held

    /** A response of [generation] inflated to [count] logins at [now] (ms, a monotonic clock). */
    fun onLogins(generation: Int, count: Int, now: Long): Step {
        if (count <= 0) {
            cancel()
            return Step.HIDE
        }
        held = generation
        made = BooleanArray(count)
        left = count
        since = now
        frameAsked = false
        syncAsked = false
        return Step.HOLD
    }

    /** The surface of login [index] of [generation] was made (InlineContentView.SurfaceControlCallback.onCreated). */
    fun onSurfaceCreated(generation: Int, index: Int): Step {
        if (!holds(generation) || index !in made.indices || made[index]) return Step.NONE
        made[index] = true
        left--
        if (left > 0 || frameAsked) return Step.NONE
        frameAsked = true
        return Step.AWAIT_FRAME
    }

    /** The frame asked for by [Step.AWAIT_FRAME] for [generation] began. */
    fun onFrame(generation: Int): Step {
        if (!holds(generation) || !frameAsked || syncAsked) return Step.NONE
        syncAsked = true
        return Step.SYNC
    }

    /** The logins' frames asked for by [Step.SYNC] for [generation] are drawn, or that can't be told. */
    fun onSynced(generation: Int): Step {
        if (!holds(generation) || !syncAsked) return Step.NONE
        cancel()
        return Step.REVEAL
    }

    /**
     * [TIMEOUT_MS] went by for [generation], now [now]: shown whatever its surfaces say, if the keyboard
     * is [shown]. While it is hidden no surface can be made (the response came before the keyboard showed),
     * so the clock starts again and the logins wait on ([Step.HOLD]: call this again after [TIMEOUT_MS]).
     */
    fun onTimeout(generation: Int, now: Long, shown: Boolean = true): Step {
        if (!holds(generation) || now - since < timeoutMs) return Step.NONE
        if (!shown) {
            since = now
            return Step.HOLD
        }
        cancel()
        return Step.REVEAL
    }

    /** Drops the logins held (the field ended, the row was rebuilt): their late events change nothing. */
    fun cancel() {
        held = NONE_HELD
        left = 0
        frameAsked = false
        syncAsked = false
    }

    companion object {
        /** The longest a response's logins wait off the strip before they show anyway. */
        const val TIMEOUT_MS = 300L

        private const val NONE_HELD = Int.MIN_VALUE
    }
}
