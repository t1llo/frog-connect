package xyz.beffa.frog.companion.keyboard

import android.view.MotionEvent
import xyz.beffa.frog.companion.keyboard.glide.GestureStartDetector
import xyz.beffa.frog.companion.keyboard.glide.GlideKeyboard
import kotlin.math.abs
import kotlin.math.sqrt

/** One finished (or in-progress) glide: its path in key-area pixels, the keys it ran over, and Shift then. */
class GlideStroke(val xs: FloatArray, val ys: FloatArray, val keyboard: GlideKeyboard, val shift: ShiftState) {
    val size: Int get() = xs.size
}

/**
 * Glide typing on the key area. [KeyboardView] tells it about letter-key touches in a few lines; it
 * decides when one becomes a glide ([GestureStartDetector]), records the path from every
 * [MotionEvent] sample (historical ones included), feeds the trail, and hands the stroke to its
 * [Listener]. Everything else about the touch (taps, slides to a neighbour, accents) stays the view's.
 *
 * Recognising a glide and showing it are two moments, as on Gboard. The detector decides early (a
 * fast move half a key from the touch-down), and from then on the touch is the glide's: no rollover,
 * long-press or chord types its key. But the glide shows only [ONSET_MS] after the touch-down, once
 * the finger is out of its first key ([LEAVE_KEYS]): until then the touch keeps the key preview of a
 * slide, following the finger onto the next key ([Host.onGlideFollow]), and the strip stays as it was.
 * At the onset the preview goes and the trail appears with the whole path since the touch-down
 * ([Host.onGlideShown]), then the live word ([Listener.onGlideShown], [Listener.onGlideUpdate]).
 * Gboard's rec_glide: the 'h' preview at the touch-down, 'g' as the finger crosses it, the trail
 * about 110 ms after the touch-down and the first live word a frame or two after it. A glide lifted
 * before its onset still types its word, with no trail flashed.
 *
 * Only one glide runs at a time, on the newest letter touch.
 */
class GlideInput(private val host: Host) {
    interface Host {
        /** Letter keys as laid out now, or null when this layout can't be glided on. */
        fun glideKeyboard(): GlideKeyboard?

        /**
         * Touch [pointerId] was just recognised as a glide: drop its long-press and mark it done so
         * nothing else types its key. Its press highlight and preview stay until [onGlideShown].
         */
        fun onGlideStarted(pointerId: Int)

        /**
         * Until the glide on [pointerId] shows, its key preview follows the finger, now at ([x], [y]),
         * onto the next key as a slide's does.
         */
        fun onGlideFollow(pointerId: Int, x: Float, y: Float) = Unit

        /** The glide on [pointerId] shows now (its trail appears): drop its press highlight and preview. */
        fun onGlideShown(pointerId: Int) = Unit

        /**
         * Asks for [GlideInput.onTimer] at [time] (the touch events' uptime clock), replacing the last
         * request; [NO_TIMER] cancels it.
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
        /** A touch was recognised as a glide; nothing of it shows yet ([onGlideShown]). */
        fun onGlideStart()

        /** The glide shows: its trail appears now, its first live word comes next ([onGlideUpdate]). */
        fun onGlideShown() = Unit

        /**
         * The glide so far, for live suggestions: the moment it shows (right after [onGlideShown]), then
         * about every [UPDATE_MS] while it grows, and once more for the last stretch the finger drew
         * when the moves stop coming. Gboard has its first live word up a frame or two after the trail.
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

    /** True from the moment a touch is recognised as a glide until it lifts or is cancelled. */
    var isGliding = false
        private set

    /** True once the glide shows (its trail and live word), from its onset until it lifts or is cancelled. */
    var isShown = false
        private set

    private val detector = GestureStartDetector()
    private var pointerId = NO_POINTER
    private var keyboard: GlideKeyboard? = null
    private var shiftAtStart = ShiftState.OFF
    private var startX = 0f
    private var startY = 0f
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var leftStartKey = false
    private var lastLetterUpTime = Long.MIN_VALUE / 2
    private var xs = FloatArray(256)
    private var ys = FloatArray(256)
    /** When each point of the path was sampled (the touch events' clock), for the trail's ageing. */
    private var ts = LongArray(256)
    private var count = 0
    private var minStep = 1f
    private var pathLength = 0f
    private var lastUpdateTime = 0L
    private var lastUpdateLength = 0f
    /** The path has grown since the last live update, which waits for [UPDATE_MS] to pass ([onTimer]). */
    private var updatePending = false
    private var timerAt = NO_TIMER
    private var trail: GlideTrail? = null
    private val trailOffset = FloatArray(2)

