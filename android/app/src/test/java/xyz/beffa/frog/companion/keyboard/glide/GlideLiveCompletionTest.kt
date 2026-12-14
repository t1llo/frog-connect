package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import java.io.File

/**
 * r24 (R24-05a): the live completion. With the cadence on, while the finger is on the last key of the
 * whole word the path decodes to and that word ends in a double letter, a common word that goes on from
 * it by one or two letters and is [GlideRules.LIVE_COMPLETE_PRIOR] (ln 5) commoner is the live word
 * instead: "hello" for its 4-letter prefix at the l-l rest, as Gboard's live word is (rec_glide r23c).
 * Never a word the whole word does not begin ("help" in hello), a rarer or barely commoner one, one in
 * capitals, or one the strip must not show; never for a word ending on a single letter ("man").
 */
class GlideLiveCompletionTest {
    private val kb = GlideTestKit.captureKeyboard()
    private val english = GlideIndex.build(kb.chars.concatToString(), listOf(GlideTestKit.shippedEnglish()))
    private val prefix = "hello".take(4)

    /** [word] as the live decode has it in [index]: common, fitting the path as a finished glide fits its word. */
    private fun whole(index: GlideIndex, word: String, fit: Float = -0.5f): GestureDecoder.Candidate {
        val id = index.idOf(word)
        assertTrue(word, id >= 0)
        return GestureDecoder.Candidate(word, index.prior[id] + fit, prior = index.prior[id], fit = fit, common = true)
    }

    private fun completions(index: GlideIndex, vararg words: GestureDecoder.Candidate): List<String> =
        GlideLiveGuess.completionsOf(listOf(index), words.toList()).map { it.word }

    /** A word list ranked most common first ([RankedWordList]): a word ten places up is ln 11 commoner. */
    private fun ranked(vararg words: String): GlideIndex = GlideIndex.build(kb.chars.concatToString(), listOf(RankedWordList(words.toList())))

    private val fillers = arrayOf("the", "of", "and", "to", "in", "is", "it", "you", "that")

    /** The shipped English dictionary: hello is 5.8 times as common as its 4-letter prefix (1.76 nats); help is no completion of it. */
    @Test fun helloCompletesItsPrefixInTheShippedDictionary() {
        val got = completions(english, whole(english, prefix))
        assertTrue("$got", "hello" in got && "help" !in got)
        // R: ln 5 lets hello in, 1.76 nats commoner than the prefix.
        val diff = english.prior[english.idOf("hello")] - english.prior[english.idOf(prefix)]
        assertTrue("$diff", diff >= GlideRules.LIVE_COMPLETE_PRIOR && diff < 2f)
        assertTrue(completions(english, whole(english, "help")).none { it.startsWith(prefix) })
        // A path that fits the prefix poorly completes nothing.
        assertEquals(emptyList<String>(), completions(english, whole(english, prefix, fit = -(GlideRules.LIVE_GOOD_FIT + 1f))))
    }

    @Test fun onlyAFarCommonerWordInSmallLettersAtMostTwoLettersOnCompletes() {
        // Ten places up: hello completes the prefix; three letters on ("helloes" is no word here) never.
        val ten = ranked("hello", *fillers, prefix)
        assertEquals(listOf("hello"), completions(ten, whole(ten, prefix)))
        // Rarer than the prefix, or only two places up (ln 1.5): no completion.
        val rarer = ranked("the", prefix, "hello")
        assertEquals(emptyList<String>(), completions(rarer, whole(rarer, prefix)))
        val near = ranked("the", "hello", "of", prefix)
        assertEquals(emptyList<String>(), completions(near, whole(near, prefix)))
        // In capitals: never.
        val caps = ranked("Hello", *fillers, prefix)
        assertEquals(emptyList<String>(), completions(caps, whole(caps, prefix)))
        // More than two letters on: never ("beeline" for "bee"); one letter on: "been".
        val bee = ranked("beeline", "been", *fillers, "bee")
        assertEquals(listOf("been"), completions(bee, whole(bee, "bee")))
        // A word ending on a single letter: never ("with" for "wit", "many" for "man").
        val wit = ranked("with", "many", *fillers, "wit", "man")
        assertEquals(emptyList<String>(), completions(wit, whole(wit, "wit"), whole(wit, "man")))
    }

