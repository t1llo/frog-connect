package xyz.beffa.frog.companion.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EmojiNudgeTest {
    private val catalog by lazy { EmojiCatalog.parse(File("src/main/assets/emoji/emoji.txt").readText()) }
    private val members by lazy { EmojiNudge.members(catalog) }

    @Test fun peopleCellsAndAllTheirVariantsAreMembers() {
        val bowing = catalog.cellOf("🙇")!! // the skin_tone scene's long-pressed first cell
        assertTrue(bowing.emoji in members)
        assertTrue(bowing.variants.size > 1)
        for (v in bowing.variants) assertTrue(v, v in members)
        assertTrue("🙇🏽" in members)
        assertTrue("🙋" in members && "🙋🏿‍♀️" in members)
        // Toneless People cells too.
        assertTrue("🤺" in members && "🧌" in members)
        val people = catalog.categories.filter { it.group == EmojiCatalog.Group.PEOPLE }.flatMap { it.cells }
        assertTrue(people.all { c -> c.emoji in members && c.variants.all { it in members } })
    }

    @Test fun theMeasuredGlyphsOutsidePeopleAreMembers() {
        for (e in listOf("🥳", "🙂‍↕️", "🫡", "🧶", "🐱", "😹", "😻", "🐛")) assertTrue(e, e in members)
        // Spelled as the catalog spells them, so the grid's and search's strings hit.
        for (e in EmojiNudge.EXTRA) assertEquals(e, catalog.cellOf(e)?.emoji)
    }

    @Test fun everythingElseIsNotAMember() {
        for (e in listOf("😀", "🤗", "🫠", "🍕", "🇨🇭", "😸", "😺", "🐈", "🐯", "😿")) assertFalse(e, e in members)
        val people = catalog.categories.filter { it.group == EmojiCatalog.Group.PEOPLE }
            .flatMap { c -> c.cells.flatMap { listOf(it.emoji) + it.variants } }.toSet()
        assertEquals(people + EmojiNudge.EXTRA, members)
    }

    /** Records where text is drawn. The mockable android.jar's constructors are empty. */
    private class RecordingCanvas : Canvas() {
        val xs = ArrayList<Float>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            xs.add(x)
        }
    }

    /** measureText gives 0, so a recorded pen is the x the glyph is centred on. */
    private class FakePaint : Paint() {
        private var align: Align = Align.LEFT
        private var size = 89.72f
        override fun getTextSize(): Float = size
        override fun setTextSize(textSize: Float) {
            size = textSize
        }
        override fun measureText(text: String): Float = 0f
        override fun getTextAlign(): Align = align
        override fun setTextAlign(align: Align) {
            this.align = align
        }
    }

    @Test fun cellsDrawMembersOnePixelLeftAndTheStripDoesNot() {
        // No text size is registered in a JVM test, so measure only installs the nudge set.
        EmojiFont.measure(catalog)
        val canvas = RecordingCanvas()
        val paint = FakePaint()
        EmojiFont.drawInCell(canvas, "🙇🏽", 180f, 1400f, paint)
        EmojiFont.drawInCell(canvas, "🥳", 180f, 1400f, paint)
        EmojiFont.drawInCell(canvas, "😀", 180f, 1400f, paint)
        EmojiFont.drawInCell(canvas, "🍕", 180f, 1400f, paint)
        // The strip's path: drawCentered, unmoved for members too.
        EmojiFont.drawCentered(canvas, "🥳", 180f, 1400f, paint)
        EmojiFont.drawCentered(canvas, "🙇", 180f, 1400f, paint)
        assertEquals(listOf(179f, 179f, 180f, 180f, 180f, 180f), canvas.xs)
        assertEquals(Paint.Align.LEFT, paint.textAlign)
    }

    @Test fun thePopupDrawsPeopleFormsAtItsOwnOffsetOnly() {
        // The skin-tone popup already sits its glyphs POPUP_GLYPH_DX_DP (-1 px at 3 px per dp) left of
        // each cell's centre, which matches Gboard (r14c, r16c); the nudge must not add a second pixel.
        EmojiFont.measure(catalog)
        val canvas = RecordingCanvas()
        val paint = FakePaint()
        val centerX = 106f
        val glyphDx = EmojiPanelLayout.POPUP_GLYPH_DX_DP * 3f
        for (e in catalog.cellOf("🙇")!!.variants) {
            EmojiFont.drawInCell(canvas, e, centerX + glyphDx, 1100f, paint, nudge = false)
        }
        EmojiFont.drawInCell(canvas, "👍🏽", centerX + glyphDx, 1100f, paint, nudge = false)
        assertTrue(canvas.xs.isNotEmpty())
        for (x in canvas.xs) assertEquals(centerX - 1f, x, 1e-4f)
    }
}
