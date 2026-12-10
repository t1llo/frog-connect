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
            for ((refit, built) in listOf("refit_to_fresh" to "fresh_rest_text", "refit_to_normal" to "rest_text")) {
                assertArrayEquals(
                    "$refit must refit its labels as the flag changes ($theme)",
                    File(out, "${built}__$theme.png").readBytes(), File(out, "${refit}__$theme.png").readBytes(),
                )
            }
        }
    }
}
