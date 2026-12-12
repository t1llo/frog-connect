package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.glide.GlideIndex
import xyz.beffa.frog.companion.keyboard.glide.RankedWordList
import java.util.Locale

/**
 * The US English long-press letters, Gboard's bottom row (emoji key, globe, comma shortcuts) and its
 * languages: a key layout per language, switched with it.
 */
class LayoutsTest {

    private val english = Layouts.letters(FieldKind.TEXT, numberRow = false)

    private fun letterKey(layout: KeyboardLayout, s: String): Key =
        layout.rows.flatten().first { it.type == KeyType.CHAR && it.text == s }

    private fun bottom(layout: KeyboardLayout) = layout.rows.last()

    private fun shortcuts(vararg kinds: ShortcutKind) = kinds.map(Choice::shortcut)

    @Test fun englishMoreKeysAreAospEnglish() {
        val expected = mapOf(
            "a" to listOf("à", "á", "â", "ä", "æ", "ã", "å", "ā"),
            "c" to listOf("ç"),
            "e" to listOf("3", "é", "è", "ê", "ë", "ē"),
            "i" to listOf("8", "î", "ï", "í", "ī", "ì"),
            "n" to listOf("ñ"),
            "o" to listOf("9", "ô", "ö", "ò", "ó", "œ", "ø", "ō", "õ"),
            "s" to listOf("ß"),
            "u" to listOf("7", "û", "ü", "ù", "ú", "ū"),
            "y" to listOf("6", "ÿ", "ý"),
        )
        for ((letter, popup) in expected) assertEquals("popup of $letter", popup, letterKey(english, letter).popup)
    }

    @Test fun lettersWithoutChoicesShowNoDotsOrHint() {
        for (s in "ghjklzxvbmdf".map(Char::toString)) {
            val key = letterKey(english, s)
            assertTrue("$s has no long-press choices", key.popup.isEmpty())
            assertNull("$s has no corner hint", key.hint)
        }
        // The top row's other letters have only their digit.
        for (s in "qwrtp".map(Char::toString)) assertEquals(1, letterKey(english, s).popup.size)
    }

    @Test fun oneLanguageBottomRowHasTheEmojiKey() {
        val row = bottom(english)
        assertEquals(
            listOf(KeyType.TO_SYMBOLS, KeyType.CHAR, KeyType.EMOJI, KeyType.SPACE, KeyType.CHAR, KeyType.ENTER),
            row.map { it.type },
        )
        assertEquals(listOf(1.5f, 1f, 1f, 4f, 1f, 1.5f), row.map { it.width })
        assertEquals(",", row[1].text)
        assertEquals(".", row[4].text)
        // The emoji key is there, so the comma offers one-handed mode and settings only.
        assertEquals(shortcuts(ShortcutKind.ONE_HANDED, ShortcutKind.SETTINGS), row[1].popup)
    }

    @Test fun twoLanguagesPutTheGlobeWhereTheEmojiKeyWas() {
        val layout = Layouts.letters(
            FieldKind.TEXT,
            numberRow = false,
            languages = listOf(SuggestionLanguage.EN, SuggestionLanguage.DE),
            showLanguageKey = true,
        )
        val row = bottom(layout)
        assertEquals(
            listOf(KeyType.TO_SYMBOLS, KeyType.CHAR, KeyType.LANGUAGE, KeyType.SPACE, KeyType.CHAR, KeyType.ENTER),
            row.map { it.type },
        )
        assertEquals(listOf(1.5f, 1f, 1f, 4f, 1f, 1.5f), row.map { it.width })
        // Emoji moves into the comma's panel, first.
        assertEquals(shortcuts(ShortcutKind.EMOJI, ShortcutKind.ONE_HANDED, ShortcutKind.SETTINGS), row[1].popup)
    }