    /** A cadence decode of the path at [at] ms after [DOWN] on [key], the finger there since [keyAt]. */
    private fun decode(at: Long, key: Char, words: List<GestureDecoder.Candidate>, completions: List<GestureDecoder.Candidate>, keyAt: Long) =
        GlideLiveGuess.Decode(words, emptyList(), emptyList(), time = DOWN + at, down = DOWN, atKey = key, length = 6f, completions = completions, keyAt = DOWN + keyAt)

    /**
     * The live word with the cadence for "he" up first, then a decode on [key] at 300 ms whose whole word
     * is the prefix and whose [completions] are given, the finger on [key] since 280 ms: whatever shows by
     * the strip's next turns, "ms from the DOWN:word".
     */
    private fun liveAfter(key: Char, completions: List<GestureDecoder.Candidate>, hidden: (String) -> Boolean = { false }): List<String> {
        val g = GlideLiveGuess()
        g.reset(listOf(SuggestionLanguage.EN), hidden)
        val he = GlideLiveGuess.Decode(listOf(whole(english, "he")), emptyList(), emptyList(), time = DOWN + 50, down = DOWN, atKey = 'e', length = 2f, spelling = listOf(whole(english, "he")))
        val shown = ArrayList<String>()
        g.next(he, DOWN + 50)?.let { shown.add("50:$it") }
        g.due(DOWN + GlideRules.LIVE_FIRST_MS)?.let { shown.add("${GlideRules.LIVE_FIRST_MS}:$it") }
        g.next(decode(300, key, listOf(whole(english, prefix)), completions, keyAt = 280), DOWN + 300)?.let { shown.add("300:$it") }
        for (t in 301L until 700L) g.due(DOWN + t)?.let { shown.add("$t:$it") }
        return shown
    }

    /**
     * Through [GlideLiveGuess]: on l the prefix's completion shows, on the strip's turn
     * [GlideRules.LIVE_CADENCE_GAP_MS] after the finger came to l (r23c: the l-l rest from 350 ms after the
     * DOWN, Gboard's hello at 464 and 482 ms from the touch), never the prefix. "help", a barely commoner
     * word, one in capitals or a hidden one leave the prefix, as before r24; so does the finger off l.
     */
    @Test fun theCompletionShowsOnTheWordsLastKeyOnly() {
        val hello = english.idOf("hello").let { GestureDecoder.Candidate("hello", english.prior[it], prior = english.prior[it], fit = 0f, common = true) }
        assertEquals(listOf("100:he", "${280 + GlideRules.LIVE_CADENCE_GAP_MS}:hello"), liveAfter('l', listOf(hello)))
        val before = listOf("100:he", "300:$prefix")
        assertEquals(before, liveAfter('k', listOf(hello)))
        assertEquals(before, liveAfter('l', listOf(hello), hidden = { it == "hello" }))
        val help = english.idOf("help").let { GestureDecoder.Candidate("help", english.prior[it] + 3f, prior = english.prior[it] + 3f, fit = 0f, common = true) }
        assertEquals(before, liveAfter('l', listOf(help)))
        val barely = hello.copy(prior = english.prior[english.idOf(prefix)] + GlideRules.LIVE_COMPLETE_PRIOR - 0.1f)
        assertEquals(before, liveAfter('l', listOf(barely)))
        assertEquals(before, liveAfter('l', listOf(hello.copy(word = "Hello"))))
        assertEquals(before, liveAfter('l', emptyList()))
    }

    /** A shipped dictionary (`assets/dict/<lang>.dict`) as the app indexes it, core words included. */
    private fun shipped(lang: String): GlideLexicon {
        val f = listOf("src/main/assets/dict/$lang.dict", "app/src/main/assets/dict/$lang.dict").map(::File).first { it.exists() }
        return CoreWords.withCoreWords(lang, f.inputStream().use(Lexicon::read).glideLexicon())!!
    }

