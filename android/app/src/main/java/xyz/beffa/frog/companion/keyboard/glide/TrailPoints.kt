package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * The points of glide trails, smoothed, each with the time its touch sample was taken, in a fixed ring
 * (no allocation after construction). Touch samples come in with [add]; each segment between samples
 * is filled in along a Catmull-Rom curve once the sample after it is known, so the drawn trail is a
 * smooth curve even at a 60 Hz touch rate, and each point in it takes its time from the two samples
 * around it. The newest sample ([headX], [headY], [headTime]) is not smoothed yet; [forEachPiece]
 * joins it to the ribbon with a straight piece, so the ribbon always reaches the fingertip.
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
    private var raw = 0
    private var pendingHead = false
    /** The next point pushed begins a stroke. */
    private var strokeStart = true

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

    /** Points drawn: the smoothed ones, then the head while there is one ([pointX], [pointY], [pointTime]). */
    val drawnSize: Int get() = size + if (pendingHead) 1 else 0
    fun pointX(i: Int): Float = if (i < size) x(i) else headX
    fun pointY(i: Int): Float = if (i < size) y(i) else headY
    fun pointTime(i: Int): Long = if (i < size) time(i) else headTime
    /** The head never begins a stroke: the stroke's first sample is smoothed in when it comes. */
    fun pointStartsStroke(i: Int): Boolean = i < size && startsStroke(i)

    /**
     * The pieces of the trails as drawn, oldest first: each pair of neighbouring points of a stroke, then
     * a straight piece from the newest of them to the head, so the ribbon reaches the fingertip instead of
     * trailing it by a sample (once the next sample comes the head is smoothed in and the piece becomes
     * part of the curve), and a dot where the finger rests ([restTime]). [piece] gets each piece's ends
     * and the time of its newer end, which sets its width and opacity; a stroke of one point is a piece
     * with both ends on it (drawn as a dot).
     */
    inline fun forEachPiece(piece: (x0: Float, y0: Float, x1: Float, y1: Float, time: Long) -> Unit) {
        val n = drawnSize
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
        if (rest != NO_REST) piece(headX, headY, headX, headY, rest)
    }

    /** Forgets every trail. */
    fun clear() {
        first = 0
        size = 0
        raw = 0
        pendingHead = false
        strokeStart = true
    }

    /** A new stroke: its first sample is not joined to what is left of the last one, which keeps ageing. */
    fun start() {
        raw = 0
        pendingHead = false
        strokeStart = true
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
        start()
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
            }
            raw = 3
        }
        rx[raw] = x
        ry[raw] = y
        rt[raw] = time
        rr[raw] = time
        raw++
        when {
            raw == 1 -> push(x, y, time)
            // The stroke's first spot is left: a rest on it stays in the ribbon as a dot that fresh.
            raw == 2 -> pushRest(0)
            // The segment before the previous sample is now fully known: smooth it in.
            else -> emitSegment(raw - 3, subStep, closing = false)
        }
        pendingHead = raw >= 2
    }

    /** The finger lifted: smooth in the last segment too. The stroke ages on as it is. */
    fun finish(subStep: Float) {
        if (raw >= 2) emitSegment(raw - 2, subStep, closing = true) else if (raw == 1) pushRest(0)
        pendingHead = false
        raw = 0
        strokeStart = true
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
            )
        }
        pushRest(b)
    }

    /** Raw sample [i] was rested on after it came: a point on it as fresh as the last touch there (a dot). */
    private fun pushRest(i: Int) {
        if (rr[i] > rt[i]) push(rx[i], ry[i], rr[i])
    }

    private fun push(x: Float, y: Float, time: Long) {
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
    }
}
