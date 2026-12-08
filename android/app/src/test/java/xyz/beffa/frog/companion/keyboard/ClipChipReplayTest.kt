package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

/**
 * Gboard's r06 capture run, replayed scene by scene through [ClipChipState] and [StripModeRules]: what the
 * strip showed in every scene of both themes, from the copies the playground made, the fields each scene
 * opened (Home, then the playground started again: a closed field and a new one with the very same
 * attributes), the words typed, glided and committed, the accent and cursor drag, the held Delete and the
 * panels. Times are seconds after T0, the first copy of "Call Anna back" (Gboard's light clip_strip), from
 * the captures' file times; a field opens about a second after the previous screenshot.
 *
 * The capture script ran each keyboard through every scene, light then dark: Gboard light, then Frog
 * light (its copies 186 s after T0, Gboard not in use), Gboard dark (copies at 376 s), Frog dark (562 s).
 * So both keyboards' runs are replayed on one clipboard, the same scene list shifted by each run's start.
 */
class ClipChipReplayTest {
    private enum class Field(val inputType: Int, val pad: Boolean = false) {
        TEXT(0x1), MESSAGE(0x41), EMAIL(0x21), URL(0x11), SEARCH(0x1 or 0x80000), NUMBER(0x2, pad = true),
        PHONE(0x3, pad = true), PASSWORD(0x81);

        val key = ClipChipState.FieldKey("com.tillo.frogcompanion", 1, null, inputType, name)
        val password: Boolean get() = StripModeRules.isPassword(inputType)
    }

    /** T0 on the wall clock and on the elapsed clock of a phone that booted an hour before it. */
    private val wall0 = 1_765_000_000_000L
    private val boot = 3_600_000L
    private fun el(s: Double) = boot + (s * 1000).roundToLong()
    private fun wl(s: Double) = wall0 + (s * 1000).roundToLong()

    private var clipText: String? = null
    private var clipAt = 0.0
    private var active: Keyboard? = null

    /** One keyboard: its offer state, rebuilt when its service or process starts again; anchors kept in its prefs. */
    private inner class Keyboard(val frog: Boolean) {
        val prefs = object : CopyAnchors.Store {
            var value: String? = null
            override fun read() = value
            override fun write(value: String) {
                this.value = value
            }
        }
        var clip = fresh()

        fun fresh() = ClipChipState().apply { anchors.store = prefs }

        /** The service was created again (another keyboard was picked meanwhile) or the process restarted. */
        fun restart() {
            clip = fresh()
        }

        /** Home closed the field, then the playground opened [field] at [t]: onStartInputView, then the clipboard. */
        fun open(field: Field, t: Double, demoMac: Boolean = false) {
            clip.onFieldClosed()
            clip.onFieldStart(restarting = true, key = field.key, now = el(t))
            if (!demoMac) clip.onDemoEnded(el(t))
            val text = clipText ?: return
            val stamp = wl(clipAt)
            val age = ClipChipState.ageOf(stamp, wl(t), el(t))
            if (!clip.young(age) || clip.knows(stamp)) return
            clip.onSystemClip(text, stamp, age, sensitive = false, historyOn = true, now = el(t), wallNow = wl(t))
        }

        fun mode(field: Field, t: Double, words: Boolean = false, panel: Boolean = false, autofill: Boolean = false): String {
            val chip = clip.chip(el(t), password = field.password)
            val mode = StripModeRules.resolve(field.password, panel, autofill, words, chip?.kind)
            return when {
                StripModeRules.collapses(mode, field.pad) -> "PAD"
                chip?.masked == true && mode == StripMode.CHIP -> "CHIP_MASKED"
                else -> mode.name
            }
        }
    }

    private fun copy(text: String, t: Double) {
        clipText = text
        clipAt = t
        active?.clip?.onLocalCopy(text, historyOn = true, now = el(t), copiedAt = wl(t), wallNow = wl(t))
    }

    private fun copyThree(t: Double) {
        copy("Meeting at 5pm in room 4", t - 0.2)
        copy("https://example.com/docs", t - 0.1)
        copy("Call Anna back", t)
    }

