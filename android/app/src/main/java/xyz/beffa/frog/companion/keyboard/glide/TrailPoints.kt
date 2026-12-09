package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The points of a glide trail, smoothed, each with its position along the path, in a fixed ring (no
 * allocation after construction). Touch samples come in with [add]; each segment between samples is
 * filled in along a Catmull-Rom curve once the sample after it is known, so the drawn trail is a smooth
 * curve even at a 60 Hz touch rate. The newest sample ([headX], [headY]) is not smoothed yet;
 * [forEachPiece] joins it to the ribbon with a straight piece, so the ribbon always reaches the
 * fingertip.
 *
 * The ribbon's taper is by position, not age ([widthAt], [alphaAt] of the path length behind the
 * fingertip): a finger that rests or a slow word keeps its whole trail as it was, and only the ring's
 * capacity bounds how much of a very long path is kept.
 */
class TrailPoints(private val capacity: Int = 512) {
    private val px = FloatArray(capacity)
    private val py = FloatArray(capacity)
    /** Path length from the trail's first point to each point. */
    private val pd = FloatArray(capacity)
    private var first = 0

    /** Smoothed points held, oldest first ([x], [y], [distance] index 0 until [size]). */
    var size = 0
        private set

    // The newest smoothed point, kept apart from the ring (whose oldest points may be dropped).
    private var lastX = 0f
    private var lastY = 0f
    private var lastDistance = 0f

    // The last raw samples, newest last.
    private val rx = FloatArray(4)
    private val ry = FloatArray(4)
    private var raw = 0
    private var pendingHead = false

    /** True while the newest sample is not yet among the smoothed points. */
    val hasHead: Boolean get() = pendingHead
    val headX: Float get() = rx[(raw - 1).coerceAtLeast(0).coerceAtMost(3)]
    val headY: Float get() = ry[(raw - 1).coerceAtLeast(0).coerceAtMost(3)]

    fun x(i: Int): Float = px[(first + i) % capacity]
    fun y(i: Int): Float = py[(first + i) % capacity]
    fun distance(i: Int): Float = pd[(first + i) % capacity]

    /** Points drawn: the smoothed ones, then the head while there is one ([pointX], [pointY], [pointDistance]). */
    val drawnSize: Int get() = size + if (pendingHead) 1 else 0
    fun pointX(i: Int): Float = if (i < size) x(i) else headX
    fun pointY(i: Int): Float = if (i < size) y(i) else headY
    fun pointDistance(i: Int): Float = if (i < size) distance(i) else headDistance

    /** Where the fingertip is along the path: the newest drawn point's [pointDistance]. */
    val headDistance: Float
        get() {
            if (!pendingHead) return lastDistance
            val dx = headX - lastX
            val dy = headY - lastY
            return lastDistance + sqrt(dx * dx + dy * dy)
        }

    /**
     * The pieces of the trail as drawn, oldest first: each pair of neighbouring smoothed points, then a
     * straight piece from the newest of them to the head, so the ribbon reaches the fingertip instead of
     * trailing it by a sample with a dot ahead (once the next sample comes the head is smoothed in and the
     * piece becomes part of the curve). [piece] gets each piece's ends and their positions along the path
     * ([pointDistance]); a trail of one point has none (it is drawn as a dot).
     */
    inline fun forEachPiece(piece: (x0: Float, y0: Float, d0: Float, x1: Float, y1: Float, d1: Float) -> Unit) {
        for (i in 1 until drawnSize) piece(pointX(i - 1), pointY(i - 1), pointDistance(i - 1), pointX(i), pointY(i), pointDistance(i))
    }

    fun clear() {
        first = 0
        size = 0
        raw = 0
        pendingHead = false
        lastDistance = 0f
    }

    /**
     * Adds a touch sample. Samples closer than [minStep] to the previous one are skipped; segments
     * are subdivided every [subStep] (at most 8 pieces).
     */
    fun add(x: Float, y: Float, minStep: Float, subStep: Float) {
        if (raw > 0) {
            val l = (raw - 1).coerceAtMost(3)
            val dx = x - rx[l]
            val dy = y - ry[l]
            if (dx * dx + dy * dy < minStep * minStep) return
        }
        if (raw == 4) {
            for (i in 0 until 3) {
                rx[i] = rx[i + 1]
                ry[i] = ry[i + 1]
            }
            raw = 3
        }
        rx[raw] = x
        ry[raw] = y
        raw++
        when {
            raw == 1 -> push(x, y)
            // The segment before the previous sample is now fully known: smooth it in.
            raw >= 3 -> emitSegment(raw - 3, subStep, closing = false)
        }
        pendingHead = raw >= 2
    }

    /** The finger lifted: smooth in the last segment too. */
    fun finish(subStep: Float) {
        if (raw >= 2) emitSegment(raw - 2, subStep, closing = true)
        pendingHead = false
    }

    /** Smooths the segment from raw sample [a] to [a] + 1 into the ring (the start is already there). */
    private fun emitSegment(a: Int, subStep: Float, closing: Boolean) {
        val b = a + 1
        val z = if (a > 0) a - 1 else a
        val c = if (closing) b else b + 1
        val dx = rx[b] - rx[a]
        val dy = ry[b] - ry[a]
        val len = sqrt(dx * dx + dy * dy)
        val pieces = ceil(len / subStep.coerceAtLeast(0.5f)).toInt().coerceIn(1, 8)
        for (s in 1..pieces) {
            val t = s.toFloat() / pieces
            push(catmullRom(rx[z], rx[a], rx[b], rx[c], t), catmullRom(ry[z], ry[a], ry[b], ry[c], t))
        }
    }

