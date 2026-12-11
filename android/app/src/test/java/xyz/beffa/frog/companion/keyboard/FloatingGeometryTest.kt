package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The floating card's keys against Gboard's (panel_floating, 1080 x 2412 px at 480 dpi, 360 dp): the
 * card spans x 337..1080 from y 1446, its key area 13 px in from the sides and 141 px below the top.
 * Expected values are screen px, right and bottom exclusive.
 */
class FloatingGeometryTest {

    private val density = 3f
    private val unit = FloatingGeometry.unit(density, 360f)
    private val m = FloatingGeometry.metrics(density, 360f, 804f)
    private val cardLeft = 1080 - FloatingState(enabled = true).cardWidth(1080)
    private val keysLeft = cardLeft + FloatingGeometry.inset(unit)
    private val keysTop = 1446 + FloatingGeometry.BAR_HEIGHT_REF * unit

    private fun near(expected: Int, actual: Float, what: String) =
        assertTrue("$what: expected $expected ±1, was $actual", abs(expected - actual) <= 1f)

    private fun assertRow(expected: List<Pair<Int, Int>>, row: List<KeyBox>, what: String) {
        assertEquals("$what key count", expected.size, row.size)
        expected.forEachIndexed { i, (l, r) ->
            near(l, keysLeft + row[i].face.left, "$what key $i left")
            near(r, keysLeft + row[i].face.right, "$what key $i right")
        }
    }

    private val gboardRow1 = listOf(
        357 to 417, 429 to 488, 500 to 560, 571 to 631, 643 to 703,
        714 to 774, 786 to 845, 857 to 917, 928 to 988, 1000 to 1060,
    )
    private val gboardRow2 = listOf(
        393 to 452, 464 to 524, 535 to 595, 607 to 667, 678 to 738,
        750 to 809, 821 to 881, 892 to 952, 964 to 1024,
    )
    private val gboardRow3 = listOf(357 to 453) + gboardRow2.subList(1, 8) + listOf(964 to 1060)
    private val gboardRow4 = listOf(357 to 453, 464 to 524, 535 to 595, 607 to 881, 893 to 953, 964 to 1060)
    private val gboardBands = listOf(1587 to 1675, 1697 to 1785, 1808 to 1896, 1919 to 2007)

    @Test
    fun cardSitsWhereGboardsDoes() {
        assertEquals(1f, unit, 1e-6f)
        assertEquals(337, cardLeft)
        assertEquals(350, keysLeft)
        assertEquals(717, FloatingGeometry.contentWidth(743, unit))
    }

