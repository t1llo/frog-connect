package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.hypot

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
 * ([GlideRules.LIVE_FIRST_MIN_FIT]), so one is up at once, as on Gboard. Once one is up, the strip
 * changes only to a clearly likelier word, prefers one that extends the word shown, and never brings
 * back a word it replaced, so the sequence grows as Gboard's does ([settle]); the word lifting now
 * would type always shows once the path fits it as a finished glide does.
 *
 * One per keyboard, main thread: [reset] when a glide starts, [next] for each live decode, in order.
 */
class GlideLiveGuess {
    private var lastBest: String? = null
    private var lastFit = 0f
    private var shown = false
    /** Whether the last update's best word was the one before's too, fitting as well ([GlideRules.steadyShows]). */
    private var steady = false

    /** The word on the strip, null before this glide's first. */
    private var current: String? = null
    /** Words this glide showed and then replaced: they do not come back ([settle]). */
    private val replaced = ArrayList<String>()

    /** A new glide: nothing is known about its path yet. */
    fun reset() {
        lastBest = null
        shown = false
        steady = false
        current = null
        replaced.clear()
    }

    /** The word to show for live decode [d] ([decode]), or null to keep what is shown. */
    fun next(d: Decode): String? {
        val whole = wholeWord(d.words)
        // A rare word the path fits as a finished glide fits its word, clearly best (GlideRules.liveGuess
        // shows it), is what the lift would type ("multiply", "tandoori" glided to their end): it stands,
        // not a common word it begins or a beginning near it ("multiple", "transporting"). So does a rare
        // word the path keeps meaning update after update, fitting it as well ("buffers", "mealtime"),
        // but not a name or a short word, which the first keys of a longer word often fit ("Etty", "et"
        // on the way to "eindeutige"); a common word needs no help.
        val best = d.words.firstOrNull()
        val stands = best != null && !best.common && whole == best.word && (
            GlideRules.liveGuess(d.words) == best.word ||
                steady && best.fit >= -GlideRules.LIVE_RARE_FIT && best.word.length >= STANDS_LENGTH && best.word[0].isLowerCase()
        )
        val beginning = if (stands) null else GlideRules.beginningGuess(d.between, d.onKeys, d.words, whole)
        val fresh = if (stands) whole else earlyWord(d, whole, beginning) ?: beginning ?: whole
        val guess = settle(fresh, d, whole, stands) ?: return null
        shown = true
        val was = current
        if (was != null && was != guess && was !in replaced) replaced.add(was)
        current = guess
        return guess
    }

    /**
     * Early in the glide ([Decode.short] is only filled then), the common short word the path has spelt
     * from its start ([GestureDecoder.prefixWords]) rather than the long word it may be on its way to or
     * a short one the whole path fits poorly: Gboard's "we" on the way from w to o, before "would".
     * Not when the path fits a common word as a finished glide does (what the lift would type: "he" with
     * the finger on e), nor when [beginning] is far likelier ([GlideRules.EARLY_BEGIN_LEAD]).
     */
    private fun earlyWord(d: Decode, whole: String?, beginning: String?): String? {
        val short = d.short.firstOrNull() ?: return null
        val best = d.words.firstOrNull()
        if (best != null && best.common && best.word == whole && best.fit >= -GlideRules.LIVE_GOOD_FIT) return null
        if (beginning != null) {
            val lead = maxOf(GlideRules.scoreOf(beginning, d.between), GlideRules.scoreOf(beginning, d.onKeys)) - short.score
            if (lead > GlideRules.EARLY_BEGIN_LEAD) return null
        }
        return short.word
    }

