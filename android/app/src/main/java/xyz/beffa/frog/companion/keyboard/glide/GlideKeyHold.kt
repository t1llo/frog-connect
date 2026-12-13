package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * When a glide's key lets go of its press and preview bubble (r23, r24). The glide shows
 * GlideInput.ONSET_MIN_MS after the handled touch-down, but its trail draws nothing in the frame of
 * recognition nor within [TrailPoints.RECOGNITION_EMPTY_MS] after it, and no frame is drawn in between:
 * the frame at the hold's end is asked for and draws the first ribbon ([TrailHoldFrames]). Until r22 the
 * key let go at the show, so the frame of recognition and the hold showed neither bubble nor ribbon
 * (r22d rec_glide: 30-36 ms blank, stroke 1's bubble on screen 43-45 ms, one recorded frame in dark,
 * against Gboard's 68-82 ms).
 *
 * r23 kept them until the ribbon's first frame (letting go in that frame's callback): no frame fell between
 * the bubble and the ribbon (r23c: blank 0 in all four strokes, the bubble in one frame more than Gboard's,
 * spans 99/82/76/74 ms against Gboard's 81/64/73/46 with 21-39 ms blank, the r23 judges: "Frog keeps the
 * touch-down preview one extra frame"). r24 lets go one frame before the ribbon's first: in the frame of
 * recognition, when the trail asks for the hold-end frame (KeyboardView.glideTrailFrameAt), the let-go is
 * posted on the animation clock one frame interval before the hold's end ([letGoDelay], the display's
 * refresh interval, 16.67 ms at 60 Hz), so it runs in the frame before the hold-end frame: that frame
 * draws neither bubble nor ribbon (the blank, one frame) and the ribbon's first frame is where it was, as
 * the trail's own timing is untouched. On a faster display the blank is as many of its frames as make one
 * 60 Hz frame ([blankFrames]: two at 90 and 120 Hz), so it lasts as long as at 60 Hz and the let-go frame's
 * own draw, a few ms after its vsync, never reaches the hold's end (at 120 Hz the frame just before the
 * hold-end frame is drawn at the hold's end itself, 25 ms being three of its frames, and would draw the
 * ribbon a frame early). When the frame being drawn is already the let-go frame (its vsync no more than
 * that before the hold's end: a display slower than 40 Hz), the key lets go at once, inside the overlay's
 * draw before it draws the bubbles (the bubble goes in that frame, the key face in the next, as from the
 * first-frame report). The hold-end callback ([letGo] again) and the
 * first-frame report still let go if the let-go has not run by then (a frame that came late), so the
 * bubble never shares a frame with the ribbon. The stroke's first sample (the touch-down) is in the ring
 * from the show (GlideInput.show adds the path so far), and the hold-end frame's ribbon reaches every
 * sample the frame of recognition had (GlidePreviewGuardTest.theHoldEndFrameAlwaysDrawsTheNewStroke).
 * Should the overlay draw past the hold's end before that callback runs (a frame asked for by something
 * else, the let-go frame's own draw included, drawn at or after the hold's end though its vsync came
 * before it), that draw is the ribbon's first and its first-frame report lets the key go if it is still
 * held (GlideTrail.onFirstFrame, inside the overlay's draw, before it draws the bubbles). With no ribbon to
 * wait for (the trail switched off, no overlay) it lets go at the show, as before.
 *
 * A glide that lifts first lets go at its lift (KeyTouchMachine.glideTyped); one handed back as a key
 * press keeps its press and preview ([drop], KeyTouchMachine.glideReverted), as an unshown glide does, so
 * the tap it types shows its bubble (until r22 one handed back after its show typed with none; one shown
 * only at its lift names no pointer then and never let go, unchanged); an older finger's kept bubble goes
 * with the key's (KeyTouchMachine.glideShown), in the frame it lets go in too; a touch-down with no glide
 * in progress drops what an earlier glide left ([drop]).
 *
 * Main thread: KeyboardView's GlideHost drives it; GlidePreviewGuardTest replays it on a vsync clock.
 */
class GlideKeyHold {
    /** The pointer of the glide that shows while its key still keeps its press and preview, else [NONE]. */
    var held = NONE
        private set

    /**
     * The let-go posted on the animation clock ([letGoDelay], KeyboardView.glideKeyLetGo) belongs to the
     * show now [held] ([arm]); cleared by a new show, [letGo] and [drop], so a callback left posted by a glide
     * that ended or was handed back before it ran never lets a later glide's key go early ([letGoArmed]).
     */
    private var armed = false

    /**
     * The glide on [pointerId] shows; [ribbonFollows]: its trail will draw a ribbon (the trail on, a view
     * to draw it in). True when its key lets go now (no ribbon to wait for); else it is held until
     * [letGo].
     */
    fun shown(pointerId: Int, ribbonFollows: Boolean): Boolean {
        held = if (ribbonFollows) pointerId else NONE
        armed = false
        return !ribbonFollows
    }

    /**
     * The key lets go now: the frame before the ribbon's first starts ([letGoDelay]'s callback, or at once
     * inside the frame of recognition's draw), or the ribbon's own (its hold-end callback, or its first draw
     * when the overlay drew past the hold's end before that callback ran) when the let-go has not run by
     * then: the pointer whose key lets go, else [NONE]. Once per show.
     */
    fun letGo(): Int {
        val p = held
        held = NONE
        armed = false
        return p
    }

    /** The let-go for the show now [held] was posted ([letGoDelay]); nothing held, nothing armed. */
    fun arm() {
        armed = held != NONE
    }

    /**
     * The posted let-go runs: [letGo] when it was posted for the show still [held] ([arm]), else [NONE] (a
     * stale callback: its glide lifted, was cancelled or handed back, and a new show may hold its own key).
     */
    fun letGoArmed(): Int = if (armed) letGo() else NONE

    /** The glide was handed back, or a new touch went down with no glide in progress: nothing is held. */
    fun drop() {
        held = NONE
        armed = false
    }

    companion object {
        /** No pointer. */
        const val NONE = -1

        /** [letGoDelay]: let go now, in the frame being drawn. */
        const val NOW = -1L

        /** The frame interval (ms) when the display's is unknown: 60 Hz. */
        const val DEFAULT_FRAME_MS = 1000f / 60f

        /** How long (ms) the blank before the ribbon's first frame lasts at the least: one 60 Hz frame. */
        const val BLANK_MS = 1000f / 60f

        /**
         * How many frames of [frameMs] the blank before the ribbon's first frame takes: as many as make
         * [BLANK_MS] (5 % short of it still counts, for a display a little over 60 Hz), one at the least:
         * 1 at 60 Hz and slower, 2 at 90 and 120 Hz, 3 at 144 Hz.
         */
        fun blankFrames(frameMs: Float): Int {
            val frame = if (frameMs > 0f) frameMs else DEFAULT_FRAME_MS
            return ceil(BLANK_MS / frame - 0.05f).toInt().coerceAtLeast(1)
        }

        /**
         * The delay (ms, never negative) to post the held key's let-go with on the animation clock, asked
         * at [now] inside the frame of recognition's draw (its vsync at [frameTime]) when the trail asks for
         * the hold-end frame at [holdEnd] ([TrailHoldFrames.requestAt]); [frameMs] is the display's frame
         * interval. Posted [blankFrames] frames before [holdEnd] it runs that many frames before the
         * hold-end frame (which runs at [holdEnd] or later, [TrailHoldFrames.delay]): at 60 Hz the frame
         * before it, so the key and its bubble are gone one frame before the ribbon's first. [NOW] when the
         * frame being drawn is the let-go frame already (its vsync no later than the let-go's time).
         */
        fun letGoDelay(holdEnd: Long, frameTime: Long, now: Long, frameMs: Float): Long {
            val frame = if (frameMs > 0f) frameMs else DEFAULT_FRAME_MS
            val at = holdEnd - (blankFrames(frame) * frame).roundToLong()
            if (at <= frameTime) return NOW
            return (at - now).coerceAtLeast(0L)
        }

        /** The frame interval (ms) of a display refreshing at [hz]; [DEFAULT_FRAME_MS] when unknown. */
        fun frameMs(hz: Float): Float = if (hz >= 1f) 1000f / hz else DEFAULT_FRAME_MS
    }
}
