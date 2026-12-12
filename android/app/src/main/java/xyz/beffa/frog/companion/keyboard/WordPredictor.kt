package xyz.beffa.frog.companion.keyboard

import java.util.Locale
import java.util.PriorityQueue
import kotlin.math.exp
import kotlin.math.ln

/** The words before the cursor, as the predictor sees them. Keys are lower-case. */
data class TypingContext(
    /** The word right before the one being typed, or null (after punctuation, at a field start). */
    val previous: String? = null,
    /** The word before [previous], or null. */
    val beforePrevious: String? = null,
    /** True at the start of a sentence: the field start, or after ". ", "! ", "? " or a new line. */
    val sentenceStart: Boolean = false,
    /** The word before [beforePrevious], or null. */
    val third: String? = null,
    /**
     * Which of the words before starts its sentence: 1 = [previous] ("Good |"), 2 = [beforePrevious],
     * 3 = [third]; 0 when none of them is known to.
     */
    val firstOfSentence: Int = 0,
) {
    /** The context of the word after [word], typed in this context and followed by a space. */
    fun then(word: String): TypingContext = TypingContext(
        previous = word,
        beforePrevious = previous,
        third = beforePrevious,
        firstOfSentence = when {
            sentenceStart -> 1
            firstOfSentence in 1..2 -> firstOfSentence + 1
            else -> 0
        },
    )

    /**
     * The word before [previous] as [UserHistory] keys its two-word contexts: [UserHistory.SENTENCE_START]
     * when [previous] starts the sentence, null when unknown.
     */
    val secondWord: String?
        get() = if (firstOfSentence == 1) UserHistory.SENTENCE_START else beforePrevious

    companion object {
        val NONE = TypingContext()
        val START = TypingContext(sentenceStart = true)
    }
}

/**
 * Gboard-style word prediction for one set of languages and one key layout.
 *
 * Each word typed is scored against every dictionary word as P(word | context) x P(typed | word): the
 * language model mixes unigram, bigram and trigram probabilities with the person's own words and word
 * pairs; the error model ([ErrorModel]) prices each slip by key distance. Candidates come from one
 * bounded edit-distance walk over each language's trie, which also yields completions, plus the
 * context's likely next words and the person's own words.
 *
 * With [ownWordsFirst] (the primary language is Schweizerdeutsch, which no dictionary spells) the person's
 * words are the language: a word they typed once is a word, offered and completed before any dictionary
 * word ([putOwnWordsFirst]), which [lexicons] only back up; next words are theirs first ([predictOwnFirst]);
 * and no dictionary word ever replaces what they typed ([ownCorrection]; the language's auto-correction is
 * off by default, and then the keyboard asks for none).
 *
 * Not thread-safe (it reuses its search buffers): [SuggestionEngine] runs it on one worker thread.
 */
