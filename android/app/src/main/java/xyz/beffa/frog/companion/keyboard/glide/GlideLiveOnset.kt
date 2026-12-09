package xyz.beffa.frog.companion.keyboard.glide

/**
 * When a glide's live words may reach the strip. Gboard's strip keeps what it showed before the stroke
 * (the clip chip before the first glide, the last glided word's alternatives before the next) through
 * the empty frame of recognition and through the frame its ribbon first draws in; the first live word
 * shows from the frame after that. r10 rec_glide, stroke 1 'hello': light #7 0.859 s empty, #8 0.889
 * first ribbon with the clip chip still up, #9 0.919 'https'; dark #8 0.881 ribbon and chip, #9 0.915
 * 'https'; stroke 2 'world', light: #68 2.787 first ribbon with 'helo | hug | help' still up, #69 2.815
 * 'we'; the same on r08 light and r09 dark. Frog's first decode lands a few ms after recognition,
 * inside the trail's hold ([TrailPoints.RECOGNITION_EMPTY_MS]), so without this the strip switched in
 * the very frame the ribbon first drew (r10 #6 0.844 s ribbon and 'he' together).
 *
 * So each stroke's live words wait from [shown] until the trail reports its first drawn frame
 * ([trailFirstFrame], from inside that frame's draw); the newest of them shows in the frame after it
 * ([frame], run by the host at the start of the next frame, the strip rebuilt in it), and every later
 * word as it comes. With the trail switched off, GlideInput reports at [shown] itself, so the word shows
 * from the next frame. No report within [CAP_MS] of [shown] (no ribbon drawn: the overlay is missing or
 * the view went away) and the waiting word shows then ([cap]). [end] (the lift or a cancel) drops a waiting
 * word and the host's pending frame and cap: nothing of the stroke shows after it.
 *
 * The frame after the ribbon's first always has a word, as Gboard's does (16 of 16 strokes r09-r12 hold
 * the old strip for the ribbon's first frame only). The worker's first decode usually waits by then, but
 * its post to the main thread can sit behind the frame (the main thread busy, a traversal's sync barrier),
 * and the first word then came a frame later (r12 light stroke 2: ribbon at 2.428 and 2.448 s with the
 * last glide's strip, 'we' at 2.488). So [frame] with no word waiting asks the host for one decoded now,
 * on the main thread, from the stroke so far ([Host.wordNow]), and shows that in the frame.
 *
 * Only the timing: which word is live ([GlideLiveGuess]) and how often the decodes run are not changed.
 */
class GlideLiveOnset(private val host: Host) {
    interface Host {
        /** Asks for [frame] at the start of the next frame (Choreographer), replacing an earlier request. */
        fun postFrame()

        /** Drops the request [postFrame] made. */
        fun cancelFrame()

        /** Asks for [cap] at [time] (the uptime clock), replacing an earlier request. */
        fun postCap(time: Long)

        /** Drops the request [postCap] made. */
        fun cancelCap()

        /**
         * Shows [word] as the stroke's live word. [thisFrame]: rebuild the strip now, so the frame being
         * started draws it (from [frame]); otherwise as usual (on the next frame).
         */
        fun showLive(word: String, thisFrame: Boolean)

        /**
         * The stroke's live word decoded now, on this thread, from the newest stroke the host has had no
         * decode back for, or null (none such, or no word for it). Called from [frame] only, when no word
         * is waiting; a worker decode still in flight must not replace what this returns.
         */
        fun wordNow(): String?
    }

    enum class Phase {
        /** No glide shows. */
        IDLE,

        /** The glide shows, its ribbon not drawn yet: words wait. */
        HELD,

        /** The ribbon drew in the last frame: the waiting word shows at the start of the next ([frame]). */
        ARMED,

        /** Words show as they come. */
        LIVE,
    }

    var phase = Phase.IDLE
        private set

    /** The newest word waiting for the ribbon's next frame (or the cap), or null. */
    var waiting: String? = null
        private set

    /** The glide shows at [now] (its trail starts): its words wait for the ribbon's first frame, at most [CAP_MS]. */
    fun shown(now: Long) {
        end()
        phase = Phase.HELD
        host.postCap(now + CAP_MS)
    }

    /** A live word for the stroke: shown at once when the ribbon is up, else kept (the newest) until it is. */
    fun word(word: String) {
        when (phase) {
            Phase.IDLE -> Unit
            Phase.HELD, Phase.ARMED -> waiting = word
            Phase.LIVE -> host.showLive(word, thisFrame = false)
        }
    }

    /** The trail drew the stroke's ribbon for the first time in the frame being drawn now. */
    fun trailFirstFrame() {
        if (phase != Phase.HELD) return
        phase = Phase.ARMED
        host.postFrame()
    }

    /**
     * The frame after the ribbon's first: the waiting word shows in it (none waiting: the one [Host.wordNow]
     * decodes now), and words show as they come from now on.
     */
    fun frame() {
        if (phase != Phase.ARMED) return
        if (waiting == null) waiting = host.wordNow()
        release(thisFrame = true)
    }

    /** [CAP_MS] after [shown] with no frame of the ribbon reported: the waiting word shows now. */
    fun cap() {
        if (phase != Phase.HELD && phase != Phase.ARMED) return
        release(thisFrame = false)
    }

    /** The glide lifted or was cancelled: a waiting word never shows. */
    fun end() {
        if (phase == Phase.ARMED) host.cancelFrame()
        if (phase == Phase.HELD || phase == Phase.ARMED) host.cancelCap()
        phase = Phase.IDLE
        waiting = null
    }

    private fun release(thisFrame: Boolean) {
        if (phase == Phase.ARMED && !thisFrame) host.cancelFrame()
        host.cancelCap()
        phase = Phase.LIVE
        val word = waiting ?: return
        waiting = null
        host.showLive(word, thisFrame)
    }

    companion object {
        /**
         * How long after the glide shows its words wait at most for the ribbon's first frame: past
         * [TrailPoints.RECOGNITION_EMPTY_MS] and two or three frames more at any refresh rate, so it only
         * ever runs when no ribbon is drawn.
         */
        const val CAP_MS = 100L
    }
}
