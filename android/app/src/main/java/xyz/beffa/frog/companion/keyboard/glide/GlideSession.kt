package xyz.beffa.frog.companion.keyboard.glide

import xyz.beffa.frog.companion.keyboard.ShiftState
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import xyz.beffa.frog.companion.keyboard.TextRules
import java.util.Locale

/**
 * Text rules of glide typing, the way Gboard (and LatinIME's "phantom space") applies them: a glided
 * word goes in without a trailing space; a space appears in front of the next glided word, or of a
 * letter you tap next, but punctuation that attaches to a word swallows it ("hello," not "hello ,").
 */
object GlideRules {
    /** Whether a glided word typed right after [before] needs a space first. */
    fun needsLeadingSpace(before: CharSequence): Boolean {
        if (before.isEmpty()) return false
        val c = before[before.length - 1]
        return when {
            c.isWhitespace() -> false
            c.isLetterOrDigit() -> true
            // A straight quote after a space (or at the start) opens a quotation: the word hugs it.
            c == '"' || c == '\'' -> before.length >= 2 && !before[before.length - 2].isWhitespace()
            else -> c in CLOSING
        }
    }

    /**
     * Whether [text], typed right after a glided word, gets the pending space in front of it: letters
     * and digits ("hello w") and opening brackets ("hello ("), not attaching punctuation ("hello.").
     */
    fun takesPhantomSpace(text: String): Boolean {
        if (text.isEmpty()) return false
        val c = text[0]
        return c.isLetterOrDigit() || c in OPENING
    }

    /**
     * Whether [text] typed after a glided word keeps its pending space for the word after it:
     * punctuation usually followed by a space, as in LatinIME ("hello" "," then "w" gives "hello, w").
     */
    fun keepsPhantomSpace(text: String): Boolean = text.length == 1 && text[0] in FOLLOWED_BY_SPACE

    /**
     * The glided [word] as Shift was when the glide began: "Hello" with Shift, "HELLO" with caps lock.
     * A word written with a capital inside ("iPhone", "macOS") keeps its spelling under Shift, as on
     * Gboard: "IPhone" is no way to write it.
     */
    fun applyShift(word: String, shift: ShiftState, locale: Locale): String = when (shift) {
        ShiftState.OFF -> word
        ShiftState.ON -> if (hasInnerCapital(word)) word else word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
        ShiftState.LOCKED -> word.uppercase(locale)
    }

    /** True for a capital after a small letter: "iPhone", "macOS", "McDonald's". */
    private fun hasInnerCapital(word: String): Boolean {
        for (i in 1 until word.length) if (word[i].isUpperCase() && word[i - 1].isLowerCase()) return true
        return false
    }

    /**
     * The strip while a glide is drawn: Gboard's single guess, centred in regular weight, nothing else
     * (the strip draws no divider next to an empty slot).
     */
    fun liveSlots(guess: String): TextRules.StripSlots = TextRules.StripSlots(listOf("", guess, ""), autoIndex = -1)

    /**
     * The strip once a glided [word] is typed, as Gboard 15 shows it, nothing bold: with the word's
     * [emoji] (one the phone can draw, see [xyz.beffa.frog.companion.keyboard.StripEmoji]), its two best
     * [alternatives] either side of the emoji ("helo | 🤗 | help", "works | 🌍 | worlds"); without, the
     * word centred between them ("help | hello | hey").
     *
     * The decoder finds two alternatives whenever its lexicon has any
     * ([GestureDecoder.decodeWithAlternatives]). With fewer, the emoji keeps the centre beside what there
     * is, and without an emoji the word shows alone and centred, the strip's shape while the glide was
     * drawn ([liveSlots]). However often the person has written the word there, the alternatives stay:
     * Gboard dropped them once in eight glides of "hello world" (r07c, r08), so Frog never does.
     */
    fun afterGlideSlots(word: String, alternatives: List<String>, emoji: String?): TextRules.StripSlots {
        val others = alternatives.filter { offers(it, word) }.distinct()
        return when {
            emoji != null -> TextRules.StripSlots(listOf(others.getOrElse(0) { "" }, "", others.getOrElse(1) { "" }), autoIndex = -1, emoji = emoji)
            others.size >= 2 -> TextRules.StripSlots(listOf(others[0], word, others[1]), autoIndex = -1)
            else -> TextRules.StripSlots(listOf("", word, ""), autoIndex = -1)
        }
    }

    /**
     * The strip after a glided [word] was typed: while it shows [alone] (r24, [GlideLoneWord.showsAlone]:
     * the strip's first rebuild after the lift, through the frame that draws it, unless that rebuild came
     * [LONE_LATE_MS] or more after the handled lift) the typed word alone and centred, as the live word was
     * ([liveSlots]), so the lift's word is on the strip even when the last live word was another (one
     * decided less than [LIVE_LIFT_GAP_MS] before the lift waits for it); otherwise the word's
     * [alternatives] and [emoji] ([afterGlideSlots]), from the next frame on, never hidden longer.
     */
    fun afterLiftSlots(word: String, alternatives: List<String>, emoji: String?, alone: Boolean): TextRules.StripSlots =
        if (alone) liveSlots(word) else afterGlideSlots(word, alternatives, emoji)

    /**
     * Whether the strip offers [alternative] for a glided [word]: not the word itself in another case,
     * and not an all-capitals [alternative] ("HELO") for a word glided in small letters, junk on the
     * strip, as on Gboard, which offers words. With caps lock on everything is in capitals and stays.
     */
    fun offers(alternative: String, word: String): Boolean =
        alternative.isNotEmpty() && !alternative.equals(word, ignoreCase = true) && !isAcronymFor(alternative, word)

