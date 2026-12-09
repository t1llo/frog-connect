package xyz.beffa.frog.companion.keyboard.glide

/**
 * Which frames the glide trail asks for while a new stroke is held ([TrailPoints.holdEnd]). In the frame
 * of recognition it asks, once per stroke, for the frame at the hold's end ([requestAt]); until that
 * frame neither the finger's moves ([moveAsksFrame]) nor an older trail ageing out ([drawAsksNextFrame])
 * ask for one. A frame drawn in between shows nothing new of the stroke: screenrecord keeps it as a second
 * empty frame, and on the emulator's 30 fps compositor it takes the composition the first ribbon frame
 * needs (r14 trace). From the hold's end on, and as soon as the stroke lifts or is dropped (its hold
 * ends then), frames come as they always did.
 *
 * GlideTrail decides its draws and KeyboardView its moves by this; it is plain state, so the scheduling
 * is tested on the JVM (TrailHoldFramesTest replays it against [TrailPoints] on a vsync clock).
 */
class TrailHoldFrames {
    /** The frame at the end of the current stroke's hold was asked for. */
    private var asked = false

    /** A new stroke starts: the frame at the end of its hold is still to be asked for. */
    fun start() {
        asked = false
    }

    /**
     * In a frame's draw, after [TrailPoints.beginFrame], with the trail's [TrailPoints.holdEnd]: the uptime
     * to ask the frame at the hold's end for, in the frame of recognition and only once per stroke; [NONE]
     * in every other frame, and always when nothing can ask for it ([canAsk] false: no view to post on),
     * every frame of the hold then being drawn as before round 14.
     */
    fun requestAt(holdEnd: Long, canAsk: Boolean): Long {
        if (holdEnd == TrailPoints.NO_HOLD_END || asked || !canAsk) return NONE
        asked = true
        return holdEnd
    }

    /**
     * Until when the stroke is held with the frame at its hold's end asked for: nothing of it shows before
     * then. [NONE] when it is not (no hold, the hold over, lifted or dropped, or the frame not asked for).
     */
    fun heldUntil(holdEnd: Long): Long = if (asked && holdEnd != TrailPoints.NO_HOLD_END) holdEnd else NONE

    /**
     * Whether a draw with something still ageing (an older trail, or a ribbon behind the fingertip) asks
     * for the next frame: not while the stroke is held with its hold-end frame asked for; that frame draws
     * everything as old as it is by then.
     */
    fun drawAsksNextFrame(holdEnd: Long): Boolean = heldUntil(holdEnd) == NONE

    /** Whether a touch sample, a lift or a cancel at [now] asks for a frame: not before the asked-for hold-end frame. */
    fun moveAsksFrame(holdEnd: Long, now: Long): Boolean = heldUntil(holdEnd) <= now

    companion object {
        /** No time: nothing to ask for, or not held. */
        const val NONE = Long.MIN_VALUE

        /**
         * The delay to post the hold-end frame's callback with, asked at [now] for [time]: never negative.
         * Posted on the animation clock (postOnAnimationDelayed) it runs as the first frame due at [time] or
         * later starts, and that frame's draw, at [time] or later, ends the hold.
         */
        fun delay(time: Long, now: Long): Long = (time - now).coerceAtLeast(0L)
    }
}
