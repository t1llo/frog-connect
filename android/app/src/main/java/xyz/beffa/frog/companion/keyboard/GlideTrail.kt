package xyz.beffa.frog.companion.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import xyz.beffa.frog.companion.keyboard.glide.TrailHoldFrames
import xyz.beffa.frog.companion.keyboard.glide.TrailPoints
import kotlin.math.max
import kotlin.math.min

/**
 * The glide trail Gboard draws under the finger: a translucent ribbon in the accent container tone
 * (the enter key's colour, system_accent1_200 #B0C6FF on the baseline palette, in light and dark
 * alike, so the key labels show through it), [HEAD_WIDTH_DP] wide and nearly opaque at the
 * fingertip ([HEAD_ALPHA]; [HEAD_ALPHA_DARK] over dark keys).
 *
 * Every part of it ages from the moment its touch sample was taken (the MotionEvent's time, historical
 * samples included), whether the finger moves on, rests or has lifted: it keeps the head's width and
 * colour for [TrailPoints.HOLD_MS], then narrows evenly to nothing at [TrailPoints.WIDTH_END_MS] and
 * loses its colour evenly towards [TrailPoints.ALPHA_END_MS] ([TrailPoints.widthAt],
 * [TrailPoints.alphaAt]). So the older path behind the finger is thinner and paler; a finger resting
 * on a spot keeps that spot fresh with each event it sends there, as Gboard's head does on rec_glide's
 * 'l' (all its colour through the hold, fading from the last event there once the finger moves on);
 * after the lift nothing changes but the ageing: the tail retracts and the last segment is gone
 * [TrailPoints.LIFETIME_MS] after its sample. A new glide starts
 * a stroke of its own beside what is left of the last one, which ages out undisturbed.
 *
 * Measured on Gboard's r08 rec_glide (1080 px wide, light, the path point at x = 600 on h-e followed
 * frame by frame from about 0.80 s; widths are the pixels with blue minus red over 12 in a vertical cut,
 * opacity the core's share of the head's): 40 px and all the colour up to 90 ms old, 36 px and 0.89 at
 * 140 ms, 32 px and 0.75 at 290, 26 px and 0.65 at 400, 20 px and 0.54 at 500, 16 px and 0.38 at 600,
 * 9 px and 0.25 at 710, 2 px and 0.18 at 840, nothing to see from 870 ms; e-l, l-o, w-o-r-l-d and the
 * dark recording age the same (TrailPointsTest, GlideTrailInkTest). The cut crosses h-e 22 degrees off
 * horizontal, so 40 px there is a ribbon 37 px across: Gboard's head is 36-38 px wide wherever it is cut
 * across, Frog's r08 head (13 dp, 39 px) 2 to 4 px wider on the same cuts and frames.
 *
 * Drawn by [KeyOverlay] under previews and popups, as one round-capped stroke per piece of the smoothed
 * path into a layer the size of the trail, each replacing what is under it (SRC), so joints and
 * crossings never double up (the newer part covers the older one); nothing is allocated while drawing.
 * The newest touch sample, not yet smoothed in (that needs the sample after it), is joined to the
 * ribbon by a straight piece ([TrailPoints.forEachPiece]) once a frame has shown it.
 *
 * The ribbon runs a frame behind the finger and nothing marks the fingertip ahead of it: each frame
 * draws the ribbon through the samples the frame before had, so a sample that just came shows in the
 * next frame, and the ribbon is whole up to its head in every frame. While the finger rests the next
 * frame catches up with it; after the lift the next frame shows every sample. Gboard's r18c rec_glide
 * (uinput, a sample every 7-8 ms, several per frame) shows its ribbon continuous to its head in every
 * recorded frame of both strokes, light and dark, with no dot apart from it. Rounds 9 to 18 drew a
 * round dot the head's size on the newest sample, fitted to r08 and r09, whose `input motionevent`s
 * came about 40 ms apart and where Gboard did show such a dot in 11 to 14 frames per run; under uinput
 * pacing it stood 30 to 120 px ahead of the ribbon's end in about 12 recorded frames per run (the r18
 * judges), where Gboard's has none. Dropping it rather than running the ribbon through the newest
 * sample also keeps the head about a frame behind the finger, nearer Gboard's measured lag (r18c: its
 * last growth 788 and 787 ms after the touch in light, Frog's 738 and 734).
 * The frame in which a glide is recognised shows none of its trail (its key preview is gone in it), nor
 * would one within [TrailPoints.RECOGNITION_EMPTY_MS] (25 ms) after it; the first frame from then on
 * (at 60 Hz the second after recognition, 33 ms on) shows the ribbon through the samples the vsync
 * before it had ([TrailPoints.HOLD_END_LAG_MS]), a frame behind the finger as every later frame, not
 * the whole hold behind it as the frame of recognition's samples would be: Gboard has exactly one such empty recorded frame before the first ribbon in
 * each of its four recordings, which a single empty 60 Hz frame would be caught in only about half the
 * time. No frame is drawn while the stroke is held: the one at the hold's end is asked for
 * ([frameRequest]); moves meanwhile do not redraw ([moveAsksFrame]), nor does an older trail ageing out ([draw]
 * asks no frame for it then; the frame at the hold's end draws it as old as it is by then). A frame
 * between shows nothing new, and screenrecord records it as a second empty frame; on the emulator's
 * 30 fps compositor it also takes the slot the first ribbon frame needs (r14 trace: the second stroke,
 * 0.75 s after the first, drew its old tail's last fade there, and its ribbon came a composition late).
 * [TrailHoldFrames] makes these decisions (TrailHoldFramesTest).
 *
 * The ribbon's GPU programs (round-capped pieces into a layer, a round point for a rested spot or a
 * stroke of one sample, the layer drawn back) are compiled on the trail's first draw, which comes with
 * the keyboard's first frame, by drawing a few slanted pieces and a point invisibly ([warmUp]); else the first glide after an install compiled them in
 * its first ribbon frame (r14 trace: 13 ms of the RenderThread's 25 ms there), which then showed a frame
 * late. They cost the keyboard's first frame a few ms (its own programs take about 120 ms there).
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
    private val minStep = theme.dp(1f)
    private val subStep = theme.dp(3f)
    /** A stroke is being drawn: the finger is down. */
    private var drawing = false
    /** The frames asked for while a new stroke is held ([frameRequest], [moveAsksFrame]). */
    private val holdFrames = TrailHoldFrames()
    /** The ribbon's GPU programs were compiled ([warmUp]). */
    private var warm = false

    /** Pieces of ribbon the last [draw] drew, 0 when it drew none (StripTrace's trailDraw); read only. */
    var drawnPieces = 0
        private set

    /** The area (px²) of the layer the last [draw] drew the ribbon into, 0 when it drew none; read only. */
    var layerArea = 0f
        private set

    /**
     * Runs (inside [draw]) in the frame the stroke [start]ed last first draws its ribbon in, once per
     * stroke: the glide's first live word shows from the frame after it (GlideInput.onTrailFirstFrame,
     * GlideLiveOnset). Never for a stroke lifted or dropped before then.
     */
    var onFirstFrame: Runnable? = null

    /** Asks the view for a frame at an uptime: the first one whose draw starts then or later. */
    fun interface FrameRequest {
        fun frameAt(time: Long)
    }

    /**
     * Asked (inside [draw]) in the frame of recognition for the frame at the end of the stroke's hold;
     * without one, every frame of the hold is drawn, as before round 14.
     */
    var frameRequest: FrameRequest? = null

    /**
     * Whether a touch sample, a lift or a cancel at [now] (uptime) needs a frame: not while the stroke
     * being drawn is held with the frame at its hold's end asked for, as nothing the finger does shows
     * before then ([TrailHoldFrames.moveAsksFrame]).
     */
    fun moveAsksFrame(now: Long): Boolean = holdFrames.moveAsksFrame(points.holdEnd, now)

    /**
     * Starts a new stroke; what is left of the last one keeps ageing out beside it. The next frame (the
     * frame of recognition) and those within [TrailPoints.RECOGNITION_EMPTY_MS] after it show nothing of
     * it, the one after them the ribbon through what it had a frame before ([TrailPoints.beginFrame]).
     */
    fun start() {
        points.start()
        drawing = true
        holdFrames.start()
    }

    /** A touch sample at ([x], [y]), taken at [time] (the MotionEvent's, on the uptime clock). */
    fun add(x: Float, y: Float, time: Long) {
        if (drawing) points.add(x, y, time, minStep, subStep)
    }

    /** The finger lifted: the stroke stops growing, shows whole from the next frame, and ages out like the rest. */
    fun lift() {
        if (!drawing) return
        points.finish(subStep)
        drawing = false
    }

    /** Drops the stroke being drawn (a glide that typed nothing or was cancelled), keeping older ones. */
    fun cancelStroke() {
        if (!drawing) return
        points.dropStroke()
        drawing = false
    }

    fun clear() {
        points.clear()
        drawing = false
    }

    /**
     * Draws the trail as of [now] (SystemClock.uptimeMillis, the touch events' clock): the ribbon through
     * the samples the last frame had and nothing ahead of it; the next frame's ribbon has every sample
     * there is now. True while some of it is still to be seen, as it ages from
     * frame to frame (always while the ribbon lags the fingertip), except while a new stroke is held with
     * the frame at the hold's end asked for ([TrailHoldFrames]): what is left of older strokes waits for that one.
     */
    fun draw(canvas: Canvas, now: Long): Boolean {
        drawnPieces = 0
        layerArea = 0f
        if (!warm && canvas.isHardwareAccelerated) warmUp(canvas)
        if (!points.dropExpired(now - TrailPoints.LIFETIME_MS)) {
            if (!drawing) points.clear()
            return false
        }
        // The frame of recognition, and those just after it, hold the new stroke back.
        points.beginFrame(now)
        val holdEnd = points.holdEnd
        val request = frameRequest
        // The frame of recognition: the next to show anything of the stroke is the one at the hold's end.
        val askAt = holdFrames.requestAt(holdEnd, canAsk = request != null)
        if (askAt != TrailHoldFrames.NONE) request?.frameAt(askAt)
        val n = points.shownSize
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
        // The rest on the head is drawn there.
        if (points.restTime != TrailPoints.NO_REST && !points.holding) {
            left = min(left, points.headX)
            right = max(right, points.headX)
            top = min(top, points.headY)
            bottom = max(bottom, points.headY)
        }
        if (left > right) {
            // None of it shows yet: the frame a glide is recognised in (or one just after it), with no older
            // trail ageing out. The frame at the hold's end is asked for: none is needed before it.
            points.markShown()
            return holdFrames.drawAsksNextFrame(holdEnd)
        }
        val pad = headWidth
        val saved = canvas.saveLayer(left - pad, top - pad, right + pad, bottom + pad, null)
        layerArea = (right - left + 2f * pad) * (bottom - top + 2f * pad)
        paint.color = theme.enterKey
        // Oldest first: each piece replaces whatever older part of the trail lies under it; the last one
        // ends where the fingertip was a frame ago (on it while the finger rests).
        points.drawFrame(
            now, headWidth, headAlpha,
            piece = { x0, y0, x1, y1, width, alpha ->
                drawnPieces++
                paint.strokeWidth = width
                paint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                if (x0 == x1 && y0 == y1) canvas.drawPoint(x0, y0, paint) else canvas.drawLine(x0, y0, x1, y1, paint)
            },
        )
        canvas.restoreToCount(saved)
        // The stroke's ribbon drew for the first time (a hold ending on an empty frame waits for this one).
        if (points.takeFirstDrawn()) onFirstFrame?.run()
        // An older trail ageing out during a new stroke's hold: the frame at the hold's end draws it next.
        return holdFrames.drawAsksNextFrame(points.holdEnd)
    }

    /**
     * Draws a short ribbon and a round point as [draw] does (into a layer, SRC, round caps), its pieces
     * narrowing and fading as ageing ones do, at opacities that round to nothing in the layer (under
     * [WARM_ALPHA]), so the GPU programs a ribbon needs are compiled now rather than in the first glide's
     * first ribbon frame. Pixel-identical: the layer stays empty.
     */
    private fun warmUp(canvas: Canvas) {
        warm = true
        val x = headWidth * 2f
        val y = headWidth * 2f
        val pad = headWidth
        // Slanted pieces, as a glide's are: a level one is a rounded rectangle to the renderer, not a path.
        val dy = subStep * WARM_SLOPE
        val saved = canvas.saveLayer(x - pad, y - pad, x + WARM_PIECES * subStep + pad, y + WARM_PIECES * dy + pad, null)
        val c = theme.enterKey
        val r = Color.red(c) / 255f
        val g = Color.green(c) / 255f
        val b = Color.blue(c) / 255f
        for (i in 0 until WARM_PIECES) {
            // Oldest first, as [draw] goes: narrower and fainter towards the start.
            val fresh = (i + 1).toFloat() / WARM_PIECES
            paint.setColor(Color.pack(r, g, b, WARM_ALPHA * fresh))
            paint.strokeWidth = headWidth * fresh
            canvas.drawLine(x + i * subStep, y + i * dy, x + (i + 1) * subStep, y + (i + 1) * dy, paint)
        }
        paint.setColor(Color.pack(r, g, b, WARM_ALPHA))
        paint.strokeWidth = headWidth
        canvas.drawPoint(x + WARM_PIECES * subStep, y + WARM_PIECES * dy, paint)
        canvas.restoreToCount(saved)
    }

    companion object {
        /**
         * Points held, one per 3 dp of path: about 2300 dp, six widths of the keyboard, more than the
         * fastest finger draws in [TrailPoints.LIFETIME_MS]; past that the oldest points go first.
         */
        const val CAPACITY = 768
        /**
         * Width at the fingertip in key-area dp: 36 px on a 1080 px wide phone. Gboard's head on r08's
         * rec_glide, against r08 Frog's 13 dp in the same frames: the rested 'l' (a vertical cut at
         * x = 968) 36-38 px to 38; horizontal cuts through l-o at y = 1760 and 1800 with the finger at o
         * 38-40 px (36-38 dark) to 42. 13 dp is 0-2 px wide on the rested 'l' and 2-4 on l-o, 12 dp 1-2 narrow
         * on the rested 'l' and even on l-o. Every cross-section GlideTrailInkTest follows, light and dark,
         * within 3 px (13 dp misses l-o by 4).
         */
        const val HEAD_WIDTH_DP = 12f
        /** Opacity of the colour at the fingertip: its core records (178,196,251) over the light keys, Gboard's (179,196,250). */
        const val HEAD_ALPHA = 0.97f

        /**
         * The same over dark keys: Gboard's core records (166-168,186-188,238-240) on r08's dark
         * rec_glide, where the enter key's colour alone records (175,195,252); 0.94 of it over the recorded
         * keys (46,48,52) and background (26,28,32) gives (167,186,240) and (166,185,239). r08's 1 (fully
         * opaque) recorded the colour alone, hiding the labels under it.
         */
        const val HEAD_ALPHA_DARK = 0.94f

        /**
         * The warm-up's opacity ([warmUp]): above 0, so no renderer skips the draws and they analyse as the
         * ribbon's translucent ones do, and under half a level of an 8-bit layer, so they leave it empty.
         */
        const val WARM_ALPHA = 1f / 512f

        /** Pieces of ribbon the warm-up draws ([warmUp]): several, of different widths and opacities, as a ribbon's are. */
        const val WARM_PIECES = 4

        /** Their slope ([warmUp]): about 30 degrees, a glide's h-e. */
        const val WARM_SLOPE = 0.58f
    }
}
