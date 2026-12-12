package xyz.beffa.frog.companion.keyboard

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.round

/** A rectangle in view pixels. Plain Kotlin so the geometry can be unit-tested on the JVM. */
data class PxRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    /** Every edge rounded to the nearest whole pixel. */
    fun rounded(): PxRect = PxRect(round(left), round(top), round(right), round(bottom))
}

/**
 * One laid-out key: [face] is where its label, glyph and preview sit (pixel-snapped), [hit] the touch
 * area (gap-free), [fill] the face's painted shape. [fill] equals [face] except one-handed, where Gboard
 * paints the faces at their unrounded, anti-aliased edges while the labels stay on the rounded face.
 */
data class KeyBox(val face: PxRect, val hit: PxRect, val fill: PxRect = face)

/** All key rects of one layout plus the height the key view must have to show them. */
data class KeyGrid(val rows: List<List<KeyBox>>, val height: Int) {
    /**
     * The topmost pixel row the faces paint, in view pixels: 0, or -1 when a fill's anti-aliased top
     * reaches above the view (row 1 floating and one-handed, [FloatingFill], [OneHandedFill]). The key
     * view clips its drawing to it, over the strip's last pixel row.
     */
    val paintTop: Int
        get() {
            var top = 0f
            for (row in rows) for (box in row) if (box.fill.top < top) top = box.fill.top
            return floor(top).toInt()
        }
}

/**
 * Gboard's key-area geometry, measured on Gboard at 360 dp (1080 x 2412 px at 480 dpi) and expressed
 * in dp at that width. Horizontal lengths scale with the screen width ([KeyboardMetrics.scale]). The
 * docked keyboard's vertical lengths follow Gboard's row sizes for the screen ([KeyRows]: by smallest
 * width, and in landscape) with a strip of a constant [STRIP_DP]; the one-handed keyboard shrinks the
 * same rows by its own units ([KeyboardMetrics.forScreen]); the floating card keeps its own, which
 * scale with the width. Vertical lengths are capped on
 * short windows so the keyboard never covers more than [KeyboardMetrics.maxBodyFraction] of the window.
 *
 * Reference pixels at 1080 px: strip 156 tall, letter rows 121 tall with 30 px gaps (151.33 px
 * pitch), bottom row 4 px taller, 18 px below it; side margin 13 px, 14 px between keys; numpad keys
 * 131 tall with 18 px gaps, 24 px above the first row.
 */
object KeyboardGeometry {
    const val REF_WIDTH_DP = 360f
    const val MIN_WIDTH_DP = 320f
    const val MAX_WIDTH_DP = 440f

    const val STRIP_DP = 52f
    /** Centre of the strip's icon/suggestion row below the strip top (65.5 of 156 px at 1080 px). */
    const val STRIP_ROW_CENTER_DP = 65.5f / 3f

    // Letter, symbol and in-keyboard numpad rows.
    const val KEY_FACE_DP = 121.3333f / 3f
    const val KEY_GAP_DP = 10f
    const val KEY_TOP_PAD_DP = 0f
    const val KEY_BOTTOM_EXTRA_DP = 4f / 3f
    const val KEY_BOTTOM_PAD_DP = 6f

    // Stand-alone numpad / phone pad (no strip).
    const val PAD_FACE_DP = 131f / 3f
    const val PAD_GAP_DP = 6f
    const val PAD_TOP_PAD_DP = 8f
    const val PAD_BOTTOM_EXTRA_DP = 1f / 3f
    const val PAD_BOTTOM_PAD_DP = 6f

    /** Outer margin left and right of the key faces is SIDE_PAD + HALF_GAP (13 px at 1080 px). */
    const val SIDE_PAD_DP = 2f
    const val HALF_GAP_DP = 7f / 3f
    /** Rows with 11 keys (QWERTZ with umlauts) keep a little more face width. */
    const val HALF_GAP_DENSE_DP = 1.75f

    /** Corner radius of square keys: 18 px at 1080 px, fitted to Gboard's letter, Shift and Delete corners. */
    const val KEY_RADIUS_DP = 6f

    /** The number row is shorter than a letter row. */
    const val NUMBER_ROW_WEIGHT = 0.8f

    /** Elevation shadow drawn above the keyboard's top edge (11 px at 1080 px). */
    const val TOP_SHADOW_DP = 11f / 3f

    /** Room above the keyboard for key previews and long-press panels on the top row. */
    const val OVERLAY_HEADROOM_DP = 96f

    /** Strip + key area may use at most this fraction of the window height. */
    const val MAX_BODY_FRACTION_PORTRAIT = 0.5f
    const val MAX_BODY_FRACTION_LANDSCAPE = 0.55f

    /**
     * The docked keyboard's cap in landscape, where Gboard's rows ([KeyRows.LANDSCAPE]) and strip take
     * about 227 dp: two thirds of a 360 dp phone turned. Only a safety net for split screen.
     */
    const val MAX_BODY_FRACTION_LANDSCAPE_ROWS = 0.7f

    /** Physical row pitch factors of the user's keyboard-height preset (rows only, not the strip). */
    fun presetFactor(height: KeyboardHeight): Float = height.rowDp / KeyboardHeight.NORMAL.rowDp

    /** Rows of a layout, weighted by how tall each one is relative to a letter row. */
    fun rowWeights(layout: KeyboardLayout): FloatArray = FloatArray(layout.rows.size) { r ->
        if (r == 0 && layout.hasNumberRow) NUMBER_ROW_WEIGHT else 1f
    }

    /**
     * Row weights that [page] must fill: the letters page's ([letters], the current field's letters
     * layout) for letter, symbol and in-keyboard number pages, so switching pages never changes the
     * keyboard height; null for stand-alone pads, which use their own geometry.
     */
    fun referenceWeights(page: KeyboardLayout, letters: KeyboardLayout?): FloatArray? = when {
        page.standalonePad -> null
        letters != null && !letters.standalonePad -> rowWeights(letters)
        else -> rowWeights(page)
    }

    /**
     * Lays out [layout] in a view [widthPx] wide. Letter/symbol layouts fill the height of a layout with
     * [referenceWeights] rows (the letters page of the current field, see [referenceWeights]), so
     * switching pages never changes the keyboard height. Stand-alone pads use their own, taller-key
     * geometry. Rows shrink further when strip + rows would exceed [KeyboardMetrics.maxBodyPx] (a
     * number row on a landscape or short window).
     *
     * [oneHanded]: [m] is the narrowed one-handed layout ([OneHandedGeometry]). Gboard keeps the full
     * keyboard's side margin there, narrows the gaps between keys like the rows ([OneHandedGeometry.ROW_SCALE])
     * and draws the edges where they fall instead of flooring them, so they are rounded to the nearest pixel.
     * Its painted faces ([KeyBox.fill]) keep the fractional edges ([OneHandedFill] vertically). The floating
     * card's letter and symbol pages ([KeyboardMetrics.keyArea]) paint theirs at Gboard's fractional edges
     * too ([FloatingFill]); its faces, which the labels and hit areas follow, stay on whole pixels.
     */
    fun layout(
        layout: KeyboardLayout,
        widthPx: Int,
        m: KeyboardMetrics,
        referenceWeights: FloatArray? = null,
        oneHanded: Boolean = false,
    ): KeyGrid {
        val weights = rowWeights(layout)
        val refWeights = if (layout.standalonePad) weights else referenceWeights ?: weights
        val base = if (layout.standalonePad) m.padRows else m.keyRows
        val room = m.maxBodyPx - m.stripHeight
        val natural = base.heightFor(refWeights)
        val spec = if (room > 0f && natural > room) base.scaled(room / natural) else base
        val target = if (layout.standalonePad) null else spec.heightFor(refWeights)
        val bands = spec.bands(weights, target)
        val height = floor((target ?: spec.heightFor(weights)) + 0.5f).toInt()

        val sidePad = if (oneHanded) OneHandedGeometry.sidePad(m.density, m.widthDp) else m.sidePad
        val halfGap = (if (layout.units > 10.5f) m.halfGapDense else m.halfGap).let { if (oneHanded) OneHandedGeometry.halfGap(it) else it }
        val usable = (widthPx - sidePad * 2f).coerceAtLeast(1f)
        val unit = usable / layout.units
        // The stand-alone number and phone pads' Delete and Enter faces take Gboard's sub-pixel edges
        // ([PadFaceEdges]), docked only; not the phone pad's second page, which was never measured.
        val padEdges = layout.standalonePad && layout.name == KeyLabels.PAD_PAGE && !oneHanded && m.keyArea == null
        val dockedHeight = OneHandedFill.dockedHeight(target ?: spec.heightFor(weights))
        fun fillTop(r: Int) = OneHandedFill.edge(bands[r].first, height, dockedHeight)
        fun fillBottom(r: Int) = OneHandedFill.edge(bands[r].second, height, dockedHeight)
        val floatingFill = m.keyArea?.takeIf { !oneHanded && !layout.standalonePad }
        val fillUnit = floatingFill?.unit ?: 1f
        val rows = layout.rows.mapIndexed { r, row ->
            // The floating card's painted edges across: [left, right] per key, px from the key area's left.
            val fillXs = floatingFill?.let { FloatingFill.rowEdges(row, layout.indent[r], layout.units, widthPx.toFloat(), it.unit, halfGap / m.halfGap) }
            val (faceTop, faceBottom) = bands[r]
            val hitTop = if (r == 0) 0f else (bands[r - 1].second + faceTop) / 2f
            val hitBottom = if (r == layout.rows.lastIndex) height.toFloat() else (faceBottom + bands[r + 1].first) / 2f
            val inset = sidePad + layout.indent[r] * unit
            // Docked, every key's cell is a whole number of pixels (cellEdges). One-handed and on the floating
            // card ([KeyboardMetrics.keyArea]) cells fall where they fall: Gboard's floating keys sit on the
            // floored fractional edges (FloatingGeometryTest), not on whole-pixel cells.
            val edges = if (oneHanded || m.keyArea != null) null else cellEdges(row, inset, widthPx - inset)
            var x = inset
            row.mapIndexed { i, key ->
                val left = edges?.get(i) ?: x
                val right = edges?.get(i + 1) ?: (x + key.width * unit)
                val face = if (oneHanded) {
                    PxRect(left + halfGap, faceTop, right - halfGap, faceBottom).rounded()
                } else {
                    PxRect(snap(left + halfGap), snap(faceTop), snap(right - halfGap), snap(faceBottom))
                }.let { if (padEdges) PadFaceEdges.adjust(it, key.type, m.density / 3f) else it }
                // Hit areas reach the screen edges and cover indents, so a touch never falls between keys.
                val hit = PxRect(
                    if (i == 0) 0f else left,
                    hitTop,
                    if (i == row.lastIndex) widthPx.toFloat() else right,
                    hitBottom,
                )
                x = right
                // One-handed and floating, Gboard paints its faces at fractional edges, anti-aliased, while labels stay on the whole-pixel face.
                val fill = when {
                    oneHanded -> PxRect(left + halfGap, fillTop(r), right - halfGap, fillBottom(r))
                    fillXs != null -> PxRect(
                        fillXs[2 * i],
                        FloatingFill.top(faceTop, r, layout.rows.size, fillUnit),
                        fillXs[2 * i + 1],
                        FloatingFill.bottom(faceBottom, r, layout.rows.size, fillUnit),
                    )
                    else -> face
                }
                KeyBox(face, hit, fill)
            }
        }
        return KeyGrid(rows, height)
    }

    /**
     * Whole-pixel cell edges (size + 1) for [row] between [from] and [to] (px): the span is shrunk
     * to whole pixels (an indented row's spacers round up), then shared out by key width the way
     * Android's LinearLayout shares weights: each cell takes the floor of its share of what is left,
     * so the leftover pixels go to the cells on the right. Gboard's faces fall exactly on these at
     * 1080 px (r04): row 1 is 106, 106, then eight 107 px cells; the indented second row spans 60-1020
     * with three 106 px cells before six 107s; the bottom row's space bar takes 428 px.
     */
    fun cellEdges(row: List<Key>, from: Float, to: Float): FloatArray {
        val left = kotlin.math.ceil(from - 1e-3f)
        val span = (floor(to + 1e-3f) - left).coerceAtLeast(0f).toInt()
        val edges = FloatArray(row.size + 1)
        edges[0] = left
        var remaining = span
        var weights = row.sumOf { it.width.toDouble() }
        for (i in row.indices) {
            val w = row[i].width.toDouble()
            val share = if (i == row.lastIndex || weights <= 0.0) remaining else floor(remaining * w / weights + 1e-6).toInt()
            remaining -= share
            weights -= w
            edges[i + 1] = edges[i] + share
        }
        return edges
    }

    /** Gboard snaps key edges down to whole pixels (measured: never rounds up). */
    private fun snap(v: Float): Float = floor(v + 1e-3f)
}

/**
 * The stand-alone number and phone pads' Delete and Enter faces moved off their whole-pixel edges
 * (reference px, 1/3 dp), so the renderer's anti-aliased rows match Gboard's. The faces themselves are
 * exact: [KeyboardGeometry.layout] floors them onto whole pixels (322, 471 and 603 px down the pad at
 * 1080 px, screen rows 1969, 2118 and 2250), with no drift in the row sums to correct. What differs is
 * the faint row the renderer draws at a whole-pixel pill edge. r07c-r11 rest_number and rest_phone,
 * dark theme, blue channel at x 880-900: Delete's top row 1968 reads 38 on Frog against Gboard's 41
 * (face 249 on 37), Enter's top row 2117 40 against 37 and its bottom row 2249 253 against 251 (face
 * 255). Read as edges: Frog's land at 1968.995, 2117.986 and 2249.991, Gboard's at 1968.981, 2118.000
 * and 2249.982. Light has the same coverage at a 5-11 level contrast, so nothing there changes.
 */
object PadFaceEdges {
    const val DELETE_TOP = -0.014f
    const val ENTER_TOP = 0.014f
    const val ENTER_BOTTOM = -0.009f

    /** [face] of a [type] key on a stand-alone pad with the edges above, [unit] px per reference px. */
    fun adjust(face: PxRect, type: KeyType, unit: Float): PxRect = when (type) {
        KeyType.DELETE -> face.copy(top = face.top + DELETE_TOP * unit)
        KeyType.ENTER -> face.copy(top = face.top + ENTER_TOP * unit, bottom = face.bottom + ENTER_BOTTOM * unit)
        else -> face
    }
}

