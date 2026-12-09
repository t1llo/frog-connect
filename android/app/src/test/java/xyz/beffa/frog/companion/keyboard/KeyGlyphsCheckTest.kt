package xyz.beffa.frog.companion.keyboard

import android.graphics.Paint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import kotlin.math.hypot

/** The second symbols page's ✓ ([KeyGlyphs.CheckMark]): Gboard's flat-ended stroke, fitted to r14c symbols2. */
class KeyGlyphsCheckTest {
    private val p = KeyGlyphs.CheckMark.POINTS

    @Test
    fun endsAreCutFlatAndTheCornerIsSharp() {
        // The ✓'s mask is stroked with its own paint's flat ends and sharp corner.
        assertEquals(Paint.Cap.BUTT, KeyGlyphs.CheckMark.CAP)
        assertEquals(Paint.Join.MITER, KeyGlyphs.CheckMark.JOIN)
    }

    @Test
    fun theNextGlyphStartsRoundAndStroked() {
        // KeyGlyphs.draw sets Start's values on the shared glyph paint before every glyph's branch, so the
        // ✓ branch's fill (it only tints its mask with that paint) never reaches the glyph after it:
        // that one still starts with round caps and joins, stroked. The ✓'s own butt caps live on its
        // mask paint, never on the shared one.
        assertEquals(Paint.Cap.ROUND, KeyGlyphs.Start.CAP)
        assertEquals(Paint.Join.ROUND, KeyGlyphs.Start.JOIN)
        assertEquals(Paint.Style.STROKE, KeyGlyphs.Start.STYLE)
        assertNotEquals(KeyGlyphs.Start.CAP, KeyGlyphs.CheckMark.CAP)
        assertNotEquals(KeyGlyphs.Start.JOIN, KeyGlyphs.CheckMark.JOIN)
    }

    @Test
    fun pathIsTheR14cFit() {
        assertArrayEquals(floatArrayOf(-29.08f, 1.66f, -10.93f, 21.02f, 30.54f, -23.77f), p, 0f)
        assertEquals(4.5f, KeyGlyphs.CheckMark.STROKE, 0f)
        // The short stroke runs down right into the corner, the long one up right out of it.
        assert(p[2] > p[0] && p[3] > p[1])
        assert(p[4] > p[2] && p[5] < p[3])
    }

    @Test
    fun heavierGrowsTheOutlineEvenlyEndsIncluded() {
        val out = FloatArray(6)
        KeyGlyphs.CheckMark.points(0f, out)
        assertArrayEquals(p, out, 0f)
        for (heavier in listOf(0.2f, 0.5f)) {
            KeyGlyphs.CheckMark.points(heavier, out)
            // The corner stays; each end moves out along its stroke by half the extra width.
            assertEquals(p[2], out[2], 0f)
            assertEquals(p[3], out[3], 0f)
            val first = hypot(p[2] - p[0], p[3] - p[1])
            val second = hypot(p[4] - p[2], p[5] - p[3])
            assertEquals(first + heavier / 2f, hypot(out[2] - out[0], out[3] - out[1]), 1e-4f)
            assertEquals(second + heavier / 2f, hypot(out[4] - out[2], out[5] - out[3]), 1e-4f)
            // Along the strokes: the ends move in the strokes' own directions.
            assertEquals((p[3] - p[1]) / (p[2] - p[0]), (out[3] - out[1]) / (out[2] - out[0]), 1e-4f)
            assertEquals((p[5] - p[3]) / (p[4] - p[2]), (out[5] - out[3]) / (out[4] - out[2]), 1e-4f)
        }
    }

    @Test
    fun darkIsHeavier() {
        // 4.7 px wide on light, 5 on dark, as Gboard's ✓ text (4.72 and 5.04 fitted without its ends grown).
        assertEquals(0.2f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.CHECK, dark = false), 0f)
        assertEquals(0.5f, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.CHECK, dark = true), 0f)
    }

    @Test
    fun inkStaysInsideTheMask() {
        // The mask reaches EXTENT reference px from the origin: the grown ends and the miter tip fit inside.
        val out = FloatArray(6)
        val heavier = 1f
        KeyGlyphs.CheckMark.points(heavier, out)
        val half = (KeyGlyphs.CheckMark.STROKE + heavier) / 2f
        for (i in 0 until 3) {
            assert(kotlin.math.abs(out[2 * i]) + half < KeyGlyphs.CheckMark.EXTENT)
            assert(kotlin.math.abs(out[2 * i + 1]) + half < KeyGlyphs.CheckMark.EXTENT)
        }
        // Miter tip: half the width over the sine of half the corner's angle, below the corner.
        val ax = out[0] - out[2]
        val ay = out[1] - out[3]
        val bx = out[4] - out[2]
        val by = out[5] - out[3]
        val cos = (ax * bx + ay * by) / (hypot(ax, ay) * hypot(bx, by))
        val sinHalf = kotlin.math.sqrt((1f - cos) / 2f)
        assert(out[3] + half / sinHalf < KeyGlyphs.CheckMark.EXTENT)
    }
}
