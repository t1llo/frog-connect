package xyz.beffa.frog.companion.keyboard

/**
 * Holds the suggestion strip while a long-press panel lingers after its text choice was typed
 * ([OverlayStyle.CLOSE_LINGER_FRAMES]), so the strip changes in the frame the panel goes, not under it.
 * Gboard 15.1 (r09 rec_accent_cursor, releasing on "é"): the frames with the panel still up show the
 * old strip (the clip chip), the first frame without it shows the new words, in both themes; Frog's
 * strip used to show its new words under the lingering panel for two frames.
 *
 * [closing] when the linger starts (before the choice's text is committed, so the refresh that text
 * asks for is held), [holds] for every strip rebuild meanwhile, [release] when the panel goes (in the
 * frame callback that removes it) or is dropped any other way, and once more by the service's cap
 * [CAP_MS] after [closing], should the panel's own close never come (a view detached mid-linger). A
 * gate left open past the cap stops holding by itself. Allocation-free.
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
