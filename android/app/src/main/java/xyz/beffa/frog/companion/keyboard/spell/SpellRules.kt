package xyz.beffa.frog.companion.keyboard.spell

import java.util.Locale

/** A word the spell checker looks at: [text], starting at char [start] of the text it came from. */
data class SpellWord(val start: Int, val text: String) {
    val length: Int get() = text.length
}

/** What the spell checker's switches say, read once per question ([SpellPrefs.settings]). */
data class SpellSettings(
    /** Settings > Frog Keyboard > "Underline misspelled words". */
    val underline: Boolean = true,
    /** Schweizerdeutsch is one of the keyboard's languages: a dialect without a spelling, so nothing is underlined. */
    val swissGerman: Boolean = false,
    /** The keyboard's languages, primary first, whose dictionaries say what is spelled right. */
    val languages: List<String> = emptyList(),
)

/**
 * The Frog spell checker's rules, pure Kotlin: how a text splits into words ([words]), which words are never
 * underlined whatever the dictionaries say ([alwaysCorrect]), and the verdict ([isMisspelled]).
 *
 * A word is spelled right when the underline switch is off, when Schweizerdeutsch is on, when it is a
 * number or has a digit, a URL, an email address, an @mention or a #tag, has a capital inside ("iPhone"),
 * is in capitals and at most five letters long ("USA"), is shorter than two letters, is one the person
 * typed before, or one of their languages' dictionaries knows it.
 */
object SpellRules {
    /** Words in capitals up to this many letters are abbreviations ("NASA", "SBB"), never underlined. */
    const val MAX_ABBREVIATION = 5

    /** Words longer than this are never looked up (a pasted hash, a long run of letters). */
    const val MAX_WORD = 48

    /**
     * Whether [word] gets a red line: no switch, rule, learned word or dictionary says it is spelled
     * right. [typedBefore] and [inDictionary] are asked only when the cheaper rules leave it open.
     */
    fun isMisspelled(
        word: String,
        settings: SpellSettings,
        typedBefore: (String) -> Boolean,
        inDictionary: (String) -> Boolean,
    ): Boolean {
        if (!settings.underline || settings.swissGerman) return false
        if (alwaysCorrect(word)) return false
        if (typedBefore(word)) return false
        return !inDictionary(word)
    }

    /**
     * Words no dictionary needs to confirm: fewer than two letters, any digit ("2nd", "10er"), a capital
     * after a small letter within a part ("iPhone", "McDonald's", "eBay"; "Baden-Württemberg" is two plain
     * parts), all capitals up to [MAX_ABBREVIATION] letters ("USA", "SBB"), or longer than [MAX_WORD].
     */
    fun alwaysCorrect(word: String): Boolean {
        if (word.length > MAX_WORD) return true
        var letters = 0
        var capitals = 0
        var smallSeen = false
        for (c in word) {
            when {
                c.isDigit() -> return true
                c.isLetter() -> {
                    letters++
                    if (c.isUpperCase()) {
                        capitals++
                        if (smallSeen) return true
                    } else if (c.isLowerCase()) {
                        smallSeen = true
                    }
                }
                // A new part ("E-Mail", "geht's") starts without a small letter before it.
                isJoiner(c) -> smallSeen = false
            }
        }
        if (letters < 2) return true
        return capitals == letters && letters <= MAX_ABBREVIATION
    }

    /**
     * The words of [text] with where each starts, as the spell checker checks them: runs of letters, digits
     * and combining marks, joined by an apostrophe or a hyphen between two of them ("don't", "E-Mail").
     * Whatever is between whitespace and is a URL, a domain or file name, an email address, an @mention or
     * a #tag ([skipsWhole]) gives no word at all, so none of its parts is underlined.
     */
    fun words(text: CharSequence): List<SpellWord> {
        val out = ArrayList<SpellWord>()
        val n = text.length
        var i = 0
        while (i < n) {
            while (i < n && isSpace(text[i])) i++
            if (i >= n) break
            val chunkStart = i
            while (i < n && !isSpace(text[i])) i++
            addChunk(text, chunkStart, i, out)
        }
        return out
    }