    @Test fun passwordsGetNoEmojiAnywhere() {
        val row = bottom(Layouts.letters(FieldKind.PASSWORD, numberRow = false))
        assertFalse(row.any { it.type == KeyType.EMOJI })
        assertEquals(shortcuts(ShortcutKind.ONE_HANDED, ShortcutKind.SETTINGS), row.first { it.text == "," }.popup)
        val twoLanguages = bottom(Layouts.letters(FieldKind.PASSWORD, numberRow = false, showLanguageKey = true))
        assertEquals(shortcuts(ShortcutKind.ONE_HANDED, ShortcutKind.SETTINGS), twoLanguages.first { it.text == "," }.popup)
    }

    @Test fun atAndSlashOnlyOnEmailAndUrlLayouts() {
        val email = bottom(Layouts.letters(FieldKind.EMAIL, numberRow = false))
        assertEquals("@", email[1].text)
        assertEquals(KeyType.EMOJI, email[2].type)
        val url = bottom(Layouts.letters(FieldKind.URL, numberRow = false))
        assertEquals("/", url[1].text)
        assertEquals(KeyType.EMOJI, url[2].type)
        val comma = bottom(english)[1]
        assertFalse("@" in comma.popup)
        assertFalse("/" in comma.popup)
    }

    @Test fun symbolPagesKeepTheirNumpadKey() {
        val one = bottom(Layouts.symbols(FieldKind.TEXT))
        assertEquals(listOf(KeyType.TO_LETTERS, KeyType.CHAR, KeyType.TO_NUMBERS, KeyType.SPACE, KeyType.CHAR, KeyType.ENTER), one.map { it.type })
        val two = bottom(Layouts.symbols(FieldKind.TEXT, showLanguageKey = true))
        assertEquals(KeyType.LANGUAGE, two[2].type)
        assertEquals(KeyType.TO_NUMBERS, two[3].type)
        assertEquals(10f, two.sumOf { it.width.toDouble() }.toFloat(), 1e-4f)
    }

    @Test fun shortcutChoicesRoundTripAndNeverLookLikeText() {
        for (kind in ShortcutKind.entries) {
            val token = Choice.shortcut(kind)
            assertEquals(kind, Choice.shortcutOf(token))
            // Shift upper-cases popup choices; a token survives that in any locale.
            assertEquals(token, token.uppercase(Locale.ROOT))
            assertEquals(token, token.uppercase(Locale.forLanguageTag("tr")))
        }
        for (text in listOf(",", "", "EMOJI", "", "EMOJIS", "emoji", ".com")) assertNull(text, Choice.shortcutOf(text))
    }

    /** One keyboard row at 40 px per key unit and 50 px tall, as [KeyTouchMachine] sees it. */
    private class RowBoard(row: List<Key>) : KeyBoard<Int> {
        val keys = row
        val lefts = FloatArray(row.size)
        val rights = FloatArray(row.size)
        override val boardWidth = 400f
        override val popupMinTop = -400f
        override val shiftState = ShiftState.OFF

        init {
            var x = 0f
            row.forEachIndexed { i, k ->
                lefts[i] = x
                x += k.width * 40f
                rights[i] = x
            }
        }

        override fun slotAt(x: Float, y: Float): Int = rights.indexOfFirst { x < it }.let { if (it < 0) keys.lastIndex else it }
        override fun keyOf(slot: Int) = keys[slot]
        override fun faceDistanceSq(slot: Int, x: Float, y: Float): Float {
            val dx = maxOf(0f, lefts[slot] - x, x - rights[slot])
            val dy = maxOf(0f, -y, y - 50f)
            return dx * dx + dy * dy
        }
        override fun faceCenterX(slot: Int) = (lefts[slot] + rights[slot]) / 2f
        override fun faceTop(slot: Int) = 0f
    }

    /** Records what the machine commits; choices go through Choice.route, as in KeyboardView.commitChoice. */
    private class Recorder : TouchOutput<Int> {
        val shortcuts = ArrayList<ShortcutKind>()
        val typed = StringBuilder()
        var panel: MoreKeysPanel? = null