/**
 * Where Gboard paints its one-handed key faces vertically ([KeyBox.fill]). Gboard's one-handed rows are
 * its docked keyboard's whole-pixel rows shrunk by [SCALE] (13/15) about the middle of the key area:
 * docked (r19c rest_text) the faces are 121, 121, 122 and 125 px tall at y 1671, 1822, 1973 and 2125,
 * 30 px apart, in a 597 px key area; one-handed (r19c panel_onehanded, a 517 px key area from y 1751)
 * they are painted at 1750.81-1855.67, 1881.67-1986.57, 2012.57-2118.24 and 2144.24-2252.62, 26 px
 * apart, which this model puts at 1750.80-1855.67, 1881.67-1986.53, 2012.53-2118.27, 2144.27-2252.60.
 * Frog's one-handed rows, and the labels on them, are the docked rows' unrounded lengths times
 * [OneHandedGeometry.LAYOUT_WIDTH_FRACTION] and [OneHandedGeometry.ROW_SCALE] (0.8653): within 0.4 px of
 * these, so the rounded faces are Gboard's but the fractional edges are not. Layouts use [edge], the
 * model bounded to half a pixel of Frog's own edge.
 */
object OneHandedFill {
    const val SCALE = 13f / 15f

    /** Frog's one-handed rows against the docked keyboard's. */
    private const val FROG_SCALE = OneHandedGeometry.LAYOUT_WIDTH_FRACTION * OneHandedGeometry.ROW_SCALE

    /** The docked key area's whole-pixel height for a one-handed key area of [unroundedHeight] px. */
    fun dockedHeight(unroundedHeight: Float): Float = floor(unroundedHeight / FROG_SCALE + 0.5f)

    /**
     * Gboard's painted edge for a one-handed row edge at [y] px in a key area [height] px tall
     * ([dockedHeight] docked): the docked whole-pixel edge (floored as docked faces are) shrunk by
     * [SCALE] about the middle. The first row's top lands a fifth of a pixel above the key area.
     */
    fun y(y: Float, height: Int, dockedHeight: Float): Float =
        height / 2f + (floor(y / FROG_SCALE + 1e-3f) - dockedHeight / 2f) * SCALE

    /**
     * How far [edge] may move a painted edge from Frog's unrounded row edge. The model was measured at
     * 360 dp, density 3, default height only, where it moves no edge more than 0.41 px; elsewhere its
     * floor pulls edges up, as far as 1.8 px above the label's face (411 dp at density 2.625).
     */
    const val MAX_SHIFT = 0.5f

    /**
     * The painted edge for Frog's unrounded one-handed row edge [y]: the modelled edge
     * ([OneHandedFill.y]) kept within [MAX_SHIFT] of [y], so a painted key stays within a pixel of the
     * face its label is centred on, and no lower than the key view's bottom ([height]). Row 1's top may
     * sit above the view's top (r21: Gboard's is at 1750.82 light, 1750.81 dark on r20c
     * panel_onehanded, the view's top being 1751; this puts it at 1750.80). The parents clip the key
     * view to its bounds today, so that row paints from the view's top as before until they stop clipping.
     */
    fun edge(y: Float, height: Int, dockedHeight: Float): Float =
        y(y, height, dockedHeight).coerceIn(y - MAX_SHIFT, y + MAX_SHIFT).coerceAtMost(height.toFloat())
}

/**
 * Where Gboard paints its floating card's key faces ([KeyBox.fill]), anti-aliased at fractional edges,
 * measured on r20c panel_floating (1080 px, the card's 717 px key area from x 350, y 1587; light and
 * dark agree within 0.05 px), in reference px ([KeyAreaSpec.unit]) from the key area's left:
 *
 * - q-p 6.82-67.35, 78.18-138.82, ... 649.35-710.65; a-l 42.82-102.82, 113.65-174.18, ... 613.35-674.65;
 * - Shift 6.82-102.82, z 113.65 ..., Delete 613.36-710.64; ?123 6.82-102.82, comma 113.64-174.18,
 *   emoji 185.00-245.65, space 256.35-531.82, period 542.64-603.18, Enter 614.00-710.62;
 * - rows y -0.64-88.18, 109.82-198.65, 220.18-309.64, 331.17-420.62 from the key area's top.
 *
 * Frog's faces, which the labels and hit areas follow, are its whole-pixel cells ([KeyboardGeometry.layout]):
 * 7-67, 78-138, ... 649-710, up to 0.82 px off these. Gboard's keys stand on a grid of whole-unit
 * boundaries from [SIDE_LEFT_REF] in from the key area's left to [SIDE_RIGHT_REF] in from its right (a
 * 71.40 px unit on the 717 px area, against Frog's cells' 71.44), each face [INSET_LEFT_REF] and
 * [INSET_RIGHT_REF] inside its boundaries, a row's last key reaching [LAST_INSET_RIGHT_REF] from the
 * row's end (0.64 px wider). A boundary between whole units (the a-l row's indent, the 1.5-unit Shift,
 * Delete, ?123 and Enter) is [HALF_SHIFT_REF] off the grid's halfway point: inward at a row's two ends,
 * leftward inside it, and rightward to the right of the space bar. This puts every edge above within
 * 0.06 px of Gboard's. Down, the rows are Frog's unrounded rows moved by [TOP_REF] and [BOTTOM_REF]
 * (row 1's top sits above the key view, which clips it). Fitted for the four-row pages; with a number
 * row the middle rows take the second row's moves. Stand-alone pads keep their faces.
 */
object FloatingFill {
    const val SIDE_LEFT_REF = FloatingGeometry.SIDE_PAD_REF
    const val SIDE_RIGHT_REF = 1.73f
    const val HALF_SHIFT_REF = 0.30f
    const val INSET_LEFT_REF = 5.53f
    const val INSET_RIGHT_REF = 5.27f
    const val LAST_INSET_RIGHT_REF = 4.63f

    /** Each row's painted top and bottom from Frog's unrounded ones, reference px: first, middle, second-last and last row. */
    private val TOP_REF = floatArrayOf(-0.64f, -0.85f, -1.15f, -0.83f)
    private val BOTTOM_REF = floatArrayOf(0.03f, -0.18f, 0.16f, 0.47f)

    /**
     * The painted left and right edges of every key of [row] (pairs, px from the key area's left) in a
     * key area [widthPx] wide laid out in [units] units, [indent] units in on each side, [unit] px per
     * reference px. [gapScale] widens the gaps of a dense layout as its faces' ([KeyboardMetrics.halfGapDense]).
     */
    fun rowEdges(row: List<Key>, indent: Float, units: Float, widthPx: Float, unit: Float, gapScale: Float = 1f): FloatArray {
        val n = row.size
        val origin = SIDE_LEFT_REF * unit
        val pitch = (widthPx - (SIDE_LEFT_REF + SIDE_RIGHT_REF) * unit) / units.coerceAtLeast(1e-3f)
        val shift = HALF_SHIFT_REF * unit
        val space = row.indexOfFirst { it.type == KeyType.SPACE }
        val bounds = FloatArray(n + 1)
        bounds[0] = indent
        for (i in 0 until n) bounds[i + 1] = bounds[i] + row[i].width
        val spaceEnd = if (space >= 0) bounds[space + 1] else Float.POSITIVE_INFINITY
        fun x(k: Int): Float {
            val u = bounds[k]
            val grid = origin + u * pitch
            if (kotlin.math.abs(u - round(u)) < 1e-3f) return grid
            val inward = when {
                k == 0 -> 1f
                k == n -> -1f
                u >= spaceEnd - 1e-3f -> 1f
                else -> -1f
            }
            return grid + inward * shift
        }
        val out = FloatArray(2 * n)
        for (i in 0 until n) {
            out[2 * i] = x(i) + INSET_LEFT_REF * unit * gapScale
            out[2 * i + 1] = x(i + 1) - (if (i == n - 1) LAST_INSET_RIGHT_REF else INSET_RIGHT_REF) * unit * gapScale
        }
        return out
    }

    /** Which row's moves row [r] of [rows] takes: the first, a middle one, the second-last or the last. */
    private fun band(r: Int, rows: Int): Int = when {
        r == 0 -> 0
        r == rows - 1 -> 3
        r == rows - 2 -> 2
        else -> 1
    }

    /** The painted top of row [r] of [rows] whose unrounded face top is [y] px. */
    fun top(y: Float, r: Int, rows: Int, unit: Float): Float = y + TOP_REF[band(r, rows)] * unit

    /** The painted bottom of row [r] of [rows] whose unrounded face bottom is [y] px. */
    fun bottom(y: Float, r: Int, rows: Int, unit: Float): Float = y + BOTTOM_REF[band(r, rows)] * unit
}

/**
 * Gboard's elevation shadow above the keyboard's top edge: black at these alphas (0-255), one per
 * pixel row from the top of the shadow down to the edge, read off the r04 captures at 1080 px
 * (light #EEEDF4 and dark #1E1F25 both). Above the strip it is 11 rows easing in; above a
 * stand-alone number or phone pad (no strip) it is 9 rows, one grey level per row in light; above the
 * emoji panel it is 17 rows, longer and darker at the edge. Drawn as whole rows, so no gradient
 * dithering moves a level.
 */
object TopShadow {
    /** Which edge the shadow sits on. */
    enum class Profile { LETTERS, PAD, EMOJI }

    private val LETTERS = intArrayOf(1, 1, 2, 2, 3, 4, 5, 7, 8, 9, 10)
    private val PAD = intArrayOf(1, 2, 3, 4, 5, 6, 7, 9, 10)

    /**
     * Above the emoji panel (r07c, r08 and r09 alike, x300-800 over #EEEDF4): rows y1126-1142 read
     * 237 x6, 236 236 235 235 234 232 231 231 229 228 227, and in dark the last 7 rows a level under
     * #1E1F25, which these alphas reproduce exactly in both themes.
     */
    private val EMOJI = intArrayOf(1, 1, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 10, 11, 12)

    /** Rows at 1080 px (one reference pixel each). */
    const val LETTERS_ROWS = 11

    /**
     * The alpha of every pixel row above the edge, top first, for a [pad] (strip hidden) or not, at
     * [scale] view pixels per reference pixel: the measured rows, resampled when [scale] is not 1.
     */
    fun alphas(pad: Boolean, scale: Float): IntArray = alphas(if (pad) Profile.PAD else Profile.LETTERS, scale)

    /** The alpha of every pixel row above the edge for [kind], as [alphas] above. */
    fun alphas(kind: Profile, scale: Float): IntArray {
        val profile = when (kind) {
            Profile.LETTERS -> LETTERS
            Profile.PAD -> PAD
            Profile.EMOJI -> EMOJI
        }
        if (kotlin.math.abs(scale - 1f) < 1e-3f) return profile.copyOf()
        val n = kotlin.math.max(1, Math.round(profile.size * scale))
        return IntArray(n) { i ->
            // The row centre's position in reference rows, interpolated between measured rows.
            val p = ((i + 0.5f) / scale - 0.5f).coerceIn(0f, profile.lastIndex.toFloat())
            val lo = floor(p).toInt()
            val hi = kotlin.math.min(lo + 1, profile.lastIndex)
            Math.round(profile[lo] + (profile[hi] - profile[lo]) * (p - lo))
        }
    }
}

/**
 * Label placement measured on Gboard's key captures at 1080 px. Values are reference pixels (3 per dp
 * at 360 dp), scaled per key by the view's glyph unit like every other label measure.
 */
object KeyLabels {
    /** Bottom-row symbols other than , and . (@ / < >) are drawn at this fraction of the letter size. */
    const val BOTTOM_SYMBOL_SCALE = 0.8f

    /** The email field's bottom-row @ is drawn larger than the other bottom-row symbols (Gboard: 46 x 47 px). */
    const val BOTTOM_AT_SCALE = 0.815f

    /** Size of [label] on the bottom row, as a fraction of the letter size. */
    fun bottomSymbolScale(label: String): Float = if (label == "@") BOTTOM_AT_SCALE else BOTTOM_SYMBOL_SCALE

    /** Corner hint digits' cap height (Gboard's "1" is 23 px tall, its round digits no taller). */
    const val HINT_CAP = 22.5f

    /**
     * How much smaller than the layout's labels the character keys' letters and corner hints are
     * drawn: one-handed, Gboard shrinks them like its rows ([OneHandedGeometry.ROW_SCALE]), to 0.866
     * of their docked size (r09 panel_onehanded, both themes: "q" 29 x 45 px against 34 x 52 docked,
     * "i" 46 px tall against 53, the hints 19-20 px against 22-23), where the narrowed layout's
     * labels alone came out 0.88 (letter ink 3-5% heavier than Gboard's, hints 1-2 px taller and
     * 10-24% heavier). Docked and floating keep theirs.
     */
    fun charLabelScale(area: KeyArea): Float = if (area == KeyArea.ONE_HANDED) OneHandedGeometry.ROW_SCALE else 1f

    /**
     * How far (reference px, negative is up) the one-handed letters sit from where the docked rules
     * put them at [charLetterScale]: Gboard's are a pixel higher (r09 panel_onehanded, both themes;
     * the corner hints, shrunk from the face's top, land on Gboard's without it).
     */
    fun charLabelDy(area: KeyArea): Float = if (area == KeyArea.ONE_HANDED) ONE_HANDED_LETTER_DY else 0f

    const val ONE_HANDED_LETTER_DY = -1f

    /**
     * How far (reference px, negative is up) the symbols page's vector digits ([VectorDigits]) sit
     * from the [charLabelDy] their text neighbours get. Text glyphs are drawn on whole-pixel
     * baselines and the vectors at fractional ones: one-handed, the shrunk text digits' baseline
     * rounds about 0.7 px above where the docked fit puts it, so the vectors rise a further pixel
     * with them. Robolectric render, both themes: the one-handed number row's ink bottoms
     * then repeat the docked row's pattern (2, 7 and 9 a pixel above the 3, 8 and 0; 6 level with
     * 5), and each vector digit's ink centre sits within 0.2 px of its neighbour's docked offset,
     * scaled; with only [charLabelDy] they sat 0.6-0.85 px low and the 6 a pixel below the 5.
     */
    fun vectorDigitDy(area: KeyArea): Float = if (area == KeyArea.ONE_HANDED) ONE_HANDED_VECTOR_DIGIT_DY else 0f

    const val ONE_HANDED_VECTOR_DIGIT_DY = -1f

    /**
     * How far (reference px) the bottom row's punctuation is drawn below the docked rule's height:
     * one-handed, the comma and period shrink with [charLabelScale] towards the key centre, and
     * Gboard's stay where the docked rule puts them (r09 panel_onehanded: shrunk, Frog's comma
     * ended 2 px above Gboard's; at the docked size it had 1.14x its ink, the period 1.2x).
     */
    fun bottomSymbolDy(area: KeyArea): Float = if (area == KeyArea.ONE_HANDED) ONE_HANDED_BOTTOM_DY else 0f

    const val ONE_HANDED_BOTTOM_DY = 1.5f

    /**
     * Outline (reference px) added to the bottom row's period one-handed: shrunk, Frog's dot still
     * carried 1.09-1.11x the ink of Gboard's 6 x 7 px one (r09 panel_onehanded), so it is drawn a
     * little smaller.
     */
    fun periodWeight(area: KeyArea): Float = if (area == KeyArea.ONE_HANDED) ONE_HANDED_PERIOD_WEIGHT else 0f

