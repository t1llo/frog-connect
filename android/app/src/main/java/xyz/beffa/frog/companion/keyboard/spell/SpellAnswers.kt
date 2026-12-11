package xyz.beffa.frog.companion.keyboard.spell

import android.view.textservice.SuggestionsInfo

/**
 * What one SuggestionsInfo carries, pure for tests: the verdict as Android's [attributes], the
 * [suggestions], and the [cookie] and [sequence] of the TextInfo it answers, which the asking TextView
 * matches it by.
 */
data class SpellAnswer(val attributes: Int, val suggestions: List<String>, val cookie: Int, val sequence: Int) {
    companion object {
        fun of(verdict: FrogSpellChecker.Verdict, cookie: Int, sequence: Int): SpellAnswer {
            val attributes = if (verdict.misspelled) {
                SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
            } else {
                SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
            }
            return SpellAnswer(attributes, verdict.suggestions, cookie, sequence)
        }
    }
}

/**
 * What one SentenceSuggestionsInfo carries, pure for tests: an answer per word with its [offsets] and
 * [lengths] in the sentence, all with the sentence's cookie and sequence.
 */
class SentenceAnswer(val answers: List<SpellAnswer>, val offsets: IntArray, val lengths: IntArray) {
    companion object {
        /**
         * [checked], the words of a sentence [length] chars long. A sentence with no word to check (only
         * URLs, emoji, punctuation) gets one "spelled right" answer for all of it, so the app still hears back.
         */
        fun of(checked: List<FrogSpellChecker.Checked>, length: Int, cookie: Int, sequence: Int): SentenceAnswer {
            if (checked.isEmpty()) {
                return SentenceAnswer(listOf(SpellAnswer.of(FrogSpellChecker.Verdict.RIGHT, cookie, sequence)), intArrayOf(0), intArrayOf(length))
            }
            return SentenceAnswer(
                checked.map { SpellAnswer.of(it.verdict, cookie, sequence) },
                IntArray(checked.size) { checked[it].start },
                IntArray(checked.size) { checked[it].length },
            )
        }
    }
}