class WordPredictor(
    private val lexicons: List<Lexicon>,
    private val history: UserHistory,
    keyLayout: KeyLayout,
    private val ownWordsFirst: Boolean = false,
) : SuggestionEngine.Predictor {
    /** What the strip shows for a word being typed. */
    class Result(
        val typed: String,
        /** Best first, cased like [typed], never [typed] itself. */
        val suggestions: List<String>,
        /** What Space will commit instead of [typed], or null. */
        val autoCorrection: String?,
        /** [typed] is a word as written (dictionary or the person's own). */
        val typedIsValid: Boolean,
        /**
         * The dictionary's emoji for [typed] when it is a word typed right with nothing to correct (Gboard's
         * emoji moment: "pizza", never the typo "helo"), best first; [StripEmoji] picks the one shown.
         */
        val emoji: List<String>,
        /**
         * The word Gboard's emoji moment shows right of the emoji, for a word typed right with nothing to
         * correct: its best common inflection or continuation ("world | 🌍 | worlds", "cat | 😺 | catch"),
         * else [typed] capitalised ("pizza | 🍕 | Pizza"); see [WordPredictor.besideEmoji].
         */
        val besideEmoji: String? = null,
    ) {
        companion object {
            val EMPTY = Result("", emptyList(), null, false, emptyList())
        }
    }

    private val model = ErrorModel(keyLayout, lexicons.flatMap { lex -> (1..lex.alphabetSize).map { lex.charOf(it) } })
    private val modelSize = model.size
    private val lexToModel: Array<IntArray> = Array(lexicons.size) { lx ->
        val lex = lexicons[lx]
        IntArray(lex.alphabetSize + 1) { code -> if (code == 0) 0 else model.indexOf(lex.charOf(code)) }
    }

    /** ln of each language's share of the recent words: English typing keeps German corrections away. */
    private val languageShare = FloatArray(lexicons.size) {
        when {
            lexicons.size == 1 -> 1f
            it == 0 -> 0.6f
            else -> 0.4f / (lexicons.size - 1)
        }
    }

    // Search state, reused across queries -------------------------------------------------------------
    private val typedIdx = IntArray(MAX_TYPED)
    private val insertCost = FloatArray(MAX_TYPED)
    /** Row i: the cost of typed letter i standing for each model char ([ErrorModel.substitution], by its tap when known). */
    private val subCost = FloatArray(MAX_TYPED * model.size)
    private var typedLen = 0
    private val rows = Array(MAX_DEPTH + 2) { FloatArray(MAX_TYPED + 1) }
    private val path = IntArray(MAX_DEPTH + 2)
    private var maxChannel = 0f
    private var completionPrefixMax = 0f
    private val collector = Collector(COLLECT)
    private var langPrior = 0f
    private var searchLex = 0

    // Context, resolved per lexicon and cached while it does not change.
    private var contextKey: TypingContext? = null
    private val contextPrev = IntArray(lexicons.size)
    private val contextBigrams = arrayOfNulls<Lexicon.Followers>(lexicons.size)
    private val contextTrigrams = arrayOfNulls<Lexicon.Followers>(lexicons.size)
    private val contextQuads = arrayOfNulls<Lexicon.Followers>(lexicons.size)
    /** [contextBigrams] holds a version 2 dictionary's sentence starts ([Lexicon.SENTENCE_START]): see [languageModel]. */
    private val contextIsStart = BooleanArray(lexicons.size)

    private val locale: Locale = SuggestionLanguage.byId(lexicons.firstOrNull()?.language.orEmpty())?.locale ?: Locale.ROOT

    val languages: List<String> get() = lexicons.map { it.language }

    /** Tells the language mix which word was just committed. */
    override fun noteCommitted(word: String) {
        if (lexicons.size < 2) return
        val key = UserHistory.keyOf(word)
        var hits = 0
        val hit = BooleanArray(lexicons.size) { lexicons[it].find(key) >= 0 }
        for (h in hit) if (h) hits++
        if (hits == 0 || hits == lexicons.size) return
        for (i in languageShare.indices) {
            languageShare[i] = languageShare[i] * (1 - LANGUAGE_RATE) + (if (hit[i]) LANGUAGE_RATE / hits else 0f)
        }
    }

    // region suggestions

    override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean): Result =
        suggest(typed, context, allowAutoCorrect, null)

    /** [suggest] with where each letter of [typed] was tapped ([TapOffsets]), which prices slips onto nearby keys. */
    override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean, taps: TapOffsets?): Result {
        if (typed.isEmpty()) return Result.EMPTY
        val key = UserHistory.keyOf(typed)
        resolveContext(context)

        val valid = validity(typed, key)
        val candidates = HashMap<String, Candidate>()
        // A lone accented letter ("ë" from a long-press) is completed through its plain letter, never corrected.
        val folded = key.length == 1 && ErrorModel.baseOf(key[0]) != key[0]
        val searchKey = if (folded) ErrorModel.baseOf(key[0]).toString() else key
        if (searchKey.length <= MAX_TYPED && searchKey.none { it.isWhitespace() }) {
            prepareTyped(searchKey, taps?.takeIf { it.size == searchKey.length && !folded })
            for (lx in lexicons.indices) {
                collector.clear()
                searchLexicon(lx)
                collector.drain { word, channel, autoChannel -> offer(candidates, lx, word, channel, autoChannel) }
                offerFollowers(candidates, lx)
            }
            offerHistory(candidates, searchKey)
        }
        if (ownWordsFirst) putOwnWordsFirst(candidates)
        // A rare capitalised entry ("Hel" for "hel") is offered only to someone typing a capital.
        if (typed[0].isLowerCase()) {
            for (c in candidates.values) if (c.rareCapital) c.hidden = true
        }

        val ranked = candidates.values.filter { !it.hidden }.sortedByDescending { it.score }
        val auto = when {
            !allowAutoCorrect || folded -> null
            // Where the person's words are the language, no dictionary word is ever put in for theirs.
            ownWordsFirst -> ownCorrection(typed, key, valid, ranked)
            else -> autoCorrection(typed, key, valid, ranked, context)
        }
        val shown = ArrayList<Pair<String, Float>>(ranked.size + 1)
        // Partway through a word with common completions, the strip completes it: Gboard shows "te | telling |
        // texting" after "you", not the slips "to" and "the" ([SLIP_BEHIND_COMPLETIONS]). Space is unchanged.
        val slipsBehind = !valid.asTyped && !ownWordsFirst && hasCommonCompletions(ranked, key)
        for (c in ranked) {
            // A word typed right is mostly being completed: other words it might be a slip for come later, and
            // a shorter word it extends later still ("he" for "hel", typed past; Gboard shows hel / hell / help).
            c.shownScore = when {
                // Nor is a short non-word a word it types past ("ar" is not "a"), as for Space ([shortCorrection]).
                // With completions to show, a word it types past stays behind the slips too ("you hee": not "he").
                !valid.asTyped -> when {
                    typedPast(c.key, key) -> c.score - TYPED_PAST - if (slipsBehind) SLIP_BEHIND_COMPLETIONS else 0f
                    slipsBehind && !completes(c, key) -> c.score - SLIP_BEHIND_COMPLETIONS
                    else -> c.score
                }
                startsWithFolded(c.key, key) -> c.score
                startsWithFolded(key, c.key) -> c.score - VALID_TYPED_CORRECTION - TYPED_PAST
                else -> c.score - VALID_TYPED_CORRECTION
            }
            shown.add(TextRules.matchCase(c.display, typed, locale) to c.shownScore)
        }
        shown.sortByDescending { it.second }
        val suggestions = ArrayList<String>(MAX_SUGGESTIONS)
        if (auto != null) suggestions.add(auto)
        for ((word, _) in shown) {
            if (suggestions.size >= MAX_SUGGESTIONS) break
            // Like Gboard, no slot repeats the typed word or another slot in another case: a word typed right
            // ("helo" kept) is never offered again capitalised ("Helo"). A word only its case is off for
            // ("monday") keeps its casing ("Monday") as the correction. The one capital Gboard shows is the
            // one beside the emoji ([besideEmoji]).
            if (word == typed || (valid.asTyped && word.equals(typed, ignoreCase = true))) continue
            if (suggestions.any { it.equals(word, ignoreCase = true) }) continue
            suggestions.add(word)
        }
        // An entry in capitals ("WOR") is never the centre word for lower-case typing ("wor" -> "work").
        if (typed.count { it.isUpperCase() } < 2 && suggestions.isNotEmpty() && isAllCaps(suggestions[0])) {
            val first = suggestions.indexOfFirst { !isAllCaps(it) }
            if (first > 0) suggestions.add(0, suggestions.removeAt(first))
        }
        // Like Gboard 15, emoji only for a word typed right that Space keeps ("pizza"): none for a typo or
        // a pending correction ("helo"), nor for a word that is neither ("th"), nor for one only a mood or
        // greeting ties an emoji to ("yo", "bro": [typedEmoji]).
        val emoji = if (valid.asTyped && auto == null) typedEmoji(key) else emptyList()
        // Also without a dictionary emoji: the strip may still find the word's smiley face ([StripEmoji]).
        val beside = if (valid.asTyped && auto == null) besideEmoji(typed, key, ranked.sortedByDescending { it.shownScore }) else null
        return Result(typed, suggestions, auto, valid.asTyped, emoji, beside)
    }

    /**
     * [Result.besideEmoji], from the candidates [byShown] best first and under the strip's own rule: the
     * typed word's best common inflection or short extension ("worlds", "catch"), else its best common
     * continuation, else its capital when it is a word often written as a name ([offersCapital]: "pizza | 🍕 |
     * Pizza", "pizzas" being rare), else its best rarer inflection ("ice | 🍦 | iced"), else the best other
     * dictionary word ("hello | 🤗 | help": the dictionary lacks Gboard's "hellos"), never a word of the
     * person's own no dictionary knows ("helo" kept as typed). The possessive ("world's") is the typed word
     * again, like its capital, so it is passed over.
     */
    private fun besideEmoji(typed: String, key: String, byShown: List<Candidate>): String? {
        var continuation: Candidate? = null
        var inflection: Candidate? = null
        var other: Candidate? = null
        for (c in byShown) {
            if (c.key == key || isPossessiveOf(c.key, key)) continue
            if (continuesCommonly(c, key)) {
                if (c.key.length - key.length <= BESIDE_MAX_EXTRA) return TextRules.matchCase(c.display, typed, locale)
                if (continuation == null) continuation = c
            } else if (continues(c, key) && c.key.length - key.length <= BESIDE_MAX_EXTRA) {
                if (inflection == null) inflection = c
            } else if (other == null && !c.own && !isAllCaps(c.display)) {
                other = c
            }
        }
        val pick = continuation ?: if (typed.length > 1 && typed[0].isLowerCase() && offersCapital(key)) {
            return typed.replaceFirstChar { it.titlecase(locale) }
        } else {
            inflection ?: other ?: return null
        }
        return TextRules.matchCase(pick.display, typed, locale)
    }

    /**
     * Whether the capital of the typed [key] is worth the slot beside the emoji, as Gboard's "Pizza" and never
     * its "Hello": a word every dictionary that knows it finds rarer than [CAPITAL_TWIN_COST] ("pizza" 10.2)
     * is often a name ("Pizza Hut"), while a commoner one ("hello" 8.5) is written with a capital almost only
     * where a sentence starts. A rare word ([RARE_CAPITAL_COST], "hel") never is.
     */
    private fun offersCapital(key: String): Boolean {
        var best = Float.MAX_VALUE
        for (lex in lexicons) {
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) {
                if (lex.isOffensive(w)) return false
                best = minOf(best, lex.cost(w))
            }
        }
        return best in CAPITAL_TWIN_COST..RARE_CAPITAL_COST
    }

    /**
     * [c] continues the typed [key] ("help" for "he"), or spells it with an apostrophe ("he'll" for "hell",
     * "we're" for "were"), and is a common word ([Candidate.common]) the strip may show for lower-case
     * typing: a word the typed word's capital must not push out of the slot beside the emoji. A name ("Iceland" for
     * "ice", "Andrew" for "and") is neither a completion nor an inflection of the typed word, so it is not one.
     */
    private fun continuesCommonly(c: Candidate, key: String): Boolean {
        if (!c.common || c.hidden || c.key == key || c.display[0].isUpperCase()) return false
        if (c.key.length > key.length && startsWithFolded(c.key, key)) return true
        return '\'' in c.key && startsWithFolded(c.key.replace("'", ""), key)
    }

    /**
     * [c] is a lower-case word that continues the typed [key], however rare ("iced" for "ice"): what the slot
     * beside the emoji shows when no common one does and the capital is not offered ([besideEmoji]).
     */
    private fun continues(c: Candidate, key: String): Boolean =
        !c.hidden && c.display[0].isLowerCase() && c.key.length > key.length && startsWithFolded(c.key, key)

    /** "world's" for "world": the possessive (or "'s" contraction) of the typed word; both are keys. */
    private fun isPossessiveOf(word: String, key: String): Boolean =
        word.length == key.length + 2 && word[key.length] == '\'' && word[key.length + 1] == 's'

    /** "NASA", "TV's", "PCs": an entry written in capitals, which only typed capitals ask for. */
    private fun isAllCaps(word: String): Boolean {
        var capitals = 0
        for (i in word.indices) {
            val ch = word[i]
            if (ch == '\'' || ch == '’') break
            if (!ch.isLetter()) continue
            if (ch.isUpperCase()) capitals++
            else if (ch != 's' || i != word.length - 1 || capitals < 2) return false
        }
        return capitals >= 2
    }

    /**
     * Whether [typed] is a word as written ([validIn] per language), and the casing it should have when
     * only its case is off ("monday" -> "Monday").
     */
    private class Validity(val asTyped: Boolean, val validIn: BooleanArray, val caseCorrection: String?)

    private fun validity(typed: String, key: String): Validity {
        var caseFix: String? = null
        var caseFixCost = Float.MAX_VALUE
        val validIn = BooleanArray(lexicons.size)
        for (lx in lexicons.indices) {
            val lex = lexicons[lx]
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) {
                val display = lex.display(w)
                if (acceptsCase(display, typed, lex.isLowerCase(w))) {
                    validIn[lx] = true
                    break
                }
                // "hel" is not fixed to "Hel": only a common name gets its capital without one typed.
                if (typed[0].isLowerCase() && isRareCapital(lex, w, display)) continue
                val cost = lex.cost(w) - ln(languageShare[lx])
                if (cost < caseFixCost) {
                    caseFixCost = cost
                    caseFix = display
                }
            }
        }
        val mine = history.word(key)
        // A word of the person's own is one from its first use where their words are the language.
        val mineValid = mine != null && mine.count >= (if (ownWordsFirst) 1 else UserHistory.EXPLICIT) &&
            acceptsCase(mine.display, typed, mine.display == key)
        val asTyped = mineValid || validIn.any { it }
        if (!asTyped && mine != null && mine.count >= UserHistory.EXPLICIT) caseFix = mine.display
        return Validity(asTyped, validIn, if (asTyped) null else caseFix)
    }

    /** [word] starts with [prefix], ignoring accents: "schön" continues "schon". */
    private fun startsWithFolded(word: String, prefix: String): Boolean {
        if (word.length < prefix.length) return false
        for (i in prefix.indices) {
            val a = word[i]
            val b = prefix[i]
            if (a != b && ErrorModel.baseOf(a) != ErrorModel.baseOf(b)) return false
        }
        return true
    }

    private fun acceptsCase(display: String, typed: String, lowerCaseEntry: Boolean): Boolean =
        display == typed || lowerCaseEntry ||
            (typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() }) ||
            typed == display.replaceFirstChar { it.titlecase(locale) }

    private fun autoCorrection(typed: String, key: String, valid: Validity, ranked: List<Candidate>, context: TypingContext): String? {
        if (typed.any { it.isDigit() } || typed.count { it.isUpperCase() } >= 2) return null
        // A word the person kept as typed ("helo" left in a field, a correction undone) stays, as on Gboard.
        if (history.isKept(key)) return null
        // Forced corrections ("im" -> "I'm"), unless the person keeps the word, the context expects it
        // ("feel ill") or it is a word of a language they are typing in more ("i" in Italian).
        for (lx in lexicons.indices) {
            val target = lexicons[lx].whitelisted(key) ?: continue
            if (valid.asTyped) {
                // A word is forced only into the contraction it spells without the apostrophe ("ill" ->
                // "I'll"), never into one with more letters ("hel" -> "he'll"; it mostly starts "hello").
                if (UserHistory.keyOf(target).replace("'", "") != key) break
                if (history.count(typed) >= UserHistory.EXPLICIT || followsContext(lx, key)) break
                if (lexicons.indices.any { it != lx && valid.validIn[it] && languageShare[it] >= languageShare[lx] }) break
            }
            return TextRules.matchCase(target, typed, locale)
        }
        if (valid.asTyped) return contractionInContext(typed, key, context) ?: completionInContext(typed, key, ranked, context)
        // Typed with at most one capital (checked above), so a word in capitals is never the correction: when
        // one is the best ("usa" -> "USA"), the word stays as typed rather than going to the next ("us").
        valid.caseCorrection?.let { return if (isAllCaps(it)) null else TextRules.matchCase(it, typed, locale) }
        if (typed.length > MAX_TYPED) return null
        val floor = OOV_BASE - OOV_PER_CHAR * typed.length
        val best = if (typed.length in 2..SHORT_WORD) {
            shortCorrection(key, ranked, floor)
        } else {
            val limit = autoChannelLimit(typed.length)
            var best: Candidate? = null
            for (c in ranked) {
                if (c.autoChannel > limit || c.blocked || !mayAddApostrophe(c, key)) continue
                val s = c.lm - c.autoChannel
                if (s >= floor && (best == null || s > best.lm - best.autoChannel)) best = c
            }
            best
        }
        val word = best?.display?.takeUnless(::isAllCaps) ?: return null
        return TextRules.matchCase(word, typed, locale).takeIf { it != typed }
    }

    /**
     * [ownWordsFirst] with auto-correction on for the language (it is off by default): a non-word of at least
     * [OWN_CORRECTION_MIN] letters, neither the person's nor a dictionary's, becomes the word of theirs,
     * used at least [UserHistory.EXPLICIT] times, it is most likely a slip for, picked as [autoCorrection]
     * picks one. Never a dictionary word, and never for a shorter word: in a dialect written as it is spoken
     * a short unknown word is more often a new spelling than a slip.
     */
    private fun ownCorrection(typed: String, key: String, valid: Validity, ranked: List<Candidate>): String? {
        if (valid.asTyped || typed.length !in OWN_CORRECTION_MIN..MAX_TYPED) return null
        if (typed.any { it.isDigit() } || typed.count { it.isUpperCase() } >= 2 || history.isKept(key)) return null
        val limit = autoChannelLimit(typed.length)
        val floor = OOV_BASE - OOV_PER_CHAR * typed.length
        var best: Candidate? = null
        for (c in ranked) {
            if (!c.own || c.autoChannel > limit || history.count(c.key) < UserHistory.EXPLICIT) continue
            val s = c.lm - c.autoChannel
            if (s >= floor && (best == null || s > best.lm - best.autoChannel)) best = c
        }
        val word = best?.display ?: return null
        return TextRules.matchCase(word, typed, locale).takeIf { it != typed }
    }

    /**
     * The correction for a short non-word ([SHORT_WORD] letters: "tk", "kf", "uou"), by margin. Such a word is
     * nearly always a slip, but so many words are a slip away from it that the slip's cost alone cannot pick
     * one. So it is corrected to a word one slip onto a touching key away ([SHORT_SLIP]), on any letter, the
     * first one too ("uou" -> "you", "kf" -> "of"; [ErrorModel.FIRST_LETTER] does not count here), only when
     * that word is clearly likelier in its context than every other such word ([SHORT_MARGIN]: "did uou" ->
     * "you", "sound kf" -> "of", "gender lr" -> "or") and not far less likely than the letters meant as typed
     * ([SHORT_LITERAL_SLACK]). A valid word never comes here.
     *
     * Chat forms are letters left out, not slips: a short non-word never becomes a shorter word ("aw" is not
     * "a", "ik" not "I", "hby" not "by"), and a 2-letter one changes one letter only ([isOneLetterOff]: "ew"
     * is not "we").
     */
    private fun shortCorrection(key: String, ranked: List<Candidate>, floor: Float): Candidate? {
        var best: Candidate? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var second = Float.NEGATIVE_INFINITY
        val first = ErrorModel.baseOf(key[0])
        for (c in ranked) {
            if (c.blocked || !mayAddApostrophe(c, key)) continue
            if (letterCount(c.key) < key.length || (key.length == 2 && !isOneLetterOff(c.key, key))) continue
            val slip = c.autoChannel - if (ErrorModel.baseOf(c.key[0]) != first) ErrorModel.FIRST_LETTER else 0f
            if (slip > SHORT_SLIP) continue
            val s = c.lm - slip
            if (s > bestScore) {
                second = bestScore
                bestScore = s
                best = c
            } else if (s > second) {
                second = s
            }
        }
        if (bestScore < floor - SHORT_LITERAL_SLACK || bestScore - second < SHORT_MARGIN) return null
        return contextCompletion(key, ranked, bestScore) ?: best
    }

    /**
     * A word the word before predicts ([followsContext]) that the typed short non-word starts, when every
     * slip Space could commit for it is far less likely there: "how ar" -> "are", never "at" ("how are"
     * P 0.06, "how at" not in the corpus). It is scored as Space scores any completion ([AUTO_COMPLETION_BASE]
     * plus [AUTO_COMPLETION_PER_CHAR] a letter) and must beat [slipScore], the best slip's, by [SHORT_MARGIN],
     * as a slip has to beat the next one. Without a word before, the letters keep their meaning, and so they
     * do when no slip is clearly likelier than the others: then the letters are no clear slip, and a two-letter
     * fragment completed on Space would be a guess ("you ne" -> "need", "on my ne" -> "nerves").
     * The strip ranks the context's completion first either way ("how ar": are, area, around).
     */
    private fun contextCompletion(key: String, ranked: List<Candidate>, slipScore: Float): Candidate? {
        var best: Candidate? = null
        var bestScore = slipScore + SHORT_MARGIN
        for (c in ranked) {
            if (c.blocked || c.key.length <= key.length || !startsWithFolded(c.key, key) || !mayAddApostrophe(c, key)) continue
            val s = c.lm - AUTO_COMPLETION_BASE - AUTO_COMPLETION_PER_CHAR * (letterCount(c.key) - key.length)
            // Looked up only for a completion that would win, not for every word offered.
            if (s > bestScore && followsContext(c.key)) {
                bestScore = s
                best = c
            }
        }
        return best
    }

    /** [word] is shorter than the short non-word [key], which starts with it: "a" for "ar", typed past. */
    private fun typedPast(word: String, key: String): Boolean =
        key.length <= SHORT_WORD && word.length < key.length && startsWithFolded(key, word)

    /**
     * At least [MIN_SHOWN_COMPLETIONS] of the [ranked] candidates are common lower-case words that continue the
     * typed non-word [key] ("tell", "team" for "te"), so the strip has completions to show before slips.
     */
    private fun hasCommonCompletions(ranked: List<Candidate>, key: String): Boolean {
        var n = 0
        for (c in ranked) {
            if (!c.common || c.hidden || c.key.length <= key.length || !c.display[0].isLowerCase()) continue
            if (!startsWithFolded(c.key, key) || isAllCaps(c.display)) continue
            if (++n >= MIN_SHOWN_COMPLETIONS) return true
        }
        return false
    }

    /**
     * [c] completes the typed [key] ("telling" for "te"), is it in another case ("Monday" for "monday") or is
     * it with an apostrophe ("don't" for "dont"): not a slip for another word.
     */
    private fun completes(c: Candidate, key: String): Boolean {
        if (startsWithFolded(c.key, key)) return true
        if ('\'' !in c.key) return false
        var i = 0
        for (ch in c.key) {
            if (ch == '\'') continue
            if (i == key.length) return true
            if (ch != key[i] && ErrorModel.baseOf(ch) != ErrorModel.baseOf(key[i])) return false
            i++
        }
        return i == key.length
    }

    /** [key]'s letters, not counting apostrophes. */
    private fun letterCount(key: String): Int = key.length - key.count { it == '\'' }

    /** [word] is [key] with at most one letter changed, accents aside ("ro" -> "to", "tu" -> "tú"; not "ew" -> "we"). */
    private fun isOneLetterOff(word: String, key: String): Boolean {
        if (word.length != key.length) return false
        var off = 0
        for (i in key.indices) if (ErrorModel.baseOf(word[i]) != ErrorModel.baseOf(key[i])) off++
        return off <= 1
    }

    /**
     * "hel" is more likely the start of "hello" than "he'll": a short word gets an apostrophe only from the
     * whitelist ("im" -> "I'm") or when the apostrophe is all it lacks ("ive" -> "I've").
     */
    private fun mayAddApostrophe(c: Candidate, key: String): Boolean =
        key.length > SHORT_NO_APOSTROPHE || '\'' !in c.key || '\'' in key || c.key.replace("'", "") == key

    /**
     * A valid word the words before it make a contraction, as Gboard: "I think its fine" -> "it's", but
     * "its" at a field start or in "wagged its tail" stays. Unless the person keeps the word as typed right
     * after that word (an undone correction counts twice); writing the possessive elsewhere does not count.
     */
    private fun contractionInContext(typed: String, key: String, context: TypingContext): String? {
        val (target, after) = CONTRACTIONS_IN_CONTEXT[key] ?: return null
        val previous = context.previous ?: return null
        val trigger = UserHistory.keyOf(previous)
        if (trigger !in after.words || lexicons.none { it.language == "en" }) return null
        // "the company said its", "make sure its battery": a possessive unless a person thinks or says it.
        val subject = context.beforePrevious?.let(UserHistory::keyOf)
        if (trigger in after.needSubject && subject !in SUBJECT_PRONOUNS) return null
        if (subject != null && subject in after.notAfter) return null
        if (history.pairCount(previous, typed) >= UserHistory.EXPLICIT) return null
        return TextRules.matchCase(target, typed, locale)
    }

    /**
     * A short valid word ([SHORT_WORD] letters) the word before rules out, completed on Space to the word it
     * predicts there, as Gboard: "how are yo" -> "you" ("yo | **you** | your"). Only when no dictionary lists
     * the typed word after the word before (nor after the two before), one that starts with it is listed
     * there, and that completion, scored as [contextCompletion] scores one, beats every other completion and
     * the typed word itself by [SHORT_MARGIN]: "i am so", "he is", "the cat" stay. Nor for a common word
     * ([isCommon]): the corpus misses "sell you", "is no", "ever eat", which Hex's clean sentences hold, so
     * only a rare word ("yo", slang or a fragment) is taken for the start of another. The completion adds one
     * letter and is the word the context predicts first ([isTopFollower]): "how are" -> you, but "my sis",
     * "a lit", "hey yo", "how are bot", "what kin" stay, as a person typing those words means them (a sweep
     * of every rare 2-3 letter word over everyday contexts found those without the two rules). Never at a
     * field start, for a word typed with a capital, a name or a word the blocklist or the person blocks, nor
     * for a word the person typed before ([UserHistory.EXPLICIT]; one kept as typed never gets here).
     */
    private fun completionInContext(typed: String, key: String, ranked: List<Candidate>, context: TypingContext): String? {
        if (context.previous == null || key.length !in 2..SHORT_WORD || typed.any { !it.isLowerCase() }) return null
        if (history.count(typed) >= UserHistory.EXPLICIT || history.isBlocked(key) || isNameOrBlocked(key)) return null
        if (isCommon(key) || followsContext(key)) return null
        var typedLm = Float.NEGATIVE_INFINITY
        var best: Candidate? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var second = Float.NEGATIVE_INFINITY
        for (c in ranked) {
            if (c.key == key) typedLm = maxOf(typedLm, c.lm)
            if (c.key.length <= key.length || !startsWithFolded(c.key, key)) continue
            // Every completion competes; only a plain lower-case word may win ("you're" is not "yo"'s).
            val s = c.lm - AUTO_COMPLETION_BASE - AUTO_COMPLETION_PER_CHAR * (letterCount(c.key) - key.length)
            val eligible = !c.blocked && !c.own && c.display[0].isLowerCase() && mayAddApostrophe(c, key)
            if (eligible && s > bestScore) {
                second = maxOf(second, bestScore)
                bestScore = s
                best = c
            } else {
                second = maxOf(second, s)
            }
        }
        val target = best ?: return null
        if (typedLm == Float.NEGATIVE_INFINITY || bestScore - maxOf(second, typedLm) < SHORT_MARGIN) return null
        if (letterCount(target.key) != key.length + 1 || !isTopFollower(target.key) || isNameOrBlocked(target.key)) return null
        return TextRules.matchCase(target.display, typed, locale)
    }

    /**
     * Word [key] is the one the context predicts first: in the longest list of words after the word before
     * (with the one before it, else alone) that has it, of the first dictionary that lists it after them, no
     * other word a prediction may show ([predictable]) costs less ("how are" -> you; "are" -> not both).
     */
    private fun isTopFollower(key: String): Boolean {
        for (lx in lexicons.indices) {
            if (contextPrev[lx] < 0) continue
            val lex = lexicons[lx]
            val first = lex.find(key)
            if (first < 0) continue
            val end = lex.sameKeyEnd(first)
            for (list in arrayOf(contextTrigrams[lx], contextBigrams[lx])) {
                if (list == null) continue
                var cost = Float.POSITIVE_INFINITY
                for (w in first until end) list.costOf(w).let { if (!it.isNaN() && it < cost) cost = it }
                if (cost == Float.POSITIVE_INFINITY) continue
                for (i in 0 until list.count) {
                    val w = list.word(i)
                    if (list.cost(i) < cost && w !in first until end && predictable(lex, w)) return false
                }
                return true
            }
        }
        return false
    }

    /** Some dictionary finds [key] a common word ([COMMON_COST]: "you", "any", "no", "eat"; not "yo"). */
    private fun isCommon(key: String): Boolean {
        for (lex in lexicons) {
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) if (lex.cost(w) <= COMMON_COST) return true
        }
        return false
    }

    /** Some dictionary marks [key] as a name, or the blocklist marks it. */
    private fun isNameOrBlocked(key: String): Boolean {
        for (lex in lexicons) {
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) if (lex.isName(w) || lex.isOffensive(w)) return true
        }
        return false
    }

    private fun followsContext(lx: Int, key: String): Boolean {
        val followers = contextBigrams[lx] ?: return false
        if (contextPrev[lx] < 0) return false
        return costOf(followers, lexicons[lx].find(key)) != null
    }

    /** A dictionary lists word [key] after the word before (alone or with the one before it). */
    private fun followsContext(key: String): Boolean {
        for (lx in lexicons.indices) {
            if (contextPrev[lx] < 0) continue
            val lex = lexicons[lx]
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) {
                if (contextBigrams[lx]?.let { costOf(it, w) } != null || contextTrigrams[lx]?.let { costOf(it, w) } != null) return true
            }
        }
        return false
    }

    /** The most a slip may cost for Space to correct a non-word of [length] letters; [shortCorrection] decides at 2 and 3. */
    private fun autoChannelLimit(length: Int): Float = when {
        length <= 1 -> 0.6f
        length == 4 -> 3.5f
        length <= 7 -> 5.0f
        else -> 6.5f
    }

    private fun prepareTyped(key: String, taps: TapOffsets?) {
        typedLen = key.length
        for (i in 0 until typedLen) typedIdx[i] = model.indexOf(key[i])
        val n = model.size
        for (i in 0 until typedLen) {
            val t = typedIdx[i]
            val row = i * n
            if (taps != null && taps.known(i)) {
                for (c in 0 until n) subCost[row + c] = model.substitution(t, c, taps.dx(i), taps.dy(i))
            } else {
                for (c in 0 until n) subCost[row + c] = model.substitution(t, c)
            }
        }
        for (i in 0 until typedLen) insertCost[i] = model.insertion(typedIdx, typedLen, i)
        maxChannel = when {
            // Wide enough for one slip onto a touching key, on the first letter too ([shortCorrection]).
            typedLen <= 2 -> SHORT_SLIP + ErrorModel.FIRST_LETTER
            typedLen <= 4 -> 5.0f
            typedLen <= 7 -> 6.5f
            else -> 7.5f
        }
        completionPrefixMax = when {
            typedLen <= 2 -> 0.6f
            typedLen == 3 -> 3.0f
            else -> 4.0f
        }
    }

    private fun searchLexicon(lx: Int) {
        searchLex = lx
        langPrior = ln(languageShare[lx])
        val row0 = rows[0]
        row0[0] = 0f
        for (i in 1..typedLen) row0[i] = row0[i - 1] + insertCost[i - 1]
        visitChildren(lexicons[lx], lexToModel[lx], 0, 0, lexicons[lx].size)
    }

    private fun visitChildren(lex: Lexicon, map: IntArray, node: Int, depth: Int, end: Int) {
        var t = lex.nodeStart[node]
        while (t < end && lex.keyLength(t) == depth) t++
        if (t >= end) return
        var child = node + 1
        while (child != -1) {
            val next = lex.nodeNext[child]
            visit(lex, map, child, depth + 1, if (next != -1) lex.nodeStart[next] else end)
            child = next
        }
    }

    /** One step of the edit-distance walk: row [d] aligns the typed word with the trie path to [node]. */
    private fun visit(lex: Lexicon, map: IntArray, node: Int, d: Int, end: Int) {
        val c = map[lex.nodeCode[node].toInt() and 0xFF]
        path[d] = c
        val pc = if (d >= 2) path[d - 1] else 0
        val prev = rows[d - 1]
        val cur = rows[d]
        val n = typedLen
        val omit = model.omission(c, pc)
        cur[0] = prev[0] + omit + if (d == 1) ErrorModel.FIRST_LETTER else 0f
        var rowMin = cur[0]
        val digraphFirst = model.digraphFirst(c)
        for (i in 1..n) {
            val t = typedIdx[i - 1]
            var v = prev[i - 1] + subCost[(i - 1) * modelSize + c]
            if (d == 1 && i == 1 && t != c) v += ErrorModel.FIRST_LETTER
            val o = prev[i] + omit
            if (o < v) v = o
            val ins = cur[i - 1] + insertCost[i - 1]
            if (ins < v) v = ins
            if (i >= 2 && d >= 2 && t == pc && typedIdx[i - 2] == c && t != c) {
                val tr = rows[d - 2][i - 2] + ErrorModel.TRANSPOSITION
                if (tr < v) v = tr
            }
            if (digraphFirst != 0 && i >= 2 && typedIdx[i - 2] == digraphFirst && t == model.digraphSecond(c)) {
                val dg = prev[i - 2] + model.digraph(c)
                if (dg < v) v = dg
            }
            cur[i] = v
            if (v < rowMin) rowMin = v
        }
        val channel = cur[n]
        if (channel <= maxChannel) {
            var w = lex.nodeStart[node]
            while (w < end && lex.keyLength(w) == d) {
                collector.offer(w, channel, channel, langPrior - lex.cost(w) - channel)
                w++
            }
        }
        if (channel <= completionPrefixMax) scanCompletions(lex, node, d, end, channel)
        if (rowMin > maxChannel || d >= MAX_DEPTH) return
        visitChildren(lex, map, node, d, end)
    }

    /** Offers the longer words under [node] as completions of a typed word that ends here. */
    private fun scanCompletions(lex: Lexicon, node: Int, d: Int, end: Int, prefixCost: Float) {
        val autoAllowed = typedLen >= AUTO_COMPLETION_MIN
        val apostrophe = lex.codeOf('\'')
        var w = lex.nodeStart[node]
        while (w < end) {
            val rest = lex.keyLength(w) - d
            if (rest > 0) {
                val channel = prefixCost + COMPLETION_PER_CHAR * lettersAfter(lex, w, d, rest, apostrophe)
                val prelim = langPrior - lex.cost(w) - channel
                if (prelim > collector.threshold) {
                    val auto = if (autoAllowed) prefixCost + AUTO_COMPLETION_BASE + AUTO_COMPLETION_PER_CHAR * rest else NO_AUTO
                    collector.offer(w, channel, auto, prelim)
                }
            }
            w++
        }
    }

    /**
     * The [rest] key chars of word [w] after the first [d], not counting apostrophes ([apostrophe] is the code
     * of "'"): nobody types one, so "that's" is three letters on from "th", like "thats" ([COMPLETION_PER_CHAR]).
     */
    private fun lettersAfter(lex: Lexicon, w: Int, d: Int, rest: Int, apostrophe: Int): Int {
        if (apostrophe == 0) return rest
        var letters = rest
        for (i in d until d + rest) if (lex.keyCode(w, i) == apostrophe) letters--
        return letters
    }

    /** The context's likely next words that fit what was typed ("how are y" -> "you"). */
    private fun offerFollowers(candidates: HashMap<String, Candidate>, lx: Int) {
        val lex = lexicons[lx]
        for (list in arrayOf(contextTrigrams[lx], contextBigrams[lx])) {
            if (list == null) continue
            for (i in 0 until list.count) {
                val w = list.word(i)
                val (channel, auto) = channelTo(lex.key(w))
                if (channel <= maxChannel) offer(candidates, lx, w, channel, auto)
            }
        }
    }

    /** The person's own words that fit what was typed, including words no dictionary has. */
    private fun offerHistory(candidates: HashMap<String, Candidate>, key: String) {
        val first = key[0]
        history.forEachWord { wordKey, word ->
            if (word.count < 1 || wordKey.length + 2 < key.length) return@forEachWord
            if (wordKey[0] != first && !model.isNeighbour(model.indexOf(wordKey[0]), model.indexOf(first))) return@forEachWord
            if (candidates.containsKey(wordKey)) return@forEachWord
            // A word kept as typed once ("helo" left in a field) is offered typed in full, never as the
            // completion of a shorter word ("hel"), until it is typed in full again; where the person's words
            // are the language, it is one of them from its first use.
            if (!ownWordsFirst && oneUse(word) && wordKey.length > key.length && history.isKept(wordKey)) return@forEachWord
            val (channel, auto) = channelTo(wordKey)
            if (channel > maxChannel) return@forEachWord
            // Words a dictionary knows are scored through it; this adds only the person's own words.
            var inLexicon = false
            for (lx in lexicons.indices) {
                val w = lexicons[lx].find(wordKey)
                if (w >= 0) {
                    inLexicon = true
                    offer(candidates, lx, w, channel, auto)
                }
            }
            if (!inLexicon && word.count >= 1) {
                val c = Candidate(word.display, wordKey)
                c.channel = channel
                // Used once, a word no dictionary knows is the person's at most by chance (a typo left in place,
                // "helo"): never what Space commits instead of another word, and ranked as a rare word, so it
                // does not complete "hel" before "hello" ([oneUse]). Used more, it is as likely as a common
                // dictionary word they used as often ([OWN_WORD_COST], [learnedBoost]), and likelier after the
                // words they wrote it after.
                val once = oneUse(word)
                c.autoChannel = if (once) NO_AUTO else auto
                c.lm = if (once) ONE_USE_LM else ln(withPair(exp(-OWN_WORD_COST) * learnedBoost(wordKey), wordKey))
                c.score = c.lm - channel
                c.common = word.count >= UserHistory.EXPLICIT
                c.own = true
                candidates[wordKey] = c
            }
        }
    }

    /** A word of the person's no dictionary knows that they used fewer than [UserHistory.EXPLICIT] times. */
    private fun oneUse(word: UserHistory.Word): Boolean = word.count < UserHistory.EXPLICIT

    /**
     * [ownWordsFirst]: every candidate the person has typed, once is enough, becomes theirs: shown as they
     * write it, ranked by how often they wrote it and wrote it after the word before ([ownLanguageModel]),
     * and ahead of every dictionary word ([OWN_WORDS_FIRST]), which only fills the slots their words leave.
     * Its slip from what was typed still counts, so among their words those that continue the letters lead.
     */
    private fun putOwnWordsFirst(candidates: Map<String, Candidate>) {
        for (c in candidates.values) {
            val mine = history.word(c.key) ?: continue
            c.own = true
            c.common = true
            c.rareCapital = false
            c.display = mine.display
            c.lm = ownLanguageModel(c.key, mine)
            c.score = c.lm - c.channel + OWN_WORDS_FIRST
        }
    }

    /** ln P(the person's word [key] | the word before), from their own counts alone ([withPair]). */
    private fun ownLanguageModel(key: String, mine: UserHistory.Word): Float =
        ln(withPair(mine.count / (history.total + 1f), key))

    /** Channel cost of typing the current word for [key], as a whole word and as a completion. */
    private fun channelTo(key: String): Pair<Float, Float> {
        val n = typedLen
        if (key.length > MAX_DEPTH) return NO_AUTO to NO_AUTO
        val row0 = rows[0]
        row0[0] = 0f
        for (i in 1..n) row0[i] = row0[i - 1] + insertCost[i - 1]
        var completion = NO_AUTO
        var completionAuto = NO_AUTO
        for (d in 1..key.length) {
            val c = model.indexOf(key[d - 1])
            path[d] = c
            val pc = if (d >= 2) path[d - 1] else 0
            val prev = rows[d - 1]
            val cur = rows[d]
            val omit = model.omission(c, pc)
            cur[0] = prev[0] + omit + if (d == 1) ErrorModel.FIRST_LETTER else 0f
            val digraphFirst = model.digraphFirst(c)
            for (i in 1..n) {
                val t = typedIdx[i - 1]
                var v = prev[i - 1] + subCost[(i - 1) * modelSize + c]
                if (d == 1 && i == 1 && t != c) v += ErrorModel.FIRST_LETTER
                v = minOf(v, prev[i] + omit, cur[i - 1] + insertCost[i - 1])
                if (i >= 2 && d >= 2 && t == pc && typedIdx[i - 2] == c && t != c) v = minOf(v, rows[d - 2][i - 2] + ErrorModel.TRANSPOSITION)
                if (digraphFirst != 0 && i >= 2 && typedIdx[i - 2] == digraphFirst && t == model.digraphSecond(c)) v = minOf(v, prev[i - 2] + model.digraph(c))
                cur[i] = v
            }
            val rest = key.length - d
            if (rest > 0 && cur[n] <= completionPrefixMax) {
                var letters = rest
                for (i in d until key.length) if (key[i] == '\'') letters--
                completion = minOf(completion, cur[n] + COMPLETION_PER_CHAR * letters)
                if (n >= AUTO_COMPLETION_MIN) completionAuto = minOf(completionAuto, cur[n] + AUTO_COMPLETION_BASE + AUTO_COMPLETION_PER_CHAR * rest)
            }
        }
        val whole = rows[key.length][n]
        return minOf(whole, completion) to minOf(whole, completionAuto)
    }

    private fun offer(candidates: HashMap<String, Candidate>, lx: Int, w: Int, channel: Float, autoChannel: Float) {
        val lex = lexicons[lx]
        val display = lex.display(w)
        val key = UserHistory.keyOf(display)
        val lm = ln(languageModel(lx, w, key))
        val score = lm - channel
        val hidden = lex.isOffensive(w) || history.isBlocked(key)
        val existing = candidates[key]
        // "us" and "US" share a key: the likelier one is shown. A word one language flags as offensive
        // ("after" in German) never hides the same word of another language.
        if (existing == null || (if (hidden != existing.hidden) !hidden else score > existing.score)) {
            val c = existing ?: Candidate(display, key).also { candidates[key] = it }
            c.display = display
            c.channel = channel
            c.autoChannel = minOf(autoChannel, existing?.autoChannel ?: NO_AUTO)
            c.lm = lm
            c.score = score
            c.hidden = hidden
            c.blocked = hidden
            c.rareCapital = isRareCapital(lex, w, display)
        } else if (autoChannel < existing.autoChannel) {
            existing.autoChannel = autoChannel
        }
        val c = candidates.getValue(key)
        if (!c.common && (lex.cost(w) <= COMMON_COST || history.count(display) >= UserHistory.EXPLICIT)) c.common = true
    }

    /** A rare entry written with a capital ("Kim"): offered or used as a case fix only when a capital is typed. */
    private fun isRareCapital(lex: Lexicon, w: Int, display: String): Boolean =
        !lex.isLowerCase(w) && display[0].isUpperCase() && lex.cost(w) > RARE_CAPITAL_COST

    /**
     * P(word | context) for word [w] of lexicon [lx], raised by the person's own use of it ([learnedBoost]) and
     * of it after the word before ([withPair]).
     */
    private fun languageModel(lx: Int, w: Int, key: String): Float {
        val uni = exp(-lexicons[lx].cost(w))
        val bigrams = contextBigrams[lx]
        val trigrams = contextTrigrams[lx]
        val bi = bigrams?.let { costOf(it, w) }?.let { exp(-it) } ?: 0f
        val tri = trigrams?.let { costOf(it, w) }?.let { exp(-it) } ?: 0f
        val p = when {
            trigrams != null -> 0.25f * uni + 0.35f * bi + 0.4f * tri
            // How sentences start, which a version 2 dictionary lists for the first words its corpora share, as
            // a mixture that already includes the unigram: it alone ranks the words it lists ("th" -> the, that),
            // the unigram the rest ("e" -> everything, listed, then even).
            contextIsStart[lx] -> maxOf(bi, START_UNLISTED * uni)
            bigrams != null -> 0.4f * uni + 0.6f * bi
            else -> uni
        }
        return withPair(p * languageShare[lx] * learnedBoost(key), key)
    }

    /**
     * [p], the probability of the person's word [key] here, raised by what they wrote after the word before
     * ([pairProbability]). Past [PAIR_CAPPED_PREFIX] typed letters the pair adds its own probability: one
     * "teh world" makes "teh wor" complete "world" first. On one or two typed letters it at most doubles [p],
     * as on Gboard, which predicts "world" after "teh " from one
     * "teh world" yet completes "teh w" with what / with: a pair used once never pushes a far likelier word
     * out of the strip. Next-word predictions learn pairs fully ([historyMix]).
     */
    private fun withPair(p: Float, key: String): Float {
        val pair = pairProbability(key)
        return p + if (typedLen <= PAIR_CAPPED_PREFIX) minOf(pair, p) else pair
    }

    private fun costOf(list: Lexicon.Followers, w: Int): Float? {
        if (w < 0) return null
        for (i in 0 until list.count) if (list.word(i) == w) return list.cost(i)
        return null
    }

    /**
     * How many times likelier than the dictionaries say a word is for this person: doubled by each use after
     * the first, up to [LEARNED_BOOST_USES] uses (1, 2, 4, 8, 16, 32), then in proportion to the uses (50 uses:
     * 267x), so a word written all the time (a name, a term of their trade) keeps rising until it completes
     * its first letters. Gboard's learning, as its strips show it after the capture's scenes: a word used twice
     * ("hello" glided and typed) does not yet complete "hel" or "he" before the dictionary's words for the
     * context (hell, help), used four or five times it does ("how" for "h", "hello" for "he"). It scales the
     * word's probability in its context, so a learned word never jumps a far likelier word there: used twice,
     * not one 2x likelier.
     */
    private fun learnedBoost(key: String): Float {
        val uses = history.word(key)?.count ?: 0
        return when {
            uses <= 1 -> 1f
            uses <= LEARNED_BOOST_USES -> (1 shl (uses - 1)).toFloat()
            else -> (1 shl (LEARNED_BOOST_USES - 1)).toFloat() * uses / LEARNED_BOOST_USES
        }
    }

    /** P(person's word [key] | the word before), from what they wrote after it: learned after one use. */
    private fun pairProbability(key: String): Float {
        val prev = contextKey?.previous ?: return 0f
        val pair = history.pairCount(prev, key)
        return if (pair > 0) USER_PAIR_WEIGHT * pair / (history.followerTotal(prev) + 2f) else 0f
    }

    private fun resolveContext(context: TypingContext) {
        if (context == contextKey) return
        contextKey = context
        for (lx in lexicons.indices) {
            val lex = lexicons[lx]
            fun find(word: String?): Int = word?.let { lex.find(UserHistory.keyOf(it)) } ?: -1
            // The sentence start is a context word of its own: "Good |" is (start, good), "what are you |"
            // at the start is (start, what, are, you), of which the last three are used.
            val prev = find(context.previous)
            val prev2 = if (context.firstOfSentence == 1) Lexicon.SENTENCE_START else find(context.beforePrevious)
            val prev3 = when (context.firstOfSentence) {
                1 -> -1
                2 -> Lexicon.SENTENCE_START
                else -> find(context.third)
            }
            contextPrev[lx] = prev
            contextBigrams[lx] = when {
                prev >= 0 -> lex.followers(prev)
                context.sentenceStart -> lex.followers(Lexicon.SENTENCE_START)
                else -> null
            }
            contextIsStart[lx] = prev < 0 && context.sentenceStart && lex.version >= 2
            contextTrigrams[lx] = if (prev >= 0 && prev2 != -1) lex.followers(prev2, prev) else null
            contextQuads[lx] = if (prev >= 0 && prev2 >= 0 && prev3 != -1) lex.followers(prev3, prev2, prev) else null
        }
    }

    // endregion

    // region next word and emoji

    /**
     * The [limit] most likely next words after [context], best first ("how are" -> "you", "things"): the
     * dictionaries' n-grams, mixed with what this person wrote after the same words ([historyMix]). Never
     * the word just written again, nor a removed or offensive word.
     */
    override fun predict(context: TypingContext, limit: Int): List<String> {
        resolveContext(context)
        if (ownWordsFirst) return predictOwnFirst(context, limit)
        val scores = HashMap<String, Float>()
        val shown = HashMap<String, String>()
        dictionaryPredictions(scores, shown)
        historyMix(context, scores, shown)
        // Like Gboard, never "the the": the word just written is not offered again.
        val previousKey = context.previous?.let(UserHistory::keyOf)
        if (previousKey != null) scores.remove(previousKey)
        // Back off to the most common words so the strip keeps three predictions.
        val primary = lexicons.firstOrNull()
        var rank = 0
        while (primary != null && scores.size < limit && rank < primary.size) {
            val w = primary.wordByRank(rank++)
            if (predictable(primary, w) && UserHistory.keyOf(primary.display(w)) != previousKey) {
                addPrediction(scores, shown, primary.display(w), 1e-9f * exp(-primary.cost(w)))
            }
        }
        return byScore(scores).take(limit).map { shown.getValue(it) }
    }

    /** The keys of [scores], best first, ties in key order. */
    private fun byScore(scores: Map<String, Float>): List<String> =
        scores.entries.sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key }).map { it.key }

    /** Adds [p] to [display]'s prediction score, unless the person removed the word. */
    private fun addPrediction(scores: HashMap<String, Float>, shown: HashMap<String, String>, display: String, p: Float) {
        val key = UserHistory.keyOf(display)
        if (history.isBlocked(key)) return
        scores[key] = (scores[key] ?: 0f) + p
        shown.putIfAbsent(key, display)
    }

    /** The dictionaries' next words for the context [resolveContext] resolved, into [scores] and [shown]. */
    private fun dictionaryPredictions(scores: HashMap<String, Float>, shown: HashMap<String, String>) {
        fun add(display: String, p: Float) = addPrediction(scores, shown, display, p)
        for (lx in lexicons.indices) {
            val lex = lexicons[lx]
            val share = languageShare[lx]
            if (lex.version >= 2) {
                // Every word a context lists, each once, scored through the back-off chain; and the most
                // common words, which a context that lists few words leaves most of its probability to.
                val quad = contextQuads[lx]
                val tri = contextTrigrams[lx]
                val bi = contextBigrams[lx]
                fun offer(w: Int) {
                    if (predictable(lex, w)) add(lex.display(w), share * nextWordProbability(lx, w))
                }
                quad?.let { for (i in 0 until it.count) offer(it.word(i)) }
                tri?.let { for (i in 0 until it.count) if (quad.lacks(it.word(i))) offer(it.word(i)) }
                bi?.let { for (i in 0 until it.count) if (quad.lacks(it.word(i)) && tri.lacks(it.word(i))) offer(it.word(i)) }
                for (rank in 0 until minOf(COMMON_CANDIDATES, lex.size)) {
                    val w = lex.wordByRank(rank)
                    if (quad.lacks(w) && tri.lacks(w) && bi.lacks(w)) offer(w)
                }
            } else {
                val tri = contextTrigrams[lx]
                val bi = contextBigrams[lx]
                val triWeight = if (tri != null) 0.55f else 0f
                val biWeight = if (bi != null) 1f - triWeight else 0f
                tri?.let { for (i in 0 until it.count) if (predictable(lex, it.word(i))) add(lex.display(it.word(i)), share * triWeight * exp(-it.cost(i))) }
                bi?.let { for (i in 0 until it.count) if (predictable(lex, it.word(i))) add(lex.display(it.word(i)), share * biWeight * exp(-it.cost(i))) }
            }
        }
    }

    /**
     * [predict] where the person's words are the language ([ownWordsFirst]), [limit] words in this order:
     * what they wrote after the last two words and after the last word ([ownContinuations]), from its first
     * use; then what the dictionaries list after a last word they know ("ich" in German); then the words
     * the person writes most; then the dictionary's commonest, so the strip keeps its words. Never the word
     * just written, nor a removed or offensive word.
     */
    private fun predictOwnFirst(context: TypingContext, limit: Int): List<String> {
        val previousKey = context.previous?.let(UserHistory::keyOf)
        val out = LinkedHashMap<String, String>()
        fun take(key: String, display: String) {
            if (out.size >= limit || key == previousKey || key in out || history.isBlocked(key) || isOffensive(key)) return
            out[key] = display
        }
        for (key in ownContinuations(context)) take(key, history.word(key)?.display ?: key)
        if (out.size < limit && dictionariesListAfterContext()) {
            val scores = HashMap<String, Float>()
            val shown = HashMap<String, String>()
            dictionaryPredictions(scores, shown)
            for (key in byScore(scores)) take(key, shown.getValue(key))
        }
        // The person's commonest words, as many as it takes past those already shown, removed or offensive.
        var n = limit + out.size + 1
        while (out.size < limit) {
            for ((key, word) in ownCommonest(n)) take(key, word.display)
            if (n >= history.wordCount) break
            n *= 4
        }
        val primary = lexicons.firstOrNull()
        var rank = 0
        while (primary != null && out.size < limit && rank < primary.size) {
            val w = primary.wordByRank(rank++)
            if (predictable(primary, w)) take(UserHistory.keyOf(primary.display(w)), primary.display(w))
        }
        return out.values.toList()
    }

    /**
     * What the person wrote after the context's last word, best first: what followed its last two words
     * weighs [OWN_TRIPLE_SHARE], what followed the last word alone the rest; each by its share of the
     * continuations of those words.
     */
    private fun ownContinuations(context: TypingContext): List<String> {
        val prev = context.previous ?: return emptyList()
        val pairs = history.followers(prev)
        val triples = context.secondWord?.let { history.followers(it, prev) }.orEmpty()
        val n2 = pairs.values.sum()
        val n3 = triples.values.sum()
        if (n2 == 0 && n3 == 0) return emptyList()
        val w3 = if (n3 > 0) OWN_TRIPLE_SHARE else 0f
        val scores = HashMap<String, Float>()
        triples.forEach { (key, count) -> scores[key] = w3 * count / n3 }
        if (n2 > 0) pairs.forEach { (key, count) -> scores[key] = (scores[key] ?: 0f) + (1f - w3) * count / n2 }
        return byScore(scores)
    }

    /**
     * The person's [n] most used words with their entries, most used first (ties in key order), picked in
     * one pass over their words without sorting them all.
     */
    private fun ownCommonest(n: Int): List<Pair<String, UserHistory.Word>> {
        if (n <= 0) return emptyList()
        // The worst of the best n so far at the head.
        val heap = PriorityQueue<Pair<String, UserHistory.Word>>(n + 1, OWN_COMMONEST.reversed())
        history.forEachWord { key, word ->
            val worst = heap.peek()
            if (heap.size >= n && worst != null && word.count < worst.second.count) return@forEachWord
            heap.add(key to word)
            if (heap.size > n) heap.poll()
        }
        return heap.sortedWith(OWN_COMMONEST)
    }

    private fun Lexicon.Followers?.lacks(w: Int): Boolean = this == null || costOf(w).isNaN()

    /**
     * P(word [w] of lexicon [lx] | context) from a version 2 dictionary: its probability in the longest
     * context that lists it, scaled by the back-off weights of the longer contexts that do not.
     */
    private fun nextWordProbability(lx: Int, w: Int): Float {
        var scale = 1f
        for (list in arrayOf(contextQuads[lx], contextTrigrams[lx], contextBigrams[lx])) {
            if (list == null) continue
            val cost = list.costOf(w)
            if (!cost.isNaN()) return scale * exp(-cost)
            if (!list.backoff.isNaN()) scale *= list.backoff
        }
        return scale * exp(-lexicons[lx].cost(w))
    }

    /**
     * Mixes this person's own continuations of the context into [scores], as a model of its own:
     * P = (1 - λ) P(dictionaries) + λ P(person), where λ = n / (n + [HISTORY_K]) grows with how often they
     * continued these words (n). Their continuations of the last two words count fully, those of the last
     * word alone ([HISTORY_BIGRAM_SHARE]) less. One pick of "going" after "are you" thus does not change
     * what follows "talk to you", and needs a second pick to beat a continuation the dictionaries give 0.3.
     * Where the dictionaries know the last two or three words, a continuation of the last word alone only
     * re-ranks their [PAIR_RERANK_TOP] best words: "what are you doing" written often never makes "can you"
     * offer "doing".
     */
    private fun historyMix(context: TypingContext, scores: HashMap<String, Float>, shown: HashMap<String, String>) {
        val prev = context.previous ?: return
        val second = context.secondWord
        val pairs = history.followers(prev)
        val triples = second?.let { history.followers(it, prev) }.orEmpty()
        val n2 = pairs.values.sum()
        val n3 = triples.values.sum()
        if (n2 == 0 && n3 == 0) return
        val l3 = n3 / (n3 + HISTORY_K)
        val l2 = (1f - l3) * HISTORY_BIGRAM_SHARE * n2 / (n2 + HISTORY_K)
        val keep = 1f - l3 - l2
        val pairsMayAdd = n2 == 0 || !dictionariesKnowLongContext()
        val pairRanked = if (pairsMayAdd) null else topKeys(scores, PAIR_RERANK_TOP, except = UserHistory.keyOf(prev))
        for (e in scores.entries) e.setValue(e.value * keep)
        fun mine(key: String, p: Float, uses: Int) {
            if (history.isBlocked(key) || isOffensive(key)) return
            // A word no dictionary knows, used once ("helo" left in a field), is no prediction yet.
            val word = history.word(key)
            if (word != null && oneUse(word) && lexicons.none { it.find(key) >= 0 }) return
            // Nor, like Gboard, is one typed use of a continuation the dictionaries do not list after words
            // they know ("hello world" glided once): a second use or a pick from the strip ([UserHistory.PICK]) is.
            if (uses < UserHistory.PICK && unlistedContinuation(key)) return
            if (key !in scores) scores[key] = keep * dictionaryProbability(key)
            scores[key] = scores.getValue(key) + p
            shown.putIfAbsent(key, history.word(key)?.display ?: key)
        }
        triples.forEach { (key, count) -> mine(key, l3 * count / n3, count) }
        pairs.forEach { (key, count) ->
            if (pairRanked == null || key in pairRanked || key in triples) mine(key, l2 * count / n2, count)
        }
    }

    /**
     * A dictionary lists words after the context's last word, yet none lists word [key] after its last one,
     * two or three words ([followsContext]). After a word no dictionary has a list for, one it does not know
     * ("teh") or most rarer ones it does ("ottawa"), nothing is listed and the person's own continuation is
     * all there is to go on, so it does not count as unlisted.
     */
    private fun unlistedContinuation(key: String): Boolean {
        if (!dictionariesListAfterContext() || followsContext(key)) return false
        for (lx in lexicons.indices) {
            val quads = contextQuads[lx] ?: continue
            val lex = lexicons[lx]
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) if (costOf(quads, w) != null) return false
        }
        return true
    }

    /** Whether a dictionary that knows the context's last word lists any words after it. */
    private fun dictionariesListAfterContext(): Boolean = lexicons.indices.any {
        contextPrev[it] >= 0 && (contextBigrams[it] != null || contextTrigrams[it] != null || contextQuads[it] != null)
    }

    /** Whether a version 2 dictionary lists continuations of the context's last two or three words. */
    private fun dictionariesKnowLongContext(): Boolean =
        lexicons.indices.any { lexicons[it].version >= 2 && (contextTrigrams[it] != null || contextQuads[it] != null) }

    /** The keys of the [n] best [scores] other than [except]. */
    private fun topKeys(scores: Map<String, Float>, n: Int, except: String): Set<String> {
        val keys = arrayOfNulls<String>(n)
        val values = FloatArray(n) { Float.NEGATIVE_INFINITY }
        for ((key, value) in scores) {
            if (key == except || value <= values[n - 1]) continue
            var i = n - 1
            while (i > 0 && values[i - 1] < value) {
                keys[i] = keys[i - 1]
                values[i] = values[i - 1]
                i--
            }
            keys[i] = key
            values[i] = value
        }
        return keys.filterNotNull().toHashSet()
    }

    /** P(key | context) from the version 2 dictionaries, for a word only this person's history offers. */
    private fun dictionaryProbability(key: String): Float {
        var p = 0f
        for (lx in lexicons.indices) {
            val lex = lexicons[lx]
            if (lex.version < 2) continue
            val w = lex.find(key)
            if (w >= 0 && predictable(lex, w)) p += languageShare[lx] * nextWordProbability(lx, w)
        }
        return p
    }

    /** True when every language that knows [key] flags it as offensive. */
    private fun isOffensive(key: String): Boolean {
        var known = false
        for (lex in lexicons) {
            val first = lex.find(key)
            if (first < 0) continue
            known = true
            for (w in first until lex.sameKeyEnd(first)) if (!lex.isOffensive(w)) return false
        }
        return known
    }

    private fun predictable(lex: Lexicon, w: Int): Boolean = !lex.isOffensive(w) && !lex.isName(w)

    /**
     * Emoji for [word] ("pizza" -> 🍕), from the first language that has some; [strict] keeps only those
     * named by the word itself ("world" -> 🌎 🌍, "hello" none), see [Lexicon.emojiFor].
     */
    fun emojiFor(word: String, strict: Boolean = false): List<String> {
        val key = UserHistory.keyOf(word)
        for (lex in lexicons) {
            val list = lex.emojiFor(key, strict)
            if (list.isNotEmpty()) return list
        }
        return emptyList()
    }

    /**
     * [Result.emoji] for the typed [key]: the emoji of the first language that has some it may show
     * ([StripEmoji.forTypedWord]: tied to the word itself, or curated, "hello" -> 🤗), else none ("yo", "bro").
     */
    private fun typedEmoji(key: String): List<String> {
        for (lex in lexicons) {
            val all = lex.emojiFor(key)
            if (all.isEmpty()) continue
            val shown = StripEmoji.forTypedWord(all, lex.emojiFor(key, strict = true), CuratedEmojiWords.contains(lex.language, key))
            if (shown.isNotEmpty()) return shown
        }
        return emptyList()
    }

    // endregion

    private class Candidate(var display: String, val key: String) {
        var channel = 0f
        var autoChannel = NO_AUTO
        var lm = 0f
        var score = 0f
        var hidden = false
        var blocked = false
        /** A capitalised dictionary entry rare enough to be a name only a capital asks for ("Hel"). */
        var rareCapital = false
        /** [score] as the strip ranks it against the typed word. */
        var shownScore = 0f
        /** A common word ([COMMON_COST]) or one this person writes ([UserHistory.EXPLICIT]). */
        var common = false
        /** A word of the person's own that no dictionary knows ("helo" kept as typed). */
        var own = false
    }

    /** Keeps the [capacity] best (word, channel) pairs of one lexicon walk without allocating. */
    private class Collector(private val capacity: Int) {
        private val words = IntArray(capacity)
        private val channels = FloatArray(capacity)
        private val autos = FloatArray(capacity)
        private val scores = FloatArray(capacity)
        private var size = 0
        private var worst = 0

        /** Scores at or below this cannot get in. */
        var threshold = Float.NEGATIVE_INFINITY
            private set

        fun clear() {
            size = 0
            threshold = Float.NEGATIVE_INFINITY
        }

        fun offer(word: Int, channel: Float, auto: Float, score: Float) {
            for (i in 0 until size) {
                if (words[i] == word) {
                    if (auto < autos[i]) autos[i] = auto
                    if (score > scores[i]) {
                        scores[i] = score
                        channels[i] = channel
                        if (i == worst) findWorst()
                    }
                    return
                }
            }
            if (size < capacity) {
                words[size] = word
                channels[size] = channel
                autos[size] = auto
                scores[size] = score
                size++
                if (size == capacity) findWorst()
                return
            }
            if (score <= threshold) return
            words[worst] = word
            channels[worst] = channel
            autos[worst] = auto
            scores[worst] = score
            findWorst()
        }

        private fun findWorst() {
            var w = 0
            for (i in 1 until size) if (scores[i] < scores[w]) w = i
            worst = w
            threshold = if (size == capacity) scores[w] else Float.NEGATIVE_INFINITY
        }

        fun drain(action: (word: Int, channel: Float, auto: Float) -> Unit) {
            for (i in 0 until size) action(words[i], channels[i], autos[i])
            size = 0
        }
    }

    companion object {
        const val MAX_TYPED = 32
        private const val MAX_DEPTH = 48
        private const val COLLECT = 24
        private const val MAX_SUGGESTIONS = 4

        private const val COMPLETION_PER_CHAR = 0.2f
        private const val AUTO_COMPLETION_MIN = 4
        private const val AUTO_COMPLETION_BASE = 1.0f
        private const val AUTO_COMPLETION_PER_CHAR = 0.6f
        private const val NO_AUTO = 1e9f

        /** ln P that a typed string nobody knows was meant as is: falls with its length. */
        private const val OOV_BASE = -6.5f
        private const val OOV_PER_CHAR = 1.6f

        /**
         * ln P of a word only the person's history has, used once ([oneUse]): as likely as a rare dictionary
         * word ([RARE_CAPITAL_COST]), so it never completes a shorter word before the dictionary's words.
         */
        private const val ONE_USE_LM = -13f

        /**
         * Unigram cost (-ln P) of a word only the person's history has, used at least twice, before its
         * [learnedBoost]: the cost of the least common of the common dictionary words ([COMMON_COST]). Used
         * twice ("helo" kept twice) it completes "hel" only after the dictionary's likely words; it is still a
         * correction for a slip in it ("Tilo" -> "Tillo").
         */
        private const val OWN_WORD_COST = 11.5f

        /** Uses up to which each one doubles how much likelier a word is for this person; past it, linear ([learnedBoost]). */
        private const val LEARNED_BOOST_USES = 6

        /**
         * Unigram cost (-ln P) from which a word typed right offers its capital beside the emoji
         * ([offersCapital]): fitted between Gboard's "hello | 🤗 | hellos" ("hello" 8.5, never "Hello") and
         * "pizza | 🍕 | Pizza" ("pizza" 10.2). The 1,500 commonest English words fall below it.
         */
        private const val CAPITAL_TWIN_COST = 9.5f

        /**
         * Unigram cost (-ln P) up to which a word is common: about the 14,000 most frequent words of each
         * language (en 13.9k, de 12.2k, fr 14.8k). A common word continuing the typed one takes the slot
         * beside the emoji before its capital. Fitted on Gboard's captured strips: "worlds" (10.7) and "catch"
         * (9.5) beat "World" and "Cat"; "pizzas" (12.3) does not beat "Pizza".
         */
        private const val COMMON_COST = 11.5f

        /**
         * Letters an inflection adds at most ("-s", "-ed", "-ing", "-ers"): right of the emoji Gboard shows
         * "worlds" before the commoner but longer "worldwide".
         */
        private const val BESIDE_MAX_EXTRA = 3

        /** How far other words rank down when the typed word is valid and they don't continue it. */
        private const val VALID_TYPED_CORRECTION = 2.5f

        /**
         * How much further a shorter word the valid typed word extends ranks down ("he" for "hel"): typing
         * on past a word means another one. Enough to put "he" (cost 5.3) after "help" and "hello" for "hel"
         * and "hell", as on Gboard.
         */
        private const val TYPED_PAST = 2.0f

        /**
         * How far a slip ("to", "the" for "te") ranks down on the strip when the typed non-word has
         * [MIN_SHOWN_COMPLETIONS] common completions: after "you", Gboard shows "te | telling | texting".
         * Completions keep their own order; the auto-correction ("teh" -> "the") still takes the centre, and a
         * shorter word the letters type past ranks [TYPED_PAST] below the slips, as for a valid typed word.
         */
        private const val SLIP_BEHIND_COMPLETIONS = 3.0f

        /** Common completions a non-word needs before its slips rank behind them ([SLIP_BEHIND_COMPLETIONS]). */
        private const val MIN_SHOWN_COMPLETIONS = 2

        /**
         * Words this short get an apostrophe only from the whitelist or when it is all they lack ("ive"):
         * "hel" never becomes "he'll".
         */
        private const val SHORT_NO_APOSTROPHE = 3

        /** Non-words up to this many letters are corrected by margin ([shortCorrection]). */
        private const val SHORT_WORD = 3
        /**
         * The most a short non-word's correction may cost to type, not counting [ErrorModel.FIRST_LETTER]: one
         * letter onto a touching key ([ErrorModel.NEAR] to about 3.0 for a diagonal one), an accent dropped
         * on top of it, or, typing 3 letters, a cheaper slip (two letters swapped, a letter left out). Never a
         * letter too many: that would make the word shorter ([shortCorrection]).
         */
        private const val SHORT_SLIP = 3.2f
        /**
         * How much likelier (ln) a short non-word's correction must be than the next word as close to it.
         * Fitted on Hex's noisy-tap benchmark (en, es, de, fr, it, pt), with [SHORT_SLIP] and
         * [SHORT_LITERAL_SLACK]: about 1,600 more of its 2- and 3-letter slips corrected for some 80 more
         * wrong ones.
         */
        private const val SHORT_MARGIN = 1.0f
        /** How far below the typed letters' own odds ([OOV_BASE]) a short non-word's correction may be. */
        private const val SHORT_LITERAL_SLACK = 1.5f

        /**
         * English words that, right after one of the listed words, are almost always a contraction typed
         * without its apostrophe ("I think its fine", "I'm sure its late"): [contractionInContext].
         */
        private val CONTRACTIONS_IN_CONTEXT = mapOf(
            "its" to (
                "it's" to ContractionContext(
                    words = setOf("think", "guess", "hope", "believe", "suppose", "bet", "sure", "know", "said"),
                    // "I know its", "she said its", but "I know its name" is rare, "the company said its" is not.
                    needSubject = setOf("know", "said"),
                    // "make sure its battery": what follows is the object, so "its" stays.
                    notAfter = setOf("make", "makes", "making", "made"),
                )
            ),
        )

        /**
         * After which [words] a contraction is typed without its apostrophe; [needSubject] of them only with
         * a personal pronoun right before ("I know its"), and none of them right after [notAfter].
         */
        private class ContractionContext(val words: Set<String>, val needSubject: Set<String>, val notAfter: Set<String>)

        private val SUBJECT_PRONOUNS = setOf("i", "you", "he", "she", "we", "they")

        /**
         * Unigram cost (-ln P) above which an entry is rare: a capitalised one ("Kim" 13.3, "Fifi", "Huck")
         * stays out of a lower-case word's strip, and a rare word typed ("hel" 14.5) is not offered
         * capitalised. Names up to "Jan", "Ann", "Ali" (12.7-12.9) still are.
         */
        private const val RARE_CAPITAL_COST = 13f

        private const val USER_PAIR_WEIGHT = 0.5f

        /**
         * The share of its unigram a word a version 2 dictionary does not list among its sentence starts keeps
         * there: the weight the unigram has in the bigram mix ([languageModel]).
         */
        private const val START_UNLISTED = 0.4f

        /** Typed letters up to which a learned pair at most doubles a word's probability ([withPair]). */
        private const val PAIR_CAPPED_PREFIX = 2
        private const val LANGUAGE_RATE = 0.2f

        /** Common words scored as candidates in every context of a version 2 dictionary. */
        private const val COMMON_CANDIDATES = 12
        /**
         * How many uses of a continuation (a pick counts [UserHistory.PICK], a typed word 1) make this
         * person's model weigh as much as the dictionaries'. One pick (counted after the last two words
         * and after the last word) gives the picked word 0.20 against 0.80 x 0.3 = 0.24 for a word the
         * dictionaries give 0.3, so it stays behind; two picks give it 0.34 against 0.66 x 0.3 = 0.20.
         */
        private const val HISTORY_K = 12f
        /** The weight of what followed the last word alone, against what followed the last two. */
        private const val HISTORY_BIGRAM_SHARE = 0.5f
        /** How many of the dictionaries' best words for a known context the person's last-word continuations may re-rank. */
        private const val PAIR_RERANK_TOP = 8

        /**
         * What a word of the person's own adds to its score (ln) where their words are the language
         * ([putOwnWordsFirst]): more than any dictionary word's odds and slip can make up, so each of their
         * words that fits what was typed ranks before every dictionary word.
         */
        private const val OWN_WORDS_FIRST = 50f

        /** [ownContinuations]: the weight of what followed the last two words against the last word alone. */
        private const val OWN_TRIPLE_SHARE = 0.6f

        /** The shortest typed word [ownCorrection] may correct. */
        private const val OWN_CORRECTION_MIN = 4

        /** [ownCommonest]'s order: most used first, ties in key order. */
        private val OWN_COMMONEST = compareByDescending<Pair<String, UserHistory.Word>> { it.second.count }.thenBy { it.first }
    }
}
