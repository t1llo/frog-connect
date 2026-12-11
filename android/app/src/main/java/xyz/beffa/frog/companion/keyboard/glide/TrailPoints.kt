package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The points of glide trails, smoothed, each with the time its touch sample was taken, in a fixed ring
 * (no allocation after construction). Touch samples come in with [add]; each segment between samples
 * is filled in along a Catmull-Rom curve once the sample after it is known, so the drawn trail is a
 * smooth curve even at a 60 Hz touch rate, and each point in it takes its time from the two samples
 * around it. The newest sample ([headX], [headY], [headTime]) is not smoothed yet; [forEachPiece]
 * joins it to the ribbon with a straight piece once a frame has shown it.
 *
 * The ribbon runs a frame behind the finger: [forEachPiece] draws the samples there were at the last
 * frame ([markShown]), ending where the fingertip was then; a sample that came since shows in the next
 * frame, and nothing marks the fingertip ahead of the ribbon's end (r18c: Gboard's ribbon runs whole to
 * its head in every recorded frame; GlideTrail has the evidence). A resting finger is caught up with at
 * once. A stroke [start]ed is not drawn at all in the frame of recognition nor in those within
 * [RECOGNITION_EMPTY_MS] after it ([holding], [beginFrame]): two frames at 60 Hz, about one recorded
 * frame, as Gboard's one empty recorded frame before its first ribbon; [finish] shows all of it.
 *
 * Every point ages on its own from its sample's time, as on Gboard ([widthAt], [alphaAt] of the age),
 * whether the finger moves on, rests or has lifted. A sample within the minimum step of the one before
 * adds no point, but its time keeps that spot fresh, as each event does on Gboard (rec_glide's six
 * events held on 'l': that spot keeps its colour through the hold and fades from the last of them,
 * while the stretch before it ages on); a finger that sends no events at all ages everywhere, its head
 * too. A lifted trail changes only by ageing, its tail retracting until the last segment is gone
 * [LIFETIME_MS] after its sample. [start] begins the next stroke without cutting what is left of the
 * last one (the two are never joined); [dropExpired] lets go of points no longer drawn.
 */
class TrailPoints(private val capacity: Int = 512) {
    private val px = FloatArray(capacity)
    private val py = FloatArray(capacity)
    private val pt = LongArray(capacity)
    /** Whether the point begins a stroke: it is not joined to the point before it. */
    private val ps = BooleanArray(capacity)
    /** The serial of the touch sample each point ends at (see [serial]). */
    private val pn = IntArray(capacity)
    private var first = 0

    /** Smoothed points held, oldest first ([x], [y], [time] index 0 until [size]). */
    var size = 0
        private set

    // The last raw samples of the stroke being drawn, newest last.
    private val rx = FloatArray(4)
    private val ry = FloatArray(4)
    private val rt = LongArray(4)
    /** The last time a sample landed on each raw sample's spot (itself, or one within the minimum step after it). */
    private val rr = LongArray(4)
    /** Each raw sample's serial. */
    private val rn = IntArray(4)
    private var raw = 0
    private var pendingHead = false
    /** The next point pushed begins a stroke. */
    private var strokeStart = true

    /** Touch samples taken so far (those within the minimum step of the last not counted): the newest one's serial. */
    private var serial = 0
    /** The newest sample's serial at the last frame ([markShown]): the ribbon is drawn up to it. */
    private var shown = 0
    /** The serial of the first sample of the stroke being drawn. */
    private var strokeFirst = 0

    // The newest samples' times and serials, a ring of [NOTES] ([notes] of them, the next at [noteNext]):
    // which samples a frame skipped in a hold would have had ([beginFrame]).
    private val nt = LongArray(NOTES)
    private val nn = IntArray(NOTES)
    private var notes = 0
    private var noteNext = 0

    /**
     * The stroke just [start]ed is held out of the frames ([holding]) until this time: [HOLD_UNSET] until
     * the frame of recognition sets it ([beginFrame]), [NO_HOLD] once it shows.
     */
    private var holdUntil = NO_HOLD

    /**
     * The stroke being drawn shows nothing yet: the frame of recognition and those within
     * [RECOGNITION_EMPTY_MS] after it ([beginFrame]). Older strokes still draw.
     */
    var holding = false
        private set