        override fun commitChoice(text: String) = Choice.route(text, onShortcut = { shortcuts += it }) { typed.append(it) }
        override fun commitKey(slot: Int) = Unit
        override fun showMoreKeys(pointer: Int, slot: Int, items: List<String>, panel: MoreKeysPanel) { this.panel = panel }
        override fun press(slot: Int, down: Boolean) = Unit
        override fun letGoAtNewerDown(slot: Int) = Unit
        override fun showPreview(pointer: Int, slot: Int) = Unit
        override fun hidePreview(pointer: Int, linger: Boolean) = Unit
        override fun keyDownFeedback(kind: KeyFeedback) = Unit
        override fun haptic(kind: TouchHaptic) = Unit
        override fun delete(repeat: Int) = Unit
        override fun deleteRepeatFeedback() = Unit
        override fun deleteSwipe(words: Int) = Unit
        override fun deleteSwipeEnd(commit: Boolean) = Unit
        override fun deleteRelease() = Unit
        override fun space() = Unit
        override fun enter() = Unit
        override fun shift(state: ShiftState, held: Boolean) = Unit
        override fun switchKey(type: KeyType) = Unit
        override fun symbolChordEnd() = Unit
        override fun spaceLongPress() = Unit
        override fun spaceLongPressCancelled() = Unit
        override fun trackpad(active: Boolean) = Unit
        override fun cursor(steps: Int) = Unit
        override fun selectMoreKey(index: Int) = Unit
        override fun hideMoreKeys() = Unit
    }

    @Test fun longPressingTheCommaDispatchesItsShortcuts() {
        val board = RowBoard(bottom(Layouts.letters(FieldKind.TEXT, numberRow = false, showLanguageKey = true)))
        val out = Recorder()
        val machine = KeyTouchMachine(board, out, TouchConfig(density = 1f))
        val comma = board.keys.indexOfFirst { it.text == "," }
        val x = board.faceCenterX(comma)

        // Held and released in place: the default cell, emoji (the globe took the emoji key's place).
        machine.down(0, x, 25f, 0L)
        machine.onTimer(TouchConfig.LONG_PRESS_MS)
        machine.up(0, x, 25f, 400L)
        assertEquals(listOf(ShortcutKind.EMOJI), out.shortcuts)

        // Slid to the last cell: settings. Nothing is ever typed.
        machine.down(1, x, 25f, 1_000L)
        machine.onTimer(1_000L + TouchConfig.LONG_PRESS_MS)
        val panel = requireNotNull(out.panel)
        val last = panel.count - 1
        // Rows are tracked relative to where the finger was when the panel opened, so only x moves.
        val sx = (panel.cellLeft(last) + panel.cellRight(last)) / 2f
        machine.move(1, sx, 25f, 1_350L)
        machine.up(1, sx, 25f, 1_400L)
        assertEquals(listOf(ShortcutKind.EMOJI, ShortcutKind.SETTINGS), out.shortcuts)
        assertEquals("", out.typed.toString())
    }

    @Test fun routeSendsShortcutsToTheirActionAndTextToTheEditor() {
        val actions = ArrayList<ShortcutKind>()
        val typed = ArrayList<String>()
        for (kind in ShortcutKind.entries) Choice.route(Choice.shortcut(kind), { actions += it }) { typed += it }
        for (text in listOf("é", "@", "/", "SETTINGS", "")) Choice.route(text, { actions += it }) { typed += it }
        assertEquals(ShortcutKind.entries.toList(), actions)
        // Text that merely spells a shortcut's name is typed; a marker never reaches the editor.
        assertEquals(listOf("é", "@", "/", "SETTINGS", ""), typed)
    }

    @Test fun eachShortcutRunsItsOwnEntryPoint() {
        val ran = ArrayList<String>()
        fun run(kind: ShortcutKind) =
            Choice.dispatch(kind, emoji = { ran += "emoji" }, tool = { ran += "tool:$it" }, settings = { ran += "settings" })
        run(ShortcutKind.EMOJI)
        run(ShortcutKind.ONE_HANDED)
        run(ShortcutKind.SETTINGS)
        assertEquals(listOf("emoji", "tool:${ToolbarTool.ONE_HANDED}", "settings"), ran)
    }

    private val en = SuggestionLanguage.EN
    private val es = SuggestionLanguage.ES

