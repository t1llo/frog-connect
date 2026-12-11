package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * One-handed mode against Gboard measured on a 1080 x 2412 px, 480 dpi (360 dp) screen with the
 * keyboard on the right: keys spanning x 138-1061 (81-82 px wide, 93.5 px pitch), rows from y 1751
 * at a 131 px pitch, the keyboard top at y 1608 and the controls centred at x 66.
 */
class OneHandedTest {
    private fun near(expected: Float, actual: Float, what: String, tolerance: Float = 1f) =
        assertTrue("$what: expected $expected ±$tolerance, was $actual", abs(expected - actual) <= tolerance)

    @Test fun offUsesTheFullWidth() {
        val s = OneHandedGeometry.compute(1080, OneHandedSide.OFF, minRailPx = 150)
        assertEquals(OneHandedGeometry.Spans(0, 1080, 1080, 0), s)
    }

    @Test fun rightSideKeepsTheKeysOnTheRight() {
        val s = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        assertEquals(0, s.railLeft)
        assertEquals(s.railRight, s.keysLeft)
        assertEquals(OneHandedGeometry.Spans(keysLeft = 126, keysWidth = 948, railLeft = 0, railWidth = 126), s)
        // A 6 px gap at the screen edge.
        assertEquals(1074, s.keysRight)
    }

    @Test fun leftSideMirrorsRight() {
        val r = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        val l = OneHandedGeometry.compute(1080, OneHandedSide.LEFT, minRailPx = 90)
        assertEquals(1080 - r.keysRight, l.keysLeft)
        assertEquals(r.keysWidth, l.keysWidth)
        assertEquals(l.keysRight, l.railLeft)
        assertEquals(1080, l.railRight)
        assertEquals(r.railWidth, l.railWidth)
    }

    @Test fun railNeverGetsTooNarrowNorTooWide() {
        val narrow = OneHandedGeometry.compute(500, OneHandedSide.LEFT, minRailPx = 144)
        assertEquals(144, narrow.railWidth)
        assertEquals(500, narrow.keysLeft + narrow.keysWidth + narrow.railWidth)
        val tiny = OneHandedGeometry.compute(200, OneHandedSide.LEFT, minRailPx = 144)
        assertTrue(tiny.keysWidth >= tiny.railWidth)
        assertEquals(200, tiny.keysLeft + tiny.keysWidth + tiny.railWidth)
    }

    @Test fun touchesInTheEdgeGapGoJustInsideTheKeyboard() {
        val r = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        assertEquals(1073.5f, OneHandedGeometry.edgeTouchX(1078f, r, OneHandedSide.RIGHT), 0f)
        assertTrue(OneHandedGeometry.edgeTouchX(1000f, r, OneHandedSide.RIGHT).isNaN())
        val l = OneHandedGeometry.compute(1080, OneHandedSide.LEFT, minRailPx = 90)
        assertEquals(6.5f, OneHandedGeometry.edgeTouchX(2f, l, OneHandedSide.LEFT), 0f)
        assertTrue(OneHandedGeometry.edgeTouchX(200f, l, OneHandedSide.LEFT).isNaN())
    }

