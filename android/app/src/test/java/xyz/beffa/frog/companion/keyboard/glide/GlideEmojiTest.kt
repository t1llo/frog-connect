package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.ShippedEmoji
import xyz.beffa.frog.companion.keyboard.StripEmoji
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

    /** Glides [word] cleanly and lays out the strip after the lift, as the service does. */
    private fun stripAfterGliding(word: String): TextRules.StripSlots {
        val trace = GlideTestKit.trace(kb, word)
        val candidates = decoder.decodeWithAlternatives(kb, trace.xs, trace.ys, trace.size, null).map { it.word }
        assertEquals(word, candidates.first())
        return GlideRules.afterGlideSlots(word, candidates, afterGlide(word))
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
        assertTrue("${strip.words}", strip.words[0].isNotEmpty() && strip.words[2].isNotEmpty())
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
     * Golden, rec_glide (round 5): Gboard showed "helo | 🤗 | help" after hello ("helo" a word it had
     * learned from an earlier scene) and "works | 🌎 | worlds" after world. Frog offers the common
     * words the path fits best: "help" first for hello, ahead of anything that merely shares its first
     * and last keys ("hero"), and "works | worlds" for world. A word the person typed on exactly the
     * glided word's keys comes first, so with "helo" learned the strip reads "helo | 🤗 | help".
     */
    @Test fun recGlideAlternativesAreCommonPathPlausibleWords() {
        val capture = GlideTestKit.captureKeyboard()
        val index = GlideIndex.build(capture.chars.concatToString(), listOf(lexicon))
        fun strip(word: String, decoder: GestureDecoder): TextRules.StripSlots {
            val p = GlideTestKit.recGlidePath(word)
            val got = decoder.decodeWithAlternatives(capture, p.xs, p.ys, p.size).map { it.word }
            assertEquals(word, got.first())
            return GlideRules.afterGlideSlots(word, got, afterGlide(word))
        }
        val plain = GestureDecoder(index)
        val hello = strip("hello", plain)
        assertEquals("🤗", hello.emoji)
        assertEquals("help", hello.words[0])
        assertTrue("${hello.words}", hello.words[2].isNotEmpty() && hello.words[2] != "help")
        assertEquals(listOf("works", "", "worlds"), strip("world", plain).words)

        val learned = GlideIndex.build(capture.chars.concatToString(), listOf(LearnedLexicon(listOf("helo" to 3), minCount = 3)), commonFrom = Float.NEGATIVE_INFINITY)
        assertEquals(listOf("helo", "", "help"), strip("hello", GestureDecoder(listOf(index, learned))).words)
    }
}
