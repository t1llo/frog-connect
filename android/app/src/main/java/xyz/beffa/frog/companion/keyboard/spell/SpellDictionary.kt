package xyz.beffa.frog.companion.keyboard.spell

import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import java.util.Locale

/**
 * What the keyboard's dictionaries ([Lexicon], immutable, safe on any thread) say about a word's spelling,
 * for the spell checker. A word is known when one of them lists it in a case the keyboard also accepts
 * ([SpellRules.acceptsCase]: "Hallo", "HALLO", not "berlin" for "Berlin"), or:
 * - each of its parts is, around a hyphen or an apostrophe ("E-Mail-Adresse", "geht's", "l'homme");
 * - with Swiss spelling, it is a German word written with "ss" for "ß" ("Strasse", "grüssen");
 * - it is a German compound of two or three common German words, with or without a linking "s"
 *   ("Frühlingsferien", "Spielplatzregeln"), its last part written small only when that part is a small
 *   word ("himmelblau", not "kindergartenkinder").
 */
class SpellDictionary(private val lexicons: List<Lexicon>) {
    private val locales: List<Locale> = lexicons.map { SuggestionLanguage.byId(it.language)?.locale ?: Locale.ROOT }
    private val german: List<Lexicon> = lexicons.filter { it.language == GERMAN }

    val languages: List<String> get() = lexicons.map { it.language }

    /** [word] (one of [SpellRules.words]) is spelled right; [swissSpelling] accepts "ss" for "ß". */
    fun knows(word: String, swissSpelling: Boolean = false): Boolean {
        val typed = normalizeApostrophes(word)
        if (knowsWhole(typed, swissSpelling)) return true
        return typed.any(SpellRules::isJoiner) && knowsParts(typed, swissSpelling)
    }

    private fun knowsWhole(typed: String, swiss: Boolean): Boolean {
        if (asWritten(typed)) return true
        if (swiss && german.isNotEmpty() && sharpSVariants(typed).any(::asWritten)) return true
        return compound(typed, swiss)
    }

    /**
     * Every part around a hyphen or an apostrophe is known or needs no dictionary ([SpellRules.alwaysCorrect]:
     * the "s" of "geht's", the "E" of "E-Mail"). Two letters before an apostrophe are an elision ("qu'il",
     * "un'altra"), which the dictionaries list only with the word after it.
     */
    private fun knowsParts(typed: String, swiss: Boolean): Boolean {
        var start = 0
        for (i in 0..typed.length) {
            if (i < typed.length && !SpellRules.isJoiner(typed[i])) continue
            val part = typed.substring(start, i)
            val elided = i < typed.length && SpellRules.isApostrophe(typed[i]) && part.length <= MAX_ELISION
            if (part.isNotEmpty() && !elided && !SpellRules.alwaysCorrect(part) && !knowsWhole(part, swiss)) return false
            start = i + 1
        }
        return true
    }

