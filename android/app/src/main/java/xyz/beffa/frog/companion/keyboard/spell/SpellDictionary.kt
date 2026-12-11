package xyz.beffa.frog.companion.keyboard.spell

import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import java.text.Normalizer
import java.util.Locale

/**
 * What the keyboard's dictionaries ([Lexicon], immutable, safe on any thread) say about a word's spelling,
 * for the spell checker. A word (compared in Unicode's composed form, NFC) is known when it has a letter
 * none of the dictionaries' alphabets has (Cyrillic, Japanese, Arabic: text no dictionary can judge), when
 * one of them lists it in a case the keyboard also accepts ([SpellRules.acceptsCase]: "Hallo", "HALLO",
 * not "berlin" for "Berlin"), when the person uses it ([knows]' alsoKnown, also with a plural or genitive
 * "s": "Zorbixs"), or:
 * - each of its parts is, around a hyphen or an apostrophe ("E-Mail-Adresse", "geht's", "l'homme",
 *   "Frog-Tastatur" with "Frog" the person's word), a part before an apostrophe also when it is an
 *   elision of a listed word ("all'" for "alla", "jusqu'" for "jusque", "neanch'" for "neanche");
 * - with Swiss spelling, it is a German word written with "ss" for "ß" ("Strasse", "grüssen");
 * - it is a German compound of two or three common German words, with or without a linking "s"
 *   ("Frühlingsferien", "Spielplatzregeln"), its last part written small only when that part is a small
 *   word ("himmelblau", not "kindergartenkinder"), or a small word after a two-letter separable prefix
 *   ("zuschicken");
 * - it is a Spanish or Italian verb form with one or two pronouns attached ("déjame", "dime", "dammelo");
 * - it is the British spelling of an English word ("colour", "centre", "organise", "travelling").
 *
 * The dictionaries are the keyboard's, about 100,000 words each: inflections and words they lack are still
 * underlined (docs/spell-checker.md).
 */
class SpellDictionary(private val lexicons: List<Lexicon>) {
    private val locales: List<Locale> = lexicons.map { SuggestionLanguage.byId(it.language)?.locale ?: Locale.ROOT }
    private val german: List<Lexicon> = lexicons.filter { it.language == GERMAN }
    private val withClitics: List<Lexicon> = lexicons.filter { it.language in CLITICS }
    private val english: Boolean = lexicons.any { it.language == ENGLISH }
    /** Every letter some dictionary has (its keys are small letters). */
    private val alphabet: Set<Char> = HashSet<Char>().apply {
        for (lex in lexicons) for (code in 1..lex.alphabetSize) add(lex.charOf(code))
    }

    val languages: List<String> get() = lexicons.map { it.language }

    /**
     * [word] (one of [SpellRules.words]) is spelled right; [swissSpelling] accepts "ss" for "ß", and
     * [alsoKnown] (the person's own words, [KnownWords]) is asked for the word and for its parts.
     */
    fun knows(word: String, swissSpelling: Boolean = false, alsoKnown: (String) -> Boolean = { false }): Boolean {
        val typed = normalize(word)
        if (beyondAlphabets(typed)) return true
        if (knowsWhole(typed, swissSpelling) || own(typed, alsoKnown)) return true
        return typed.any(SpellRules::isJoiner) && knowsParts(typed, swissSpelling, alsoKnown)
    }

    /** A letter or mark in [typed] that no dictionary's alphabet has: no dictionary can judge the word. */
    private fun beyondAlphabets(typed: String): Boolean =
        typed.any { c -> !c.isDigit() && !SpellRules.isJoiner(c) && c !in alphabet && c.lowercaseChar() !in alphabet }

    /** The person uses [part], or it is a plural or genitive of a word they use ("Zorbixs", "Frogs"). */
    private fun own(part: String, alsoKnown: (String) -> Boolean): Boolean {
        if (alsoKnown(part)) return true
        return part.length > MIN_OWN_STEM && (part.last() == 's' || part.last() == 'S') && alsoKnown(part.dropLast(1))
    }

    private fun knowsWhole(typed: String, swiss: Boolean): Boolean {
        if (asWritten(typed)) return true
        if (swiss && german.isNotEmpty() && sharpSVariants(typed).any(::asWritten)) return true
        if (english && britishToAmerican(typed).any(::asWritten)) return true
        return compound(typed, swiss) || verbWithPronouns(typed)
    }