    const val ONE_HANDED_PERIOD_WEIGHT = -0.25f

    /**
     * [charLabelScale]'s letters as a share of the unclamped 50 px caps (one-handed the face's 0.42
     * rule, not the caps, sets the layout's letter size): a touch over [OneHandedGeometry.ROW_SCALE],
     * where the bundled face's letters land on Gboard's tops and baselines (r09 panel_onehanded:
     * every non-descender within 0 px vertically, letter ink within 3%).
     */
    fun charLetterScale(area: KeyArea): Float = if (area == KeyArea.ONE_HANDED) ONE_HANDED_LETTER_SCALE else 1f

    const val ONE_HANDED_LETTER_SCALE = 0.948f

    /**
     * The letters' and symbols' cap height (px) on a key face [faceH] px tall, [unit] px to the reference
     * pixel: Gboard's 50 px caps on its 121 px face (the pads' 65 on 131), at most 0.42 (pads 0.5) of a
     * shorter face.
     */
    fun letterCap(unit: Float, faceH: Float, pad: Boolean): Float =
        min(if (pad) 65f * unit else 50f * unit, faceH * if (pad) 0.5f else 0.42f)

    /**
     * How large the character keys' labels are drawn against [letterCap] in [area]: [charLetterScale] of
     * the 50 px caps, never larger than [letterCap] (1 on the pads). A move in the label tables
     * ([letterGlyphDx]) lands at [unit] times this, one in [charLetterDx] at [unit] times [charLabelScale].
     */
    fun charScale(unit: Float, letterCap: Float, area: KeyArea, pad: Boolean): Float =
        if (pad) 1f else min(1f, 50f * unit * charLetterScale(area) / letterCap)

    /**
     * [letterGlyphDx] on top, one-handed (reference px): at the shrunk size these letters' ink lands
     * 1.5 px right of Gboard's (r09 panel_onehanded, both themes: "r" and "k" 2 px past its right
     * edge, "h" and "c" past its left). r10 panel_onehanded, both themes: "o" and "n" a pixel left
     * (58% and 43-53% closer to Gboard's ink); its "c" a pixel left too, which [letterGlyphDx]'s
     * docked "c" already gives here (rendered), so it takes nothing more. The r10 moves were measured
     * with the bundled face ([fittedFace]); Gboard's own face takes none of them.
     */
    fun charLetterDx(label: String, area: KeyArea, fittedFace: Boolean): Float = when (area) {
        KeyArea.DOCKED -> 0f
        KeyArea.ONE_HANDED -> when (label) {
            "k" -> -2f
            "r", "h", "c" -> -1.25f
            "o", "n" -> if (fittedFace) -1f else 0f
            else -> 0f
        }
        KeyArea.FLOATING -> if (fittedFace) floatingLetterDx(label) * FLOATING_PX + floatingTableUndo(label) else 0f
    }

    /**
     * The floating card's letters (card pixels, [FLOATING_PX]): whole-pixel moves onto Gboard's ink
     * (r10 panel_floating, both themes, each 37-89% closer): "r", "i", "o", "k", "x", "b" and "n" a
     * pixel left, "a" and "m" a pixel right, "c" two left (Gboard's is two left of r10's; with
     * [floatingTableUndo], the whole move is made here).
     */
    private fun floatingLetterDx(label: String): Float = when (label) {
        "r", "i", "o", "k", "x", "b", "n" -> -1f
        "c" -> -2f
        "a", "m" -> 1f
        else -> 0f
    }

    /**
     * What r11 took out of [letterGlyphDx] (reference px), given back on the floating card so that
     * [floatingLetterDx] alone makes the measured move there: "c" went 1 -> 0 for the docked keys, which
     * on the card is 0.7 of a screen pixel (the card's labels draw at [charScale] 1 and [charLabelScale] 1,
     * so both tables share its reference pixel) and lands as a whole pixel only at some positions. The
     * card's "c" thereby moves exactly two pixels from r10's.
     */
    private fun floatingTableUndo(label: String): Float = if (label == "c") 1f else 0f

    /**
     * One pixel of the floating card's screen in its own reference pixels: the card draws its labels at
     * [FloatingGeometry.LABEL_SCALE] of the docked keyboard's, so its measured whole-pixel moves are
     * given in card pixels and converted with this.
     */
    const val FLOATING_PX = 1f / FloatingGeometry.LABEL_SCALE

    /**
     * How far lower (reference px) the character keys' labels of row [row] ([rows] rows in all) of the
     * page [page] are drawn in [area]: the floating card's third letter row (z to m) a pixel higher,
     * Gboard's whole row sitting a pixel above Frog's (r10 panel_floating, both themes, 53-80% closer
     * with the letters' own moves; the bundled face only, [fittedFace]). Shifted, the capitals take it
     * too: the offset is the row's (its two upper rows sit on Gboard's), and its labels share its centre.
     */
    fun charRowDy(area: KeyArea, page: String, row: Int, rows: Int, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.FLOATING && page == "letters" && row == rows - 2) -FLOATING_PX else 0f

    /**
     * Where the floating card's corner hints are drawn against the docked rule, in card pixels: Gboard's
     * sit a pixel or two further right and most a pixel higher (r10 panel_floating, both themes). One
     * offset for all ten: the text hints draw at whole pixels, the vector 2, 6, 7 and 9 at fractional
     * ones, and a pixel right and up moves every hint closer to Gboard's (difference from its ink, all
     * ten, 119536 -> 68740 light, 97830 -> 56218 dark; each digit closer in both themes); a pixel and a
     * half suits the vectors but takes the text 0 and 8 two pixels, past Gboard's.
     */
    const val FLOATING_HINT_DX = 1f
    const val FLOATING_HINT_DY = -1f

    /**
     * [FLOATING_HINT_DX] (plus [floatingHintDx] for [hint]) and [FLOATING_HINT_DY] (plus
     * [floatingHintDy]) in the card's reference px with the bundled face ([fittedFace]), 0 elsewhere.
     */
    fun hintAreaDx(hint: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.FLOATING) (FLOATING_HINT_DX + floatingHintDx(hint)) * FLOATING_PX else 0f

    fun hintAreaDy(hint: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.FLOATING) (FLOATING_HINT_DY + floatingHintDy(hint)) * FLOATING_PX else 0f

    /**
     * Card pixels further right than [FLOATING_HINT_DX] for the hints still off Gboard's after it. r10
     * (panel_floating, both themes, each 39-76% closer): the 2 and 7 a pixel, the 5 two; the 9 would gain
     * under 30% and stays. r21, re-derived after the shrink ([FLOATING_HINT_SCALE]), which lands the
     * text hints (drawn at whole pixels) on other pixels: ink centroids against Gboard's on Robolectric
     * renders of r20c's scene (which match the device's within 0.1 px) were 1 -0.67, 4 +0.63, 8 +0.76 px
     * light (dark -0.70, +0.58, +0.74), so the 1 a pixel right, the 4 back to the common offset and the
     * 8 a pixel left (+0.33, -0.37, -0.24). The 0 (+0.50) would only trade sides.
     */
    fun floatingHintDx(hint: String): Float = when (hint) {
        "1", "2", "7" -> 1f
        "5" -> 2f
        "8" -> -1f
        else -> 0f
    }

    /**
     * Card pixels lower than [FLOATING_HINT_DY]: the vector 2, 6, 7 and 9 ([VectorDigits.hintGlyphFor])
     * a pixel higher. r20 left them 0.4 px low on average (one offset for all ten), and the shrink about
     * the baseline takes them 0.5 px further (ink centroids +1.12, +0.86, +0.87, +0.99 px light, +1.14,
     * +0.95, +0.68, +0.92 dark, then +0.12, -0.14, -0.13, -0.01 and +0.14, -0.05, -0.32, -0.08). The text
     * hints land within 0.4 px of Gboard's (+0.06 to +0.39).
     */
    fun floatingHintDy(hint: String): Float = when (hint) {
        "2", "6", "7", "9" -> -1f
        else -> 0f
    }

    /**
     * r21: the floating card's corner hints drawn at this share of the card's label scale, about 0.65 of
     * the docked hints (Gboard's floating digits are 15-16 rows tall against 23-24 docked; Frog's drew at
     * [FloatingGeometry.LABEL_SCALE] 0.7, the docked hints matching Gboard's exactly). r20c panel_floating,
     * ink summed per digit 1-0, Gboard against Frog: light 29/33 48/54 48/56 47/54 51/60 49/56 35/41
     * 59/68 49/57 57/65, dark 25/28 40/46 42/48 40/46 44/51 42/48 31/35 50/57 42/49 49/55, 0.867 in
     * both, so 0.93 across (ink goes with its square); each digit's ink then lands within 3% of Gboard's.
     */
    const val FLOATING_HINT_SCALE = 0.93f

    /**
     * How far left of a hint's right anchor (reference px) the shrink is centred: about the middle of a
     * digit's ink. Frog's floating hints were 1 px wider than Gboard's on each side and 1 px taller at the
     * top ('2' x 475-485 against 476-484, rows 1593-1609 against 1594-1608), their centres across and
     * the text hints' bottoms on Gboard's, so the shrink keeps the ink's middle across and its baseline.
     * The text hints still draw at whole pixels, and the vectors sat low: [floatingHintDx] and
     * [floatingHintDy] put them back.
     */
    const val HINT_INK_HALF_WIDTH = 7.5f

    /** The corner hints' scale in [area]: [FLOATING_HINT_SCALE] on the floating card, 1 elsewhere. */
    fun hintScale(area: KeyArea): Float = if (area == KeyArea.FLOATING) FLOATING_HINT_SCALE else 1f

    /** The x the hint whose right anchor is at [anchorX] shrinks about, [unit] px per reference px. */
    fun hintPivotX(anchorX: Float, unit: Float): Float = anchorX - HINT_INK_HALF_WIDTH * unit

    /**
     * The bottom row's comma and period moved from the [bottomSymbolDy] rule (reference px): on the
     * floating card both two pixels lower and the period a pixel right (r10 panel_floating, both
     * themes: 65-88% closer to Gboard's ink; the bundled face only, [fittedFace]). On every page: Gboard
     * draws these keys identically on the letters and symbols pages, and Frog's have the same faces there.
     */
    fun bottomPunctuationDx(label: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.FLOATING && label == ".") FLOATING_PX else 0f

    fun bottomPunctuationDy(label: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.FLOATING && (label == "," || label == ".")) 2f * FLOATING_PX else 0f

    /**
     * [hintStroke] one-handed: Gboard's smaller hints draw lighter than its docked ones, the 8 by its
     * outline and the 0 heavier (r09 panel_onehanded: at the docked outlines Frog's 8 had 1.16x its
     * ink, its 0 0.97x).
     */
    fun hintStroke(hint: String, fittedFace: Boolean, area: KeyArea): Float = when {
        area != KeyArea.ONE_HANDED || !fittedFace -> hintStroke(hint, fittedFace)
        hint == "8" -> 0f
        hint == "0" -> 0.15f
        else -> hintStroke(hint, fittedFace)
    }

    /** [hintScaleX] one-handed: Gboard's small 5 is lighter (Frog's had 1.07x its ink at the same box). */
    fun hintScaleX(hint: String, fittedFace: Boolean, area: KeyArea): Float = when {
        area != KeyArea.ONE_HANDED || !fittedFace -> hintScaleX(hint, fittedFace)
        hint == "5" -> 0.94f
        hint == "8" -> 0.89f
        else -> hintScaleX(hint, fittedFace)
    }

    /**
     * The two-language space label ("EN • ES") in Frog Key Sans: letter spacing (em) that lands its ink
     * box on Gboard's (530-654 x 2172-2201 at 1080 px), then an outline (reference px) per theme. Gboard's dark label carries 0.85x the ink of its light one (208k / 178k on r05, 213k /
     * 181k on r06). On r06 the earlier 0.8% smaller, unoutlined light label came out 3 px narrow with
     * 0.96x Gboard's ink; at full size with a 0.1 px outline it is 126 px wide with 1.01x, and the dark
     * one (0.15 px) 126 px with 1.02x. Gboard's own face (a Pixel's Google Sans Text) takes none of this.
     */
    const val SPACE_LABEL_SPACING = 0.0125f

    fun spaceLabelStroke(dark: Boolean): Float = if (dark) 0.15f else 0.1f

    /**
     * Extra advance (reference px) after the space label's character at [index], on top of
     * [SPACE_LABEL_SPACING]. Gboard's face sets a code's E 2 px closer to the letter after it ("EN",
     * "ES") and the spaces and bullet between the codes a pixel wider each than Frog Key Sans does
     * (r07c lang_rest and lang_globe, both themes: every glyph's ink moves onto Gboard's within 1 px,
     * the second letters from 2 px, the second codes' last letters from 2 px).
     */
    fun spaceLabelExtra(label: CharSequence, index: Int): Float {
        val c = label[index]
        if (c == ' ' || c == '•') return 1f
        if (index + 1 >= label.length) return 0f
        val next = label[index + 1]
        return if (c == 'E' && (next == 'N' || next == 'S')) -2f else 0f
    }

    /**
     * How far right of the key's centre (reference px) the fitted space label is centred: with
     * [spaceLabelExtra]'s net -1 px on "EN • ES", this keeps its first letter on Gboard's (x 530).
     */
    const val SPACE_LABEL_DX = -0.5f

    /**
     * Glyph origins for a label drawn glyph by glyph, with the paint's letter spacing at 0: [out] gets
     * each character's x relative to the label's centre. [widths] are the characters' advances at the
     * drawn size measured without letter spacing, plus [spacing] (the letter spacing in px); [extra]
     * adds reference pixels (times [unit]) after a character and [dx] (reference px) moves the label.
     *
     * With no extra and no shift the origins are where Paint draws the whole label centred with that
     * letter spacing: the run centred on its spaced advances, each glyph half a spacing into its cell
     * (checked against the platform's own renderer, Robolectric native graphics on API 35, whose
     * r8-base keyboard reproduces the r07c device captures' ink boxes exactly). Drawn one by one with
     * the paint's spacing on, a glyph does not land there, so the spacing is placed here instead, which
     * also keeps API 29's whole-pixel rounding of letter spacing out of it.
     */
    inline fun layoutPens(
        label: CharSequence,
        widths: FloatArray,
        spacing: Float,
        unit: Float,
        dx: Float,
        out: FloatArray,
        extra: (CharSequence, Int) -> Float,
    ) {
        var x = 0f
        for (i in label.indices) {
            out[i] = x + spacing / 2f
            x += widths[i] + extra(label, i) * unit
        }
        val start = -x / 2f + dx * unit
        for (i in label.indices) out[i] += start
    }