    /**
     * When the stroke being held first shows, once the frame of recognition has set it ([beginFrame]);
     * [NO_HOLD_END] before that frame and when no stroke is held. No frame before this time shows anything
     * new of the stroke (GlideTrail draws none: an identical frame records as a second empty one).
     */
    val holdEnd: Long get() = if (holding && holdUntil != HOLD_UNSET) holdUntil else NO_HOLD_END

    /** The stroke's hold ended and no frame has drawn it since ([takeFirstDrawn]). */
    private var firstDrawPending = false

    /** True while the newest sample is not yet among the smoothed points. */
    val hasHead: Boolean get() = pendingHead
    // The newest sample of the stroke being drawn (also while it is the stroke's only one).
    val headX: Float get() = rx[(raw - 1).coerceIn(0, 3)]
    val headY: Float get() = ry[(raw - 1).coerceIn(0, 3)]
    val headTime: Long get() = rt[(raw - 1).coerceIn(0, 3)]

    /**
     * The newest sample's spot was touched again later (the finger rests there) at this time, or
     * [NO_REST]: [forEachPiece] draws a dot there as fresh as that.
     */
    val restTime: Long get() = if (raw > 0 && rr[raw - 1] > rt[raw - 1]) rr[raw - 1] else NO_REST

    fun x(i: Int): Float = px[(first + i) % capacity]
    fun y(i: Int): Float = py[(first + i) % capacity]
    fun time(i: Int): Long = pt[(first + i) % capacity]
    fun startsStroke(i: Int): Boolean = ps[(first + i) % capacity]

    /** Points held: the smoothed ones, then the head while there is one ([pointX], [pointY], [pointTime]). */
    val drawnSize: Int get() = size + if (pendingHead) 1 else 0

    fun pointX(i: Int): Float = if (i < size) x(i) else headX
    fun pointY(i: Int): Float = if (i < size) y(i) else headY
    fun pointTime(i: Int): Long = if (i < size) time(i) else headTime
    /** The head never begins a stroke: the stroke's first sample is smoothed in when it comes. */
    fun pointStartsStroke(i: Int): Boolean = i < size && startsStroke(i)

    /** The last frame had the newest sample: the ribbon reaches it ([markShown]). */
    val headShown: Boolean get() = shown >= serial

    /** Samples came since the last frame ([markShown]): the ribbon is a frame behind the fingertip. */
    val lagging: Boolean get() = shown < serial

    /**
     * Points [forEachPiece] draws, the first of [drawnSize]: those of the samples there were at the last
     * frame ([markShown]). They end on the newest of those samples: once the sample after it has come, the
     * curve up to it is smoothed in.
     */
    val shownSize: Int
        get() {
            if (shown >= serial && !holding) return drawnSize
            // Only the newest points can be newer than the mark (serials grow along the ring); while the
            // stroke is held back, none of it shows.
            val limit = if (holding) minOf(shown, strokeFirst - 1) else shown
            var n = size
            while (n > 0 && pn[(first + n - 1) % capacity] > limit) n--
            return n
        }

    /** A frame was drawn with every sample there is now: the next one's ribbon reaches them. */
    fun markShown() {
        shown = serial
    }

    /**
     * A frame at [now] begins: the first one after [start] (the frame of recognition) holds the new stroke
     * back for [RECOGNITION_EMPTY_MS] ([holding]); a frame from then on shows it, through the samples the
     * last frame had. The frames of the hold are not drawn (TrailHoldFrames), so the one that ends it shows
     * the samples the vsync before it would have had ([HOLD_END_LAG_MS]), not just those the frame of
     * recognition had: its ribbon is a frame behind the finger, as every later one, not the whole hold.
     * Calling it again for the same frame changes nothing.
     *
     * Returns true for the one frame in which the stroke [start]ed last first shows (its hold ends): the
     * frame its ribbon first draws in, after which its first live word may show (GlideLiveOnset). Never
     * for a stroke [finish]ed or dropped while still held. The drawer reports that first drawn frame
     * with [takeFirstDrawn], which also covers a hold that ends on a frame with nothing to draw.
     */
    fun beginFrame(now: Long): Boolean {
        if (holdUntil == NO_HOLD) return false
        if (holdUntil == HOLD_UNSET) holdUntil = now + RECOGNITION_EMPTY_MS
        if (now >= holdUntil) {
            holding = false
            holdUntil = NO_HOLD
            firstDrawPending = true
            shown = maxOf(shown, serialAt(now - HOLD_END_LAG_MS))
            return true
        }
        return false
    }

