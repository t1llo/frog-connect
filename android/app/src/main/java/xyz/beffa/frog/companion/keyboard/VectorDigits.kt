package xyz.beffa.frog.companion.keyboard

import kotlin.math.cos
import kotlin.math.sin

/**
 * Frog's own 2, 6, 7 and 9 for the symbols page, the pads and the letter keys' corner hints, built from primitives: Gboard's digits
 * curve their stems where the key font's (Google Sans Flex, at every weight, width, optical size,
 * roundness and alternate) run straight, and its 2 has a rounder hook over a straighter diagonal.
 * 6 and 9 are an elliptical ring and a quadratic stem leaving it; 7 is a bar and a quadratic stem; 2
 * is an elliptical arc, a quadratic diagonal and a bar. Each is one stroke width, butt ended.
 *
 * Each shape's parameters were fitted by coordinate descent to the coverage of Gboard's glyph on the
 * r04 captures (symbols, rest_number; light, then a heavier outline for dark), the way ✓ and ";"
 * were: a fit of a handful of primitives to the ink, not a tracing of any outline. Coordinates are
 * reference pixels from the key's centre (3 = 1 dp at 360 dp, y down) at the symbols page's 50 px
 * caps; the pads' are drawn [PAD_SCALE] larger, at their 65 px caps. Figures are the judges' IoU of
 * the ink, light / dark, against the key font's before.
 */
object VectorDigits {
    /** A digit's stem: a quadratic from its start (on the ring, bar or arc) via a control point to its end. */
    sealed class Digit(
        val stroke: Float,
        val controlX: Float,
        val controlY: Float,
        val endX: Float,
        val endY: Float,
    )

    /** An elliptical ring centred ([cx], [cy]) with radii [rx], [ry]; the stem leaves it at [angle] degrees (clockwise, y down). */
    class Ring(
        val cx: Float, val cy: Float, val rx: Float, val ry: Float, stroke: Float, val angle: Float,
        controlX: Float, controlY: Float, endX: Float, endY: Float,
    ) : Digit(stroke, controlX, controlY, endX, endY) {
        fun stemStartX(): Float = cx + rx * cos(Math.toRadians(angle.toDouble())).toFloat()
        fun stemStartY(): Float = cy + ry * sin(Math.toRadians(angle.toDouble())).toFloat()
    }

    /** A horizontal bar [left]..[right] centred at [barY]; the stem leaves it at [stemX]. */
    class Bar(
        val left: Float, val right: Float, val barY: Float, val stemX: Float, stroke: Float,
        controlX: Float, controlY: Float, endX: Float, endY: Float,
    ) : Digit(stroke, controlX, controlY, endX, endY)

    /**
     * An arc of the ellipse centred ([cx], [cy]) from [startAngle] to [endAngle] (degrees, clockwise,
     * y down), the stem from its end to the foot, and a bar from the foot right to [barRight].
     */
    class Hook(
        val cx: Float, val cy: Float, val rx: Float, val ry: Float, val startAngle: Float, val endAngle: Float,
        controlX: Float, controlY: Float, endX: Float, endY: Float, val barRight: Float, stroke: Float,
    ) : Digit(stroke, controlX, controlY, endX, endY) {
        /** The bar starts half a stroke left of the foot, under the diagonal's outer edge. */
        val barLeft: Float get() = endX - stroke / 2f
    }

    /** Symbols page: 0.93 / 0.93 (the key font's 0.78 / 0.78). */
    val SYMBOLS_2 = Hook(-0.12f, -10.69f, 12f, 12.88f, 186.38f, 392.44f, 6.97f, 4.72f, -12.75f, 21.62f, 14.88f, 5.46f)

    /** Symbols page: 0.93 / 0.93 (was 0.67 / 0.68). */
    val SYMBOLS_6 = Ring(0.09f, 9.97f, 13.38f, 12.88f, 5.35f, 189.5f, -14.09f, -11.11f, 4.86f, -23.22f)

