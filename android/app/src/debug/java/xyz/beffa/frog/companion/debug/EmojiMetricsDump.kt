package xyz.beffa.frog.companion.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.text.TextRunShaper
import android.media.ImageReader
import android.os.Build
import android.util.Log
import xyz.beffa.frog.companion.keyboard.EmojiCatalog
import xyz.beffa.frog.companion.keyboard.EmojiFont
import xyz.beffa.frog.companion.keyboard.EmojiInkScan
import xyz.beffa.frog.companion.keyboard.EmojiPanelLayout
import xyz.beffa.frog.companion.keyboard.emojiTextSize
import java.io.File
import java.util.Locale

/**
 * Debug-only metrics dump for the horizontal emoji placement study (parity ledger C49a, round 15):
 * for every cell of the captured Smileys and People grids, at the grid's own text size and column
 * centres, it writes what Skia reports and where the ink lands.
 *
 *     adb shell am broadcast -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.EmojiMetricsDump
 *     adb pull /sdcard/Android/data/com.tillo.frogcompanion/files/emoji_metrics.tsv
 *
 * Per cell (`M` lines): the catalog string's code points, measureText, the integer getTextBounds,
 * the shaped glyphs (id, x, float bounds from Font.getGlyphBounds) and the float origin the grid
 * draws at (cx - advance / 2, Paint.Align.CENTER). Per cell, render path and paint (`I` lines): the
 * ink extents and centroid on the light and dark grid backgrounds, scanned as emox.py scans the
 * captures. Both grids are drawn whole, as the panel draws them (one row of 9 cells per 135 px from
 * x = 5 dp), once through HWUI (HardwareRenderer, what the keyboard's views use) and once on a
 * software Bitmap canvas, with the grid's paint and with the H3 paint-flag variants, and as `panel`
 * through EmojiFont.drawRaster (the grid's pen, the raster at EmojiPanelLayout.glyphDrawSize).
 *
 * Extras (all optional): `--ef cellw`, `--ef padx` (px; default from the screen width and 5 dp),
 * `--ei count` (cells per grid, default 54), `--es skip '1F9D1 200D 1FA70,1FAC8'` (code points of emoji to
 * leave out, so the grids match a capture taken before a font update added them).
 */
