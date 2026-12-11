package xyz.beffa.frog.companion.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import xyz.beffa.frog.companion.ui.FrogTheme
import xyz.beffa.frog.companion.ui.ThemeScreen
import java.io.File
import java.io.FileOutputStream
import javax.imageio.ImageIO

/**
 * Renders keyboard scenes with Robolectric's native graphics (as on a 1080 px, 480 dpi device) into
 * PNGs under PROBE_OUT; does nothing without it. Not part of the build: tools/render_probe/render.sh
 * copies it in for a run (see tools/render_probe/README.md).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h804dp-xxhdpi")
class RenderProbeTest {
    private val out = System.getenv("PROBE_OUT")

    private object L : KeyboardView.Listener {
        override fun onKeyFeedback(kind: KeyFeedback) {}
        override fun onText(text: String) {}
        override fun onDelete(repeat: Int) {}
        override fun onDeleteSwipeUpdate(wordCount: Int) {}
        override fun onDeleteSwipeCommit(commit: Boolean) {}
        override fun onSpace() {}
        override fun onEnter() {}
        override fun onShift(state: ShiftState, held: Boolean) {}
        override fun onSwitch(type: KeyType) {}
        override fun onSymbolChordEnd() {}
        override fun onCursor(delta: Int) {}
        override fun onSpaceLongPress() {}
        override fun onDeleteRelease() {}
    }

    private object S : Strip.Listener {
        override fun onPick(index: Int, word: String) {}
        override fun onPickEmojiSuggestion(emoji: String) {}
        override fun onRemoveSuggestion(word: String) {}
        override fun onMenuButton() {}
        override fun onClipboardButton() {}
        override fun onEmojiButton() {}
        override fun onLanguageButton() {}
        override fun onAppearanceButton() {}
        override fun onChip() {}
        override fun onSettings() {}
        override fun onBackFromPanel() {}
        override fun onTool(tool: ToolbarTool) {}
        override fun onMacButton() {}
        override fun onClipboardHeader(action: Strip.ClipHeaderAction) {}
        override fun onStripText(text: String) {}
        override fun onSpaceBeforePick(pick: () -> Unit) {}
    }

    private object PanelListener : EmojiPanel.Listener {
        override fun onEmoji(emoji: String) {}
        override fun onEmojiClose() {}
        override fun onEmojiSearchStart() {}
        override fun onDelete(repeat: Int) {}
        override fun onDeleteRelease() {}
        override fun onKeyFeedback() {}
        override fun onKeyFeedback(kind: KeyFeedback) {}
        override fun canDeleteBeforeCursor() = true
    }

    private object SearchListener : EmojiSearchBar.Listener {
        override fun onPickSearchEmoji(emoji: String) {}
        override fun onClearEmojiSearch() {}
        override fun onCloseEmojiSearch() {}
    }

    private enum class Area(val width: Int) { DOCKED(1080), ONE_HANDED(948), FLOATING(717) }

    private fun theme(dark: Boolean, area: Area): KeyboardTheme {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        return KeyboardTheme(
            RuntimeEnvironment.getApplication(), KeyboardThemeStyle.valueOf(System.getenv("PROBE_STYLE") ?: "CLEAN"),
            widthDpOverride = if (area == Area.ONE_HANDED) OneHandedGeometry.layoutWidthDp(360) else null,
            floating = area == Area.FLOATING,
        )
    }

    private fun save(v: View, name: String, dark: Boolean, width: Int) {
        val bmp = Bitmap.createBitmap(width, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(out).mkdirs()
        FileOutputStream(File(out, "${name}__${if (dark) "dark" else "light"}.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * The suggestion strip alone ([Strip]), as wide as the keyboard of [area]; [pressX] (view px, or null)
     * holds a finger down there, as on the password number row's pressed digit.
     */
    private fun renderStrip(name: String, dark: Boolean, area: Area = Area.DOCKED, pressX: Float? = null, setup: Strip.() -> Unit) {
        val v = Strip(RuntimeEnvironment.getApplication(), theme(dark, area), S)
        v.setup()
        v.measure(View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, area.width, v.measuredHeight)
        if (pressX != null) {
            val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, pressX, v.measuredHeight / 2f, 0)
            v.onTouchEvent(down)
            down.recycle()
        }
        save(v, name, dark, area.width)
    }

    private fun render(name: String, dark: Boolean, area: Area = Area.DOCKED, setup: KeyboardView.() -> Unit) {
        val v = KeyboardView(RuntimeEnvironment.getApplication(), theme(dark, area), L)
        v.setup()
        v.measure(View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, area.width, v.measuredHeight)
        v.setup()
        save(v, name, dark, area.width)
    }

    /** Lays [v] out at exactly [w] x [h], lets posted work run, then [save]s it. */
    private fun save(v: View, w: Int, h: Int, name: String, dark: Boolean) {
        // Twice: the first pass lets posted work (the panel's catalogue, Compose's first frame) run.
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            ShadowLooper.idleMainLooper()
        }
        save(v, name, dark, w)
    }

    /**
     * The panels' text (r18 C42, C26a, C84): the emoji panel (its sticky "SMILEYS AND EMOTIONS" and
     * the bar's "ABC"), the search's "Search emoji" and the Theme page's "Theme". `text_edges.py`
     * prints their glyphs' left edges in r17c screen coordinates.
     */
    @Test
    fun panels() {
        if (out == null) return
        for (dark in listOf(false, true)) {
            RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
            val ctx = RuntimeEnvironment.getApplication()
            val theme = KeyboardTheme(ctx, KeyboardThemeStyle.CLEAN)
            val panel = EmojiPanel(ctx, theme, PanelListener)
            save(panel, 1080, 1000, "probe_init", dark)
            panel.open()
            ShadowLooper.idleMainLooper()
            Thread.sleep(1500)
            ShadowLooper.idleMainLooper()
            panel.open()
            save(panel, 1080, 1000, "emoji_panel", dark)
            val search = EmojiSearchBar(ctx, theme, SearchListener)
            search.update("cat", emptyList())
            save(search, 1080, 603, "emoji_search", dark)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent { FrogTheme(dark = dark) { ThemeScreen(onBack = {}) } }
            ShadowLooper.idleMainLooper()
            save(activity.window.decorView, 1080, 2412, "theme_page", dark)
            activity.finish()
        }
    }

    @Test
    fun scenes() {
        if (out == null) return
        for (dark in listOf(false, true)) {
            render("rest_text", dark) { layout = Layouts.letters(FieldKind.TEXT, false) }
            render("shift", dark) { layout = Layouts.letters(FieldKind.TEXT, false); shift = ShiftState.ON }
            render("capslock", dark) { layout = Layouts.letters(FieldKind.TEXT, false); shift = ShiftState.LOCKED }
            render("rest_url", dark) { layout = Layouts.letters(FieldKind.URL, false) }
            render("rest_email", dark) { layout = Layouts.letters(FieldKind.EMAIL, false) }
            render("lang_globe", dark) {
                layout = Layouts.letters(
                    FieldKind.TEXT, false, KeyLayout.QWERTY_ES, listOf(SuggestionLanguage.ES, SuggestionLanguage.EN), showLanguageKey = true,
                )
                spaceLabel = "ES • EN"
            }
            render("url_symbols", dark) { layout = Layouts.symbols(FieldKind.URL) }
            render("symbols", dark) { layout = Layouts.symbols(FieldKind.TEXT) }
            render("symbols2", dark) { layout = Layouts.moreSymbols(FieldKind.TEXT) }
            render("rest_number", dark) { layout = Layouts.numbers(phone = false) }
            render("rest_phone", dark) { layout = Layouts.numbers(phone = true) }
            render("panel_onehanded", dark, Area.ONE_HANDED) { layout = Layouts.letters(FieldKind.TEXT, false) }
            render("oh_shift", dark, Area.ONE_HANDED) { layout = Layouts.letters(FieldKind.TEXT, false); shift = ShiftState.ON }
            render("panel_floating", dark, Area.FLOATING) { layout = Layouts.letters(FieldKind.TEXT, false) }
            render("fl_shift", dark, Area.FLOATING) { layout = Layouts.letters(FieldKind.TEXT, false); shift = ShiftState.ON }
            render("fl_symbols", dark, Area.FLOATING) { layout = Layouts.symbols(FieldKind.TEXT) }
            render("oh_symbols2", dark, Area.ONE_HANDED) { layout = Layouts.moreSymbols(FieldKind.TEXT) }
            render("fl_symbols2", dark, Area.FLOATING) { layout = Layouts.moreSymbols(FieldKind.TEXT) }
            // The first input view of the process (FirstInputView): only the docked ?123 changes, in both themes.
            render("fresh_rest_text", dark) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(true) }
            render("fresh_rest_url", dark) { layout = Layouts.letters(FieldKind.URL, false); setFirstInputView(true) }
            render("fresh_symbols2", dark) { layout = Layouts.moreSymbols(FieldKind.TEXT); setFirstInputView(true) }
            render("fresh_panel_onehanded", dark, Area.ONE_HANDED) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(true) }
            render("fresh_panel_floating", dark, Area.FLOATING) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(true) }
            // The flag changing on a keyboard already laid out (setup runs before layout, width 0, and
            // again after it): must draw exactly as fresh_rest_text and rest_text.
            // The password field's number row in the strip, and one of its digits held down; the idle toolbar.
            renderStrip("strip_password", dark) { passwordField = true }
            renderStrip("strip_password_pressed", dark, pressX = 165f) { passwordField = true }
            renderStrip("oh_strip_password", dark, Area.ONE_HANDED) { passwordField = true }
            renderStrip("fl_strip_password", dark, Area.FLOATING) { passwordField = true }
            renderStrip("strip_toolbar", dark) {}
            render("refit_to_fresh", dark) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(width != 0) }
            render("refit_to_normal", dark) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(width == 0) }
            val theme = if (dark) "dark" else "light"
            checkFillEdges(theme)
            checkFloatingHints(theme)
            for ((refit, built) in listOf("refit_to_fresh" to "fresh_rest_text", "refit_to_normal" to "rest_text")) {
                assertArrayEquals(
                    "$refit must refit its labels as the flag changes ($theme)",
                    File(out, "${built}__$theme.png").readBytes(), File(out, "${refit}__$theme.png").readBytes(),
                )
            }
        }
    }

    /**
     * r21 (R21-05b): the floating card's corner hints (KeyLabels.FLOATING_HINT_SCALE) against Gboard's
     * r20c panel_floating, measured as SP/p21/plan/hint.py does: per q-p key, the window x left+38 until
     * left+60, y 1588 until 1612 (screen; the render's key view starts at x 350, y 1587), ink as summed
     * |luma - background| / 255, the background at (left of q + 30, 1600), the box over 40. Each digit's
     * ink must be within 6% of Gboard's and its box on Gboard's rows, 1594 down to 1608 or 1609.
     */
    private fun checkFloatingHints(theme: String) {
        val img = ImageIO.read(File(out, "panel_floating__$theme.png"))
        fun luma(c: Int) = (((c shr 16) and 255) * 19595 + ((c shr 8) and 255) * 38470 + (c and 255) * 7471 + 0x8000) shr 16
        val ox = 350; val oy = 1587
        val lefts = floatArrayOf(356.82f, 428.18f, 499.65f, 571.00f, 642.35f, 713.82f, 785.18f, 856.65f, 928.00f, 999.35f)
        val gboard = if (theme == "dark") {
            doubleArrayOf(25.1, 40.2, 41.6, 40.4, 43.6, 42.1, 30.5, 50.2, 42.4, 49.0)
        } else {
            doubleArrayOf(28.6, 47.5, 48.5, 47.5, 50.6, 49.5, 35.2, 58.9, 49.4, 57.3)
        }
        val bg = luma(img.getRGB(lefts[0].toInt() + 30 - ox, 1600 - oy))
        for ((i, l) in lefts.withIndex()) {
            val digit = (i + 1) % 10
            var ink = 0.0
            var top = Int.MAX_VALUE; var bottom = -1
            for (y in 1588 until 1612) for (x in (l + 38).toInt() until (l + 60).toInt()) {
                val d = Math.abs(luma(img.getRGB(x - ox, y - oy)) - bg)
                ink += d / 255.0
                if (d > 40) { top = minOf(top, y); bottom = maxOf(bottom, y) }
            }
            val ratio = ink / gboard[i]
            check(ratio in 0.94..1.06) { "floating hint $digit ($theme): ink %.1f against Gboard's %.1f".format(ink, gboard[i]) }
            check(top == 1594 && bottom in 1608..1609) { "floating hint $digit ($theme): rows $top-$bottom, Gboard's 1594-1608/1609" }
        }
    }

    /**
     * r21 (C130, R21-05a, R21-09): row 1's anti-aliased top lies above the key view, floating (1586.35
     * against the view's 1587) and one-handed (1750.82 against 1751). The service's stack (the strip over
     * a body holding the key view and a panel, as FrogKeyboardService builds it, with
     * allowKeysToPaintAbove) must paint that part of a pixel over the strip's last row, and nothing more:
     * docked, the strip's rows are the strip's alone; with the keys hidden under an open panel that floods
     * its canvas (drawColor, as EmojiPanel, FeaturesMenu and TextEditPanel do), the strip stays the strip.
     * Writes row1_top.txt: the strip's last row over row 1's first key, as a fraction of the key colour.
     */
    @Test
    fun rowOneTopOverTheStrip() {
        if (out == null) return
        File(out).mkdirs()
        val log = StringBuilder()
        for (dark in listOf(false, true)) for (area in Area.values()) {
            val th = if (dark) "dark" else "light"
            val theme = theme(dark, area)
            val ctx = RuntimeEnvironment.getApplication()
            fun stack(panelShown: Boolean): Bitmap {
                val strip = Strip(ctx, theme, S)
                val keys = KeyboardView(ctx, theme, L)
                keys.layout = Layouts.letters(FieldKind.TEXT, false)
                val flood = object : View(ctx) {
                    override fun onDraw(canvas: Canvas) = canvas.drawColor(0xFFFF0000.toInt())
                }
                flood.visibility = if (panelShown) View.VISIBLE else View.GONE
                if (panelShown) keys.visibility = View.INVISIBLE
                val wrap = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                val match = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                val body = android.widget.FrameLayout(ctx).apply {
                    addView(keys, android.widget.FrameLayout.LayoutParams(match, wrap))
                    addView(flood, android.widget.FrameLayout.LayoutParams(match, 300))
                }
                val column = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    addView(strip, android.widget.LinearLayout.LayoutParams(match, wrap))
                    addView(body, android.widget.LinearLayout.LayoutParams(match, wrap))
                }
                allowKeysToPaintAbove(column, body, keys)
                column.measure(View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                column.layout(0, 0, area.width, column.measuredHeight)
                val bmp = Bitmap.createBitmap(area.width, column.measuredHeight, Bitmap.Config.ARGB_8888)
                column.draw(Canvas(bmp))
                check(strip.height > 0 && body.top == strip.height) { "strip ${strip.height}, body at ${body.top}" }
                return bmp
            }
            val alone = Strip(ctx, theme, S).run {
                measure(View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                layout(0, 0, area.width, measuredHeight)
                Bitmap.createBitmap(area.width, measuredHeight, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
            }
            val stripH = alone.height
            val bmp = stack(panelShown = false)
            FileOutputStream(File(out, "stack_${area.name.lowercase()}__$th.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            fun luma(c: Int) = ((c shr 16) and 255) * 0.299 + ((c shr 8) and 255) * 0.587 + (c and 255) * 0.114
            // Row 1's first key, a quarter in: clear of the corner's rounding and of the hint.
            val grid = KeyboardGeometry.layout(Layouts.letters(FieldKind.TEXT, false), area.width, theme.metrics, oneHanded = area == Area.ONE_HANDED)
            val fill = grid.rows[0][0].fill
            val x = (fill.left + fill.width / 4f).toInt()
            val bg = luma(alone.getPixel(x, stripH - 1))
            val key = luma(bmp.getPixel(x, stripH + 3))
            val cover = (luma(bmp.getPixel(x, stripH - 1)) - bg) / (key - bg)
            log.append("%s %s: strip row %d at x %d covered %.3f (fill top %.3f)%n".format(area, th, stripH - 1, x, cover, fill.top))
            for (y in 0 until stripH - 1) for (xx in 0 until area.width) {
                check(bmp.getPixel(xx, y) == alone.getPixel(xx, y)) { "$area $th: the strip's row $y changed at x $xx" }
            }
            when (area) {
                Area.DOCKED -> check(cover == 0.0) { "docked $th: the strip's last row must stay the strip's ($cover)" }
                Area.FLOATING -> check(cover in 0.5..0.8) { "floating $th: row 1's top must cover about 0.65 of the strip's last row ($cover)" }
                Area.ONE_HANDED -> check(cover in 0.08..0.35) { "one-handed $th: row 1's top must cover about 0.18 of the strip's last row ($cover)" }
            }
            val open = stack(panelShown = true)
            for (y in 0 until stripH) for (xx in 0 until area.width) {
                check(open.getPixel(xx, y) == alone.getPixel(xx, y)) { "$area $th: an open panel flooded the strip's row $y at x $xx" }
            }
        }
        File(out, "row1_top.txt").writeText(log.toString())
    }

    /**
     * r20 (C130): one-handed key faces are painted at their fractional edges (KeyBox.fill), anti-aliased;
     * docked faces stay on whole pixels. One-handed, row 1's first key ends at 219.57 on the screen (as
     * Gboard's, r19c panel_onehanded), so its last pixel column is part key, part background; docked, it
     * ends at 105, so columns 104 and 105 are wholly key and wholly background. Read 30 px down, above
     * the label, below the corner and clear of the corner hint.
     */
    private fun checkFillEdges(theme: String) {
        fun img(name: String) = ImageIO.read(File(out, "${name}__$theme.png"))
        fun luma(c: Int) = ((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114
        val y = 30
        val oneHanded = img("panel_onehanded")
        val col = kotlin.math.floor(219.57f - OneHandedGeometry.compute(1080, OneHandedSide.RIGHT, minRailPx = 90).keysLeft).toInt()
        val key = luma(oneHanded.getRGB(col - 3, y))
        val gap = luma(oneHanded.getRGB(col + 4, y))
        val edge = luma(oneHanded.getRGB(col, y))
        check(edge > minOf(key, gap) && edge < maxOf(key, gap)) {
            "one-handed row 1 key 1's edge column $col must be anti-aliased ($theme): key $key, edge $edge, background $gap"
        }
        val docked = img("rest_text")
        check(docked.getRGB(104, y) == docked.getRGB(100, y)) { "docked row 1 key 1's last column must be the key colour ($theme)" }
        check(docked.getRGB(105, y) == docked.getRGB(112, y)) { "docked column 105 must be the background ($theme)" }
    }

    /**
     * Symbols page 2's third-row ?123: its "2" as drawn (the bundled face's glyph scaled per
     * KeyLabels.SYMBOLS_KEY_ROW3_PENS) against Frog's own VectorDigits 2 (KeyGlyphs.DIGIT_2) put in its
     * place, scored against Gboard's capture in PROBE_CAPS (r17c: symbols2__gboard__<theme>.png, keyboard
     * top y 1671). Over x 78-111, y 2005-2059, PIL luma against the key face at (28, 2060): IoU at 60 and
     * 100, ink, and the box over 40. The vector is searched over unit, x scale, outline and centre, best
     * kept among those whose box is within a pixel of Gboard's (x 86-109, y 2017-2050) with ink within
     * 3%, isotropic and x-scaled; and the best isotropic one at that ink, whatever its box. Writes
     * row3_vector2.txt; does nothing without PROBE_CAPS.
     */
    @Test
    fun row3VectorTwo() {
        val caps = System.getenv("PROBE_CAPS")
        if (out == null || caps == null) return
        val x0 = 78; val x1 = 112; val y0 = 2005; val y1 = 2060; val top = 1671
        val w = x1 - x0; val h = y1 - y0
        fun luma(c: Int) = (((c shr 16) and 255) * 19595 + ((c shr 8) and 255) * 38470 + (c and 255) * 7471 + 0x8000) shr 16
        class Score(val iou60: Double, val iou100: Double, val ink: Double, val box: IntArray)
        fun score(g: IntArray, f: IntArray): Score {
            var i60 = 0; var u60 = 0; var i100 = 0; var u100 = 0; var gs = 0L; var fs = 0L
            val box = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1)
            for (k in g.indices) {
                gs += g[k]; fs += f[k]
                if (g[k] > 60 && f[k] > 60) i60++
                if (g[k] > 60 || f[k] > 60) u60++
                if (g[k] > 100 && f[k] > 100) i100++
                if (g[k] > 100 || f[k] > 100) u100++
                if (f[k] > 40) {
                    box[0] = minOf(box[0], x0 + k % w); box[1] = minOf(box[1], y0 + k / w)
                    box[2] = maxOf(box[2], x0 + k % w); box[3] = maxOf(box[3], y0 + k / w)
                }
            }
            return Score(i60.toDouble() / u60, i100.toDouble() / u100, fs.toDouble() / gs, box)
        }
        fun Score.line() = "IoU60 %.3f IoU100 %.3f ink %.3f box x %d-%d y %d-%d".format(iou60, iou100, ink, box[0], box[2], box[1], box[3])
        val log = StringBuilder()
        for (dark in listOf(false, true)) {
            val th = if (dark) "dark" else "light"
            val v = KeyboardView(RuntimeEnvironment.getApplication(), theme(dark, Area.DOCKED), L)
            v.layout = Layouts.moreSymbols(FieldKind.TEXT)
            v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, 1080, v.measuredHeight)
            v.layout = Layouts.moreSymbols(FieldKind.TEXT)
            val full = Bitmap.createBitmap(1080, v.measuredHeight, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(full))
            val face = full.getPixel(28, 2060 - top)
            var ink = face
            var far = -1
            for (y in y0 - top until y1 - top) for (x in 84 until 110) {
                val d = Math.abs(luma(full.getPixel(x, y)) - luma(face))
                if (d > far) { far = d; ink = full.getPixel(x, y) }
            }
            val gb = ImageIO.read(File(caps, "symbols2__gboard__$th.png"))
            val g = IntArray(w * h) { Math.abs(luma(gb.getRGB(x0 + it % w, y0 + it / w)) - luma(gb.getRGB(28, 2060))) }
            log.append("$th font 2 (as drawn): ").append(score(g, IntArray(w * h) { Math.abs(luma(full.getPixel(x0 + it % w, y0 - top + it / w)) - luma(face)) }).line()).append('\n')
            var gx = 0.0; var gy = 0.0; var gw = 0.0
            for (k in g.indices) { gx += g[k] * (k % w + 0.5); gy += g[k] * (k / w + 0.5); gw += g[k] }
            val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(small)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val px = IntArray(w * h)
            fun vector(unit: Float, sx: Float, heavier: Float, cx: Float, cy: Float): IntArray {
                small.eraseColor(face)
                canvas.save(); canvas.translate(cx, cy); canvas.scale(sx, 1f)
                KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.DIGIT_2, 0f, 0f, unit, ink, paint, heavier)
                canvas.restore()
                small.getPixels(px, 0, w, 0, 0, w, h)
                return IntArray(w * h) { Math.abs(luma(px[it]) - luma(face)) }
            }
            val best = arrayOfNulls<Pair<Score, String>>(3)
            for (ui in 0..20) for (si in 0..10) for (hi in 0..12) {
                val unit = 0.56f + 0.01f * ui; val sx = 0.85f + 0.05f * si; val heavier = 0.5f * hi
                val f0 = vector(unit, sx, heavier, w / 2f, h / 2f)
                var fx = 0.0; var fy = 0.0; var fw = 0.0
                for (k in f0.indices) { fx += f0[k] * (k % w + 0.5); fy += f0[k] * (k / w + 0.5); fw += f0[k] }
                if (fw == 0.0) continue
                val cx0 = (w / 2f + gx / gw - fx / fw).toFloat(); val cy0 = (h / 2f + gy / gw - fy / fw).toFloat()
                for (ix in -4..4) for (iy in -4..4) {
                    val cx = cx0 + ix * 0.25f; val cy = cy0 + iy * 0.25f
                    val s = score(g, vector(unit, sx, heavier, cx, cy))
                    if (Math.abs(s.ink - 1) > 0.03) continue
                    val inBox = Math.abs(s.box[0] - 86) <= 1 && Math.abs(s.box[2] - 109) <= 1 && Math.abs(s.box[1] - 2017) <= 1 && Math.abs(s.box[3] - 2050) <= 1
                    val at = "unit %.2f x scale %.2f outline +%.1f centre (%.2f, %.2f)".format(unit, sx, heavier, cx + x0, cy + y0)
                    for ((i, wanted) in listOf(inBox && si == 3, inBox, si == 3).withIndex()) {
                        if (wanted && (best[i] == null || s.iou60 > best[i]!!.first.iou60)) best[i] = s to at
                    }
                }
            }
            for ((i, name) in listOf("vector 2, isotropic, box and ink", "vector 2, x-scaled, box and ink", "vector 2, isotropic, ink only").withIndex()) {
                log.append("$th $name: ").append(best[i]?.let { "${it.first.line()}  ${it.second}" } ?: "none").append('\n')
            }
        }
        File(out).mkdirs()
        File(out, "row3_vector2.txt").writeText(log.toString())
    }
}