    /** Symbols page: 0.90 / 0.95 (was 0.62 / 0.68). */
    val SYMBOLS_7 = Bar(-14.5f, 14.88f, -22.25f, 12.97f, 5.47f, -4.5f, 0.22f, -3.52f, 24.41f)

    /** Symbols page: 0.94 / 0.93 (was 0.67 / 0.67). */
    val SYMBOLS_9 = Ring(-0.12f, -10.34f, 13.38f, 12.88f, 5.35f, 18f, 14.25f, 10.31f, -4.75f, 22.75f)

    /** The pads' digits are drawn this much larger (65 px caps over 50); their shapes are fitted there. */
    const val PAD_SCALE = 1.3f

    /** Number pad: 0.93 / 0.91; phone pad 0.91 / 0.89 (was 0.79 / 0.77; 0.79 / 0.77). */
    val PAD_2 = Hook(-0.9f, -10.31f, 12.12f, 12.88f, 184.97f, 390.22f, 6.83f, 4.53f, -13.5f, 22.12f, 14.19f, 5.46f)

    /**
     * The pads' 2 is drawn this much narrower and shorter about its ink's bottom-right corner (the
     * bar's right end, its foot; [shrinkAnchorX], [shrinkAnchorY]): fitted, it drew 40 x 67 px where
     * Gboard's is 39 x 66, a pixel further left and higher (r09 rest_number, both themes: x 385-424,
     * y 1702-1768 against 386-424, 1703-1768; the phone pad's 2 px left, a pixel high).
     */
    const val PAD_2_SHRINK_X = 39f / 40f
    const val PAD_2_SHRINK_Y = 66f / 67f

    /** Number pad: 0.94 / 0.93; phone pad 0.90 / 0.90 (was 0.68 / 0.69; 0.66 / 0.67). */
    val PAD_6 = Ring(0.09f, 10.44f, 13.36f, 12.88f, 5.47f, 188.5f, -14.28f, -11.11f, 4.8f, -22.81f)

    /** Number pad: 0.96 / 0.94; phone pad 0.93 / 0.92 (was 0.65 / 0.65; 0.66 / 0.66). */
    val PAD_7 = Bar(-15.06f, 14.51f, -21.73f, 12.71f, 5.47f, -5.34f, 0.65f, -3.88f, 25.06f)

    /** Number pad: 0.95 / 0.95; phone pad 0.90 / 0.90 (was 0.66 / 0.68; 0.66 / 0.68). */
    val PAD_9 = Ring(-0.24f, -10f, 13.3f, 12.93f, 5.35f, 0.25f, 15.41f, 9.94f, -4.73f, 23.38f)

    /*
     * The letter keys' corner hints, fitted the same way to Gboard 15.1's hint ink on the r08
     * rest_text captures (light, then [KeyLabels.hintDigitWeight] more for dark), at the hints' 22.5 px
     * caps. Coordinates are reference px from the hint's anchor: 6.5 px in from the key face's right
     * edge, on the hint's baseline ([hintAnchorX], [hintAnchorY]). Figures are the IoU of the ink,
     * light / dark, against the key font's medium hint drawn on the device.
     */
    /** Hint 2: 0.94 / 0.94 (the key font's 0.82 / 0.83). */
    val HINT_2 = Hook(-7.4f, -14.88f, 5.24f, 5.93f, 194.58f, 396.59f, -5.11f, -7.91f, -12.69f, -1.17f, -0.3f, 3.35f)

    /** Hint 6: 0.96 / 0.97 (was 0.68 / 0.69). */
    val HINT_6 = Ring(-7.52f, -6.26f, 5.76f, 5.6f, 3.29f, 167.92f, -15.04f, -14.27f, -5.25f, -20.9f)

    /** Hint 7: 0.95 / 0.95 (was 0.69 / 0.70). */
    val HINT_7 = Bar(-14.15f, -0.55f, -20.27f, -1.69f, 3.31f, -10.13f, -9.74f, -8.52f, 0.22f)

