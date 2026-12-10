package xyz.beffa.frog.companion.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Function-key glyphs drawn as Frog's own vector paths, sized and shaped after Gboard's keys.
 *
 * Coordinates are reference pixels of Gboard at 360 dp (1080 px wide, 480 dpi: 3 units = 1 dp) with
 * (0, 0) at the glyph's optical centre, so measurements from screenshots go in unchanged. [draw]
 * scales them by `unit` (view pixels per reference pixel). Paths are built once; drawing allocates
 * nothing.
 */
object KeyGlyphs {
    enum class Glyph {
        SHIFT, SHIFT_ON, SHIFT_LOCKED, DELETE, ENTER, SEARCH, SEND, NEXT, DONE, EMOJI, GLOBE, SPACE,

        /** The comma key's small smiley above the comma, while the globe has the emoji key's place (relative to the key centre). */
        EMOJI_HINT,

        /** The bottom row's comma and period, drawn small and low as Gboard's (relative to the key centre). */
        COMMA, PERIOD,

        /** The number pad's comma: a larger slanted wedge, low on its key (relative to the key centre). */
        PAD_COMMA,

        /** The symbols page's underscore: a bar low on its key (relative to the key centre). */
        UNDERSCORE,

        /** The pads' dash: a bar a little below the key centre. */
        PAD_DASH,

        /** The second symbols page's ✓: a thin check like Gboard's, not the heavy fallback-font mark. */
        CHECK,

        /** The symbols page's ";": a round dot over a straight, slanted wedge (the key font's tail curls). */
        SEMICOLON,

        /** The second symbols page's π, which the key font lacks (the fallback face's is narrower than Gboard's). */
        PI,

        /** The second symbols page's ∆, which the key font lacks (the fallback face's is 8 px wider than Gboard's). */
        DELTA,

        /** The second symbols page's €: the key font's is a wider C with longer bars than Gboard's. */
        EURO,

        /** Icons of the comma key's shortcut panel. */
        GEAR, ONE_HANDED,

        /**
         * The symbols page's 2, 6, 7 and 9, built from rings, arcs, bars and curved stems: the key
         * font's have straight diagonal stems where Gboard's curve ([VectorDigits]).
         */
        DIGIT_2, DIGIT_6, DIGIT_7, DIGIT_9,

        /** The same digits on the number and phone pads, fitted there (Gboard's pad digits are 1.3x). */
        PAD_DIGIT_2, PAD_DIGIT_6, PAD_DIGIT_7, PAD_DIGIT_9,

        /** The letter keys' corner hints 2, 6, 7 and 9, relative to the hint's anchor ([VectorDigits.hintAnchorX]). */
        HINT_DIGIT_2, HINT_DIGIT_6, HINT_DIGIT_7, HINT_DIGIT_9,

        /** The second symbols page's "=": two bars further apart and a pixel wider than the key font's (relative to the key centre). */
        EQUALS,

        /** The symbols pages' number-pad key: "1 2" over "3 4", drawn as an icon like Gboard's (relative to the key centre). */
        NUMBER_KEY,

        /** The symbols page's "=\<" key label: two bars, a slanted bar and a chevron (relative to the key centre). */
        MORE_SYMBOLS_LABEL,
    }

    /** Gboard's outline icon weight: 2 dp. */
    private const val STROKE = 6f

    /**
     * The stroke every glyph starts from: [draw] sets these on its paint before each glyph's branch,
     * so whatever one branch leaves behind (the ✓'s fill, the action icons' flat ends) never reaches
     * the next glyph. Its own object, so a JVM test reads it without building the glyph paths.
     */
    object Start {
        val CAP = Paint.Cap.ROUND
        val JOIN = Paint.Join.ROUND
        val STYLE = Paint.Style.STROKE
    }

    /** [Glyph.EMOJI_HINT]: the emoji key's smiley at this size (Gboard's 14.6 px ring radius to its 26.96). */
    private const val EMOJI_HINT_SCALE = 14.6f / 26.96f