    /** The theme's metrics for the narrowed layout give Gboard's bar, rows and keyboard top, on both sides. */
    @Test fun keyboardShrinksLikeGboardAt360dp() {
        val m = KeyboardMetrics(
            density = 3f,
            widthDp = OneHandedGeometry.layoutWidthDp(360),
            heightDp = 804f,
            heightFactor = OneHandedGeometry.ROW_SCALE,
        )
        near(143f, m.stripHeight, "bar height")
        val right = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), right.keysWidth, m, oneHanded = true)
        assertEquals(517, grid.height)
        // Above Frog's 48 dp nav padding the keyboard ends at y 2268, as Gboard's does.
        val keysTop = 2268f - grid.height
        near(1751f, keysTop, "first row top")
        near(1608f, keysTop - m.stripHeight, "keyboard top")
        val rowTops = listOf(1751f, 1882f, 2012f, 2144f)
        rowTops.forEachIndexed { r, top -> near(top, keysTop + grid.rows[r][0].face.top, "row ${r + 1} top") }
        near(105f, grid.rows[0][0].face.height, "row height")
        near(2253f, keysTop + grid.rows[3][0].face.bottom, "bottom row bottom")
        // Keys 81-82 px wide at Gboard's x 138-1061 on the right, mirrored on the left.
        for (side in listOf(OneHandedSide.RIGHT, OneHandedSide.LEFT)) {
            val s = OneHandedGeometry.compute(1080, side, minRailPx = 90)
            val row = grid.rows[0]
            val first = if (side == OneHandedSide.RIGHT) 138f else 1080f - 1062f
            near(first, s.keysLeft + row.first().face.left, "$side first key left")
            near(first + 924f, s.keysLeft + row.last().face.right, "$side last key right")
            row.forEach { near(81.5f, it.face.width, "$side key width", 1.5f) }
            near(93.6f, (row.last().face.left - row.first().face.left) / 9f, "$side key pitch", 0.5f)
        }
    }

    /**
     * Gboard's one-handed key faces (panel_onehanded, keyboard on the right) are 81.5 px wide at a
     * 93.6 px pitch with anti-aliased edges; rounded, they cover these pixel columns (inclusive).
     */
    @Test fun keyEdgesMatchGboardsAt360dp() {
        val m = KeyboardMetrics(
            density = 3f,
            widthDp = OneHandedGeometry.layoutWidthDp(360),
            heightDp = 804f,
            heightFactor = OneHandedGeometry.ROW_SCALE,
        )
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
        val right = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        val grid = KeyboardGeometry.layout(letters, right.keysWidth, m, oneHanded = true)
        fun cols(box: KeyBox) = (right.keysLeft + box.face.left).toInt() to (right.keysLeft + box.face.right).toInt() - 1
        // Shift, z … m, Delete at y 2040.
        val zRow = listOf(138 to 265, 278 to 359, 372 to 453, 466 to 546, 559 to 640, 653 to 733, 746 to 827, 840 to 921, 934 to 1061)
        assertEquals(zRow, grid.rows[2].map(::cols))
        // The space bar at y 2200 spans c..n.
        val space = letters.rows[3].indexOfFirst { it.type == KeyType.SPACE }
        assertEquals(466 to 827, cols(grid.rows[3][space]))
        // Rows are rounded too: Gboard's second row covers y 1881.7-1986.6, its bottom row 2144.3-2252.6.
        val keysTop = 2268 - grid.height
        assertEquals(1882 to 1986, keysTop + grid.rows[1][0].face.top.toInt() to keysTop + grid.rows[1][0].face.bottom.toInt() - 1)
        near(2144f, keysTop + grid.rows[3][0].face.top, "bottom row top", 0f)
        // Laid out as a full-width keyboard the same metrics snap to whole-pixel cells, short of Gboard's.
        val floored = KeyboardGeometry.layout(letters, right.keysWidth, m)
        assertEquals(278 to 357, cols(floored.rows[2][1]))
    }

    /**
     * r20: Gboard paints its one-handed faces at fractional edges, anti-aliased (r19c panel_onehanded,
     * dark; light agrees within 0.05 px). Frog paints [KeyBox.fill] there, while the faces the labels,
     * previews and glide centres use stay on r19's whole pixels. Shift and Delete were read against
     * their own (function key) colour: against a letter key's they misread as 138.0-266.57 and
     * 933.43-1062.0. Vertically the fills are Gboard's docked whole-pixel rows shrunk by 13/15
     * ([OneHandedFill]); Frog's own unrounded rows are up to 0.38 px off (1751.0-1855.99, 1881.95-1986.95,
     * 2012.91-2117.90, 2143.86-2252.32).
     */
    @Test fun faceFillsLandOnGboardsFractionalEdgesAt360dp() {
        val m = KeyboardMetrics(
            density = 3f,
            widthDp = OneHandedGeometry.layoutWidthDp(360),
            heightDp = 804f,
            heightFactor = OneHandedGeometry.ROW_SCALE,
        )
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
        val right = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        val grid = KeyboardGeometry.layout(letters, right.keysWidth, m, oneHanded = true)
        val keysTop = 2268f - grid.height
        val tol = 0.15f
        fun xs(row: Int, col: Int, l: Float, r: Float) {
            val f = grid.rows[row][col].fill
            near(l, right.keysLeft + f.left, "row ${row + 1} key ${col + 1} fill left", tol)
            near(r, right.keysLeft + f.right, "row ${row + 1} key ${col + 1} fill right", tol)
        }
        val row1 = listOf(
            138.0f to 219.57f, 231.67f to 313.14f, 325.24f to 406.76f, 418.86f to 500.33f, 512.43f to 594.0f,
            606.0f to 687.57f, 699.67f to 781.14f, 793.24f to 874.76f, 886.86f to 968.33f, 980.43f to 1062.0f,
        )
        val row2 = listOf(
            184.86f to 266.33f, 278.43f to 360.0f, 372.0f to 453.57f, 465.67f to 547.14f, 559.24f to 640.76f,
            652.86f to 734.33f, 746.43f to 828.0f, 840.0f to 921.57f, 933.67f to 1015.14f,
        )
        row1.forEachIndexed { i, (l, r) -> xs(0, i, l, r) }
        row2.forEachIndexed { i, (l, r) -> xs(1, i, l, r) }
        xs(2, 0, 138.06f, 266.31f)
        row2.subList(1, 8).forEachIndexed { i, (l, r) -> xs(2, i + 1, l, r) }
        xs(2, 8, 933.69f, 1061.94f)
        val space = letters.rows[3].indexOfFirst { it.type == KeyType.SPACE }
        xs(3, space - 1, 372.0f, 453.57f)
        xs(3, space, 465.67f, 828.0f)
        // Gboard's row 1 top is 1750.81, 0.19 px above the key view (r21: r20c 1750.82 light, 1750.81 dark).
        val bands = listOf(1750.81f to 1855.67f, 1881.67f to 1986.57f, 2012.57f to 2118.24f, 2144.24f to 2252.62f)
        bands.forEachIndexed { r, (top, bottom) ->
            grid.rows[r].forEach {
                near(top, keysTop + it.fill.top, "row ${r + 1} fill top", tol)
                near(bottom, keysTop + it.fill.bottom, "row ${r + 1} fill bottom", tol)
            }
        }
        // The faces stay r19's: whole pixels, rows 1751-1856, 1882-1987, 2013-2118, 2144-2252.
        val faceBands = listOf(1751 to 1856, 1882 to 1987, 2013 to 2118, 2144 to 2252)
        faceBands.forEachIndexed { r, (top, bottom) ->
            assertEquals("row ${r + 1} face top", top.toFloat(), keysTop + grid.rows[r][0].face.top, 0f)
            assertEquals("row ${r + 1} face bottom", bottom.toFloat(), keysTop + grid.rows[r][0].face.bottom, 0f)
        }
        // r21 (R21-09): row 1's painted top within 0.05 px of Gboard's, above the view's top: the key view
        // paints the pixel row above it, over the strip's last ([KeyGrid.paintTop], allowKeysToPaintAbove).
        for (box in grid.rows[0]) {
            near(1750.82f, keysTop + box.fill.top, "row 1 fill top", 0.05f)
            assertTrue(box.fill.top < 0f && box.fill.top >= -OneHandedFill.MAX_SHIFT)
        }
        assertEquals(-1, grid.paintTop)
        val row1Faces = listOf(138 to 220, 232 to 313, 325 to 407, 419 to 500, 512 to 594, 606 to 688, 700 to 781, 793 to 875, 887 to 968, 980 to 1062)
        assertEquals(row1Faces, grid.rows[0].map { (right.keysLeft + it.face.left).toInt() to (right.keysLeft + it.face.right).toInt() })
        for (row in grid.rows) for (box in row) assertEquals(box.face, box.fill.rounded().copy(top = box.face.top, bottom = box.face.bottom))
    }

    /**
     * On other screens, densities, heights and pages the fills stay ordered, inside the key view (row 1's
     * top at most [OneHandedFill.MAX_SHIFT] above it) and within a pixel of the faces vertically: half a
     * pixel from Frog's unrounded edge
     * ([OneHandedFill.MAX_SHIFT]) plus the face's rounding. Unbounded, the model put row 2 1.77 px above
     * its face at 411 dp and density 2.625.
     */
    @Test fun faceFillsStayCloseToTheFacesEverywhere() {
        val screens = listOf(320 to 3f, 360 to 3f, 411 to 3f, 480 to 3f, 360 to 2.625f, 411 to 2.625f, 392 to 2.75f, 411 to 3.5f)
        for ((screenDp, density) in screens) for (preset in KeyboardHeight.entries) {
            val m = KeyboardMetrics.forScreen(density, screenDp.toFloat(), 2.2f * screenDp, screenDp.toFloat(), KeyboardGeometry.presetFactor(preset), OneHandedGeometry.layoutWidthDp(screenDp))
            val width = OneHandedGeometry.compute(Math.round(screenDp * density), OneHandedSide.RIGHT, minRailPx = 90).keysWidth
            val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
            val pages = listOf(letters, Layouts.letters(FieldKind.TEXT, numberRow = true), Layouts.symbols(FieldKind.TEXT), Layouts.numbers(phone = false), Layouts.numbers(phone = true))
            for (page in pages) {
                val grid = KeyboardGeometry.layout(page, width, m, KeyboardGeometry.referenceWeights(page, letters), oneHanded = true)
                assertTrue("$screenDp dp at $density ${preset.name} ${page.name} paint top", grid.paintTop in -1..0)
                var above = Float.NEGATIVE_INFINITY
                for (row in grid.rows) {
                    val f = row[0].fill
                    val what = "$screenDp dp at $density ${preset.name} ${page.name}"
                    assertTrue("$what rows ordered", f.top >= -OneHandedFill.MAX_SHIFT && f.top > above && f.bottom > f.top)
                    above = f.bottom
                    for (box in row) {
                        near(box.face.top, box.fill.top, "$what fill top", 1f)
                        near(box.face.bottom, box.fill.bottom, "$what fill bottom", 1f)
                        near(box.face.left, box.fill.left, "$what fill left", 0.5f)
                        near(box.face.right, box.fill.right, "$what fill right", 0.5f)
                    }
                }
                assertTrue(grid.rows.last()[0].fill.bottom <= grid.height)
            }
        }
    }

    /** The side margin is the full keyboard's on any width, including where the 320-440 dp clamp bites one width only. */
    @Test fun sidePadIsTheFullKeyboardsOnEveryWidth() {
        for (screenDp in listOf(320, 340, 360, 411, 480, 600)) {
            val full = KeyboardMetrics(density = 3f, widthDp = screenDp.toFloat(), heightDp = 900f)
            val narrowed = OneHandedGeometry.layoutWidthDp(screenDp)
            assertEquals("$screenDp dp", full.sidePad, OneHandedGeometry.sidePad(3f, narrowed), 1e-3f)
            val m = KeyboardMetrics(density = 3f, widthDp = narrowed, heightDp = 900f, heightFactor = OneHandedGeometry.ROW_SCALE)
            val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, numberRow = false), 948, m, oneHanded = true)
            val q = grid.rows[0].first().face.left
            near(full.sidePad + OneHandedGeometry.halfGap(m.halfGap), q, "$screenDp dp first key left", 0.5f)
        }
    }

    /** Gboard's one-handed bar (143 px from y 1608) centres its row 61.5 px down: the disc at y 1622-1716. */
    @Test fun barRowDropsLikeTheButtons() {
        val m = KeyboardMetrics(density = 3f, widthDp = OneHandedGeometry.layoutWidthDp(360), heightDp = 804f, heightFactor = OneHandedGeometry.ROW_SCALE)
        val cy = OneHandedGeometry.barRowCenter(m.stripRowCenter, oneHanded = true)
        near(61.5f, cy, "row centre", 0.25f)
        // Gboard's disc covers pixel rows 1622-1716, centred on y 1669.5.
        val r = 17f * 3f * OneHandedGeometry.STRIP_CONTROL_SCALE
        near(1669.5f, 1608f + cy, "disc centre", 0.25f)
        near(1622f, 1608f + cy - r, "disc top", 1f)
        near(1717f, 1608f + cy + r, "disc bottom edge", 1f)
        val full = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)
        assertEquals(full.stripRowCenter, OneHandedGeometry.barRowCenter(full.stripRowCenter, oneHanded = false), 0f)
    }

    @Test fun controlsSitInTheColumnLikeGboard() {
        val unit = OneHandedGeometry.referenceUnit(density = 3f, screenWidthDp = 360)
        assertEquals(1f, unit, 1e-4f)
        val right = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        assertEquals(66f, right.railLeft + OneHandedGeometry.buttonCenterX(right.railWidth, OneHandedSide.RIGHT, unit), 0.01f)
        val left = OneHandedGeometry.compute(1080, OneHandedSide.LEFT, minRailPx = 90)
        assertEquals(1080f - 66f, left.railLeft + OneHandedGeometry.buttonCenterX(left.railWidth, OneHandedSide.LEFT, unit), 0.01f)
        // Centres at y 1820, 1999 and 2178 for a key area from 1751 to 2268.
        val ys = listOf(1820f, 1999f, 2178f)
        ys.forEachIndexed { i, y -> near(y, OneHandedGeometry.buttonCenterY(i, 1751f, 2268f), "control $i y", 0.5f) }
        assertEquals(0, OneHandedGeometry.buttonAt(1800f, 1751f, 2268f))
        assertEquals(1, OneHandedGeometry.buttonAt(2050f, 1751f, 2268f))
        assertEquals(2, OneHandedGeometry.buttonAt(2250f, 1751f, 2268f))
        assertEquals(-1, OneHandedGeometry.buttonAt(1650f, 1751f, 2268f))
    }

    @Test fun edgeGapPointersMoveIntoTheKeyboardOthersStay() {
        val r = OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90)
        assertEquals(1073.5f, OneHandedGeometry.clampIntoKeyboard(1079f, r, OneHandedSide.RIGHT), 0f)
        assertEquals(500f, OneHandedGeometry.clampIntoKeyboard(500f, r, OneHandedSide.RIGHT), 0f)
        // A finger on the rail stays there.
        assertEquals(60f, OneHandedGeometry.clampIntoKeyboard(60f, r, OneHandedSide.RIGHT), 0f)
        val l = OneHandedGeometry.compute(1080, OneHandedSide.LEFT, minRailPx = 90)
        assertEquals(6.5f, OneHandedGeometry.clampIntoKeyboard(0f, l, OneHandedSide.LEFT), 0f)
        assertEquals(1020f, OneHandedGeometry.clampIntoKeyboard(1020f, l, OneHandedSide.LEFT), 0f)
        assertEquals(1079f, OneHandedGeometry.clampIntoKeyboard(1079f, r, OneHandedSide.OFF), 0f)
    }

    /** The controls follow the key area: below the bar, at the top on a stand-alone pad (no bar), and not lifted by a panel. */
    @Test fun controlsFollowTheKeyAreaTop() {
        assertEquals(143f, OneHandedGeometry.keyAreaTop(143, 0), 0f)
        // Bar collapsed on a number or phone pad: the key area starts at the top.
        val padTop = OneHandedGeometry.keyAreaTop(0, 0)
        assertEquals(0f, padTop, 0f)
        listOf(69f, 248f, 427f).forEachIndexed { i, y ->
            near(y, OneHandedGeometry.buttonCenterY(i, padTop, 517f), "pad control $i y", 0.5f)
        }
        assertEquals(0, OneHandedGeometry.buttonAt(60f, padTop, 517f))
        assertEquals(2, OneHandedGeometry.buttonAt(430f, padTop, 517f))
        // Emoji search bar under the bar: the key area starts lower.
        assertEquals(143f + 150f, OneHandedGeometry.keyAreaTop(143 + 150, 0), 0f)
        // The text-editing panel lifts itself 12 px over the bar with a negative margin.
        assertEquals(143f, OneHandedGeometry.keyAreaTop(131, -12), 0f)
    }

    /**
     * The bar's round buttons scaled by [OneHandedGeometry.STRIP_CONTROL_SCALE] land on Gboard's
     * 96 px circles with the grid at x 190.5 and the mic at x 1009.5 (keyboard on the right),
     * mirrored on the left.
     */
    @Test fun barControlsScaleLikeGboard() {
        val s = OneHandedGeometry.STRIP_CONTROL_SCALE
        near(96f, 2f * 17f * 3f * s, "bar circle diameter", 0.5f)
        val widthDp = OneHandedGeometry.layoutWidthDp(360)
        for (side in listOf(OneHandedSide.RIGHT, OneHandedSide.LEFT)) {
            val spans = OneHandedGeometry.compute(1080, side, minRailPx = 90)
            val w = spans.keysWidth.toFloat()
            val g = StripGeometry(w, 143f, 3f, widthDp / 411f, 70f, 9f, controlScale = s)
            val grid = spans.keysLeft + g.leftAnchorX
            val mic = spans.keysLeft + g.rightAnchorX
            val (wantGrid, wantMic) = if (side == OneHandedSide.RIGHT) 190.5f to 1009.5f else 1080f - 1009.5f to 1080f - 190.5f
            near(wantGrid, grid, "$side grid centre", 1f)
            near(wantMic, mic, "$side mic centre", 1f)
        }
    }

    @Test fun sidesSwitchAndPersistIds() {
        assertEquals(OneHandedSide.RIGHT, OneHandedSide.LEFT.other)
        assertEquals(OneHandedSide.LEFT, OneHandedSide.RIGHT.other)
        for (s in OneHandedSide.entries) assertEquals(s, OneHandedSide.byId(s.id))
        assertEquals(OneHandedSide.OFF, OneHandedSide.byId("garbage"))
    }

    @Test fun resizeFollowsTheHandleWithinLimits() {
        assertEquals(1.2f, KeyboardResize.scaleForDrag(1f, 600, 120f), 0.0001f)
        assertEquals(0.9f, KeyboardResize.scaleForDrag(1f, 600, -60f), 0.0001f)
        assertEquals(KeyboardResize.MAX_SCALE, KeyboardResize.scaleForDrag(1.2f, 600, 1000f), 0.0001f)
        assertEquals(KeyboardResize.MIN_SCALE, KeyboardResize.scaleForDrag(0.9f, 600, -1000f), 0.0001f)
    }

    @Test fun resizeSnapsBackToNormalNearTheDefault() {
        assertEquals(1f, KeyboardResize.scaleForDrag(1.1f, 660, -58f), 0.0001f)
        assertEquals(1f, KeyboardResize.clamp(Float.NaN), 0.0001f)
        assertEquals(720, KeyboardResize.heightFor(600, 1.2f))
        assertEquals(480, KeyboardResize.heightFor(600, 0.1f))
    }
}