    /**
     * Every part around a hyphen or an apostrophe is known, the person's own ([own]), or needs no dictionary
     * ([SpellRules.alwaysCorrect]: the "s" of "geht's", the "E" of "E-Mail"). A part before an apostrophe
     * may be an elision ([elision]: "qu'il", "un'altra", "all'università"), which the dictionaries list
     * only with the word after it.
     */
    private fun knowsParts(typed: String, swiss: Boolean, alsoKnown: (String) -> Boolean): Boolean {
        var start = 0
        for (i in 0..typed.length) {
            if (i < typed.length && !SpellRules.isJoiner(typed[i])) continue
            val part = typed.substring(start, i)
            val elided = i < typed.length && SpellRules.isApostrophe(typed[i]) && elision(part)
            val known = part.isEmpty() || elided || SpellRules.alwaysCorrect(part) || knowsWhole(part, swiss) || own(part, alsoKnown)
            if (!known) return false
            start = i + 1
        }
        return true
    }

    /**
     * [part], before an apostrophe, is an elision: up to [MAX_ELISION] letters ("l'", "qu'", "un'"), or a
     * listed word without its last vowel ("all'" for "alla", "dell'", "jusqu'", "lorsqu'", "neanch'").
     */
    private fun elision(part: String): Boolean {
        if (part.length <= MAX_ELISION) return true
        if (part.length > MAX_ELIDED_WORD || !part.last().isLetter()) return false
        return ELIDED_VOWELS.any { asWritten(part + it) }
    }

    /**
     * [typed] is a Spanish or Italian verb with one or two pronouns attached ([CLITICS]): the form before
     * them is listed as a small word, as typed, without the accent the pronouns add ("déjame": "deja"),
     * with an Italian infinitive's "e" ("vederti": "vedere") or without the consonant a short imperative
     * doubles ("dammelo": "da").
     */
    private fun verbWithPronouns(typed: String): Boolean {
        if (withClitics.isEmpty() || typed.length > MAX_COMPOUND || typed.any { !it.isLetter() }) return false
        val key = keyOf(typed)
        for (lex in withClitics) {
            val pronouns = CLITICS.getValue(lex.language)
            for (end in pronouns.endings(key)) {
                val stem = key.substring(0, key.length - end.length)
                if (stem.length < MIN_VERB_STEM) continue
                if (stemForms(stem, end, lex.language).any { smallWord(lex, it) }) return true
            }
        }
        return false
    }

    private fun stemForms(stem: String, ending: String, language: String): List<String> {
        val out = ArrayList<String>(4)
        out.add(stem)
        val plain = withoutAcute(stem)
        if (plain != stem) out.add(plain)
        if (language == ITALIAN) {
            out.add(stem + "e")
            // "dammi", "fammi", "dimmelo": "da", "fa", "di" doubling the pronoun's consonant.
            if (stem.length > MIN_VERB_STEM && stem.last() == ending.first() && !ending.first().isVowel()) out.add(stem.dropLast(1))
        }
        return out
    }

