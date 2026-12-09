package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.hypot

/**
 * The text-editing arrows ([TextEditArrows]) against Gboard's on panel_textedit r09 at 1080 px: each
 * arrow is stroked as Android strokes it (butt ends, a mitred right-angle apex), rasterised with 8 x 8
 * samples per pixel in its cell as the capture places the cells, and its ink box and ink (coverage)
 * compared with Gboard's, both themes alike.
 */
class TextEditArrowsTest {

    /** Cell centre at 1080 px (pixel-edge coordinates), Gboard's ink box (inclusive) and its ink, light and dark. */
    private class Want(val action: TextEditAction, val cx: Float, val cy: Float, val box: IntArray, val ink: FloatArray)

    private val gboard = listOf(
        // Cells: Up 285-528 x 1659-1790, Down 285-528 x 1969-2100, Left 18-261 and Right 552-795 x 1659-2100.
        Want(TextEditAction.UP, 406.5f, 1724.5f, intArrayOf(383, 1711, 426, 1737), floatArrayOf(421.1f, 420.5f)),
        Want(TextEditAction.DOWN, 406.5f, 2034.5f, intArrayOf(383, 2021, 426, 2047), floatArrayOf(421.1f, 420.7f)),
        Want(TextEditAction.LEFT, 139.5f, 1879.5f, intArrayOf(124, 1857, 151, 1901), floatArrayOf(421.1f, 420.7f)),
        Want(TextEditAction.RIGHT, 673.5f, 1879.5f, intArrayOf(660, 1857, 687, 1901), floatArrayOf(421.2f, 420.8f)),
    )

    @Test
    fun arrowsInkGboardsBoxesAndWeight() {
        for (w in gboard) {
            val p = TextEditArrows.points(w.action)
            val outline = strokeOutline(p, TextEditArrows.STROKE / 2f).also {
                for (i in it.indices step 2) { it[i] += w.cx; it[i + 1] += w.cy }
            }
            val x0 = w.box[0] - 20
            val y0 = w.box[1] - 20
            val x1 = w.box[2] + 20
            val y1 = w.box[3] + 20
            var ink = 0.0
            var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = Int.MIN_VALUE; var b = Int.MIN_VALUE
            for (y in y0..y1) for (x in x0..x1) {
                val c = coverage(outline, x, y)
                ink += c
                // Gboard's box counts pixels a quarter covered or more.
                if (c > 0.25) { l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x); b = maxOf(b, y) }
            }
            assertEquals("${w.action} box", w.box.toList(), listOf(l, t, r, b))
            for (want in w.ink) assertEquals("${w.action} ink", 1.0, ink / want, 0.03)
        }
    }

    @Test
    fun upAndDownMirrorEachOther() {
        val up = TextEditArrows.points(TextEditAction.UP)
        val down = TextEditArrows.points(TextEditAction.DOWN)
        // Down's points are Up's mirrored across the centre line, its arm ends in the other order.
        for (k in 0 until 3) {
            assertEquals(up[2 * (2 - k)], down[2 * k], 1e-4f)
            assertEquals(-up[2 * (2 - k) + 1], down[2 * k + 1], 1e-4f)
        }
    }

    /** A stroked two-segment polyline [p] (half-width [h]): butt ends and a mitred join, as a hexagon. */
    private fun strokeOutline(p: FloatArray, h: Float): FloatArray {
        val (n1x, n1y) = normal(p[0], p[1], p[2], p[3])
        val (n2x, n2y) = normal(p[2], p[3], p[4], p[5])
        val outer = meet(p[0] + n1x * h, p[1] + n1y * h, p[2] - p[0], p[3] - p[1], p[2] + n2x * h, p[3] + n2y * h, p[4] - p[2], p[5] - p[3])
        val inner = meet(p[0] - n1x * h, p[1] - n1y * h, p[2] - p[0], p[3] - p[1], p[2] - n2x * h, p[3] - n2y * h, p[4] - p[2], p[5] - p[3])
        return floatArrayOf(
            p[0] + n1x * h, p[1] + n1y * h, outer.first, outer.second, p[4] + n2x * h, p[5] + n2y * h,
            p[4] - n2x * h, p[5] - n2y * h, inner.first, inner.second, p[0] - n1x * h, p[1] - n1y * h,
        )
    }

    private fun normal(ax: Float, ay: Float, bx: Float, by: Float): Pair<Float, Float> {
        val len = hypot(bx - ax, by - ay)
        return -(by - ay) / len to (bx - ax) / len
    }

    /** Where the line through (ax, ay) along (adx, ady) meets the one through (bx, by) along (bdx, bdy). */
    private fun meet(ax: Float, ay: Float, adx: Float, ady: Float, bx: Float, by: Float, bdx: Float, bdy: Float): Pair<Float, Float> {
        val den = adx * bdy - ady * bdx
        val s = ((bx - ax) * bdy - (by - ay) * bdx) / den
        return ax + s * adx to ay + s * ady
    }

    /** Share of pixel ([px], [py]) inside polygon [poly], 8 x 8 samples (even-odd rule). */
    private fun coverage(poly: FloatArray, px: Int, py: Int): Double {
        var n = 0
        for (sy in 0 until 8) for (sx in 0 until 8) {
            val x = px + (sx + 0.5f) / 8f
            val y = py + (sy + 0.5f) / 8f
            var inside = false
            var j = poly.size - 2
            for (i in poly.indices step 2) {
                val xi = poly[i]; val yi = poly[i + 1]; val xj = poly[j]; val yj = poly[j + 1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            if (inside) n++
        }
        return n / 64.0
    }
}
