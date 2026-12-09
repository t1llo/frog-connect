package xyz.beffa.frog.companion.keyboard

import android.text.SpannableString

/**
 * The word being composed as setComposingText gets it: its plain text as a Spannable with no spans, so the
 * app draws no underline under it, as on Gboard 15. Given text that is not Spannable (a String, the
 * keyboard's StringBuilder) the editor's BaseInputConnection adds its default composing underline; a
 * Spannable keeps only the spans it carries, here none. A Spanned crosses to another process as a
 * SpannableString (TextUtils.writeToParcel); every editor, the debug playground included (its own
 * :playground process), gets such a copy. It is a copy here too, so the next key's change to the
 * StringBuilder never reaches text an editor still holds, whichever process it is in.
 */
fun composingText(word: CharSequence): SpannableString = SpannableString(word.toString())

/**
 * Where each letter of a typed word was tapped: its offset from the centre of the key it typed, across in key
 * widths and down in rows of [ErrorModel.ROW_ASPECT] key widths ([ComposingTaps.across], [ComposingTaps.down];
 * + is right and down), NaN for a letter typed otherwise (a long-press choice, a paste, a word resumed from the
 * text). Immutable, and equal by content: it is part of a [SuggestionEngine.Query] and read on the suggestion
 * worker. [ErrorModel.substitution] prices a slip onto a nearby key by it.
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

    override fun equals(other: Any?): Boolean =
        this === other || (other is TapOffsets && dx.contentEquals(other.dx) && dy.contentEquals(other.dy))

    override fun hashCode(): Int = 31 * dx.contentHashCode() + dy.contentHashCode()
}

/**
 * Where the letters of the word being composed were tapped, kept beside the keyboard's composing word: the
 * keyboard view announces a letter key's tap ([tapped]) right before it types the letter, the keyboard
 * appends the letter to its word through [append], which records the tap at the letter's place, and the
 * keyboard reads the taps of the word it asks about ([of]) into its question
 * ([SuggestionEngine.Query.taps]), so the worker prices exactly the taps of the word as it was when asked.
 *
 * Positions are checked letter by letter, so the word may lose letters (Delete) or change them without
 * being reported: a letter that is not the one tapped at its place, or that was never tapped, has no tap. A
 * word taken up again from the text, and a new field, start without taps ([forget]). Main thread only.
 */
object ComposingTaps {
    private const val CAPACITY = 48

    private val letters = CharArray(CAPACITY)
    private val dx = FloatArray(CAPACITY)
    private val dy = FloatArray(CAPACITY)
    private var length = 0
    private var pendingX = Float.NaN
    private var pendingY = Float.NaN
    /** [of]'s last answer and the word it answered: the keyboard asks several times per key. */
    private var answeredFor: String? = null
    private var answer: TapOffsets? = null

    /**
     * The next letter typed comes from a tap ([x], [y]) away from its key's centre ([TapOffsets]); NaN clears
     * it, as the view does once the letter is typed, so a letter typed otherwise has none.
     */
    fun tapped(x: Float, y: Float) {
        pendingX = x
        pendingY = y
    }

    /** A tap [x] px across from a key face's centre [centreX], keys [keyWidth] px apart: in key widths. */
    fun across(x: Float, centreX: Float, keyWidth: Float): Float = if (keyWidth > 0f) (x - centreX) / keyWidth else Float.NaN

    /**
     * A tap [y] px down from a key face's centre [centreY], rows [rowPitch] px apart: in rows, scaled to the
     * [ErrorModel.ROW_ASPECT] key widths the error model puts between rows, so a tap half a row up leans as
     * far toward the row above on a tall portrait key as on a short landscape one.
     */
    fun down(y: Float, centreY: Float, rowPitch: Float): Float =
        if (rowPitch > 0f) (y - centreY) / rowPitch * ErrorModel.ROW_ASPECT else Float.NaN

    /** Appends [text] to the composing [word], recording the tap [tapped] announced for it. */
    fun append(word: StringBuilder, text: CharSequence) {
        val at = word.length
        word.append(text)
        val x = pendingX
        val y = pendingY
        pendingX = Float.NaN
        pendingY = Float.NaN
        answeredFor = null
        answer = null
        if (at >= CAPACITY) return
        for (i in length until at) letters[i] = '\u0000'
        val end = minOf(word.length, CAPACITY)
        val single = text.length == 1
        for (i in at until end) {
            letters[i] = word[i]
            dx[i] = if (single) x else Float.NaN
            dy[i] = if (single) y else Float.NaN
        }
        length = end
    }

    /**
     * The word being typed was taken up from the text, or the field changed: none of the letters the keyboard
     * holds was tapped here, whatever word was typed before.
     */
    fun forget() {
        length = 0
        pendingX = Float.NaN
        pendingY = Float.NaN
        answeredFor = null
        answer = null
    }

    /** The taps of [typed] as far as they are known, or null when none of its letters has one. */
    fun of(typed: String): TapOffsets? {
        if (typed.isEmpty() || length == 0) return null
        if (typed == answeredFor) return answer
        val x = FloatArray(typed.length) { Float.NaN }
        val y = FloatArray(typed.length) { Float.NaN }
        var any = false
        for (i in 0 until minOf(typed.length, length)) {
            if (typed[i] != letters[i] || dx[i].isNaN() || dy[i].isNaN()) continue
            x[i] = dx[i]
            y[i] = dy[i]
            any = true
        }
        val taps = if (any) TapOffsets(x, y) else null
        answeredFor = typed
        answer = taps
        return taps
    }
}