    /**
     * How far Gboard's corner hint sits from flush right (reference pixels, negative is further in):
     * its "1", "5" and "7" end short of where the other digits' ink does, its "3" and "6" a pixel
     * past it and its "4" a quarter (r06 rest_text, with [hintScaleX]; the "4" refitted on r08, where a
     * pixel past put it a pixel right of Gboard's). The bundled face's 2, 6, 7 and 9 are vectors
     * placed on their own ([VectorDigits.hintGlyphFor]).
     */
    fun hintDx(hint: String): Float = when (hint) {
        "1" -> -2.75f
        "2" -> 0f
        "3", "6" -> 1f
        "4" -> 0.25f
        "5" -> -1.5f
        "7" -> -1f
        else -> 0f
    }

    /**
     * How much narrower (or wider) a corner hint is drawn than the bundled face's digit: Gboard's hint
     * figures are tabular, its 1, 4, 7 and 8 narrower than the face's (r06 rest_text, both
     * themes). Gboard's own face ([fittedFace] false) needs none.
     */
    fun hintScaleX(hint: String, fittedFace: Boolean): Float = if (!fittedFace) 1f else when (hint) {
        "1" -> 0.92f
        "4" -> 0.93f
        "7" -> 0.9f
        "8" -> 0.95f
        else -> 1f
    }

    /**
     * An outline (reference px) for the hints the bundled face draws lighter than Gboard's: its 8 had
     * 0.97x the ink and its 3 0.97-0.985x, and the narrowed 1, 4 and 7 lose some ([hintScaleX]). All ten are within a pixel
     * of Gboard's box and 3% of its ink after these (r06 rest_text, both themes).
     */
    fun hintStroke(hint: String, fittedFace: Boolean): Float = if (!fittedFace) 0f else when (hint) {
        "1" -> 0.27f
        "3" -> 0.1f
        "4" -> 0.17f
        "7" -> 0.2f
        "8" -> 0.3f
        else -> 0f
    }

    /**
     * How much heavier (reference px) a vector hint digit ([VectorDigits.hintGlyphFor]) is outlined in
     * the dark theme: Gboard's light-on-dark hints carry 1.05x the ink of its dark-on-light ones (r08
     * rest_text), as its dark key labels do ([textGlyphWeight]).
     */
    fun hintDigitWeight(glyph: KeyGlyphs.Glyph, dark: Boolean): Float = if (!dark) 0f else when (glyph) {
        KeyGlyphs.Glyph.HINT_DIGIT_2, KeyGlyphs.Glyph.HINT_DIGIT_7 -> 0.2f
        KeyGlyphs.Glyph.HINT_DIGIT_6 -> 0.25f
        KeyGlyphs.Glyph.HINT_DIGIT_9 -> 0.23f
        else -> 0f
    }

    /**
     * Capitals, digits and symbols sit this much above a cap-centred baseline (Gboard's capitals are
     * centred 0.5-1 px above the face centre); lower-case letters keep their x-height rule.
     */
    const val CAP_DY = -1f

    /**
     * How far right of an anchor a glyph is drawn (centre-aligned) so its ink, [left]..[right] from its
     * origin, is centred there: Gboard centres every key glyph's ink, not its advance ([advance]).
     */
    fun inkCentreDx(left: Float, right: Float, advance: Float): Float = advance / 2f - (left + right) / 2f

    /**
     * How far right (reference px) a letter is drawn after its ink box is centred: Gboard's glyphs
     * differ from the key font's in shape, so their ink centres sit off the box centre by these
     * (Gboard's "k" has its arms further right, its "G" its bar). Measured on the r04 rest_text and
     * shift captures, both themes, against Frog's own rendering; labels are drawn at whole pixels, so
     * each is the shift that lands the ink centre within half a pixel. "y" splits the difference
     * between its arms (a pixel left of Gboard's) and its longer tail. Whole-pixel moves re-measured
     * on r10 (rest_text, rest_url, rest_password, shift and capslock, both themes): "c" a pixel left
     * (its ink 47-49% closer to Gboard's), "L" and "V" too (39-52%).
     */
    fun letterGlyphDx(label: String): Float = when (label) {
        "r" -> 1.5f
        "k" -> 1.5f
        "e" -> 1f
        "q", "u", "d", "h" -> 0.75f
        // ñ and Ñ have n's and N's outline under the tilde: Gboard's sit as theirs do (lang_globe).
        "b", "n", "ñ", "p" -> 0.5f
        "a" -> 0.5f
        "y" -> -0.5f
        "f" -> -0.75f
        "j" -> -1.25f
        // Capitals re-measured on the r06 shift and capslock captures, both themes (G and C had sat
        // 2.5 and 1.5 px right of Gboard's, J a pixel left).
        "G" -> 0f
        "C" -> 0.25f
        "J" -> 0.75f
        "V" -> 0.5f
        "R" -> 1f
        "H", "N", "Ñ" -> 0.75f
        "P", "U" -> -0.75f
        "T" -> -0.5f
        "L" -> -1f
        else -> 0f
    }

    /**
     * How far below the baseline (reference px) a capital's ink is cut, or null for no cut: the
     * bundled face's Q tail reaches 2 px lower than Gboard's (r06 shift: Gboard's ink ends 2.7 px
     * below the baseline). Only for the bundled face ([fittedFace]).
     */
    fun tailClip(label: String, fittedFace: Boolean): Float? = if (fittedFace && label == "Q") Q_TAIL_CLIP else null

    const val Q_TAIL_CLIP = 3.5f

    /**
     * [letterGlyphDx] for the symbols pages: whole-pixel moves onto Gboard's ink (r04 symbols and
     * symbols2 captures). Not for the letters page's number row, which was never measured. 2, 6, 7
     * and 9 are [VectorDigits], placed by their fit. "*" takes none: a pixel left, it sat 1-2 px left
     * of Gboard's (r09 symbols, x 205-229 against 206-231). r10 symbols2, both themes: "√" and "[" a
     * pixel right (51-65% closer to Gboard's ink).
     */
    fun symbolsGlyphDx(label: String): Float = when (label) {
        "5", "8", "/", "÷", "\\" -> -1f
        "#", "'", "!", "•", "§", "]", "®", "√", "[" -> 1f
        else -> 0f
    }

    /**
     * [letterGlyphDx] for the number and phone pads ([phone]: the phone pad, whose digits have letter
     * groups), whose digits sit about a pixel right of Gboard's (the pads' own ink centres). 2, 6, 7 and
     * 9 are [VectorDigits], placed by their fit. Re-measured on r10 rest_number and rest_phone, both
     * themes: "5" and "." a pixel further left on both pads (difference from Gboard's ink 32% and 61%
     * lower), the number pad's "4" too (51-55%) but not the phone pad's.
     */
    fun padGlyphDx(label: String, phone: Boolean = false): Float = when (label) {
        "4" -> if (phone) -1f else -2f
        "1", "3", "8", "0", "5", "." -> -1f
        else -> 0f
    }

    /**
     * How far lower (reference px) a pad glyph is drawn than the pads' cap-centred baseline: whole-pixel
     * moves onto Gboard's ink (r10 rest_number and rest_phone, both themes): "4" a pixel lower on both
     * pads (difference from Gboard's ink 46-55% lower), "0" and "." a pixel higher (42%, 61%).
     */
    fun padGlyphDy(label: String): Float = when (label) {
        "4" -> 1f
        "0", "." -> -1f
        else -> 0f
    }

    /**
     * How far lower (reference px) a symbols-page glyph is drawn than the cap-centred baseline puts
     * it: whole-pixel moves onto Gboard's ink, measured like [symbolsGlyphDx] (the key font's ¢ sits low).
     * r10 symbols, both themes: "4" and the row-2 "/" a pixel lower (34-55% closer to Gboard's ink;
     * the URL field's bottom-row "/" is a bottom symbol, [bottomSymbolShiftDy]).
     */
    fun glyphDy(label: String): Float = when (label) {
        "@", "(", ")", "~", "°", "§", "™", "4", "/" -> 1f
        "®" -> 2f
        "\"" -> -1f
        "¢" -> CENT_DY
        else -> 0f
    }

    /**
     * The shift tables above (and the vector ';') were measured with the bundled Frog Key Sans against
     * Gboard, which draws with Google Sans Text: on a device that has that face ([fittedFace] false)
     * the keys draw Gboard's own glyphs, which need no correcting. Letters take [letterGlyphDx] only on
     * the letters page, symbols [symbolsGlyphDx] only on the two symbols pages ([page] is the layout's
     * name), the pads [padGlyphDx].
     */
    fun glyphShiftDx(label: String, page: String, pad: Boolean, fittedFace: Boolean, phone: Boolean = false): Float = when {
        !fittedFace -> 0f
        pad -> if (page == PAD_PAGE) padGlyphDx(label, phone) else 0f
        page == "symbols" || page == "more" -> symbolsGlyphDx(label)
        page == "letters" -> letterGlyphDx(label)
        else -> 0f
    }

    /** [glyphDy] where it was measured: the symbols pages, drawn with the bundled face. */
    fun glyphShiftDy(label: String, page: String, fittedFace: Boolean): Float =
        if (fittedFace && (page == "symbols" || page == "more")) glyphDy(label) else 0f

    /** [padGlyphDy] where it was measured: the number and phone pads ([PAD_PAGE]), drawn with the bundled face. */
    fun padGlyphShiftDy(label: String, page: String, fittedFace: Boolean): Float =
        if (fittedFace && page == PAD_PAGE) padGlyphDy(label) else 0f

    /** The number and phone pads' layout name (the phone pad's second page has its own). */
    const val PAD_PAGE = "numbers"

    /**
     * How far lower (reference px) the number and phone pads ([PAD_PAGE]) draw Delete's and Enter's vector
     * glyphs than their face centre: Delete half a pixel higher, Enter half a pixel lower (r11
     * rest_number and rest_phone, both themes: a fractional fit takes Delete's SAD 29320 -> 19267 and
     * Enter's check 10149 -> 4970, both with no horizontal move). The letters page's Delete and Enter
     * already sit on Gboard's; other pages take 0. Vectors, so whatever the face.
     */
    fun padGlyphNudgeDy(type: KeyType, page: String): Float = if (page != PAD_PAGE) 0f else when (type) {
        KeyType.DELETE -> -0.5f
        KeyType.ENTER -> 0.5f
        else -> 0f
    }

    /**
     * How far lower (reference px) the lower-case "i"'s dot is drawn than the bundled face puts it, its
     * stem staying: Gboard's dot sits a pixel lower (r11 rest_text, rest_url, rest_password, rest_email
     * and rest_search, box 794-820 x 1686-1708: SAD 3079 -> 1161 light, 2398 -> 968 dark; the "j"'s dot
     * and every corner hint, the 8 beside it too, are already at 0). Docked, bundled face only.
     */
    fun tittleDy(label: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.DOCKED && label == "i") 1f else 0f

    /**
     * Where [tittleDy]'s dot is cut from the stem: this many reference px above the x-height, in the
     * middle of the 9 px between them (the dot ends 1705.7 moved, the stem starts 1714 on r11).
     */
    const val TITTLE_CUT = 4f

    /**
     * The phone pad's letter group drawn this far right of [padCaptionX] (reference px): "TUV" a pixel left
     * (r10 rest_phone, both themes: the box at x 430-510 the measurement named PQRS is the 8's TUV; 61-63%
     * closer to Gboard's ink).
     */
    fun padCaptionDx(caption: String): Float = if (caption == "TUV") -1f else 0f

    /**
     * How far right (reference px) the password field's number row ([Strip]) draws digit [index]
     * ("1".."9", then "0"), which it otherwise centres by advance: whole-pixel moves onto Gboard's ink
     * (r10 rest_password, both themes; difference from Gboard's ink "1" 29121 -> 9409, "4" 33681 ->
     * 10425, "5" 30810 -> 15384, "6" 78869 -> 52807, "8" 57608 -> 19726, "0" 31379 -> 11629 light).
     * The "7" would gain only 15% a pixel left and stays. Docked in the bundled face only
     * ([numberRowShifts]), where it was measured.
     */
    fun numberRowDx(index: Int): Float = when (index) {
        0, 3, 4, 9 -> -1f
        5, 7 -> -2f
        else -> 0f
    }

    /** ...and how far lower: the "4" a pixel (with [numberRowDx], 33681 -> 10425 light, 30441 -> 11025 dark). */
    fun numberRowDy(index: Int): Float = if (index == 3) 1f else 0f

    /** Whether the number row takes [numberRowDx] and [numberRowDy]: the bundled face on the docked keyboard. */
    fun numberRowShifts(fittedFace: Boolean, area: KeyArea): Boolean = fittedFace && area == KeyArea.DOCKED

    /**
     * How far below the cap-centred line (the digits' baseline less half the [cap]) the number row's
     * vector digits ([VectorDigits.numberRowGlyphFor]) are centred: as far from the text digits'
     * baseline as on the symbols keys, whose baseline sits [CAP_DY] above the cap-centred one
     * (reference px of a [cap] / 50 scale, the vectors' own).
     */
    fun numberRowVectorDy(cap: Float): Float = -CAP_DY * cap / VectorDigits.SYMBOLS_CAP

    /** Whether ';' is drawn as [KeyGlyphs.Glyph.SEMICOLON], only in place of the bundled face's curled one. */
    fun vectorSemicolon(pad: Boolean, fittedFace: Boolean): Boolean = fittedFace && !pad

    /** Whether "=" is drawn as [KeyGlyphs.Glyph.EQUALS], only in place of the bundled face's narrower one (not on the pads). */
    fun vectorEquals(pad: Boolean, fittedFace: Boolean): Boolean = fittedFace && !pad

    /** [KeyGlyphs.Glyph.EQUALS]' outline on dark: Gboard's dark bars are 0.35 px thicker and wider than its light ones (r10 symbols2). */
    const val EQUALS_DARK_WEIGHT = 0.25f

    /** Gboard's bottom-row @ / < > sit this much left of the key centre (their advance is centred there). */
    const val BOTTOM_SYMBOL_DX = -1.25f

    /** Gboard's bottom-row < and > sit this much lower than a cap-centred glyph would. */
    const val ANGLE_BRACKET_DY = 2.5f

    /**
     * How far lower (reference px) a bottom-row symbol is drawn than its rule puts it, in the bundled
     * face on the docked keyboard (the only one measured): the URL field's "/" a pixel higher (r10
     * rest_url, both themes: a pixel up, its difference from Gboard's ink falls 4854 -> 922 light,
     * 4905 -> 947 dark). The URL field's symbols page draws the same "/" on the same key face and takes
     * it too, as Gboard draws its bottom-row keys identically on both pages.
     */
    fun bottomSymbolShiftDy(label: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.DOCKED && label == "/") -1f else 0f

