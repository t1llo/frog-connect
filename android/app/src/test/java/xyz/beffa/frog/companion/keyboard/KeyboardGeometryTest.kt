package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Key rects against Gboard measured on a 1080 x 2412 px, 480 dpi (360 dp) screen. Expected values are
 * pixel edges relative to the key view (Gboard's first key row starts at y = 1671 on the capture),
 * right/bottom exclusive.
 */
class KeyboardGeometryTest {

    private val ref = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)

    private fun near(expected: Int, actual: Float, what: String) =
        assertTrue("$what: expected $expected ±1, was $actual", abs(expected - actual) <= 1f)

    private fun assertRow(expected: List<Pair<Int, Int>>, row: List<KeyBox>, what: String) {
        assertEquals("$what key count", expected.size, row.size)
        expected.forEachIndexed { i, (l, r) ->
            near(l, row[i].face.left, "$what key $i left")
            near(r, row[i].face.right, "$what key $i right")
        }
    }

    private val gboardRow1 = listOf(13 to 105, 119 to 211, 225 to 318, 332 to 425, 439 to 532, 546 to 639, 653 to 746, 760 to 853, 867 to 960, 974 to 1067)
    private val gboardRow2 = listOf(67 to 159, 173 to 265, 279 to 371, 385 to 478, 492 to 585, 599 to 692, 706 to 799, 813 to 906, 920 to 1013)
    private val gboardRow3 = listOf(13 to 159) + gboardRow2.subList(1, 8) + listOf(920 to 1067)
    private val gboardRow4 = listOf(13 to 159, 173 to 265, 279 to 371, 385 to 799, 813 to 906, 920 to 1067)
    private val gboardBands = listOf(0 to 121, 151 to 272, 302 to 424, 454 to 579)

    /**
     * Docked keys paint the face itself ([KeyBox.fill]); one-handed and (r21) floating letter and symbol
     * pages paint theirs at fractional edges (OneHandedTest, FloatingGeometryTest). Floating stand-alone
     * pads keep their faces.
     */
    @Test
    fun dockedFillsAreTheFaces() {
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
        val pages = listOf(
            letters,
            Layouts.letters(FieldKind.TEXT, numberRow = true),
            Layouts.symbols(FieldKind.TEXT),
            Layouts.numbers(phone = false),
            Layouts.numbers(phone = true),
        )
        val floating = FloatingGeometry.metrics(3f, 360f, 804f)
        for (page in pages) {
            val weights = KeyboardGeometry.referenceWeights(page, letters)
            val grids = listOfNotNull(
                "docked" to KeyboardGeometry.layout(page, 1080, ref, weights),
                "docked 411 dp" to KeyboardGeometry.layout(page, 1079, KeyboardMetrics.forScreen(2.625f, 411f, 914f, 411f), weights),
                if (page.standalonePad) "floating" to KeyboardGeometry.layout(page, 717, floating, weights) else null,
            )
            for ((what, grid) in grids) {
                for (row in grid.rows) for (box in row) assertEquals("$what ${page.name}", box.face, box.fill)
                // Docked, nothing paints above the key view: it clips to its own box, as before r21.
                assertEquals("$what ${page.name} paint top", 0, grid.paintTop)
            }
        }
    }

    @Test
    fun stripMatchesGboard() {
        assertEquals(156f, ref.stripHeight, 0.5f)
        // Gboard's strip icons and suggestions are centred 65.5 px below the keyboard top, not at 78.
        assertEquals(65.5f, ref.stripRowCenter, 0.5f)
        // Docked, the strip is 52 dp on every screen and its row centred 21.83 dp down (Hex: 21.7 at 411 dp).
        val pixel = KeyboardMetrics(density = 2.625f, widthDp = 411f, heightDp = 914f, rows = KeyRows.WIDE)
        assertEquals(52f * 2.625f, pixel.stripHeight, 1e-3f)
        assertEquals(65.5f / 3f * 2.625f, pixel.stripRowCenter, 1e-3f)
    }

    @Test
    fun lettersMatchGboardAt360dp() {
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, ref)
        assertEquals(597, grid.height)
        assertRow(gboardRow1, grid.rows[0], "row1")
        assertRow(gboardRow2, grid.rows[1], "row2")
        assertRow(gboardRow3, grid.rows[2], "row3")
        assertRow(gboardRow4, grid.rows[3], "row4")
        gboardBands.forEachIndexed { r, (top, bottom) ->
            grid.rows[r].forEach {
                near(top, it.face.top, "row ${r + 1} top")
                near(bottom, it.face.bottom, "row ${r + 1} bottom")
            }
        }
        // Total keyboard above a 48 dp nav area: Gboard's top edge is at y = 1515 of 2412.
        assertEquals(1515f, 2412f - 144f - grid.height - ref.stripHeight, 1f)
    }

    private fun assertColumns(expected: List<Pair<Int, Int>>, row: List<KeyBox>, what: String) {
        assertEquals("$what key count", expected.size, row.size)
        assertEquals(what, expected, row.map { it.face.left.toInt() to it.face.right.toInt() })
        row.forEach { assertTrue(what, it.face.left % 1f == 0f && it.face.right % 1f == 0f) }
    }

    /**
     * Every docked key face lands on Gboard's own pixel columns (r04 captures, 1080 px, dark theme,
     * right edges exclusive), on every page and field: cells are whole pixels shared out
     * LinearLayout-style, so row 1 is 106, 106, then 107 px cells, not floor(13 + 106.8 i).
     */
    @Test
    fun dockedFacesFallOnGboardsPixelColumnsExactly() {
        val passwordBottom = listOf(13 to 159, 173 to 265, 279 to 799, 813 to 906, 920 to 1067)
        val pad = listOf(13 to 266, 280 to 533, 547 to 800, 814 to 1067)
        for (field in listOf(FieldKind.TEXT, FieldKind.EMAIL, FieldKind.URL)) {
            val rows = KeyboardGeometry.layout(Layouts.letters(field, numberRow = false), 1080, ref).rows
            assertColumns(gboardRow1, rows[0], "$field row1")
            assertColumns(gboardRow2, rows[1], "$field row2")
            assertColumns(gboardRow3, rows[2], "$field row3")
            assertColumns(gboardRow4, rows[3], "$field bottom")
        }
        val password = KeyboardGeometry.layout(Layouts.letters(FieldKind.PASSWORD, numberRow = false), 1080, ref).rows
        assertColumns(passwordBottom, password[3], "password bottom")
        for (page in listOf(Layouts.symbols(FieldKind.TEXT), Layouts.moreSymbols(FieldKind.TEXT))) {
            val rows = KeyboardGeometry.layout(page, 1080, ref).rows
            assertColumns(gboardRow1, rows[0], "${page.name} row1")
            assertColumns(gboardRow1, rows[1], "${page.name} row2")
            assertColumns(gboardRow3, rows[2], "${page.name} row3")
            assertColumns(gboardRow4, rows[3], "${page.name} bottom")
        }
        for (phone in listOf(false, true)) {
            KeyboardGeometry.layout(Layouts.numbers(phone), 1080, ref).rows.forEach { assertColumns(pad, it, "pad phone=$phone") }
        }
    }

    @Test
    fun cellsShareLeftoverPixelsToTheRight() {
        val edges = KeyboardGeometry.cellEdges(List(10) { Key.char("a") }, 6f, 1074f)
        assertEquals(listOf(6, 112, 218, 325, 432, 539, 646, 753, 860, 967, 1074), edges.map { it.toInt() })
        // An indented row's span rounds inwards to whole pixels: 59.4..1020.6 becomes 60..1020.
        val nine = KeyboardGeometry.cellEdges(List(9) { Key.char("a") }, 59.4f, 1020.6f)
        assertEquals(listOf(60, 166, 272, 378, 485, 592, 699, 806, 913, 1020), nine.map { it.toInt() })
        // Unequal widths: the space bar's 4 units take their share of what is left (427.2 -> 428 px).
        val bottom = Layouts.letters(FieldKind.TEXT, numberRow = false).rows[3]
        assertEquals(listOf(6, 166, 272, 378, 806, 913, 1074), KeyboardGeometry.cellEdges(bottom, 6f, 1074f).map { it.toInt() })
    }

    /** Every rect of every page, the pads and the number-row letters, as plain numbers. */
    private fun allRects(m: KeyboardMetrics, width: Int, oneHanded: Boolean = false): List<Any> {
        val pages = listOf(FieldKind.TEXT, FieldKind.EMAIL, FieldKind.URL, FieldKind.PASSWORD).flatMap {
            listOf(Layouts.letters(it, numberRow = false), Layouts.letters(it, numberRow = true), Layouts.symbols(it), Layouts.moreSymbols(it))
        } + listOf(Layouts.numbers(false), Layouts.numbers(true), Layouts.letters(FieldKind.TEXT, false, KeyLayout.QWERTZ_UMLAUT))
        return pages.flatMap { page ->
            val grid = KeyboardGeometry.layout(page, width, m, KeyboardGeometry.referenceWeights(page, Layouts.letters(FieldKind.TEXT, numberRow = true)), oneHanded)
            listOf<Any>(grid.height) + grid.rows.flatten()
        }
    }

    private fun metricsOf(m: KeyboardMetrics): List<Float> = listOf(
        m.stripHeight, m.stripRowCenter, m.rowScale, m.stripScale, m.labelScale, m.capFactor, m.radius, m.maxBodyPx,
        m.sidePad, m.halfGap, m.halfGapDense, m.glyph(1f / 3f),
    ) + listOf(m.keyRows, m.padRows).flatMap { listOf(it.topPad, it.face, it.gap, it.bottomExtra, it.bottomPad) }

    /**
     * r05 is captured at 360 dp: there the docked keyboard's rows for its bucket ([KeyRows.REFERENCE])
     * give exactly the width-scaled reference geometry, to the last bit, for every page, height preset
     * and resize factor, with row 1 at y 1671 as on Gboard.
     */
    @Test
    fun the360dpBucketIsTheReferenceGeometryExactly() {
        assertEquals(KeyRows.REFERENCE, KeyRows.of(360f, landscape = false))
        for (factor in listOf(1f, KeyboardGeometry.presetFactor(KeyboardHeight.TALL), 0.85f, 1.2f)) {
            for (heightDp in listOf(804f, 760f, 400f)) {
                val scaled = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = heightDp, heightFactor = factor)
                val bucket = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = heightDp, heightFactor = factor, rows = KeyRows.REFERENCE)
                assertEquals("metrics x$factor h$heightDp", metricsOf(scaled), metricsOf(bucket))
                assertEquals("rects x$factor h$heightDp", allRects(scaled, 1080), allRects(bucket, 1080))
            }
        }
        val m = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f, rows = KeyRows.REFERENCE)
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, m)
        assertEquals(1671f, 2412f - 144f - grid.height + grid.rows[0][0].face.top, 0f)
        assertEquals(156f, m.stripHeight, 0f)
    }

    /**
     * A 411 dp Pixel (1080 px at 2.625): Gboard's 47 dp keys every 58.9 dp under a 52 dp strip, the
     * labels grown with the keys; across, the same pixel columns as at 360 dp.
     */
    @Test
    fun gboardsRowsOnA411dpPixel() {
        val rows = KeyRows.of(411f, landscape = false)
        assertEquals(KeyRows.WIDE, rows)
        val pixel = KeyboardMetrics(density = 2.625f, widthDp = 411f, heightDp = 914f, rows = rows)
        assertEquals(1f, pixel.capFactor, 0f)
        assertEquals(47f * 2.625f, pixel.keyRows.face, 1e-3f)
        assertEquals(58.9f * 2.625f, pixel.keyRows.pitch, 1e-3f)
        assertEquals(136.5f, pixel.stripHeight, 1e-3f)
        assertEquals(47f / KeyboardGeometry.KEY_FACE_DP, pixel.labelScale, 1e-5f)
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, pixel)
        assertRow(gboardRow1, grid.rows[0], "row1")
        assertRow(gboardRow4, grid.rows[3], "row4")
        // Row 2 starts one pitch below row 1; strip and rows take 284 dp (Hex: 52.2 dp to row 1, 223.7 of
        // rows, then 12.2 dp of bottom margin that Frog keeps at its 360 dp share, 8.5 dp).
        near(155, grid.rows[1][0].face.top, "row2 top")
        near(123, grid.rows[0][0].face.bottom, "row1 bottom")
        assertTrue((pixel.stripHeight + grid.height) / 2.625f in 283f..286f)
        // The number pad follows the letters' pitch.
        assertEquals(58.9f / (KeyboardGeometry.KEY_FACE_DP + KeyboardGeometry.KEY_GAP_DP), pixel.padRows.pitch / (KeyboardGeometry.PAD_FACE_DP + KeyboardGeometry.PAD_GAP_DP) / 2.625f, 1e-4f)
        // Before buckets, every length scaled by 411 / 360: a 59.4 dp strip (156 px) and 46.2 dp keys.
        val widthScaled = KeyboardMetrics(density = 2.625f, widthDp = 411f, heightDp = 914f)
        assertEquals(156f, widthScaled.stripHeight, 1f)
    }

    /** A 392.7 dp phone (1080 px at 2.75) is in the 360-399 dp bucket: the reference rows in dp, not grown with the width. */
    @Test
    fun aSamsungAt392dpKeepsTheReferenceRowsInDp() {
        val rows = KeyRows.of(392f, landscape = false)
        assertEquals(KeyRows.REFERENCE, rows)
        assertEquals(KeyRows.REFERENCE, KeyRows.of(399.9f, landscape = false))
        assertEquals(KeyRows.WIDE, KeyRows.of(400f, landscape = false))
        val m = KeyboardMetrics(density = 2.75f, widthDp = 392.7f, heightDp = 872f, rows = rows)
        assertEquals(KeyboardGeometry.KEY_FACE_DP * 2.75f, m.keyRows.face, 1e-3f)
        assertEquals((KeyboardGeometry.KEY_FACE_DP + KeyboardGeometry.KEY_GAP_DP) * 2.75f, m.keyRows.pitch, 1e-3f)
        assertEquals(52f * 2.75f, m.stripHeight, 1e-3f)
        assertEquals(1f, m.labelScale, 0f)
        // Across, the width still scales: the side margin stays 13 px of 1080.
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, m)
        near(13, grid.rows[0][0].face.left, "row1 left")
        near(1067, grid.rows[0].last().face.right, "row1 right")
        // About 50-60 px shorter than the width-scaled keyboard was.
        val widthScaled = KeyboardMetrics(density = 2.75f, widthDp = 392.7f, heightDp = 872f)
        val before = widthScaled.stripHeight + KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, widthScaled).height
        assertTrue(before - (m.stripHeight + grid.height) in 50f..70f)
    }

    /** Under 360 dp (a cover screen): 37.7 dp keys every 48 dp. */
    @Test
    fun narrowScreensTakeTheCompactRows() {
        assertEquals(KeyRows.COMPACT, KeyRows.of(320f, landscape = false))
        assertEquals(KeyRows.COMPACT, KeyRows.of(359f, landscape = false))
        val m = KeyboardMetrics(density = 3f, widthDp = 320f, heightDp = 700f, rows = KeyRows.COMPACT)
        assertEquals(37.7f * 3f, m.keyRows.face, 1e-3f)
        assertEquals(48f * 3f, m.keyRows.pitch, 1e-3f)
        assertEquals(156f, m.stripHeight, 0f)
    }

    /**
     * Landscape: Gboard's 39 dp keys every 43 dp, labels sized as for a 43.2 dp key, under the same 52 dp
     * strip; the cap leaves them alone on a phone turned (227 dp of a 360 dp tall window).
     */
    @Test
    fun landscapeTakesGboardsLandscapeRows() {
        assertEquals(KeyRows.LANDSCAPE, KeyRows.of(411f, landscape = true))
        assertEquals(KeyRows.LANDSCAPE, KeyRows.of(320f, landscape = true))
        val land = KeyboardMetrics(density = 3f, widthDp = 800f, heightDp = 360f, rows = KeyRows.LANDSCAPE)
        assertEquals(1f, land.capFactor, 0f)
        assertEquals(39f * 3f, land.keyRows.face, 1e-3f)
        assertEquals(43f * 3f, land.keyRows.pitch, 1e-3f)
        assertEquals(156f, land.stripHeight, 0f)
        assertEquals(43.2f / KeyboardGeometry.KEY_FACE_DP, land.labelScale, 1e-5f)
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 2400, land)
        val bodyDp = (land.stripHeight + grid.height) / land.density
        assertTrue("landscape body $bodyDp dp", bodyDp in 220f..230f)
        near(129, grid.rows[1][0].face.top, "row2 top")
        // A short split-screen window still caps it.
        val split = KeyboardMetrics(density = 3f, widthDp = 800f, heightDp = 250f, rows = KeyRows.LANDSCAPE)
        val splitGrid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 2400, split)
        assertTrue((split.stripHeight + splitGrid.height) / split.density <= 0.7f * 250f + 0.5f)
        assertTrue(split.capFactor < 1f)
    }

    /**
     * What [KeyboardTheme] builds from its configuration: the bucket by smallest width (the width when
     * the configuration has none), landscape when wider than tall, and the same rows one-handed.
     */
    @Test
    fun theScreenPicksItsBucket() {
        fun rowsOf(w: Float, h: Float, sw: Float, oneHanded: Boolean = false) =
            KeyboardMetrics.forScreen(3f, w, h, sw, oneHandedWidthDp = if (oneHanded) w * OneHandedGeometry.LAYOUT_WIDTH_FRACTION else null).rows
        assertEquals(KeyRows.REFERENCE, rowsOf(360f, 804f, 360f))
        assertEquals(KeyRows.REFERENCE, rowsOf(392f, 872f, 392f))
        assertEquals(KeyRows.WIDE, rowsOf(411f, 914f, 411f))
        assertEquals(KeyRows.COMPACT, rowsOf(320f, 640f, 320f))
        // No smallest width in the configuration: the width decides.
        assertEquals(KeyRows.WIDE, rowsOf(411f, 914f, 0f))
        assertEquals(KeyRows.REFERENCE, rowsOf(360f, 804f, 0f))
        // Turned, the smallest width is the height; landscape rows whatever it is.
        assertEquals(KeyRows.LANDSCAPE, rowsOf(914f, 411f, 411f))
        assertEquals(KeyRows.LANDSCAPE, rowsOf(800f, 360f, 360f))
        assertTrue(KeyboardMetrics.forScreen(3f, 800f, 360f, 360f).landscape)
        // A split-screen window taller than wide on a turned phone is portrait, its bucket the phone's.
        assertEquals(KeyRows.REFERENCE, rowsOf(300f, 360f, 360f))
        // One-handed takes the screen's rows, not the narrowed width's.
        for ((w, h, sw) in listOf(Triple(360f, 804f, 360f), Triple(411f, 914f, 411f), Triple(914f, 411f, 411f), Triple(320f, 640f, 320f))) {
            assertEquals("$w x $h", rowsOf(w, h, sw), rowsOf(w, h, sw, oneHanded = true))
        }
        // Docked at 360 dp, the reference geometry exactly.
        val docked = KeyboardMetrics.forScreen(3f, 360f, 804f, 360f)
        val ref = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)
        assertEquals(metricsOf(ref), metricsOf(docked))
    }

    /** At 360 dp the one-handed keyboard is what r05 captured: to the bit the width-scaled narrowed layout. */
    @Test
    fun oneHandedAt360dpIsUnchanged() {
        val narrowed = OneHandedGeometry.layoutWidthDp(360)
        for (factor in listOf(1f, KeyboardGeometry.presetFactor(KeyboardHeight.TALL), 0.85f, 1.2f)) {
            for (heightDp in listOf(804f, 760f, 400f)) {
                val before = KeyboardMetrics(density = 3f, widthDp = narrowed, heightDp = heightDp, heightFactor = factor * OneHandedGeometry.ROW_SCALE)
                val now = KeyboardMetrics.forScreen(3f, 360f, heightDp, 360f, factor, oneHandedWidthDp = narrowed)
                assertEquals("metrics x$factor h$heightDp", metricsOf(before), metricsOf(now))
                assertEquals("rects x$factor h$heightDp", allRects(before, 948, oneHanded = true), allRects(now, 948, oneHanded = true))
            }
        }
    }

    /**
     * On every other screen the one-handed keyboard keeps Gboard's proportions to the docked one: a bar
     * 330/360 (143 of 156 px), rows 0.866 (105 of 121 px), labels 330/360, so its function glyphs stay
     * at 0.87 of docked.
     */
    @Test
    fun oneHandedShrinksTheDockedRowsOnEveryScreen() {
        val screens = listOf(
            listOf(2.625f, 411f, 914f, 411f), listOf(2.75f, 392.7f, 872f, 392f), listOf(3f, 320f, 640f, 320f),
            listOf(3f, 360f, 804f, 360f), listOf(3f, 800f, 360f, 360f),
        )
        for ((d, w, h, sw) in screens) {
            val docked = KeyboardMetrics.forScreen(d, w, h, sw)
            val one = KeyboardMetrics.forScreen(d, w, h, sw, oneHandedWidthDp = w * OneHandedGeometry.LAYOUT_WIDTH_FRACTION)
            val f = OneHandedGeometry.LAYOUT_WIDTH_FRACTION
            assertEquals("strip $w", f, one.stripHeight / docked.stripHeight, 1e-5f)
            assertEquals("row face $w", f * OneHandedGeometry.ROW_SCALE, one.keyRows.face / docked.keyRows.face, 1e-5f)
            assertEquals("row pitch $w", f * OneHandedGeometry.ROW_SCALE, one.keyRows.pitch / docked.keyRows.pitch, 1e-5f)
            assertEquals("labels $w", f, one.labelScale / docked.labelScale, 1e-5f)
        }
        // The function glyphs ride on the labels: 0.87 of docked wherever the labels are 330/360.
        assertEquals(0.87f, OneHandedGeometry.LAYOUT_WIDTH_FRACTION * KeyLabels.functionGlyphScale(KeyArea.ONE_HANDED), 1e-4f)
        // A 411 dp Pixel: a 47.7 dp bar under the docked 52, not the 54.4 dp a width-scaled one got.
        val pixel = KeyboardMetrics.forScreen(2.625f, 411f, 914f, 411f, oneHandedWidthDp = 411f * OneHandedGeometry.LAYOUT_WIDTH_FRACTION)
        assertEquals(47.67f, pixel.stripHeight / 2.625f, 0.01f)
        assertEquals(47f * 0.8653f, pixel.keyRows.face / 2.625f, 0.05f)
    }

    @Test
    fun hitAreasTileTheViewWithoutGaps() {
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, ref)
        grid.rows.forEachIndexed { r, row ->
            assertEquals(0f, row.first().hit.left, 0f)
            assertEquals(1080f, row.last().hit.right, 0f)
            row.zipWithNext().forEach { (a, b) -> assertEquals(a.hit.right, b.hit.left, 0f) }
            if (r > 0) assertEquals(grid.rows[r - 1][0].hit.bottom, row[0].hit.top, 0f)
            row.forEach { assertTrue(it.hit.left <= it.face.left && it.hit.right >= it.face.right) }
        }
        assertEquals(0f, grid.rows.first()[0].hit.top, 0f)
        assertEquals(grid.height.toFloat(), grid.rows.last()[0].hit.bottom, 0f)
    }

    @Test
    fun numpadMatchesGboard() {
        val grid = KeyboardGeometry.layout(Layouts.numbers(phone = false), 1080, ref)
        assertEquals(621, grid.height)
        val cols = listOf(13 to 266, 280 to 533, 547 to 800, 814 to 1067)
        val bands = listOf(24 to 155, 173 to 304, 322 to 453, 471 to 603)
        grid.rows.forEachIndexed { r, row ->
            assertRow(cols, row, "numpad row $r")
            row.forEach {
                near(bands[r].first, it.face.top, "numpad row $r top")
                near(bands[r].second, it.face.bottom, "numpad row $r bottom")
            }
        }
        assertEquals(grid.height, KeyboardGeometry.layout(Layouts.numbers(phone = true), 1080, ref).height)
    }

    /**
     * R12-02: the stand-alone pads' Delete and Enter faces, as the renderer draws them, land on Gboard's
     * sub-pixel edges (r11 rest_number and rest_phone, the pad's view 1647 px down the screen). The
     * renderer reads a whole-pixel pill edge [renderBias] px higher than it is (Frog r11: faces at 1969,
     * 2118 and 2250 read 1968.995, 2117.986 and 2249.991), so the faces are moved by [PadFaceEdges].
     */
    @Test
    fun padDeleteAndEnterLandOnGboardsSubPixelEdges() {
        val viewTop = 1647f
        val deleteTopBias = -0.005f
        val enterTopBias = -0.014f
        val enterBottomBias = -0.009f
        for (pad in listOf(Layouts.numbers(phone = false), Layouts.numbers(phone = true))) {
            val grid = KeyboardGeometry.layout(pad, 1080, ref)
            val delete = grid.rows[2][3].face
            val enter = grid.rows[3][3].face
            assertEquals(KeyType.DELETE, pad.rows[2][3].type)
            assertEquals(KeyType.ENTER, pad.rows[3][3].type)
            // No drift to fix: before the move every edge is a whole pixel (322, 471, 603 down the pad).
            assertEquals(322f, delete.top - PadFaceEdges.DELETE_TOP, 1e-4f)
            assertEquals(471f, enter.top - PadFaceEdges.ENTER_TOP, 1e-4f)
            assertEquals(603f, enter.bottom - PadFaceEdges.ENTER_BOTTOM, 1e-4f)
            assertEquals("Delete top", 1968.981f, viewTop + delete.top + deleteTopBias, 0.003f)
            assertEquals("Enter top", 2118.000f, viewTop + enter.top + enterTopBias, 0.003f)
            assertEquals("Enter bottom", 2249.982f, viewTop + enter.bottom + enterBottomBias, 0.003f)
            // Every other edge stays on its whole pixel.
            grid.rows.forEachIndexed { r, row ->
                row.forEachIndexed { c, box ->
                    val f = box.face
                    val edges = listOfNotNull(
                        f.left, f.right,
                        f.top.takeUnless { c == 3 && r >= 2 },
                        f.bottom.takeUnless { c == 3 && r == 3 },
                    )
                    edges.forEach { assertEquals("pad row $r key $c", kotlin.math.floor(it), it, 0f) }
                }
            }
        }
        // Not on the letters, symbols or password pages, the in-keyboard pad, the phone pad's second page
        // (unmeasured, and its glyphs take no padGlyphNudgeDy either), one-handed or floating.
        val others = listOf(FieldKind.TEXT, FieldKind.PASSWORD).flatMap {
            listOf(Layouts.letters(it, numberRow = false), Layouts.letters(it, numberRow = true), Layouts.symbols(it), Layouts.moreSymbols(it))
        } + Layouts.numbers(phone = false, allowReturnToLetters = true) + Layouts.phoneSymbols()
        for (page in others) {
            KeyboardGeometry.layout(page, 1080, ref, KeyboardGeometry.referenceWeights(page, page)).rows.flatten().forEach { box ->
                val f = box.face
                listOf(f.left, f.top, f.right, f.bottom).forEach { assertEquals(page.name, kotlin.math.floor(it), it, 0f) }
            }
        }
        val floating = FloatingGeometry.metrics(3f, 360f, 804f)
        KeyboardGeometry.layout(Layouts.numbers(phone = false), 717, floating).rows.flatten().forEach { box ->
            assertEquals(kotlin.math.floor(box.face.top), box.face.top, 0f)
            assertEquals(kotlin.math.floor(box.face.bottom), box.face.bottom, 0f)
        }
        KeyboardGeometry.layout(Layouts.numbers(phone = false), 948, ref, oneHanded = true).rows.flatten().forEach { box ->
            assertEquals(kotlin.math.floor(box.face.top), box.face.top, 0f)
            assertEquals(kotlin.math.floor(box.face.bottom), box.face.bottom, 0f)
        }
        // At another density the move scales with it (px at 3x times density / 3).
        val pixel = KeyboardMetrics(density = 2.625f, widthDp = 411f, heightDp = 914f, rows = KeyRows.WIDE)
        val delete = KeyboardGeometry.layout(Layouts.numbers(phone = false), 1080, pixel).rows[2][3].face
        assertEquals(PadFaceEdges.DELETE_TOP * 2.625f / 3f, delete.top - kotlin.math.round(delete.top), 1e-4f)
    }

    /** R12-04: the pads' Delete half a pixel up and Enter half a pixel down; nothing anywhere else. */
    @Test
    fun padDeleteAndEnterGlyphsTakeTheirHalfPixels() {
        assertEquals(-0.5f, KeyLabels.padGlyphNudgeDy(KeyType.DELETE, KeyLabels.PAD_PAGE), 0f)
        assertEquals(0.5f, KeyLabels.padGlyphNudgeDy(KeyType.ENTER, KeyLabels.PAD_PAGE), 0f)
        assertEquals("numbers", Layouts.numbers(phone = true).name)
        for (type in KeyType.entries.filter { it != KeyType.DELETE && it != KeyType.ENTER }) {
            assertEquals(0f, KeyLabels.padGlyphNudgeDy(type, KeyLabels.PAD_PAGE), 0f)
        }
        for (page in listOf("letters", "symbols", "more", "phone_symbols")) {
            for (type in KeyType.entries) assertEquals("$page $type", 0f, KeyLabels.padGlyphNudgeDy(type, page), 0f)
        }
    }

    @Test
    fun symbolsKeepTheLettersHeightWithTheNumberRowOn() {
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = true)
        val reference = KeyboardGeometry.rowWeights(letters)
        val lettersHeight = KeyboardGeometry.layout(letters, 1080, ref, reference).height
        for (page in listOf(Layouts.symbols(FieldKind.TEXT), Layouts.moreSymbols(FieldKind.TEXT), Layouts.numbers(false, allowReturnToLetters = true))) {
            val grid = KeyboardGeometry.layout(page, 1080, ref, reference)
            assertEquals(page.name, lettersHeight, grid.height)
            // The stretched rows end where the letters' bottom row ends.
            assertEquals(page.name, 579f + 0.8f * 151.33f, grid.rows.last()[0].face.bottom, 1.5f)
        }
        // Number row is shorter than a letter row, so the keyboard grows by less than one row.
        assertTrue(lettersHeight - 597 < 151)
        assertTrue(lettersHeight - 597 > 100)
    }

    @Test
    fun symbolsShownBeforeLettersStillUseTheLettersHeight() {
        // A rebuilt view can open straight on symbols; the reference comes from the field's letters page.
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = true)
        val lettersHeight = KeyboardGeometry.layout(letters, 1080, ref, KeyboardGeometry.referenceWeights(letters, letters)).height
        val symbols = Layouts.symbols(FieldKind.TEXT)
        val grid = KeyboardGeometry.layout(symbols, 1080, ref, KeyboardGeometry.referenceWeights(symbols, letters))
        assertEquals(lettersHeight, grid.height)
        // Stand-alone pads keep their own geometry whatever the letters page is.
        val pad = Layouts.numbers(phone = false)
        assertEquals(null, KeyboardGeometry.referenceWeights(pad, letters))
        assertEquals(621, KeyboardGeometry.layout(pad, 1080, ref, KeyboardGeometry.referenceWeights(pad, letters)).height)
    }

    @Test
    fun elevenColumnRowsKeepFacesOnScreen() {
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, false, KeyLayout.QWERTZ_UMLAUT), 1080, ref)
        assertEquals(11, grid.rows[0].size)
        assertEquals(11f, grid.rows[0].first().face.left, 0f)
        assertEquals(1068f, grid.rows[0].last().face.right, 0f)
        grid.rows[0].zipWithNext().forEach { (a, b) -> assertTrue(b.face.left - a.face.right in 9f..12f) }
    }

    @Test
    fun landscapeAndShortWindowsAreCapped() {
        val land = KeyboardMetrics(density = 2.625f, widthDp = 800f, heightDp = 360f)
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 2100, land)
        val bodyDp = (land.stripHeight + grid.height) / land.density
        assertTrue("landscape body $bodyDp dp", bodyDp <= 0.55f * 360f + 0.5f)
        assertTrue(land.capFactor < 1f)

        val split = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 400f)
        val splitGrid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 1080, split)
        assertTrue((split.stripHeight + splitGrid.height) / split.density <= 200.5f)

        // The number row must not push the keyboard past the cap, and symbols keep the letters height.
        val withNumbers = Layouts.letters(FieldKind.TEXT, numberRow = true)
        val refWeights = KeyboardGeometry.rowWeights(withNumbers)
        val numGrid = KeyboardGeometry.layout(withNumbers, 2100, land, refWeights)
        val numBodyDp = (land.stripHeight + numGrid.height) / land.density
        assertTrue("landscape body with number row $numBodyDp dp", numBodyDp <= 0.55f * 360f + 0.5f)
        assertEquals(numGrid.height, KeyboardGeometry.layout(Layouts.symbols(FieldKind.TEXT), 2100, land, refWeights).height)
        assertTrue(numGrid.rows.last()[0].face.bottom <= numGrid.height)

        // A normal portrait phone is untouched by the cap, number row or not.
        assertEquals(1f, ref.capFactor, 0f)
        val portrait = KeyboardGeometry.layout(withNumbers, 1080, ref, refWeights)
        assertEquals(597f + 0.8f * 151.33f, portrait.height.toFloat(), 1f)
    }

    @Test
    fun heightPresetScalesRowsButNotTheStrip() {
        val tall = KeyboardMetrics(3f, 360f, 804f, KeyboardGeometry.presetFactor(KeyboardHeight.TALL))
        assertEquals(ref.stripHeight, tall.stripHeight, 0f)
        val h = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, false), 1080, tall).height
        assertTrue(h > 597 * 1.1f)
    }

    @Test
    fun passwordFieldsHideDigitHintsButKeepThemOnLongPress() {
        val row = Layouts.letters(FieldKind.PASSWORD, numberRow = false).rows[0]
        assertTrue(row.all { it.hint == null })
        assertEquals("1", row[0].popup.first())
        assertEquals("1", Layouts.letters(FieldKind.TEXT, numberRow = false).rows[0][0].hint)
    }

    @Test
    fun secondSymbolsPageMatchesGboard() {
        val page = Layouts.moreSymbols(FieldKind.TEXT)
        assertEquals("§", page.rows[0][8].text)
        assertEquals(listOf("£", "¢", "€", "¥"), page.rows[1].take(4).map { it.text })
        val chars = page.rows[3].filter { it.type == KeyType.CHAR }.map { it.text }
        assertEquals(listOf("<", ">"), chars)
    }

    @Test
    fun phonePadHasLettersAndPlusOnZero() {
        val pad = Layouts.numbers(phone = true)
        assertTrue(pad.standalonePad && pad.padStyle)
        assertEquals("ABC", pad.rows[0][1].sub)
        assertEquals(listOf("+"), pad.rows[3][1].popup)
        assertEquals(KeyType.TO_MORE_SYMBOLS, pad.rows[3][0].type)
        assertEquals("phone_symbols", Layouts.moreSymbols(FieldKind.PHONE).name)
        assertEquals("numbers", Layouts.letters(FieldKind.PHONE, numberRow = false).name)
    }

    /**
     * Phone pad label anchors against Gboard's ink centres at 1080 px: digits 22.5 px left of the face
     * centre ("1" too, "0" 26 px), letter groups and the "+" about 63 px right of it.
     */
    @Test
    fun phonePadLabelsSitWhereGboardsDo() {
        val pad = Layouts.numbers(phone = true)
        val grid = KeyboardGeometry.layout(pad, 1080, ref)
        val unit = ref.glyph(1f / 3f)
        assertEquals(1f, unit, 1e-4f)
        // Gboard, measured: (row, col) to (digit ink centre x, caption ink centre x or null).
        val gboard = mapOf(
            (0 to 0) to (117f to null),
            (0 to 1) to (384f to 469.8f),
            (0 to 2) to (651f to 736.8f),
            (1 to 0) to (117f to 202.8f),
            (2 to 2) to (651f to 736.8f),
            (3 to 1) to (380.5f to 469.5f),
        )
        for ((at, expected) in gboard) {
            val (r, c) = at
            val key = pad.rows[r][c]
            val cx = grid.rows[r][c].face.centerX
            val digitX = KeyLabels.padDigitX(cx, key.text, unit)
            assertTrue("digit ${key.text}: expected ${expected.first} ±2, was $digitX", abs(expected.first - digitX) <= 2f)
            val caption = expected.second
            if (caption == null) {
                assertEquals("\"1\" has no letters", "", key.sub)
            } else {
                val captionX = KeyLabels.padCaptionX(cx, unit)
                assertTrue("caption ${key.sub}: expected $caption ±2, was $captionX", abs(caption - captionX) <= 2f)
            }
        }
    }
}
