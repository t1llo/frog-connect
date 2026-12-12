package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.ShippedEmoji
import xyz.beffa.frog.companion.keyboard.StripEmoji
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import xyz.beffa.frog.companion.keyboard.TextRules

/**
 * The strip after a glide, on the shipped data: the English dictionary's emoji (as GlideEngine.emojiFor
 * asks for them), [xyz.beffa.frog.companion.keyboard.StripEmoji]'s pick from the panel's catalog, and the
 * decoder's alternatives for a clean glide.
 */
class GlideEmojiTest {
    private val lexicon = GlideTestKit.shippedEnglish()
    private val kb = GlideTestKit.keyboard()
    private val decoder = GestureDecoder(GlideIndex.build(kb.chars.concatToString(), listOf(lexicon)))

    /** As GlideEngine.emojiFor and the service: the gated dictionary emoji, then the strip's pick. */
    private fun afterGlide(word: String): String? =
        ShippedEmoji.pick(word, StripEmoji.forGlidedWord(word, listOf(lexicon), listOf("en")))

    /** As the service's glideStripSlots: the word's key spelling first, then the decoder's alternatives. */
    private fun slots(word: String, candidates: List<String>, languages: List<SuggestionLanguage> = listOf(SuggestionLanguage.EN)): TextRules.StripSlots =
        GlideRules.afterGlideSlots(word, GlideRules.withKeySpelling(word, candidates, languages), afterGlide(word))

    /** Glides [word] cleanly and lays out the strip after the lift, as the service does. */
    private fun stripAfterGliding(word: String): TextRules.StripSlots {
        val trace = GlideTestKit.trace(kb, word)
        val candidates = decoder.decodeWithAlternatives(kb, trace.xs, trace.ys, trace.size, null).map { it.word }
        assertEquals(word, candidates.first())
        return slots(word, candidates)
    }

    @Test fun aGlidedWordGetsTheSameEmojiAsTypingIt() {
        // Gboard 15: the hugging face after "hello", the Europe-Africa globe after "world".
        assertEquals("🤗", afterGlide("hello"))
        assertEquals("🌍", afterGlide("world"))
        assertEquals("🍕", afterGlide("pizza"))
        assertEquals("😺", afterGlide("cat"))
        // Words without emoji keep the word between its alternatives.
        for (w in listOf("the", "would", "help", "time")) assertNull(w, afterGlide(w))
        // Nor does a glided word only a mood or greeting ties an emoji to, as after typing it.
        for (w in listOf("yo", "bro", "quick")) {
            assertTrue(w, lexicon.emojiFor(w).isNotEmpty())
            assertNull(w, afterGlide(w))
        }
        assertEquals("🦊", afterGlide("fox"))
        assertEquals("🦘", afterGlide("jump"))
    }

    @Test fun glidedHelloShowsTwoAlternativesAroundTheHuggingFace() {
        // Gboard: "helo | 🤗 | help".
        val strip = stripAfterGliding("hello")
        assertEquals("🤗", strip.emoji)
        assertEquals("", strip.words[1])
        assertEquals("${strip.words}", "helo", strip.words[0])
        assertTrue("${strip.words}", strip.words[2].isNotEmpty())
        assertTrue("${strip.words}", strip.words.none { it.equals("hello", ignoreCase = true) })
        assertEquals(-1, strip.autoIndex)
    }

    @Test fun glidedWorldShowsItsGlobeAndAGlideWithoutEmojiItsWord() {
        val world = stripAfterGliding("world")
        assertEquals("🌍", world.emoji)
        assertTrue("${world.words}", world.words[0].isNotEmpty() && world.words[2].isNotEmpty())
        // No emoji: the glided word sits between its alternatives, never bold.
        val would = stripAfterGliding("would")
        assertNull(would.emoji)
        assertEquals("would", would.words[1])
        assertEquals(-1, would.autoIndex)
    }