class EmojiMetricsDump : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        val density = app.resources.displayMetrics.density
        val width = app.resources.displayMetrics.widthPixels
        val padX = intent.getFloatExtra("padx", 5f * density)
        val cellW = intent.getFloatExtra("cellw", (width - 2f * padX) / COLUMNS)
        val count = intent.getIntExtra("count", 54)
        val skip = intent.getStringExtra("skip")?.split(',')?.map { it.trim().uppercase() }?.toSet().orEmpty()
        Thread({
            try {
                val out = File(app.getExternalFilesDir(null), "emoji_metrics.tsv")
                out.bufferedWriter().use { w -> dump(app, density, width, padX, cellW, count, skip) { w.append(it).append('\n') } }
                Log.i(TAG, "wrote ${out.absolutePath}")
            } catch (t: Throwable) {
                Log.e(TAG, "emoji metrics dump failed", t)
            } finally {
                pending.finish()
            }
        }, "frog-emoji-dump").start()
    }

    private fun dump(
        context: Context, density: Float, width: Int, padX: Float, cellW: Float, count: Int, skip: Set<String>,
        line: (String) -> Unit,
    ) {
        val text = context.assets.open("emoji/emoji.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val catalog = EmojiCatalog.parse(text)
        val probe = Paint()
        val drawable = { e: String ->
            EmojiInkScan.codePoints(e) !in skip && runCatching { probe.hasGlyph(e) }.getOrDefault(false)
        }
        val size = emojiTextSize(32f * density)
        line(
            "# density $density width $width padx $padX cellw $cellW textSize $size " +
                "drawSize ${EmojiPanelLayout.glyphDrawSize(size)} sdk ${Build.VERSION.SDK_INT}",
        )
        line("# M grid r c cx emoji codepoints measure origin ibL ibT ibR ibB glyphs(id@x:fL,fT,fR,fB adv)")
        line("# I grid path paint bg r c inkL inkR inkTop inkBottom centroid")
        val variants = paints(size)
        for ((name, group) in GRIDS) {
            val items = EmojiInkScan.gridOf(catalog, group, count, drawable)
            val grid = variants.getValue("grid")
            for ((i, e) in items.withIndex()) {
                val r = i / COLUMNS
                val c = i % COLUMNS
                val cx = padX + (c + 0.5f) * cellW
                line(metrics(name, r, c, cx, e, grid))
            }
            for ((paintName, paint) in variants) {
                for (bg in BACKGROUNDS) {
                    for (path in listOf("hw", "sw")) {
                        val pixels = render(path, items, width, padX, cellW, paint, bg, paintName == "panel") ?: continue
                        for ((i, _) in items.withIndex()) {
                            val r = i / COLUMNS
                            val c = i % COLUMNS
                            val cx = padX + (c + 0.5f) * cellW
                            // The window emox.py scans: clear of the neighbours and the corner mark.
                            val ink = EmojiInkScan.scan(
                                pixels, width, bg, (cx - 56).toInt(), (cx + 52).toInt(),
                                r * ROW_PX + 2, (r + 1) * ROW_PX - 24,
                            )
                            val inkText = if (ink == null) "- - - - -" else
                                "${ink.left} ${ink.right} ${ink.top} ${ink.bottom} ${String.format(Locale.US, "%.3f", ink.centroid)}"
                            line("I\t$name\t$path\t$paintName\t${Integer.toHexString(bg and 0xFFFFFF)}\t$r\t$c\t$inkText")
                        }
                    }
                }
            }
        }
    }

    private fun metrics(grid: String, r: Int, c: Int, cx: Float, e: String, paint: Paint): String {
        val measure = paint.measureText(e)
        val ib = Rect()
        paint.getTextBounds(e, 0, e.length, ib)
        val glyphs = StringBuilder()
        if (Build.VERSION.SDK_INT >= 31) {
            val left = Paint(paint).apply { textAlign = Paint.Align.LEFT }
            val shaped = TextRunShaper.shapeTextRun(e, 0, e.length, 0, e.length, 0f, 0f, false, left)
            val fb = RectF()
            for (g in 0 until shaped.glyphCount()) {
                val id = shaped.getGlyphId(g)
                val adv = shaped.getFont(g).getGlyphBounds(id, left, fb)
                if (glyphs.isNotEmpty()) glyphs.append(';')
                glyphs.append("$id@${shaped.getGlyphX(g)}:${fb.left},${fb.top},${fb.right},${fb.bottom} $adv")
            }
        }
        return "M\t$grid\t$r\t$c\t$cx\t$e\t${EmojiInkScan.codePoints(e)}\t$measure\t${cx - measure / 2f}\t" +
            "${ib.left}\t${ib.top}\t${ib.right}\t${ib.bottom}\t$glyphs"
    }

    /** The grid's paint ([EmojiPanel]'s emojiPaint) and the H3 flag variants, all centre-aligned. */
    private fun paints(size: Float): Map<String, Paint> {
        fun p(flags: Int, block: Paint.() -> Unit = {}) = Paint(flags).apply {
            textAlign = Paint.Align.CENTER
            textSize = size
            block()
        }
        val aa = Paint.ANTI_ALIAS_FLAG
        return linkedMapOf(
            "grid" to p(aa),
            "panel" to p(aa),
            "plain" to p(0),
            "subpixel" to p(aa or Paint.SUBPIXEL_TEXT_FLAG),
            "linear" to p(aa or Paint.LINEAR_TEXT_FLAG),
            "hintoff" to p(aa) { hinting = Paint.HINTING_OFF },
            "filter" to p(aa or Paint.FILTER_BITMAP_FLAG),
        )
    }

    /**
     * The grid drawn whole on [bg], as opaque ARGB rows [width] wide; null when [path] fails. [raster]
     * draws each glyph as the panel does (EmojiFont.drawRaster), else plainly centred at [paint]'s size.
     */
    private fun render(
        path: String, items: List<String>, width: Int, padX: Float, cellW: Float, paint: Paint, bg: Int, raster: Boolean,
    ): IntArray? {
        val rows = (items.size + COLUMNS - 1) / COLUMNS
        val height = rows * ROW_PX
        // Vertically as the panel places them (EmojiPanelLayout.cellDrop on bounds at the raster's
        // size, EmojiPanelLayout.placementSize), with 😀's bounds top at [paint]'s size [INK_TOP] px
        // into its row, so the scan window cuts each glyph where emox.py cuts it in the captures.
        val r = Rect()
        paint.getTextBounds(REFERENCE, 0, REFERENCE.length, r)
        val refTop = r.top
        val measure = Paint(paint).apply { textSize = EmojiPanelLayout.placementSize(paint.textSize) }
        measure.getTextBounds(REFERENCE, 0, REFERENCE.length, r)
        val placeTop = r.top
        val placeBottom = r.bottom
        val baselines = FloatArray(items.size) { i ->
            measure.getTextBounds(items[i], 0, items[i].length, r)
            (i / COLUMNS) * ROW_PX + INK_TOP - refTop + EmojiPanelLayout.cellDrop(placeTop, placeBottom, r.top, r.bottom).toFloat()
        }
        val draw = { canvas: Canvas ->
            canvas.drawColor(bg)
            for ((i, e) in items.withIndex()) {
                val cx = padX + (i % COLUMNS + 0.5f) * cellW
                if (raster) EmojiFont.drawRaster(canvas, e, cx, baselines[i], paint) else canvas.drawText(e, cx, baselines[i], paint)
            }
        }
        return when (path) {
            "sw" -> {
                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                draw(Canvas(bmp))
                IntArray(width * height).also { bmp.getPixels(it, 0, width, 0, 0, width, height); bmp.recycle() }
            }
            else -> renderHw(width, height, draw)
        }
    }

    private fun renderHw(width: Int, height: Int, draw: (Canvas) -> Unit): IntArray? {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 1)
        val node = RenderNode("emoji-dump").apply { setPosition(0, 0, width, height) }
        val renderer = HardwareRenderer()
        try {
            val canvas = node.beginRecording(width, height)
            draw(canvas)
            node.endRecording()
            renderer.setSurface(reader.surface)
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = reader.acquireLatestImage() ?: return null
            image.use {
                val plane = it.planes[0]
                val buf = plane.buffer
                val out = IntArray(width * height)
                for (y in 0 until height) {
                    var o = y * plane.rowStride
                    for (x in 0 until width) {
                        val rr = buf.get(o).toInt() and 0xFF
                        val gg = buf.get(o + 1).toInt() and 0xFF
                        val bb = buf.get(o + 2).toInt() and 0xFF
                        out[y * width + x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                        o += plane.pixelStride
                    }
                }
                return out
            }
        } catch (t: Throwable) {
            Log.w(TAG, "HWUI render failed", t)
            return null
        } finally {
            renderer.destroy()
            node.discardDisplayList()
            reader.close()
        }
    }

    private companion object {
        const val TAG = "FrogEmojiDump"
        const val COLUMNS = 9
        const val ROW_PX = 135
        const val INK_TOP = 16
        const val REFERENCE = "\uD83D\uDE00"
        val GRIDS = listOf("emoji" to EmojiCatalog.Group.SMILEYS, "skin_tone" to EmojiCatalog.Group.PEOPLE)
        val BACKGROUNDS = intArrayOf(0xFFFFFFFF.toInt(), 0xFF0D0E13.toInt())
    }
}
