package xyz.beffa.frog.companion.keyboard.glide

/**
 * The live word of one glide, update by update. While the path is between keys, the word it is on its
 * way to may show ([GlideRules.beginningGuess]): "he" on the way from h to e, "would" from w to o,
 * "work" from o back past r, as Gboard shows them. Otherwise, and whenever the path ends on a key a
 * common word fits, the whole-word live word: [GlideRules.liveGuess] for each update's candidates,
 * except that a word which stays the decoder's best from one update to the next, fitting as well, is
 * shown whatever its frequency ([GlideRules.steadyShows]). So a rare word ("glide", "penguin", a word
 * the person typed, one of a second language) is the live word once the path keeps meaning it, as it
 * does on the way into its last key, and the strip ends on the word the lift types, as Gboard's does;
 * a rare word half the path happens to fit for a moment ("wiki" through w-o-r-l-d) does not show.
 * Until a glide has a live word, any common word near its start will do
 * ([GlideRules.LIVE_FIRST_MIN_FIT]), so one is up at once, as on Gboard.
 *
 * One per keyboard, main thread: [reset] when a glide starts, [next] for each live decode, in order.
 */
class GlideLiveGuess {
    private var lastBest: String? = null
    private var lastFit = 0f
    private var shown = false
    /** Whether the last update's best word was the one before's too, fitting as well ([GlideRules.steadyShows]). */
    private var steady = false

    /** A new glide: nothing is known about its path yet. */
    fun reset() {
        lastBest = null
        shown = false
        steady = false
    }

    /** The word to show for live decode [d] ([decode]), or null to keep what is shown. */
    fun next(d: Decode): String? {
        val whole = wholeWord(d.words)
        // A word the path keeps meaning update after update is what the lift would type: it stands.
        // A rare word the path keeps meaning update after update, fitting it as a finished glide does,
        // is what the lift would type ("buffers", "mealtime" glided to their end): it stands. Not a name
        // or a short word, which the first keys of a longer word often fit ("Etty", "et" on the way to
        // "eindeutige"); a common word needs no help.
        val stands = steady && d.words.first().let {
            !it.common && it.fit >= -GlideRules.LIVE_GOOD_FIT && it.word.length >= STANDS_LENGTH && it.word[0].isLowerCase()
        }
        val guess = if (stands) whole else GlideRules.beginningGuess(d.between, d.onKeys, d.words, whole) ?: whole
        if (guess != null) shown = true
        return guess
    }

    /** [next] for a whole-word decode alone (best first), without word beginnings. */
    fun next(candidates: List<GestureDecoder.Candidate>): String? = next(Decode(candidates, emptyList(), emptyList()))

    /**
     * One live decode: the whole [words] the path so far fits, best first (the first is what lifting now
     * would type), and the word beginnings it is on its way to ([GestureDecoder.decodeOpen]): [between]
     * keys, and [onKeys] when the path may be read as heading on from the key it is on.
     */
    class Decode(
        val words: List<GestureDecoder.Candidate>,
        val between: List<GestureDecoder.Candidate>,
        val onKeys: List<GestureDecoder.Candidate>,
    )

    companion object {
        /** Candidates the whole-word live decode keeps, enough for [GlideRules.liveGuess] to pass over rare words. */
        const val WORDS = 12

        /** Letters a rare steady word needs to keep the strip over a word beginning ([next]). */
        const val STANDS_LENGTH = 4

        /** Word beginnings kept per live decode. */
        const val BEGINNINGS = 4

        /**
         * The live decode of the path [xs], [ys] ([count] points on [keyboard]): [words] decodes whole
         * words, [beginnings] (null for none) word beginnings ([GlideIndex.beginnings]). Off the main
         * thread; each decoder on one thread only.
         */
        fun decode(
            words: GestureDecoder,
            beginnings: GestureDecoder?,
            keyboard: GlideKeyboard,
            xs: FloatArray,
            ys: FloatArray,
            count: Int,
            context: GestureDecoder.Context?,
        ): Decode {
            val w = words.decode(keyboard, xs, ys, count, context, max = WORDS, margin = GlideRules.LIVE_DECODE_MARGIN)
            if (beginnings == null) return Decode(w, emptyList(), emptyList())
            val between = beginnings.decodeOpen(keyboard, xs, ys, count, context, atKeys = false, max = BEGINNINGS)
            val onKeys = if (GlideRules.openAtKeys(w)) beginnings.decodeOpen(keyboard, xs, ys, count, context, atKeys = true, max = BEGINNINGS) else emptyList()
            return Decode(w, between, onKeys)
        }
    }

    /** The live word the whole-word decode gives, with what earlier updates told. */
    private fun wholeWord(candidates: List<GestureDecoder.Candidate>): String? {
        val best = candidates.firstOrNull()
        if (best == null) {
            lastBest = null
            steady = false
            return null
        }
        steady = best.word == lastBest && best.fit >= lastFit - GlideRules.LIVE_STEADY_DROP && GlideRules.steadyShows(candidates)
        lastBest = best.word
        lastFit = best.fit
        return if (steady) {
            GlideRules.plainTwin(best.word, candidates) ?: best.word
        } else {
            GlideRules.liveGuess(candidates, if (shown) GlideRules.LIVE_MIN_FIT else GlideRules.LIVE_FIRST_MIN_FIT)
        }
    }
}