    /** Hint 9: 0.96 / 0.96 (was 0.70 / 0.71). */
    val HINT_9 = Ring(-7.65f, -15.09f, 5.77f, 5.59f, 3.26f, -3.15f, -0.58f, -6.48f, -10.25f, -0.29f)

    /** The hint anchor's distance in from the face's right edge and down from its top, reference px (on the 22.5 px cap baseline). */
    const val HINT_ANCHOR_RIGHT = 6.5f
    const val HINT_ANCHOR_DOWN = 11f + KeyLabels.HINT_CAP

    /** x of a hint's anchor on a face whose right edge is at [faceRight], [unit] view px per reference px. */
    fun hintAnchorX(faceRight: Float, unit: Float): Float = faceRight - HINT_ANCHOR_RIGHT * unit

    /** y of a hint's anchor (its baseline) on a face whose top is at [faceTop]. */
    fun hintAnchorY(faceTop: Float, unit: Float): Float = faceTop + HINT_ANCHOR_DOWN * unit

    /**
     * The vector drawn for the corner hint [hint], or null to draw it as text: 2, 6, 7 and 9 in place
     * of the bundled key font's ([fittedFace]), whose stems run straight where Gboard's curve.
     */
    fun hintGlyphFor(hint: String, fittedFace: Boolean): KeyGlyphs.Glyph? {
        if (!fittedFace) return null
        return when (hint) {
            "2" -> KeyGlyphs.Glyph.HINT_DIGIT_2
            "6" -> KeyGlyphs.Glyph.HINT_DIGIT_6
            "7" -> KeyGlyphs.Glyph.HINT_DIGIT_7
            "9" -> KeyGlyphs.Glyph.HINT_DIGIT_9
            else -> null
        }
    }

    /** Cap height (reference px) each set was fitted at: the label's actual cap over this scales it. */
    const val SYMBOLS_CAP = 50f
    const val PAD_CAP = 65f

    /**
     * The vector standing in for [label], or null to draw it as text: only 2, 6, 7 and 9, only on the
     * symbols page and the pads where they were fitted, and only in place of the bundled key font
     * ([fittedFace]; Gboard's own Google Sans Text draws them right).
     */
    fun glyphFor(label: String, page: String, pad: Boolean, fittedFace: Boolean): KeyGlyphs.Glyph? {
        if (!fittedFace || (!pad && page != "symbols")) return null
        return when (label) {
            "2" -> if (pad) KeyGlyphs.Glyph.PAD_DIGIT_2 else KeyGlyphs.Glyph.DIGIT_2
            "6" -> if (pad) KeyGlyphs.Glyph.PAD_DIGIT_6 else KeyGlyphs.Glyph.DIGIT_6
            "7" -> if (pad) KeyGlyphs.Glyph.PAD_DIGIT_7 else KeyGlyphs.Glyph.DIGIT_7
            "9" -> if (pad) KeyGlyphs.Glyph.PAD_DIGIT_9 else KeyGlyphs.Glyph.DIGIT_9
            else -> null
        }
    }

    /** [glyph]'s shape, or null for a glyph that is not a vector digit. */
    fun shapeOf(glyph: KeyGlyphs.Glyph): Digit? = when (glyph) {
        KeyGlyphs.Glyph.DIGIT_2 -> SYMBOLS_2
        KeyGlyphs.Glyph.DIGIT_6 -> SYMBOLS_6
        KeyGlyphs.Glyph.DIGIT_7 -> SYMBOLS_7
        KeyGlyphs.Glyph.DIGIT_9 -> SYMBOLS_9
        KeyGlyphs.Glyph.PAD_DIGIT_2 -> PAD_2
        KeyGlyphs.Glyph.PAD_DIGIT_6 -> PAD_6
        KeyGlyphs.Glyph.PAD_DIGIT_7 -> PAD_7
        KeyGlyphs.Glyph.PAD_DIGIT_9 -> PAD_9
        KeyGlyphs.Glyph.HINT_DIGIT_2 -> HINT_2
        KeyGlyphs.Glyph.HINT_DIGIT_6 -> HINT_6
        KeyGlyphs.Glyph.HINT_DIGIT_7 -> HINT_7
        KeyGlyphs.Glyph.HINT_DIGIT_9 -> HINT_9
        else -> null
    }