    /** A new touch went down; [letterKey] says whether it landed on a letter of a letters layout. */
    fun down(pointerId: Int, x: Float, y: Float, time: Long, letterKey: Boolean) {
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
        downTime = time
        lastX = x
        lastY = y
        leftStartKey = false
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
            begin(time)
        }
    }

    /** Ends the current move at [eventTime]; returns true when the pointer is gliding (the view leaves the move alone). */
    fun finishMove(eventTime: Long): Boolean {
        if (!isGliding) return false
        if (!isShown) {
            if (onsetDue(eventTime)) show(eventTime) else host.onGlideFollow(pointerId, lastX, lastY)
            return true
        }
        host.invalidateTrail()
        val kb = keyboard ?: return true
        if (pathLength <= lastUpdateLength) return true
        if (eventTime - lastUpdateTime >= UPDATE_MS && pathLength - lastUpdateLength >= kb.keyWidth * UPDATE_KEYS) {
            update(eventTime)
        } else if (!updatePending) {
            // Too soon for another live word: this stretch is decoded when the interval is up, whether
            // or not another move comes by then, so the strip catches up with where the finger stopped.
            updatePending = true
            schedule(lastUpdateTime + UPDATE_MS)
        }
        return true
    }

    /**
     * The time asked for with [Host.scheduleGlideTimer] has come ([now]): the glide's onset, or the live
     * update a stretch of path has waited for.
     */
    fun onTimer(now: Long) {
        timerAt = NO_TIMER
        if (!isGliding) return
        if (!isShown) {
            if (onsetDue(now)) show(now)
            return
        }
        if (updatePending) {
            if (now - lastUpdateTime >= UPDATE_MS) update(now) else schedule(lastUpdateTime + UPDATE_MS)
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
        // A glide lifted before its onset typed its word without showing a trail (trail is null). A
        // lifted trail ages out on its own: the next touch or glide doesn't cut it short.
        trail?.lift()
        trail = null
        host.invalidateTrail()
        return true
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

    /** The touch is recognised as a glide at [time]: it is the glide's from now on, shown or not. */
    private fun begin(time: Long) {
        isGliding = true
        isShown = false
        updatePending = false
        // The trail of the last glide may still be ageing out; this one starts a stroke of its own at its onset.
        trail = null
        host.onGlideStarted(pointerId)
        listener?.onGlideStart()
        val onset = downTime + ONSET_MS
        if (time < onset) schedule(onset)
    }

    /** The onset: [ONSET_MS] after the touch-down, with the finger out of its first key. */
    private fun onsetDue(now: Long): Boolean = isGliding && leftStartKey && now - downTime >= ONSET_MS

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
        // The first live word right away, not one update interval later.
        if (isGliding) update(time)
    }

    private fun update(time: Long) {
        val kb = keyboard ?: return
        lastUpdateTime = time
        lastUpdateLength = pathLength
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

    private fun snapshot(kb: GlideKeyboard) = GlideStroke(xs.copyOf(count), ys.copyOf(count), kb, shiftAtStart)

    companion object {
        private const val NO_POINTER = -1

        /** [Host.scheduleGlideTimer]'s "no timer". */
        const val NO_TIMER = Long.MIN_VALUE

        /**
         * How long after the touch-down a glide shows (its trail, its live word), at the earliest: Gboard's
         * trail comes about 110 ms after the touch-down on rec_glide, the slide's key preview until then.
         */
        const val ONSET_MS = 110L

        /** Live updates at most this often (the decode runs on a worker; stale results are dropped)... */
        const val UPDATE_MS = 50L
        /** ...and only once the path has grown this many key widths (or when the moves stop, [onTimer]). */
        const val UPDATE_KEYS = 0.25f
        /** How far from the start key's centre (in key widths / rows) counts as having left it. */
        const val LEAVE_KEYS = 0.65f
        /** Up to this path length (key widths) a glide that found no word falls back to typing a key. */
        private const val SHORT_SLIDE_KEYS = 2.5f
    }
}