    /**
     * Every scene of capture.py's SCENES for keyboard [k], its run shifted by [o] seconds: what the strip
     * shows at each screenshot (and, for the recordings, at their start and at the moments checked).
     */
    private fun run(k: Keyboard, o: Double): Map<String, String> {
        active = k
        k.restart()
        val seen = LinkedHashMap<String, String>()
        fun quick(name: String, field: Field, t: Double) {
            k.open(field, t + o)
            seen[name] = k.mode(field, t + o + 1.5)
        }
        for ((name, field, t) in listOf(
            Triple("rest_text", Field.TEXT, -87.0), Triple("rest_message", Field.MESSAGE, -85.0),
            Triple("rest_email", Field.EMAIL, -83.0), Triple("rest_url", Field.URL, -80.0),
            Triple("rest_search", Field.SEARCH, -78.0), Triple("rest_number", Field.NUMBER, -76.0),
            Triple("rest_phone", Field.PHONE, -73.0), Triple("rest_password", Field.PASSWORD, -71.0),
            Triple("shift", Field.TEXT, -68.0), Triple("capslock", Field.TEXT, -65.0),
            Triple("symbols", Field.TEXT, -62.0), Triple("symbols2", Field.TEXT, -59.0),
            Triple("preview_g", Field.TEXT, -56.0), Triple("preview_q", Field.TEXT, -54.0),
            Triple("accent_e", Field.TEXT, -50.0), Triple("accent_period", Field.TEXT, -47.0),
            Triple("space_hold", Field.TEXT, -45.0),
        )) quick(name, field, t)

        fun typed(name: String, field: Field, t: Double, text: String, wordsAtEnd: Boolean) {
            k.open(field, t + o)
            // A letter is input; Space or "." right after a word commits it.
            var previous = ' '
            for (c in text) {
                if (!c.isLetter() && previous.isLetter()) k.clip.onWordCommitted() else k.clip.onInput()
                previous = c
            }
            seen[name] = k.mode(field, t + o + 2.0, words = wordsAtEnd)
        }
        typed("typing_partial", Field.TEXT, -41.0, "th", wordsAtEnd = true)
        typed("typo_helo", Field.TEXT, -37.0, "helo", wordsAtEnd = true)
        typed("autocorrect_teh", Field.TEXT, -34.0, "teh ", wordsAtEnd = true)
        typed("nextword", Field.TEXT, -31.0, "how are ", wordsAtEnd = true)
        // "i think its fine. ": a sentence start after it, so no next words.
        typed("sentence", Field.MESSAGE, -29.0, "i think its fine. ", wordsAtEnd = false)
        typed("emoji_suggest", Field.TEXT, -25.0, "i love pizza", wordsAtEnd = true)

        fun panel(name: String, t: Double) {
            k.open(Field.TEXT, t + o)
            seen[name] = k.mode(Field.TEXT, t + o + 2.0, panel = true)
        }
        panel("emoji", -20.0)
        panel("emoji_search", -17.0)
        panel("skin_tone", -11.0)
        panel("menu", -5.0)

        // clip_strip: the playground copies three clips once the keyboard is up.
        k.open(Field.TEXT, o - 0.5)
        copyThree(o)
        seen["clip_strip"] = k.mode(Field.TEXT, o + 2.2)
        // clipboard: the same three again, then the clipboard panel.
        k.open(Field.TEXT, o + 4.0)
        copyThree(o + 5.7)
        seen["clipboard"] = k.mode(Field.TEXT, o + 8.0, panel = true)
        assertTrue("clipboard panel keeps the offer", k.clip.chip(el(o + 8.0), password = false) != null)
        panel("theme_panel", 12.0)
        panel("panel_textedit", 16.0)
        quick("panel_onehanded", Field.TEXT, 22.0)
        quick("panel_resize", Field.TEXT, 28.0)
        quick("panel_floating", Field.TEXT, 34.0)
        // capture.py force-stops Frog after its floating scene (its exit taps leave the pref on).
        if (k.frog) k.restart()

        // glide_hello_world: "hello", then "world" commits the glided "hello".
        k.open(Field.TEXT, o + 42.0)
        k.clip.onInput()
        k.clip.onWordCommitted()
        seen["glide_hello_world"] = k.mode(Field.TEXT, o + 44.0, words = true)

        // rec_typing: the chip at the start; "hello " hides it in this field.
        k.open(Field.TEXT, o + 46.0)
        seen["rec_typing:start"] = k.mode(Field.TEXT, o + 47.0)
        repeat(5) { k.clip.onInput() }
        k.clip.onWordCommitted()
        seen["rec_typing:after hello"] = k.mode(Field.TEXT, o + 48.0)

        // rec_accent_cursor: "é" from the e key's panel, then a space-bar cursor drag.
        k.open(Field.TEXT, o + 56.0)
        seen["rec_accent_cursor:start"] = k.mode(Field.TEXT, o + 57.0)
        k.clip.onInput()
        k.clip.endDeleteRun()
        seen["rec_accent_cursor:after drag"] = k.mode(Field.TEXT, o + 61.0)

        // rec_glide: the chip until the first glide.
        k.open(Field.TEXT, o + 66.0)
        seen["rec_glide:start"] = k.mode(Field.TEXT, o + 67.0)
        k.clip.onInput()
        k.clip.onWordCommitted()

        // rec_delete_hold: a 4 s hold from the end of the prefilled field, then the words after "brown".
        k.open(Field.TEXT, o + 72.0)
        seen["rec_delete_hold:start"] = k.mode(Field.TEXT, o + 73.0)
        val text = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"
        var cursor = text.length
        var holdChip = "CHIP"
        for (i in 0 until 72) {
            val at = o + 73.5 + 0.4 + 0.05 * i
            k.clip.deleteUndo.record(text.substring(cursor - 1, cursor), el(at), held = true, cursorBefore = cursor)
            cursor--
            val chip = k.clip.chip(el(at), password = false, selStart = cursor, selEnd = cursor)
            if (chip?.kind != Strip.ChipKind.CLIP) holdChip = "${chip?.kind} at delete $i"
        }
        seen["rec_delete_hold:hold"] = holdChip
        k.clip.deleteUndo.released(el(o + 77.5))
        assertTrue(k.clip.deleteUndo.heldPress)
        val settle = DeleteSettle.after(text.substring(0, cursor), null, held = k.clip.deleteUndo.heldPress, lastDeleted = k.clip.deleteUndo.lastDeleted)
        seen["rec_delete_hold:end"] = k.mode(Field.TEXT, o + 78.3, words = settle is DeleteSettle.Predict)
        assertEquals("The quick brown", text.substring(0, cursor))

        if (k.frog) {
            // The debug build's pretend Mac and password manager (Frog extras).
            k.open(Field.TEXT, o + 85.0, demoMac = true)
            k.clip.onMacClip("Dinner at 8?", el(o + 85.2), demo = true)
            seen["extras_mac"] = k.mode(Field.TEXT, o + 86.0)
            k.open(Field.TEXT, o + 87.0, demoMac = true)
            seen["extras_mac_page"] = k.mode(Field.TEXT, o + 88.0, panel = true)
            k.open(Field.PASSWORD, o + 90.0)
            seen["extras_autofill"] = k.mode(Field.PASSWORD, o + 91.5, autofill = true)
        } else {
            quick("extras_mac", Field.TEXT, 85.0)
            quick("extras_mac_page", Field.TEXT, 87.0)
            quick("extras_autofill", Field.PASSWORD, 90.0)
        }
        active = null
        return seen
    }

