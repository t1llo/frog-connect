package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VectorDigitsTest {
    /** Only 2, 6, 7 and 9, only on the symbols page and the pads, only for the bundled key font. */
    @Test
    fun vectorDigitsOnlyWhereTheyWereFitted() {
        assertEquals(KeyGlyphs.Glyph.DIGIT_6, VectorDigits.glyphFor("6", "symbols", pad = false, fittedFace = true))
        assertEquals(KeyGlyphs.Glyph.DIGIT_2, VectorDigits.glyphFor("2", "symbols", pad = false, fittedFace = true))
        assertEquals(KeyGlyphs.Glyph.PAD_DIGIT_7, VectorDigits.glyphFor("7", "numbers", pad = true, fittedFace = true))
        assertEquals(KeyGlyphs.Glyph.PAD_DIGIT_9, VectorDigits.glyphFor("9", "numbers", pad = true, fittedFace = true))
        for (d in listOf("0", "1", "3", "4", "5", "8")) assertNull(d, VectorDigits.glyphFor(d, "symbols", pad = false, fittedFace = true))
        // The letters page's number row and the second symbols page keep the font.
        assertNull(VectorDigits.glyphFor("6", "letters", pad = false, fittedFace = true))
        assertNull(VectorDigits.glyphFor("6", "more", pad = false, fittedFace = true))
        // Gboard's own face draws its own digits.
        for (d in listOf("2", "6", "7", "9")) {
            assertNull(VectorDigits.glyphFor(d, "symbols", pad = false, fittedFace = false))
            assertNull(VectorDigits.glyphFor(d, "numbers", pad = true, fittedFace = false))
        }
    }

    /**
     * The password field's number row draws the symbols page's 2, 6, 7 and 9 docked, in the bundled face;
     * its other digits, Gboard's own face and the one-handed and floating rows keep the font.
     */
    @Test
    fun numberRowDrawsTheSymbolsPagesVectors() {
        val vectors = mapOf(
            "2" to KeyGlyphs.Glyph.DIGIT_2, "6" to KeyGlyphs.Glyph.DIGIT_6, "7" to KeyGlyphs.Glyph.DIGIT_7, "9" to KeyGlyphs.Glyph.DIGIT_9,
        )
        for (d in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")) {
            assertEquals(d, vectors[d], VectorDigits.numberRowGlyphFor(d, fittedFace = true, area = KeyArea.DOCKED))
            assertEquals(d, VectorDigits.glyphFor(d, "symbols", pad = false, fittedFace = true), VectorDigits.numberRowGlyphFor(d, true, KeyArea.DOCKED))
            assertNull(d, VectorDigits.numberRowGlyphFor(d, fittedFace = false, area = KeyArea.DOCKED))
            assertNull(d, VectorDigits.numberRowGlyphFor(d, fittedFace = true, area = KeyArea.ONE_HANDED))
            assertNull(d, VectorDigits.numberRowGlyphFor(d, fittedFace = true, area = KeyArea.FLOATING))
        }
        // At the symbols page's 50 px caps, the number row's vectors are drawn at the fitted size.
        assertEquals(1f, VectorDigits.unitFor(50f, pad = false), 1e-6f)
        assertEquals(1f, VectorDigits.unitFor(65f, pad = true), 1e-6f)
        assertEquals(0.5f, VectorDigits.unitFor(25f, pad = false), 1e-6f)
        // Centred a reference pixel below the cap-centred line, as the symbols keys' vectors sit against
        // their text digits' baseline (which is [KeyLabels.CAP_DY] above it there).
        assertEquals(1f, KeyLabels.numberRowVectorDy(50f), 1e-6f)
        assertEquals(-KeyLabels.CAP_DY * 0.7f, KeyLabels.numberRowVectorDy(35f), 1e-6f)
    }

    @Test
    fun everyVectorDigitHasAShapeAndAStroke() {
        for (g in KeyGlyphs.Glyph.entries) {
            val shape = VectorDigits.shapeOf(g)
            val isHint = g.name.startsWith("HINT_DIGIT_")
            val isDigit = g.name.startsWith("DIGIT_") || g.name.startsWith("PAD_DIGIT_")
            assertEquals(g.name, isDigit || isHint, shape != null)
            if (isHint) {
                // The corner hints' strokes, at their 22.5 px caps, and a heavier dark outline of their own.
                assertTrue(g.name, VectorDigits.stroke(g) > 3f && VectorDigits.stroke(g) < 3.5f)
                assertTrue(g.name, KeyLabels.hintDigitWeight(g, dark = true) in 0.15f..0.3f)
                assertEquals(g.name, 0f, KeyLabels.hintDigitWeight(g, dark = false), 0f)
            }
            if (isDigit) {
                assertTrue(g.name, VectorDigits.stroke(g) > 5f && VectorDigits.stroke(g) < 7.5f)
                assertTrue(g.name, KeyLabels.textGlyphWeight(g, dark = true) > 0f)
                assertEquals(g.name, 0f, KeyLabels.textGlyphWeight(g, dark = false), 0f)
            }
        }
        assertEquals(VectorDigits.PAD_6.stroke * VectorDigits.PAD_SCALE, VectorDigits.stroke(KeyGlyphs.Glyph.PAD_DIGIT_6), 1e-5f)
        assertNotNull(VectorDigits.shapeOf(KeyGlyphs.Glyph.PAD_DIGIT_2))
    }


    /**
     * The shapes' widths are Gboard's ink widths on the r04 captures within a pixel and a half (its
     * boxes take in a pixel of anti-aliasing): the rings of 6 and 9 (33 px on the symbols page, 43 on
     * the pads), the bars of 7 (30 / 39) and 2 (30 / 39), all centred on the key within 2 px.
     */
    @Test
    fun widthsAreGboards() {
        fun ringWidth(r: VectorDigits.Ring, s: Float) = (2f * r.rx + r.stroke) * s
        assertEquals(33f, ringWidth(VectorDigits.SYMBOLS_6, 1f), 1.5f)
        assertEquals(33f, ringWidth(VectorDigits.SYMBOLS_9, 1f), 1.5f)
        assertEquals(43f, ringWidth(VectorDigits.PAD_6, VectorDigits.PAD_SCALE), 1.5f)
        assertEquals(43f, ringWidth(VectorDigits.PAD_9, VectorDigits.PAD_SCALE), 1.5f)
        assertEquals(30f, VectorDigits.SYMBOLS_7.right - VectorDigits.SYMBOLS_7.left, 1.5f)
        assertEquals(39f, (VectorDigits.PAD_7.right - VectorDigits.PAD_7.left) * VectorDigits.PAD_SCALE, 1.5f)
        assertEquals(30f, VectorDigits.SYMBOLS_2.barRight - VectorDigits.SYMBOLS_2.barLeft, 1.5f)
        assertEquals(39f, (VectorDigits.PAD_2.barRight - VectorDigits.PAD_2.barLeft) * VectorDigits.PAD_SCALE, 1.5f)
        for (r in listOf(VectorDigits.SYMBOLS_6, VectorDigits.SYMBOLS_9, VectorDigits.PAD_6, VectorDigits.PAD_9)) {
            assertTrue(abs(r.cx) < 2f)
        }
        for (b in listOf(VectorDigits.SYMBOLS_7, VectorDigits.PAD_7)) assertTrue(abs((b.left + b.right) / 2f) < 2f)
    }

    /** The 6's stem leaves its ring on the left and rises, the 9's leaves on the right and falls: one design turned. */
    @Test
    fun sixAndNineAreOneDesignTurned() {
        for ((six, nine) in listOf(VectorDigits.SYMBOLS_6 to VectorDigits.SYMBOLS_9, VectorDigits.PAD_6 to VectorDigits.PAD_9)) {
            assertTrue(six.stemStartX() < six.cx && six.endY < six.cy - six.ry)
            assertTrue(nine.stemStartX() > nine.cx && nine.endY > nine.cy + nine.ry)
            assertEquals(six.rx, nine.rx, 0.2f)
            assertEquals(six.ry, nine.ry, 0.2f)
            assertEquals(-six.endX, nine.endX, 0.5f)
        }
    }

    /** 2, 6, 7 and 9 hints as vectors for the bundled face only; every other hint stays text. */
    @Test
    fun hintDigitsAreVectorsForTheBundledFace() {
        assertEquals(KeyGlyphs.Glyph.HINT_DIGIT_2, VectorDigits.hintGlyphFor("2", fittedFace = true))
        assertEquals(KeyGlyphs.Glyph.HINT_DIGIT_6, VectorDigits.hintGlyphFor("6", fittedFace = true))
        assertEquals(KeyGlyphs.Glyph.HINT_DIGIT_7, VectorDigits.hintGlyphFor("7", fittedFace = true))
        assertEquals(KeyGlyphs.Glyph.HINT_DIGIT_9, VectorDigits.hintGlyphFor("9", fittedFace = true))
        for (d in listOf("0", "1", "3", "4", "5", "8", "é")) assertNull(d, VectorDigits.hintGlyphFor(d, fittedFace = true))
        for (d in listOf("2", "6", "7", "9")) assertNull(VectorDigits.hintGlyphFor(d, fittedFace = false))
        assertEquals(VectorDigits.HINT_6, VectorDigits.shapeOf(KeyGlyphs.Glyph.HINT_DIGIT_6))
        assertEquals(1f, VectorDigits.scaleOf(KeyGlyphs.Glyph.HINT_DIGIT_9), 0f)
        // The anchor is where the text hint's right edge and baseline sit: 6.5 px in, 33.5 px down.
        assertEquals(1060.5f, VectorDigits.hintAnchorX(1067f, 1f), 0f)
        assertEquals(1704.5f, VectorDigits.hintAnchorY(1671f, 1f), 0f)
        assertEquals(1060.5f * 2f, VectorDigits.hintAnchorX(1067f * 2f, 2f), 0f)
    }

    /** One point list per subpath of [d] as KeyGlyphs strokes it (rings and arcs at 64 steps). */
    private fun sampleDigit(d: VectorDigits.Digit): List<List<FloatArray>> {
        val s = Sampler()
        when (d) {
            is VectorDigits.Ring -> {
                s.arcTo(d.cx - d.rx, d.cy - d.ry, d.cx + d.rx, d.cy + d.ry, 0f, 360f, true)
                s.moveTo(d.stemStartX(), d.stemStartY())
            }
            is VectorDigits.Bar -> {
                s.moveTo(d.left, d.barY)
                s.lineTo(d.right, d.barY)
                s.moveTo(d.stemX, d.barY)
            }
            is VectorDigits.Hook -> s.arcTo(d.cx - d.rx, d.cy - d.ry, d.cx + d.rx, d.cy + d.ry, d.startAngle, d.endAngle - d.startAngle, true)
        }
        s.quadTo(d.controlX, d.controlY, d.endX, d.endY)
        if (d is VectorDigits.Hook) {
            s.moveTo(d.barLeft, d.endY)
            s.lineTo(d.barRight, d.endY)
        }
        return s.subpaths
    }

    /**
     * The hints' ink boxes are Gboard's (r08 rest_text, from the hint anchor: its "2" spans 190..203 x
     * 1682..1704 px on a face whose right edge is 211, its "6" 617..632 x 1682..1705 on 639), within
     * the anti-aliased fringe; drawn on the device harness each is within a pixel of Gboard's box and
     * 3% of its ink in both themes, with an IoU of 0.91 / 0.91 (2), 0.94 / 0.94 (6), 0.93 / 0.94 (7)
     * and 0.93 / 0.94 (9) against the key font's 0.82 / 0.83, 0.68 / 0.69, 0.69 / 0.70 and 0.70 / 0.71.
     */
    @Test
    fun hintDigitsKeepGboardsBoxes() {
        val gboard = mapOf(
            VectorDigits.HINT_2 to floatArrayOf(-14.5f, -22.5f, -0.5f, 0.5f),
            VectorDigits.HINT_6 to floatArrayOf(-15.5f, -22.5f, 0.5f, 1.5f),
            VectorDigits.HINT_7 to floatArrayOf(-14.5f, -22.5f, -0.5f, 0.5f),
            VectorDigits.HINT_9 to floatArrayOf(-15.5f, -22.5f, 0.5f, 0.5f),
        )
        for ((shape, box) in gboard) assertBox("hint", box, buttBox(sampleDigit(shape), shape.stroke), 1f)
        // Gboard's stems curve where the key font's run straight: each control point is off the chord.
        for (d in listOf<VectorDigits.Digit>(VectorDigits.HINT_2, VectorDigits.HINT_6, VectorDigits.HINT_7, VectorDigits.HINT_9)) {
            val stem = sampleDigit(d).let { if (d is VectorDigits.Hook) it.first() else it.last() }
            val (sx, sy) = if (d is VectorDigits.Hook) stem[64].let { it[0] to it[1] } else stem.first().let { it[0] to it[1] }
            val ex = d.endX - sx
            val ey = d.endY - sy
            val off = abs((d.controlX - sx) * ey - (d.controlY - sy) * ex) / kotlin.math.hypot(ex, ey)
            assertTrue("$d: $off", off > 0.75f)
        }
        // 6 and 9 share their ring, as Gboard's do.
        assertEquals(VectorDigits.HINT_6.rx, VectorDigits.HINT_9.rx, 0.05f)
        assertEquals(VectorDigits.HINT_6.ry, VectorDigits.HINT_9.ry, 0.05f)
    }

    /** Samples a [FittedGlyphs] shape into one point list per subpath (quadratics and arcs at 64 steps). */
    private class Sampler : GlyphSink {
        val subpaths = mutableListOf<MutableList<FloatArray>>()
        private var x = 0f
        private var y = 0f
        override fun moveTo(x: Float, y: Float) {
            subpaths.add(mutableListOf(floatArrayOf(x, y)))
            this.x = x
            this.y = y
        }
        override fun lineTo(x: Float, y: Float) = add(x, y)
        override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) {
            val x0 = this.x
            val y0 = this.y
            for (i in 1..64) {
                val t = i / 64f
                val u = 1f - t
                add(u * u * x0 + 2 * u * t * cx + t * t * x, u * u * y0 + 2 * u * t * cy + t * t * y)
            }
        }
        override fun arcTo(left: Float, top: Float, right: Float, bottom: Float, start: Float, sweep: Float, forceMoveTo: Boolean) {
            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            for (i in 0..64) {
                val a = Math.toRadians((start + sweep * i / 64f).toDouble())
                val px = (cx + (right - left) / 2f * kotlin.math.cos(a)).toFloat()
                val py = (cy + (bottom - top) / 2f * kotlin.math.sin(a)).toFloat()
                if (i == 0 && (forceMoveTo || subpaths.isEmpty())) moveTo(px, py) else add(px, py)
            }
        }
        override fun close() {}
        private fun add(x: Float, y: Float) {
            if (subpaths.isEmpty()) subpaths.add(mutableListOf())
            subpaths.last().add(floatArrayOf(x, y))
            this.x = x
            this.y = y
        }
    }

    /** The ink box (left, top, right, bottom) of [points] drawn [stroke] wide with round joins. */
    private fun box(points: List<FloatArray>, stroke: Float): FloatArray {
        val h = stroke / 2f
        return floatArrayOf(points.minOf { it[0] } - h, points.minOf { it[1] } - h, points.maxOf { it[0] } + h, points.maxOf { it[1] } + h)
    }

    /**
     * The ink box of [subpaths] drawn [stroke] wide with butt ends and mitred corners (Android's miter
     * limit, 4): each segment's sides widen it, and a corner's miter point where it is within the limit.
     */
    private fun buttBox(subpaths: List<List<FloatArray>>, stroke: Float): FloatArray {
        val h = stroke / 2f
        val edge = mutableListOf<FloatArray>()
        for (pts in subpaths) {
            val normals = mutableListOf<FloatArray>()
            for (i in 1 until pts.size) {
                val ax = pts[i - 1][0]
                val ay = pts[i - 1][1]
                val bx = pts[i][0]
                val by = pts[i][1]
                val len = kotlin.math.hypot(bx - ax, by - ay)
                if (len == 0f) continue
                val n = floatArrayOf(-(by - ay) / len, (bx - ax) / len)
                for ((x, y) in listOf(ax to ay, bx to by)) {
                    edge.add(floatArrayOf(x + n[0] * h, y + n[1] * h))
                    edge.add(floatArrayOf(x - n[0] * h, y - n[1] * h))
                }
                normals.add(floatArrayOf(n[0], n[1], bx, by))
            }
            for (i in 1 until normals.size) {
                val a = normals[i - 1]
                val b = normals[i]
                val dot = a[0] * b[0] + a[1] * b[1]
                // Miter length over stroke width is 1 / cos(half the turn); beyond 4 Android bevels.
                if (1f + dot < 2f / 16f) continue
                val k = h / (1f + dot)
                edge.add(floatArrayOf(a[2] + (a[0] + b[0]) * k, a[3] + (a[1] + b[1]) * k))
                edge.add(floatArrayOf(a[2] - (a[0] + b[0]) * k, a[3] - (a[1] + b[1]) * k))
            }
        }
        return box(edge, 0f)
    }

    private fun sample(part: FittedGlyphs.Part): List<List<FloatArray>> = Sampler().also { part.draw(it) }.subpaths

    /**
     * Gboard's ink box (left, top, right, bottom; whole pixels from the key centre, as the r06
     * captures' thresholded ink spans them) against the drawn shape's, within the anti-aliased fringe.
     */
    private fun assertBox(name: String, gboard: FloatArray, drawn: FloatArray, tolerance: Float = 1.25f) {
        for (i in 0..3) assertEquals("$name[$i]", gboard[i], drawn[i], tolerance)
    }

    @Test
    fun shiftArrowsKeepGboardsBoxes() {
        val outline = Sampler().also { FittedGlyphs.roundedPolygon(it, FittedGlyphs.SHIFT_POINTS, FittedGlyphs.SHIFT_RADII) }.subpaths.flatten()
        assertBox("shift", floatArrayOf(-34f, -33f, 34f, 32f), box(outline, FittedGlyphs.SHIFT_STROKE))
        val on = Sampler().also { FittedGlyphs.roundedPolygon(it, FittedGlyphs.SHIFT_ON_POINTS, FittedGlyphs.SHIFT_ON_RADII) }.subpaths.flatten()
        assertBox("shift on", floatArrayOf(-32f, -30f, 32f, 30f), box(on, FittedGlyphs.SHIFT_ON_STROKE))
        val caps = Sampler().also { FittedGlyphs.roundedPolygon(it, FittedGlyphs.CAPS_POINTS, FittedGlyphs.CAPS_RADII) }.subpaths.flatten()
        assertBox("caps", floatArrayOf(-32f, -34f, 32f, 23f), box(caps, FittedGlyphs.CAPS_STROKE))
        assertBox("caps bar", floatArrayOf(-17f, 31f, 18f, 39f), FittedGlyphs.CAPS_BAR, 1f)
        // Each arrow is symmetric, its inner corners sharp and its wing tips rounder than its point.
        for (r in listOf(FittedGlyphs.SHIFT_RADII, FittedGlyphs.SHIFT_ON_RADII)) {
            assertEquals(0f, r[2], 0f)
            assertEquals(r[1], r[6], 0f)
            assertTrue(r[1] > r[0] || r === FittedGlyphs.SHIFT_ON_RADII)
        }
        // The caps-lock bar is 7 px tall: Frog's 8 px bar had 1.15x Gboard's ink.
        assertEquals(7f, FittedGlyphs.CAPS_BAR[3] - FittedGlyphs.CAPS_BAR[1], 0.01f)
    }

    @Test
    fun numberKeyDigitsKeepGboardsBoxes() {
        val p = FittedGlyphs.NUMBER_KEY
        fun digit(vararg i: Int): FloatArray {
            val boxes = i.map { k -> buttBox(sample(p[k]), p[k].stroke) }
            return floatArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
        }
        assertBox("1", floatArrayOf(-24f, -34.5f, -10f, -4.5f), digit(0), 1.5f)
        assertBox("2", floatArrayOf(6f, -34.5f, 27f, -4.5f), digit(1, 2), 1.5f)
        assertBox("3", floatArrayOf(-25f, 5.5f, -5f, 34.5f), digit(3), 1.5f)
        assertBox("4", floatArrayOf(4f, 6.5f, 26f, 35.5f), digit(4, 5), 1.5f)
    }

    @Test
    fun moreSymbolsLabelAndEuroKeepGboardsBoxes() {
        val (equals, rest) = FittedGlyphs.MORE_SYMBOLS_LABEL
        assertBox("=", floatArrayOf(-37f, -8f, -11f, 10f), buttBox(sample(equals), equals.stroke), 1.5f)
        val (slash, less) = sample(rest)
        assertTrue(rest.filled)
        assertBox("\\", floatArrayOf(-8f, -18f, 14f, 20f), box(slash, 0f))
        assertBox("<", floatArrayOf(14f, -11f, 37f, 14f), box(less, 0f))
        // Gboard's "=" and "<" sit higher against the "\\" than its centre: the chevron's point is above the slash's middle.
        assertTrue(less.minOf { it[1] } + less.maxOf { it[1] } < slash.minOf { it[1] } + slash.maxOf { it[1] } + 2f)
        val (arc, bars) = FittedGlyphs.EURO
        val euro = buttBox(sample(arc), arc.stroke)
        val barBox = buttBox(sample(bars), bars.stroke)
        assertBox("€", floatArrayOf(-21.83f, -26.5f, 22.17f, 26.5f), floatArrayOf(minOf(euro[0], barBox[0]), euro[1], euro[2], euro[3]), 1.5f)
        // The bars reach past the arc on the left, and stop well short of its open side.
        assertTrue(barBox[0] < euro[0] && barBox[2] < euro[2] - 10f)
    }
}
