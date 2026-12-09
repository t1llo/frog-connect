package xyz.beffa.frog.companion.keyboard

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextEditStateTest {
    @Test fun arrowsMoveTheCursorUntilSelectIsOn() {
        val s = TextEditState()
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_DPAD_LEFT, extend = false), s.apply(TextEditAction.LEFT, false))
        assertEquals(TextEditState.Step.None, s.apply(TextEditAction.SELECT, false))
        assertTrue(s.selecting)
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_DPAD_UP, extend = true), s.apply(TextEditAction.UP, false))
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_MOVE_END, extend = true), s.apply(TextEditAction.END, true))
        s.apply(TextEditAction.SELECT, true)
        assertFalse(s.selecting)
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_MOVE_HOME, extend = false), s.apply(TextEditAction.HOME, false))
    }

    @Test fun upAndDownGoToStartAndEndInSingleLineFields() {
        val s = TextEditState()
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_MOVE_HOME, extend = false), s.apply(TextEditAction.UP, false, multiLine = false))
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_MOVE_END, extend = false), s.apply(TextEditAction.DOWN, false, multiLine = false))
        s.apply(TextEditAction.SELECT, false)
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_MOVE_HOME, extend = true), s.apply(TextEditAction.UP, false, multiLine = false))
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_DPAD_DOWN, extend = true), s.apply(TextEditAction.DOWN, false, multiLine = true))
        assertEquals(TextEditState.Step.Key(KeyEvent.KEYCODE_DPAD_LEFT, extend = true), s.apply(TextEditAction.LEFT, false, multiLine = false))
    }

    @Test fun selectAllTurnsSelectOnPasteAndDeleteTurnItOff() {
        val s = TextEditState()
        assertEquals(TextEditState.Step.Menu(TextEditState.MenuAction.SELECT_ALL), s.apply(TextEditAction.SELECT_ALL, false))
        assertTrue(s.selecting)
        assertEquals(TextEditState.Step.Menu(TextEditState.MenuAction.COPY), s.apply(TextEditAction.COPY, true))
        assertTrue(s.selecting)
        assertEquals(TextEditState.Step.Delete, s.apply(TextEditAction.BACKSPACE, true))
        assertFalse(s.selecting)
        s.apply(TextEditAction.SELECT, false)
        assertEquals(TextEditState.Step.Menu(TextEditState.MenuAction.PASTE), s.apply(TextEditAction.PASTE, false))
        assertFalse(s.selecting)
    }

    @Test fun backspaceWithoutSelectionKeepsSelectMode() {
        val s = TextEditState()
        s.apply(TextEditAction.SELECT, false)
        s.apply(TextEditAction.BACKSPACE, false)
        assertTrue(s.selecting)
        s.reset()
        assertFalse(s.selecting)
    }

    private fun enabled(hasText: Boolean, hasSelection: Boolean, canPaste: Boolean): Set<TextEditAction> {
        val mask = TextEditState.enabledMask(hasText, hasSelection, canPaste)
        return TextEditAction.entries.filter { TextEditState.isEnabled(mask, it) }.toSet()
    }

    @Test fun anEmptyFieldLeavesOnlyPasteAndOnlyWithClipboardText() {
        assertEquals(setOf(TextEditAction.PASTE), enabled(hasText = false, hasSelection = false, canPaste = true))
        assertEquals(emptySet<TextEditAction>(), enabled(hasText = false, hasSelection = false, canPaste = false))
    }

    @Test fun textEnablesTheArrowsSelectHomeEndAndDeleteButNotCopy() {
        val withText = enabled(hasText = true, hasSelection = false, canPaste = false)
        assertEquals(TextEditAction.entries.toSet() - TextEditAction.COPY - TextEditAction.PASTE, withText)
        assertEquals(withText + TextEditAction.PASTE, enabled(hasText = true, hasSelection = false, canPaste = true))
    }

    @Test fun copyNeedsASelection() {
        assertEquals(TextEditAction.entries.toSet(), enabled(hasText = true, hasSelection = true, canPaste = true))
        assertTrue(TextEditAction.COPY in enabled(hasText = false, hasSelection = true, canPaste = false))
    }

    @Test fun emptyingTheFieldTurnsSelectOff() {
        val s = TextEditState()
        s.apply(TextEditAction.SELECT, false)
        s.fieldChanged(hasText = true)
        assertTrue(s.selecting)
        s.fieldChanged(hasText = false)
        assertFalse(s.selecting)
    }

    /** Gboard's grid at 360 dp (1080 px, 3 px per dp) over a 597 px key area, measured on device. */
    @Test fun gridMatchesGboardAt360dp() {
        val m = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)
        assertEquals(12f, TextEditLayout.liftPx(m), 0.01f)
        assertEquals(24f, TextEditLayout.radiusPx(m), 0.01f)
        val cells = TextEditLayout.cells(1080f, 597f, m)
        fun cell(a: TextEditAction) = cells[a.ordinal]
        // Edges are exclusive: Gboard's "18-260" (inclusive) is 18..261 here.
        assertEquals(PxRect(18f, 0f, 261f, 441f), cell(TextEditAction.LEFT))
        assertEquals(PxRect(285f, 0f, 528f, 131f), cell(TextEditAction.UP))
        assertEquals(PxRect(285f, 155f, 528f, 286f), cell(TextEditAction.SELECT))
        assertEquals(PxRect(285f, 310f, 528f, 441f), cell(TextEditAction.DOWN))
        assertEquals(PxRect(552f, 0f, 795f, 441f), cell(TextEditAction.RIGHT))
        assertEquals(PxRect(819f, 0f, 1062f, 131f), cell(TextEditAction.SELECT_ALL))
        assertEquals(PxRect(819f, 155f, 1062f, 286f), cell(TextEditAction.COPY))
        assertEquals(PxRect(819f, 310f, 1062f, 441f), cell(TextEditAction.PASTE))
        assertEquals(PxRect(18f, 465f, 394f, 597f), cell(TextEditAction.HOME))
        assertEquals(PxRect(418f, 465f, 795f, 597f), cell(TextEditAction.END))
        assertEquals(PxRect(819f, 465f, 1062f, 597f), cell(TextEditAction.BACKSPACE))
        // Lifted 12 px above the key area that starts at y 1671: rows at 1659, 1814, 1969 and 2124.
        assertTrue(TextEditLayout.isTonal(TextEditAction.BACKSPACE) && !TextEditLayout.isTonal(TextEditAction.SELECT))
    }

    @Test fun onlyNoneAndUnspecifiedTypeANewline() {
        assertTrue(EditorActions.entersNewline(EditorInfo.IME_ACTION_NONE))
        assertTrue(EditorActions.entersNewline(EditorInfo.IME_ACTION_UNSPECIFIED))
        for (a in listOf(
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_PREVIOUS,
        )) {
            assertFalse("action $a", EditorActions.entersNewline(a))
        }
    }

    @Test fun labelsAreFittedToGboardsInTheBundledFaceOnly() {
        // Gboard's four labels; the other cells are glyphs.
        assertEquals("Select all", TextEditLabels.label(TextEditAction.SELECT_ALL))
        assertEquals("Paste", TextEditLabels.label(TextEditAction.PASTE))
        assertEquals(null, TextEditLabels.label(TextEditAction.LEFT))
        // Frog Tile Sans at 51.5 px (3 px per dp), each label with its own spacing and centring,
        // measured on panel_textedit r08: every ink box within 1 px of Gboard's.
        assertEquals(51.5f, TextEditLabels.FITTED_SP * 3f, 1e-4f)
        val selectAll = TextEditLabels.fit(TextEditAction.SELECT_ALL, fitted = true)
        assertEquals(0f, selectAll.letterSpacing, 0f)
        assertEquals(1f, selectAll.dxRef, 0f)
        val copy = TextEditLabels.fit(TextEditAction.COPY, fitted = true)
        assertEquals(-0.0175f, copy.letterSpacing, 0f)
        assertEquals(-1f, copy.dxRef, 0f)
        assertEquals(-1f, TextEditLabels.fit(TextEditAction.SELECT, fitted = true).dxRef, 0f)
        assertEquals(-0.0175f, TextEditLabels.fit(TextEditAction.PASTE, fitted = true).letterSpacing, 0f)
        // Google Sans Text on the phone: Gboard's own 16 sp, no fits.
        assertEquals(16f, TextEditLabels.SYSTEM_SP, 0f)
        for (a in TextEditAction.entries) {
            val f = TextEditLabels.fit(a, fitted = false)
            assertEquals(0f, f.letterSpacing, 0f)
            assertEquals(0f, f.dxRef, 0f)
        }
    }

    @Test fun labelSizeFollowsTheFaceNotTypefaceIdentity() {
        // Google Sans Text on the phone wins; else Frog Tile Sans; should that fail to load, the keys'
        // bundled Frog Sans Regular keeps the 16.5 sp it needs, not Google Sans Text's 16 sp.
        assertEquals(TextEditLabels.Face.SYSTEM, TextEditLabels.face(systemFace = true, tileFaceLoaded = false))
        assertEquals(TextEditLabels.Face.SYSTEM, TextEditLabels.face(systemFace = true, tileFaceLoaded = true))
        assertEquals(TextEditLabels.Face.FITTED, TextEditLabels.face(systemFace = false, tileFaceLoaded = true))
        assertEquals(TextEditLabels.Face.BUNDLED, TextEditLabels.face(systemFace = false, tileFaceLoaded = false))
        assertEquals(16f, TextEditLabels.sp(TextEditLabels.Face.SYSTEM), 0f)
        assertEquals(51.5f, TextEditLabels.sp(TextEditLabels.Face.FITTED) * 3f, 1e-4f)
        assertEquals(16.5f, TextEditLabels.sp(TextEditLabels.Face.BUNDLED), 0f)
    }

    @Test fun greyedLabelsAreTheInkAtAnAlpha() {
        // 24 % of the ink over the cell, 25 % on a white key in the light theme (Gboard's #CFD3D5).
        assertEquals(0.25f, TextEditLabels.disabledAlpha(dark = false, tonal = false), 0f)
        assertEquals(0.24f, TextEditLabels.disabledAlpha(dark = false, tonal = true), 0f)
        // 24.7 % (alpha 63) on a dark key: 24 % inked 'Select' 3.1 % light against r08 dark.
        assertEquals(0.247f, TextEditLabels.disabledAlpha(dark = true, tonal = false), 0f)
        assertEquals(63, Math.round(TextEditLabels.disabledAlpha(dark = true, tonal = false) * 255f))
        assertEquals(0.24f, TextEditLabels.disabledAlpha(dark = true, tonal = true), 0f)
    }
}