    /** Some dictionary lists [typed] in a case it accepts. */
    private fun asWritten(typed: String): Boolean {
        val key = keyOf(typed)
        for (lx in lexicons.indices) {
            val lex = lexicons[lx]
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) {
                if (SpellRules.acceptsCase(lex.display(w), typed, lex.isLowerCase(w), locales[lx])) return true
            }
        }
        return false
    }

    /**
     * [typed] is two or three common German words run together ([MAX_PARTS]), each of at least [MIN_PART]
     * letters, with an optional linking "s" between two of them. Typed with a small first letter, the last
     * part must be a small word: German capitalises a compound as its last part.
     */
    private fun compound(typed: String, swiss: Boolean): Boolean {
        if (german.isEmpty() || typed.length < 2 * MIN_PART || typed.length > MAX_COMPOUND) return false
        if (typed.any { !it.isLetter() }) return false
        return splits(keyOf(typed), 0, 1, typed[0].isLowerCase(), swiss)
    }

    /** [key] from [from] on is a German part and more parts: part number [part] of at most [MAX_PARTS]. */
    private fun splits(key: String, from: Int, part: Int, smallStart: Boolean, swiss: Boolean): Boolean {
        val rest = key.length - from
        if (part > 1 && rest >= MIN_PART && germanPart(key.substring(from), swiss, last = true, small = smallStart)) return true
        if (part == MAX_PARTS) return false
        for (end in from + MIN_PART..key.length - MIN_PART) {
            if (!germanPart(key.substring(from, end), swiss, last = false, small = false)) continue
            if (splits(key, end, part + 1, smallStart, swiss)) return true
            // A linking "s": "Frühling|s|ferien".
            val linked = key[end] == 's' && key.length - end - 1 >= MIN_PART
            if (linked && splits(key, end + 1, part + 1, smallStart, swiss)) return true
        }
        return false
    }

    /** A common German word with this lower-case [key]; as the [last] part of a word typed [small], a small one. */
    private fun germanPart(key: String, swiss: Boolean, last: Boolean, small: Boolean): Boolean {
        if (germanPartAsIs(key, last, small)) return true
        return swiss && "ss" in key && sharpSVariants(key).any { germanPartAsIs(it, last, small) }
    }

    /**
     * A German entry for [key] common enough to be a part ([PART_MAX_COST], [SHORT_PART_MAX_COST] up to
     * [SHORT_PART] letters), not an abbreviation ("SPI"), and a small word where it must be.
     */
    private fun germanPartAsIs(key: String, last: Boolean, small: Boolean): Boolean {
        val maxCost = if (key.length <= SHORT_PART) SHORT_PART_MAX_COST else PART_MAX_COST
        for (lex in german) {
            val first = lex.find(key)
            if (first < 0) continue
            for (w in first until lex.sameKeyEnd(first)) {
                if (lex.cost(w) > maxCost) continue
                if (lex.isLowerCase(w)) return true
                if (lex.display(w).all { !it.isLetter() || it.isUpperCase() }) continue
                if (!last || !small) return true
            }
        }
        return false
    }

    companion object {
        private const val GERMAN = "de"

        /** The fewest letters of a compound's part ("Tor", "Bad", "Amt"). */
        const val MIN_PART = 3

        /** Parts of a compound at most: "Kinder|garten|platz". */
        const val MAX_PARTS = 3

        /** Longer words are never split into parts. */
        private const val MAX_COMPOUND = 40

        /**
         * The rarest a word may be to count as a compound's part (unigram cost, -ln P): the German
         * dictionary's rarest 44,000 words (cost 13 and up) would let typos pass as compounds.
         */
        const val PART_MAX_COST = 13f

        /** Parts this short ("Tor", "Bad", "Amt", "Eis") must be commoner still. */
        const val SHORT_PART = 4
        const val SHORT_PART_MAX_COST = 12f

        /** Letters before an apostrophe taken for an elision: "l'", "qu'", "un'". */
        private const val MAX_ELISION = 2

        /** The dictionaries' lower-case key of [word], with every apostrophe as "'". */
        fun keyOf(word: String): String = normalizeApostrophes(word).lowercase(Locale.ROOT)

        private fun normalizeApostrophes(word: String): String =
            if (word.any { it == '’' || it == 'ʼ' }) word.replace('’', '\'').replace('ʼ', '\'') else word

        /**
         * [word] with "ss" written "ß" ("SS" as "ẞ"): every one of them, then each alone ("Grossstrasse":
         * "Großstraße", "Großstrasse", "Grossstraße").
         */
        fun sharpSVariants(word: String): List<String> {
            val at = ArrayList<Int>()
            var i = 0
            while (i < word.length - 1) {
                val pair = word.substring(i, i + 2)
                if (pair == "ss" || pair == "SS") {
                    at.add(i)
                    i += 2
                } else {
                    i++
                }
            }
            if (at.isEmpty()) return emptyList()
            fun replaced(positions: List<Int>): String = buildString {
                var j = 0
                while (j < word.length) {
                    if (j in positions) {
                        append(if (word[j] == 'S') 'ẞ' else 'ß')
                        j += 2
                    } else {
                        append(word[j++])
                    }
                }
            }
            val out = ArrayList<String>(at.size + 1)
            out.add(replaced(at))
            if (at.size > 1) for (p in at) out.add(replaced(listOf(p)))
            return out
        }
    }
}