    /** How much larger than its fitted coordinates [glyph] is drawn ([PAD_SCALE] for the pads'). */
    fun scaleOf(glyph: KeyGlyphs.Glyph): Float = when (glyph) {
        KeyGlyphs.Glyph.PAD_DIGIT_2, KeyGlyphs.Glyph.PAD_DIGIT_6, KeyGlyphs.Glyph.PAD_DIGIT_7, KeyGlyphs.Glyph.PAD_DIGIT_9 -> PAD_SCALE
        else -> 1f
    }

    /** How much narrower than its fit [glyph] is drawn about ([shrinkAnchorX], [shrinkAnchorY]); 1 for all but the pads' 2. */
    fun shrinkX(glyph: KeyGlyphs.Glyph): Float = if (glyph == KeyGlyphs.Glyph.PAD_DIGIT_2) PAD_2_SHRINK_X else 1f

    /** How much shorter than its fit [glyph] is drawn; 1 for all but the pads' 2. */
    fun shrinkY(glyph: KeyGlyphs.Glyph): Float = if (glyph == KeyGlyphs.Glyph.PAD_DIGIT_2) PAD_2_SHRINK_Y else 1f

    /** The point [glyph] shrinks towards, in reference px from its origin at its cap size: the pads' 2's bar end and foot. */
    fun shrinkAnchorX(glyph: KeyGlyphs.Glyph): Float = if (glyph == KeyGlyphs.Glyph.PAD_DIGIT_2) PAD_2.barRight * PAD_SCALE else 0f

    fun shrinkAnchorY(glyph: KeyGlyphs.Glyph): Float =
        if (glyph == KeyGlyphs.Glyph.PAD_DIGIT_2) (PAD_2.endY + PAD_2.stroke / 2f) * PAD_SCALE else 0f

    /** The stroke width [glyph] is drawn with, in reference px (the pads' scaled). */
    fun stroke(glyph: KeyGlyphs.Glyph): Float = (shapeOf(glyph)?.stroke ?: 0f) * scaleOf(glyph)
}

/** Where [FittedGlyphs] draw: an android.graphics.Path in [KeyGlyphs], an ink-extent sampler in tests. */
interface GlyphSink {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun quadTo(cx: Float, cy: Float, x: Float, y: Float)

    /** As Path.arcTo: the ellipse inside [left]..[bottom], from [start] degrees through [sweep] (clockwise, y down). */
    fun arcTo(left: Float, top: Float, right: Float, bottom: Float, start: Float, sweep: Float, forceMoveTo: Boolean)
    fun close()
}

/**
 * Function-key glyphs and labels Gboard draws as icons, as Frog's own primitives: Shift in its three
 * states, the symbols pages' "1 2 / 3 4" key and "=\<" label, and the €. Each was fitted by coordinate
 * descent to Gboard 15.1's coverage on the r06 captures (rest_text, shift, capslock, symbols,
 * symbols2; light and dark), a handful of lines, arcs and corners fitted to the ink, not a tracing of
 * any outline. Coordinates are reference pixels from the key's centre (3 = 1 dp at 360 dp, y down);
 * the stroke widths are in the same units. Pure geometry, drawn by [KeyGlyphs].
 */