    private fun isAcronymFor(alternative: String, word: String): Boolean =
        alternative.count { it.isUpperCase() } >= 2 && alternative.none { it.isLowerCase() } && word.any { it.isLowerCase() }

    /**
     * The glided [word] as its keys spell it: its letters with each run of one letter (in any case) taken
     * once, in the word's own case ("hello" -> "helo", "Hello" -> "Helo", "HELLO" -> "HELO"), the keys the
     * trace passes ([GlideIndex.keysOf] for plain letters). Null when that is the word itself ("world"),
     * has fewer than [KEY_SPELLING_MIN] letters ("all" -> "al"), or the word has anything but plain
     * letters: an apostrophe, hyphen or digit, or an accent that folds onto another key ([GlideIndex.fold]).
     */
    fun keySpelling(word: String): String? {
        var out: StringBuilder? = null
        var last = ' '
        for ((i, ch) in word.withIndex()) {
            if (!ch.isLetter()) return null
            val c = ch.lowercaseChar()
            if (GlideIndex.fold(c) != null) return null
            if (i > 0 && c == last) {
                if (out == null) out = StringBuilder(word.length).append(word, 0, i)
            } else {
                out?.append(ch)
            }
            last = c
        }
        return out?.takeIf { it.length >= KEY_SPELLING_MIN }?.toString()
    }

    /**
     * A glided [word]'s [alternatives] (best first, the word among them or not) with the word's
     * [keySpelling] in front, Gboard's left slot after a glide: "helo | 🤗 | help" after "hello" (rec_glide
     * r14c-r19c, 12 of 12 runs, both themes), "helo | hello | help" without an emoji; the decoder's best
     * alternative moves to the right slot. Only when the strip offers it ([offers]) and it is not among
     * [alternatives] already in any case (a learned "helo" the decoder ranks first stays where it is).
     * Never while Schweizerdeutsch is one of [languages]: what the strip offers there stays the person's
     * own words and the dictionary's. Nor when [hidden] says the strip must not show it: the key spelling
     * is made up, not decoded from a lexicon that leaves such words out, so the caller rules out what the
     * blocklist flags in an active dictionary ("polls" -> "pols") and what the person removed from the
     * strip. The glided word, the decode and the learned words are untouched; a tap on the key spelling
     * swaps it in as any alternative.
     */
    fun withKeySpelling(
        word: String,
        alternatives: List<String>,
        languages: List<SuggestionLanguage>,
        hidden: (String) -> Boolean = { false },
    ): List<String> {
        if (SuggestionLanguage.GSW in languages) return alternatives
        val spelt = keySpelling(word) ?: return alternatives
        if (!offers(spelt, word) || alternatives.any { it.equals(spelt, ignoreCase = true) } || hidden(spelt)) return alternatives
        val out = ArrayList<String>(alternatives.size + 1)
        out.add(spelt)
        out.addAll(alternatives)
        return out
    }

    /**
     * The keys a glide still being drawn has passed ([keys]: GlideLiveGuess.Decode.keys, in order, small
     * letters) as its first live word may show them when the path has spelt no short word: Gboard's "hg"
     * from h towards e (rec_glide r18c-r21c, every run), [LIVE_LITERAL_MIN] to [LIVE_LITERAL_MAX] keys,
     * else null. Made up from the path, not decoded, so it passes the gate the key spelling after a glide
     * passes ([withKeySpelling]): never while Schweizerdeutsch is one of [languages], nor when [hidden]
     * rules it out (the blocklist, a word the person removed from the strip).
     */
    fun liveKeySpelling(keys: String, languages: List<SuggestionLanguage>, hidden: (String) -> Boolean = { false }): String? {
        if (keys.length !in LIVE_LITERAL_MIN..LIVE_LITERAL_MAX || SuggestionLanguage.GSW in languages || hidden(keys)) return null
        return keys
    }

    /** The fewest and the most keys a glide's first live word may be spelt with ([liveKeySpelling]). */
    const val LIVE_LITERAL_MIN = 2
    const val LIVE_LITERAL_MAX = 3

    /** The fewest letters a glided word's [keySpelling] has for the strip to offer it. */
    const val KEY_SPELLING_MIN = 3

    /**
     * The live word to show for a glide in progress, from the decoder's [candidates] (best first, from a
     * decode as wide as [LIVE_DECODE_MARGIN]), or null to keep what is shown; [GlideLiveGuess] adds what
     * successive updates tell. Half a path often fits a rare word best ("wiki" or "Wei" halfway through
     * w-o-r-l-d, "hajj" through h-e-l-l-o), where Gboard shows a common word the path fits as well
     * ("we", "work", "hell"). So the guess is the best scoring common word
     * ([GestureDecoder.Candidate.common]) within [LIVE_MARGIN] of the best score whose path the trace
     * resembles (a [GestureDecoder.Candidate.fit] of at least -[minFit]), an apostrophe form giving
     * way to its plain twin ("hell", not "he'll").
     *
     * A rare best word is shown instead when no such common word comes within [LIVE_RARE_LEAD] of it and
     * the path fits it as a finished glide fits its word: a fit of at least -[LIVE_RARE_FIT] with a lead
     * of [LIVE_RARE_CLEAR] over every other word, or, for a long word (whose fit adds up over more
     * keys), a lead of [LIVE_CLEAR_LEAD].
     * A rare name ("Wei", "Weldon") must fit within [LIVE_NAME_FIT] and lead the common words by
     * [LIVE_NAME_LEAD]; an acronym of a rare word ("HF", "WWII") never shows. Otherwise, with no common
     * word close enough, null. The finished glide decides on its own (a rare word the whole path fits is
     * typed).
     */
    fun liveGuess(candidates: List<GestureDecoder.Candidate>, minFit: Float = LIVE_MIN_FIT): String? {
        val best = candidates.firstOrNull() ?: return null
        var pick: GestureDecoder.Candidate? = null
        for (c in candidates) {
            if (!c.common || best.score - c.score > LIVE_MARGIN || c.fit < -minFit || hasPlainTwin(c.word, candidates)) continue
            if (pick == null || c.score > pick.score) pick = c
        }
        if (!best.common && rareShows(best, pick, candidates)) return best.word
        return pick?.word
    }