    @Test fun spanishLayoutHasADedicatedEnyeKey() {
        val layout = Layouts.letters(FieldKind.TEXT, numberRow = false, keyLayout = KeyLayout.QWERTY_ES, languages = listOf(es))
        assertEquals("asdfghjklñ", layout.rows[1].joinToString("") { it.text })
        assertEquals("QWERTY (Ñ)", KeyLayout.QWERTY_ES.label)
        assertEquals(listOf("n", "ń"), letterKey(layout, "ñ").popup)
        assertEquals(KeyLayout.QWERTY_ES, KeyLayout.defaultFor(es.locale))
    }

    /** Gboard's Spanish row 2: ten keys on row 1's pixel columns (1080 px, 360 dp), ñ in the last. */
    @Test fun spanishRowTwoSitsOnRowOnesColumns() {
        val ref = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)
        val layout = Layouts.letters(FieldKind.TEXT, numberRow = false, keyLayout = KeyLayout.QWERTY_ES, languages = listOf(es))
        val rows = KeyboardGeometry.layout(layout, 1080, ref).rows
        val columns = listOf(13 to 105, 119 to 211, 225 to 318, 332 to 425, 439 to 532, 546 to 639, 653 to 746, 760 to 853, 867 to 960, 974 to 1067)
        assertEquals(columns, rows[0].map { it.face.left.toInt() to it.face.right.toInt() })
        assertEquals(columns, rows[1].map { it.face.left.toInt() to it.face.right.toInt() })
        rows[1].forEach {
            assertEquals(151f, it.face.top, 1f)
            assertEquals(272f, it.face.bottom, 1f)
        }
        assertEquals(597, KeyboardGeometry.layout(layout, 1080, ref).height)
    }

    @Test fun theGlobeSwitchesTheLayoutWithTheLanguage() {
        val prefs = KeyboardPrefs(MemoryPrefs())
        prefs.suggestionLanguages = listOf(en, es)
        assertEquals(KeyLayout.QWERTY, prefs.keyLayout)
        prefs.suggestionLanguages = SuggestionLanguage.afterGlobe(prefs.suggestionLanguages)
        assertEquals(listOf(es, en), prefs.suggestionLanguages)
        assertEquals(KeyLayout.QWERTY_ES, prefs.keyLayout)
        prefs.suggestionLanguages = SuggestionLanguage.afterGlobe(prefs.suggestionLanguages)
        assertEquals(KeyLayout.QWERTY, prefs.keyLayout)
        assertEquals(listOf(en), SuggestionLanguage.afterGlobe(listOf(en)))
    }

    @Test fun eachLanguageKeepsItsOwnLayout() {
        val store = MemoryPrefs()
        val prefs = KeyboardPrefs(store)
        prefs.suggestionLanguages = listOf(en, es)
        prefs.setLayoutFor(en, KeyLayout.QWERTZ)
        assertEquals(KeyLayout.QWERTZ, prefs.layoutFor(en))
        assertEquals(KeyLayout.QWERTY_ES, prefs.layoutFor(es))
        assertEquals(KeyLayout.QWERTZ, prefs.keyLayout)
        // Picking a language's own default again stores no choice, so it keeps following the default.
        prefs.setLayoutFor(en, KeyLayout.QWERTY)
        assertFalse(store.values.keys.any { it.startsWith("key_layout") })
        prefs.setLayoutFor(es, KeyLayout.QWERTY)
        assertEquals("qwerty", store.values["key_layout_es"])
    }

    @Test fun theOldGlobalLayoutBecomesThePrimaryLanguagesChoice() {
        // A layout picked for every language that differs from the primary's default moves to it, once.
        val store = MemoryPrefs("key_layout" to "qwerty_es", "suggestion_languages" to "en,es")
        val prefs = KeyboardPrefs(store)
        assertEquals(KeyLayout.QWERTY_ES, prefs.layoutFor(en))
        assertEquals(KeyLayout.QWERTY_ES, prefs.layoutFor(es))
        assertNull(store.values["key_layout"])
        assertEquals("qwerty_es", store.values["key_layout_en"])
        prefs.setLayoutFor(en, KeyLayout.QWERTY)
        assertEquals(KeyLayout.QWERTY, KeyboardPrefs(store).layoutFor(en))

        // A global layout that is the primary's default leaves every language on its own default.
        val plain = MemoryPrefs("key_layout" to "qwerty", "suggestion_languages" to "en,es")
        assertEquals(KeyLayout.QWERTY_ES, KeyboardPrefs(plain).layoutFor(es))
        assertEquals(mapOf<String, Any?>("suggestion_languages" to "en,es"), plain.values)

        // The pref before it, by language.
        val legacy = MemoryPrefs("active_language" to "fr", "suggestion_languages" to "en")
        assertEquals(KeyLayout.AZERTY, KeyboardPrefs(legacy).keyLayout)
        assertNull(legacy.values["active_language"])

        // A language's own choice wins over the old global one.
        val chosen = MemoryPrefs("key_layout" to "azerty", "key_layout_de" to "qwertz_umlaut", "suggestion_languages" to "de,en")
        assertEquals(KeyLayout.QWERTZ_UMLAUT, KeyboardPrefs(chosen).keyLayout)
        assertNull(chosen.values["key_layout"])

        val unknown = MemoryPrefs("active_language" to "xx")
        assertEquals(KeyLayout.QWERTY, KeyboardPrefs(unknown).layoutFor(en))
        assertTrue(unknown.values.isEmpty())
    }

    @Test fun twoLanguagesShowBothOnTheSpaceBar() {
        assertEquals("EN • ES", SuggestionLanguage.spaceLabel(listOf(en, es)))
        assertEquals("ES • EN", SuggestionLanguage.spaceLabel(listOf(es, en)))
        assertEquals("", SuggestionLanguage.spaceLabel(listOf(en)))
    }

    /**
     * Both themes outlined, dark a little more, so each lands within a pixel of Gboard's 125 px width
     * and 3% of its ink (r06 lang_rest: 126 px, 1.01x light and 1.02x dark).
     */
    @Test fun theSpaceLabelsWeightIsFittedPerTheme() {
        assertEquals(0.1f, KeyLabels.spaceLabelStroke(dark = false), 0f)
        assertEquals(0.15f, KeyLabels.spaceLabelStroke(dark = true), 0f)
        assertEquals(0.0125f, KeyLabels.SPACE_LABEL_SPACING, 0f)
    }

    @Test fun theCommaShowsAnEmojiHintWhereTheGlobeTookTheEmojiKey() {
        val two = Layouts.letters(FieldKind.TEXT, numberRow = false, languages = listOf(en, es), showLanguageKey = true)
        val comma = bottom(two)[1]
        assertEquals(",", comma.text)
        assertTrue(comma.emojiHint)
        assertEquals(1, bottom(two).count { it.emojiHint })
        assertFalse(bottom(english).any { it.emojiHint })
        assertFalse(bottom(Layouts.letters(FieldKind.PASSWORD, numberRow = false, showLanguageKey = true)).any { it.emojiHint })
        assertFalse(bottom(Layouts.letters(FieldKind.EMAIL, numberRow = false, showLanguageKey = true)).any { it.emojiHint })
        assertFalse(bottom(Layouts.symbols(FieldKind.TEXT, showLanguageKey = true)).any { it.emojiHint })
        // Searching emoji: no globe and no emoji shortcut, so no hint either.
        assertFalse(bottom(Layouts.emojiSearch(two)).any { it.emojiHint })
    }

    @Test fun enyeGlidesOnItsOwnKeyAndFoldsOntoNElsewhere() {
        fun keys(layout: KeyLayout) = layout.row1 + layout.row2 + layout.row3
        val words = RankedWordList(listOf("año", "casa"))
        val spanish = GlideIndex.build(keys(KeyLayout.QWERTY_ES), listOf(words))
        assertEquals("año", spanish.keysOf(spanish.idOf("año")))
        val qwerty = GlideIndex.build(keys(KeyLayout.QWERTY), listOf(words))
        assertEquals("ano", qwerty.keysOf(qwerty.idOf("año")))
    }
}