    /**
     * ...and how far right: symbols page 2's "<" a pixel (r10 symbols2, both themes: 61-63% closer to
     * Gboard's ink); its ">" stays.
     */
    fun bottomSymbolShiftDx(label: String, area: KeyArea, fittedFace: Boolean): Float =
        if (fittedFace && area == KeyArea.DOCKED && label == "<") 1f else 0f

    /** © is drawn at the size and height of the font's raised ® (Gboard: 33 px tall, top at cap height). */
    const val COPYRIGHT_MIN_SCALE = 0.5f

    /** ...and this much larger than ® (Gboard draws both 34 px tall at the r04 captures' size). */
    const val COPYRIGHT_GROW = 1f

    /**
     * Where © is drawn, below the key's (or preview bubble's) centre: the cap-centred baseline moved by
     * [rise] (a fraction of [letterSize], the face's measured shift). The bundled face's © sits above
     * cap height, so the preview uses this too, at its own scale, instead of the plain cap rule.
     */
    fun copyrightBaseline(letterCap: Float, letterSize: Float, rise: Float): Float = letterCap / 2f + rise * letterSize

    /**
     * How much wider (reference px) the vector glyphs that stand in for font glyphs are outlined:
     * Gboard draws ",", "✓", "π" and "∆" as text, which renders heavier light on dark than a path
     * does (at one weight, Frog's dark ✓ had 0.88x the ink of Gboard's, its light one 0.95x).
     */
    fun textGlyphWeight(glyph: KeyGlyphs.Glyph, dark: Boolean): Float = when (glyph) {
        KeyGlyphs.Glyph.COMMA -> if (dark) 0.4f else 0.15f
        // The bottom row's period: Gboard's dark one is 8 x 8 px against its light 7 x 7 (r07c: Frog's
        // dark one had 0.958x its ink, the light one 1.03x).
        KeyGlyphs.Glyph.PERIOD -> if (dark) 0.15f else 0f
        KeyGlyphs.Glyph.PAD_COMMA -> if (dark) 0.35f else 0f
        // The underscore on dark is drawn taller instead ([underscoreScaleY]).
        KeyGlyphs.Glyph.PAD_DASH -> if (dark) 0.3f else 0f
        // Grown all round, its flat ends too ([KeyGlyphs.CheckMark.points]): fitted to r14c symbols2.
        KeyGlyphs.Glyph.CHECK -> if (dark) 0.5f else 0.2f
        KeyGlyphs.Glyph.SEMICOLON -> if (dark) 0.3f else 0f
        KeyGlyphs.Glyph.PI -> if (dark) 0.3f else 0f
        KeyGlyphs.Glyph.DELTA -> if (dark) 0.2f else 0f
        KeyGlyphs.Glyph.MORE_SYMBOLS_LABEL -> if (dark) 0.1f else 0f
        KeyGlyphs.Glyph.EURO -> if (dark) 0.25f else 0f
        KeyGlyphs.Glyph.DIGIT_2 -> if (dark) 0.4f else 0f
        KeyGlyphs.Glyph.DIGIT_6, KeyGlyphs.Glyph.DIGIT_7, KeyGlyphs.Glyph.DIGIT_9 -> if (dark) 0.35f else 0f
        // The pads' at their 1.3x: 0.3, 0.2, 0.35 and 0.3 px fitted at 50 px caps.
        KeyGlyphs.Glyph.PAD_DIGIT_2 -> if (dark) 0.39f else 0f
        KeyGlyphs.Glyph.PAD_DIGIT_6 -> if (dark) 0.26f else 0f
        KeyGlyphs.Glyph.PAD_DIGIT_7 -> if (dark) 0.455f else 0f
        KeyGlyphs.Glyph.PAD_DIGIT_9 -> if (dark) 0.39f else 0f
        KeyGlyphs.Glyph.EQUALS -> if (dark) EQUALS_DARK_WEIGHT else 0f
        else -> 0f
    }

    /**
     * The symbols page's underscore ([KeyGlyphs.Glyph.UNDERSCORE]) is drawn this much right of its
     * fitted bar: it sat a pixel left of Gboard's in both themes (r09 symbols: x 361-393 against
     * 362-394).
     */
    const val UNDERSCORE_DX = 1f

    /**
     * ...and on dark this much taller about its centre ([UNDERSCORE_CENTRE_DY] below the key centre),
     * for Gboard's heavier light-on-dark text: outlined 0.2 px instead, the device drew the sub-pixel
     * outline a pixel past the bar on each side with 1.05x Gboard's ink (r09 symbols, dark), where a
     * taller fill draws the same everywhere.
     */
    fun underscoreScaleY(dark: Boolean): Float = if (dark) UNDERSCORE_DARK_SCALE_Y else 1f

    const val UNDERSCORE_DARK_SCALE_Y = 1.04f
    const val UNDERSCORE_CENTRE_DY = 37f

    /** The key font's ¢ sits lower than Gboard's: raised this much more than [CAP_DY]. */
    const val CENT_DY = -0.5f

    /** Phone pad: the digit's ink centre left of the face centre ("1" too, though it has no letters). */
    const val PAD_DIGIT_DX = -22.5f

    /** Phone pad "0", wider than the other digits, sits further left to make room for its "+". */
    const val PAD_ZERO_DX = -26f

    /** Phone pad: centre of the letter group right of the face centre. */
    const val PAD_CAPTION_DX = 63.3f

    /** Phone pad letter groups' cap height (a little under the 29 px "Pause"/"Wait" captions). */
    const val PAD_CAPTION_CAP = 28f

    /** Phone pad letter groups are tracked out (em) and sit 1 px above a cap-centred baseline. */
    const val PAD_CAPTION_SPACING = 0.03f
    const val PAD_CAPTION_DY = -1f

    /**
     * Extra advance (reference px) after the letter at [index] of a phone pad letter group, on top of
     * [PAD_CAPTION_SPACING]: Gboard's face sets "GH" and "RS" 2 px apart further and "EF" 2 px closer
     * than Frog Key Sans does (r07c rest_phone, both themes). Each pair's 2 px moves the group a pixel
     * the other way, so every letter of GHI, DEF and PQRS lands within a pixel of Gboard's (the groups
     * were 2-3 px off in width).
     */
    fun padCaptionExtra(caption: CharSequence, index: Int): Float {
        if (index + 1 >= caption.length) return 0f
        val a = caption[index]
        val b = caption[index + 1]
        return when {
            a == 'G' && b == 'H' -> 2f
            a == 'R' && b == 'S' -> 2f
            a == 'E' && b == 'F' -> -2f
            else -> 0f
        }
    }

    /**
     * Where the bundled face's pad "1" is cut on the left, as a fraction of the text size from the
     * glyph's (whole-pixel) origin, or null for no cut. Gboard's "1" has a shorter flag with an upright
     * end: Frog Key Sans's flag tip reached 1.7 px further left (r07c rest_phone and rest_number: 23 px
     * wide against 21, from x 105.3 to Gboard's 107), and cut here its ink box is Gboard's. The cut
     * takes 0.7% of the digit's ink.
     */
    fun padLeftClip(label: String, pad: Boolean, fittedFace: Boolean): Float? =
        if (pad && fittedFace && label == "1") PAD_ONE_CLIP else null

    const val PAD_ONE_CLIP = 0.044f

    /**
     * The phone pad's "* #": the * is drawn a pixel further right than the fitted label puts it (r07c
     * rest_phone, both themes: * x 101-120 against Gboard's 102-121), the # a pixel further left (r10
     * rest_phone, both themes: 32-37% closer to Gboard's ink). Two pixels less after the * narrow the
     * label by two, half each side, so [PAD_SYMBOLS_DX] recentres it with no shift of its own.
     */
    fun padSymbolsExtra(label: CharSequence, index: Int): Float =
        if (label[index] == '*' && index + 1 < label.length) -2f else 0f

    const val PAD_SYMBOLS_DX = 0f

    /** ...and both a pixel higher than the fit puts them (reference px; r10 rest_phone: * 64-66%, # 32-37% closer). */
    const val PAD_SYMBOLS_DY = -1f

    /**
     * The "+" beside the phone pad's 0, in the digit's colour: 25 x 25 px of ink (its outline's
     * height), its centre 4.5 px below the face centre.
     */
    const val PAD_PLUS_HEIGHT = 25.5f
    const val PAD_PLUS_DY = 4.5f

    /** Where a phone-pad digit's ink is centred, for a face centred at [faceCenterX]. */
    fun padDigitX(faceCenterX: Float, digit: String, unit: Float): Float =
        faceCenterX + (if (digit == "0") PAD_ZERO_DX else PAD_DIGIT_DX) * unit

    /**
     * How far right (reference px) of [padDigitX] the phone pad draws a vector digit ([VectorDigits]).
     * Their ink centres sat off Gboard's by the same amount in r14c, r15c and r16c rest_phone (light /
     * dark): the 2 0.67 / 0.62 px left, the 6 0.30 / 0.33 right, the 7 0.41 / 0.40 left and the 9
     * 0.75 / 0.70 right. Vectors are not snapped to whole pixels, so each moves by its offset in
     * quarter pixels, as far as every edge of the digit stays as close to Gboard's or closer at
     * thresholds 30, 60 and 100 in both themes with the same ink (Robolectric render): the 2 half a
     * pixel, the 6, 7 and 9 a quarter (a quarter more widened an edge of the 2, 7 and 9 a pixel). The
     * number pad draws the same vectors within 0.22 px of Gboard's centres and keeps them.
     */
    fun phoneVectorDigitDx(glyph: KeyGlyphs.Glyph): Float = when (glyph) {
        KeyGlyphs.Glyph.PAD_DIGIT_2 -> 0.5f
        KeyGlyphs.Glyph.PAD_DIGIT_6 -> -0.25f
        KeyGlyphs.Glyph.PAD_DIGIT_7 -> 0.25f
        KeyGlyphs.Glyph.PAD_DIGIT_9 -> -0.25f
        else -> 0f
    }

    /** Where a phone-pad letter group is centred, for a face centred at [faceCenterX]. */
    fun padCaptionX(faceCenterX: Float, unit: Float): Float = faceCenterX + PAD_CAPTION_DX * unit

    /**
     * Gboard's ink box for a page-switch label, or null when this label is not one Gboard draws (a
     * "123" or another script's letters keep the plain modifier size). [bottomRow]: the key sits on the
     * bottom row (?123 is drawn tighter and higher there than in the third row of symbols page 2);
     * [ownModeKey]: ?123 sits on a mode key of its own (see [ownModeKey]), where Gboard 15.1 draws the
     * bottom row's ?123 larger, in both its themes; [area]: the one-handed keyboard and the floating
     * card draw the bottom row's page keys at sizes of their own; [fresh]: the docked keyboard's own
     * mode key draws ?123 at [SYMBOLS_KEY_FRESH] on the first input view of the process ([FirstInputView]).
     */
    fun modifierBox(
        type: KeyType, label: String, bottomRow: Boolean, ownModeKey: Boolean = true, area: KeyArea = KeyArea.DOCKED,
        fresh: Boolean = false,
    ): LabelBox? = when {
        type == KeyType.TO_SYMBOLS && label == "?123" -> when {
            !bottomRow -> SYMBOLS_KEY_ROW3
            area == KeyArea.FLOATING -> if (ownModeKey) FLOATING_SYMBOLS_KEY else FLOATING_SYMBOLS_KEY_ON_FUNCTION
            area == KeyArea.ONE_HANDED -> if (ownModeKey) ONE_HANDED_SYMBOLS_KEY else ONE_HANDED_SYMBOLS_KEY_ON_FUNCTION
            ownModeKey -> if (fresh) SYMBOLS_KEY_FRESH else SYMBOLS_KEY
            else -> SYMBOLS_KEY_ON_FUNCTION
        }
        type == KeyType.TO_LETTERS && label == "ABC" -> when {
            !bottomRow -> LETTERS_KEY
            area == KeyArea.FLOATING -> FLOATING_LETTERS_KEY
            area == KeyArea.ONE_HANDED -> ONE_HANDED_LETTERS_KEY
            else -> LETTERS_KEY
        }
        type == KeyType.TO_MORE_SYMBOLS && label == "=\\<" -> MORE_SYMBOLS_KEY
        else -> null
    }

    /**
     * Whether ?123 takes [SYMBOLS_KEY]: the theme gives it a mode-key fill of its own ([modeKey] unlike
     * [specialKey]: Clean and Dynamic Color, Gboard's #151B2C on #C0C6DC), in light and dark alike.
     * Themes that draw ?123 on their function key keep their measured [SYMBOLS_KEY_ON_FUNCTION].
     */
    fun ownModeKey(modeKey: Int, specialKey: Int): Boolean = modeKey != specialKey

    /*
     * Boxes below are what the fitter is asked for. Where that differs from Gboard's measured ink, the
     * glyphs drawn at key size (hinted, with their anti-aliased fringe) come out that much smaller:
     * measured on Robolectric's native renderer, which matched the r02 device captures pixel for pixel.
     */

    /**
     * ?123 on the bottom row: Gboard 15.1's is 90 x 34 px of ink (#151B2C on the #C0C6DC key), its
     * centre 0.5 px right of the key centre's pixel (r05: x 41-130, y 2169-2202); drawn 90 x 34 with
     * the same ink. That is its size in both themes on every input view but the first one a process
     * builds, which draws it smaller ([SYMBOLS_KEY_FRESH]).
     */
    val SYMBOLS_KEY = LabelBox(90.5f, 34f, dx = 0.25f, dy = -1f)

    /**
     * ?123 on the bottom row of the first input view a process builds ([FirstInputView]), in both
     * themes: Gboard draws it there at an older 86 x 33 px with 0.913x the ink (r13c and r16c light
     * scenes: x 43-128, y 2170-2202, glyphs at 43-60, 66-77, 85-104, 109-128; ink 155.0k against
     * 169.8k), and at [SYMBOLS_KEY] on every input view built after it in the same process. Its
     * glyphs are about 0.955x the 15.1 label's in both directions, so it is asked a little under 33 px
     * tall: at 32.8 the bundled face's ink box is Gboard's (the top row's fringe 44 against Gboard's
     * 70 of 172), with 0.931x the normal label's ink (Gboard 0.913x; 33 px gave 0.941x, 32.5 px 0.914x
     * but a pixel short at the top), "1" at 66-77 as Gboard's, and "?", "2" and "3" a pixel off on one
     * edge each (43-61, 85-103, 108-128). Drawn as a whole label,
     * not glyph by glyph ([symbolsKeyPens]): the 15.1 label's pull of "123" a pixel left does not hold
     * here, where Gboard's "1" and "3" start a pixel right of its 15.1 ones. Any dx from -0.75 to
     * -0.125 draws the same pixels on Robolectric's renderer, the ink box centred on the key's face
     * (x 13-158) as Gboard's is; -0.25 keeps the asked centre within half a pixel of [SYMBOLS_KEY]'s.
     */
    val SYMBOLS_KEY_FRESH = LabelBox(86f, 32.8f, dx = -0.25f, dy = -0.5f)