    private fun rareShows(best: GestureDecoder.Candidate, pick: GestureDecoder.Candidate?, candidates: List<GestureDecoder.Candidate>): Boolean {
        if (isAcronym(best.word)) return false
        val name = best.word[0].isUpperCase()
        if (pick != null && best.score - pick.score < if (name) LIVE_NAME_LEAD else LIVE_RARE_LEAD) return false
        val lead = lead(candidates)
        if (best.fit >= -(if (name) LIVE_NAME_FIT else LIVE_RARE_FIT) && lead >= LIVE_RARE_CLEAR) return true
        return best.fit >= -LIVE_MIN_FIT && lead >= LIVE_CLEAR_LEAD
    }

    /**
     * Whether the best of [candidates], when it was the best of the last update too and fits no worse
     * than it did then by more than [LIVE_STEADY_DROP] ([GlideLiveGuess]), is shown whatever its
     * frequency: the path keeps meaning it, as at the end of a glide, where a half-drawn path that
     * happened to fit a word moves on ("wiki" fits w-o-r-l-d less with every step past the i). It must
     * fit within [LIVE_STEADY_FIT], or within [LIVE_MIN_FIT] leading every other word by
     * [LIVE_STEADY_LEAD], and not be an acronym of a rare word.
     */
    fun steadyShows(candidates: List<GestureDecoder.Candidate>): Boolean {
        val best = candidates.firstOrNull() ?: return false
        if (!best.common && isAcronym(best.word)) return false
        return best.fit >= -LIVE_STEADY_FIT || (best.fit >= -LIVE_MIN_FIT && lead(candidates) >= LIVE_STEADY_LEAD)
    }

    /**
     * Whether the live decode of word beginnings ([GestureDecoder.decodeOpen]) may read a path whose end
     * sits on a key as heading on from it: only when no word of [candidates] (the whole-word decode)
     * fits within [LIVE_GOOD_FIT], an acronym of a rare word ("WOR" on r after w-o) aside. After
     * w-o-r-l-d "world" does, and after h-e-l "hell", so neither gives way to a word they begin
     * ("worldwide", "help"); a rare word glided to its end keeps the strip too.
     */
    fun openAtKeys(candidates: List<GestureDecoder.Candidate>): Boolean {
        val best = candidates.firstOrNull() ?: return true
        return candidates.none { it.fit >= -LIVE_GOOD_FIT && best.score - it.score <= LIVE_MARGIN && (it.common || !isAcronym(it.word)) }
    }

    /**
     * The word a glide still being drawn is on its way to, when it beats the live word the whole-word
     * decode gives ([wholeGuess], from [candidates], null for none): "he" while a path from h is still
     * on its way to e, where it fits rarer whole words better ("hut", "hr"). [GlideLiveGuess] shows it
     * only for a glide's first live word, when no common whole word fits ([headsOn]); Gboard's live
     * word after that is the finished word the path so far decodes to.
     *
     * [between] is [GestureDecoder.decodeOpen]'s list for paths between keys, [onKeys] its list with
     * paths ending on a key too, decoded only when [openAtKeys] allows (else empty). A beginning must
     * fit within [LIVE_MIN_FIT] and score more than [LIVE_BEGIN_PENALTY] above [wholeGuess] (and above
     * its own entry in [onKeys] when the path fits it within [LIVE_RARE_FIT]); the best of [onKeys] must
     * also fit [LIVE_GOOD_FIT] better than every word of [candidates] (rare acronyms aside). Null when
     * the whole-word live word stands.
     */
    fun beginningGuess(
        between: List<GestureDecoder.Candidate>,
        onKeys: List<GestureDecoder.Candidate>,
        candidates: List<GestureDecoder.Candidate>,
        wholeGuess: String?,
    ): String? {
        val whole = if (wholeGuess == null) null else candidates.firstOrNull { it.word == wholeGuess } ?: candidates.firstOrNull()
        // A whole-word live word the path fits as a finished glide does, with the path on its last key,
        // is measured as the beginnings are too, read as going on from that key ([onKeys] holds each word
        // as its own longest beginning): "wolltet" ending on t keeps the strip over "wollen", which the
        // path fits no better and only its prior puts ahead.
        val wholeScore = when {
            whole == null -> 0f
            whole.fit >= -LIVE_RARE_FIT -> maxOf(whole.score, scoreOf(whole.word, onKeys))
            else -> whole.score
        }
        fun beats(b: GestureDecoder.Candidate?): Boolean =
            b != null && b.fit >= -LIVE_MIN_FIT && (whole == null || b.score - LIVE_BEGIN_PENALTY > wholeScore)
        val b1 = between.firstOrNull()?.takeIf { beats(it) }
        val wholeFit = candidates.filter { it.common || !isAcronym(it.word) }.maxOfOrNull { it.fit } ?: -Float.MAX_VALUE
        val b2 = onKeys.firstOrNull()?.takeIf { beats(it) && it.fit >= wholeFit + LIVE_GOOD_FIT }
        return when {
            b1 == null -> b2?.word
            b2 == null -> b1.word
            else -> if (b2.score > b1.score) b2.word else b1.word
        }
    }

