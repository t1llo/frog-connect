package xyz.beffa.frog.companion.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Gboard clips the measured grid glyphs ([EmojiClip]) to a box as wide as their bounds, centred on
 * the cell ([EmojiFont.cellClipHalfWidth]). Bounds below are getTextBounds' left and right of the system
 * Noto Color Emoji at the grid's text size (89.72 px, 9600/107), from the font's clip boxes; the
 * advance is 1275/1024 em (111.71 px). The expected edges are skin_tone__gboard's (r17c, r18c, both
 * themes): cell centres 73.33, 190, 656.67 and 773.33 (columns 0, 1, 5 and 6 of nine 116.67 px cells
 * from x = 15).
 */
class EmojiClipTest {
    private val size = 9600f / 107f
    private val advance = 1275f / 1024f * size

    /** The placements are the [EmojiFont] singleton's: none may outlive the test that installs it. */
    @After fun clearPlacements() {
        EmojiFont.clearPlacements()
    }

    private val catalog by lazy { EmojiCatalog.parse(File("src/main/assets/emoji/emoji.txt").readText()) }

    @Test fun onlyTheMeasuredCellsAndTheirVariantsAreClipped() {
        val members = EmojiClip.members(catalog)
        for (e in EmojiClip.CELLS) {
            val cell = catalog.cellOf(e)!!
            assertTrue(e, cell.emoji in members)
            assertTrue(e, members.containsAll(cell.variants))
        }
        // 🧗, 🙋, 🧏 and 🧜 with five tones and two genders in each (18 each), 🏃 also facing right (36).
        assertEquals(4 * 18 + 36, members.size)
        // Glyphs whose bounds also sit off their advance's centre but that no Gboard capture shows cut
        // (speakers, cup with straw, pushing hand, boomerang, vulcan salute) and the reference face.
        for (e in listOf("🔈", "🔉", "🥤", "🫷", "🪃", "🖖", "🤚", "🧎", "🥳", "😀")) assertFalse(e, e in members)
    }

    private fun half(left: Int, right: Int) = EmojiFont.cellClipHalfWidth(advance, left, right)

    /** The first and last whole pixel column Gboard keeps, for a cell centred on [cx]. */
    private fun kept(cx: Float, half: Float): Pair<Int, Int> =
        Math.floor((cx - half + 0.5f).toDouble()).toInt() to Math.floor((cx + half + 0.5f).toDouble()).toInt() - 1

    @Test fun offCentreGlyphsGetGboardsCutEdges() {
        // Person climbing: the rock is cut at x = 153 (Frog drew it from 140).
        assertEquals(37f, half(5, 79))
        assertEquals(153, kept(190f, half(5, 79)).first)
        // Person raising hand: cut at 143 (Frog 140).
        assertEquals(143, kept(190f, half(5, 99)).first)
        // Deaf person: the last column kept is 118 (Frog drew to 122).
        assertEquals(118, kept(73.333f, half(16, 107)).second)
        // Person running: 691 (Frog 693).
        assertEquals(691, kept(656.667f, half(25, 96)).second)
        // Merperson: 799 (Frog 806).
        assertEquals(799, kept(773.333f, half(39, 93)).second)
    }

    @Test fun centredGlyphsAreNotClipped() {
        // Bounds within a pixel of the advance's centre: nothing to clip.
        assertEquals(0f, half(5, 107))
        assertEquals(0f, half(6, 106))
        assertEquals(0f, half(5, 105))
        // Empty bounds or no advance.
        assertEquals(0f, half(0, 0))
        assertEquals(0f, EmojiFont.cellClipHalfWidth(0f, 5, 79))
    }

    /** Records where text is drawn and the clip in force then. The mockable android.jar is empty. */
    private class RecordingCanvas : Canvas() {
        val draws = ArrayList<String>()
        private var clip: String? = null
        private var depth = 0

        override fun save(): Int = depth++

        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float): Boolean {
            clip = "$left..$right"
            return true
        }

