package xyz.beffa.frog.companion.keyboard.glide

import android.view.inputmethod.InputConnection
import xyz.beffa.frog.companion.keyboard.BeforeCursorMirror

/**
 * The text before the cursor a glide's next-word context is read from (FrogKeyboardService's
 * requestGlideContext, at the touch-down that starts the glide): the keyboard's own mirror of it while
 * the mirror follows the cursor and knows that text, so the glide asks the editor nothing (a
 * getTextBeforeCursor is a blocking call to the app); else [InputConnection.getTextBeforeCursor].
 */
object GlideContextRead {
    fun before(mirror: BeforeCursorMirror, ic: InputConnection?, chars: Int): CharSequence? {
        if (mirror.tracking) mirror.known()?.let { return it }
        return ic?.getTextBeforeCursor(chars, 0)
    }
}
