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
    /** Which way [atLift] got its text, for the strip trace's `glideRead` line (StripTrace.glideRead). */
    enum class Path(val trace: String) {
        /** The keyboard's mirror: no call into the app. */
        MIRROR("mirror"),
        /** A blocking getTextBeforeCursor into the app. */
        EDITOR("editor"),
        /** Neither: no editor to read. */
        NONE("none"),
    }

    /** The way the last [atLift] took ([Path]); main thread. It changes nothing [atLift] returns. */
    var liftPath = Path.NONE
        private set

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

    /**
     * r23: the text before the cursor at a glide's lift, as `getTextBeforeCursor([chars])` would return it
     * (FrogKeyboardService.onGlideEnd: the leading space, the glided word's context): the mirror's text
     * followed by [composing], the word being composed (empty for none), its last [chars] at most, while
     * the mirror follows a collapsed cursor, knows that text ([atStart]'s rule) and counts a composing word
     * as long as [composing] (its text ends before that word: one it counts that the service no longer
     * composes, or the reverse, would leave a word out of it or in it twice); only otherwise the
     * editor, read once and handed to the mirror so the next glide finds it warm. That read is a blocking
     * call into the app, which may still be drawing the last glided word, in front of the lift's commit
     * and of every frame after it. Null with neither.
     */
    fun atLift(mirror: BeforeCursorMirror, ic: InputConnection?, composing: CharSequence, chars: Int): CharSequence? {
        val follows = mirror.expectedStart == mirror.expectedEnd && mirror.composingLength == composing.length
        val known = if (follows) atStart(mirror) else null
        if (known != null) {
            liftPath = Path.MIRROR
            val text = if (composing.isEmpty()) known else StringBuilder(known.length + composing.length).append(known).append(composing)
            return if (text.length > chars) text.subSequence(text.length - chars, text.length) else text
        }
        liftPath = if (ic == null) Path.NONE else Path.EDITOR
        val read = ic?.getTextBeforeCursor(chars, 0) ?: return null
        if (composing.isEmpty()) {
            if (mirror.tracking && mirror.expectedStart == mirror.expectedEnd) mirror.remember(read, chars, mirror.expectedStart)
        } else {
            mirror.readBeforeComposing(read, composing, chars)
        }
        return read
    }
}