object FittedGlyphs {
    /**
     * A closed polygon through [points] (x, y pairs) whose corners are rounded: each corner is cut
     * [radii] units back along both of its edges and joined by a quadratic through the corner.
     */
    fun roundedPolygon(sink: GlyphSink, points: FloatArray, radii: FloatArray) {
        val n = points.size / 2
        for (i in 0 until n) {
            val cx = points[2 * i]
            val cy = points[2 * i + 1]
            val p = (i + n - 1) % n
            val q = (i + 1) % n
            val r = radii[i]
            val a = towards(cx, cy, points[2 * p], points[2 * p + 1], r)
            val b = towards(cx, cy, points[2 * q], points[2 * q + 1], r)
            if (i == 0) sink.moveTo(a[0], a[1]) else sink.lineTo(a[0], a[1])
            sink.quadTo(cx, cy, b[0], b[1])
        }
        sink.close()
    }

    private fun towards(x: Float, y: Float, tx: Float, ty: Float, d: Float): FloatArray {
        val len = kotlin.math.hypot(tx - x, ty - y)
        return floatArrayOf(x + (tx - x) / len * d, y + (ty - y) / len * d)
    }

    /**
     * Shift: an outline whose wing tips and foot are rounded and whose inner corners and point stay
     * sharp, [SHIFT_STROKE] wide with round joins. Gboard's is 68 x 65 px of ink.
     */
    val SHIFT_POINTS = floatArrayOf(0f, -28.9f, 33.65f, 4.3f, 16.05f, 4.3f, 16.05f, 28.35f, -16.05f, 28.35f, -16.05f, 4.3f, -33.65f, 4.3f)
    val SHIFT_RADII = floatArrayOf(0.11f, 7.41f, 0f, 3.51f, 3.51f, 0f, 7.41f)
    const val SHIFT_STROKE = 6.2f

    /** Shift on: the arrow filled and outlined [SHIFT_ON_STROKE] wide with round joins. Gboard's: 64 x 60 px. */
    val SHIFT_ON_POINTS = floatArrayOf(0f, -27.43f, 29.96f, 2.62f, 14.84f, 2.62f, 14.84f, 27.3f, -14.84f, 27.3f, -14.84f, 2.62f, -29.96f, 2.62f)
    val SHIFT_ON_RADII = floatArrayOf(0.76f, 0.26f, 0f, 2.21f, 2.21f, 0f, 0.26f)
    const val SHIFT_ON_STROKE = 4.08f

    /** Caps lock: a filled arrow outlined [CAPS_STROKE] wide (Gboard's: 64 x 57 px) over a bar. */
    val CAPS_POINTS = floatArrayOf(0f, -31.75f, 30.2f, -1.85f, 14.9f, -1.85f, 14.9f, 21f, -14.9f, 21f, -14.9f, -1.85f, -30.2f, -1.85f)
    val CAPS_RADII = floatArrayOf(1.16f, 0.26f, 0.51f, 2.51f, 2.51f, 0.51f, 0.26f)
    const val CAPS_STROKE = 4f

    /** The caps-lock bar (left, top, right, bottom) with [CAPS_BAR_RADIUS] corners: Gboard's is 35 x 8 px, its ink 0.87x Frog's old one. */
    val CAPS_BAR = floatArrayOf(-16.75f, 31.5f, 17.15f, 38.5f)
    const val CAPS_BAR_RADIUS = 2.9f

    /** One stroked part of an icon: its shape, its width and whether it is filled as well (butt ends, mitred corners). */
    class Part(val stroke: Float, val filled: Boolean = false, val draw: (GlyphSink) -> Unit)