    /** The newest sample's serial taken at or before [time] (of those noted), or [shown] when none is. */
    private fun serialAt(time: Long): Int {
        for (k in 1..notes) {
            val i = (noteNext - k + NOTES) % NOTES
            if (nt[i] <= time) return nn[i]
        }
        return shown
    }

    /**
     * Called after a frame that drew something: true once per stroke, in the first such frame from the
     * end of its hold on ([beginFrame]), the frame its ribbon first draws in. A frame that ends the hold
     * with nothing to draw leaves it for the next one that draws. Never for a stroke [finish]ed or
     * dropped before then, nor after a new one [start]s.
     */
    fun takeFirstDrawn(): Boolean {
        if (!firstDrawPending) return false
        firstDrawPending = false
        return true
    }

    /**
     * The pieces of the trails as drawn, oldest first, up to the samples the last frame had
     * ([shownSize], [markShown]): each pair of neighbouring points of a stroke, then, once a frame has
     * had the head, a straight piece from the newest of them to it, so the ribbon reaches the fingertip
     * instead of trailing it by a sample (once the next sample comes the head is smoothed in and the piece
     * becomes part of the curve), and a dot where the finger rests ([restTime]). [piece] gets each
     * piece's ends and the time of its newer end, which sets its width and opacity; a stroke of one point
     * is a piece with both ends on it (drawn as a dot).
     */
    inline fun forEachPiece(piece: (x0: Float, y0: Float, x1: Float, y1: Float, time: Long) -> Unit) {
        val n = shownSize
        for (i in 0 until n) {
            val next = i + 1
            if (next < n && !pointStartsStroke(next)) {
                piece(pointX(i), pointY(i), pointX(next), pointY(next), pointTime(next))
            } else if (pointStartsStroke(i)) {
                // A stroke of this point alone.
                piece(pointX(i), pointY(i), pointX(i), pointY(i), pointTime(i))
            }
        }
        val rest = restTime
        if (rest != NO_REST && headShown && !holding) piece(headX, headY, headX, headY, rest)
    }

    /**
     * One frame of the trails as of [now], as GlideTrail draws it: [piece] for each piece of the ribbon
     * up to the samples the last frame had ([forEachPiece]) at the width and opacity of its newer end's
     * age ([widthAt] of [headWidth], [alphaAt] of [headAlpha]), oldest first, and nothing else: no
     * fingertip dot ahead of the ribbon's end. Then the frame is marked shown ([markShown]), so the next
     * one's ribbon reaches every sample there is now. Nothing too old to see is passed on, nor anything of
     * a stroke still held back ([beginFrame], called first).
     */
    inline fun drawFrame(
        now: Long,
        headWidth: Float,
        headAlpha: Float,
        piece: (x0: Float, y0: Float, x1: Float, y1: Float, width: Float, alpha: Float) -> Unit,
    ) {
        beginFrame(now)
        forEachPiece { x0, y0, x1, y1, time ->
            val width = widthAt(now - time, headWidth)
            if (width > 0f) piece(x0, y0, x1, y1, width, alphaAt(now - time, headAlpha))
        }
        markShown()
    }

    /** Forgets every trail. */
    fun clear() {
        first = 0
        size = 0
        raw = 0
        pendingHead = false
        strokeStart = true
        serial = 0
        shown = 0
        strokeFirst = 0
        notes = 0
        noteNext = 0
        endHold()
    }

    private fun endHold() {
        holding = false
        holdUntil = NO_HOLD
        firstDrawPending = false
    }

    /**
     * A new stroke: its first sample is not joined to what is left of the last one, which keeps ageing.
     * The next frame (the frame of recognition) and those within [RECOGNITION_EMPTY_MS] after it show
     * nothing of it ([holding]); the one after them what there was of it a frame before it ([beginFrame]).
     */
    fun start() {
        restart()
        holding = true
        holdUntil = HOLD_UNSET
    }

