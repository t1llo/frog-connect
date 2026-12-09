package xyz.beffa.frog.companion.keyboard

import android.text.SpannableString

/**
 * The word being composed as setComposingText gets it: its plain text as a Spannable with no spans, so the
 * app draws no underline under it, as on Gboard 15. Given text that is not Spannable (a String, the
 * keyboard's StringBuilder) the editor's BaseInputConnection adds its default composing underline; a
 * Spannable keeps only the spans it carries, here none. A Spanned crosses to another process as a
 * SpannableString (TextUtils.writeToParcel), and in the keyboard's own process (the debug playground)
 * the editor gets this very object. It is a copy, too, so the next key's change to the StringBuilder never
 * reaches text an editor still holds.
 */
fun composingText(word: CharSequence): SpannableString = SpannableString(word.toString())

/**
 * Where each letter of a typed word was tapped: its offset from the centre of the key it typed, in key
 * widths (+ is right and down), NaN for a letter typed otherwise (a long-press
 * choice, a paste, a word resumed from the text). Immutable: read on the suggestion worker.
 * [ErrorModel.substitution] prices a slip onto a nearby key by it.
 */
class TapOffsets(private val dx: FloatArray, private val dy: FloatArray) {
    init {
        require(dx.size == dy.size)
    }

    val size: Int get() = dx.size

    fun dx(i: Int): Float = dx[i]

    fun dy(i: Int): Float = dy[i]

    /** Whether letter [i] was tapped (its offset is known). */
    fun known(i: Int): Boolean = i < dx.size && !dx[i].isNaN() && !dy[i].isNaN()
}