    /** The page key's label Gboard draws as ?123. */
    const val SYMBOLS_LABEL = "?123"

    /**
     * Whether the bottom row's ?123 is drawn glyph by glyph ([symbolsKeyExtra]): on the docked
     * keyboard's own mode key ([SYMBOLS_KEY]), the one measured; a function key's ?123, symbols page
     * 2's third-row one, the one-handed and floating ones and a [fresh] keyboard's
     * ([SYMBOLS_KEY_FRESH]) keep the whole label.
     */
    fun symbolsKeyPens(ownModeKey: Boolean, area: KeyArea, fresh: Boolean = false): Boolean =
        ownModeKey && area == KeyArea.DOCKED && !fresh

    /**
     * Extra advance (reference px) after the character at [index] of the bottom row's ?123, with
     * [SYMBOLS_KEY_PENS_DX] recentring it: its "?" stays where the fitted label puts it and "123" is
     * drawn a pixel further left. Gboard's "?" is at x 41-60 like Frog's, its "1", "2" and "3" a pixel
     * left of Frog's (r10 rest_text, shift, capslock, rest_url, rest_password, lang_globe and
     * panel_resize, both themes: 65-77, 85-105, 109-130 against 66-78, 86-105, 110-131).
     */
    fun symbolsKeyExtra(label: CharSequence, index: Int): Float =
        if (label[index] == '?' && index + 1 < label.length) -1f else 0f

    const val SYMBOLS_KEY_PENS_DX = -0.5f

    /**
     * The glyph-by-glyph drawing ([GlyphPens]) of a fitted page-key label, or null to draw it as one run
     * of text: the docked bottom row's ABC ([LETTERS_KEY_PENS]) and symbols page 2's third-row ?123
     * ([SYMBOLS_KEY_ROW3_PENS] on a [dark] keyboard, [SYMBOLS_KEY_ROW3_LIGHT_PENS] on a light one, as its
     * fit differs per theme), in the bundled face ([fittedFace]) where they were measured. The bottom
     * row's ?123 has its own pens ([symbolsKeyPens]); floating, one-handed and Gboard's own face keep the
     * whole label.
     */
    fun modifierPens(type: KeyType, label: String, bottomRow: Boolean, area: KeyArea, fittedFace: Boolean, dark: Boolean): GlyphPens? = when {
        !fittedFace || area != KeyArea.DOCKED -> null
        type == KeyType.TO_LETTERS && label == "ABC" && bottomRow -> LETTERS_KEY_PENS
        type == KeyType.TO_SYMBOLS && label == SYMBOLS_LABEL && !bottomRow -> if (dark) SYMBOLS_KEY_ROW3_PENS else SYMBOLS_KEY_ROW3_LIGHT_PENS
        else -> null
    }

    /**
     * ABC on the docked bottom row ([LETTERS_KEY]), glyph by glyph. Gboard's is the same in both themes
     * (#151B2C on the #C0C6DC key; r17c symbols and symbols2: A x 41-69, B 74-97, C 101-128, y
     * 2169-2202, ink 61.2k, 75.7k, 59.4k), where the whole fitted label drew A 41-70, B 73-96 and C
     * 99-128 with 1.034x, 1.012x and 0.997x the ink, and the judges' sum over the key (no threshold)
     * came to 1.05x Gboard's. Each glyph keeps its place in the fit: A 0.967 as wide about its left
     * edge, B 1.027 as wide about its left edge (its bowls reach Gboard's right edge) and C 28/30 as
     * wide about its right edge, each with its own outline, B none (Robolectric render: every edge on
     * Gboard's, y unchanged, ink 0.996x, 0.985x and 0.982x, the key's sum 1.015x).
     */
    val LETTERS_KEY_PENS = GlyphPens(
        extra = floatArrayOf(0f, 0f, 0f),
        scaleX = floatArrayOf(0.967f, 1.027f, 0.933f),
        anchorRight = booleanArrayOf(false, false, true),
        stroke = floatArrayOf(0.25f, 0f, 0.5f),
    )

    /**
     * Symbols page 2's third-row ?123 ([SYMBOLS_KEY_ROW3]) on a dark keyboard, glyph by glyph. Gboard's
     * (r17c symbols2, dark): ? x 38-57, 1 62-76, 2 86-109, 3 112-133, y 2017-2050, ink 37.5k, 35.7k,
     * 56.0k, 57.1k; the whole fitted label drew ? 38-57 with 1.08x its ink, 1 64-77, 2 85-105 and 3
     * 112-133 (IoU at threshold 60: 0.82, 0.51, 0.63, 0.81). Here "1" is two pixels further left, "2"
     * 1.14 as wide about its left edge and a pixel lower (its foot on Gboard's), and each glyph has
     * its own outline: "?" lighter, "2" lighter for its width (Robolectric render: every box within a
     * pixel, ink 1.00x, 1.00x, 1.01x and 0.99x, IoU 0.84, 0.90, 0.86, 0.81).
     */
    val SYMBOLS_KEY_ROW3_PENS = GlyphPens(
        extra = floatArrayOf(-2f, 2f, 0f, 0f),
        scaleX = floatArrayOf(1f, 1f, 1.14f, 1f),
        anchorRight = booleanArrayOf(false, false, false, false),
        stroke = floatArrayOf(0.5f, 1.07f, 0.27f, 0.85f),
        dy = floatArrayOf(0f, 0f, 1f, 0f),
    )

    /**
     * ...and on a light one, whose fit (outlined [SYMBOLS_KEY_ROW3]'s lightStroke) is a little smaller:
     * Gboard's ? x 38-57, 1 62-76, 2 86-109, 3 112-133, y 2017-2050, ink 37.9k, 36.0k, 56.5k, 57.6k;
     * the whole label drew ? 38-57 with 1.08x its ink, 1 64-77, 2 86-106 and 3 113-133 (IoU 0.80,
     * 0.59, 0.67, 0.71). "1" a pixel further left, "2" as on dark, "3" 1.03 as wide about its right
     * edge (Robolectric render: every box within a pixel, ink 1.00x, 1.00x, 1.00x and 1.00x, IoU 0.81,
     * 0.90, 0.83, 0.82).
     */
    val SYMBOLS_KEY_ROW3_LIGHT_PENS = GlyphPens(
        extra = floatArrayOf(-1f, 1f, 0f, 0f),
        scaleX = floatArrayOf(1f, 1f, 1.14f, 1.03f),
        anchorRight = booleanArrayOf(false, false, false, true),
        stroke = floatArrayOf(0.83f, 1.28f, 0.48f, 1.03f),
        dy = floatArrayOf(0f, 0f, 1f, 0f),
    )

    /**
     * ?123 on a theme's function key (themes without a mode-key fill of their own, light or dark): the
     * 86 x 33 px an older Gboard drew, half a pixel lower; no 15.1 capture of these themes moves it.
     */
    val SYMBOLS_KEY_ON_FUNCTION = LabelBox(86f, 33f, dx = 0.25f, dy = -0.5f)

    /**
     * The floating card's ?123: Gboard's is 64 x 25 px (0.71 of the docked box across, 0.74 down, a
     * pixel higher), where the card's 0.7 scale ([FloatingGeometry.LABEL_SCALE]) of [SYMBOLS_KEY] draws
     * 62 x 24; asked this much larger in the card's own reference pixels.
     */
    val FLOATING_SYMBOLS_KEY = LabelBox(92.5f, 35.5f, dx = -0.25f, dy = -1.75f)

    /** The floating card's ABC: [LETTERS_KEY] grown like [FLOATING_SYMBOLS_KEY] (Gboard's was not captured floating). */
    val FLOATING_LETTERS_KEY = LabelBox(92f, 36f, stroke = 0.3f, dx = -1f, dy = -2f)

    /**
     * The one-handed keyboard's ?123: Gboard's is 78 x 30 px (0.87 of the docked box), where the
     * narrowed layout's letter scale (0.92, [OneHandedGeometry.LAYOUT_WIDTH_FRACTION]) of [SYMBOLS_KEY]
     * draws 83 x 31; asked in the narrowed layout's reference pixels. Asked 33 px tall it was Gboard's
     * box with 1.066x its ink (r09 panel_onehanded, both themes); a pixel shorter, the spacing keeps
     * its width and the ink is Gboard's (0.996x), its baseline a pixel higher.
     */
    val ONE_HANDED_SYMBOLS_KEY = LabelBox(85f, 32f, dx = -0.25f, dy = -1.25f)

    /** The one-handed ABC: [LETTERS_KEY] shrunk like [ONE_HANDED_SYMBOLS_KEY] (Gboard's was not captured one-handed). */
    val ONE_HANDED_LETTERS_KEY = LabelBox(83.5f, 32.5f, stroke = 0.3f, dx = -1f, dy = -1.25f)

    /**
     * ?123 on a function key floating and one-handed: each area's box in the proportion of
     * [SYMBOLS_KEY_ON_FUNCTION] to [SYMBOLS_KEY] (only Clean's were captured there).
     */
    val FLOATING_SYMBOLS_KEY_ON_FUNCTION = onFunction(FLOATING_SYMBOLS_KEY)
    val ONE_HANDED_SYMBOLS_KEY_ON_FUNCTION = onFunction(ONE_HANDED_SYMBOLS_KEY)

    private fun onFunction(box: LabelBox) = LabelBox(
        box.width * SYMBOLS_KEY_ON_FUNCTION.width / SYMBOLS_KEY.width,
        box.height * SYMBOLS_KEY_ON_FUNCTION.height / SYMBOLS_KEY.height,
        box.stroke, box.dx, box.dy,
    )

    /**
     * The function keys' vector glyphs (Shift, Delete, emoji, Enter, the pads' space) against the letters'
     * scale; the globe, not measured off the docked keyboard, keeps the letters'.
     * Docked they share it. On the floating card Gboard draws them at 0.60 of their docked size (Shift
     * 41 x 39 px against 68 x 65, Delete 46 x 37 against 76 x 60, emoji 36 x 37 against 60 x 60, Enter
     * 35 x 22 against 57 x 36) and its letters at [FloatingGeometry.LABEL_SCALE]; one-handed at 0.87
     * (Shift 60 x 56, Delete 66 x 52, emoji 53 x 52, Enter 51 x 32) and its letters at
     * [OneHandedGeometry.LAYOUT_WIDTH_FRACTION].
     */
    fun functionGlyphScale(area: KeyArea): Float = when (area) {
        KeyArea.DOCKED -> 1f
        KeyArea.ONE_HANDED -> ONE_HANDED_FUNCTION_GLYPH_SCALE / OneHandedGeometry.LAYOUT_WIDTH_FRACTION
        KeyArea.FLOATING -> FLOATING_FUNCTION_GLYPH_SCALE / FloatingGeometry.LABEL_SCALE
    }

    /** The floating card's and the one-handed keyboard's function glyphs, as a fraction of their docked size. */
    const val FLOATING_FUNCTION_GLYPH_SCALE = 0.6f
    const val ONE_HANDED_FUNCTION_GLYPH_SCALE = 0.87f

    /**
     * ?123 in the third row of symbols page 2: Gboard's is 97 x 35 px and heavier (ink 1.18x the bottom
     * row's), in light as in dark, where the bundled face renders lighter on a light key (r06: 0.97x
     * of Gboard's ink in light at the dark outline).
     */
    val SYMBOLS_KEY_ROW3 = LabelBox(97f, 34f, stroke = 0.85f, dx = -0.5f, dy = -0.5f, lightStroke = 1.15f)

    /** ABC on the bottom row: Gboard's is 88 x 34 px on the #C0C6DC key (drawn 88 x 34), a little heavier than the face. */
    val LETTERS_KEY = LabelBox(89f, 34.5f, stroke = 0.3f, dx = -1f, dy = -1.25f)

    /**
     * =\< is drawn larger than the other page keys: 73 x 37 px, a pixel right of and 2 px above the key
     * centre (Gboard sets its "=" and "<" higher than a centred box puts them; best unaligned IoU).
     */
    val MORE_SYMBOLS_KEY = LabelBox(73f, 37f, dx = 1f, dy = -2f)

    /** The 12/34 key's two lines, their digits spaced apart (Gboard: 51 x 69 px of ink in all). */
    val NUM_KEY_TOP = LabelBox(50f, 29f, stroke = 1f, dx = 0.5f, dy = -19.5f)
    val NUM_KEY_BOTTOM = LabelBox(51f, 30f, stroke = 1f, dy = 20f)

    /** The phone pad's "* #" key: Gboard's is 75 x 41 px (drawn 76 x 40-42), a little heavier than the face. */
    val PAD_SYMBOLS_KEY = LabelBox(77f, 42f, stroke = 0.2f, dy = -0.5f)
}

/**
 * How a label fitted to a [LabelBox] is drawn glyph by glyph ([KeyLabels.layoutPens]): [extra] reference
 * px after each glyph on top of the fit's letter spacing, the run then moved [dx] reference px; each
 * glyph [scaleX] times as wide as the face draws it, about its ink's left edge or, where [anchorRight],
 * its right edge, outlined [stroke] reference px in place of the box's outline and drawn [dy] reference
 * px lower. One entry per character of the label.
 */
class GlyphPens(
    val extra: FloatArray,
    val dx: Float = 0f,
    val scaleX: FloatArray,
    val anchorRight: BooleanArray,
    val stroke: FloatArray,
    val dy: FloatArray = FloatArray(extra.size),
) {
    /** How many glyphs the label has. */
    val size: Int get() = extra.size

    /** [extra] after glyph [index] of [label], as [KeyLabels.layoutPens] takes it. */
    @Suppress("UNUSED_PARAMETER")
    fun extraAfter(label: CharSequence, index: Int): Float = extra[index]

    /**
     * How far right (px) glyph [index] is drawn so that, scaled by [scaleX], it keeps the ink edge it
     * is anchored at: its ink runs [inkLeft]..[inkRight] px from its origin at full width.
     */
    fun anchorDx(index: Int, inkLeft: Float, inkRight: Float): Float =
        (1f - scaleX[index]) * if (anchorRight[index]) inkRight else inkLeft
}

/** Which keyboard the keys belong to: full width, one-handed ([OneHandedGeometry]) or the floating card ([FloatingGeometry]). */
enum class KeyArea { DOCKED, ONE_HANDED, FLOATING }

/**
 * A label's ink box to reach, in reference pixels: [width] x [height] with its centre [dx], [dy] from
 * the key centre; [stroke] outlines the glyphs (reference pixels wide) for labels Gboard draws
 * heavier than the face.
 */