    /**
     * What the strip shows when this update's own word is [fresh] (from [whole], the whole-word live
     * word, or a beginning), so that the live word grows like Gboard's ("he hey hell hello", "we would
     * work world") instead of flickering between words the path is about as likely to mean:
     * - the word lifting now would type, fitting as a finished glide does (or [stands]), always shows:
     *   the last update before the lift shows what the lift types;
     * - else a word that extends the one shown, about as likely as [fresh], is preferred ("hell" goes
     *   on to "hello", not to "help");
     * - else the word shown stays unless [fresh] is clearly likelier now ([GlideRules.LIVE_SWITCH]);
     * - and a word this glide showed and replaced does not come back ("with work with").
     */
    private fun settle(fresh: String?, d: Decode, whole: String?, stands: Boolean): String? {
        val cur = current ?: return fresh
        if (fresh == null || fresh == cur) return fresh
        val best = d.words.firstOrNull()
        val lift = best != null && fresh == whole && (fresh == best.word || fresh == GlideRules.plainTwin(best.word, d.words))
        if (lift && (stands || steady || best != null && best.fit >= -GlideRules.LIVE_GOOD_FIT)) return fresh
        val freshScore = evidence(fresh, d)
        val ext = extension(cur, d, freshScore - GlideRules.LIVE_EXTEND)
        if (ext != null) return ext
        if (fresh in replaced) return cur
        return if (evidence(cur, d) > freshScore - if (lift) 0f else GlideRules.LIVE_SWITCH) cur else fresh
    }

    /** The likeliest word of [d] longer than [shown] that begins with it, scoring at least [atLeast] ([evidence]). */
    private fun extension(shown: String, d: Decode, atLeast: Float): String? {
        var pick: String? = null
        var pickScore = atLeast
        fun consider(c: GestureDecoder.Candidate, score: Float) {
            if (score < pickScore || c.word.length <= shown.length || !c.word.startsWith(shown, ignoreCase = true) || c.word in replaced) return
            pick = c.word
            pickScore = score
        }
        for (c in d.words) if (c.common) consider(c, c.score)
        for (c in d.between) consider(c, c.score - GlideRules.LIVE_BEGIN_PENALTY)
        for (c in d.onKeys) consider(c, c.score - GlideRules.LIVE_BEGIN_PENALTY)
        return pick
    }

    /**
     * How likely this update makes [word]: its whole-word score, or its score as a beginning less
     * [GlideRules.LIVE_BEGIN_PENALTY] (the path has yet to make it), whichever is higher.
     */
    private fun evidence(word: String, d: Decode): Float = maxOf(
        GlideRules.scoreOf(word, d.words),
        GlideRules.scoreOf(word, d.between) - GlideRules.LIVE_BEGIN_PENALTY,
        GlideRules.scoreOf(word, d.onKeys) - GlideRules.LIVE_BEGIN_PENALTY,
        GlideRules.scoreOf(word, d.short) - GlideRules.LIVE_BEGIN_PENALTY,
    )

    /** [next] for a whole-word decode alone (best first), without word beginnings. */
    fun next(candidates: List<GestureDecoder.Candidate>): String? = next(Decode(candidates, emptyList(), emptyList()))

    /**
     * One live decode: the whole [words] the path so far fits, best first (the first is what lifting now
     * would type), the word beginnings it is on its way to ([GestureDecoder.decodeOpen]): [between]
     * keys, and [onKeys] when the path may be read as heading on from the key it is on; and while the
     * path is short ([EARLY_KEYS]), the [short] common words it has spelt from its start
     * ([GestureDecoder.prefixWords]).
     */
    class Decode(
        val words: List<GestureDecoder.Candidate>,
        val between: List<GestureDecoder.Candidate>,
        val onKeys: List<GestureDecoder.Candidate>,
        val short: List<GestureDecoder.Candidate> = emptyList(),
    )

    companion object {
        /** Candidates the whole-word live decode keeps, enough for [GlideRules.liveGuess] to pass over rare words. */
        const val WORDS = 12

        /** Letters a rare steady word needs to keep the strip over a word beginning ([next]). */
        const val STANDS_LENGTH = 4

        /** Word beginnings kept per live decode. */
        const val BEGINNINGS = 4

        /**
         * How long a path (key widths) is early, when the short word it has spelt may show ([Decode.short]):
         * w-o-r-l-d from w to past u, h-e-l-l-o from h to e and back towards r.
         */
        const val EARLY_KEYS = 5f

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
            var length = 0f
            for (i in 1 until count) length += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            val short = if (length <= keyboard.keyWidth * EARLY_KEYS) words.prefixWords(keyboard, xs, ys, count, context, max = BEGINNINGS, minPrior = GlideRules.EARLY_MIN_PRIOR) else emptyList()
            return Decode(w, between, onKeys, short)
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
