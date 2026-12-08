package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

/**
 * capture.py's r07c run replayed scene by scene through [ClipChipState] and [StripModeRules] on one
 * shared clipboard: what the strip shows in every scene, for Gboard (the model of what its captures
 * showed) and for Frog, in the order the capture ran them: Gboard light, Frog light, Gboard dark, Frog
 * dark, then the language runs (captured with --lang after them).
 *
 * - Every keyboard and theme run starts with a warm-up field that empties the clipboard ('clearclip'),
 *   then opens one field per scene (Home, then the playground started again: a closed field and a new
 *   one). A field opens 0.8 s after the previous screenshot ([TIMES]: the screenshots' file times).
 * - clip_strip and clipboard copy "Meeting at 5pm in room 4", "https://example.com/docs" and
 *   "Call Anna back" 1.2, 1.9 and 2.6 s after their field opens. Android 12+ tells the keyboard in use
 *   about each copy twice (when it is set and once its text is classified): every copy reaches the
 *   active keyboard twice.
 * - Frog's floating scene has no exit taps, so capture.py force-stops Frog after it, rewrites its prefs
 *   from a copy read just before (the clip keys unchanged), sets the keyboard again and opens one more
 *   text field: a new process reading the same prefs ([Keyboard.restart]).
 * - The words of glide_hello_world, rec_typing and rec_glide are committed (onWordCommitted).
 * - The language runs' Frog setup force-stops it and writes prefs holding only its languages.
 *
 * The r07c captures show the chip ("Call Anna b…") from clip_strip on in both keyboards' runs, also after
 * Frog's restart, and the toolbar (number row, pads) before it; clip ages never exceed about 96 s.
 */
class ClipChipReplayTest {
    private enum class Field(val inputType: Int, val pad: Boolean = false) {
        TEXT(0x1), MESSAGE(0x41), EMAIL(0x21), URL(0x11), SEARCH(0x1 or 0x80000), NUMBER(0x2, pad = true),
        PHONE(0x3, pad = true), PASSWORD(0x81);

        val key = ClipChipState.FieldKey("com.tillo.frogcompanion", 1, null, inputType, name)
        val password: Boolean get() = StripModeRules.isPassword(inputType)
    }

    /** 22:45:00 on the capture day on the wall clock, and the elapsed clock of a phone booted an hour before. */
    private val wall0 = 1_765_000_000_000L
    private val boot = 3_600_000L
    private fun el(s: Double) = boot + (s * 1000).roundToLong()
    private fun wl(s: Double) = wall0 + (s * 1000).roundToLong()

    /** Seconds after 22:45:00 of a screenshot's file time "HH:MM:SS". */
    private fun secs(hms: String): Double {
        val (h, m, s) = hms.split(':').map { it.toInt() }
        return ((h - 22) * 3600 + (m - 45) * 60 + s).toDouble()
    }

    /** The screenshot time (mid-second) of [scene] in [ime]'s [theme] run. */
    private fun shot(scene: String, ime: String, theme: String): Double =
        secs(SHOTS.getValue("${scene}__${ime}__$theme")) + 0.5

    // The one clipboard -------------------------------------------------------------------------------

    private var clipText: String? = null
    private var clipAt = 0.0
    private var active: Keyboard? = null
    /** Wall times of every "Call Anna back" copy, per run. */
    private val annaCopies = ArrayList<Double>()

    private fun clearClip() {
        clipText = null
    }

    /** A copy at [t]: told twice to the keyboard in use (set, then classified 0.15 s later). */
    private fun copy(text: String, t: Double) {
        clipText = text
        clipAt = t
        for (dt in listOf(0.0, 0.15)) {
            active?.clip?.onLocalCopy(text, historyOn = true, now = el(t + dt), copiedAt = wl(t), wallNow = wl(t + dt))
        }
        if (text == "Call Anna back") annaCopies += t
    }

    private fun copyThree(open: Double) {
        copy("Meeting at 5pm in room 4", open + 1.2)
        copy("https://example.com/docs", open + 1.9)
        copy("Call Anna back", open + 2.6)
    }

