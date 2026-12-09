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

/**
 * Where the letters of the word being composed were tapped, kept beside the keyboard's composing word: the
 * keyboard view announces a letter key's tap ([tapped]) right before it types the letter, the keyboard
 * appends the letter to its word through [append], which records the tap at the letter's place, and the
 * suggestion worker reads the taps of the word it is asked about ([of]).
 *
 * Positions are checked letter by letter, so the word may change any other way (a letter deleted, a word
 * resumed from the text, a suggestion picked) without being reported: a letter that is not the one tapped at
 * its place, or that was never tapped, has no tap. [tapped] and [append] run on the main thread; [of] on any
 * thread, reading the immutable copy each [append] publishes.
 */
object ComposingTaps {
    private const val CAPACITY = 48

    private val letters = CharArray(CAPACITY)
    private val dx = FloatArray(CAPACITY)
    private val dy = FloatArray(CAPACITY)
    private var length = 0
    private var pendingX = Float.NaN
    private var pendingY = Float.NaN

    private class Snapshot(val letters: String, val dx: FloatArray, val dy: FloatArray)

    @Volatile private var published: Snapshot? = null

    /**
     * The next letter typed comes from a tap ([x], [y]) away from its key's centre, in key widths; NaN clears it, as the view does once the letter is typed, so a letter typed otherwise has none.
     */
    fun tapped(x: Float, y: Float) {
        pendingX = x
        pendingY = y
    }

    /** Appends [text] to the composing [word], recording the tap [tapped] announced for it. */
    fun append(word: StringBuilder, text: CharSequence) {
        val at = word.length
        word.append(text)
        val x = pendingX
        val y = pendingY
        pendingX = Float.NaN
        pendingY = Float.NaN
        if (at >= CAPACITY) return
        for (i in length until at) letters[i] = '\u0000'
        val end = minOf(word.length, CAPACITY)
        for (i in at until end) {
            letters[i] = word[i]
            val single = text.length == 1
            dx[i] = if (single) x else Float.NaN
            dy[i] = if (single) y else Float.NaN
        }
        length = end
        published = Snapshot(String(letters, 0, length), dx.copyOf(length), dy.copyOf(length))
    }

    /** The taps of [typed] as far as they are known, or null when none of its letters has one. */
    fun of(typed: String): TapOffsets? {
        val s = published ?: return null
        val x = FloatArray(typed.length) { Float.NaN }
        val y = FloatArray(typed.length) { Float.NaN }
        var any = false
        for (i in 0 until minOf(typed.length, s.letters.length)) {
            if (typed[i] != s.letters[i] || s.dx[i].isNaN() || s.dy[i].isNaN()) continue
            x[i] = s.dx[i]
            y[i] = s.dy[i]
            any = true
        }
        return if (any) TapOffsets(x, y) else null
    }

    /** Forgets every tap (tests). */
    internal fun clear() {
        length = 0
        pendingX = Float.NaN
        pendingY = Float.NaN
        published = null
    }
}
