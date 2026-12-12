package xyz.beffa.frog.companion.keyboard.glide

import android.view.inputmethod.InputConnection
import xyz.beffa.frog.companion.keyboard.BeforeCursorMirror

/**
 * The text before the cursor a glide's next-word context is read from (FrogKeyboardService's
 * requestGlideContext). At the touch-down that starts the glide only the keyboard's own mirror of it
 * ([atStart]), while the mirror follows the cursor and knows that text: the glide asks the editor nothing
 * then (a getTextBeforeCursor is a blocking call into the app, which may still be redrawing the last
 * glided word). Otherwise the editor is read once the glide shows ([late]) and the live decode starts
 * without context.
 */
object GlideContextRead {
    /** The mirror's text before the cursor while it tracks the cursor and knows it, else null. */
    fun atStart(mirror: BeforeCursorMirror): CharSequence? = if (mirror.tracking) mirror.known() else null

    /**
     * The editor's text before the cursor ([chars] at most), read once [atStart] had none, and handed to
     * [mirror] while it tracks a collapsed cursor, so the next glide finds it warm; null with no editor.
     */
    fun late(mirror: BeforeCursorMirror, ic: InputConnection?, chars: Int): CharSequence? {
        val read = ic?.getTextBeforeCursor(chars, 0) ?: return null
        if (mirror.tracking && mirror.expectedStart == mirror.expectedEnd) mirror.remember(read, chars, mirror.expectedStart)
        return read
    }
}