    /**
     * The word whose beginning the path has spelt to its last key ([reached]: word beginnings decoded as
     * finished glides, [GlideLiveGuess.Decode.reached]), for a live word that has had its time with no
     * whole word to follow it: "would" with the finger on o after w, "work" back on r, as Gboard's live
     * word goes "we would work world" through w-o-r-l-d. It must fit within [LIVE_GOOD_FIT], as a
     * finished glide fits its word, and no word the path may be on its way to ([between], [onKeys]) may
     * score better unless it goes on from the letters the path has spelt, up to the key it is on
     * ([atKey]): not "wet" on t after w-e, where it is likelier heading for "with", nor "wrote" (w-r-o-t)
     * on t coming back from o, where it is heading for "work"; but "work" on r though "world", after
     * "hello", is likelier, as both go on from w-o-r. And no common whole word of [candidates] may fit
     * as well ([LIVE_GOOD_FIT]): that one is the live word ("thin" on n, not "think"), as word
     * beginnings show only while no whole word fits. At most [maxKeys] keys spelt ([LIVE_SPELT_KEYS];
     * GlideLiveGuess lifts it when the whole word shown no longer ends where the path does: "world" on l
     * after "work"). [minFit] is [LIVE_GOOD_FIT], or [LIVE_SPELT_FIT] with GlideLiveGuess's cadence. Null
     * when none.
     */
    fun reachedGuess(
        reached: List<GestureDecoder.Candidate>,
        between: List<GestureDecoder.Candidate>,
        onKeys: List<GestureDecoder.Candidate>,
        candidates: List<GestureDecoder.Candidate>,
        atKey: Char,
        maxKeys: Int = LIVE_SPELT_KEYS,
        minFit: Float = LIVE_GOOD_FIT,
    ): String? {
        val best = reached.firstOrNull() ?: return null
        if (best.fit < -minFit) return null
        for (c in candidates) if (c.common && c.fit >= -LIVE_GOOD_FIT && c.word != best.word) return null
        val key = best.word.indexOf(atKey, startIndex = 1, ignoreCase = true)
        val spelt = if (key > 0) best.word.substring(0, key + 1) else best.word
        if (keysIn(spelt) > maxKeys) return null
        for (list in arrayOf(between, onKeys)) for (b in list) {
            if (b.word == best.word || b.fit < -LIVE_MIN_FIT || b.score <= best.score) continue
            if (!b.word.startsWith(spelt, ignoreCase = true)) return null
        }
        return best.word
    }

    /**
     * Whether a path that fits [word] ([candidates], the whole-word decode) is clearly still on its way to
     * another word: a beginning of [between] or [onKeys] ([beginningGuess]) the path fits within
     * [LIVE_MIN_FIT] scores [LIVE_AHEAD] above [word], or (with [byPrior]) [LIVE_BEGIN_PENALTY] above it
     * and [LIVE_AHEAD_PRIOR] more common. Then the live word is not [word]: Gboard does not
     * show "hr" on the way from h to e, nor "wet" or "worth" on the way through w-o-r-l-d, where the
     * path fits them as well as a finished glide but is far likelier heading for "he" and "world".
     */
    fun headsOn(
        word: String,
        candidates: List<GestureDecoder.Candidate>,
        between: List<GestureDecoder.Candidate>,
        onKeys: List<GestureDecoder.Candidate>,
        byPrior: Boolean = true,
    ): Boolean {
        val w = candidates.firstOrNull { it.word == word } ?: return false
        for (list in arrayOf(between, onKeys)) for (b in list) {
            if (b.word == word || b.fit < -LIVE_MIN_FIT) continue
            if (b.score - w.score > LIVE_AHEAD) return true
            if (byPrior && b.score - w.score > LIVE_BEGIN_PENALTY && b.fit >= -LIVE_GOOD_FIT && b.prior - w.prior > LIVE_AHEAD_PRIOR) return true
        }
        return false
    }

    /**
     * Whether the path fits another word of [candidates] (a rare acronym aside) [LIVE_FIT_LEAD] better
     * than it fits [word]: it spells that one ("woo", fitting w-o at -0.7), and only resembles [word]
     * ("who", at -3). A rare one does not show, so the live word stays.
     */
    fun spellsOther(word: String, candidates: List<GestureDecoder.Candidate>): Boolean {
        var fit = Float.NaN
        for (c in candidates) if (c.word == word) fit = c.fit
        if (fit.isNaN()) return false
        return candidates.any { it.word != word && it.fit - fit > LIVE_FIT_LEAD && (it.common || !isAcronym(it.word)) }
    }

    /** How many keys glide [word]: its letters, a letter repeated back to back once, apostrophes and hyphens aside. */
    private fun keysIn(word: String): Int {
        var n = 0
        var last = ' '
        for (ch in word) {
            if (ch == '\'' || ch == '’' || ch == '-') continue
            val c = ch.lowercaseChar()
            if (c != last) n++
            last = c
        }
        return n
    }

    /** The score of [word] among [candidates], or -[Float.MAX_VALUE] when it is not one of them. */
    fun scoreOf(word: String, candidates: List<GestureDecoder.Candidate>): Float {
        for (c in candidates) if (c.word == word) return c.score
        return -Float.MAX_VALUE
    }

    /** How far the best of [candidates] scores above the next one. */
    private fun lead(candidates: List<GestureDecoder.Candidate>): Float =
        if (candidates.size < 2) Float.MAX_VALUE else candidates[0].score - candidates[1].score

