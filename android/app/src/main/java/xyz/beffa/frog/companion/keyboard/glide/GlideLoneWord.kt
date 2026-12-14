package xyz.beffa.frog.companion.keyboard.glide

/**
 * Whether the strip shows a glided word alone right after its lift ([GlideRules.afterLiftSlots]): Gboard
 * shows the typed word's three slots in the frame its text appears in, or one or two frames later (r23c
 * rec_glide: the same frame, +33, the same frame, +21 ms), so Frog draws the word alone for one frame and
 * its alternatives in the next, counted in frames, not ms (r24, frame-chained).
 *
 * The strip's first rebuild after the lift ([showsAlone]) shows the word alone; the host's own frame
 * callback, posted at the lift after the strip's frame request and so run after that frame's rebuild,
 * tells it each frame that starts ([frame]): the first frame after a rebuild showed the word is the frame
 * that draws it alone (a rebuild in that frame's callbacks, or one between frames, draws in it), and the
 * next frame ends it, the host rebuilding the strip with the alternatives in that frame's callbacks, before
 * it is drawn. A rebuild never moves it on, so two rebuilds in one frame (an answer arriving, a runNow)
 * draw what one would, and a rebuild between frames draws the word alone in the next frame. When the
 * first rebuild comes [GlideRules.LONE_LATE_MS] or more after the handled lift (a vsync went by without
 * one: the main thread was busy), the alternatives show at once; with no rebuild by then (the strip held
 * or frozen), the frame callback brings them at that time.
 *
 * History: r22c counted 33 ms from the handled lift (r22c light: the alternatives in the trail's last
 * growth's frame, the word never drawn alone), r22d 33 ms from the first rebuild alone (80/117 ms after
 * the last growth), r23c the later of the handled lift + 60 and the first rebuild + 17 (145/137 ms, Gboard
 * 20/25): each clock plus a timer plus FrameCoalescer's wait for the next frame left the alternatives two
 * or more frames behind the time, and slow frames stretched it further.
 *
 * It ends early when [end] says so (a key goes down, a new glide starts, the glide is cancelled, the field
 * closes) and when the session's word is another (a strip pick swapped it). Display only: the commit, the
 * learn and the glide session are not touched. Each step goes to [listener] (StripTrace's `lone` lines).
 *
 * One per keyboard, main thread; times on the host's clock (SystemClock.uptimeMillis), frames told apart
 * by their frame time (Choreographer's frameTimeNanos), never measured.
 */
class GlideLoneWord(private val listener: Listener? = null) {
    /** A step of the lone word, for the trace: its name there is [trace]. */
    enum class Step(val trace: String) {
        /** A lift typed the word: the strip's next rebuild shows it alone. */
        LIFTED("lifted"),
        /** A rebuild first showed it alone. */
        ALONE("alone"),
        /** Its alternatives show now: the next frame ([Reason.FRAME]) or a late first rebuild ([Reason.LATE]). */
        ALTS("alts"),
        /** Ended by something else before its frame ([Reason.KEY] to [Reason.SWAP], [Reason.NONE]). */
        END("end"),
    }

    /** Why a step happened, for the trace: its name there is [trace]. */
    enum class Reason(val trace: String) {
        FRAME("frame"),
        LATE("late"),
        KEY("key"),
        GLIDE("glide"),
        CANCEL("cancel"),
        FIELD("field"),
        SWAP("swap"),
        NONE("none"),
    }

    /** Hears each step (the host logs it). */
    fun interface Listener {
        fun step(step: Step, reason: Reason)
    }

    /** What the host's frame callback does after [frame]. */
    enum class Tick {
        /** Post it again for the next frame. */
        AGAIN,
        /** The word stopped showing alone in this frame: rebuild the strip now (its alternatives), then stop. */
        ALTERNATIVES,
        /** Nothing shows alone: stop. */
        DONE,
    }

    /** The word the last lift typed while it shows alone, else null. */
    var word: String? = null
        private set

    /** When the last lift was handled ([lifted]), kept after the word stops showing alone; [NO_LIFT] before any. */
    var liftedAt = NO_LIFT
        private set

    /** A rebuild has shown [word] alone. */
    private var shown = false

    /** The frame time of the frame that draws [word] alone, [NO_FRAME] until the frame after [shown] starts. */
    private var drawnIn = NO_FRAME

    val active: Boolean get() = word != null

    /**
     * The lift handled at [handledAt] (taken before the lift's decode and editor work) typed [word]: the
     * strip's next rebuild shows it alone.
     */
    fun lifted(word: String, handledAt: Long) {
        this.word = word
        liftedAt = handledAt
        shown = false
        drawnIn = NO_FRAME
        listener?.step(Step.LIFTED, Reason.NONE)
    }

    /**
     * A strip rebuild at [now] for [sessionWord], the glide session's word: true while the strip shows it
     * alone. The first rebuild after the lift shows it, unless it comes [GlideRules.LONE_LATE_MS] or more
     * after the handled lift (the alternatives at once); later rebuilds show it until [frame] ends it. A
     * session word that is another (a strip pick swapped it) or a clock before the lift (another clock)
     * ends it. A rebuild never moves it on to the alternatives.
     */
    fun showsAlone(sessionWord: String, now: Long): Boolean {
        val w = word ?: return false
        if (w != sessionWord) {
            finish(Step.END, Reason.SWAP)
            return false
        }
        if (now < liftedAt) {
            finish(Step.END, Reason.NONE)
            return false
        }
        if (shown) return true
        if (now - liftedAt >= GlideRules.LONE_LATE_MS) {
            finish(Step.ALTS, Reason.LATE)
            return false
        }
        shown = true
        listener?.step(Step.ALONE, Reason.NONE)
        return true
    }

    /**
     * A frame with frame time [frameTime] starts (the host's frame callback, run after the strip's own in
     * that frame) at [now]. The first frame after a rebuild showed the word draws it alone; the frame after
     * that one ends it ([Tick.ALTERNATIVES]: the host rebuilds the strip now, so they are drawn in it). With
     * no rebuild yet, it waits, and once [GlideRules.LONE_LATE_MS] have gone by since the lift the
     * alternatives are due at once, as for a late first rebuild. A second call for the same frame changes
     * nothing.
     */
    fun frame(frameTime: Long, now: Long): Tick {
        if (word == null) return Tick.DONE
        if (!shown) {
            if (now - liftedAt < GlideRules.LONE_LATE_MS) return Tick.AGAIN
            finish(Step.ALTS, Reason.LATE)
            return Tick.ALTERNATIVES
        }
        if (drawnIn == NO_FRAME) {
            drawnIn = frameTime
            return Tick.AGAIN
        }
        if (frameTime == drawnIn) return Tick.AGAIN
        finish(Step.ALTS, Reason.FRAME)
        return Tick.ALTERNATIVES
    }

    /** It ends now for [reason]: true when the word was showing alone (the host then shows its alternatives). */
    fun end(reason: Reason): Boolean {
        if (word == null) return false
        finish(Step.END, reason)
        return true
    }

    /** Ms from the last handled lift to [now]; [Long.MAX_VALUE] before any lift. */
    fun msSinceLift(now: Long): Long = if (liftedAt == NO_LIFT) Long.MAX_VALUE else now - liftedAt

    private fun finish(step: Step, reason: Reason) {
        word = null
        shown = false
        drawnIn = NO_FRAME
        listener?.step(step, reason)
    }

    companion object {
        /** No lift handled yet ([liftedAt]). */
        const val NO_LIFT = Long.MIN_VALUE

        private const val NO_FRAME = Long.MIN_VALUE
    }
}
