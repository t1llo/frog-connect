package xyz.beffa.frog.companion.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import xyz.beffa.frog.companion.keyboard.glide.TrailPoints
import kotlin.math.max
import kotlin.math.min

/**
 * The glide trail Gboard draws under the finger: a translucent ribbon in the accent container tone
 * (the enter key's colour, system_accent1_200 #B0C6FF on the baseline palette, in light and dark
 * alike, so the key labels show through it), [HEAD_WIDTH_DP] wide and nearly opaque at the
 * fingertip ([HEAD_ALPHA]; [HEAD_ALPHA_DARK] over dark keys, where Gboard's core reads a little
 * stronger). The enter key is accent1_200 in both themes once the round-4 keys palette is merged
 * (its KeyPaletteTest pins it); until then the trail takes whatever colour the enter key has.
 *
 * It narrows and fades from the fingertip back along the path ([TrailPoints.widthAt],
 * [TrailPoints.alphaAt] of the path length behind the fingertip, over [WIDTH_TAPER_DP] and
 * [ALPHA_TAPER_DP]) down to a ribbon still 16 px wide (never a hairline) that holds to the start of
 * the path. Nothing in it ages while the finger is down: a finger that rests, or a word drawn slowly,
 * keeps its whole trail as it was, up to the ring's [CAPACITY] (round 7: Frog's trail aged and shrank
 * while the finger still moved, Gboard's grew to the end of the stroke). Once the finger lifts the
 * ribbon, as it was at the lift, narrows and loses colour as a whole, every part in the same
 * proportion, gone [TrailPoints.LIFT_FADE_MS] after the lift ([TrailPoints.liftWidth],
 * [TrailPoints.liftAlpha]).
 *
 * Measured on Gboard's recording (rec_glide, 1080 px wide, h-e-l-l-o and w-o-r-l-d, the same points
 * of the path followed frame by frame): 36 px wide and 97% of the colour at the head, 34 px 100 ms of
 * stroke behind it, 30 px and 80% at 200 ms, 26 px at 300 ms, 23 px and 60% at 400 ms, 19 px and 50%
 * at 500 ms, 16 px at 600 ms; the colour over the keys (185,203,250) in light, #98ADDB in dark. The
 * tapers are those lengths of 'world' at the recording's pace, fitted to Gboard's ink with the finger
 * at 'd' (GlideTrailInkTest). Where the path crosses itself the newer part covers the older one, it
 * does not darken.
 *
 * Drawn by [KeyOverlay] as one round-capped stroke per piece of the smoothed path into a layer the size
 * of the trail, each replacing what is under it (SRC), so joints and crossings never double up; nothing
 * is allocated while drawing. The newest touch sample, not yet smoothed in (that needs the sample after
 * it), is joined to the ribbon by a straight piece ([TrailPoints.forEachPiece]), so the ribbon reaches
 * the fingertip: no dot a sample ahead of it, a key apart with the eval's sparse events. A trail of a
 * single point is a round dot.
 */
class GlideTrail(private val theme: KeyboardTheme) {
    private val points = TrailPoints(CAPACITY)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    private val headWidth = theme.metrics.glyph(HEAD_WIDTH_DP)
    private val headAlpha = if (theme.dark) HEAD_ALPHA_DARK else HEAD_ALPHA
    private val widthTaper = theme.metrics.glyph(WIDTH_TAPER_DP)
    private val alphaTaper = theme.metrics.glyph(ALPHA_TAPER_DP)
    private val minStep = theme.dp(1f)
    private val subStep = theme.dp(3f)
    private var lifted = false
    private var liftedAt = 0L

    /** The lift's factors for the width and the opacity in the frame being drawn (1 while the finger is down). */
    private var widthFade = 1f
    private var alphaFade = 1f

    /** Starts a new trail, dropping what is left of the last one. */
    fun start() {
        points.clear()
        lifted = false
    }

    fun add(x: Float, y: Float) {
        if (lifted) return
        points.add(x, y, minStep, subStep)
    }