class LabelBox(
    val width: Float, val height: Float, val stroke: Float = 0f, val dx: Float = 0f, val dy: Float = 0f,
    val lightStroke: Float = stroke,
) {
    /** This box with the outline the theme draws it with: [lightStroke] on a light keyboard, [stroke] on a dark one. */
    fun forTheme(dark: Boolean): LabelBox =
        if (dark || lightStroke == stroke) this else LabelBox(width, height, lightStroke, dx, dy)
}

/**
 * How to draw a label so its ink fills a [LabelBox]: [textSize] gives the height, [letterSpacing] (em)
 * then the width, [stroke] (px, 0 = fill only) the weight, and the label is drawn at (key centre x +
 * [dx], key centre y + [baselineDy]) so its ink, not its advance, lands in place.
 */
class LabelFit(val textSize: Float, val letterSpacing: Float, val dx: Float, val baselineDy: Float, val stroke: Float = 0f)

/**
 * Fits labels to measured ink boxes (pure maths; the view measures the bounds with Paint).
 *
 * Android's letter spacing adds `letterSpacing * textSize` to every glyph's advance, half before and
 * half after it, so the ink grows by one spacing per gap and its centre keeps its offset from the
 * centre of the advance. An outline w wide grows the ink by w, half on each side.
 */
object LabelFitter {
    /**
     * [left]..[bottom]: the label's ink bounds relative to its origin (baseline, y down) and [advance]
     * its width, measured at [refSize] with no letter spacing; [glyphs] is its character count.
     * [targetWidth] and [targetHeight] are the ink box to reach. Ink that cannot be measured (blank
     * label) keeps [refSize].
     */
    fun fit(
        left: Float, top: Float, right: Float, bottom: Float, advance: Float, refSize: Float,
        glyphs: Int, targetWidth: Float, targetHeight: Float,
    ): LabelFit {
        val h = bottom - top
        if (h <= 0f || right <= left || refSize <= 0f) return LabelFit(refSize, 0f, 0f, 0f)
        val k = targetHeight / h
        val size = refSize * k
        val width = (right - left) * k
        val gaps = glyphs - 1
        val spacing = if (gaps > 0) (targetWidth - width) / gaps / size else 0f
        val dx = -((left + right) / 2f - advance / 2f) * k
        val baselineDy = -(top + bottom) / 2f * k
        return LabelFit(size, spacing, dx, baselineDy)
    }

    /**
     * Whole pixels by which a label's measured bounds (every touched pixel) exceed the ink box the
     * judges threshold: the anti-aliased fringe, half a pixel on each side.
     */
    const val EDGE_FRINGE = 1f

    /**
     * [fit] with its letter spacing corrected so the label's ink, measured at the drawn size as
     * [measuredWidth] bounds (fill only, every touched pixel), reaches [box]'s width.
     */
    fun respace(fit: LabelFit, measuredWidth: Float, box: LabelBox, unit: Float, glyphs: Int): LabelFit {
        val gaps = glyphs - 1
        if (gaps <= 0 || fit.textSize <= 0f || measuredWidth <= 0f) return fit
        val target = box.width * unit - fit.stroke + EDGE_FRINGE
        val spacing = fit.letterSpacing + (target - measuredWidth) / gaps / fit.textSize
        return LabelFit(fit.textSize, spacing, fit.dx, fit.baselineDy, fit.stroke)
    }

    /** [fit] to [box], whose reference pixels are [unit] view pixels each. */
    fun fit(
        left: Float, top: Float, right: Float, bottom: Float, advance: Float, refSize: Float,
        glyphs: Int, box: LabelBox, unit: Float,
    ): LabelFit {
        val stroke = box.stroke * unit
        val f = fit(left, top, right, bottom, advance, refSize, glyphs, box.width * unit - stroke, box.height * unit - stroke)
        return LabelFit(f.textSize, f.letterSpacing, f.dx + box.dx * unit, f.baselineDy + box.dy * unit, stroke)
    }
}

/**
 * Gboard's long-press panel surface: the key colour, corners concentric with the corner cells'
 * selection circles ([panelRadius]: 91 px on the accent panel, 82 px on the punctuation panel at
 * 1080 px, capped to half the panel height, so a one-row panel is a pill) and a selection drawn as a
 * circle as wide as a cell (its shadow and colours: [OverlayStyle]). Glyph lengths are dp at Gboard's
 * 360 dp reference width, scaled like key glyphs.
 */
object MoreKeysStyle {
    /**
     * How much rounder than concentric with the corner cells Gboard draws the panel's corners, in dp
     * ([panelRadius]).
     */
    const val CORNER_EXTRA_DP = 1f / 3f

    /** Cell glyphs: 47 px caps (Gboard's accents are a little smaller than the key's own 50 px letter). */
    const val GLYPH_CAP_DP = 47f / 3f

    /** Multi-character choices (".com") use a smaller size. */
    const val TEXT_CHOICE_SCALE = 0.68f

    /**
     * The panel's corner radius: half a cell plus the panel padding plus [extra] (the corner arc is
     * concentric with the corner cell's selection circle), at most half the panel height. Fitted to
     * Gboard 15.1's corners (r06 accent_e and accent_period, both themes, at 1080 px and 480 dpi): its
     * fill starts 66, 55 and 37 px in from the straight side 3, 7 and 17 px from the top or bottom edge
     * of the "e" panel (120 px cells: a 91 px circle), and 59, 48 and 31 px in on the period panel
     * (102 px cells: 82 px). One fixed radius cannot fit both (the old 81 px was 6 px short on "e").
     */
    fun panelRadius(panelHeight: Float, cellHeight: Float, padding: Float, extra: Float): Float =
        min(cellHeight / 2f + padding + extra, panelHeight / 2f)

    /** The selection circle's diameter: the cell pitch, so neighbouring selections would touch. */
    fun highlightDiameter(cellWidth: Float, cellHeight: Float): Float = min(cellWidth, cellHeight)

    /**
     * Glyphs of the wide punctuation panel (34 dp cells) are drawn this much smaller than the accent
     * panel's (Gboard's period panel: "&" 43 px tall, "?" 42, "'" 13, against 49, 48 and 16 at full size).
     */
    const val WIDE_GLYPH_SCALE = 0.875f

    /**
     * The selected cell's glyph is drawn this much larger (Gboard: a selected "3" or "é" is 37 x 62 px of
     * ink against 29 x 49 unselected).
     */
    const val SELECTED_GLYPH_SCALE = 1.27f

    /** Glyph scale for a cell of a panel whose cells are [wide] (more than five columns). */
    fun glyphScale(wide: Boolean): Float = if (wide) WIDE_GLYPH_SCALE else 1f

    /*
     * The wide (period) panel's glyphs where the bundled key font sets them off Gboard's: measured on
     * the r08 accent_period captures (both themes agree within 0.1 px), reference px at the wide
     * panel's size from the cell centre, larger with the glyph when it is enlarged. The font draws
     * nearly every mark a pixel high, ";" with a curled tail where Gboard's is a straight wedge, and
     * "-", "'" and '"' a pixel short (its quote ticks closer together, its dash 4% light).
     */

    /** How far right of where the font centres it [glyph] is drawn in a wide panel (reference px). */
    fun wideGlyphDx(glyph: String): Float = when (glyph) {
        "&", "(" -> -0.75f
        ";" -> -0.6f
        "@" -> -0.5f
        ":" -> 0.25f
        "%", "+", "#", "!" -> 0.5f
        "?" -> 0.75f
        ")" -> 1.25f
        else -> 0f
    }

    /**
     * How far below where the font sets it [glyph] is drawn in a wide panel (reference px). r10
     * accent_period, both themes: "?" a pixel lower and "/" a pixel higher than before (their ink 69-70%
     * and 55% closer to Gboard's).
     */
    fun wideGlyphDy(glyph: String): Float = when (glyph) {
        "&", "%", "#", "!" -> 1f
        "+", "?" -> 1.25f
        "(", ")" -> 1.5f
        "@" -> 1.75f
        ":", ";" -> 0.5f
        else -> 0f
    }

    /**
     * The marks Gboard's wide panel draws as plain bars ("-", "'" and '"'), as rectangles (left, top,
     * right, bottom; reference px from the cell centre, four per bar) in the light theme; null for a
     * glyph the font draws. Gboard's dash is 18 x 3.8 px, its ticks 4.2 x 12.4 px, the quote's 10.4 px
     * apart (the font's 9.6).
     */
    fun wideBars(glyph: String): FloatArray? = when (glyph) {
        "-" -> DASH_BARS
        "'" -> APOSTROPHE_BARS
        "\"" -> QUOTE_BARS
        else -> null
    }

    private val DASH_BARS = floatArrayOf(-8.9f, 0.45f, 9.1f, 4.25f)
    private val APOSTROPHE_BARS = floatArrayOf(-1.4f, -20.7f, 2.8f, -8.3f)
    private val QUOTE_BARS = floatArrayOf(-7.4f, -20.7f, -3.2f, -8.3f, 3f, -20.7f, 7.2f, -8.3f)

    /** Gboard's dark-theme bars are this much wider and taller (reference px): 18.2 x 4.2 and 4.5 x 12.7. */
    const val WIDE_BAR_DARK_GROW = 0.3f

    /**
     * A wide panel's ";" is the symbols page's fitted wedge ([KeyGlyphs.Glyph.SEMICOLON], at the key's
     * 50 px caps) at the panel's 47 px caps and [WIDE_GLYPH_SCALE], centred on the cell: Gboard's is
     * 11 x 38 px of ink at 242..252 x 2015..2052, the wedge 10.6 x 37.1 px from 242.3 x 2015.5.
     */
    const val WIDE_SEMICOLON_SCALE = 47f / 50f * WIDE_GLYPH_SCALE

    /**
     * Whether cell [i] is drawn enlarged while [selected] is the selection. Gboard keeps the default
     * cell (0) in its selected look once the finger moves on: enlarged, in the selection ink, only
     * without its circle ("è 3 é" with é selected, the "3" navy; [OverlayStyle.cellInk]).
     * With nothing selected ([selected] -1: the finger is past the slide allowance and lifting types
     * nothing) every cell is plain, so the default stays visible.
     */
    fun isEnlarged(i: Int, selected: Int): Boolean = i == selected || (i == 0 && selected > 0)

    /**
     * Whether cell [i] draws its glyph in the selection ink (else the panel ink) while [selected]
     * is the selection, as Gboard does: only the default cell, and only while some cell is selected.
     */
    fun usesAccentInk(i: Int, selected: Int): Boolean = i == 0 && selected >= 0

    /**
     * The panel pops in about the pressed key's top centre ([MoreKeysPanel.pivotX], [MoreKeysPanel.pivotY])
     * in steps counted in drawn frames, not on a time curve ([PopInClock]): [POP_IN_FROM_SCALE] at
     * [POP_IN_FROM_ALPHA] in its first drawn frame, 0.64 at 0.60 in the next, 0.96 at 0.94 in the one
     * after, and full, drawn at rest, from the fourth ([POP_IN_STEPS]). Gboard 15.1 draws these same
     * sizes per drawn frame in every recording whatever the frames' spacing: rec_accent_cursor ("e"
     * held), light panel tops 1511, 1464, 1364, 1350 px at 0, 28, 48 and 89 ms after its first frame
     * (r12), 1511, 1472, 1363, 1351 at 0, 43, 84, 110 ms (r11), 1511, 1471, 1364, 1350 at 0, 37, 73,
     * 96 ms (r10), 1511, 1463, 1363, 1351 at 0, 30, 59, 84 ms (r09); dark widths 259..270, 402..406
     * and 420 px (its tiny first frame too faint to measure). Its second frame is about 0.64 of full
     * whether it comes 28 or 43 ms after the first, so its steps follow drawn frames, not wall time.
     * Alpha per step as measured on the fill (r06): 0.40, 0.6, 0.94, 1. The old 64 ms Bézier on the
     * frame clock, fitted to Gboard's sizes at its irregular frame times, showed 0.43, 0.54, 0.76, 0.98
     * and full at 60 Hz: five stages, two of which Gboard never shows. The scaled panel's selection
     * circle stays on the line to the "e" key's top centre (271, 1671).
     */
    const val POP_IN_FROM_SCALE = 0.43f
    const val POP_IN_FROM_ALPHA = 0.4f

    /** Drawn frames the pop-in takes before the panel is full and drawn at rest (step [POP_IN_STEPS]). */
    const val POP_IN_STEPS = 3

    private val POP_IN_SCALES = floatArrayOf(POP_IN_FROM_SCALE, 0.64f, 0.96f)
    private val POP_IN_ALPHAS = floatArrayOf(POP_IN_FROM_ALPHA, 0.6f, 0.94f)

    /**
     * A step is held at least this long on the frame clock: every frame moves on at 60 Hz (vsyncs 16
     * and 17 ms apart), each step stays two frames at 120 Hz, so it is on screen about as long as
     * Gboard's are at least (its steps came 20 to 43 ms apart).
     */
    const val POP_IN_STEP_MIN_MS = 12L

    /** Full size once this much frame clock has passed since the first drawn frame, whatever was drawn. */
    const val POP_IN_MAX_MS = 150L

    /** The pop-in's first frame time before its first frame is drawn. */
    const val POP_IN_NOT_DRAWN = -1L

    /** What [PopInClock.frame] returns for a frame before the panel's reveal: no panel is drawn yet. */
    const val POP_IN_HIDDEN = -1

    /**
     * A letter's panel is first drawn in the first frame whose vsync is at least this long after its
     * long-press opened it ([PopInClock.reset], [PanelReveal]): one 60 Hz frame later than the next
     * frame, as Gboard draws it. The long-press itself stays at [TouchConfig.LONG_PRESS_MS], and the
     * finger is tracked over the panel, and its lift types the selected choice, from the long-press on.
     * rec_accent_cursor, ms from the first recorded frame with the "e" bubble to the first with >= 150 px
     * of the panel's selection circle ("first") and to >= 90 % of it ("full"), light / dark per round
     * r19c, r20c, r21c, r22c, r22d: Gboard first +332 +330 / +329 +324 / +334 +330 / +360 +326 / +346 +314
     * (median 330), full +359 +350 / +361 +364 / +357 +357 / +383 +346 / +366 +335 (median 358); Frog,
     * drawing in the next frame, first +309 +357 / +316 +318 / +343 +296 / +317 +318 / +294 +309 (median
     * 316.5), full +331 +380 / +337 +352 / +362 +328 / +338 +335 / +327 +331 (median 336): a frame early.
     * Both keep the key's bubble until the frame the panel first shows (no blank frame between them).
     */
    const val PANEL_SHOW_LAG_MS = 16L

