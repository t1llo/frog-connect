// Adapted from Hex (https://github.com/anomalyco/hex), Copyright (c) 2026 Christopher Langton, MIT License.
package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * What a field lets the keyboard do with words, as Gboard treats it (the cases measured on Gboard by Hex,
 * https://github.com/anomalyco/hex, MIT):
 *
 * - [words]: the strip offers completions, corrections and next words, and words are composed. Off in
 *   password, email, number, phone and date fields and in editors without a text class (TYPE_NULL, a
 *   terminal).
 * - [corrects]: Space and punctuation may autocorrect. Off where the field asks for no suggestions,
 *   completions or filtering (NO_SUGGESTIONS, AUTO_COMPLETE, FILTER: a search box): those flags say what the
 *   app offers, so the keyboard still offers its words there and only an automatic change would speak over
 *   the field. Off in URL fields.
 * - [exact]: a URL field (a browser's address bar, which is also a web search field) keeps exactly what was
 *   typed: no autocorrection, no double-space period, and "." or "/" typed right after a picked word takes
 *   the space the pick added ("github." rather than "github ."). Its words are offered as anywhere else.
 * - [learns]: what is typed there may be learned. Off for IME_FLAG_NO_PERSONALIZED_LEARNING (an incognito
 *   tab) and in URL fields, where addresses and searches are nobody's vocabulary.
 */
data class FieldTyping(val words: Boolean, val corrects: Boolean, val exact: Boolean, val learns: Boolean) {
    /** Two quick spaces after a word make ". ": only where words are typed, never in an address. */
    val periodOnDoubleSpace: Boolean get() = words && !exact

    companion object {
        /** A plain text field. */
        val TEXT = FieldTyping(words = true, corrects = true, exact = false, learns = true)

        fun of(inputType: Int, imeOptions: Int): FieldTyping {
            val cls = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val words = cls == InputType.TYPE_CLASS_TEXT && variation !in NOT_WORDS
            val exact = words && variation == InputType.TYPE_TEXT_VARIATION_URI
            val corrects = words && !exact && variation != InputType.TYPE_TEXT_VARIATION_FILTER &&
                inputType and (InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE) == 0
            val learns = words && !exact && imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
            return FieldTyping(words, corrects, exact, learns)
        }

        /** Text variations whose characters are not words: secrets and addresses typed character by character. */
        private val NOT_WORDS = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )
    }
}