    private fun push(x: Float, y: Float) {
        if (size > 0) {
            val dx = x - lastX
            val dy = y - lastY
            lastDistance += sqrt(dx * dx + dy * dy)
        } else {
            lastDistance = 0f
        }
        lastX = x
        lastY = y
        val i: Int
        if (size == capacity) {
            i = first
            first = (first + 1) % capacity
        } else {
            i = (first + size) % capacity
            size++
        }
        px[i] = x
        py[i] = y
        pd[i] = lastDistance
    }

    companion object {
        fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
            val t2 = t * t
            val t3 = t2 * t
            return 0.5f * (2f * p1 + (p2 - p0) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 + (3f * p1 - p0 - 3f * p2 + p3) * t3)
        }

        /**
         * Width of the trail [fromHead] px of path behind the fingertip: [headWidth] there, narrowing
         * evenly (as if to nothing [taper] px back) as Gboard's ribbon does (see GlideTrail for the
         * measurements) down to [MIN_WIDTH] of the head, a ribbon still, never a hairline, that holds
         * to the start of the path, however long it is or however long the finger has been down.
         */
        fun widthAt(fromHead: Float, taper: Float, headWidth: Float): Float =
            headWidth * max(1f - fromHead.coerceAtLeast(0f) / taper, MIN_WIDTH)

        /**
         * Opacity (0..1) of the trail [fromHead] px of path behind the fingertip: [headAlpha] there,
         * fading slowly at first and faster later (1 - t^1.3 of the length over [taper]) down to
         * [MIN_ALPHA], which holds like the width.
         */
        fun alphaAt(fromHead: Float, taper: Float, headAlpha: Float): Float {
            val t = (fromHead.coerceAtLeast(0f) / taper).coerceAtMost(1f)
            val a = headAlpha * (1f - t.toDouble().pow(ALPHA_EXPONENT).toFloat())
            return max(a, min(MIN_ALPHA, headAlpha))
        }

        /** Stroke width of a piece of the trail whose ends lie [olderFromHead] and [newerFromHead] px behind the fingertip: the mean of their [widthAt]. */
        fun pieceWidth(olderFromHead: Float, newerFromHead: Float, taper: Float, headWidth: Float): Float =
            (widthAt(olderFromHead, taper, headWidth) + widthAt(newerFromHead, taper, headWidth)) / 2f

        /**
         * After the lift the whole ribbon, its taper as it was at the lift, narrows and fades together.
         * The factor for its width [sinceLiftMs] after the lift: 1 - (t / [LIFT_FADE_MS])^0.8, quick at
         * first and ever gentler, nothing left at [LIFT_FADE_MS].
         */
        fun liftWidth(sinceLiftMs: Long): Float {
            val t = sinceLiftMs.coerceAtLeast(0L).toFloat() / LIFT_FADE_MS
            return if (t >= 1f) 0f else 1f - t.toDouble().pow(LIFT_WIDTH_EXPONENT).toFloat()
        }

        /**
         * ...and for its opacity, every part alike: 1 - (t / [LIFT_ALPHA_MS])², holding at first, then
         * faster, so the faint tail drops out of sight before the head; 0 from [LIFT_FADE_MS].
         */
        fun liftAlpha(sinceLiftMs: Long): Float {
            val t = sinceLiftMs.coerceAtLeast(0L).toFloat()
            if (t >= LIFT_FADE_MS) return 0f
            val f = t / LIFT_ALPHA_MS
            return (1f - f * f).coerceAtLeast(0f)
        }

        /**
         * The share of the head's width at which the ribbon stops narrowing: 17 px of 39, so a word's
         * older segments stay a ribbon of 16 px or more for as long as the finger is down, as Gboard's do
         * while a word is drawn.
         */
        const val MIN_WIDTH = 0.44f

        /** The thin tail's opacity (Gboard's faintest measured: 29% of the colour). */
        const val MIN_ALPHA = 0.3f

        /**
         * How long the trail lasts after the lift. Gboard's on rec_glide (round 7, light: r7_glide2.py,
         * the pixels clearly in the trail's colour, against the frame at the lift), 'world': 83% at +42
         * ms, 69% at +89, 54% at +159, 49% at +198, 37% at +251, 26% at +329, 15% at +375, 10% at +424, 3%
         * at +490, nothing at +524. [liftWidth] and [liftAlpha] leave 86, 73, 63, 55, 42, 29, 19, 8, 0%
         * of the same count on the same stroke (GlideTrailInkTest), between half and two thirds of it from
         * +170 to +200 ms on every word, light and dark.
         */
        const val LIFT_FADE_MS = 500f

        /** The width's fade after the lift, 1 - (t / [LIFT_FADE_MS]) to this power. */
        private const val LIFT_WIDTH_EXPONENT = 0.8

        /** When the opacity's fade after the lift ([liftAlpha]) would reach 0. */
        const val LIFT_ALPHA_MS = 700f

        private const val ALPHA_EXPONENT = 1.3
    }
}
