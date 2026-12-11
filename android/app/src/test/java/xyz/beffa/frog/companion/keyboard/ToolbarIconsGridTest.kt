package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * The strip's ⊞ glyph ([ToolbarIcons.Kind.GRID]) in its 24-unit box, against Gboard's on r14c rest_text
 * (both themes): 48 px across at x 45-93, y 1557-1605 at 3x, in a 22.4 dp box (2.8 px per unit).
 */
class ToolbarIconsGridTest {
    private val pxPerUnit = 22.4f * 3f / 24f

    private fun square(i: Int, hole: Boolean) = FloatArray(5).also { ToolbarIcons.gridSquare(i, hole, it) }

    @Test fun squaresAreCentredOnTheBoxDiagonals() {
        val expected = listOf(12f - 4.822f to 12f - 4.822f, 12f + 4.822f to 12f - 4.822f,
            12f - 4.822f to 12f + 4.822f, 12f + 4.822f to 12f + 4.822f)
        for (i in 0 until 4) {
            for (hole in listOf(false, true)) {
                val q = square(i, hole)
                assertEquals(expected[i].first, (q[0] + q[2]) / 2f, 1e-5f)
                assertEquals(expected[i].second, (q[1] + q[3]) / 2f, 1e-5f)
            }
        }
    }

    @Test fun sidesAndRadiiAreTheFourSquareRefit() {
        // The refit of all four squares together to r14c rest_text, walls widened 0.01 unit a side, not
        // the single top-left square's fit (outer 7.371 r 1.875, hole 4.086 r 0.825, a 4.6 px wall):
        // offline the refit scores docked SAD 6729 and coverage 1113 against that fit's 8805 and 1099.
        for (i in 0 until 4) {
            val outer = square(i, hole = false)
            val hole = square(i, hole = true)
            assertEquals(7.397f, outer[2] - outer[0], 1e-5f)
            assertEquals(7.397f, outer[3] - outer[1], 1e-5f)
            assertEquals(2.002f, outer[4], 0f)
            assertEquals(4.046f, hole[2] - hole[0], 1e-5f)
            assertEquals(4.046f, hole[3] - hole[1], 1e-5f)
            assertEquals(0.85f, hole[4], 0f)
            // A 4.69 px wall at 3x (the single-square fit's: 4.60 px), the same on every side.
            val wall = (hole[0] - outer[0]) * pxPerUnit
            assertEquals(4.69f, wall, 0.02f)
            assertEquals(wall, (outer[3] - hole[3]) * pxPerUnit, 1e-4f)
        }
    }

    @Test fun glyphSpansGboardsFortyEightPixels() {
        val tl = square(0, hole = false)
        val br = square(3, hole = false)
        val span = (br[2] - tl[0]) * pxPerUnit
        assertEquals(48f, span, 0.5f)
        // Centred on the box, so centred on (69, 1581) when drawn there.
        assertEquals(24f, tl[0] + br[2], 1e-5f)
        assertEquals(24f, tl[1] + br[3], 1e-5f)
    }

    @Test fun evenOddFillGivesFourRings() {
        // An even-odd fill of the eight rounded squares is four rings only if each hole lies inside
        // its own square, corners included, and no two squares meet.
        for (i in 0 until 4) {
            val outer = square(i, hole = false)
            val hole = square(i, hole = true)
            assertTrue(hole[0] > outer[0] && hole[1] > outer[1] && hole[2] < outer[2] && hole[3] < outer[3])
            assertTrue(hole[4] <= outer[4])
            assertTrue(outer[0] >= 0f && outer[1] >= 0f && outer[2] <= 24f && outer[3] <= 24f)
        }
        val gap = square(1, hole = false)[0] - square(0, hole = false)[2]
        assertTrue("gap $gap", gap > 2f)
        assertEquals(gap, square(2, hole = false)[1] - square(0, hole = false)[3], 1e-5f)
    }

    @Test fun inkAreaIsGboardsCoverage() {
        // Gboard's ⊞ ink sums to 1118-1121 px of full coverage in x 40-98, y 1552-1610.
        fun area(side: Float, r: Float) = side * side - (4f - PI.toFloat()) * r * r
        val ring = area(7.397f, 2.002f) - area(4.046f, 0.85f)
        val px = 4f * ring * pxPerUnit * pxPerUnit
        assertEquals(1121f, px, 1121f * 0.02f)
    }

    @Test fun paletteIsTheMaterialSymbolCentredAtGboardsSize() {
        // The symbol's disc spans 100 to 860 on its 960-unit grid both ways (y from -860 to -100).
        val left = ToolbarIcons.symbolToBox(100f, yAxis = false)
        val right = ToolbarIcons.symbolToBox(860f, yAxis = false)
        val top = ToolbarIcons.symbolToBox(-860f, yAxis = true)
        val bottom = ToolbarIcons.symbolToBox(-100f, yAxis = true)
        // Centred on the box, so on the tool's centre when drawn.
        assertEquals(24f, left + right, 1e-4f)
        assertEquals(24f, top + bottom, 1e-4f)
        // 50 px across at 3x, Gboard's palette (rest_text, x 828-878).
        assertEquals(50f, (right - left) * pxPerUnit, 0.1f)
        assertEquals(50f, (bottom - top) * pxPerUnit, 0.1f)
        assertEquals(0.94f, ToolbarIcons.PALETTE_SCALE, 0f)
    }

    @Test fun palettePathIsTheSymbolAsPublished() {
        // Material Symbols palette, Outlined w300 fill 24 px: the disc and its four wells, five closed
        // contours, on the 960-unit grid.
        val d = ToolbarIcons.PALETTE_PATH
        assertTrue(d.startsWith("M479.23-100q-77.77 0-146.92-29.96"))
        assertTrue(d.endsWith("Q678.62-450 700-450Z"))
        assertEquals(1080, d.length)
        assertEquals(5, d.count { it == 'Z' })
        assertEquals(960f, ToolbarIcons.SYMBOL_GRID, 0f)
    }
}