    /** Adds [FittedGlyphs.roundedPolygon]: a closed polygon through [points] whose corners are cut [radii] units back. */
    private fun Path.roundedPolygon(points: FloatArray, radii: FloatArray) = FittedGlyphs.roundedPolygon(PathSink(this), points, radii)

    /** Builds [FittedGlyphs]' shapes into a [Path] (once, when the glyphs are first used). */
    private class PathSink(val path: Path) : GlyphSink {
        override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
        override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
        override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) = path.quadTo(cx, cy, x, y)
        override fun arcTo(left: Float, top: Float, right: Float, bottom: Float, start: Float, sweep: Float, forceMoveTo: Boolean) =
            path.arcTo(RectF(left, top, right, bottom), start, sweep, forceMoveTo)
        override fun close() = path.close()
    }

    /** A [FittedGlyphs.Part] built once: its path, stroke width and whether it is filled. */
    private class IconPart(val path: Path, val stroke: Float, val filled: Boolean)

    private fun partsOf(parts: List<FittedGlyphs.Part>): Array<IconPart> =
        Array(parts.size) { i -> parts[i].let { IconPart(Path().also { p -> it.draw(PathSink(p)) }, it.stroke, it.filled) } }

    /** A slanted, slightly tapering stroke: Gboard's comma, 14 px tall, its top 15.4 px below the key centre. */
    private val comma = Path().apply {
        moveTo(-1.05f, 15.4f)
        lineTo(4.35f, 15.4f)
        lineTo(-0.85f, 28.8f)
        lineTo(-5.15f, 28.8f)
        close()
    }

    /** Gboard's number-pad comma: a wedge 22 px tall, 8.8 px wide at its top and 6.4 px at its foot. */
    private val padComma = Path().apply {
        moveTo(-0.66f, 21f)
        lineTo(8.13f, 21f)
        lineTo(-0.96f, 43.12f)
        lineTo(-7.39f, 43.12f)
        close()
    }

    /** Gboard's underscore: 32.75 x 4.7 px of ink, its centre 37 px below and 1.1 px left of the key centre. */
    private val underscore = RectF(-17.5f, 34.65f, 15.25f, 39.35f)

    /** Gboard's pad dash: 39 x 6.25 px of ink, its top 5 px below the key centre, 0.75 px left of it. */
    private val padDash = RectF(-20.25f, 5f, 18.75f, 11.25f)

    /** Gboard's "=" (r10 symbols2): two 30.6 x 4.7 px bars of ink, 14.6 px apart centre to centre. */
    private val equalsTop = RectF(-14.7f, -3.7f, 15.9f, 1f)
    private val equalsBottom = RectF(-14.7f, 10.85f, 15.9f, 15.55f)

    /**
     * The second symbols page's ✓ as pure numbers ([Glyph.CHECK]). Gboard draws it as a font glyph:
     * one stroke, both ends cut flat, a sharp corner, edges smoothly antialiased. Light and dark it
     * is one outline, the dark one grown all round, ends included, as Gboard's light-on-dark text is
     * heavier ([KeyLabels.textGlyphWeight], [points]). Fitted with Skia's own rasteriser to r14c
     * symbols2, both themes (render probe: greyscale SAD against Gboard's key 4565 -> 1757 light,
     * 3923 -> 1198 dark, no pixel off by more than 40; ink box exact, ink +0.2% and +0.5%).
     */
    object CheckMark {
        /** Start, corner and end (x, y pairs), reference px from the key centre, at no extra weight. */
        val POINTS = floatArrayOf(-29.08f, 1.66f, -10.93f, 21.02f, 30.54f, -23.77f)

        /** Stroke width at no extra weight, reference px. */
        const val STROKE = 4.5f

        /** Gboard's ends are cut flat and its corner is sharp. */
        val CAP = Paint.Cap.BUTT
        val JOIN = Paint.Join.MITER

        /** Every point of the ink lies within this many reference px of the origin (the miter tip reaches 25 down). */
        const val EXTENT = 34f

        /**
         * Writes into [out] the polyline of a ✓ drawn [heavier] reference px wider ([STROKE] + [heavier]):
         * its ends move out by half that along their strokes, as the sides do, so the whole outline grows
         * evenly; the corner stays.
         */
        fun points(heavier: Float, out: FloatArray) {
            val p = POINTS
            val grow = heavier / 2f
            val ax = p[2] - p[0]
            val ay = p[3] - p[1]
            val a = grow / sqrt(ax * ax + ay * ay)
            val bx = p[4] - p[2]
            val by = p[5] - p[3]
            val b = grow / sqrt(bx * bx + by * by)
            out[0] = p[0] - ax * a
            out[1] = p[1] - ay * a
            out[2] = p[2]
            out[3] = p[3]
            out[4] = p[4] + bx * b
            out[5] = p[5] + by * b
        }
    }

    /**
     * The ✓'s coverage, rasterised in software like a font glyph's (a stroked path on the GPU can be
     * multisampled: 4 coverage levels on its edges, where Gboard's glyph is smooth), for one size,
     * weight and sub-pixel origin ([checkMaskFor]); drawn tinted on whole pixels. Rebuilt only when
     * one of those changes (the page, theme or keyboard size), never per frame.
     */
    private var checkMask: Bitmap? = null
    private var checkMaskUnit = 0f
    private var checkMaskHeavier = 0f
    private var checkMaskFx = 0f
    private var checkMaskFy = 0f
    private val check = Path()
    private val checkPoints = FloatArray(6)
    private val checkMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = CheckMark.CAP
        strokeJoin = CheckMark.JOIN
    }

    /** [checkMask] for a ✓ [heavier] reference px heavier at [unit], its origin [fx], [fy] into its pixel. */
    private fun checkMaskFor(unit: Float, heavier: Float, fx: Float, fy: Float): Bitmap {
        val cached = checkMask
        if (cached != null && unit == checkMaskUnit && heavier == checkMaskHeavier && fx == checkMaskFx && fy == checkMaskFy) return cached
        // The ink's reach from its origin pixel, plus a pixel of antialiasing.
        val reach = ceil(CheckMark.EXTENT * unit).toInt() + 1
        val mask = Bitmap.createBitmap(2 * reach + 1, 2 * reach + 1, Bitmap.Config.ALPHA_8)
        CheckMark.points(heavier, checkPoints)
        check.rewind()
        check.moveTo(checkPoints[0], checkPoints[1])
        check.lineTo(checkPoints[2], checkPoints[3])
        check.lineTo(checkPoints[4], checkPoints[5])
        checkMaskPaint.strokeWidth = CheckMark.STROKE + heavier
        val c = Canvas(mask)
        c.translate(reach + fx, reach + fy)
        c.scale(unit, unit)
        c.drawPath(check, checkMaskPaint)
        checkMask = mask
        checkMaskUnit = unit
        checkMaskHeavier = heavier
        checkMaskFx = fx
        checkMaskFy = fy
        return mask
    }

    /**
     * Gboard's ";" on the symbols page: a 8.7 px dot over a straight wedge, 6.6 px wide at its top
     * and 4.75 px at its foot, slanting down to the left (from the key centre). Fitted to the r04
     * captures' coverage: 0.95 IoU, 1.01 ink in light.
     */
    private val semicolon = Path().apply {
        addCircle(2.75f, -8.4f, 4.35f, Path.Direction.CW)
        moveTo(-0.45f, 15.6f)
        lineTo(6.2f, 15.6f)
        lineTo(-1f, 32.4f)
        lineTo(-5.75f, 32.4f)
        close()
    }

    /** A [VectorDigits] shape at [s] times its coordinates, as one path for one stroke. */
    private fun digitPath(d: VectorDigits.Digit, s: Float) = Path().apply {
        when (d) {
            is VectorDigits.Ring -> {
                addOval(RectF((d.cx - d.rx) * s, (d.cy - d.ry) * s, (d.cx + d.rx) * s, (d.cy + d.ry) * s), Path.Direction.CW)
                moveTo(d.stemStartX() * s, d.stemStartY() * s)
            }
            is VectorDigits.Bar -> {
                moveTo(d.left * s, d.barY * s)
                lineTo(d.right * s, d.barY * s)
                moveTo(d.stemX * s, d.barY * s)
            }
            is VectorDigits.Hook -> {
                val oval = RectF((d.cx - d.rx) * s, (d.cy - d.ry) * s, (d.cx + d.rx) * s, (d.cy + d.ry) * s)
                arcTo(oval, d.startAngle, d.endAngle - d.startAngle, true)
            }
        }
        quadTo(d.controlX * s, d.controlY * s, d.endX * s, d.endY * s)
        if (d is VectorDigits.Hook) {
            moveTo(d.barLeft * s, d.endY * s)
            lineTo(d.barRight * s, d.endY * s)
        }
    }

    /**
     * A [VectorDigits] digit at [cap] px caps ([pad]: the pads' set) centred on ([cx], [cy]), outlined
     * like the text it stands in for on [dark] keys ([KeyLabels.textGlyphWeight]): the symbols page,
     * the pads and the password field's number row ([Strip]) draw them alike.
     */
    fun drawDigit(canvas: Canvas, glyph: Glyph, cx: Float, cy: Float, cap: Float, pad: Boolean, dark: Boolean, color: Int, paint: Paint) =
        draw(canvas, glyph, cx, cy, VectorDigits.unitFor(cap, pad), color, paint, KeyLabels.textGlyphWeight(glyph, dark))

    /** [Glyph.DIGIT_2] .. [Glyph.PAD_DIGIT_9]'s paths, by glyph ordinal (built once). */
    private val digitPaths: Array<Path?> = Array(Glyph.entries.size) { i ->
        val g = Glyph.entries[i]
        VectorDigits.shapeOf(g)?.let { digitPath(it, VectorDigits.scaleOf(g)) }
    }

    /** [Glyph.NUMBER_KEY] and [Glyph.MORE_SYMBOLS_LABEL]: Gboard's icons fitted as [FittedGlyphs]. */
    private val numberKey = partsOf(FittedGlyphs.NUMBER_KEY)
    private val moreSymbolsLabel = partsOf(FittedGlyphs.MORE_SYMBOLS_LABEL)

    /** A bar over a straight left leg and a right leg whose foot flares right: Gboard's π is 44 x 38 px of ink. */
    private val pi = Path().apply {
        addRect(-21.1f, -16.7f, 22.3f, -11.5f, Path.Direction.CW)
        addRect(-13.6f, -11.6f, -8.1f, 19.5f, Path.Direction.CW)
        moveTo(7.85f, -11.6f)
        lineTo(13.35f, -11.6f)
        lineTo(13.35f, 11.6f)
        quadTo(13.65f, 14.6f, 20.25f, 14.6f)
        lineTo(20.25f, 19.5f)
        lineTo(13.15f, 19.5f)
        quadTo(7.85f, 18.5f, 7.85f, 12.6f)
        close()
    }

    /** [Glyph.EURO]: Gboard's €, fitted as [FittedGlyphs.EURO] (box exact, ink within 0.3% in both themes on r06 symbols2). */
    private val euro = partsOf(FittedGlyphs.EURO)

    /**
     * A triangle outline with a flat, slightly rounded top and rounded feet (filled, even-odd): Gboard's
     * ∆ is 39 x 50 px of ink with 5.7 px sides and a 5.3 px base.
     */
    private val delta = Path().apply {
        roundedPolygon(floatArrayOf(-3.25f, -25.05f, 3.25f, -25.05f, 20.3f, 24.3f, -20.3f, 24.3f), floatArrayOf(1f, 1f, 2f, 2f))
        moveTo(0f, -17f)
        lineTo(12.44f, 19f)
        lineTo(-12.44f, 19f)
        close()
        fillType = Path.FillType.EVEN_ODD
    }

    /** An eight-tooth cog with a round hole (filled, even-odd). */
    private val gear = Path().apply {
        val teeth = 8
        val outer = 26f
        val inner = 19.5f
        for (k in 0 until teeth) {
            val a = Math.toRadians(k * 360.0 / teeth)
            val points = doubleArrayOf(-14.0, -8.0, 8.0, 14.0)
            for (j in points.indices) {
                val r = if (j == 0 || j == 3) inner else outer
                val t = a + Math.toRadians(points[j])
                val x = (r * kotlin.math.sin(t)).toFloat()
                val y = (-r * kotlin.math.cos(t)).toFloat()
                if (k == 0 && j == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        close()
        addCircle(0f, 0f, 8f, Path.Direction.CCW)
        fillType = Path.FillType.EVEN_ODD
    }

    /** A phone outline with its keyboard pushed to the right edge. */
    private val phone = RectF(-22f, -28f, 22f, 28f)
    private val sideKeyboard = RectF(-4f, 4f, 16f, 20f)

    /**
     * Gboard's Shift, Shift on and Caps lock ([FittedGlyphs.SHIFT_POINTS] and the rest): rounded outer
     * corners with sharp inner ones, fitted to Gboard 15.1's coverage (r06 rest_text, shift and
     * capslock, both themes: box exact, ink within 1.1%).
     */
    private val shiftOutline = Path().apply { roundedPolygon(FittedGlyphs.SHIFT_POINTS, FittedGlyphs.SHIFT_RADII) }
    private val shiftFilled = Path().apply { roundedPolygon(FittedGlyphs.SHIFT_ON_POINTS, FittedGlyphs.SHIFT_ON_RADII) }
    private val capsArrow = Path().apply { roundedPolygon(FittedGlyphs.CAPS_POINTS, FittedGlyphs.CAPS_RADII) }
    private val capsBar = FittedGlyphs.CAPS_BAR.let { RectF(it[0], it[1], it[2], it[3]) }

    /**
     * Gboard's backspace outline: a chevron point with round joins (it reaches further left than the
     * body does to the right) and rounded right corners, 76 x 60 px of ink with a 6.27 unit stroke,
     * centred 3.25 px below the key centre. The cross ([deleteCross]) has its own, slightly lighter
     * stroke and round ends.
     */
    private val delete = Path().apply {
        roundedPolygon(
            floatArrayOf(-36.11f, 3.25f, -18.88f, -23.37f, 33.1f, -23.37f, 33.1f, 29.87f, -18.88f, 29.87f),
            floatArrayOf(0.8f, 3.5f, 3.6f, 3.6f, 3.5f),
        )
    }
    private const val DELETE_STROKE = 6.27f
    private const val DELETE_CROSS_STROKE = 6f
    private val deleteCross = Path().apply {
        moveTo(3.36f - 10.1f, 3.25f - 10.1f); lineTo(3.36f + 10.1f, 3.25f + 10.1f)
        moveTo(3.36f + 10.1f, 3.25f - 10.1f); lineTo(3.36f - 10.1f, 3.25f + 10.1f)
    }

    /**
     * Gboard's return arrow: a 2 dp stroke with square ends and sharp corners, 57 x 36 px of ink, its
     * bar 2.5 px below the key centre.
     */
    private val enter = Path().apply {
        moveTo(23.5f, -12.5f)
        lineTo(23.5f, 2.5f)
        lineTo(-26.25f, 2.5f)
        moveTo(-10.75f, -13f); lineTo(-26.25f, 2.5f); lineTo(-10.75f, 18f)
    }

    /** Gboard's search: a ring and a square-ended handle, 52 x 52 px of ink with a 6.05 unit stroke. */
    private val search = Path().apply {
        addCircle(-8f, -8f, 16.4f, Path.Direction.CW)
        moveTo(3.6f, 3.6f); lineTo(22.4f, 22.4f)
    }
    private const val SEARCH_STROKE = 6.05f

    private val send = Path().apply {
        moveTo(-25f, -22.5f); lineTo(27.5f, 0f); lineTo(-25f, 22.5f); lineTo(-25f, 5f); lineTo(10f, 0f); lineTo(-25f, -5f)
        close()
    }

    /**
     * Next / Go / Previous: no Gboard capture yet, so it is the measured return arrow ([enter]) on a
     * straight shaft: the same 15.5 px head legs, square ends and stroke, the shaft 1 px shorter than
     * Enter's bar (about 53 x 35 px of ink, as Enter's 57 x 36 less its upright). Fit it to Gboard's own once a Next field is captured.
     */
    private val next = Path().apply {
        moveTo(-26f, 0f); lineTo(22.5f, 0f)
        moveTo(7f, -15.5f); lineTo(22.5f, 0f); lineTo(7f, 15.5f)
    }

    /** Gboard's done check: square ends, a sharp corner, 53 x 40 px of ink. */
    private val done = Path().apply {
        moveTo(-24.4f, 1.4f); lineTo(-9.5f, 16.3f); lineTo(24.2f, -17.6f)
    }

    /** The smile: the lower half of an ellipse, 28 px wide and 10.3 px deep. */
    private val emojiMouth = Path().apply {
        moveTo(-13.93f, 6.05f)
        lineTo(13.93f, 6.05f)
        arcTo(RectF(-13.93f, 6.05f - 10.31f, 13.93f, 6.05f + 10.31f), 0f, 180f, false)
        close()
    }

    /**
     * The globe, fitted to Gboard's on the r05 lang captures (both themes: box exact, ink within 0.4%,
     * 0.99 IoU): a 60 px ring with a 2 dp (6 unit) stroke, two parallels 9 px off the equator, and
     * pointed meridians: circular arcs 10.5 px out at the equator that would meet 29 px from the
     * centre, cut where they reach the ring's middle so no end pokes out of it. Square ends; centred
     * half a pixel above the key centre, as Gboard's is.
     */
    private val globe = Path().apply {
        val r = 27f
        val cy = -0.5f
        addCircle(0f, cy, r, Path.Direction.CW)
        val half = kotlin.math.sqrt(r * r - 9f * 9f)
        moveTo(-half, cy - 9f); lineTo(half, cy - 9f)
        moveTo(-half, cy + 9f); lineTo(half, cy + 9f)
        // A meridian is an arc of radius rho around a centre d to the other side of the globe's centre.
        val bulge = 10.5f
        val tip = 29f
        val rho = (tip * tip + bulge * bulge) / (2f * bulge)
        val d = rho - bulge
        // It ends where it crosses the ring's middle circle, at +-a degrees around its own centre.
        val x = (r * r - rho * rho + d * d) / (2f * d)
        val a = Math.toDegrees(kotlin.math.atan2(kotlin.math.sqrt(r * r - x * x), x - d).toDouble()).toFloat()
        arcTo(RectF(d - rho, cy - rho, d + rho, cy + rho), a, 360f - 2f * a, true)
        arcTo(RectF(-d - rho, cy - rho, -d + rho, cy + rho), a - 180f, 360f - 2f * a, true)
    }

    /**
     * The pads' space bar glyph, filled: Gboard's is 67 x 18 px of ink with 6.65 px uprights (its icon
     * is stretched wider than tall) on a 6 px bar, the corners barely rounded.
     */
    private val space = Path().apply {
        addRoundRect(RectF(-33.4f, -7.5f, -26.75f, 10f), 1.5f, 1.5f, Path.Direction.CW)
        addRoundRect(RectF(26.45f, -7.5f, 33.1f, 10f), 1.5f, 1.5f, Path.Direction.CW)
        addRoundRect(RectF(-33.4f, 3.96f, 33.1f, 10f), 1.5f, 1.5f, Path.Direction.CW)
    }

    /**
     * Draws [glyph] centred on ([cx], [cy]); [unit] is view pixels per reference pixel. [heavier]
     * (reference pixels) outlines the shapes that stand in for font glyphs (the commas, check, pi,
     * delta, underscore, pad dash) that much wider, see [KeyLabels.textGlyphWeight].
     */
    fun draw(canvas: Canvas, glyph: Glyph, cx: Float, cy: Float, unit: Float, color: Int, paint: Paint, heavier: Float = 0f) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(unit, unit)
        paint.color = color
        paint.strokeCap = Start.CAP
        paint.strokeJoin = Start.JOIN
        paint.style = Start.STYLE
        paint.strokeWidth = STROKE
        when (glyph) {
            Glyph.SHIFT -> {
                paint.strokeWidth = FittedGlyphs.SHIFT_STROKE
                canvas.drawPath(shiftOutline, paint)
            }
            Glyph.SHIFT_ON -> {
                paint.style = Paint.Style.FILL_AND_STROKE
                paint.strokeWidth = FittedGlyphs.SHIFT_ON_STROKE
                canvas.drawPath(shiftFilled, paint)
            }
            Glyph.SHIFT_LOCKED -> {
                paint.style = Paint.Style.FILL_AND_STROKE
                paint.strokeWidth = FittedGlyphs.CAPS_STROKE
                canvas.drawPath(capsArrow, paint)
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(capsBar, FittedGlyphs.CAPS_BAR_RADIUS, FittedGlyphs.CAPS_BAR_RADIUS, paint)
            }
            Glyph.DELETE -> {
                paint.strokeWidth = DELETE_STROKE
                canvas.drawPath(delete, paint)
                paint.strokeWidth = DELETE_CROSS_STROKE
                canvas.drawPath(deleteCross, paint)
            }
            Glyph.ENTER, Glyph.NEXT, Glyph.DONE -> {
                // Gboard's action icons: square ends and sharp corners.
                paint.strokeCap = Paint.Cap.BUTT
                paint.strokeJoin = Paint.Join.MITER
                canvas.drawPath(if (glyph == Glyph.ENTER) enter else if (glyph == Glyph.NEXT) next else done, paint)
            }
            Glyph.SEARCH -> {
                paint.strokeWidth = SEARCH_STROKE
                paint.strokeCap = Paint.Cap.BUTT
                canvas.drawPath(search, paint)
            }
            Glyph.SEND -> {
                paint.strokeWidth = 5f
                canvas.drawPath(send, paint)
            }
            Glyph.EMOJI -> {
                // Gboard's: 60 x 60 px of ink, a 6 unit ring, 9 px eyes.
                paint.strokeWidth = 5.98f
                canvas.drawCircle(0f, 0f, 26.96f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(-10.51f, -7.53f, 4.5f, paint)
                canvas.drawCircle(10.51f, -7.53f, 4.5f, paint)
                canvas.drawPath(emojiMouth, paint)
            }
            Glyph.GLOBE -> {
                paint.strokeWidth = STROKE
                paint.strokeCap = Paint.Cap.BUTT
                canvas.drawPath(globe, paint)
            }
            Glyph.EMOJI_HINT -> {
                // The emoji key's smiley at 0.54x (a 33 px ring with Gboard's 3.25 px stroke), its centre
                // 25 px above the comma key's centre and half a pixel left: Gboard's hint, box exact and
                // ink within 1% on the r05 lang captures, both themes.
                canvas.translate(-0.5f, -25f)
                canvas.scale(EMOJI_HINT_SCALE, EMOJI_HINT_SCALE)
                paint.strokeWidth = 5.98f
                canvas.drawCircle(0f, 0f, 26.96f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(-10.51f, -7.53f, 4.5f, paint)
                canvas.drawCircle(10.51f, -7.53f, 4.5f, paint)
                canvas.drawPath(emojiMouth, paint)
            }
            Glyph.SPACE -> {
                paint.style = Paint.Style.FILL
                canvas.drawPath(space, paint)
            }
            Glyph.COMMA -> {
                drawFilled(canvas, comma, paint, heavier)
            }
            Glyph.PAD_COMMA -> {
                drawFilled(canvas, padComma, paint, heavier)
            }
            Glyph.UNDERSCORE, Glyph.PAD_DASH -> {
                // Text glyphs on Gboard: outlined a little wider on dark, as the others ([heavier]).
                val bar = if (glyph == Glyph.UNDERSCORE) underscore else padDash
                paint.style = Paint.Style.FILL
                canvas.drawRect(bar, paint)
                if (heavier > 0f) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = heavier
                    paint.strokeJoin = Paint.Join.MITER
                    canvas.drawRect(bar, paint)
                }
            }
            Glyph.EQUALS -> {
                // Text ink on Gboard: outlined a little wider on dark, as the underscore ([heavier]).
                paint.style = Paint.Style.FILL
                canvas.drawRect(equalsTop, paint)
                canvas.drawRect(equalsBottom, paint)
                if (heavier > 0f) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = heavier
                    paint.strokeJoin = Paint.Join.MITER
                    canvas.drawRect(equalsTop, paint)
                    canvas.drawRect(equalsBottom, paint)
                }
            }
            Glyph.PERIOD -> {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(-0.15f, 19.2f, 3.6f + heavier / 2f, paint)
            }
            Glyph.CHECK -> {
                // Butt ends from its own mask, on whole pixels of the unscaled canvas; [paint] only tints
                // it, so its caps stay as the next glyph expects.
                canvas.restore()
                canvas.save()
                val ox = floor(cx)
                val oy = floor(cy)
                val mask = checkMaskFor(unit, heavier, cx - ox, cy - oy)
                val reach = (mask.width - 1) / 2
                paint.style = Paint.Style.FILL
                canvas.drawBitmap(mask, ox - reach, oy - reach, paint)
            }
            Glyph.SEMICOLON -> {
                drawFilled(canvas, semicolon, paint, heavier)
            }
            Glyph.PI -> {
                drawFilled(canvas, pi, paint, heavier)
            }
            Glyph.DELTA -> {
                drawFilled(canvas, delta, paint, heavier)
            }
            Glyph.EURO -> drawParts(canvas, euro, paint, heavier)
            Glyph.DIGIT_2, Glyph.DIGIT_6, Glyph.DIGIT_7, Glyph.DIGIT_9,
            Glyph.PAD_DIGIT_2, Glyph.PAD_DIGIT_6, Glyph.PAD_DIGIT_7, Glyph.PAD_DIGIT_9,
            Glyph.HINT_DIGIT_2, Glyph.HINT_DIGIT_6, Glyph.HINT_DIGIT_7, Glyph.HINT_DIGIT_9 -> {
                // One stroked path (ring, arc or bar plus stem), so a faded key blends its ink once.
                paint.strokeCap = Paint.Cap.BUTT
                paint.strokeWidth = VectorDigits.stroke(glyph) + heavier
                digitPaths[glyph.ordinal]?.let { canvas.drawPath(it, paint) }
            }
            Glyph.NUMBER_KEY -> drawParts(canvas, numberKey, paint, heavier)
            Glyph.MORE_SYMBOLS_LABEL -> drawParts(canvas, moreSymbolsLabel, paint, heavier)
            Glyph.GEAR -> {
                paint.style = Paint.Style.FILL_AND_STROKE
                paint.strokeWidth = 2f
                canvas.drawPath(gear, paint)
            }
            Glyph.ONE_HANDED -> {
                paint.strokeWidth = 5f
                canvas.drawRoundRect(phone, 7f, 7f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(sideKeyboard, 3f, 3f, paint)
            }
        }
        canvas.restore()
        paint.style = Paint.Style.FILL
    }

    /**
     * Draws an icon's [parts]: stroked ones [heavier] wider with butt ends and mitred corners, filled
     * ones outlined [heavier] wide ([drawFilled]).
     */
    private fun drawParts(canvas: Canvas, parts: Array<IconPart>, paint: Paint, heavier: Float) {
        for (part in parts) {
            if (part.filled) {
                drawFilled(canvas, part.path, paint, heavier)
            } else {
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.BUTT
                paint.strokeJoin = Paint.Join.MITER
                paint.strokeWidth = part.stroke + heavier
                canvas.drawPath(part.path, paint)
            }
        }
    }

    /**
     * Fills [path], then outlines it [heavier] reference pixels wide when it is drawn heavier (a
     * separate stroke: FILL_AND_STROKE fills an even-odd path's hole).
     */
    private fun drawFilled(canvas: Canvas, path: Path, paint: Paint, heavier: Float) {
        paint.style = Paint.Style.FILL
        canvas.drawPath(path, paint)
        if (heavier > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = heavier
            canvas.drawPath(path, paint)
        }
    }
}