    /** What the strip showed in every scene after a copy of "Call Anna back" younger than 312 s. */
    private fun withYoungCopy(): Map<String, String> = linkedMapOf(
        "rest_text" to "CHIP", "rest_message" to "CHIP", "rest_email" to "CHIP", "rest_url" to "CHIP",
        "rest_search" to "CHIP", "rest_number" to "PAD", "rest_phone" to "PAD", "rest_password" to "CHIP_MASKED",
        "shift" to "CHIP", "capslock" to "CHIP",
    )

    private fun afterTheCopies(): Map<String, String> = linkedMapOf(
        "clip_strip" to "CHIP", "clipboard" to "PANEL_HEADER", "theme_panel" to "PANEL_HEADER",
        "panel_textedit" to "PANEL_HEADER", "panel_onehanded" to "CHIP", "panel_resize" to "CHIP",
        "panel_floating" to "CHIP", "glide_hello_world" to "SUGGESTIONS",
        "rec_typing:start" to "CHIP", "rec_typing:after hello" to "TOOLBAR",
        "rec_accent_cursor:start" to "CHIP", "rec_accent_cursor:after drag" to "CHIP",
        "rec_glide:start" to "CHIP", "rec_delete_hold:start" to "CHIP", "rec_delete_hold:hold" to "CHIP",
        "rec_delete_hold:end" to "SUGGESTIONS",
        "extras_mac" to "CHIP", "extras_mac_page" to "CHIP", "extras_autofill" to "CHIP_MASKED",
    )