    /** The finger lifted at [time]: the trail stops growing and fades away. */
    fun lift(time: Long) {
        if (lifted) return
        points.finish(subStep)
        lifted = true
        liftedAt = time
    }

    fun clear() {
        points.clear()
        lifted = false
    }

    /** Draws the trail as of [now]; true while it still needs frames (fading after the lift). */
    fun draw(canvas: Canvas, now: Long): Boolean {
        val n = points.drawnSize
        widthFade = if (lifted) TrailPoints.liftWidth(now - liftedAt) else 1f
        alphaFade = if (lifted) TrailPoints.liftAlpha(now - liftedAt) else 1f
        // Nothing left to see: nothing drawn yet, or faded after the lift.
        if (n == 0 || widthFade <= 0f || alphaFade <= 0f) {
            if (lifted) clear()
            return false
        }
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (i in 0 until n) {
            left = min(left, points.pointX(i))
            right = max(right, points.pointX(i))
            top = min(top, points.pointY(i))
            bottom = max(bottom, points.pointY(i))
        }
        val pad = headWidth
        val saved = canvas.saveLayer(left - pad, top - pad, right + pad, bottom + pad, null)
        paint.color = theme.enterKey
        val head = points.headDistance
        if (n == 1) {
            setStyleFor(0f, 0f)
            canvas.drawPoint(points.pointX(0), points.pointY(0), paint)
        } else {
            // Oldest first: each piece replaces whatever older part of the trail lies under it; the last
            // one reaches the fingertip.
            points.forEachPiece { x0, y0, d0, x1, y1, d1 ->
                setStyleFor(head - d0, head - d1)
                if (paint.strokeWidth > 0f) canvas.drawLine(x0, y0, x1, y1, paint)
            }
        }
        canvas.restoreToCount(saved)
        // While the finger is down the trail changes only with a new sample, which asks for a frame.
        return lifted
    }

    /** Width and opacity of a piece whose ends lie [olderFromHead] and [newerFromHead] px of path behind the fingertip. */
    private fun setStyleFor(olderFromHead: Float, newerFromHead: Float) {
        paint.strokeWidth = TrailPoints.pieceWidth(olderFromHead, newerFromHead, widthTaper, headWidth) * widthFade
        paint.alpha = (TrailPoints.alphaAt(newerFromHead, alphaTaper, headAlpha) * alphaFade * 255f).toInt().coerceIn(0, 255)
    }

    companion object {
        /**
         * Points held, one per 3 dp of path: about 2300 dp, six widths of the keyboard, more than the
         * longest word's path; past that the oldest part of the path is dropped first.
         */
        const val CAPACITY = 768
        /** Width at the fingertip in key-area dp: 39 px on a 1080 px wide phone, drawn, it measures as Gboard's head on the recordings (36 px across at half its colour). */
        const val HEAD_WIDTH_DP = 13f
        /** Opacity of the colour at the fingertip. */
        const val HEAD_ALPHA = 0.97f

        /**
         * The same over dark keys: rec_glide's core (the trail's strongest pixels) reads (167,189,243) on
         * Gboard and (164,184,235) on Frog at [HEAD_ALPHA], about 0.945 of the colour over the keys
         * against 0.915; 3% more opacity, so the fingertip is fully opaque, closes it.
         */
        const val HEAD_ALPHA_DARK = 1f

        /**
         * The path length (key-area dp, as [HEAD_WIDTH_DP]) over which the width, narrowing evenly from
         * the head, would reach nothing; it stops at [TrailPoints.MIN_WIDTH] first, about 555 dp back
         * (five keys). Round 5's taper by age (925 ms, fitted to Gboard's ink with the finger at 'd')
         * along the last stretch of 'world' as rec_glide draws it (r-l-d, 1.05 dp a millisecond):
         * Gboard's peak ink within 4% (GlideTrailInkTest), and its widths measured by age at that pace
         * (TrailPointsTest).
         */
        const val WIDTH_TAPER_DP = 990f

        /** The same for the opacity ([TrailPoints.alphaAt]): about round 5's 850 ms. */
        const val ALPHA_TAPER_DP = 945f
    }
}