    /** All capitals, two or more ("HF", "WWII"). */
    private fun isAcronym(word: String): Boolean = word.count { it.isUpperCase() } >= 2 && word.none { it.isLowerCase() }

    /**
     * Whether [word] is an apostrophe form ("he'll", "world's") whose plain twin, the same letters
     * without the apostrophe ("hell", "worlds"), is among [candidates]: the strip offers the plain one.
     */
    fun hasPlainTwin(word: String, candidates: List<GestureDecoder.Candidate>): Boolean = plainTwin(word, candidates) != null

    /** The plain twin of the apostrophe form [word] among [candidates] ([hasPlainTwin]), or null. */
    fun plainTwin(word: String, candidates: List<GestureDecoder.Candidate>): String? {
        if (word.none { it == '\'' || it == '’' }) return null
        for (c in candidates) if (c.word != word && plainTwins(c.word, word)) return c.word
        return null
    }

    /** True when [plain] has no apostrophe and is [word] without its apostrophes, any case. */
    private fun plainTwins(plain: String, word: String): Boolean {
        if (plain.length != word.length - word.count { it == '\'' || it == '’' }) return false
        var j = 0
        for (ch in word) {
            if (ch == '\'' || ch == '’') continue
            if (!plain[j++].equals(ch, ignoreCase = true)) return false
        }
        return true
    }

    /**
     * Words a glided [word] is an inflection of or inflects to, in small letters, the ones Gboard offers
     * beside it ("world" -> "worlds", "works" -> "work", "working", "worked"): the plural and the
     * -ed / -ing forms of the word and of its stem. Only those the lexicon has count; English rules, but
     * a form another language lacks is simply not found.
     */
    fun inflections(word: String): List<String> {
        if (word.length < 3 || !word.all { it.isLetter() }) return emptyList()
        val w = word.lowercase(Locale.ROOT)
        val out = LinkedHashSet<String>()
        val stems = ArrayList<String>(3)
        when {
            w.endsWith("ies") && w.length > 4 -> stems.add(w.dropLast(3) + "y")
            w.endsWith("es") && w.length > 4 -> { stems.add(w.dropLast(2)); stems.add(w.dropLast(1)) }
            w.endsWith("s") && !w.endsWith("ss") -> stems.add(w.dropLast(1))
            w.endsWith("ed") && w.length > 4 -> { stems.add(w.dropLast(2)); stems.add(w.dropLast(1)) }
            w.endsWith("ing") && w.length > 5 -> { stems.add(w.dropLast(3)); stems.add(w.dropLast(3) + "e") }
        }
        for (base in listOf(w) + stems) {
            if (base != w) out.add(base)
            out.add(base + "s")
            out.add(base + "ed")
            out.add(base + "ing")
            when {
                base.endsWith("e") -> { out.add(base + "d"); out.add(base.dropLast(1) + "ing") }
                base.endsWith("y") -> { out.add(base.dropLast(1) + "ies"); out.add(base.dropLast(1) + "ied") }
                base.endsWith("s") || base.endsWith("x") || base.endsWith("ch") || base.endsWith("sh") -> out.add(base + "es")
            }
        }
        out.remove(w)
        return out.toList()
    }

    /**
     * Prior (natural log, 0 for the most common word; about -ln of its rank) from which a word is common
     * ([GlideIndex.common], before a second language's penalty): about the 1800 most common words.
     * Rarer ones ("wiki", "hajj", "whorl", "halo") are not offered while a glide is drawn, nor beside a
     * glided word, unless the path fits them clearly best. The person's own words are all common.
     */
    const val COMMON_PRIOR = -7.5f

    /**
     * The least prior of a short word the path has spelt that may show early in a glide (about the 150
     * most common words: "he" -1.4, "we" -2.2, "her" -2.3, not "hr").
     */
    const val EARLY_MIN_PRIOR = -5f

    /**
     * How much likelier (score) the word a path is on its way to must be than the short word it has
     * spelt from its start for the live word to skip the short one early in a glide ([GlideLiveGuess]).
     */
    const val EARLY_BEGIN_LEAD = 2f

    /** How much likelier a word the path is on its way to must be for the word it fits not to show ([headsOn]). */
    const val LIVE_AHEAD = 3.1f

    /**
     * ...or how much more common (prior) it must be, scoring [LIVE_BEGIN_PENALTY] above the word and
     * fitting within [LIVE_GOOD_FIT]: "work" over "worth" (-3.4 against -5.5) but not "help" over "hey"
     * (-3.4 against -4.0), which Gboard shows on the way from e to l.
     */
    const val LIVE_AHEAD_PRIOR = 1.5f

    /** How much better the path must fit another word for a live word not to show ([spellsOther]). */
    const val LIVE_FIT_LEAD = 1.5f

    /**
     * How long (ms) a live word stays up at least before another replaces it, unless that one is what
     * the lift would type ([GlideLiveGuess]): Gboard's live word changes 79 ms apart at the fastest
     * (rec_glide r14c-r17c, about 125 ms typically).
     */
    const val LIVE_MIN_SHOW_MS = 80L

    /**
     * How long (ms) a live word may stay up while the path grows [LIVE_HOLD_KEYS] before the strip takes
     * the path's word now, without [LIVE_SWITCH] ([GlideLiveGuess]), at the next update (at most
     * GlideInput.UPDATE_MS later): 170 + 50 leaves a margin under the 250 ms r19 allows (r18c rec_glide
     * held "we" about 350 ms through w-e-r-t-y-u-i-o and back; Gboard's live word changes about every
     * 125 ms). It is a cap only where a word follows: the finished word, the last stretch, or the word
     * whose first keys the path has spelt. A whole word stays while the finger is on its last key ("work"
     * on k), and any word stays when none of those fits (eval strokes glided in 0.6 and 1.2 s: the
     * longest hold while the path grows a key is 367 ms at the median, 384 at r19-base).
     */
    const val LIVE_HOLD_MS = 170L

