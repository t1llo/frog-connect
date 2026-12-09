package xyz.beffa.frog.companion.keyboard

/**
 * Holds the suggestion strip while a long-press panel lingers after its text choice was typed
 * ([OverlayStyle.CLOSE_LINGER_FRAMES]), so the strip never changes in the lift's own frame and shows
 * the new words under the panel for exactly one frame, its last. Gboard 15.1 (rec_accent_cursor,
 * releasing on "é"), 15 of 20 runs r07c to r15c (both themes): the panel over the old strip (the clip
 * chip), then over the new words, then the words alone (r15c light 2.262, 2.296, 2.329 s). The other
 * five skip the middle frame, as r09's single run did, which this gate first followed (r09 to r15
 * showed the words only in the frame the panel goes). Before it (r06, r07) Frog's strip changed in the
 * lift's frame and showed its new words under the panel for two.
 *
 * [closing] when the linger starts (before the choice's text is committed, so the refresh that text
 * asks for is held), [holds] for every strip rebuild meanwhile, [release] at the start of the panel's
 * last frame (the frame callback before it is drawn, KeyboardView.Listener.onChoicesLastFrame), or when
 * the panel goes or is dropped before that (onChoicesClosed, which after the last frame's release finds
 * nothing to release), and once more by the service's cap [CAP_MS] after [closing], should neither
 * come (a view detached mid-linger). A gate left open past the cap stops holding by itself.
 * Allocation-free.
 */
class ChoiceCloseGate {
    /** When the linger started, or [NOT_CLOSING]. */
    private var since = NOT_CLOSING

    /** Strip rebuilds held since [closing]. */
    var held = 0
        private set

    /** Whether a panel is lingering (until [release], however old). */
    val isClosing: Boolean get() = since != NOT_CLOSING

    /** A typed choice's panel starts lingering at [now] (uptime ms); a linger already running keeps its start. */
    fun closing(now: Long) {
        if (isClosing) return
        since = now
        held = 0
    }

    /** A strip rebuild is due at [now]: true when it must wait for the panel to go (it is then counted). */
    fun holds(now: Long): Boolean {
        if (!isClosing || now - since >= CAP_MS || now < since) return false
        held++
        return true
    }

    /**
     * The panel went (or was dropped, or the cap fired): the gate opens. True exactly once per
     * [closing], when the strip must now be rebuilt in one go; false when nothing was lingering.
     */
    fun release(): Boolean {
        if (!isClosing) return false
        since = NOT_CLOSING
        held = 0
        return true
    }

    companion object {
        /**
         * The longest the strip waits for a lingering panel: two frames are 33 ms at 60 Hz, so only a
         * panel whose close never comes reaches it.
         */
        const val CAP_MS = 250L
        private const val NOT_CLOSING = Long.MIN_VALUE
    }
}