    private fun addChunk(text: CharSequence, start: Int, end: Int, out: MutableList<SpellWord>) {
        var a = start
        var b = end
        while (a < b && !isWordChar(text[a]) && text[a] != '@' && text[a] != '#') a++
        while (b > a && !isWordChar(text[b - 1])) b--
        if (a >= b || skipsWhole(text.subSequence(a, b).toString())) return
        var j = a
        while (j < b) {
            if (!isWordChar(text[j])) {
                j++
                continue
            }
            val wordStart = j
            while (j < b) {
                if (isWordChar(text[j])) {
                    j++
                } else if (isJoiner(text[j]) && j + 1 < b && isWordChar(text[j + 1])) {
                    j += 2
                } else {
                    break
                }
            }
            out.add(SpellWord(wordStart, text.subSequence(wordStart, j).toString()))
        }
    }

    /**
     * A chunk of text between spaces that is no word to check: an email address or @mention ("@"), a #tag,
     * a URL ("://", "www."), or a domain or file name ("frog.app", "photo.jpg", "beffa.xyz/frog": dotted
     * parts ending in a lower-case one of two or more letters or digits). "Hallo.Wie" (a missed space before
     * a capital) and "und/oder" are words.
     */
    fun skipsWhole(chunk: String): Boolean {
        if ('@' in chunk || '#' in chunk) return true
        if ("://" in chunk || chunk.startsWith("www.", ignoreCase = true)) return true
        return '.' in chunk && DOMAIN.matches(chunk)
    }

    private val DOMAIN = Regex("""[\p{L}\p{N}_-]+(\.[\p{L}\p{N}_-]+)*\.[\p{Ll}\p{N}]{2,24}(/\S*)?""")

    /** Joins two parts of one word: apostrophes ("don't", "geht’s") and hyphens ("E-Mail"). */
    fun isJoiner(c: Char): Boolean = c == '\'' || c == '’' || c == 'ʼ' || c == '-' || c == '‐' || c == '‑'

    fun isApostrophe(c: Char): Boolean = c == '\'' || c == '’' || c == 'ʼ'

    fun isHyphen(c: Char): Boolean = c == '-' || c == '‐' || c == '‑'

    private fun isWordChar(c: Char): Boolean {
        if (Character.isLetterOrDigit(c)) return true
        val type = Character.getType(c)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isSpace(c: Char): Boolean = Character.isWhitespace(c) || Character.isSpaceChar(c)

    /**
     * [typed] is a dictionary entry written [display] spelled with an acceptable case, as the keyboard
     * accepts it (WordPredictor's own rule): as written, any case of an all-small entry ("Hallo", "HALLO"
     * for "hallo"), all capitals ("BERLIN"), or capitalised ("Hello" at a sentence start). A small-letter
     * form of a capitalised entry ("berlin", "haus") is not.
     */
    fun acceptsCase(display: String, typed: String, lowerCaseEntry: Boolean, locale: Locale): Boolean =
        display == typed || lowerCaseEntry ||
            (typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() }) ||
            typed == display.replaceFirstChar { it.titlecase(locale) }

    /** Schweizerdeutsch ("gsw") is in the keyboard's raw language list ("gsw,de"). */
    fun hasSwissGerman(languageIds: String?): Boolean =
        languageIds?.split(',')?.any { it.trim() == SWISS_GERMAN } == true

    /**
     * Swiss spelling, which writes "ss" for "ß" ("Strasse", "grüssen"): asked for by the spell checker's
     * locale ([sessionLocale]: "de_CH", "de-CH", "gsw"), or on a phone set to Switzerland or Liechtenstein
     * in any language.
     */
    fun swissSpelling(sessionLocale: String?, device: Locale): Boolean {
        val tag = sessionLocale.orEmpty().replace('_', '-')
        val country = tag.split('-').getOrNull(1)?.uppercase(Locale.ROOT)
        return country in SWISS_COUNTRIES || tag.startsWith(SWISS_GERMAN) ||
            device.country.uppercase(Locale.ROOT) in SWISS_COUNTRIES
    }

    /** Schweizerdeutsch's language id ([SuggestionLanguage] adds it). */
    const val SWISS_GERMAN = "gsw"

    private val SWISS_COUNTRIES = setOf("CH", "LI")
}