    /**
     * Golden, rec_glide: Gboard showed "helo | 🤗 | help" after hello in 12 of 12 runs (r14c-r19c, both
     * themes) and "works | 🌎 | worlds" after world (its modal pair). Frog offers the glided word's key
     * spelling first ("helo", GlideRules.keySpelling), then the common words the path fits best: "help"
     * ahead of anything that merely shares its first and last keys ("hero"), and "works | worlds" for
     * world, whose keys spell it. A word the person typed on exactly the glided word's keys ("helo"
     * learned, which the decoder ranks first) is not offered twice.
     */
    @Test fun recGlideAlternativesAreCommonPathPlausibleWords() {
        val capture = GlideTestKit.captureKeyboard()
        val index = GlideIndex.build(capture.chars.concatToString(), listOf(lexicon))
        fun strip(word: String, decoder: GestureDecoder): TextRules.StripSlots {
            val p = GlideTestKit.recGlidePath(word)
            val got = decoder.decodeWithAlternatives(capture, p.xs, p.ys, p.size).map { it.word }
            assertEquals(word, got.first())
            return slots(word, got)
        }
        val plain = GestureDecoder(index)
        val hello = strip("hello", plain)
        assertEquals("🤗", hello.emoji)
        assertEquals(listOf("helo", "", "help"), hello.words)
        assertEquals(listOf("works", "", "worlds"), strip("world", plain).words)

        val learned = GlideIndex.build(capture.chars.concatToString(), listOf(LearnedLexicon(listOf("helo" to 3), minCount = 3)), commonFrom = Float.NEGATIVE_INFINITY)
        assertEquals(listOf("helo", "", "help"), strip("hello", GestureDecoder(listOf(index, learned))).words)
    }

    /**
     * The key spelling (r20): the glided word's letters with each doubled letter once, in the word's
     * case, offered only when it differs from the word, has three letters or more and is plain letters.
     */
    @Test fun theKeySpellingIsTheWordsLettersWithEachRunOnce() {
        assertEquals("helo", GlideRules.keySpelling("hello"))
        assertEquals("Helo", GlideRules.keySpelling("Hello"))
        assertEquals("HELO", GlideRules.keySpelling("HELLO"))
        assertEquals("mising", GlideRules.keySpelling("missing"))
        assertEquals("bokeper", GlideRules.keySpelling("bookkeeper"))
        // Its own keys: nothing to offer.
        for (w in listOf("world", "help", "a", "")) assertNull(w, GlideRules.keySpelling(w))
        // Two letters are no word to offer.
        for (w in listOf("all", "too", "see", "Ann")) assertNull(w, GlideRules.keySpelling(w))
        // Only plain letters: no apostrophe, hyphen or digit, no accent that folds onto another key.
        for (w in listOf("we'll", "all-in", "abba1", "Müller", "café", "naïvee")) assertNull(w, GlideRules.keySpelling(w))
    }

    /**
     * r22: for [GlideRules.LONE_WORD_MS] after the lift the strip shows the typed word alone and centred,
     * as the live word was, then the word's alternatives around its emoji, as ever ("helo | 🤗 | help",
     * "works | 🌍 | worlds").
     */
    @Test fun theTypedWordShowsAloneForItsFirstFramesAfterTheLift() {
        val en = listOf(SuggestionLanguage.EN)
        val hello = GlideRules.withKeySpelling("hello", listOf("hello", "help", "hero"), en)
        for (ms in listOf(0L, 16L, GlideRules.LONE_WORD_MS - 1)) {
            assertEquals(GlideRules.liveSlots("hello"), GlideRules.afterLiftSlots("hello", hello, "🤗", ms))
        }
        assertEquals(33L, GlideRules.LONE_WORD_MS)
        for (ms in listOf(GlideRules.LONE_WORD_MS, 50L, Long.MAX_VALUE)) {
            val strip = GlideRules.afterLiftSlots("hello", hello, "🤗", ms)
            assertEquals(listOf("helo", "", "help"), strip.words)
            assertEquals("🤗", strip.emoji)
        }
        val world = GlideRules.afterLiftSlots("world", listOf("world", "works", "worlds"), "🌍", GlideRules.LONE_WORD_MS)
        assertEquals(listOf("works", "", "worlds"), world.words)
        // A clock that went back (a lift time from another clock) is no lone word.
        assertEquals(listOf("helo", "", "help"), GlideRules.afterLiftSlots("hello", hello, "🤗", -1L).words)
    }

    @Test fun theKeySpellingLeadsTheAlternativesWithAndWithoutAnEmoji() {
        val en = listOf(SuggestionLanguage.EN)
        val decoded = listOf("hello", "help", "hero", "hell")
        assertEquals(listOf("helo", "hello", "help", "hero", "hell"), GlideRules.withKeySpelling("hello", decoded, en))
        assertEquals(listOf("helo", "", "help"), GlideRules.afterGlideSlots("hello", GlideRules.withKeySpelling("hello", decoded, en), "🤗").words)
        // No emoji: the word between its key spelling and the decoder's best alternative.
        val bare = GlideRules.afterGlideSlots("hello", GlideRules.withKeySpelling("hello", decoded, en), null)
        assertEquals(listOf("helo", "hello", "help"), bare.words)
        assertNull(bare.emoji)
        assertEquals(-1, bare.autoIndex)
        // Shift at the glide's start: the key spelling in the word's case.
        val shifted = listOf("Hello", "Help", "Hero")
        assertEquals(listOf("Helo", "", "Help"), GlideRules.afterGlideSlots("Hello", GlideRules.withKeySpelling("Hello", shifted, en), "🤗").words)
        // Already there in any case (a learned "helo", the decoder's first alternative): no second one.
        for (learned in listOf("helo", "Helo")) {
            val got = GlideRules.withKeySpelling("hello", listOf("hello", learned, "help"), en)
            assertEquals(listOf("hello", learned, "help"), got)
        }
        // A word whose keys spell it, or whose key spelling has two letters, keeps the decoder's list.
        val world = listOf("world", "works", "worlds")
        assertEquals(world, GlideRules.withKeySpelling("world", world, en))
        val all = listOf("all", "alll", "ally")
        assertEquals(all, GlideRules.withKeySpelling("all", all, en))
        // Nothing decoded beside the word: the key spelling still shows.
        assertEquals(listOf("helo", "", ""), GlideRules.afterGlideSlots("hello", GlideRules.withKeySpelling("hello", listOf("hello"), en), "🤗").words)
    }