    /** One keyboard: its offer state, built again when its service or process starts; its prefs kept. */
    private inner class Keyboard(val frog: Boolean) {
        val name = if (frog) "frog" else "gboard"
        /** The keyboard's prefs file: the anchors and the ended copy, both kept across restarts. */
        var prefs = HashMap<String, String>()
        var clip = start()

        private fun store(key: String) = object : CopyAnchors.Store {
            override fun read(): String? = prefs[key]
            override fun write(value: String) {
                prefs[key] = value
            }
        }

        private fun start() = ClipChipState().apply {
            anchors.store = store(PrefsCopyAnchorStore.KEY)
            endedStore = store(PrefsCopyAnchorStore.ENDED_KEY)
        }

        /** The service was created again (the keyboard was picked again) or its process restarted. */
        fun restart() {
            clip = start()
        }

        /**
         * Home closed the field, then the playground opened [field] at [t]: onStartInputView (the demo Mac
         * clip handed over with [macClip], or the demo ended), then the clipboard read as the service reads it.
         */
        fun open(field: Field, t: Double, macClip: String? = null) {
            clip.onFieldClosed()
            clip.onFieldStart(restarting = true, key = field.key, now = el(t))
            if (macClip == null) clip.onDemoEnded(el(t)) else clip.onMacClip(macClip, el(t), demo = true)
            val text = clipText
            if (text == null) {
                clip.onClipboardEmpty()
                return
            }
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

    /**
     * Every scene of capture.py's SCENES for keyboard [k] in [theme]: what the strip shows at each
     * screenshot, and for the recordings at their start and the moments checked.
     */
    private fun run(k: Keyboard, theme: String): Map<String, String> {
        active = k
        k.restart()
        val seen = LinkedHashMap<String, String>()
        fun shot(scene: String) = shot(scene, k.name, theme)
        var last = shot("rest_text") - 3.0
        // The warm-up field empties the clipboard before the keyboard opens.
        clearClip()
        k.open(Field.TEXT, last - 3.5)

        /** The field of [scene] opens: 0.8 s after the screenshot before it. */
        fun open(scene: String, field: Field, macClip: String? = null): Double {
            val t = last + 0.8
            k.open(field, t, macClip)
            last = shot(scene)
            return t
        }
        fun still(scene: String, field: Field) {
            open(scene, field)
            seen[scene] = k.mode(field, last)
        }
        for ((scene, field) in listOf(
            "rest_text" to Field.TEXT, "rest_message" to Field.MESSAGE, "rest_email" to Field.EMAIL,
            "rest_url" to Field.URL, "rest_search" to Field.SEARCH, "rest_number" to Field.NUMBER,
            "rest_phone" to Field.PHONE, "rest_password" to Field.PASSWORD, "shift" to Field.TEXT,
            "capslock" to Field.TEXT, "symbols" to Field.TEXT, "symbols2" to Field.TEXT, "preview_g" to Field.TEXT,
            "preview_q" to Field.TEXT, "accent_e" to Field.TEXT, "accent_period" to Field.TEXT,
            "space_hold" to Field.TEXT,
        )) still(scene, field)

        fun typed(scene: String, field: Field, text: String, wordsAtEnd: Boolean) {
            open(scene, field)
            // A letter is input; Space or "." right after a word commits it.
            var previous = ' '
            for (c in text) {
                if (!c.isLetter() && previous.isLetter()) k.clip.onWordCommitted() else k.clip.onInput()
                previous = c
            }
            seen[scene] = k.mode(field, last, words = wordsAtEnd)
        }
        typed("typing_partial", Field.TEXT, "th", wordsAtEnd = true)
        typed("typo_helo", Field.TEXT, "helo", wordsAtEnd = true)
        typed("autocorrect_teh", Field.TEXT, "teh ", wordsAtEnd = true)
        typed("nextword", Field.TEXT, "how are ", wordsAtEnd = true)
        // "i think its fine. ": a sentence start after it, so no next words.
        typed("sentence", Field.MESSAGE, "i think its fine. ", wordsAtEnd = false)
        typed("emoji_suggest", Field.TEXT, "i love pizza", wordsAtEnd = true)

        fun panel(scene: String) {
            open(scene, Field.TEXT)
            seen[scene] = k.mode(Field.TEXT, last, panel = true)
        }
        for (scene in listOf("emoji", "emoji_search", "skin_tone", "menu")) panel(scene)

        // clip_strip: the playground copies three clips once the keyboard is up.
        val clipStrip = open("clip_strip", Field.TEXT)
        copyThree(clipStrip)
        seen["clip_strip"] = k.mode(Field.TEXT, last)
        // clipboard: the same three again, then the clipboard panel, which keeps the offer.
        val clipboard = open("clipboard", Field.TEXT)
        copyThree(clipboard)
        seen["clipboard"] = k.mode(Field.TEXT, last, panel = true)
        assertTrue("clipboard panel keeps the offer", k.clip.chip(el(last), password = false) != null)
        panel("theme_panel")
        panel("panel_textedit")
        still("panel_onehanded", Field.TEXT)
        still("panel_resize", Field.TEXT)
        still("panel_floating", Field.TEXT)
        if (k.frog) {
            // capture.py: force-stop, prefs written back from the copy read just before, the keyboard set
            // again, one more text field. A new process with the same prefs.
            k.prefs = HashMap(k.prefs)
            k.restart()
            k.open(Field.TEXT, last + 1.5)
            seen["restart_field"] = k.mode(Field.TEXT, last + 3.0)
            last += 4.0
        }

        // glide_hello_world: "hello", then "world" commits the glided "hello".
        open("glide_hello_world", Field.TEXT)
        k.clip.onInput()
        k.clip.onWordCommitted()
        seen["glide_hello_world"] = k.mode(Field.TEXT, last, words = true)

        // rec_typing: the chip at the start; "hello " hides it in this field (next words then).
        var t = open("rec_typing", Field.TEXT)
        seen["rec_typing:start"] = k.mode(Field.TEXT, t + 1.0)
        repeat(5) { k.clip.onInput() }
        k.clip.onWordCommitted()
        seen["rec_typing:after hello"] = k.mode(Field.TEXT, t + 2.0, words = true)
        assertTrue("a committed word hides the chip in its field", k.clip.chip(el(t + 2.0), password = false) == null)

        // rec_accent_cursor: "é" from the e key's panel, then a space-bar cursor drag; the chip again at the end.
        t = open("rec_accent_cursor", Field.TEXT)
        seen["rec_accent_cursor:start"] = k.mode(Field.TEXT, t + 1.0)
        k.clip.onInput()
        k.clip.endDeleteRun()
        seen["rec_accent_cursor:end"] = k.mode(Field.TEXT, last)

        // rec_glide: the chip until the first glide.
        t = open("rec_glide", Field.TEXT)
        seen["rec_glide:start"] = k.mode(Field.TEXT, t + 1.0)
        k.clip.onInput()
        k.clip.onWordCommitted()

        // rec_delete_hold: a 4 s hold from the end of the prefilled field back to "The quick brown |".
        t = open("rec_delete_hold", Field.TEXT)
        seen["rec_delete_hold:start"] = k.mode(Field.TEXT, t + 1.0)
        val text = "The quick brown fox jumps over the lazy dog and then runs back home again before dinner"
        val stop = "The quick brown ".length
        var cursor = text.length
        var holdChip = "CHIP"
        val down = t + 3.3
        var i = 0
        while (cursor > stop) {
            val at = down + 0.4 + (3.6 / (text.length - stop)) * i++
            k.clip.deleteUndo.record(text.substring(cursor - 1, cursor), el(at), held = i > 1, cursorBefore = cursor)
            cursor--
            val chip = k.clip.chip(el(at), password = false, selStart = cursor, selEnd = cursor)
            if (chip?.kind != Strip.ChipKind.CLIP && holdChip == "CHIP") holdChip = "${chip?.kind} at delete $i"
        }
        seen["rec_delete_hold:hold"] = holdChip
        k.clip.deleteUndo.released(el(down + 4.0))
        val settle = DeleteSettle.after(text.substring(0, cursor), null, held = k.clip.deleteUndo.heldPress, lastDeleted = k.clip.deleteUndo.lastDeleted)
        assertEquals('f', k.clip.deleteUndo.lastDeleted)
        seen["rec_delete_hold:end"] = k.mode(Field.TEXT, down + 4.5, words = settle != DeleteSettle.Idle)

        if (k.frog) {
            // The debug build's pretend Mac and password manager (Frog extras).
            open("extras_mac", Field.TEXT, macClip = "Dinner at 8?")
            seen["extras_mac"] = k.mode(Field.TEXT, last)
            open("extras_mac_page", Field.TEXT, macClip = "Dinner at 8?")
            seen["extras_mac_page"] = k.mode(Field.TEXT, last, panel = true)
            open("extras_autofill", Field.PASSWORD)
            seen["extras_autofill"] = k.mode(Field.PASSWORD, last, autofill = true)
        } else {
            still("extras_mac", Field.TEXT)
            still("extras_mac_page", Field.TEXT)
            still("extras_autofill", Field.PASSWORD)
        }
        active = null
        return seen
    }

    /** capture.py --lang for keyboard [k] in [theme]; [setup]: the first theme, which sets up the languages first. */
    private fun langRun(k: Keyboard, theme: String, setup: Boolean): Map<String, String> {
        active = k
        k.restart()
        val first = shot("lang_rest", k.name, theme)
        if (setup) {
            if (k.frog) {
                // Force-stopped, its prefs written with its languages only, set again, one text field.
                k.prefs = HashMap()
                k.restart()
            }
            k.open(Field.TEXT, first - 12.0)
        }
        clearClip()
        k.open(Field.TEXT, first - 6.0)
        val seen = LinkedHashMap<String, String>()
        var last = first - 3.0
        for (scene in listOf("lang_rest", "lang_space_hold", "lang_globe")) {
            k.open(Field.TEXT, last + 0.8)
            last = shot(scene, k.name, theme)
            seen[scene] = k.mode(Field.TEXT, last)
        }
        active = null
        return seen
    }

    private val before = linkedMapOf(
        "rest_text" to "TOOLBAR", "rest_message" to "TOOLBAR", "rest_email" to "TOOLBAR", "rest_url" to "TOOLBAR",
        "rest_search" to "TOOLBAR", "rest_number" to "PAD", "rest_phone" to "PAD", "rest_password" to "NUMBER_ROW",
        "shift" to "TOOLBAR", "capslock" to "TOOLBAR", "symbols" to "TOOLBAR", "symbols2" to "TOOLBAR",
        "preview_g" to "TOOLBAR", "preview_q" to "TOOLBAR", "accent_e" to "TOOLBAR", "accent_period" to "TOOLBAR",
        "space_hold" to "TOOLBAR",
        "typing_partial" to "SUGGESTIONS", "typo_helo" to "SUGGESTIONS", "autocorrect_teh" to "SUGGESTIONS",
        "nextword" to "SUGGESTIONS", "sentence" to "TOOLBAR", "emoji_suggest" to "SUGGESTIONS",
        "emoji" to "PANEL_HEADER", "emoji_search" to "PANEL_HEADER", "skin_tone" to "PANEL_HEADER", "menu" to "PANEL_HEADER",
    )

    private val afterTheCopies = linkedMapOf(
        "clip_strip" to "CHIP", "clipboard" to "PANEL_HEADER", "theme_panel" to "PANEL_HEADER",
        "panel_textedit" to "PANEL_HEADER", "panel_onehanded" to "CHIP", "panel_resize" to "CHIP",
        "panel_floating" to "CHIP", "glide_hello_world" to "SUGGESTIONS",
        "rec_typing:start" to "CHIP", "rec_typing:after hello" to "SUGGESTIONS",
        "rec_accent_cursor:start" to "CHIP", "rec_accent_cursor:end" to "CHIP",
        "rec_glide:start" to "CHIP", "rec_delete_hold:start" to "CHIP", "rec_delete_hold:hold" to "CHIP",
        "rec_delete_hold:end" to "SUGGESTIONS",
        "extras_mac" to "CHIP", "extras_mac_page" to "CHIP", "extras_autofill" to "CHIP_MASKED",
    )

    /** What Gboard's r07c captures show in every scene of a run. */
    private val gboardScenes: Map<String, String> = before + afterTheCopies

    /**
     * What Frog must show: the same, apart from its extras (the pretend Mac's clip is a chip too, the Mac
     * page, the password manager's logins) and the extra field the capture opens after its restart.
     */
    private val frogScenes: Map<String, String> = LinkedHashMap(gboardScenes).apply {
        val i = "glide_hello_world"
        val copy = LinkedHashMap<String, String>()
        for ((k, v) in this) {
            if (k == i) copy["restart_field"] = "CHIP"
            copy[k] = v
        }
        clear()
        putAll(copy)
        this["extras_mac_page"] = "PANEL_HEADER"
        this["extras_autofill"] = "AUTOFILL"
    }

    private val langScenes = linkedMapOf("lang_rest" to "TOOLBAR", "lang_space_hold" to "TOOLBAR", "lang_globe" to "TOOLBAR")

    private fun assertScenes(run: String, expected: Map<String, String>, seen: Map<String, String>) {
        assertEquals("$run scenes", expected.keys.toList(), seen.keys.toList())
        for ((scene, mode) in expected) assertEquals("$run $scene", mode, seen[scene])
    }

    /** The capture's runs in order, on one clipboard. */
    private fun replay(withFrog: Boolean = true): Map<String, Map<String, String>> {
        // Before the capture the clipboard held an old copy.
        clipText = "Call Anna back"
        clipAt = -1_000.0
        val gboard = Keyboard(frog = false)
        val frog = Keyboard(frog = true)
        val out = LinkedHashMap<String, Map<String, String>>()
        out["gboard light"] = run(gboard, "light")
        if (withFrog) out["frog light"] = run(frog, "light")
        out["gboard dark"] = run(gboard, "dark")
        if (withFrog) out["frog dark"] = run(frog, "dark")
        out["gboard light lang"] = langRun(gboard, "light", setup = true)
        if (withFrog) out["frog light lang"] = langRun(frog, "light", setup = true)
        out["gboard dark lang"] = langRun(gboard, "dark", setup = false)
        if (withFrog) out["frog dark lang"] = langRun(frog, "dark", setup = false)
        return out
    }

    @Test fun frogShowsWhatGboardShowedInEveryR07cSceneOfBothThemes() {
        val runs = replay()
        assertScenes("frog light", frogScenes, runs.getValue("frog light"))
        assertScenes("frog dark", frogScenes, runs.getValue("frog dark"))
    }

    @Test fun theGboardModelShowsWhatGboardsR07cCapturesShowed() {
        val runs = replay()
        assertScenes("gboard light", gboardScenes, runs.getValue("gboard light"))
        assertScenes("gboard dark", gboardScenes, runs.getValue("gboard dark"))
        // Gboard alone (no Frog runs between) gives the same: every run starts from an empty clipboard.
        val alone = replay(withFrog = false)
        assertEquals(runs.getValue("gboard light"), alone.getValue("gboard light"))
        assertEquals(runs.getValue("gboard dark"), alone.getValue("gboard dark"))
    }

    @Test fun theLanguageRunsShowTheToolbar() {
        val runs = replay()
        for (run in listOf("gboard light lang", "frog light lang", "gboard dark lang", "frog dark lang")) {
            assertScenes(run, langScenes, runs.getValue(run))
        }
    }

    @Test fun theReplayFollowsTheCaptureTimeline() {
        replay()
        // Four clip_strip and four clipboard copies of "Call Anna back", close to the times the files give
        // (Gboard light 22:46:47, Frog light 22:49:53, Gboard dark 22:53:05, Frog dark 22:56:11).
        val clipStrip = annaCopies.filterIndexed { i, _ -> i % 2 == 0 }
        val expected = listOf("22:46:47", "22:49:53", "22:53:05", "22:56:11").map(::secs)
        assertEquals(4, clipStrip.size)
        for ((got, want) in clipStrip.zip(expected)) assertTrue("$got vs $want", kotlin.math.abs(got - want) <= 2.0)
        // The oldest clip any captured scene showed: about 96 s (extras_autofill).
        for ((ime, copyAt) in listOf("gboard" to clipStrip[0], "frog" to clipStrip[1])) {
            val age = shot("extras_autofill", ime, "light") - copyAt
            assertTrue("$ime $age", age in 80.0..100.0)
        }
    }

    private companion object {
        /** r07c's screenshot file times (SP/r07c_times.txt, recordings left out), in capture order. */
        val SHOTS: Map<String, String> = """
            22:45:21 rest_text__gboard__light
            22:45:24 rest_message__gboard__light
            22:45:26 rest_email__gboard__light
            22:45:28 rest_url__gboard__light
            22:45:31 rest_search__gboard__light
            22:45:33 rest_number__gboard__light
            22:45:35 rest_phone__gboard__light
            22:45:38 rest_password__gboard__light
            22:45:41 shift__gboard__light
            22:45:44 capslock__gboard__light
            22:45:47 symbols__gboard__light
            22:45:50 symbols2__gboard__light
            22:45:53 preview_g__gboard__light
            22:45:55 preview_q__gboard__light
            22:45:59 accent_e__gboard__light
            22:46:02 accent_period__gboard__light
            22:46:06 space_hold__gboard__light
            22:46:09 typing_partial__gboard__light
            22:46:13 typo_helo__gboard__light
            22:46:16 autocorrect_teh__gboard__light
            22:46:19 nextword__gboard__light
            22:46:23 sentence__gboard__light
            22:46:26 emoji_suggest__gboard__light
            22:46:30 emoji__gboard__light
            22:46:35 emoji_search__gboard__light
            22:46:41 skin_tone__gboard__light
            22:46:45 menu__gboard__light
            22:46:49 clip_strip__gboard__light
            22:46:57 clipboard__gboard__light
            22:47:03 theme_panel__gboard__light
            22:47:08 panel_textedit__gboard__light
            22:47:14 panel_onehanded__gboard__light
            22:47:20 panel_resize__gboard__light
            22:47:26 panel_floating__gboard__light
            22:47:34 glide_hello_world__gboard__light
            22:47:46 rec_typing__gboard__light
            22:47:55 rec_accent_cursor__gboard__light
            22:48:02 rec_glide__gboard__light
            22:48:11 rec_delete_hold__gboard__light
            22:48:13 extras_mac__gboard__light
            22:48:15 extras_mac_page__gboard__light
            22:48:21 extras_autofill__gboard__light
            22:48:28 rest_text__frog__light
            22:48:30 rest_message__frog__light
            22:48:32 rest_email__frog__light
            22:48:35 rest_url__frog__light
            22:48:37 rest_search__frog__light
            22:48:39 rest_number__frog__light
            22:48:42 rest_phone__frog__light
            22:48:44 rest_password__frog__light
            22:48:47 shift__frog__light
            22:48:50 capslock__frog__light
            22:48:53 symbols__frog__light
            22:48:56 symbols2__frog__light
            22:48:59 preview_g__frog__light
            22:49:01 preview_q__frog__light
            22:49:04 accent_e__frog__light
            22:49:08 accent_period__frog__light
            22:49:12 space_hold__frog__light
            22:49:15 typing_partial__frog__light
            22:49:18 typo_helo__frog__light
            22:49:22 autocorrect_teh__frog__light
            22:49:25 nextword__frog__light
            22:49:29 sentence__frog__light
            22:49:32 emoji_suggest__frog__light
            22:49:36 emoji__frog__light
            22:49:41 emoji_search__frog__light
            22:49:47 skin_tone__frog__light
            22:49:51 menu__frog__light
            22:49:55 clip_strip__frog__light
            22:50:03 clipboard__frog__light
            22:50:09 theme_panel__frog__light
            22:50:14 panel_textedit__frog__light
            22:50:20 panel_onehanded__frog__light
            22:50:26 panel_resize__frog__light
            22:50:32 panel_floating__frog__light
            22:50:41 glide_hello_world__frog__light
            22:50:52 rec_typing__frog__light
            22:51:01 rec_accent_cursor__frog__light
            22:51:08 rec_glide__frog__light
            22:51:17 rec_delete_hold__frog__light
            22:51:19 extras_mac__frog__light
            22:51:23 extras_mac_page__frog__light
            22:51:29 extras_autofill__frog__light
            22:51:38 rest_text__gboard__dark
            22:51:40 rest_message__gboard__dark
            22:51:43 rest_email__gboard__dark
            22:51:45 rest_url__gboard__dark
            22:51:47 rest_search__gboard__dark
            22:51:50 rest_number__gboard__dark
            22:51:52 rest_phone__gboard__dark
            22:51:55 rest_password__gboard__dark
            22:51:57 shift__gboard__dark
            22:52:00 capslock__gboard__dark
            22:52:03 symbols__gboard__dark
            22:52:07 symbols2__gboard__dark
            22:52:09 preview_g__gboard__dark
            22:52:12 preview_q__gboard__dark
            22:52:15 accent_e__gboard__dark
            22:52:19 accent_period__gboard__dark
            22:52:22 space_hold__gboard__dark
            22:52:26 typing_partial__gboard__dark
            22:52:30 typo_helo__gboard__dark
            22:52:33 autocorrect_teh__gboard__dark
            22:52:36 nextword__gboard__dark
            22:52:40 sentence__gboard__dark
            22:52:44 emoji_suggest__gboard__dark
            22:52:47 emoji__gboard__dark
            22:52:53 emoji_search__gboard__dark
            22:52:59 skin_tone__gboard__dark
            22:53:03 menu__gboard__dark
            22:53:07 clip_strip__gboard__dark
            22:53:15 clipboard__gboard__dark
            22:53:21 theme_panel__gboard__dark
            22:53:26 panel_textedit__gboard__dark
            22:53:32 panel_onehanded__gboard__dark
            22:53:38 panel_resize__gboard__dark
            22:53:44 panel_floating__gboard__dark
            22:53:52 glide_hello_world__gboard__dark
            22:54:04 rec_typing__gboard__dark
            22:54:13 rec_accent_cursor__gboard__dark
            22:54:20 rec_glide__gboard__dark
            22:54:29 rec_delete_hold__gboard__dark
            22:54:31 extras_mac__gboard__dark
            22:54:33 extras_mac_page__gboard__dark
            22:54:39 extras_autofill__gboard__dark
            22:54:46 rest_text__frog__dark
            22:54:48 rest_message__frog__dark
            22:54:50 rest_email__frog__dark
            22:54:53 rest_url__frog__dark
            22:54:55 rest_search__frog__dark
            22:54:57 rest_number__frog__dark
            22:55:00 rest_phone__frog__dark
            22:55:02 rest_password__frog__dark
            22:55:05 shift__frog__dark
            22:55:08 capslock__frog__dark
            22:55:11 symbols__frog__dark
            22:55:14 symbols2__frog__dark
            22:55:17 preview_g__frog__dark
            22:55:19 preview_q__frog__dark
            22:55:22 accent_e__frog__dark
            22:55:26 accent_period__frog__dark
            22:55:29 space_hold__frog__dark
            22:55:33 typing_partial__frog__dark
            22:55:36 typo_helo__frog__dark
            22:55:40 autocorrect_teh__frog__dark
            22:55:43 nextword__frog__dark
            22:55:47 sentence__frog__dark
            22:55:50 emoji_suggest__frog__dark
            22:55:54 emoji__frog__dark
            22:55:59 emoji_search__frog__dark
            22:56:05 skin_tone__frog__dark
            22:56:09 menu__frog__dark
            22:56:13 clip_strip__frog__dark
            22:56:21 clipboard__frog__dark
            22:56:27 theme_panel__frog__dark
            22:56:32 panel_textedit__frog__dark
            22:56:38 panel_onehanded__frog__dark
            22:56:44 panel_resize__frog__dark
            22:56:50 panel_floating__frog__dark
            22:56:59 glide_hello_world__frog__dark
            22:57:10 rec_typing__frog__dark
            22:57:19 rec_accent_cursor__frog__dark
            22:57:26 rec_glide__frog__dark
            22:57:35 rec_delete_hold__frog__dark
            22:57:37 extras_mac__frog__dark
            22:57:41 extras_mac_page__frog__dark
            22:57:47 extras_autofill__frog__dark
            22:58:33 lang_rest__gboard__light
            22:58:37 lang_space_hold__gboard__light
            22:58:41 lang_globe__gboard__light
            22:58:53 lang_rest__frog__light
            22:58:57 lang_space_hold__frog__light
            22:59:01 lang_globe__frog__light
            22:59:09 lang_rest__gboard__dark
            22:59:13 lang_space_hold__gboard__dark
            22:59:17 lang_globe__gboard__dark
            22:59:25 lang_rest__frog__dark
            22:59:28 lang_space_hold__frog__dark
            22:59:32 lang_globe__frog__dark
        """.trimIndent().lines().filter { it.isNotBlank() }.associate { line ->
            val (time, name) = line.trim().split(' ')
            name to time
        }
    }
}