    private val typing = linkedMapOf(
        "typing_partial" to "SUGGESTIONS", "typo_helo" to "SUGGESTIONS", "autocorrect_teh" to "SUGGESTIONS",
        "nextword" to "SUGGESTIONS", "sentence" to "TOOLBAR", "emoji_suggest" to "SUGGESTIONS",
        "emoji" to "PANEL_HEADER", "emoji_search" to "PANEL_HEADER", "skin_tone" to "PANEL_HEADER", "menu" to "PANEL_HEADER",
    )

    private val idleUntilSpaceHold = listOf("symbols", "symbols2", "preview_g", "preview_q", "accent_e", "accent_period", "space_hold")

    private fun assertScenes(run: String, expected: Map<String, String>, seen: Map<String, String>) {
        for ((scene, mode) in expected) assertEquals("$run $scene", mode, seen[scene])
    }

    /** The four runs in capture order on one clipboard, which held only an old copy before T0. */
    private fun replay(): List<Map<String, String>> {
        copy("Call Anna back", -1_000.0)
        val gboard = Keyboard(frog = false)
        val frog = Keyboard(frog = true)
        val gboardLight = run(gboard, 0.0)
        val frogLight = run(frog, 186.0)
        val gboardDark = run(gboard, 376.0)
        val frogDark = run(frog, 562.0)
        return listOf(gboardLight, frogLight, gboardDark, frogDark)
    }

    @Test fun gboardsLightRunScenesShowWhatGboardShowed() {
        val seen = replay()[0]
        // Before T0 the clipboard holds only an old copy: the toolbar, the number row in the password field.
        val before = linkedMapOf(
            "rest_text" to "TOOLBAR", "rest_message" to "TOOLBAR", "rest_email" to "TOOLBAR", "rest_url" to "TOOLBAR",
            "rest_search" to "TOOLBAR", "rest_number" to "PAD", "rest_phone" to "PAD", "rest_password" to "NUMBER_ROW",
            "shift" to "TOOLBAR", "capslock" to "TOOLBAR",
        )
        for (scene in idleUntilSpaceHold) before[scene] = "TOOLBAR"
        assertScenes("gboard light", before + typing + afterTheCopies(), seen)
    }

    @Test fun gboardsDarkRunScenesShowWhatGboardShowed() {
        val seen = replay()[2]
        // Frog's light run copied the same text again at T0+186 s and T0+192 s: the offer still runs from
        // T0. The capslock field (311 s) offers it, the symbols field (314 s) and the scenes after it do not.
        val expected = LinkedHashMap(withYoungCopy())
        for (scene in idleUntilSpaceHold) expected[scene] = "TOOLBAR"
        // The dark clip_strip copy, made after that offer was over, starts a new one for every field after it.
        assertScenes("gboard dark", expected + typing + afterTheCopies(), seen)
    }

    @Test fun frogsDarkRunShowsWhatGboardsDarkRunShowedApartFromFrogsExtras() {
        val seen = replay()[3]
        val expected = LinkedHashMap(withYoungCopy())
        for (scene in idleUntilSpaceHold) expected[scene] = "TOOLBAR"
        val after = LinkedHashMap(afterTheCopies())
        // Frog's extras: the pretend Mac's clip, the Mac page, the password manager's logins.
        after["extras_mac"] = "CHIP"
        after["extras_mac_page"] = "PANEL_HEADER"
        after["extras_autofill"] = "AUTOFILL"
        assertScenes("frog dark", expected + typing + after, seen)
    }

    @Test fun frogsLightRunOffersGboardsCopyBeforeItsOwn() {
        // Frog's light run opened its first field 99 s after Gboard's light clipboard copy, so unlike Gboard's
        // light run (nothing young on the clipboard) it offers that copy until its own scenes copy again; the
        // force-stop after panel_floating does not end the offer.
        val seen = replay()[1]
        val expected = LinkedHashMap(withYoungCopy())
        for (scene in idleUntilSpaceHold) expected[scene] = "CHIP"
        val after = LinkedHashMap(afterTheCopies())
        after["extras_mac_page"] = "PANEL_HEADER"
        after["extras_autofill"] = "AUTOFILL"
        assertScenes("frog light", expected + typing + after, seen)
    }
}
