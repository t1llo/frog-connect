package xyz.beffa.frog.companion.keyboard.glide

/**
 * When a glide's key lets go of its press and preview bubble (r23). The glide shows
 * GlideInput.ONSET_MIN_MS after the handled touch-down, but its trail draws nothing in the frame of
 * recognition nor within [TrailPoints.RECOGNITION_EMPTY_MS] after it, and no frame is drawn in between:
 * the frame at the hold's end is asked for and draws the first ribbon ([TrailHoldFrames]). Until r22 the
 * key let go at the show, so the frame of recognition and the hold showed neither bubble nor ribbon
 * (r22d rec_glide: 30-36 ms blank, stroke 1's bubble on screen 43-45 ms, one recorded frame in dark,
 * against Gboard's 68-82 ms).
 *
 * Now the key keeps them until the ribbon's first frame: it lets go in the frame at the hold's end, before
 * that frame draws (KeyboardView runs [ribbonFrame] in the hold-end frame's callback), so the bubble's last
 * frame is the one before the ribbon's first, the two never share a frame, and no frame more is drawn in
 * the hold. That frame always draws the new stroke, so the callback lets go without asking the trail: the
 * stroke's first sample (the touch-down) is in the ring from the show (GlideInput.show adds the path so
 * far), and the hold-end frame's ribbon reaches every sample the frame of recognition had
 * (GlidePreviewGuardTest.theHoldEndFrameAlwaysDrawsTheNewStroke). Should the overlay draw past the hold's
 * end before that callback runs (a frame asked for by something else, drawn at or after the hold's end
 * though its vsync came before it), that draw is the ribbon's first and its first-frame report lets the
 * key go (GlideTrail.onFirstFrame, inside the overlay's draw, before it draws the bubbles: the bubble goes
 * in that frame, the key face in the next). With no ribbon to wait for (the trail switched off, no
 * overlay) it lets go at the show, as before. The trail's own timing is untouched.
 *
 * A glide that lifts first lets go at its lift (KeyTouchMachine.glideTyped); one handed back as a key
 * press keeps its press and preview ([drop], KeyTouchMachine.glideReverted), as an unshown glide does, so
 * the tap it types shows its bubble (until r22 one handed back after its show typed with none; one shown
 * only at its lift names no pointer then and never let go, unchanged); an older finger's kept bubble goes
 * with the key's (KeyTouchMachine.glideShown), in the ribbon's first frame too; a touch-down with no glide
 * in progress drops what an earlier glide left ([drop]).
 *
 * Main thread: KeyboardView's GlideHost drives it; GlidePreviewGuardTest replays it on a vsync clock.
 */
class GlideKeyHold {
    /** The pointer of the glide that shows while its key still keeps its press and preview, else [NONE]. */
    var held = NONE
        private set

    /**
     * The glide on [pointerId] shows; [ribbonFollows]: its trail will draw a ribbon (the trail on, a view
     * to draw it in). True when its key lets go now (no ribbon to wait for); else it is held until
     * [ribbonFrame].
     */
    fun shown(pointerId: Int, ribbonFollows: Boolean): Boolean {
        held = if (ribbonFollows) pointerId else NONE
        return !ribbonFollows
    }

    /**
     * The frame the ribbon first draws in starts (its hold-end callback), or draws first when the overlay
     * drew past the hold's end before that callback ran: the pointer whose key lets go now, else [NONE].
     * Once per show.
     */
    fun ribbonFrame(): Int {
        val p = held
        held = NONE
        return p
    }

    /** The glide was handed back, or a new touch went down with no glide in progress: nothing is held. */
    fun drop() {
        held = NONE
    }

    companion object {
        /** No pointer. */
        const val NONE = -1
    }
}
