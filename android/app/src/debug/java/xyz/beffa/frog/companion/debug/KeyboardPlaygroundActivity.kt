package xyz.beffa.frog.companion.debug

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import xyz.beffa.frog.companion.keyboard.KeyboardDemo
import xyz.beffa.frog.companion.keyboard.ThemePageSeen

/**
 * Debug-only host for keyboard captures: one focused field whose type comes from the `field` extra
 * (text, message, email, url, number, phone, password, search), so every keyboard is shown under
 * identical conditions. It runs in a process of its own (`:playground` in the debug manifest), as every
 * app hosts its fields: Frog Keyboard's main thread carries only the keyboard, as Gboard's does, so
 * timings captured here compare like with like.
 *
 *     adb shell am start -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.KeyboardPlaygroundActivity --es field text
 *
 * Frog's Mac features without a Mac ([KeyboardDemo]): `mac_demo` pretends a paired Mac (`connected`,
 * `bluetooth`, `searching`, `offline`, `unpaired`; `off` ends it, and it runs out after an hour) and `mac_clip` hands the strip a
 * clip from it, once per start:
 *
 *     adb shell am start -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.KeyboardPlaygroundActivity \
 *         --es field text --es mac_demo connected --es mac_clip 'Dinner at 8?'
 *
 * Clips without key events (`--es copy 'first|second'` copies each in turn once the keyboard is up):
 *
 *     adb shell am start -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.KeyboardPlaygroundActivity \
 *         --es field text --es copy 'Meeting at 5pm|Call Anna back'
 *
 * An empty clipboard as the activity opens (`--es clearclip 1`), so both keyboards start from the same
 * clip ages; with `copy` too, the clips are copied after it:
 *
 *     adb shell am start -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.KeyboardPlaygroundActivity \
 *         --es field text --es clearclip 1 --es copy 'Call Anna back'
 *
 * A prefilled field (`--es text '...'`, cursor at the end), e.g. to record a long held delete.
 *
 * Password-manager chips without a password manager ([DemoAutofillService]):
 *
 *     adb shell settings put secure autofill_service com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.DemoAutofillService
 *     adb shell am start -n com.tillo.frogcompanion/xyz.beffa.frog.companion.debug.KeyboardPlaygroundActivity --es field password
 */
class KeyboardPlaygroundActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val field = intent.getStringExtra("field") ?: "text"
        keyboardPrefs()
        themePageState()
        // Stored before the field takes focus, so the keyboard sees the demo when the field opens.
        KeyboardDemo.save(this, intent.getStringExtra("mac_demo"), intent.getStringExtra("mac_clip"), System.currentTimeMillis())
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val edit = EditText(this).apply {
            id = android.R.id.edit
            hint = "Type here"
            textSize = 18f
            inputType = when (field) {
                "message" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                "email" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                "url" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                // Chrome's address bar: URI | NO_SUGGESTIONS (0x80011), Go with no extract UI or fullscreen.
                "omnibox" -> {
                    imeOptions = 0x12000002
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                }
                // The Google app's search box: MULTI_LINE | NO_SUGGESTIONS (0xa0001).
                "gsearch" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                "number" -> InputType.TYPE_CLASS_NUMBER
                "phone" -> InputType.TYPE_CLASS_PHONE
                "password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                "search" -> InputType.TYPE_CLASS_TEXT
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            }
            if (field == "search") imeOptions = EditorInfo.IME_ACTION_SEARCH
            if (field == "message") imeOptions = EditorInfo.IME_ACTION_SEND
            gravity = Gravity.TOP or Gravity.START
            // Autofill skips multi-line views, so the login field stays one line for the demo autofill chips.
            if (field == "password") {
                isSingleLine = true
                setAutofillHints(android.view.View.AUTOFILL_HINT_PASSWORD)
            } else {
                minLines = 3
            }
        }
        // `--es text '...'`: starts the field with this text and the cursor at its end (no key events).
        intent.getStringExtra("text")?.let { edit.setText(it); edit.setSelection(it.length) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@KeyboardPlaygroundActivity).apply { text = "Field: $field"; textSize = 14f })
            addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
        edit.requestFocus()
        edit.post { getSystemService(InputMethodManager::class.java).showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT) }
        // `--es clearclip 1`: empties the clipboard now, before the field opens the keyboard.
        if (intent.getStringExtra("clearclip") != null) {
            runCatching { getSystemService(android.content.ClipboardManager::class.java).clearPrimaryClip() }
        }
        // `--es copy 'first|second|third'`: copies each clip in turn while the keyboard is up, the way a
        // person copies text, without the key events that would put a keyboard into hardware-keyboard mode.
        intent.getStringExtra("copy")?.split('|')?.filter { it.isNotEmpty() }?.forEachIndexed { i, clip ->
            edit.postDelayed({
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("playground", clip))
            }, 1200L + 700L * i)
        }
    }

    /**
     * The keyboard's settings for a capture, written before the field opens the keyboard, so the
     * capture build (not debuggable, no run-as) can start from a known state: `--es kbreset 1` forgets
     * every setting and learned word, `--es kbstring 'key=value'` and `--es kbbool 'key=true'` set one
     * each (';' between several). Stop the app first (am force-stop) so the keyboard reads them afresh.
     */
    @Suppress("DEPRECATION") // MODE_MULTI_PROCESS: the keyboard's process owns this file
    private fun keyboardPrefs() {
        val reset = intent.getStringExtra("kbreset") != null
        val strings = pairs(intent.getStringExtra("kbstring"))
        val bools = pairs(intent.getStringExtra("kbbool"))
        if (!reset && strings.isEmpty() && bools.isEmpty()) return
        val edit = getSharedPreferences("keyboard", MODE_MULTI_PROCESS).edit()
        if (reset) edit.clear()
        strings.forEach { (k, v) -> edit.putString(k, v) }
        bools.forEach { (k, v) -> edit.putBoolean(k, v.toBoolean()) }
        edit.commit()
    }

    /**
     * Whether the theme page has been opened ([ThemePageSeen]), which kbreset leaves alone: only an
     * app data clear resets it, as only `pm clear` resets Gboard's. To match a Gboard session, start
     * Frog's with `--es kbfresh 1` when Gboard was just pm cleared (Frog then draws the fresh ?123 until
     * its theme page opens), or `--es kbseen 1` when Gboard's theme page has been opened before.
     * Stop the app first (am force-stop) so the keyboard reads it afresh.
     */
    @Suppress("DEPRECATION") // MODE_MULTI_PROCESS: the keyboard's process owns this file
    private fun themePageState() {
        val fresh = intent.getStringExtra("kbfresh") != null
        val seen = intent.getStringExtra("kbseen") != null
        if (!fresh && !seen) return
        val edit = getSharedPreferences(ThemePageSeen.FILE, MODE_MULTI_PROCESS).edit()
        if (fresh) edit.clear()
        if (seen) edit.putBoolean(ThemePageSeen.KEY, true)
        edit.commit()
    }

    private fun pairs(spec: String?): List<Pair<String, String>> =
        spec.orEmpty().split(';').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq).trim() to part.substring(eq + 1).trim()
        }
}