    @Test
    fun lettersMatchGboardsFloatingKeys() {
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 717, m)
        assertRow(gboardRow1, grid.rows[0], "row1")
        assertRow(gboardRow2, grid.rows[1], "row2")
        assertRow(gboardRow3, grid.rows[2], "row3")
        assertRow(gboardRow4, grid.rows[3], "row4")
        gboardBands.forEachIndexed { r, (top, bottom) ->
            grid.rows[r].forEach {
                near(top, keysTop + it.face.top, "row ${r + 1} top")
                near(bottom, keysTop + it.face.bottom, "row ${r + 1} bottom")
            }
        }
        // The card: bar, key rows and the band with the handle, y 1446..2148.
        assertEquals(433, grid.height)
        assertEquals(2148f, keysTop + grid.height + FloatingGeometry.band(unit), 1f)
    }

    @Test
    fun barAndKeysTakeGboardsFloatingSizes() {
        // Gboard's floating keys: 88 px faces at a 110.67 px pitch, 9 px corners, 80 px bar buttons.
        assertEquals(88.15f, m.keyRows.face, 0.05f)
        assertEquals(332f / 3f, m.keyRows.face + m.keyRows.gap, 0.05f)
        assertEquals(9f, FloatingGeometry.keyRadius(unit, 1f), 0f)
        assertEquals(80f, 102f * FloatingGeometry.BAR_CONTROL_SCALE, 1e-4f)
    }

    @Test
    fun labelsShrinkWithTheKeys() {
        // Gboard's floating letters are 0.71 of the docked ones, its keys 88 / 121 = 0.73 as tall.
        val docked = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)
        val ratio = m.glyph(20f) / docked.glyph(20f)
        assertEquals(FloatingGeometry.LABEL_SCALE, ratio, 1e-4f)
        val keyRatio = m.keyRows.face / docked.keyRows.face
        assertTrue("labels $ratio vs keys $keyRatio", abs(ratio - keyRatio) < 0.05f)
    }

    @Test
    fun resizeScalesTheFloatingRows() {
        val taller = FloatingGeometry.metrics(density, 360f, 804f, heightFactor = 1.2f)
        assertEquals(m.keyRows.face * 1.2f, taller.keyRows.face, 0.05f)
        // The card's key area keeps its width and gaps.
        assertEquals(m.sidePad, taller.sidePad, 0f)
        assertEquals(m.halfGap, taller.halfGap, 0f)
    }

    @Test
    fun theCardScalesWithTheScreen() {
        // A 411 dp phone at 2.625 px/dp: the same card in its reference px.
        val u = FloatingGeometry.unit(2.625f, 411f)
        assertEquals(2.625f / 3f * 411f / 360f, u, 1e-5f)
        val wide = FloatingGeometry.metrics(2.625f, 411f, 914f)
        assertEquals(FloatingGeometry.KEY_FACE_REF * u, wide.keyRows.face, 0.05f)
        assertEquals(FloatingGeometry.SIDE_PAD_REF * u, wide.sidePad, 1e-4f)
    }

    @Test
    fun orientationIsTheRealScreensNotTheScaledHeights() {
        assertTrue(!m.landscape)
        assertEquals(KeyboardGeometry.MAX_BODY_FRACTION_PORTRAIT, m.maxBodyFraction, 0f)
        // A near-square landscape tablet: 1024 x 768 dp is landscape though 768 / 0.7 is over 1024.
        val tablet = FloatingGeometry.metrics(2f, 1024f, 768f)
        assertTrue(tablet.landscape)
        assertEquals(KeyboardGeometry.MAX_BODY_FRACTION_LANDSCAPE, tablet.maxBodyFraction, 0f)
        assertTrue(!FloatingGeometry.metrics(2f, 768f, 1024f).landscape)
    }

    /**
     * r21 (R21-05a): Gboard paints its floating faces anti-aliased at fractional edges (r20c panel_floating,
     * light; dark within 0.05 px). Frog paints [KeyBox.fill] there ([FloatingFill]), while the faces its
     * labels and hit areas follow stay on r20's whole pixels.
     */
    private val gboardFills = listOf(
        listOf(
            356.82f to 417.35f, 428.18f to 488.82f, 499.65f to 560.18f, 571.00f to 631.65f, 642.35f to 703.00f,
            713.82f to 774.35f, 785.18f to 845.82f, 856.65f to 917.18f, 928.00f to 988.65f, 999.35f to 1060.65f,
        ),
        listOf(
            392.82f to 452.82f, 463.65f to 524.18f, 535.00f to 595.65f, 606.35f to 667.00f, 677.82f to 738.35f,
            749.18f to 809.82f, 820.65f to 881.18f, 892.00f to 952.65f, 963.35f to 1024.65f,
        ),
        listOf(
            356.82f to 452.82f, 463.65f to 524.18f, 535.00f to 595.65f, 606.35f to 667.00f, 677.82f to 738.35f,
            749.18f to 809.82f, 820.65f to 881.18f, 892.00f to 952.65f, 963.36f to 1060.64f,
        ),
        listOf(356.82f to 452.82f, 463.64f to 524.18f, 535.00f to 595.65f, 606.35f to 881.82f, 892.64f to 953.18f, 964.00f to 1060.62f),
    )
    private val gboardFillBands = listOf(1586.35f to 1675.18f, 1696.82f to 1785.65f, 1807.18f to 1896.64f, 1918.17f to 2007.62f)

    @Test
    fun fillsLandOnGboardsFractionalEdges() {
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 717, m)
        val tol = 0.15f
        gboardFills.forEachIndexed { r, row ->
            assertEquals("row ${r + 1} key count", row.size, grid.rows[r].size)
            row.forEachIndexed { i, (l, rt) ->
                val f = grid.rows[r][i].fill
                assertEquals("row ${r + 1} key ${i + 1} fill left", l, keysLeft + f.left, tol)
                assertEquals("row ${r + 1} key ${i + 1} fill right", rt, keysLeft + f.right, tol)
            }
            val (top, bottom) = gboardFillBands[r]
            for (box in grid.rows[r]) {
                assertEquals("row ${r + 1} fill top", top, keysTop + box.fill.top, tol)
                assertEquals("row ${r + 1} fill bottom", bottom, keysTop + box.fill.bottom, tol)
            }
        }
        // Row 1's top (1586.35) lies above the key view (1587): it paints the pixel row above, the strip's last.
        assertEquals(-1, grid.paintTop)
    }

    /** The faces (labels, previews, glide) and hit areas stay r20's: whole-pixel faces, hits on the unrounded cells. */
    @Test
    fun facesAndHitsStayOnR20sPixels() {
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 717, m)
        val faces = listOf(
            listOf(357 to 417, 428 to 488, 499 to 559, 571 to 631, 642 to 702, 714 to 774, 785 to 845, 857 to 917, 928 to 988, 999 to 1060),
            listOf(392 to 452, 464 to 524, 535 to 595, 607 to 667, 678 to 738, 749 to 809, 821 to 881, 892 to 952, 964 to 1024),
            listOf(357 to 452, 464 to 524, 535 to 595, 607 to 667, 678 to 738, 749 to 809, 821 to 881, 892 to 952, 964 to 1060),
            listOf(357 to 452, 464 to 524, 535 to 595, 607 to 881, 892 to 952, 964 to 1060),
        )
        faces.forEachIndexed { r, row ->
            assertEquals(row, grid.rows[r].map { (keysLeft + it.face.left).toInt() to (keysLeft + it.face.right).toInt() })
        }
        val bands = listOf(1587 to 1675, 1697 to 1785, 1808 to 1896, 1919 to 2007)
        bands.forEachIndexed { r, (top, bottom) ->
            for (box in grid.rows[r]) {
                assertEquals(top.toFloat(), keysTop + box.face.top, 0f)
                assertEquals(bottom.toFloat(), keysTop + box.face.bottom, 0f)
            }
        }
        // Hits: the unrounded cells, 1.28 px in and 71.444 px a unit, reaching the key area's sides.
        val unitPx = (717f - 2f * FloatingGeometry.SIDE_PAD_REF) / 10f
        val row1 = grid.rows[0]
        assertEquals(0f, row1[0].hit.left, 0f)
        for (i in 1 until row1.size) assertEquals(FloatingGeometry.SIDE_PAD_REF + i * unitPx, row1[i].hit.left, 1e-3f)
        assertEquals(717f, row1.last().hit.right, 0f)
        assertEquals(0f, row1[0].hit.top, 0f)
        assertEquals((88.15f + 110.6667f) / 2f, row1[0].hit.bottom, 0.01f)
    }

    /**
     * Wherever the card goes (screens, Resize widths and heights, pages) the painted faces stay ordered,
     * within a pixel and a half of the faces (which are floored onto whole pixels) and inside the key area
     * across; stand-alone pads keep their faces.
     */
    @Test
    fun fillsStayCloseToTheFacesEverywhere() {
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
        val pages = listOf(
            letters,
            Layouts.letters(FieldKind.TEXT, numberRow = true),
            Layouts.letters(FieldKind.EMAIL, numberRow = false),
            Layouts.letters(FieldKind.URL, numberRow = false),
            Layouts.symbols(FieldKind.TEXT),
            Layouts.numbers(phone = false),
            Layouts.numbers(phone = true),
        )
        val screens = listOf(360f to 3f, 320f to 3f, 411f to 2.625f, 480f to 3f, 392f to 2.75f)
        for ((dp, density) in screens) for (fraction in listOf(FloatingState.MIN_WIDTH, FloatingState.DEFAULT_WIDTH, 0.85f, FloatingState.MAX_WIDTH)) {
            for (height in listOf(0.8f, 1f, 1.3f)) {
                val metrics = FloatingGeometry.metrics(density, dp, 2.2f * dp, height)
                val u = FloatingGeometry.unit(density, dp)
                val card = Math.round(dp * density * fraction)
                val width = FloatingGeometry.contentWidth(card, u)
                for (page in pages) {
                    val grid = KeyboardGeometry.layout(page, width, metrics, KeyboardGeometry.referenceWeights(page, letters))
                    val what = "$dp dp at $density, $fraction x $height, ${page.name}"
                    // At most the strip's last pixel row under row 1's top.
                    assertTrue("$what paint top ${grid.paintTop}", grid.paintTop in -1..0)
                    var above = Float.NEGATIVE_INFINITY
                    for (row in grid.rows) {
                        var left = 0f
                        for (box in row) {
                            val f = box.fill
                            if (page.standalonePad) {
                                assertEquals(what, box.face, f)
                                continue
                            }
                            assertTrue("$what ordered", f.left >= left && f.right > f.left && f.bottom > f.top && f.top > above)
                            left = f.right
                            for ((a, b, edge) in listOf(Triple(box.face.left, f.left, "left"), Triple(box.face.right, f.right, "right"), Triple(box.face.top, f.top, "top"), Triple(box.face.bottom, f.bottom, "bottom"))) {
                                assertTrue("$what fill $edge $b vs face $a", abs(a - b) <= 1.5f)
                            }
                        }
                        if (!page.standalonePad) {
                            above = row[0].fill.bottom
                            assertTrue(what, row.last().fill.right <= width)
                        }
                    }
                }
            }
        }
    }

    /**
     * r21 (R21-05b): the floating hints shrink to [KeyLabels.FLOATING_HINT_SCALE] about the ink's middle
     * across and its baseline. r20c panel_floating, ink per digit 1-0: Gboard light 29 48 48 47 51 49 35
     * 59 49 57, Frog 33 54 56 54 60 56 41 68 57 65; dark Gboard 25 40 42 40 44 42 31 50 42 49, Frog 28 46
     * 48 46 51 48 35 57 49 55. Frog's '2' x 475-485, rows 1593-1609 against Gboard's 476-484, 1594-1608.
     */
    @Test
    fun floatingHintsShrinkOntoGboardsInk() {
        assertEquals(0.93f, KeyLabels.hintScale(KeyArea.FLOATING), 0f)
        assertEquals(1f, KeyLabels.hintScale(KeyArea.DOCKED), 0f)
        assertEquals(1f, KeyLabels.hintScale(KeyArea.ONE_HANDED), 0f)
        // About 0.65 of the docked hints (Gboard's 15-16 rows against 23-24).
        assertEquals(0.65f, FloatingGeometry.LABEL_SCALE * KeyLabels.FLOATING_HINT_SCALE, 0.01f)
        val k = KeyLabels.FLOATING_HINT_SCALE
        val gLight = intArrayOf(29, 48, 48, 47, 51, 49, 35, 59, 49, 57)
        val fLight = intArrayOf(33, 54, 56, 54, 60, 56, 41, 68, 57, 65)
        val gDark = intArrayOf(25, 40, 42, 40, 44, 42, 31, 50, 42, 49)
        val fDark = intArrayOf(28, 46, 48, 46, 51, 48, 35, 57, 49, 55)
        for ((g, f) in listOf(gLight to fLight, gDark to fDark)) for (i in g.indices) {
            val ink = f[i] * k * k
            assertTrue("digit ${(i + 1) % 10}: $ink against ${g[i]}", abs(ink / g[i] - 1f) <= 0.06f)
        }
        // The '2' about its pivot: its ink right (485) on the anchor, card px (0.7 screen px per reference px).
        val unit = 0.7f
        val anchor = 485.5f
        val pivotX = KeyLabels.hintPivotX(anchor, unit)
        val baseline = 1609.5f
        fun scaled(x: Float, pivot: Float) = pivot + k * (x - pivot)
        // The middle across stays within a tenth of a pixel, the bottom on the baseline, the top a pixel lower.
        assertEquals(480.5f, scaled(480.5f, pivotX), 0.1f)
        assertEquals(baseline, scaled(baseline, baseline), 0f)
        val top = scaled(1593f, baseline)
        assertEquals(1594f, top, 0.25f)
        // Narrower by about a third of a pixel on each side, toward Gboard's 476-484 from 475-485.
        val left = scaled(475f, pivotX) - 475f
        val right = 486f - scaled(486f, pivotX)
        assertTrue("left in by $left", left in 0.3f..0.45f)
        assertTrue("right in by $right", right in 0.3f..0.45f)
    }
}
