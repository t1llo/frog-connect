package xyz.beffa.frog.companion.keyboard

/**
 * When a letter's long-press panel first shows on screen, and the long-pressed key's bubble with it
 * ([KeyOverlay.showChoices]). The machine opens the panel at the long-press ([TouchConfig.LONG_PRESS_MS])
 * and tracks the finger over it from then on; only the drawing waits: frames whose vsync comes before
 * [MoreKeysStyle.PANEL_SHOW_LAG_MS] after the open draw no panel and keep the key's bubble
 * ([MoreKeysStyle.POP_IN_HIDDEN]), and the first frame at or after it draws the pop-in's first step
 * with the bubble gone in that same frame, so no frame shows neither. Pure and allocation-free: one per
 * overlay.
 */
class PanelReveal {
    /** The pop-in's step per drawn frame, held back until the reveal. */
    val popIn = MoreKeysStyle.PopInClock()

    /** A panel is open (shown, and not yet closed). */
    var isOpen = false
        private set

    /** The pointer whose key opened the panel. */
    private var owner = NO_POINTER

    /** The owner's bubble, still drawn until the panel's first frame; [NO_POINTER] when none is kept. */
    var keptBubble = NO_POINTER
        private set

    /** Open and not yet drawn: its frames so far show the key's bubble and no panel. */
    val isWaiting: Boolean get() = isOpen && !popIn.isRevealed

    /**
     * The panel's close may linger its last frames ([KeyOverlay.hideChoices]): not while it waits for its
     * first frame (lifted within [MoreKeysStyle.PANEL_SHOW_LAG_MS]), which has no frames to linger in.
     */
    val canLingerOnClose: Boolean get() = !isWaiting

    /**
     * A panel opened at [now] (uptime ms) for [pointerId]'s key. One it replaces lets a bubble still kept
     * for it go from [pool] first. True if such a bubble went.
     */
    fun show(now: Long, pointerId: Int, pool: PreviewTiming.Pool): Boolean {
        val dropped = isOpen && close(pool, now)
        popIn.reset(shownAt = now)
        isOpen = true
        owner = pointerId
        keptBubble = NO_POINTER
        return dropped
    }

    /**
     * [pointerId]'s bubble is to go now ([linger] false): true when it is the panel owner's and the
     * panel is not drawn yet, so it stays (in [pool], still held) until the panel's first frame.
     */
    fun keepsBubble(pointerId: Int, linger: Boolean): Boolean {
        if (linger || !isWaiting || pointerId != owner) return false
        keptBubble = pointerId
        return true
    }

    /**
     * The step a frame with vsync [frameTime] draws ([MoreKeysStyle.POP_IN_HIDDEN] before the reveal).
     * The reveal frame releases the kept bubble from [pool] at [now] before the bubbles are drawn.
     */
    fun frame(frameTime: Long, pool: PreviewTiming.Pool, now: Long): Int {
        val step = popIn.frame(frameTime)
        if (step != MoreKeysStyle.POP_IN_HIDDEN) dropKeptBubble(pool, now)
        return step
    }

    /** The panel goes (before or after its reveal): a kept bubble goes at once with it. True if one went. */
    fun close(pool: PreviewTiming.Pool, now: Long): Boolean {
        isOpen = false
        owner = NO_POINTER
        return dropKeptBubble(pool, now)
    }

    private fun dropKeptBubble(pool: PreviewTiming.Pool, now: Long): Boolean {
        val p = keptBubble
        if (p == NO_POINTER) return false
        keptBubble = NO_POINTER
        return pool.release(p, now, linger = false) >= 0
    }

    companion object {
        const val NO_POINTER = -1
    }
}