    /** [lex] lists [key] as a small word (verbs are). */
    private fun smallWord(lex: Lexicon, key: String): Boolean {
        val first = lex.find(key)
        if (first < 0) return false
        for (w in first until lex.sameKeyEnd(first)) if (lex.isLowerCase(w)) return true
        return false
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
        val key = keyOf(typed)
        val small = typed[0].isLowerCase()
        // A separable prefix and a small word: "zu|schicken", "ab|holen".
        if (small && key.substring(0, 2) in SEPARABLE_PREFIXES && germanPart(key.substring(2), swiss, last = true, small = true)) return true
        return splits(key, 0, 1, small, swiss)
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
        private const val ENGLISH = "en"
        private const val ITALIAN = "it"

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

        /** Letters before an apostrophe taken for an elision whatever they are: "l'", "qu'", "un'". */
        private const val MAX_ELISION = 2

        /** The longest word before an apostrophe looked up as an elision ("quelqu'", "lorsqu'"). */
        private const val MAX_ELIDED_WORD = 8

        /** The vowels an elision drops: "all'" for "alla", "jusqu'" for "jusque", "quest'" for "questo". */
        private val ELIDED_VOWELS = listOf("a", "e", "o", "i")

        /** Two-letter German separable prefixes, which the compound rule's three-letter parts leave out. */
        private val SEPARABLE_PREFIXES = setOf("ab", "an", "zu", "um")

        /** A word's own stem with a plural or genitive "s" ([own]) has more letters than this. */
        private const val MIN_OWN_STEM = 2

        /** The fewest letters of a verb before its pronouns ("di|me", "da|mmi"). */
        private const val MIN_VERB_STEM = 2

        /** Pronouns attached to a Spanish or Italian verb: one, or an indirect one before a direct one. */
        private class Clitics(single: List<String>, first: List<String>, second: List<String>) {
            private val all: List<String> = (single + first.flatMap { a -> second.map { b -> a + b } }).distinct().sortedByDescending { it.length }

            /** Every pronoun ending of [key], longest first. */
            fun endings(key: String): List<String> = all.filter { key.length > it.length && key.endsWith(it) }
        }

        private val CLITICS: Map<String, Clitics> = mapOf(
            "es" to Clitics(
                single = listOf("me", "te", "se", "lo", "la", "le", "nos", "os", "los", "las", "les"),
                first = listOf("me", "te", "se", "nos", "os"),
                second = listOf("lo", "la", "los", "las", "le", "les"),
            ),
            ITALIAN to Clitics(
                single = listOf("mi", "ti", "si", "ci", "vi", "lo", "la", "li", "le", "ne", "gli"),
                first = listOf("me", "te", "se", "ce", "ve", "glie"),
                second = listOf("lo", "la", "li", "le", "ne"),
            ),
        )

        private fun Char.isVowel(): Boolean = this in "aeiouàèéìòù"

        private fun withoutAcute(stem: String): String = buildString(stem.length) {
            for (c in stem) append(when (c) { 'á' -> 'a'; 'é' -> 'e'; 'í' -> 'i'; 'ó' -> 'o'; 'ú' -> 'u'; else -> c })
        }

        /** British spellings and their American forms, which the English dictionary lists. */
        private val BRITISH: List<Pair<Regex, String>> = listOf(
            Regex("(?<=\\p{L})our(?=s?$|ed$|ing$|ite$|ites$|able$|ful$|ly$|is|iz)", RegexOption.IGNORE_CASE) to "or",
            Regex("(?<=\\p{L}{2})is(?=e$|es$|ed$|ing$|ation$|ations$|er$|ers$)", RegexOption.IGNORE_CASE) to "iz",
            Regex("(?<=\\p{L})ys(?=e$|es$|ed$|ing$)", RegexOption.IGNORE_CASE) to "yz",
            Regex("(?<=\\p{L})(t|b)re(?=s?$)", RegexOption.IGNORE_CASE) to "$1er",
            Regex("(?<=\\p{L})ll(?=ed$|ing$|er$|ers$)", RegexOption.IGNORE_CASE) to "l",
            Regex("(?<=\\p{L})ogue(?=s?$)", RegexOption.IGNORE_CASE) to "og",
            Regex("(?<=def|off|lic|pret)ence(?=s?$)", RegexOption.IGNORE_CASE) to "ense",
            Regex("^grey", RegexOption.IGNORE_CASE) to "gray",
        )

        /** [typed]'s American spellings, if it looks British: each rule alone, then all of them. */
        fun britishToAmerican(typed: String): List<String> {
            val out = ArrayList<String>(2)
            var all = typed
            for ((pattern, american) in BRITISH) {
                if (!pattern.containsMatchIn(typed)) continue
                out.add(pattern.replace(typed, american))
                all = pattern.replace(all, american)
            }
            if (out.size > 1) out.add(all)
            return out
        }

        /** The dictionaries' lower-case key of [word], with every apostrophe as "'". */
        fun keyOf(word: String): String = normalizeApostrophes(word).lowercase(Locale.ROOT)

        /** [word] composed (NFC: "e" and a combining diaeresis as "ë"), with every apostrophe as "'". */
        private fun normalize(word: String): String =
            normalizeApostrophes(if (Normalizer.isNormalized(word, Normalizer.Form.NFC)) word else Normalizer.normalize(word, Normalizer.Form.NFC))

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