    /**
     * The "1 2 / 3 4" key: four stroked digits with Gboard's heavier verticals and lighter bars. Gboard's
     * digits are 14 x 30, 21 x 30, 20 x 29 and 22 x 29 px of ink.
     */
    val NUMBER_KEY: List<Part> = listOf(
        // 1: a flag up to the top of a stem.
        Part(5.35f) { s ->
            s.moveTo(-23.3f, -27.25f); s.lineTo(-13f, -30.25f); s.lineTo(-13f, -5.25f)
        },
        // 2: an elliptical hook and a curved diagonal down to the foot...
        Part(5f) { s ->
            s.arcTo(15.9f - 7f, -24.25f - 7.5f, 15.9f + 7f, -24.25f + 7.5f, 184.7f, 390.35f - 184.7f, true)
            s.quadTo(13.15f, -12f, 8.85f, -7.65f)
        },
        // ...and a lighter bar from under the diagonal's outer edge.
        Part(4f) { s ->
            s.moveTo(8.85f - 5f / 2f, -7.15f); s.lineTo(26.15f, -7.15f)
        },
        // 3: a small upper bowl and a larger lower one meeting at a short middle bar, straight terminals.
        Part(4.7f) { s ->
            val a = Math.toRadians(201.25)
            s.moveTo(-23.4f, 10.3f)
            s.lineTo((-15f + 6.75f * cos(a)).toFloat(), (13.45f + 5.6f * sin(a)).toFloat())
            s.arcTo(-15f - 6.75f, 13.45f - 5.6f, -15f + 6.75f, 13.45f + 5.6f, 201.25f, 450f - 201.25f, false)
            s.lineTo(-18.65f, 13.45f + 5.6f)
            s.moveTo(-18.65f, 25.65f - 6.15f)
            s.lineTo(-15.15f, 25.65f - 6.15f)
            s.arcTo(-15.15f - 7.2f, 25.65f - 6.15f, -15.15f + 7.2f, 25.65f + 6.15f, 270f, 524.5f - 270f, false)
            s.lineTo(-22f, 25.6f)
        },
        // 4: a bar and a diagonal up to the stem's top...
        Part(4.5f) { s ->
            s.moveTo(25.65f, 25.4f); s.lineTo(6.85f, 25.4f); s.lineTo(18.15f, 7.65f)
        },
        // ...and the stem, a little heavier.
        Part(4.7f) { s ->
            s.moveTo(19.1f, 7.65f); s.lineTo(19.1f, 35f)
        },
    )

    /**
     * "=\<", whose "=" and "<" Gboard sets higher against the "\" than the key font does: two bars
     * (25 x 18 px of ink), a slanted bar with level ends (22 x 38) and a chevron with a flat point and
     * upright ends (23 x 25), filled.
     */
    val MORE_SYMBOLS_LABEL: List<Part> = listOf(
        Part(5.3f) { s ->
            s.moveTo(-35.7f, -4.5f); s.lineTo(-11.75f, -4.5f)
            s.moveTo(-35.7f, 6.5f); s.lineTo(-11.75f, 6.5f)
        },
        Part(0f, filled = true) { s ->
            s.moveTo(-7.3f, -17.65f); s.lineTo(-1f, -17.65f); s.lineTo(13.55f, 19.15f); s.lineTo(7.25f, 19.15f)
            s.close()
            val my = 1.6f
            s.moveTo(36.75f, my - 12.35f)
            s.lineTo(14.6f, my - 2.75f)
            s.lineTo(14.6f, my + 2.75f)
            s.lineTo(36.75f, my + 12.35f)
            s.lineTo(36.75f, my + 12.35f - 6.95f)
            s.lineTo(21.85f, my)
            s.lineTo(36.75f, my - 12.35f + 6.95f)
            s.close()
        },
    )

    /** €: an open elliptical arc and two lighter bars reaching past its left side, 44 x 53 px of ink. */
    val EURO: List<Part> = listOf(
        Part(5.65f) { s ->
            s.arcTo(6.25f - 19.2f, -0.1f - 23.4f, 6.25f + 19.2f, -0.1f + 23.4f, -46.65f, -316.45f + 46.65f, true)
        },
        Part(4.65f) { s ->
            s.moveTo(-21.4f, -6.5f); s.lineTo(8f, -6.5f)
            s.moveTo(-21.4f, 6f); s.lineTo(8f, 6f)
        },
    )
}