    private fun restart() {
        firstDrawPending = false
        raw = 0
        pendingHead = false
        strokeStart = true
        shown = serial
        strokeFirst = serial + 1
    }

    /** Drops the stroke being drawn (or the last one), leaving older strokes as they are. */
    fun dropStroke() {
        // Nothing of a stroke just started is in the ring yet.
        if (!strokeStart) {
            while (size > 0) {
                val last = startsStroke(size - 1)
                size--
                if (last) break
            }
            if (size == 0) first = 0
        }
        restart()
        endHold()
    }

    /**
     * Lets go of the oldest points while they no longer show: a point stays while the piece after it does
     * (its newer end at [cutoff] or later); a point alone in its stroke stays until it is [cutoff] old.
     * Returns false when nothing is left to draw.
     */
    fun dropExpired(cutoff: Long): Boolean {
        while (size > 0) {
            val next = if (size > 1) 1 else if (pendingHead) 1 else -1
            val shownUntil = if (next < 0 || pointStartsStroke(next)) time(0) else pointTime(next)
            if (shownUntil > cutoff) break
            first = (first + 1) % capacity
            size--
            // The stroke's next point starts what is left of it.
            if (size > 0) ps[first] = true
        }
        if (size == 0) first = 0
        return size > 0 || pendingHead && headTime > cutoff || restTime > cutoff
    }

    /**
     * Adds a touch sample taken at [time]. A sample closer than [minStep] to the previous one adds no
     * point but keeps that spot fresh ([restTime]); segments are subdivided every [subStep] (at most 8
     * pieces).
     */
    fun add(x: Float, y: Float, time: Long, minStep: Float, subStep: Float) {
        if (raw > 0) {
            val l = (raw - 1).coerceAtMost(3)
            val dx = x - rx[l]
            val dy = y - ry[l]
            if (dx * dx + dy * dy < minStep * minStep) {
                if (time > rr[l]) rr[l] = time
                return
            }
        }
        if (raw == 4) {
            for (i in 0 until 3) {
                rx[i] = rx[i + 1]
                ry[i] = ry[i + 1]
                rt[i] = rt[i + 1]
                rr[i] = rr[i + 1]
                rn[i] = rn[i + 1]
            }
            raw = 3
        }
        serial++
        if (raw == 0) strokeFirst = serial
        nt[noteNext] = time
        nn[noteNext] = serial
        noteNext = (noteNext + 1) % NOTES
        if (notes < NOTES) notes++
        rx[raw] = x
        ry[raw] = y
        rt[raw] = time
        rr[raw] = time
        rn[raw] = serial
        raw++
        when {
            raw == 1 -> push(x, y, time, serial)
            // The stroke's first spot is left: a rest on it stays in the ribbon as a dot that fresh.
            raw == 2 -> pushRest(0)
            // The segment before the previous sample is now fully known: smooth it in.
            else -> emitSegment(raw - 3, subStep, closing = false)
        }
        pendingHead = raw >= 2
    }

    /** The finger lifted: smooth in the last segment too and show all of it in the next frame. The stroke ages on as it is. */
    fun finish(subStep: Float) {
        if (raw >= 2) emitSegment(raw - 2, subStep, closing = true) else if (raw == 1) pushRest(0)
        pendingHead = false
        raw = 0
        strokeStart = true
        shown = serial
        endHold()
    }

    /**
     * Smooths the segment from raw sample [a] to [a] + 1 into the ring (the start is already there), its
     * points timed from when the finger left [a] to when it reached [a] + 1, then the rest on [a] + 1.
     */
    private fun emitSegment(a: Int, subStep: Float, closing: Boolean) {
        val b = a + 1
        val z = if (a > 0) a - 1 else a
        val c = if (closing) b else b + 1
        val dx = rx[b] - rx[a]
        val dy = ry[b] - ry[a]
        val len = sqrt(dx * dx + dy * dy)
        val pieces = ceil(len / subStep.coerceAtLeast(0.5f)).toInt().coerceIn(1, 8)
        val t0 = rr[a]
        val dt = (rt[b] - t0).coerceAtLeast(0L)
        for (s in 1..pieces) {
            val t = s.toFloat() / pieces
            push(
                catmullRom(rx[z], rx[a], rx[b], rx[c], t),
                catmullRom(ry[z], ry[a], ry[b], ry[c], t),
                if (s == pieces) rt[b] else t0 + dt * s / pieces,
                rn[b],
            )
        }
        pushRest(b)
    }

