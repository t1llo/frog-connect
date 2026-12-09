package xyz.beffa.frog.companion.keyboard

/**
 * The ink of one emoji cell in a rendered grid, measured as the captures are measured (the round 15
 * planner's emox.py): a pixel is ink when one of its channels differs from the cell background by more
 * than [threshold]; the centroid weights every column by that difference. Debug builds only, for
 * [xyz.beffa.frog.companion.debug.EmojiMetricsDump].
 */
internal object EmojiInkScan {

    /** Ink columns [left]..[right] and rows [top]..[bottom] (inclusive), and the weighted centre column. */
    data class Ink(val left: Int, val right: Int, val top: Int, val bottom: Int, val centroid: Double)

    /**
     * Scans the window [x0] until [x1], [y0] until [y1] of [pixels] (opaque ARGB rows [stride] wide)
     * against [background] (RGB). Coordinates in the result are the bitmap's. Null when the window
     * holds no ink.
     */
    fun scan(
        pixels: IntArray, stride: Int, background: Int,
        x0: Int, x1: Int, y0: Int, y1: Int, threshold: Int = 24,
    ): Ink? {
        val br = (background shr 16) and 0xFF
        val bg = (background shr 8) and 0xFF
        val bb = background and 0xFF
        var left = Int.MAX_VALUE
        var right = Int.MIN_VALUE
        var top = Int.MAX_VALUE
        var bottom = Int.MIN_VALUE
        var weight = 0L
        var moment = 0L
        for (y in y0 until y1) {
            val row = y * stride
            for (x in x0 until x1) {
                val p = pixels[row + x]
                val d = maxOf(
                    kotlin.math.abs(((p shr 16) and 0xFF) - br),
                    kotlin.math.abs(((p shr 8) and 0xFF) - bg),
                    kotlin.math.abs((p and 0xFF) - bb),
                )
                weight += d
                moment += d.toLong() * x
                if (d > threshold) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        if (right < left || weight == 0L) return null
        return Ink(left, right, top, bottom, moment.toDouble() / weight)
    }

    /** The string's code points in hex, space-separated ("1F636 200D 1F32B FE0F"). */
    fun codePoints(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (out.isNotEmpty()) out.append(' ')
            out.append(Integer.toHexString(cp).uppercase())
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    /** The first [count] emoji of [group]'s cells in [catalog] that [drawable] accepts, in grid order. */
    fun gridOf(catalog: EmojiCatalog, group: EmojiCatalog.Group, count: Int, drawable: (String) -> Boolean): List<String> =
        catalog.categories.firstOrNull { it.group == group }?.cells.orEmpty()
            .asSequence().map { it.emoji }.filter(drawable).take(count).toList()
}
