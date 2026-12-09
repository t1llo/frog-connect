package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiSearchSessionTest {
    private val en = listOf(SuggestionLanguage.EN)

    private fun KeyboardLayout.hasKey(type: KeyType) = rows.any { row -> row.any { it.type == type } }

    private fun EmojiSearchSession.letters(field: FieldKind = FieldKind.TEXT, globe: Boolean = false) =
        letters(field, numberRow = false, keyLayout = KeyLayout.QWERTY, languages = en, showLanguageKey = globe)

    @Test fun startShowsTheSearchKeyAndEndRestoresTheFieldsEnter() {
        val s = EmojiSearchSession()
        assertFalse(s.active)
        assertEquals(EnterLook.SEARCH, s.start(EnterLook.SEND))
        assertTrue(s.active)
        assertEquals(EnterLook.SEND, s.end())
        assertFalse(s.active)
    }

    @Test fun endWithoutASearchRestoresNothing() {
        val s = EmojiSearchSession()
        assertNull(s.end())
        s.start(EnterLook.GO)
        s.end()
        // A second end (the scrim tapped, then the input view rebuilt) leaves the keys alone.
        assertNull(s.end())
    }

    @Test fun startingAgainKeepsTheFieldsEnterNotTheSearchKey() {
        val s = EmojiSearchSession()
        val shown = s.start(EnterLook.DONE)
        // The keys now show SEARCH; a second start reads that back, but must not save it.
        s.start(shown)
        assertEquals(EnterLook.DONE, s.end())
    }

    @Test fun lettersAreTheFieldsUntilASearchStarts() {
        val s = EmojiSearchSession()
        assertTrue(s.letters().hasKey(KeyType.EMOJI))
        assertTrue(s.letters(globe = true).hasKey(KeyType.LANGUAGE))
        s.start(EnterLook.NEWLINE)
        assertFalse(s.letters().hasKey(KeyType.EMOJI))
        assertFalse(s.letters(globe = true).hasKey(KeyType.LANGUAGE))
        s.end()
        assertTrue(s.letters().hasKey(KeyType.EMOJI))
    }

    @Test fun symbolsAndBackToLettersKeepTheSearchKeyboard() {
        // ?123 then ABC mid-search: neither page brings back the emoji key or the globe.
        val s = EmojiSearchSession()
        s.start(EnterLook.NEWLINE)
        val symbols = s.symbols(FieldKind.TEXT, showLanguageKey = true)
        assertFalse(symbols.hasKey(KeyType.LANGUAGE))
        assertFalse(symbols.hasKey(KeyType.EMOJI))
        val more = s.moreSymbols(FieldKind.TEXT, showLanguageKey = true)
        assertFalse(more.hasKey(KeyType.LANGUAGE))
        val back = s.letters(globe = true)
        assertFalse(back.hasKey(KeyType.EMOJI))
        assertFalse(back.hasKey(KeyType.LANGUAGE))
        assertEquals("letters", back.name)
    }

    @Test fun searchKeysAreAPlainTextFieldsWhateverTheHostField() {
        val s = EmojiSearchSession()
        s.start(EnterLook.GO)
        assertEquals(FieldKind.TEXT, s.keysField(FieldKind.EMAIL))
        // An email or URL host gets no @ or / key in the search's bottom row, a phone host no phone pad.
        for (host in listOf(FieldKind.EMAIL, FieldKind.URL, FieldKind.PHONE)) {
            val letters = s.letters(host)
            assertEquals("letters", letters.name)
            assertEquals(",", letters.rows.last()[1].text)
            assertEquals(
                listOf(KeyType.TO_SYMBOLS, KeyType.CHAR, KeyType.SPACE, KeyType.CHAR, KeyType.ENTER),
                letters.rows.last().map { it.type },
            )
        }
        s.end()
        assertEquals(FieldKind.EMAIL, s.keysField(FieldKind.EMAIL))
        assertEquals("@", s.letters(FieldKind.EMAIL).rows.last()[1].text)
    }

    // SearchWindowCover: the window under the status bar while a docked search shows ---------------

    private val statusBars = 1 shl 0
    private val navigationBars = 1 shl 1
    private val always = 3
    private val default = 0

    @Test fun onlyADockedSearchCoversTheStatusBar() {
        assertTrue(SearchWindowCover.wanted(searching = true, floating = false, fullscreen = false))
        assertFalse(SearchWindowCover.wanted(searching = false, floating = false, fullscreen = false))
        // Floating keeps its window exactly as it is.
        assertFalse(SearchWindowCover.wanted(searching = true, floating = true, fullscreen = false))
        assertFalse(SearchWindowCover.wanted(searching = true, floating = false, fullscreen = true))
    }

    @Test fun coverDropsTheStatusBarsAndEndPutsTheWindowBack() {
        val c = SearchWindowCover(statusBars, always)
        assertFalse(c.end())
        c.begin(statusBars or navigationBars, default, 0x11223344)
        assertTrue(c.covering)
        // Still fits the navigation bar (sides), no longer the status bar: the window reaches y 0.
        assertEquals(navigationBars, c.fitTypes())
        assertTrue(c.end())
        assertFalse(c.covering)
        assertEquals(statusBars or navigationBars, c.savedFitTypes)
        assertEquals(default, c.savedCutoutMode)
        assertEquals(0x11223344, c.savedStatusBarColor)
        assertFalse(c.end())
    }

    @Test fun aRepeatedCoverKeepsTheWindowsOwnSettings() {
        val c = SearchWindowCover(statusBars, always)
        c.begin(statusBars or navigationBars, default, 1)
        // The window as the cover left it must not become what is put back.
        c.begin(navigationBars, always, 0)
        assertEquals(statusBars or navigationBars, c.savedFitTypes)
        assertEquals(default, c.savedCutoutMode)
        assertEquals(1, c.savedStatusBarColor)
    }

    @Test fun windowReachesIntoATopCutoutButNeverOneBesideTheKeys() {
        val c = SearchWindowCover(statusBars, always)
        c.begin(statusBars or navigationBars, default, 0)
        // A punch hole at the top (safe insets only on top) or none at all.
        assertEquals(always, c.cutoutMode(0, 0, 0))
        // Landscape with the hole on a side, or a cutout at the bottom: the window's own mode.
        assertEquals(default, c.cutoutMode(132, 0, 0))
        assertEquals(default, c.cutoutMode(0, 132, 0))
        assertEquals(default, c.cutoutMode(0, 0, 60))
    }
}