    /** Raw sample [i] was rested on after it came: a point on it as fresh as the last touch there (a dot). */
    private fun pushRest(i: Int) {
        if (rr[i] > rt[i]) push(rx[i], ry[i], rr[i], rn[i])
    }

    private fun push(x: Float, y: Float, time: Long, sample: Int) {
        val begins = strokeStart || size == 0
        val i: Int
        if (size == capacity) {
            i = first
            first = (first + 1) % capacity
            // The oldest stroke loses its first point: the next one starts what is left of it.
            ps[first] = true
        } else {
            i = (first + size) % capacity
            size++
        }
        px[i] = x
        py[i] = y
        pt[i] = time
        pn[i] = sample
        ps[i] = begins
        strokeStart = false
    }

    companion object {
        fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
            val t2 = t * t
            val t3 = t2 * t
            return 0.5f * (2f * p1 + (p2 - p0) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 + (3f * p1 - p0 - 3f * p2 + p3) * t3)
        }

        /**
         * Width of the trail where its sample is [ageMs] old: [headWidth] for the first [HOLD_MS], then
         * narrowing evenly to nothing at [WIDTH_END_MS], as Gboard's ribbon does (GlideTrail has the
         * measurements). No floor: an old part of a long or slow word is gone, not a thin line.
         */
        fun widthAt(ageMs: Long, headWidth: Float): Float = headWidth * fade(ageMs, WIDTH_END_MS)

        /** Opacity (0..1) of the trail where its sample is [ageMs] old: [headAlpha], then evenly to 0 at [ALPHA_END_MS]. */
        fun alphaAt(ageMs: Long, headAlpha: Float): Float = headAlpha * fade(ageMs, ALPHA_END_MS)

        private fun fade(ageMs: Long, endMs: Long): Float = when {
            ageMs <= HOLD_MS -> 1f
            ageMs >= endMs -> 0f
            else -> 1f - (ageMs - HOLD_MS).toFloat() / (endMs - HOLD_MS)
        }

        /** How long a sample keeps the head's width and colour (Gboard: 40 px and all its colour up to 90 ms). */
        const val HOLD_MS = 90L

        /** When a sample's width is gone (Gboard: 21 px at 460 ms, 9 at 710, none to see from 870). */
        const val WIDTH_END_MS = 920L

        /** When its colour would be gone (Gboard: 54% at 500 ms, 25% at 710, 18% at 840, a slow tail). */
        const val ALPHA_END_MS = 960L

        /** A sample is drawn until it is this old (its width is gone then); the last segment of a lifted trail too. */
        const val LIFETIME_MS = WIDTH_END_MS

        /** [restTime] when the finger has not rested on its newest sample. */
        const val NO_REST = Long.MIN_VALUE

        /** [holdEnd] while no stroke is held, or before the frame of recognition. */
        const val NO_HOLD_END = Long.MIN_VALUE

        /**
         * How long after the frame of recognition a new stroke stays out of the frames: those before it
         * show none of it. 33 ms at 60 Hz (two frames) and 90 Hz (three), 25 ms at 120 Hz (three), about
         * one recorded frame (25 to 38 ms apart): Gboard's four rec_glide recordings each have exactly one empty
         * recorded frame between the last key preview and the first ribbon, which one empty 60 Hz frame
         * (17 ms) is caught in only about half the time (GlideTrailInkTest has the replay). Set halfway
         * between two and three 60 Hz frames, so a late frame of a few ms does not add a third.
         */
        const val RECOGNITION_EMPTY_MS = 25L

        /**
         * The frame that ends a hold shows the samples taken this long before it or earlier: those the
         * vsync before it had, a 60 Hz frame (16.7 ms) before. At a faster rate that frame's ribbon is
         * one more frame behind the finger, then each frame catches up as usual.
         */
        const val HOLD_END_LAG_MS = 17L

        /** Samples noted for [beginFrame]: more than come in [HOLD_END_LAG_MS] at any touch rate. */
        private const val NOTES = 16

        private const val NO_HOLD = Long.MIN_VALUE
        private const val HOLD_UNSET = Long.MAX_VALUE
    }
}