    /**
     * Every pair the completion can fire on in [index]: each common lowercase word ending in a double
     * letter, as a live decode fitting it perfectly would have it, and its completions ("w>c").
     */
    private fun pairs(index: GlideIndex): Set<String> {
        val out = HashSet<String>()
        for (id in index.words.indices) {
            val w = index.words[id]
            if (!index.common[id] || !GlideLiveGuess.endsDoubled(w) || !w.all { it.isLowerCase() }) continue
            for (c in completions(index, GestureDecoder.Candidate(w, index.prior[id], prior = index.prior[id], fit = 0f, common = true))) out.add("$w>$c")
        }
        return out
    }

    /**
     * Review of r24: the pairs [GlideLiveGuess.completionsOf] can fire on in each shipped dictionary, and
     * in English with each other one as the app merges them (one index for all of a person's languages,
     * GlideEngine's base). French, Spanish and Portuguese have none. German has its short imperatives and
     * stems ("komm" > "kommen"/"kommt", "stell" > "stellen"...) and Dutch "will" > "willen": the live word
     * shows the far commoner inflection while the finger rests on the double letter, as for hello in
     * English; lifting there still types the word glided (the lift's decode is not the live word's).
     * Merged, a word of one language may complete one of the other ("litt" > "little", "null" > "nulla",
     * "nee" > "need"). Pinned so a dictionary or rule change that adds pairs shows up here. Schweizerdeutsch
     * has no cadence and so no completion ([noCompletionWithSchweizerdeutsch]).
     */
    @Test fun thePairsTheCompletionFiresOnInEveryShippedDictionary() {
        val en = shipped("en")
        val got = LinkedHashMap<String, Set<String>>()
        for (lang in listOf("en", "de", "fr", "es", "it", "nl", "pt")) {
            val lex = if (lang == "en") en else shipped(lang)
            got[lang] = pairs(GlideIndex.build(kb.chars.concatToString(), listOf(lex)))
            if (lang != "en") got["en+$lang"] = pairs(GlideIndex.build(kb.chars.concatToString(), listOf(en, lex)))
        }
        val english = setOf("fee>feel", "$prefix>hello", "bee>been")
        val german = setOf("stell>stellte", "stell>stellt", "stell>stellen", "dritt>dritte", "dritt>dritten", "komm>kommt", "komm>kommen")
        val expected = mapOf(
            "en" to english,
            "de" to german + setOf("all>alle", "all>alles"),
            "en+de" to english + german + "litt>little",
            "fr" to emptySet(), "en+fr" to english,
            "es" to emptySet(), "en+es" to english,
            "it" to setOf("dell>delle", "dell>della", "mass>massa"),
            "en+it" to english + setOf("dell>delle", "null>nulla"),
            "nl" to setOf("will>willen", "all>alle", "all>alles", "all>allen", "zoo>zoon", "vee>veel"),
            "en+nl" to english + setOf("vee>veel", "nee>needs", "nee>need"),
            "pt" to emptySet(), "en+pt" to english,
        )
        for ((k, v) in expected) assertEquals(k, v, got[k])
    }

    /** With Schweizerdeutsch among the languages (no cadence), no completion: the prefix stays the live word. */
    @Test fun noCompletionWithSchweizerdeutsch() {
        val g = GlideLiveGuess()
        g.reset(listOf(SuggestionLanguage.GSW, SuggestionLanguage.EN))
        val hello = english.idOf("hello").let { GestureDecoder.Candidate("hello", english.prior[it], prior = english.prior[it], fit = 0f, common = true) }
        assertEquals(prefix, g.next(decode(300, 'l', listOf(whole(english, prefix)), listOf(hello), keyAt = 280), DOWN + 300))
        assertNull(g.due(DOWN + 600))
    }

    private companion object {
        const val DOWN = 1_000L
    }
}
