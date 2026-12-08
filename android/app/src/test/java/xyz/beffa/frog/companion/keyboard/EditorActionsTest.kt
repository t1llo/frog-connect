package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Enter key does in a field: a labelled action, the field's own, a line break as text, or the key event. */
class EditorActionsTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val multiLine = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val noEnterAction = EditorInfo.IME_FLAG_NO_ENTER_ACTION

    /** Runs [EditorActions.enter] with an editor that accepts every action, and returns it with the actions run. */
    private fun enter(
        inputType: Int,
        imeOptions: Int,
        actionLabel: CharSequence? = null,
        actionId: Int = 0,
        accepts: Boolean = true,
    ): Pair<EnterPress, List<Int>> {
        val ran = ArrayList<Int>()
        val press = EditorActions.enter(inputType, imeOptions, actionLabel, actionId) {
            ran += it
            accepts
        }
        return press to ran
    }

    @Test fun aMultiLineFieldGetsItsLineBreakAsText() {
        // Android marks multi-line fields IME_FLAG_NO_ENTER_ACTION; an Enter key event there can mean Send.
        assertEquals(EnterPress.LINE_BREAK to emptyList<Int>(), enter(multiLine, noEnterAction or EditorInfo.IME_ACTION_SEND))
        assertEquals(EnterPress.LINE_BREAK to emptyList<Int>(), enter(multiLine, EditorInfo.IME_ACTION_UNSPECIFIED))
        assertEquals(EnterPress.LINE_BREAK to emptyList<Int>(), enter(multiLine, EditorInfo.IME_ACTION_NONE))
        // Multi-line only in the keyboard's full-screen editor counts too.
        assertEquals(EnterPress.LINE_BREAK, enter(text or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE, 0).first)
    }

    @Test fun theFieldsOwnActionRunsAlsoInAMultiLineField() {
        for (action in listOf(
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_PREVIOUS,
        )) {
            assertEquals("action $action", EnterPress.ACTION to listOf(action), enter(text, action))
            assertEquals("multi-line, action $action", EnterPress.ACTION to listOf(action), enter(multiLine, action))
        }
    }

    @Test fun aLabelledActionRunsFirstUnlessTheFieldAsksForNoEnterAction() {
        assertEquals(EnterPress.ACTION to listOf(42), enter(text, EditorInfo.IME_ACTION_DONE, actionLabel = "Post", actionId = 42))
        assertEquals(EnterPress.ACTION to listOf(42), enter(multiLine, EditorInfo.IME_ACTION_NONE, actionLabel = "Post", actionId = 42))
        // NO_ENTER_ACTION: neither the labelled nor the field's action; a multi-line field gets "\n".
        assertEquals(EnterPress.LINE_BREAK to emptyList<Int>(), enter(multiLine, noEnterAction or EditorInfo.IME_ACTION_DONE, "Post", 42))
        // Without a label the id alone runs nothing.
        assertEquals(EnterPress.KEY to emptyList<Int>(), enter(text, EditorInfo.IME_ACTION_UNSPECIFIED, actionId = 42))
    }

    @Test fun anActionTheEditorRefusesFallsThrough() {
        assertEquals(EnterPress.LINE_BREAK to listOf(42, EditorInfo.IME_ACTION_SEND), enter(multiLine, EditorInfo.IME_ACTION_SEND, "Post", 42, accepts = false))
        assertEquals(EnterPress.KEY to listOf(EditorInfo.IME_ACTION_GO), enter(text, EditorInfo.IME_ACTION_GO, accepts = false))
    }

    @Test fun oneLineFieldsWithoutAnActionAndTerminalsGetTheKeyEvent() {
        assertEquals(EnterPress.KEY to emptyList<Int>(), enter(text, EditorInfo.IME_ACTION_UNSPECIFIED))
        assertEquals(EnterPress.KEY to emptyList<Int>(), enter(text, noEnterAction))
        // TYPE_NULL (a terminal), with or without the multi-line flag bits, and the other classes.
        assertEquals(EnterPress.KEY, enter(InputType.TYPE_NULL, 0).first)
        assertEquals(EnterPress.KEY, enter(InputType.TYPE_TEXT_FLAG_MULTI_LINE, 0).first)
        assertEquals(EnterPress.KEY, enter(InputType.TYPE_CLASS_NUMBER, 0).first)
        assertEquals(EnterPress.KEY, enter(InputType.TYPE_CLASS_PHONE, 0).first)
    }

    @Test fun multiLineIsATextFieldWithALineFlag() {
        assertTrue(EditorActions.isMultiLine(multiLine))
        assertTrue(!EditorActions.isMultiLine(text))
        assertTrue(!EditorActions.isMultiLine(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertEquals(EditorInfo.IME_ACTION_NONE, EditorActions.fieldAction(noEnterAction or EditorInfo.IME_ACTION_SEND))
        assertEquals(EditorInfo.IME_ACTION_SEND, EditorActions.fieldAction(EditorInfo.IME_ACTION_SEND))
    }
}