    /** How far (key widths) the path must have grown for [LIVE_HOLD_MS] to apply. */
    const val LIVE_HOLD_KEYS = 1f

    /**
     * How long after the touch-down (ms, the stroke's first sample) a glide's first live word comes at the
     * soonest with GlideLiveGuess's cadence (off with Schweizerdeutsch): Gboard's first change comes 105 to
     * 124 ms after the touch (rec_glide r20c and r21c, its literal "hg" or the short word "we"), Frog's
     * r21c 72 to 114.
     */
    const val LIVE_FIRST_MS = 100L

    /**
     * [LIVE_HOLD_MS] with GlideLiveGuess's cadence: a live word up this long on the strip while the path
     * grew [LIVE_HOLD_KEYS] gives way, at the next update, to the path's word then, even one not judged
     * likelier ([LIVE_SWITCH]) or one the path seems to be heading past (GlideLiveGuess's word aside:
     * "worry" on r-t-y after "work", as Gboard's). Gboard's live word changes about every 115 ms while the
     * path grows (rec_glide r21c light world: 124, 240, 349, 462, 578, 725 ms; r20c we 114, WI 245, wit
     * 350, worry 465, work 620).
     */
    const val LIVE_CADENCE_MS = 120L

    /**
     * With GlideLiveGuess's cadence, how long (ms) the live word on the strip stays up at least before a
     * word the lift would not type replaces it: Gboard's changes come 105 to 150 ms apart while the path
     * grows (r21c, the 18 ms of hell to hello aside), so a word decided sooner waits its turn and the
     * newest one decided by then shows (r20c Frog: "hey" 66 ms after "he").
     */
    const val LIVE_CADENCE_GAP_MS = 115L

    /**
     * [LIVE_CADENCE_GAP_MS] for the word lifting now would type: [LIVE_MIN_SHOW_MS] and a 60 Hz frame,
     * since the strip draws a word at the frame after it is handed over, so two such words are drawn
     * 79 ms apart at the least (recording_metrics' LIVE HOLD gate), and the last live word is still the
     * lift's on a quick glide.
     */
    const val LIVE_LIFT_GAP_MS = LIVE_MIN_SHOW_MS + 16L

    /**
     * How well (nats) the path must fit a word whose first keys it has spelt ([reachedGuess]) for it to
     * follow a word that has had its time with GlideLiveGuess's cadence: "work" on t coming back from o
     * towards r (-2.2 at the uinput pace).
     */
    const val LIVE_SPELT_FIT = 2.5f

    /**
     * [LIVE_SPELT_KEYS] with GlideLiveGuess's cadence: a word whose first three keys the path has spelt is
     * still that word with the finger between its third key and the next ("work" on t coming back from o
     * towards r).
     */
    const val LIVE_CADENCE_SPELT_KEYS = 4

    /**
     * r24, GlideLiveGuess's live completion: how much commoner (prior, nats) a common word that goes on
     * from the live word (one ending in a double letter) by at most [LIVE_COMPLETE_LETTERS] letters must
     * be to show in its place while the finger is on the live word's last key: ln 5. The shipped English dictionary has "hello" 5.8 times as
     * common as its 4-letter beginning (1.76 nats), the word the path h-e-l fits at the l-l rest, where
     * Gboard's live word is "hello" (rec_glide r23c light 464 ms, dark 482 ms after the touch).
     */
    const val LIVE_COMPLETE_PRIOR = 1.609f

    /** The most letters a live completion adds to the live word (GlideLiveGuess: "hello" for its 4-letter beginning). */
    const val LIVE_COMPLETE_LETTERS = 2

    /**
     * Retired in r24, kept as history (nothing reads it): how long (ms) after a glide's lift was handled the
     * strip showed the typed word alone in r23, [LONE_MIN_SHOWN_MS] at the least from the strip's first
     * frame with it. r22c counted 33 ms from the handled lift (the alternatives in the trail's last growth's
     * frame, the word never drawn alone), r22d 33 from the strip's first rebuild after it (80/117 ms after
     * the last growth), r23c 60 from the handled lift with the frame's minimum on top (145/137 ms, Gboard's
     * 20/25): a clock, a timer and the wait for the strip's next frame on top of each other. r24 counts
     * frames instead ([GlideLoneWord], [LONE_LATE_MS]).
     */
    const val LONE_WORD_MS = 60L

    /**
     * Retired in r24, kept as history (nothing reads it): r23's least time (ms) a glided word showed alone
     * from the strip's first rebuild after the lift, one 60 Hz frame ([LONE_WORD_MS]).
     */
    const val LONE_MIN_SHOWN_MS = 17L

    /**
     * How late (ms after the handled lift) the strip's first rebuild after a glide's lift may come and still
     * show the typed word alone ([GlideLoneWord.showsAlone]): a 60 Hz frame. A first rebuild this late or
     * later ran after a vsync that went by without it (the main thread busy after the lift), and the
     * alternatives show at once, as Gboard's often do in the frame its text appears in (r23c rec_glide:
     * three slots with the text, +33, with the text, +21 ms). Sooner, the word shows alone in that frame and
     * its alternatives in the next.
     */
    const val LONE_LATE_MS = 17L

    /**
     * The most keys of a word the path may have spelt for the strip to show it as a word whose beginning
     * the path has spelt ([reachedGuess]): "would" on o after w, "work" back on r. Further into a word
     * the whole-word decode and the word's last stretch carry the strip; a word shown that far ahead
     * would come back after a word the path passes the end of ("meeting mein meeting").
     */
    const val LIVE_SPELT_KEYS = 3