    /**
     * Which pop-in step each drawn frame of a panel shows ([popInScale], [popInAlpha]), driven by the
     * frame clock (the frame's vsync time). Step 0 in the first drawn frame, however late it comes
     * after the long-press; then at most one step on per drawn frame, and only in a frame at least
     * [POP_IN_STEP_MIN_MS] after the frame that first showed the step before. A late frame moves one
     * step, never jumps over one, so every step Gboard shows is drawn once (Frog r12 light, on the
     * time curve: 1511, 1498, 1498, 1428, 1350, the small size repeated over a 35 ms stall and the
     * 0.64 step skipped); a frame drawn twice in one vsync, or a clock read behind the step's frame,
     * does not move it. [POP_IN_MAX_MS] after the first frame the panel is full whatever was drawn.
     * Pure and allocation-free: one per overlay, [reset] for each panel shown. Reset with the time the
     * panel was shown, frames before [PANEL_SHOW_LAG_MS] after it show nothing ([POP_IN_HIDDEN]) and the
     * pop-in's first frame is the first at or after it.
     */
    class PopInClock {
        /** The step the last frame showed: 0 until the first frame, [POP_IN_STEPS] at rest. */
        var step = 0
            private set
        private var firstAt = POP_IN_NOT_DRAWN
        private var stepAt = POP_IN_NOT_DRAWN
        /** Frames before this frame time draw no panel ([POP_IN_HIDDEN]). */
        private var notBefore = Long.MIN_VALUE

        /** Whether a frame has drawn the panel (its pop-in's first step or later). */
        val isRevealed: Boolean get() = firstAt != POP_IN_NOT_DRAWN

        /** Starts over for a panel just shown: its next drawn frame is the pop-in's first. */
        fun reset() {
            step = 0
            firstAt = POP_IN_NOT_DRAWN
            stepAt = POP_IN_NOT_DRAWN
            notBefore = Long.MIN_VALUE
        }

        /**
         * Starts over for a panel shown at [shownAt] (ms, the frame clock's base): its pop-in's first
         * frame is the first drawn at or after [shownAt] + [lagMs] ([PANEL_SHOW_LAG_MS]).
         */
        fun reset(shownAt: Long, lagMs: Long = PANEL_SHOW_LAG_MS) {
            reset()
            notBefore = shownAt + lagMs
        }

        /** The step a frame drawn at frame time [now] (ms) shows, or [POP_IN_HIDDEN] before the reveal. */
        fun frame(now: Long): Int {
            if (firstAt == POP_IN_NOT_DRAWN) {
                if (now < notBefore) return POP_IN_HIDDEN
                firstAt = now
                stepAt = now
                step = 0
            } else if (step < POP_IN_STEPS) {
                if (now - firstAt >= POP_IN_MAX_MS) {
                    step = POP_IN_STEPS
                    stepAt = now
                } else if (now - stepAt >= POP_IN_STEP_MIN_MS) {
                    step++
                    stepAt = now
                }
            }
            return step
        }
    }

    /** Scale of the panel about its pivot in pop-in [step] ([PopInClock]): 1 at rest. */
    fun popInScale(step: Int): Float = when {
        step >= POP_IN_STEPS -> 1f
        step <= 0 -> POP_IN_SCALES[0]
        else -> POP_IN_SCALES[step]
    }

    /**
     * Opacity of the panel's fill and cells in pop-in [step]. Its shadow fades with it but is not
     * hidden under the translucent fill: Gboard's light panel looks darker than the strip in its first
     * frames (its shadow shows through), as a fading view with an elevation shadow does.
     */
    fun popInAlpha(step: Int): Float = when {
        step >= POP_IN_STEPS -> 1f
        step <= 0 -> POP_IN_ALPHAS[0]
        else -> POP_IN_ALPHAS[step]
    }
}

/**
 * One screen's key rows in dp: [faceDp] tall faces with [gapDp] between rows, and labels and glyphs
 * sized as for a [labelFaceDp] tall face (see [KeyboardMetrics.labelScale]).
 */
data class RowSize(val faceDp: Float, val gapDp: Float, val labelFaceDp: Float = faceDp) {
    val pitchDp: Float get() = faceDp + gapDp
}

/**
 * Gboard 15.1's docked key rows by screen. Its keys and row pitch follow the screen's smallest width
 * in three steps, not its height, density or font size, and are shorter in landscape; its strip stays
 * [KeyboardGeometry.STRIP_DP] tall everywhere. The buckets other than 360-399 dp are the black-box
 * measurements Hex published (https://github.com/anomalyco/hex, `KeyRows.kt`; Gboard 15.1 on 13
 * screen sizes, MIT); 360-399 dp keeps Frog's own 360 dp measurement, which Hex's matches within 0.2 dp.
 */
object KeyRows {
    /** At least 400 dp (a 411 dp Pixel): 47 dp keys every 58.9 dp. */
    val WIDE = RowSize(faceDp = 47f, gapDp = 58.9f - 47f)

    /** 360-399 dp: the reference geometry, measured at 360 dp (121.33 px keys at a 151.33 px pitch). */
    val REFERENCE = RowSize(faceDp = KeyboardGeometry.KEY_FACE_DP, gapDp = KeyboardGeometry.KEY_GAP_DP)

    /** Under 360 dp (a foldable's cover screen): 37.7 dp keys every 48 dp. */
    val COMPACT = RowSize(faceDp = 37.7f, gapDp = 48f - 37.7f)

    /** Landscape: 39 dp keys every 43 dp, labelled as for a 43.2 dp key (Gboard's capitals stay 17.5 dp). */
    val LANDSCAPE = RowSize(faceDp = 39f, gapDp = 43f - 39f, labelFaceDp = 43.2f)

    const val WIDE_MIN_DP = 400f
    const val REFERENCE_MIN_DP = 360f

    /** Gboard's rows on a screen [smallestWidthDp] wide at its narrowest, [landscape] or not. */
    fun of(smallestWidthDp: Float, landscape: Boolean): RowSize = when {
        landscape -> LANDSCAPE
        smallestWidthDp >= WIDE_MIN_DP -> WIDE
        smallestWidthDp >= REFERENCE_MIN_DP -> REFERENCE
        else -> COMPACT
    }
}

/** Vertical row metrics in px. */
data class RowSpec(val topPad: Float, val face: Float, val gap: Float, val bottomExtra: Float, val bottomPad: Float) {
    val pitch: Float get() = face + gap

    fun scaled(f: Float) = RowSpec(topPad * f, face * f, gap * f, bottomExtra * f, bottomPad * f)

    /** Natural height of rows with these weights. */
    fun heightFor(weights: FloatArray): Float = topPad + pitch * weights.sum() - gap + bottomExtra + bottomPad

    /** Face top/bottom per row; rows stretch (gaps stay fixed) when [targetHeight] is taller than natural. */
    fun bands(weights: FloatArray, targetHeight: Float?): List<Pair<Float, Float>> {
        val sum = weights.sum().coerceAtLeast(1e-3f)
        val p = if (targetHeight == null) pitch else (targetHeight - topPad - bottomExtra - bottomPad + gap) / sum
        var y = topPad
        return weights.mapIndexed { r, w ->
            val top = y
            y += w * p
            val bottom = y - gap + if (r == weights.lastIndex) bottomExtra else 0f
            top to bottom
        }
    }
}

/**
 * Pixel metrics for one window. [scale] is the width scale against Gboard's 360 dp reference;
 * [rowScale] is what the key rows actually use after the height preset and the window-height cap.
 */
class KeyboardMetrics(
    val density: Float,
    /** The window width these metrics were made for, before [scale]'s clamp. */
    val widthDp: Float,
    heightDp: Float,
    heightFactor: Float = 1f,
    /** The floating card's own key area ([FloatingGeometry.metrics]); null for the docked keyboard's. */
    val keyArea: KeyAreaSpec? = null,
    /** Whether the screen is landscape; the floating card passes its real screen's, its [heightDp] being scaled. */
    val landscape: Boolean = widthDp > heightDp,
    /**
     * Gboard's rows for this screen ([KeyRows.of]), with a strip of a constant [KeyboardGeometry.STRIP_DP];
     * null (the floating card) scales the reference rows, the strip and the labels with the width like
     * everything else.
     */
    val rows: RowSize? = null,
    /**
     * With [rows], the share of them this keyboard takes vertically: rows, strip and labels (the
     * one-handed keyboard's [OneHandedGeometry.LAYOUT_WIDTH_FRACTION]; 1 docked).
     */
    verticalScale: Float = 1f,
) {
    val scale: Float = widthDp.coerceIn(KeyboardGeometry.MIN_WIDTH_DP, KeyboardGeometry.MAX_WIDTH_DP) / KeyboardGeometry.REF_WIDTH_DP
    val maxBodyFraction: Float = when {
        !landscape -> KeyboardGeometry.MAX_BODY_FRACTION_PORTRAIT
        rows != null -> KeyboardGeometry.MAX_BODY_FRACTION_LANDSCAPE_ROWS
        else -> KeyboardGeometry.MAX_BODY_FRACTION_LANDSCAPE
    }

    /** Vertical scales against the reference rows, before the height preset and the cap: rows, the gaps between them, the strip, labels, pads. */
    private val rowBase: Float = rows?.let { it.faceDp / KeyboardGeometry.KEY_FACE_DP * verticalScale } ?: scale
    private val gapFactor: Float = rows?.let { it.gapDp / (KeyboardGeometry.KEY_GAP_DP * (it.faceDp / KeyboardGeometry.KEY_FACE_DP)) } ?: 1f
    private val stripBase: Float = if (rows != null) verticalScale else scale
    private val labelBase: Float = rows?.let { it.labelFaceDp / KeyboardGeometry.KEY_FACE_DP * verticalScale } ?: scale
    private val padBase: Float = rows?.let { it.pitchDp / KeyRows.REFERENCE.pitchDp * verticalScale } ?: scale

    /**
     * Shrink applied to everything vertical (strip, rows, labels) when strip + four letter rows would be
     * too tall. Taller layouts (number row) are shrunk further, rows only, by [KeyboardGeometry.layout].
     */
    val capFactor: Float
    val rowScale: Float
    val stripScale: Float

    init {
        val g = KeyboardGeometry
        val gap = g.KEY_GAP_DP * gapFactor
        val rowsDp = (g.KEY_TOP_PAD_DP + 4 * (g.KEY_FACE_DP + gap) - gap + g.KEY_BOTTOM_EXTRA_DP + g.KEY_BOTTOM_PAD_DP)
        val bodyDp = g.STRIP_DP * stripBase + rowsDp * rowBase * heightFactor
        val maxDp = heightDp * maxBodyFraction
        capFactor = if (heightDp > 0f && bodyDp > maxDp) maxDp / bodyDp else 1f
        rowScale = rowBase * heightFactor * capFactor
        stripScale = stripBase * capFactor
    }

    /** Scale of the stand-alone pads' rows: they follow the letter rows' pitch. */
    private val padScale: Float = padBase * heightFactor * capFactor

    /**
     * Scale for glyphs and labels: follows the rows' label height ([RowSize.labelFaceDp]; the width
     * without [rows]), shrinks with the cap, ignores the height preset.
     */
    val labelScale: Float get() = labelBase * capFactor

    private fun px(dp: Float, s: Float) = dp * density * s

    val stripHeight: Float = px(KeyboardGeometry.STRIP_DP, stripScale)
    val stripRowCenter: Float = px(KeyboardGeometry.STRIP_ROW_CENTER_DP, stripScale)

    /** Most px strip + key rows may take; unlimited when the window height is unknown. */
    val maxBodyPx: Float = if (heightDp > 0f) heightDp * maxBodyFraction * density else Float.MAX_VALUE
    val sidePad: Float = keyArea?.sidePad ?: px(KeyboardGeometry.SIDE_PAD_DP, scale)
    val halfGap: Float = keyArea?.halfGap ?: px(KeyboardGeometry.HALF_GAP_DP, scale)
    val halfGapDense: Float = keyArea?.let { it.halfGap * KeyboardGeometry.HALF_GAP_DENSE_DP / KeyboardGeometry.HALF_GAP_DP }
        ?: px(KeyboardGeometry.HALF_GAP_DENSE_DP, scale)
    val radius: Float = px(KeyboardGeometry.KEY_RADIUS_DP, min(scale, rowScale))
    val topShadow: Float = px(KeyboardGeometry.TOP_SHADOW_DP, 1f)

    val keyRows = RowSpec(
        topPad = px(KeyboardGeometry.KEY_TOP_PAD_DP, rowScale),
        face = px(KeyboardGeometry.KEY_FACE_DP, rowScale),
        gap = px(KeyboardGeometry.KEY_GAP_DP, rowScale) * gapFactor * (keyArea?.rowGapFactor ?: 1f),
        bottomExtra = if (keyArea?.bottomRowExtra == false) 0f else px(KeyboardGeometry.KEY_BOTTOM_EXTRA_DP, rowScale),
        bottomPad = px(KeyboardGeometry.KEY_BOTTOM_PAD_DP, rowScale),
    )

    val padRows = RowSpec(
        topPad = px(KeyboardGeometry.PAD_TOP_PAD_DP, padScale),
        face = px(KeyboardGeometry.PAD_FACE_DP, padScale),
        gap = px(KeyboardGeometry.PAD_GAP_DP, padScale),
        bottomExtra = px(KeyboardGeometry.PAD_BOTTOM_EXTRA_DP, padScale),
        bottomPad = px(KeyboardGeometry.PAD_BOTTOM_PAD_DP, padScale),
    )

    /** dp scaled for key-area glyphs (Gboard keeps key text in dp, ignoring the system font scale). */
    fun glyph(dp: Float): Float = px(dp, labelScale)

    companion object {
        /**
         * The docked keyboard's metrics on a screen as its configuration describes it ([KeyboardTheme]):
         * Gboard's rows for its smallest width ([smallestWidthDp]; 0, unknown, falls back to the width)
         * or for landscape (wider than tall). One-handed ([oneHandedWidthDp], the narrowed layout width)
         * takes the same rows at [OneHandedGeometry.LAYOUT_WIDTH_FRACTION], keys a further
         * [OneHandedGeometry.ROW_SCALE] shorter, as Gboard's one-handed keyboard is its docked one
         * shrunk: a 0.917 bar and 0.866 rows on every screen.
         */
        fun forScreen(
            density: Float,
            screenWidthDp: Float,
            screenHeightDp: Float,
            smallestWidthDp: Float,
            heightFactor: Float = 1f,
            oneHandedWidthDp: Float? = null,
        ): KeyboardMetrics {
            val landscape = screenWidthDp > screenHeightDp
            val oneHanded = oneHandedWidthDp != null
            return KeyboardMetrics(
                density = density,
                widthDp = oneHandedWidthDp ?: screenWidthDp,
                heightDp = screenHeightDp,
                heightFactor = heightFactor * (if (oneHanded) OneHandedGeometry.ROW_SCALE else 1f),
                landscape = landscape,
                rows = KeyRows.of(smallestWidthDp.takeIf { it > 0f } ?: screenWidthDp, landscape),
                verticalScale = if (oneHanded) OneHandedGeometry.LAYOUT_WIDTH_FRACTION else 1f,
            )
        }
    }
}