        override fun restoreToCount(saveCount: Int) {
            depth = saveCount
            clip = null
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            draws.add("$text@$x clip=${clip ?: "none"}")
        }
    }

    /**
     * The grid's paint at [size]. measureText gives [advance] (0 by default, so a recorded pen is the
     * cell's centre); text size and alignment are recorded as drawRaster sets and restores them.
     */
    private class FakePaint(private var size: Float = 9600f / 107f, private val advance: Float = 0f) : Paint() {
        private var align: Align = Align.LEFT
        override fun getTextSize(): Float = size
        override fun setTextSize(textSize: Float) {
            size = textSize
        }
        override fun measureText(text: String): Float = advance
        override fun getTextAlign(): Align = align
        override fun setTextAlign(align: Align) {
            this.align = align
        }
    }

    /** Records each draw's pen, text size and alignment. */
    private class RasterCanvas : Canvas() {
        val draws = ArrayList<String>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            draws.add("$x $y ${paint.textSize} ${paint.textAlign}")
        }
    }

    @Test fun theRasterIsScaledAboutTheCentredPen() {
        // Laid out at 89.72 px the advance is 111 px (a whole-pixel layout size, 89), so the pen sits
        // where a centred draw puts it; only the raster is drawn larger, at Gboard's 90 px.
        val canvas = RasterCanvas()
        val paint = FakePaint(size, 111f).apply { textAlign = Paint.Align.CENTER }
        EmojiFont.drawRaster(canvas, "😀", 190f, 1846f, paint)
        assertEquals(listOf("134.5 1846.0 ${size * EmojiPanelLayout.GLYPH_SIZE_FACTOR} LEFT"), canvas.draws)
        // The paint is left as it was: the next cell's placement lookup, clip and baseline use 89.72.
        assertEquals(size, paint.textSize, 0f)
        assertEquals(Paint.Align.CENTER, paint.textAlign)
    }

    @Test fun cellsDrawThroughTheScaledRasterAndLookUpPlacementsAtTheLayoutSize() {
        // A drop installed at the layout size applies exactly (a whole pixel), though the raster is drawn larger.
        EmojiFont.install(size, mapOf("🥰" to 1), emptyMap())
        val canvas = RasterCanvas()
        val paint = FakePaint(size, 111f)
        EmojiFont.drawInCell(canvas, "🥰", 73.33333f, 1846f, paint, nudge = false)
        assertEquals(listOf("${73.33333f - 55.5f} 1847.0 ${size * EmojiPanelLayout.GLYPH_SIZE_FACTOR} LEFT"), canvas.draws)
        assertEquals(size, paint.textSize, 0f)
    }

    @Test fun drawInCellClipsTheClimberAtGboardsEdgeAndNothingElse() {
        EmojiFont.measure(catalog) // installs the nudge set; no size is registered in a JVM test
        val climbers = catalog.cellOf("🧗")!!.let { (listOf(it.emoji) + it.variants).distinct() }
        val womanMedium = climbers.single { "\uD83C\uDFFD" in it && "\u2640" in it }
        EmojiFont.install(size, emptyMap(), climbers.associateWith { 37f })
        val canvas = RecordingCanvas()
        val paint = FakePaint()
        // Grid cell 1: drawn one pixel left (a People cell), clipped to 153..227 about the cell centre.
        EmojiFont.drawInCell(canvas, "🧗", 190f, 1846f, paint)
        EmojiFont.drawInCell(canvas, womanMedium, 190f, 1846f, paint)
        // Every other emoji draws as before: unclipped, at its own (nudged or not) x.
        EmojiFont.drawInCell(canvas, "🙇", 190f, 1846f, paint)
        EmojiFont.drawInCell(canvas, "😀", 190f, 1846f, paint)
        // The strip's path is never clipped.
        EmojiFont.drawCentered(canvas, "🧗", 190f, 1846f, paint)
        assertEquals(
            listOf(
                "🧗@189.0 clip=153.0..227.0",
                "$womanMedium@189.0 clip=153.0..227.0",
                "🙇@189.0 clip=none",
                "😀@190.0 clip=none",
                "🧗@190.0 clip=none",
            ),
            canvas.draws,
        )
        assertEquals(Paint.Align.LEFT, paint.textAlign)
        // The climber, its five tones, and the woman and man in each tone.
        assertEquals(18, climbers.size)
    }

    @Test fun aShrunkPopupScalesTheClip() {
        EmojiFont.install(size, emptyMap(), mapOf("🧗" to 37f))
        val canvas = RecordingCanvas()
        val paint = FakePaint(9600f / 107f / 2f)
        EmojiFont.drawInCell(canvas, "🧗", 100f, 500f, paint, nudge = false)
        // Half the size, half the clip (18.5 px): edges rounded to whole pixels, 82..119.
        assertEquals(listOf("🧗@100.0 clip=82.0..119.0"), canvas.draws)
        assertTrue(catalog.cellOf("🧗") != null)
    }
}