    /** How far (nats) below the best score a common word may be to be the live guess. */
    const val LIVE_MARGIN = 6f

    /** How far below its best word the live decode looks (GlideEngine.decodeLive). */
    const val LIVE_DECODE_MARGIN = 8f

    /**
     * How poorly (nats below a perfect fit) the path may fit a common word for it to be the live guess:
     * between two keys a half-drawn path fits no word, and the last guess stays ("hey" until "hell").
     */
    const val LIVE_MIN_FIT = 8f

    /**
     * [LIVE_MIN_FIT] for a glide's first live word ([GlideLiveGuess]): Gboard puts a word up within a
     * frame of the trail, whatever it is ("https" for h-e), so the first word is any common one the
     * start of the path comes near, and the strip is not left empty for 150 ms (the word the path is
     * on its way to, [beginningGuess], usually comes first: "he" for h-e).
     */
    const val LIVE_FIRST_MIN_FIT = 15f

    /**
     * How well the path must fit a rare word for it to be the live guess ([liveGuess]): about as a
     * finished glide fits its word, which half a path also does now and then ("wept" through
     * w-o-r-l-d, at -0.7)...
     */
    const val LIVE_RARE_FIT = 3f

    /** ...so it must also score this far above every common word that fits the path... */
    const val LIVE_RARE_LEAD = 5f

    /** ...and this far above any other word ("wiki" leads "Willi" by 3.6 through w-o-r-l-d). */
    const val LIVE_RARE_CLEAR = 4f

    /** A long rare word fitting less well than [LIVE_RARE_FIT] shows when it leads every word by this much. */
    const val LIVE_CLEAR_LEAD = 6f

    /** How well the path must fit a rare name ("Weldon" fits half of w-o-r-l-d at -0.9)... */
    const val LIVE_NAME_FIT = 1.5f

    /** ...and how far it must lead every common word. */
    const val LIVE_NAME_LEAD = 8f

    /** A common word fitting the path this well (nats) is read as the word the path ends on ([openAtKeys]). */
    const val LIVE_GOOD_FIT = 2f

    /**
     * How much better than the whole-word live word a beginning must score ([beginningGuess]): the path
     * has yet to make it, so it takes a word clearly more likely. Enough for "hell" to stay up on l
     * after h-e (its beginnings stand aside there anyway), little enough for "work" (heading for k) to
     * pass "worry" (ending on y) on the way from r to l. Also how much likelier a much more common
     * beginning must be for the word the path fits not to show ([headsOn], [LIVE_AHEAD_PRIOR]).
     */
    const val LIVE_BEGIN_PENALTY = 1.5f

    /**
     * How much likelier (score, nats) a new live word must be than the one shown
     * for the strip to change to it, so two words the path is about as likely to mean do not take turns.
     */
    const val LIVE_SWITCH = 1f

    /** How much less likely than the new live word a word extending the one shown may be and show instead. */
    const val LIVE_EXTEND = 1f

    /** How far the steady best word's fit may fall from one update to the next ([steadyShows]). */
    const val LIVE_STEADY_DROP = 0.5f

    /** How well the path must fit the steady best word... */
    const val LIVE_STEADY_FIT = 4f

    /** ...or, fitting less well (a long word), how far it must lead every other word. */
    const val LIVE_STEADY_LEAD = 5f

    /**
     * The decoder's bonus for the words the suggestion engine predicts after the previous word, best
     * first: [CONTEXT_BONUS] nats for the likeliest, less for each one after it, so the n-gram's
     * ranking carries over (the engine hands over its order, not its probabilities). Null without any.
     */
    fun contextOf(predictions: List<String>): GestureDecoder.Context? =
        if (predictions.isEmpty()) null else PredictionContext(predictions)

    /** [contextOf]'s context, which keeps the [predictions] it was made from (for [GlideStrokeLog]). */
    class PredictionContext(val predictions: List<String>) : GestureDecoder.Context {
        private val bonus = HashMap<String, Float>(predictions.size * 2)

        init {
            var b = CONTEXT_BONUS
            for (w in predictions) {
                bonus.putIfAbsent(w.lowercase(Locale.ROOT), b)
                b *= CONTEXT_DECAY
            }
        }

        override fun bonus(word: String): Float = bonus[word.lowercase(Locale.ROOT)] ?: 0f
    }

    /** Log-likelihood bonus for the likeliest next word... */
    const val CONTEXT_BONUS = 2f

    /** ...and the factor for each one after it (2, 1.4, 1). */
    const val CONTEXT_DECAY = 0.7f

    private const val CLOSING = ".,!?:;)]}”’»…%&"
    private const val OPENING = "([{“«¿¡&"
    private const val FOLLOWED_BY_SPACE = ".,!?;:…"
}

/** The editor as glide typing uses it; the service adapts its InputConnection, tests a string. */
interface GlideEditor {
    /** Up to [n] characters before the cursor, or null when the editor can't tell. */
    fun textBeforeCursor(n: Int): CharSequence?

    /** Inserts [text] at the cursor, as finished text (no composing span). */
    fun commit(text: String)

    /** Deletes [n] characters before the cursor. */
    fun deleteBeforeCursor(n: Int)
}

/**
 * What the keyboard remembers about the last glide: the word (typed as finished text, as Gboard does,
 * so no composing underline stays behind), its alternatives, and the pending "phantom" space after it.
 * Like LatinIME, the space stays pending through punctuation that is usually followed by a space
 * ("hello" "," "w" gives "hello, w"). A pick from the strip replaces the word and one backspace takes
 * it, both only while it is still right before the cursor. The service asks it what to do with the
 * next input and tells it what happened.
 */
