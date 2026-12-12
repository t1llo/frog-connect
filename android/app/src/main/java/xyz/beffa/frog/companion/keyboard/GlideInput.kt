package xyz.beffa.frog.companion.keyboard

import android.view.MotionEvent
import xyz.beffa.frog.companion.keyboard.glide.GestureStartDetector
import xyz.beffa.frog.companion.keyboard.glide.GlideKeyboard
import xyz.beffa.frog.companion.keyboard.glide.GlideRules
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One finished (or in-progress) glide: its path in key-area pixels, when each point was sampled ([ts], the
 * touch events' clock; null when unknown), the keys it ran over, and Shift then.
 */
class GlideStroke(val xs: FloatArray, val ys: FloatArray, val keyboard: GlideKeyboard, val shift: ShiftState, val ts: LongArray? = null) {
    val size: Int get() = xs.size
}

/**
 * Glide typing on the key area. [KeyboardView] tells it about letter-key touches in a few lines; it
 * decides when one becomes a glide ([GestureStartDetector]), records the path from every
 * [MotionEvent] sample (historical ones included), feeds the trail, and hands the stroke to its
 * [Listener]. Everything else about the touch (taps, slides to a neighbour, accents) stays the view's.
 *
 * A touch becomes the glide's the moment it is recognised: [GestureStartDetector]'s LatinIME rule (a
 * fast move, then half a key from the touch-down 20 ms after it). From then on no rollover, long-press
 * or chord types its key ([Host.onGlideStarted]). It shows then too, or [ONSET_MIN_MS] after its
 * touch-down when that is later ([Host.scheduleGlideTimer]): its preview goes and the trail starts with
 * the whole path since the touch-down ([Host.onGlideShown]; it shows from the frame after, see
 * [GlideTrail]), then the live word ([Listener.onGlideShown], [Listener.onGlideUpdate]). Before
 * recognition the touch is a slide, its preview on the key it went down on and at most the next one;
 * between recognition and the show its preview stays where it is. Gboard's r08
 * rec_glide at about 40 ms per injected event: the start key's preview, one hop ('g'), one frame with
 * nothing, then the trail at the second move event, 1.2 to 2.4 key widths from the touch-down; a fixed
 * delay after the touch-down instead would let more keys go by at a faster pace. A glide that lifts
 * without ever leaving its first key ([LEAVE_KEYS]) was a rolled tap: its trail and live word go and the
 * view types its key.
 *
 * Only one glide runs at a time, on the newest letter touch.
 */
class GlideInput(private val host: Host) {
    interface Host {
        /** Letter keys as laid out now, or null when this layout can't be glided on. */
        fun glideKeyboard(): GlideKeyboard?

        /**
         * Touch [pointerId] was just recognised as a glide: drop its long-press and mark it done so
         * nothing else types its key. [onGlideShown] follows at the end of the same move.
         */
        fun onGlideStarted(pointerId: Int)

        /**
         * The key preview of the glide on [pointerId] follows the finger, now at ([x], [y]), onto the
         * next key as a slide's does. Not called since round 9: a glide shows the moment it is
         * recognised ([onGlideShown]), so there is no stretch between the two for a preview to follow.
         */
        fun onGlideFollow(pointerId: Int, x: Float, y: Float) = Unit

        /** The glide on [pointerId] shows now (its trail appears): drop its press highlight and preview. */
        fun onGlideShown(pointerId: Int) = Unit

        /**
         * Asks for [GlideInput.onTimer] at [time] (the touch events' uptime clock), replacing the last
         * request; [NO_TIMER] cancels it. For the live update a stopped finger leaves waiting.
         */
        fun scheduleGlideTimer(time: Long) = Unit

        /**
         * The glide on [pointerId] typed nothing, so its touch is a key press again, released at ([x], [y]):
         * undo [onGlideStarted]'s done mark and, when [retarget], move it to the letter under ([x], [y]).
         * Called just before [up] returns false, while the view still holds the touch.
         */
        fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean)

        /** The trail to draw into, writing the key-area → trail offset into [offset]; null for none. */
        fun glideTrail(offset: FloatArray): GlideTrail?

        /** Asks for a frame of the trail. */
        fun invalidateTrail()

        val shift: ShiftState
    }

    interface Listener {
        /** A touch was recognised as a glide; [onGlideShown] follows at once. */
        fun onGlideStart()

        /** The glide shows: its trail appears now, its first live word comes next ([onGlideUpdate]). */
        fun onGlideShown() = Unit

        /**
         * The glide's ribbon was drawn for the first time, in the frame being drawn now (called from the
         * trail's draw, [onTrailFirstFrame]): the strip still shows what it did before the stroke in this
         * frame, as Gboard's does, and the first live word shows from the next one (GlideLiveOnset). With
         * the trail switched off ([showTrail]) it is called at once, right after [onGlideShown].
         */
        fun onGlideTrailFirstFrame() = Unit

        /**
         * The glide so far, for live suggestions: the moment it shows (right after [onGlideShown]), then
         * at most every [UPDATE_MS] while it grows by [UPDATE_KEYS] of path, a frame
         * ([KEY_UPDATE_MS]) after the last when the path reaches a new key, and once more for the last
         * stretch the finger drew when the moves stop coming.
         * Gboard has its first live word up the frame after its trail's first ([onGlideTrailFirstFrame]).
         */
        fun onGlideUpdate(stroke: GlideStroke)

        /** The glide lifted; returns true when it typed a word, false when it found none (the key is typed instead). */
        fun onGlideEnd(stroke: GlideStroke): Boolean

        fun onGlideCancel()
    }

    var listener: Listener? = null

    /** Whether letter touches may become glides at all (pref, field, lexicon ready). */
    var enabled = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) cancel()
        }

    var showTrail = true

    /**
     * Whether this glide's live words follow GlideLiveGuess's cadence (r22): its first is due
     * [FIRST_UPDATE_MS] after the touch-down, so an update comes then. The listener sets it from
     * [Listener.onGlideStart]: not with Schweizerdeutsch among the languages, whose live updates stay as
     * before, update for update.
     */
    var liveCadence = true

    /** True from the moment a touch is recognised as a glide until it lifts or is cancelled. */
    var isGliding = false
        private set

    /** True once the glide shows (its trail and live word), until it lifts or is cancelled. */
    var isShown = false
        private set

    private val detector = GestureStartDetector()
    private var pointerId = NO_POINTER
    private var keyboard: GlideKeyboard? = null
    private var shiftAtStart = ShiftState.OFF
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var leftStartKey = false
    private var lastLetterUpTime = Long.MIN_VALUE / 2
    /** When the current touch went down (its event time): the path's clock. */
    private var downTime = 0L
    /** When the current touch-down was handled ([down]'s handledAt): a glide shows no sooner than [ONSET_MIN_MS] after it. */
    private var onsetFrom = 0L
    private var xs = FloatArray(256)
    private var ys = FloatArray(256)
    /** When each point of the path was sampled (the touch events' clock), for the trail's ageing. */
    private var ts = LongArray(256)
    private var count = 0
    private var minStep = 1f
    private var pathLength = 0f
    private var lastUpdateTime = 0L
    private var lastUpdateLength = 0f
    /** The key nearest the end of the path at the last live update ([GlideKeyboard.nearestKey]). */
    private var lastUpdateKey = -1
    /** The path has grown since the last live update, which waits until [updateDueAt] ([onTimer]). */
    private var updatePending = false
    /** When the pending live update may run: [UPDATE_MS] after the last, [KEY_UPDATE_MS] for a newly reached key. */
    private var updateDueAt = 0L
    private var timerAt = NO_TIMER
    private var trail: GlideTrail? = null
    private val trailOffset = FloatArray(2)

    /**
     * A new touch went down at [time] (its event time); [letterKey] says whether it landed on a letter of a
     * letters layout. [handledAt] is when the view handled it (never before [time]; TouchConfig.handledAt):
     * a glide shows [ONSET_MIN_MS] after that at the soonest, as the input pipeline may hand a touch-down
     * over some ms late, while recognition and the path keep the events' own times.
     */
    fun down(pointerId: Int, x: Float, y: Float, time: Long, letterKey: Boolean, handledAt: Long = time) {
        // A glide in progress keeps its finger; other fingers are ignored until it lifts.
        if (isGliding) return
        // A letter still held when the next key goes down is two-thumb rollover: fast typing.
        if (this.pointerId != NO_POINTER) lastLetterUpTime = time
        this.pointerId = NO_POINTER
        if (!enabled || !letterKey) return
        val kb = host.glideKeyboard() ?: return
        keyboard = kb
        this.pointerId = pointerId
        shiftAtStart = host.shift
        val key = kb.nearestKey(x, y)
        startX = kb.centerX[key]
        startY = kb.centerY[key]
        lastX = x
        lastY = y
        leftStartKey = false
        downTime = time
        onsetFrom = maxOf(time, handledAt)
        count = 0
        pathLength = 0f
        minStep = kb.keyWidth / 12f
        detector.down(x, y, time, kb.keyWidth, lastLetterUpTime)
        record(x, y, time, force = true)
    }

    /**
     * Feeds a move of the pointer at [index]. Returns true when that pointer is gliding, in which case
     * the view must not handle the move itself. [blocked] says the touch has already turned into
     * something else (a long-press popup, a committed key), which rules out a glide.
     */
    fun move(event: MotionEvent, index: Int, blocked: Boolean): Boolean {
        if (!startMove(event.getPointerId(index), blocked)) return false
        val history = event.historySize
        for (h in 0 until history) {
            sample(event.getHistoricalX(index, h), event.getHistoricalY(index, h), event.getHistoricalEventTime(h))
        }
        sample(event.getX(index), event.getY(index), event.eventTime)
        return finishMove(event.eventTime)
    }

    /**
     * [move] without a [MotionEvent]: [startMove], then [sample] for every sample oldest first, then
     * [finishMove]. [startMove] returns false when [pointerId] isn't a possible glide (skip the rest).
     */
    fun startMove(pointerId: Int, blocked: Boolean): Boolean {
        if (pointerId != this.pointerId || pointerId == NO_POINTER) return false
        if (blocked && !isGliding) {
            this.pointerId = NO_POINTER
            return false
        }
        return true
    }

    /** One sample of the current move; see [startMove]. */
    fun sample(x: Float, y: Float, time: Long) {
        record(x, y, time, force = false)
        lastX = x
        lastY = y
        if (isShown) {
            trail?.add(x + trailOffset[0], y + trailOffset[1], time)
        } else if (!isGliding && detector.move(x, y, time)) {
            begin()
        }
    }

    /** Ends the current move at [eventTime]; returns true when the pointer is gliding (the view leaves the move alone). */
    fun finishMove(eventTime: Long): Boolean {
        if (!isGliding) return false
        if (!isShown) {
            // Recognised (in this move or an earlier one): it shows now, even with the finger still in its
            // first key, unless that is sooner than ONSET_MIN_MS after the touch-down; then the timer shows
            // it ([onTimer]). A rolled tap that never leaves its key is handed back at the lift ([up]).
            val at = onsetFrom + ONSET_MIN_MS
            if (eventTime >= at) show(eventTime) else if (timerAt != at) schedule(at)
            return true
        }
        host.invalidateTrail()
        val kb = keyboard ?: return true
        if (pathLength <= lastUpdateLength) return true
        // A key the path has newly reached gets its live word a frame after the last one, not UPDATE_MS:
        // the move into a word's last key is often the stroke's last, the lift a frame or two later, and
        // an update still waiting then is cancelled by it (r08: "work" on the strip until "world" lifted).
        val newKey = kb.nearestKey(lastX, lastY) != lastUpdateKey
        // With the cadence, the update the first live word is due with ([FIRST_UPDATE_MS] after the
        // touch-down) comes then, with the path as far as it is, not up to UPDATE_MS later.
        val first = liveCadence && lastUpdateTime < downTime + FIRST_UPDATE_MS
        val grown = newKey || first || pathLength - lastUpdateLength >= kb.keyWidth * UPDATE_KEYS
        val normal = lastUpdateTime + if (newKey) KEY_UPDATE_MS else UPDATE_MS
        val due = if (first) minOf(normal, maxOf(downTime + FIRST_UPDATE_MS, lastUpdateTime + KEY_UPDATE_MS)) else normal
        if (grown && eventTime >= due) {
            update(eventTime)
        } else if (!updatePending || due < updateDueAt) {
            // Too soon for another live word: this stretch is decoded when it is due, whether or not
            // another move comes by then, so the strip catches up with where the finger stopped.
            updatePending = true
            updateDueAt = due
            schedule(due)
        }
        return true
    }

    /**
     * The time asked for with [Host.scheduleGlideTimer] has come ([now]): a recognised glide's show
     * ([ONSET_MIN_MS]), or the live update a stretch of path has waited for.
     */
    fun onTimer(now: Long) {
        timerAt = NO_TIMER
        if (!isShown) {
            if (isGliding) {
                val at = onsetFrom + ONSET_MIN_MS
                if (now >= at) show(now) else schedule(at)
            }
            return
        }
        if (updatePending) {
            if (now >= updateDueAt) update(now) else schedule(updateDueAt)
        }
    }

    /**
     * The pointer lifted. Call it while the view still holds the touch. Returns true when it was a
     * glide that typed a word; false when the view should treat the touch as a key press: no glide, a
     * "glide" that never left its key (a tap with a rolling finger: its key), or a short one that
     * decoded to no word (the letter under the finger, like a slide to the neighbour).
     * [Host.onGlideReverted] has handed such a touch back by then.
     */
    fun up(pointerId: Int, x: Float, y: Float, time: Long): Boolean {
        if (pointerId != this.pointerId || pointerId == NO_POINTER) return false
        this.pointerId = NO_POINTER
        if (!isGliding) {
            lastLetterUpTime = time
            return false
        }
        // Lifted before its show was due: it shows now, so the lift ends a glide that showed, as always.
        if (!isShown) show(time)
        isGliding = false
        isShown = false
        updatePending = false
        schedule(NO_TIMER)
        record(x, y, time, force = true)
        val kb = keyboard
        if (!leftStartKey || kb == null) {
            trail?.cancelStroke()
            trail = null
            host.invalidateTrail()
            listener?.onGlideCancel()
            host.onGlideReverted(pointerId, x, y, retarget = false)
            lastLetterUpTime = time
            return false
        }
        val typed = listener?.onGlideEnd(snapshot(kb)) ?: false
        if (!typed) {
            trail?.cancelStroke()
            trail = null
            host.invalidateTrail()
            lastLetterUpTime = time
            // A short slide with no word for it types the letter it ended on, as a slide to the
            // neighbour would; a long stroke with no word types nothing (no stray letter).
            if (pathLength > kb.keyWidth * SHORT_SLIDE_KEYS) return true
            host.onGlideReverted(pointerId, x, y, retarget = true)
            return false
        }
        // A lifted trail ages out on its own: the next touch or glide doesn't cut it short.
        trail?.lift()
        trail = null
        host.invalidateTrail()
        return true
    }

    /**
     * The trail drew the glide's ribbon for the first time, in the frame being drawn now
     * ([GlideTrail.onFirstFrame]): tells the [Listener] while the glide still shows.
     */
    fun onTrailFirstFrame() {
        if (isShown) listener?.onGlideTrailFirstFrame()
    }

    /** Whether [pointerId] is the finger of the glide in progress. */
    fun isGlidingPointer(pointerId: Int): Boolean = isGliding && pointerId == this.pointerId

    /** The system cancelled [pointerId] (palm rejection): drop it, and its glide if it was gliding. */
    fun cancelPointer(pointerId: Int) {
        if (pointerId != this.pointerId) return
        if (isGliding) cancel() else this.pointerId = NO_POINTER
    }

    /** Drops any glide in progress (touch cancelled, layout changed, keyboard hidden). */
    fun cancel() {
        val was = isGliding
        isGliding = false
        isShown = false
        updatePending = false
        pointerId = NO_POINTER
        trail?.cancelStroke()
        trail = null
        if (timerAt != NO_TIMER) schedule(NO_TIMER)
        if (was) {
            host.invalidateTrail()
            listener?.onGlideCancel()
        }
    }

    /**
     * The touch is recognised as a glide: it is the glide's from now on and shows at the end of this move,
     * or [ONSET_MIN_MS] after its touch-down when that is later ([finishMove], [onTimer]).
     */
    private fun begin() {
        isGliding = true
        isShown = false
        updatePending = false
        // The trail of the last glide may still be ageing out; this one starts a stroke of its own when it shows.
        trail = null
        host.onGlideStarted(pointerId)
        listener?.onGlideStart()
    }

    /** The glide shows at [time]: its preview goes, its trail appears with the whole path so far, then its first live word. */
    private fun show(time: Long) {
        isShown = true
        if (timerAt != NO_TIMER) schedule(NO_TIMER)
        host.onGlideShown(pointerId)
        trail = if (showTrail) host.glideTrail(trailOffset) else null
        trail?.let { tr ->
            tr.start()
            // Each point as old as its sample: the first ones are a few tens of ms old by now.
            for (i in 0 until count) tr.add(xs[i] + trailOffset[0], ys[i] + trailOffset[1], ts[i])
        }
        host.invalidateTrail()
        listener?.onGlideShown()
        // With the trail switched off no ribbon ever draws: this frame stands for its first, so the first
        // live word shows from the next one rather than waiting for GlideLiveOnset's cap.
        if (!showTrail) listener?.onGlideTrailFirstFrame()
        // The first live word right away, not one update interval later.
        if (isGliding) update(time)
    }

    private fun update(time: Long) {
        val kb = keyboard ?: return
        lastUpdateTime = time
        lastUpdateLength = pathLength
        lastUpdateKey = kb.nearestKey(lastX, lastY)
        updatePending = false
        listener?.onGlideUpdate(snapshot(kb))
    }

    private fun schedule(time: Long) {
        timerAt = time
        host.scheduleGlideTimer(time)
    }

    private fun record(x: Float, y: Float, time: Long, force: Boolean) {
        val kb = keyboard ?: return
        if (count > 0) {
            val dx = x - xs[count - 1]
            val dy = y - ys[count - 1]
            val d = sqrt(dx * dx + dy * dy)
            if (!force && d < minStep) return
            pathLength += d
        }
        if (count == xs.size) {
            xs = xs.copyOf(count * 2)
            ys = ys.copyOf(count * 2)
            ts = ts.copyOf(count * 2)
        }
        xs[count] = x
        ys[count] = y
        ts[count] = time
        count++
        // Leaving the start key's cell (by a margin): a "glide" that never does is a rolled tap.
        if (!leftStartKey && (abs(x - startX) > kb.keyWidth * LEAVE_KEYS || abs(y - startY) > kb.rowHeight * LEAVE_KEYS)) {
            leftStartKey = true
        }
    }

    private fun snapshot(kb: GlideKeyboard) = GlideStroke(xs.copyOf(count), ys.copyOf(count), kb, shiftAtStart, ts.copyOf(count))

    companion object {
        private const val NO_POINTER = -1

        /** [Host.scheduleGlideTimer]'s "no timer". */
        const val NO_TIMER = Long.MIN_VALUE

        /** Live updates at most this often (the decode runs on a worker; stale results are dropped)... */
        const val UPDATE_MS = 50L
        /** ...and only once the path has grown this many key widths (or when the moves stop, [onTimer])... */
        const val UPDATE_KEYS = 0.25f
        /**
         * ...or, when the path has reached a key the last update's didn't end on, a frame after it: the
         * live word for a word's last key lands before a lift a frame or two later, on a worker taking up
         * to 25 ms a decode (GlideLiveTest). A request still waiting for the worker is replaced by
         * the next, so the decodes never pile up.
         */
        const val KEY_UPDATE_MS = 16L
        /**
         * ...and, with the cadence ([liveCadence]), at the first move this long after the touch-down (or a
         * frame after the last update, whichever is later): the first live word is due then
         * ([GlideRules.LIVE_FIRST_MS]) with the keys the path has passed by then ("hg").
         */
        const val FIRST_UPDATE_MS = GlideRules.LIVE_FIRST_MS
        /**
         * How far from the start key's centre (in key widths / rows) counts as having left it: a glide
         * that lifts without ever doing so was a rolled tap and types its key. It does not hold back the
         * show: r08 showed only past it, which on the eval's strokes glided in 0.7 s kept 46 of 120
         * glides hidden 16 to 233 ms after they were recognised (GlideLiveTest).
         */
        const val LEAVE_KEYS = 0.65f
        /**
         * A recognised glide shows (its preview goes, its trail starts) no sooner than this after its
         * touch-down was handled ([down]'s handledAt; r22: not its event time, which a late hand-over of the
         * touch-down leaves in the past), so its key preview, up from then until the show, is drawn in at
         * least three 60 Hz frames at any phase and in one or two of the emulator's ~30 fps recorded frames.
         * Recognition itself is unchanged: the touch is the glide's from then on (no tap, no long-press),
         * and decoding has every point from the touch-down; a glide lifted sooner shows and types at its
         * lift ([up]).
         *
         * rec_glide's uinput strokes, samples 7-8 ms apart, replayed through this class (GlideInputTest):
         * 'hello' (16 px a sample) and 'world' (31 px) are both recognised 29 ms after their touch-down, so
         * the floor moves both shows alike. Gboard's touch to first ribbon: 86 and 95 ms light, 81 and 99
         * dark (r19c; r18c 87, 86 and 77, 111). Round 19's 34 ms floor put Frog's at 83 and 63 light, 81
         * and 54 dark: on the device Frog's second stroke comes 20 to 27 ms sooner after its preview than
         * its first, Gboard's 9 to 18 ms later, which no floor here can undo (it arises after this class).
         * Each ms of floor moved Frog's onset by about one (r18c to r19c, 29 to 34 ms: 77 to 83 on
         * 'hello'), so 50 puts 'hello' at about 99 and 97 ms and 'world' at about 79 and 70: three of the
         * four within a frame (17 ms) of Gboard's, where 34 and 65 each leave two (65: 'hello' about
         * 113). The r08 and r09 recordings, 40 ms per event, are recognised at their second move, 80 ms
         * in, and show then as before; faster paces (17 to 24 ms per event, recognised at their second or
         * third move) and the eval's 0.4 s strokes show at this floor.
         */
        const val ONSET_MIN_MS = 50L

        /** Up to this path length (key widths) a glide that found no word falls back to typing a key. */
        private const val SHORT_SLIDE_KEYS = 2.5f
    }
}