    /**
     * r20 review: the key spelling is made up, not decoded from the glide lexicon, which leaves out what the
     * blocklist flags. Collapsing the doubled letter of these ordinary words gives a string the shipped
     * English dictionary flags: the strip (as the service asks GlideEngine.hides) keeps the decoder's
     * alternatives. None of the flagged strings is spelt out here.
     */
    @Test fun aKeySpellingTheBlocklistFlagsIsNotOffered() {
        val en = listOf(SuggestionLanguage.EN)
        for (word in listOf("polls", "pools", "loops")) {
            val spelt = GlideRules.keySpelling(word)!!
            assertTrue(word, lexicon.hides(spelt))
            assertTrue(word, lexicon.hides(spelt.replaceFirstChar { it.uppercaseChar() }))
            val decoded = listOf(word, "$word-x", "$word-y")
            assertSame(word, decoded, GlideRules.withKeySpelling(word, decoded, en, lexicon::hides))
        }
        // An ordinary key spelling, or a word the dictionary lacks, is not hidden.
        for (w in listOf("helo", "wirld", "komen")) assertFalse(w, lexicon.hides(w))
        assertEquals("helo", GlideRules.withKeySpelling("hello", listOf("hello", "help"), en, lexicon::hides).first())
        // Any dictionary of the glide's languages can flag it (GlideEngine.hides asks each source).
        val other = object : GlideLexicon {
            override fun forEachWord(action: (word: String, frequency: Int) -> Unit) = Unit
            override fun hides(word: String) = word.equals("helo", ignoreCase = true)
        }
        val sources = listOf(lexicon, other)
        assertEquals(listOf("hello", "help"), GlideRules.withKeySpelling("hello", listOf("hello", "help"), en) { s -> sources.any { it.hides(s) } })
        // Core words wrap the dictionary and still ask it.
        assertTrue(CoreWords.withCoreWords("en", other)!!.hides("Helo"))
    }

    /** A key spelling the person removed from the strip (blocked, or removed since the glide) stays off it. */
    @Test fun aRemovedKeySpellingIsNotOfferedAgain() {
        val en = listOf(SuggestionLanguage.EN)
        val decoded = listOf("hello", "help", "hero")
        val history = xyz.beffa.frog.companion.keyboard.UserHistory()
        assertEquals("helo", GlideRules.withKeySpelling("hello", decoded, en, history::blocks).first())
        history.block("helo")
        assertSame(decoded, GlideRules.withKeySpelling("hello", decoded, en, history::blocks))
        assertEquals(listOf("help", "", "hero"), GlideRules.afterGlideSlots("hello", GlideRules.withKeySpelling("hello", decoded, en, history::blocks), "🤗").words)
    }

    /** Owner rule: with Schweizerdeutsch among the languages the strip offers no key spelling. */
    @Test fun noKeySpellingWithSchweizerdeutsch() {
        val decoded = listOf("hello", "help", "hero")
        for (languages in listOf(
            listOf(SuggestionLanguage.GSW),
            listOf(SuggestionLanguage.GSW, SuggestionLanguage.DE),
            listOf(SuggestionLanguage.EN, SuggestionLanguage.GSW),
        )) {
            val got = GlideRules.withKeySpelling("hello", decoded, languages)
            assertSame("$languages", decoded, got)
            assertEquals(listOf("help", "", "hero"), GlideRules.afterGlideSlots("hello", got, "🤗").words)
        }
        val kommen = listOf("kommen", "komme", "können")
        assertSame(kommen, GlideRules.withKeySpelling("kommen", kommen, listOf(SuggestionLanguage.GSW, SuggestionLanguage.DE)))
        // German alone does get it.
        assertEquals("komen", GlideRules.withKeySpelling("kommen", kommen, listOf(SuggestionLanguage.DE)).first())
    }
}
