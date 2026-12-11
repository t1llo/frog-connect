package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.abs
import kotlin.math.hypot

/**
 * The live word of one glide, update by update: the finished word the path drawn so far decodes to, as
 * Gboard's is ("he hey hell hello" while hello is drawn, "we work world" for world), not a word the
 * path is only on its way to ("help" from l towards o). Each update's word is the common whole word
 * [GlideRules.liveGuess] picks from the whole-word decode, or a rare word the path fits clearly best or
 * keeps meaning from one update to the next ([GlideRules.steadyShows]: "glide", "penguin", a word the
 * person typed, one of a second language), unless the path is clearly still on its way to another word
 * ([GlideRules.headsOn]: "hr" from h towards e, "wept" through w-o-r) or, once a word is up, spells
 * another one better ([GlideRules.spellsOther]: not "who" for w-o). Word beginnings
 * ([GlideRules.beginningGuess]) and the short word the path has spelt show only before the first word,
 * when no such whole word fits, so a word is up with the trail ("he" from h towards e); after it, only
 * the word whose last stretch the path is on ([Decode.finishing]: "world" from l towards d), once the
 * word shown no longer fits, or, once the word shown has had its time ([hadItsTime]: no decode fits it any
 * more, or it has been up [GlideRules.LIVE_HOLD_MS] while the path grew a key), the word whose first
 * keys the path has spelt ([GlideRules.reachedGuess]: "would" on o, "work" back on r), so the live word
 * follows the path through a sweep as Gboard's does ("we would work world"; r18c held "we" from w to
 * past o and back). A whole word that has had its time gives way too once the path has left its end
 * ([worn]: "work" with the finger on l, not while it is on k). When nothing follows a word that has had
 * its time, it stays: no beginning the path only heads for takes its place (that put "help" in hello
 * and doubled the words that come back). Until a glide has a live word, any common word near its start
 * will do ([GlideRules.LIVE_FIRST_MIN_FIT]). Once one is up, the strip changes at most every
 * [GlideRules.LIVE_MIN_SHOW_MS] and only to a clearly likelier word unless the word shown has had its
 * time, prefers one that extends the word shown and does not bring back a word it replaced ([settle])
 * except as the word lifting now would type, which shows at once, so the strip ends on the word the
 * lift types ("first fired first" on f-i-r-e-d-s-t, as Gboard's "world work world").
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
    /** When [current] came up on the strip ([Decode.time], [ONSET_MS] on for the first word), [NO_TIME] when unknown. */
    private var shownAt = NO_TIME
    /** The time of this glide's first update ([Decode.time]), [NO_TIME] before it. */
    private var startedAt = NO_TIME
    /** How long the path was ([Decode.length]) when [current] came up, NaN when unknown. */
    private var shownLength = Float.NaN
    /** Whether [current] came up as a word whose first keys the path had spelt ([GlideRules.reachedGuess]). */
    private var currentSpelt = false
    /** The first point of the key the path ended in at the last update ([Decode.keyRun]), -1 before the first. */
    private var lastRun = -1

    /** A new glide: nothing is known about its path yet. */
    fun reset() {
        lastBest = null
        shown = false
        steady = false
        current = null
        shownAt = NO_TIME
        startedAt = NO_TIME
        shownLength = Float.NaN
        currentSpelt = false
        lastRun = -1
        replaced.clear()
    }

    /** The word to show for live decode [d] ([decode]), or null to keep what is shown. */
    fun next(d: Decode): String? {
        if (startedAt == NO_TIME) startedAt = d.time
        val whole = wholeWord(d.words)
        // The first update the strip gets with the path in the key it ends in (any before it may have been dropped).
        val newKey = d.keyRun >= 0 && d.keyRun != lastRun
        lastRun = d.keyRun
        // A rare word the path fits as a finished glide fits its word, clearly best (GlideRules.liveGuess
        // shows it), is what the lift would type ("multiply", "qwerty" glided to their end): it stands,
        // not a common word it begins or a beginning near it ("multiple", "quite"). So does, unless a far
        // likelier beginning lies ahead ([headsOn]), a rare word the path keeps meaning update after
        // update, fitting it as well ("buffers", "durum"), but not a name or a short word, which the
        // first keys of a longer word often fit ("Etty", "et" on the way to "eindeutige"); a common word
        // needs no help.
        val best = d.words.firstOrNull()
        val rare = best?.takeIf { !it.common && it.word == whole }
        val clear = rare != null && GlideRules.liveGuess(d.words) == rare.word
        val stands = clear || rare != null && steady && rare.fit >= -GlideRules.LIVE_RARE_FIT &&
            rare.word.length >= STANDS_LENGTH && rare.word[0].isLowerCase()
        val movedOn = hadItsTime(d)
        // The word shown is still the live word while the path fits it, unless it has had its time and the
        // path has left its end ([worn]: "work" with the finger on l, then back past k).
        val worn = movedOn && whole != null && whole == current && worn(whole, d)
        if (whole != null && whole == current && !worn) return whole
        // What lifting now would type, fitting the path as a finished glide fits its word.
        val lift = whole != null && best != null && (whole == best.word || whole == GlideRules.plainTwin(best.word, d.words)) &&
            (stands || steady || best.fit >= -GlideRules.LIVE_GOOD_FIT)
        // The finished word the path so far decodes to, unless the path is clearly still on its way to
        // another word ("hr" on the way from h to e, "worth" on the way through w-o-r-l-d to l) or, once
        // a word is up, spells another one better ("woo", which the strip does not show, not "who").
        val finished = whole?.takeUnless {
            worn || !clear && headsOn(it, d, stands) || current != null && !lift && GlideRules.spellsOther(it, d.words)
        }
        // A common word the finger has just reached the last key of, fitting about as well as a rare word
        // must to stand, is what lifting now types too ("wolltet" on t after "Weiler" on r).
        val arrived = best != null && best.common && whole == best.word && best.fit >= -GlideRules.LIVE_RARE_FIT &&
            d.atKey != NO_KEY && d.atKey == lastLetter(best.word)
        // A word that adds just the key the path has entered to the word shown, the path having reached the
        // shown word's last key only just before, waits for the next update: the finger may be passing
        // through that key ("her" on r on the way from e to l in hello, where Gboard keeps "he"); still
        // there then, it shows ([passing]).
        if (finished != null && newKey && passing(finished, d)) return null
        val stretch = if (finished == null && current != null) finishing(d, movedOn) else null
        // With no finished word and no last stretch, a word that has had its time gives way to the word
        // whose first keys the path has spelt: three keys in at most, unless the word shown is [worn],
        // when the path has spelt more of the next one ("world" on l after "work" up through r-t-y-u-j-k).
        val spelt = if (finished == null && stretch == null && movedOn) {
            GlideRules.reachedGuess(d.reached, d.between, d.onKeys, d.words, d.atKey, if (worn) Int.MAX_VALUE else GlideRules.LIVE_SPELT_KEYS)
        } else null
        val fresh = when {
            finished != null -> finished
            // Nothing on the strip yet: the short word the path has spelt or the one it is on its way to
            // ("he" from h towards e), so a word is up with the trail, as on Gboard.
            current == null -> GlideRules.beginningGuess(d.between, d.onKeys, d.words, whole).let { earlyWord(d, whole, it) ?: it }
            else -> stretch ?: spelt
        }
        val guess = settle(fresh, d, (lift || arrived) && fresh == finished, arrived && fresh == finished, movedOn) ?: return null
        shown = true
        val was = current
        if (was != guess) {
            currentSpelt = spelt != null && guess == spelt
            if (was != null && was !in replaced) replaced.add(was)
            // The first word reaches the strip only with the frame after the ribbon's first
            // (GlideLiveOnset): its 80 ms count from then, not from its decode.
            shownAt = if (was == null && d.time != NO_TIME && startedAt != NO_TIME) maxOf(d.time, startedAt + ONSET_MS) else d.time
            shownLength = d.length
        }
        current = guess
        return guess
    }

    /**
     * Whether the finished word [word] would replace the word shown just as the path goes on from that
     * word's last key to the next, at the first update with the path in that next key: [word] is the word
     * shown with the key the path ends in added ([Decode.atKey]), the path came into that key straight from
     * the shown word's last key ([Decode.cameFrom]), and reached that last key less than
     * [GlideRules.LIVE_MIN_SHOW_MS] before its newest point ([Decode.sinceCameFrom]). The finger is then as
     * likely passing through the key as stopping on it: rec_glide's hello turns at e, where "he" is the
     * finished word, and the next update has the path on r, on its way to l, where h-e-r fits "her" as a
     * finished glide (r18c and r19c Frog: "he her hey hell hello" in 4 of 4 runs; Gboard "he" through r and
     * t, then "hey" on y, 4 of 4). [word] waits for the next update: on another key it is gone; still on
     * this one (the finger slowing into it, or the last stretch decoded when the moves stop, GlideInput) it
     * shows, and after a finger that dwelt on the shown word's last key it shows at once. All of it is read
     * from the path and its sample times, not from which earlier updates were decoded: GlideEngine drops a
     * live update still waiting for its worker when a newer one comes, so the update with the path on e
     * may never be decoded (r20 review: decodes of 33 to 50 ms gave "he her hell hello" when this compared
     * update with update). A word ending further on ("hey" on y, three keys past e) does not wait, nor the
     * glide's first word.
     */
    private fun passing(word: String, d: Decode): Boolean {
        val cur = current ?: return false
        if (d.atKey == NO_KEY || d.cameFrom == NO_KEY || d.cameFrom != lastLetter(cur) || !extends(word, cur)) return false
        for (i in cur.length until word.length) if (word[i].lowercaseChar() != d.atKey) return false
        return d.sinceCameFrom != NO_TIME && d.sinceCameFrom < GlideRules.LIVE_MIN_SHOW_MS
    }

    /**
     * Whether the path is clearly still on its way to another word than [word] ([GlideRules.headsOn]). A
     * rare word that [stands] gives way only to a far likelier beginning between keys ("work" over "wept"
     * on the way from o to r), not to a more common one ("laboratory" over "labors") or one heading on
     * from the key the path is on ("during" over "durum" glided to its end).
     */
    private fun headsOn(word: String, d: Decode, stands: Boolean): Boolean =
        if (stands) GlideRules.headsOn(word, d.words, d.between, emptyList(), byPrior = false)
        else GlideRules.headsOn(word, d.words, d.between, d.onKeys)

    /**
     * Whether the word shown has had its time while the path moved on, so it gives way without
     * [GlideRules.LIVE_SWITCH] ([settle]) to the finished word or the one the path has spelt: Gboard's
     * live word follows the path about every 125 ms and is never frozen through a sweep. Either no
     * decode fits it any more ([fits]: "we" with the finger past r on w-o-r-l-d, where r18c held it 350
     * ms), or it has been up [GlideRules.LIVE_HOLD_MS] (on the decode's clock) while the path grew
     * [GlideRules.LIVE_HOLD_KEYS] or more ([Decode.length]; never when the time or the length is
     * unknown). False before the glide's first word.
     */
    private fun hadItsTime(d: Decode): Boolean {
        val cur = current ?: return false
        if (!fits(cur, d)) return true
        if (d.time == NO_TIME || shownAt == NO_TIME || d.length.isNaN() || shownLength.isNaN()) return false
        return d.time - shownAt >= GlideRules.LIVE_HOLD_MS && d.length - shownLength >= GlideRules.LIVE_HOLD_KEYS
    }

    /**
     * Whether the live decode [d] still fits [word] within [GlideRules.LIVE_MIN_FIT]: as a whole word
     * ([Decode.words]), as a word the path is on its way to ([Decode.between], [Decode.onKeys]) or one
     * whose first keys it has spelt ([Decode.reached]), or as the word whose last stretch it is on
     * ([Decode.finishing]). A whole word's fit falls below that about a key past its last key.
     */
    private fun fits(word: String, d: Decode): Boolean =
        d.finishing?.word == word || fitsIn(word, d.words) || fitsIn(word, d.between) || fitsIn(word, d.onKeys) || fitsIn(word, d.reached)

    private fun fitsIn(word: String, candidates: List<GestureDecoder.Candidate>): Boolean {
        for (c in candidates) if (c.word == word && c.fit >= -GlideRules.LIVE_MIN_FIT) return true
        return false
    }

    /**
     * The word the path is on its last stretch to ([Decode.finishing]: "world" from l towards d), once
     * the word shown no longer fits the path ("work" past k) or has had its time ([movedOn]): the strip
     * has the word before a lift that comes as the finger reaches its last key, even when that key's own
     * decode lands after the lift.
     */
    private fun finishing(d: Decode, movedOn: Boolean): String? {
        val f = d.finishing ?: return null
        if (!f.common || f.fit < -GlideRules.LIVE_GOOD_FIT) return null
        val cur = current ?: return null
        // Not the likeliest beginning: only one that goes on from the word shown ("hey" after "he").
        if (f !== d.between.firstOrNull() && !extends(f.word, cur)) return null
        if (!movedOn) for (c in d.words) if (c.word == cur && c.fit >= -GlideRules.LIVE_MIN_FIT) return null
        return f.word
    }

    /**
     * Whether the path has left the end of [word], the whole word shown: no whole word of [d] fits it as a
     * finished glide fits its word ([GlideRules.LIVE_GOOD_FIT]), so a lift now would not type it. With the
     * finger on its last key ("work" on k) it is the live word still, however long it has been up.
     */
    private fun worn(word: String, d: Decode): Boolean {
        for (c in d.words) if (c.word == word && c.fit >= -GlideRules.LIVE_GOOD_FIT) return false
        return true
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
     * What the strip shows when this update's own word is [fresh] (the finished word the path decodes
     * to, else before the glide's first word a short word or a beginning, after it the word the path is
     * finishing or, once the word shown has had its time, the one whose first keys the path has spelt),
     * so that the live word grows like Gboard's ("he hey hell hello", "we would work world")
     * instead of flickering between words the path is about as likely to mean:
     * - the word lifting now would type ([lift]: fitting as a finished glide does, a rare word that
     *   stands, or a common one with the finger on its last key) shows at once, so the last update
     *   before the lift shows what the lift types; early in the glide ([Decode.early]) it too waits
     *   out the word shown ("we", not "wet" 30 ms later), unless the finger is on its last key
     *   ([arrived]): a held word is not shown later, and GlideInput sends no update while the finger
     *   rests there ("as" then "at" glided in 100 ms);
     * - else the word shown stays for [GlideRules.LIVE_MIN_SHOW_MS] at least, as Gboard's does;
     * - else a whole word that extends the one shown, about as likely as [fresh], is preferred ("hell"
     *   goes on to "hello", not to "help");
     * - else, when the word shown has had its time ([movedOn], [hadItsTime]), [fresh] shows at once (r19:
     *   "we would work world", not "we" held through the sweep to o and back);
     * - else the word shown stays unless [fresh] is clearly likelier now ([GlideRules.LIVE_SWITCH]); a
     *   word shown before any fitted (a beginning) gives way at once, and one whose first keys the path
     *   has spelt counts as that while the path still spells it ("today" on d stays over "types" on s,
     *   which fits the path no better);
     * - and a word this glide showed and replaced does not come back ("with work with"), unless as the
     *   word lifting now would type (the first case).
     */
    private fun settle(fresh: String?, d: Decode, lift: Boolean, arrived: Boolean, movedOn: Boolean): String? {
        val cur = current ?: return fresh
        if (fresh == null || fresh == cur) return fresh
        val held = d.time != NO_TIME && shownAt != NO_TIME && d.time - shownAt < GlideRules.LIVE_MIN_SHOW_MS
        if (lift && !(held && d.early && !arrived)) return fresh
        if (held) return null
        val own = d.words.firstOrNull { it.word == fresh } ?: d.finishing?.takeIf { it.word == fresh } ?: d.reached.firstOrNull { it.word == fresh }
        val freshScore = own?.score ?: -Float.MAX_VALUE
        val ext = extension(cur, d, freshScore - GlideRules.LIVE_EXTEND, own?.fit ?: -Float.MAX_VALUE)
        if (ext != null) return if (extends(fresh, cur)) fresh else ext
        if (fresh in replaced) return cur
        if (movedOn) return fresh
        val curScore = maxOf(GlideRules.scoreOf(cur, d.words), if (currentSpelt) GlideRules.scoreOf(cur, d.reached) else -Float.MAX_VALUE)
        return if (curScore > freshScore - GlideRules.LIVE_SWITCH) cur else fresh
    }

    /**
     * The likeliest common whole word of [d] longer than [shown] that begins with it, fitting the path at
     * least as well as [fit] (the new word's) and scoring at least [atLeast]: never a beginning, so
     * "hell" waits for the path to near o before "hello", and "work" gives way to "world", not to
     * "working", on the way from l to d.
     */
    private fun extension(shown: String, d: Decode, atLeast: Float, fit: Float): String? {
        var pick: String? = null
        var pickScore = atLeast
        for (c in d.words) {
            if (!c.common || c.fit < fit || c.score < pickScore) continue
            if (!extends(c.word, shown) || c.word in replaced) continue
            pick = c.word
            pickScore = c.score
        }
        return pick
    }

    /** [next] for a whole-word decode alone (best first), without word beginnings. */
    fun next(candidates: List<GestureDecoder.Candidate>): String? = next(Decode(candidates, emptyList(), emptyList()))

    /**
     * One live decode: the whole [words] the path so far fits, best first (the first is what lifting now
     * would type), the word beginnings it is on its way to ([GestureDecoder.decodeOpen]): [between]
     * keys, and [onKeys] when the path may be read as heading on from the key it is on; and while the
     * path is short ([early], [EARLY_KEYS]), the [short] common words it has spelt from its start
     * ([GestureDecoder.prefixWords]). [time] is when the update ran ([clock], ms; [NO_TIME] when
     * unknown), [finishing] the beginning the path is on its last stretch to ([onLastStretch]: the
     * likeliest of [between], else a common one fitting as a finished glide fits its word), [atKey] the
     * letter of the key the path ends nearest ([NO_KEY] when unknown), [keyRun] the index of the path's
     * first point in that key since it last came into it (-1 when unknown), [cameFrom] the letter of the
     * key the path was in just before ([NO_KEY] when unknown or the path has not left its first key),
     * [sinceCameFrom] how long before the path's newest point it came into that key (ms, from the samples'
     * times; [NO_TIME] when unknown), [reached] the word beginnings the
     * path has spelt to their last key, decoded as finished glides (best first, each named by its
     * commonest word: "would" for w-o, "work" for w-o-r), and [length] how long the path is, in key
     * widths (NaN when unknown).
     */
    class Decode(
        val words: List<GestureDecoder.Candidate>,
        val between: List<GestureDecoder.Candidate>,
        val onKeys: List<GestureDecoder.Candidate>,
        val short: List<GestureDecoder.Candidate> = emptyList(),
        val time: Long = NO_TIME,
        val early: Boolean = false,
        val finishing: GestureDecoder.Candidate? = null,
        val atKey: Char = NO_KEY,
        val reached: List<GestureDecoder.Candidate> = emptyList(),
        val length: Float = Float.NaN,
        val keyRun: Int = -1,
        val cameFrom: Char = NO_KEY,
        val sinceCameFrom: Long = NO_TIME,
    )

    companion object {
        /** Candidates the whole-word live decode keeps, enough for [GlideRules.liveGuess] to pass over rare words. */
        const val WORDS = 12

        /** Letters a rare steady word needs to keep the strip over a word beginning ([next]). */
        const val STANDS_LENGTH = 4

        /** How far (key widths) from the line into a word's last key a path may be to be on its way there ([onLastStretch]). */
        const val LAST_STRETCH = 0.5f

        /** Word beginnings kept per live decode. */
        const val BEGINNINGS = 4

        /**
         * How long a path (key widths) is early, when the short word it has spelt may show ([Decode.short]):
         * w-o-r-l-d from w to past u, h-e-l-l-o from h to e and back towards r.
         */
        const val EARLY_KEYS = 5f

        /**
         * The live decode of the path [xs], [ys] ([count] points on [keyboard], sampled at [ts] when known):
         * [words] decodes whole words, [beginnings] (null for none) word beginnings ([GlideIndex.beginnings]).
         * Off the main thread; each decoder on one thread only.
         */
        fun decode(
            words: GestureDecoder,
            beginnings: GestureDecoder?,
            keyboard: GlideKeyboard,
            xs: FloatArray,
            ys: FloatArray,
            count: Int,
            context: GestureDecoder.Context?,
            time: Long = clock(),
            ts: LongArray? = null,
        ): Decode {
            val w = words.decode(keyboard, xs, ys, count, context, max = WORDS, margin = GlideRules.LIVE_DECODE_MARGIN)
            var length = 0f
            for (i in 1 until count) length += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (beginnings == null) return Decode(w, emptyList(), emptyList(), time = time, length = length / keyboard.keyWidth)
            val between = beginnings.decodeOpen(keyboard, xs, ys, count, context, atKeys = false, max = BEGINNINGS)
            val onKeys = if (GlideRules.openAtKeys(w)) beginnings.decodeOpen(keyboard, xs, ys, count, context, atKeys = true, max = BEGINNINGS) else emptyList()
            // The word the path heads for, when it is on that word's last stretch: the likeliest beginning,
            // else a common one fitting as a finished glide fits its word ("hey" from e past r and t towards
            // y, where "help" leads but the path is not on its way from l to p; GlideLiveGuess.finishing).
            val head = between.firstOrNull()?.takeIf { it.score >= (onKeys.firstOrNull()?.score ?: -Float.MAX_VALUE) }
            val finishing = head?.let { h ->
                between.firstOrNull {
                    (it === h || it.common && it.fit >= -GlideRules.LIVE_GOOD_FIT) && onLastStretch(it.word, keyboard, xs, ys, count)
                }
            }
            val early = length <= keyboard.keyWidth * EARLY_KEYS
            val short = if (early) words.prefixWords(keyboard, xs, ys, count, context, max = BEGINNINGS, minPrior = GlideRules.EARLY_MIN_PRIOR) else emptyList()
            val key = if (count > 0) keyboard.nearestKey(xs[count - 1], ys[count - 1]) else -1
            val atKey = if (key >= 0) keyboard.chars[key] else NO_KEY
            // Walking back over the points in this key: where the path came into it, the key it came from
            // and when it came into that one.
            var run = -1
            var from = -1
            var sinceFrom = NO_TIME
            if (key >= 0) {
                var i = count - 2
                while (i >= 0 && keyboard.nearestKey(xs[i], ys[i]) == key) i--
                run = i + 1
                if (i >= 0) {
                    from = keyboard.nearestKey(xs[i], ys[i])
                    var j = i - 1
                    while (j >= 0 && keyboard.nearestKey(xs[j], ys[j]) == from) j--
                    if (ts != null && ts.size >= count) sinceFrom = ts[count - 1] - ts[j + 1]
                }
            }
            val cameFrom = if (from >= 0) keyboard.chars[from] else NO_KEY
            // The beginnings the path has spelt to their last key, decoded as finished glides.
            val reached = beginnings.decode(keyboard, xs, ys, count, context, max = BEGINNINGS)
            return Decode(w, between, onKeys, short, time, early, finishing, atKey, reached, length / keyboard.keyWidth, run, cameFrom, sinceFrom)
        }

        /** Whether [word] is longer than [shown] and begins with it ("hey" and "hello" after "he"). */
        private fun extends(word: String, shown: String): Boolean =
            word.length > shown.length && word.startsWith(shown, ignoreCase = true)

        /** The last letter of [word] on a key, lowercase ([NO_KEY] for none). */
        private fun lastLetter(word: String): Char {
            for (i in word.indices.reversed()) {
                val ch = word[i]
                if (ch != '\'' && ch != '’' && ch != '-') return ch.lowercaseChar()
            }
            return NO_KEY
        }

        /**
         * Whether the path [xs], [ys] ([count] points) is on its way from the second-to-last key of [word]
         * to its last: it has left that key (within [GestureDecoder.AT_KEY] of its centre) along the line
         * to the last one, all its points since within [LAST_STRETCH] of that line, and is not yet within
         * [GestureDecoder.AT_KEY] of the last key. [GestureDecoder.decodeOpen] labels w-o-r-l and
         * w-o-r-l-d both "world": from l towards d the path is finishing the word, from r towards l not.
         */
        fun onLastStretch(word: String, keyboard: GlideKeyboard, xs: FloatArray, ys: FloatArray, count: Int): Boolean {
            var a = -1
            var b = -1
            for (ch in word) {
                if (ch == '\'' || ch == '’' || ch == '-') continue
                val k = keyboard.indexOf(ch.lowercaseChar())
                if (k < 0) return false
                if (k != b) {
                    a = b
                    b = k
                }
            }
            if (a < 0 || count < 1) return false
            // In key widths across and rows down, as the decoder measures.
            val kw = keyboard.keyWidth
            val rh = keyboard.rowHeight
            val ax = keyboard.centerX[a] / kw
            val ay = keyboard.centerY[a] / rh
            val sx = keyboard.centerX[b] / kw - ax
            val sy = keyboard.centerY[b] / rh - ay
            val len = hypot(sx, sy)
            for (i in count - 1 downTo 0) {
                val px = xs[i] / kw - ax
                val py = ys[i] / rh - ay
                val along = (px * sx + py * sy) / len
                if (i == count - 1 && (along < GestureDecoder.AT_KEY || len - along < GestureDecoder.AT_KEY)) return false
                if (hypot(px, py) <= GestureDecoder.AT_KEY) return true
                if (abs(px * sy - py * sx) / len > LAST_STRETCH || along < 0f) return false
            }
            return false
        }

        /**
         * About how long after the glide's first update its first live word reaches the strip:
         * GlideLiveOnset holds it through the trail's empty frames ([TrailPoints.RECOGNITION_EMPTY_MS])
         * and the frame the ribbon first draws in, and shows it in the next (r10: the ribbon 33 ms after
         * recognition at 60 Hz, the word a frame later). The first word's [GlideRules.LIVE_MIN_SHOW_MS]
         * count from then, so it is on screen that long, as Gboard's is.
         */
        const val ONSET_MS = TrailPoints.RECOGNITION_EMPTY_MS + 17L

        /** [Decode.atKey] unknown. */
        const val NO_KEY = '\u0000'

        /** [Decode.time] unknown: the update shows without regard to [GlideRules.LIVE_MIN_SHOW_MS]. */
        const val NO_TIME = Long.MIN_VALUE

        /** Now on a monotonic clock, ms (System.nanoTime is CLOCK_MONOTONIC on Android, as SystemClock.uptimeMillis). */
        fun clock(): Long = System.nanoTime() / 1_000_000L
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
