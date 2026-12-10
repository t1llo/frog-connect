package xyz.beffa.frog.companion.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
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

    private fun render(name: String, dark: Boolean, area: Area = Area.DOCKED, setup: KeyboardView.() -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val ctx = RuntimeEnvironment.getApplication()
        val theme = KeyboardTheme(
            ctx, KeyboardThemeStyle.valueOf(System.getenv("PROBE_STYLE") ?: "CLEAN"),
            widthDpOverride = if (area == Area.ONE_HANDED) OneHandedGeometry.layoutWidthDp(360) else null,
            floating = area == Area.FLOATING,
        )
        val v = KeyboardView(ctx, theme, L)
        v.setup()
        v.measure(View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, area.width, v.measuredHeight)
        v.setup()
        val bmp = Bitmap.createBitmap(area.width, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(out).mkdirs()
        FileOutputStream(File(out, "${name}__${if (dark) "dark" else "light"}.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun save(v: View, w: Int, h: Int, name: String, dark: Boolean) {
        // Twice: the first pass lets posted work (the panel's catalogue, Compose's first frame) run.
        repeat(2) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            ShadowLooper.idleMainLooper()
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(out).mkdirs()
        FileOutputStream(File(out, "${name}__${if (dark) "dark" else "light"}.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
            render("refit_to_fresh", dark) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(width != 0) }
            render("refit_to_normal", dark) { layout = Layouts.letters(FieldKind.TEXT, false); setFirstInputView(width == 0) }
            val theme = if (dark) "dark" else "light"
            for ((refit, built) in listOf("refit_to_fresh" to "fresh_rest_text", "refit_to_normal" to "rest_text")) {
                assertArrayEquals(
                    "$refit must refit its labels as the flag changes ($theme)",
                    File(out, "${built}__$theme.png").readBytes(), File(out, "${refit}__$theme.png").readBytes(),
                )
            }
        }
    }
}