class GlideSession {
    /** The glided word right before the cursor, or null (none, or punctuation has followed it). */
    var word: String? = null
        private set

    /** Other candidates for [word], best first; the strip offers them. */
    var alternatives: List<String> = emptyList()
        private set

    /** Words the person removed from the strip since the glide ([remove]), any case. */
    private var removed: List<String> = emptyList()

    /**
     * What the editor should have right before the cursor for the pending space to still apply: the
     * glided word, then that word plus the punctuation typed after it. Empty when nothing is pending.
     */
    var tail: String = ""
        private set

    /** True while a glided word, or the space pending after it, waits for the next input. */
    val active: Boolean get() = tail.isNotEmpty()

    /**
     * Where the cursor sits right after [tail], as the editor reported it, or [AWAITING] until the
     * editor reports the edit that typed it. The glided word is finished text, so no composing span
     * tells the keyboard the cursor left it: this does ([selectionChanged]).
     */
    private var cursor = AWAITING

    /** A glide typed [word] (with [alternatives], best first, it included or not). */
    fun glided(word: String, alternatives: List<String>) {
        this.word = word
        this.alternatives = alternatives
        removed = emptyList()
        tail = word
        cursor = AWAITING
    }

    /**
     * The editor reported the selection [start]..[end] (no composing text). The first report after
     * the glide (or after an edit of [tail]) is where the cursor now belongs; any later report
     * elsewhere, or a selection, means the cursor moved away: the session ends and this returns true
     * (the strip should drop the glide's alternatives). Without this a backspace or a strip pick could
     * act on the same word typed earlier, wherever the cursor was put next to it.
     */
    fun selectionChanged(start: Int, end: Int): Boolean {
        if (!active) return false
        if (start == end && (cursor == AWAITING || cursor == start)) {
            cursor = start
            return false
        }
        clear()
        return true
    }

    /** Types the glided [word] into [editor] as finished text and remembers it. */
    fun commit(editor: GlideEditor, word: String, alternatives: List<String>) {
        editor.commit(word)
        glided(word, alternatives)
    }

    /**
     * The person removed [word] from the strip (long-press) while it shows this glide's alternatives: it
     * leaves them and stays off the strip until the next glide ([isRemoved]), the history's block being
     * applied on the suggestion worker only later.
     */
    fun remove(word: String) {
        if (this.word == null) return
        alternatives = alternatives.filterNot { it.equals(word, ignoreCase = true) }
        removed = removed + word
    }

    /** Whether the person removed [word] (any case) from the strip since the glide ([remove]). */
    fun isRemoved(word: String): Boolean = removed.any { it.equals(word, ignoreCase = true) }

    /** An alternative from the strip replaced the glided word; it is still glided for the space rules. */
    fun replaced(word: String) {
        if (this.word == null) return
        this.word = word
        tail = word
    }

    /**
     * A strip pick of [replacement] right after the glide: swaps the glided word for it in [editor]
     * when the word is still right before the cursor. Returns false (and forgets the glide) when it
     * isn't, so the pick does nothing to text the person has moved away from.
     */
    fun pick(editor: GlideEditor, replacement: String): Boolean {
        val current = word ?: return false
        if (editor.textBeforeCursor(current.length)?.toString() != current) {
            clear()
            return false
        }
        if (replacement != current) {
            editor.deleteBeforeCursor(current.length)
            editor.commit(replacement)
        }
        replaced(replacement)
        // A replacement of another length moves the cursor; one of the same length may not be reported.
        if (replacement.length != current.length) cursor = AWAITING
        return true
    }

    /**
     * Backspace: when it is the first press right after a glide and the glided word is still right
     * before the cursor, deletes the whole word from [editor] (its leading space stays) and returns
     * true. Ends the session either way.
     */
    fun deleteWord(editor: GlideEditor, repeat: Int): Boolean {
        val current = word
        if (!deletesWholeWord(repeat) || current == null) return false
        if (editor.textBeforeCursor(current.length)?.toString() != current) return false
        editor.deleteBeforeCursor(current.length)
        return true
    }

    /**
     * [text] is about to be typed after the glided word (empty for Space or Enter). Returns true when
     * the pending space goes in first. That ends the session, as does anything else except punctuation
     * usually followed by a space: the glided word is then finished, but the space stays pending for
     * the next word and [text] joins [tail].
     */
    fun beforeTyping(text: String): Boolean {
        if (!active) return false
        if (GlideRules.takesPhantomSpace(text)) {
            clear()
            return true
        }
        if (GlideRules.keepsPhantomSpace(text)) {
            word = null
            alternatives = emptyList()
            tail += text
            cursor = AWAITING
            return false
        }
        clear()
        return false
    }

    /**
     * An emoji is about to go in after the glided word (a strip pick such as the word's own 🌎): it
     * takes the pending space, as on Gboard ("world 🌎"), and ends the session. True when the space
     * goes in first.
     */
    fun beforeEmoji(): Boolean {
        if (!active) return false
        clear()
        return true
    }

    /** Backspace: true when it should take the whole glided word (the first press right after a glide). */
    fun deletesWholeWord(repeat: Int): Boolean {
        val whole = word != null && repeat == 0
        clear()
        return whole
    }

    /** Space, Enter, cursor moves and anything else that ends the word without the phantom space. */
    fun clear() {
        word = null
        alternatives = emptyList()
        removed = emptyList()
        tail = ""
        cursor = AWAITING
    }

    private companion object {
        const val AWAITING = -1
    }
}
