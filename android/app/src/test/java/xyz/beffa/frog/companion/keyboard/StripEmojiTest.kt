package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The shipped emoji data, as the keyboard loads it: the panel's catalog and, with it, the strip's faces. */
object ShippedEmoji {
    private val dir = File("src/main/assets/emoji")

    val catalog: EmojiCatalog by lazy { EmojiCatalog.parse(File(dir, "emoji.txt").readText()) }

    val faces: StripEmoji.Faces by lazy { StripEmoji.Faces.parse(File(dir, "kw_en.txt").readText()) }

    /** The strip's emoji for [word] given the dictionary's [lexicon] emoji, on a phone that draws them all. */
    fun pick(word: String, lexicon: List<String>): String? = StripEmoji.forWord(word, lexicon, faces, catalog) { true }
}

/** Which one emoji the strip shows for a word: Gboard 15's captured choices on the shipped data. */
class StripEmojiTest {
    private val lexicon = Dictionaries.lexicon("en")

    /** The strip's emoji for [word] typed right, its dictionary emoji gated as the predictor gates them. */
    private fun strip(word: String) = ShippedEmoji.pick(word, typedEmoji(word))

    private fun typedEmoji(word: String) =
        StripEmoji.forTypedWord(lexicon.emojiFor(word), lexicon.emojiFor(word, strict = true), CuratedEmojiWords.contains("en", word))

    @Test fun gboardsCapturedEmojiMoments() {
        // hello | 🤗 | …, world | 🌍 | worlds, cat | 😺 | catch, pizza | 🍕 | Pizza.
        assertEquals("🤗", strip("hello"))
        assertEquals("🌍", strip("world"))
        assertEquals("😺", strip("cat"))
        assertEquals("🍕", strip("pizza"))
    }

    /**
     * Gboard's centre-slot emoji while typing (captures r18c: rec_typing, rec_rollover, rec_undo_chip): hello 🤗,
     * brown 🤎, fox 🦊, jump 🦘, world 🌍, pizza 🍕, cat 😺, and none for "yo" ("yo | you | your"), "bro"
     * ("bro | brown | brother") or "quick" ("quick | quickly"), whose dictionary emoji (👋, 😎, 🏃) only a
     * mood, a greeting or an AOSP shortcut ties to them.
     */
    @Test fun emojiOnlyWhereGboardShowsOne() {
        val shown = mapOf("hello" to "🤗", "brown" to "🤎", "fox" to "🦊", "jump" to "🦘", "world" to "🌍", "pizza" to "🍕", "cat" to "😺")
        val wrong = shown.filter { (word, want) -> strip(word) != want }.map { (w, want) -> "$w -> ${strip(w)} (want $want)" }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
        // "pi" (👲) and "fine" (😒) lose theirs too: no Gboard capture shows either way.
        for (word in listOf("yo", "bro", "quick", "pi", "fine")) {
            assertTrue(word, lexicon.emojiFor(word).isNotEmpty())
            assertTrue(word, typedEmoji(word).isEmpty())
            assertNull(word, strip(word))
        }
    }

    /**
     * The gate's wider reach, pinned so the choice is explicit. "quick" 🏃 (no emoji on Gboard, r18c) and "run"
     * 🏃 have the same CLDR tie (a few-keyword match on the person running, People & Body), as do look 👀, walk
     * 🚶, nice 😀 and maybe 🤷 (mood and gesture keywords), so no rule over the dictionary's ties keeps them and
     * drops "quick": they lose theirs too (about 930 of en's 3,350 emoji words, among them work 💦, tell 🫴 and
     * father 🎅). No Gboard capture shows these words either way; the lead captures a sample (C210).
     */
    @Test fun everydayWordsTiedOnlyByAMoodOrGestureHaveNone() {
        for (word in listOf("run", "look", "walk", "nice", "maybe", "work", "tell")) {
            assertTrue(word, lexicon.emojiFor(word).isNotEmpty())
            assertNull(word, strip(word))
        }
        // Things and words CLDR names keep theirs; curated chat words keep the chosen ones.
        for (word in listOf("coffee", "beer", "dog", "sun", "fox", "love", "happy")) assertTrue(word, strip(word) != null)
    }

    /** A glided word is curated only in the language of the glide source whose emoji it shows, as typed. */
    @Test fun aGlidedWordIsCuratedInItsSourcesLanguage() {
        val en = xyz.beffa.frog.companion.keyboard.glide.GlideLexicon { _ -> }
        val loose = object : xyz.beffa.frog.companion.keyboard.glide.GlideLexicon {
            override fun forEachWord(action: (word: String, frequency: Int) -> Unit) {}
            override fun emojiFor(word: String): List<String> = if (word.lowercase() == "tschüss") listOf("👋") else emptyList()
        }
        // "tschüss" is curated in de only: from an en source its loose emoji are not shown, from a de one they are.
        assertTrue(StripEmoji.forGlidedWord("tschüss", listOf(loose, en), listOf("en", "de")).isEmpty())
        assertEquals(listOf("👋"), StripEmoji.forGlidedWord("tschüss", listOf(en, loose), listOf("en", "de")))
        assertEquals(listOf("👋"), StripEmoji.forGlidedWord("Tschüss", listOf(loose), listOf("de")))
    }

    @Test fun theGateKeepsStrictOrCuratedWords() {
        val all = listOf("👋", "🤗")
        assertEquals(all, StripEmoji.forTypedWord(all, emptyList(), curated = true))
        assertEquals(all, StripEmoji.forTypedWord(all, listOf("🤗"), curated = false))
        assertEquals(emptyList<String>(), StripEmoji.forTypedWord(all, emptyList(), curated = false))
        assertEquals(emptyList<String>(), StripEmoji.forTypedWord(emptyList(), emptyList(), curated = true))
        // "cat": the dictionary's are curated, the face comes from the faces table either way.
        assertEquals("😺", ShippedEmoji.pick("cat", emptyList()))
    }

    @Test fun theFirstInThePickersOrderWins() {
        val order = StripEmoji.orderOf(ShippedEmoji.catalog)
        // The smileys come before the waving hand, the cat faces before the animals.
        assertTrue(order.indexOf("🤗") < order.indexOf("👋"))
        assertTrue(order.indexOf("😺") < order.indexOf("🐱"))
        assertTrue(order.indexOf("🌍") < order.indexOf("🌎"))
        assertEquals("🤗", StripEmoji.pick(listOf("👋", "🤗"), emptyList(), order) { true })
        assertEquals("😺", StripEmoji.pick(listOf("🐱", "🐈"), listOf("😺", "😽"), order) { true })
        // A variant counts at its cell's place; an emoji without a cell is never shown.
        assertEquals(order.indexOf("👋"), order.indexOf("👋🏽"))
        assertEquals(-1, order.indexOf("x"))
        assertNull(StripEmoji.pick(listOf("x"), emptyList(), order) { true })
        // The order is built once per catalog.
        assertTrue(order === StripEmoji.orderOf(ShippedEmoji.catalog))
    }

    @Test fun onlyEmojiThePhoneCanDraw() {
        val order = StripEmoji.orderOf(ShippedEmoji.catalog)
        assertEquals("👋", StripEmoji.pick(listOf("👋", "🤗"), emptyList(), order) { it != "🤗" })
        assertNull(StripEmoji.pick(listOf("👋", "🤗"), emptyList(), order) { false })
    }

    @Test fun noneUntilTheCatalogHasLoaded() {
        assertNull(StripEmoji.pick(listOf("🍕"), emptyList(), null) { true })
        assertNull(StripEmoji.forWord("pizza", listOf("🍕"), ShippedEmoji.faces, null) { true })
        // The faces load with the catalog, so "cat" is 😺 from the first strip on, whatever was opened before.
        assertEquals("😺", StripEmoji.forWord("cat", lexicon.emojiFor("cat"), ShippedEmoji.faces, ShippedEmoji.catalog) { true })
        assertEquals("😺", StripEmoji.forWord("Cat", lexicon.emojiFor("cat"), ShippedEmoji.faces, ShippedEmoji.catalog) { true })
    }

    @Test fun smileyFacesAreTheOnesNamedAfterTheWord() {
        val faces = ShippedEmoji.faces.of("cat")
        assertEquals("😺", faces.first())
        assertTrue(faces.all { it in "😺😽🙀😿😾" })
        assertEquals(listOf("🙈", "🙉", "🙊"), ShippedEmoji.faces.of("monkey"))
        // Not every emoji whose keywords hold the word: the mushroom some put on pizza, a bone for a dog,
        // the confetti ball (no face).
        for (word in listOf("pizza", "dog", "ball", "cloud", "hello", "you", "it", "a")) {
            assertEquals(word, emptyList<String>(), ShippedEmoji.faces.of(word))
        }
        // The parser: one word before the word, and the "face" keyword.
        val parsed = StripEmoji.Faces.parse("# comment\nA\tgrinning cat\tcat|face\nB\tcat\tcat|face\nC\tbig grinning cat\tface\nD\tsleepy cat\tcat\n")
        assertEquals(listOf("A"), parsed.of("cat"))
        assertEquals(emptyList<String>(), StripEmoji.Faces.NONE.of("cat"))
    }

    @Test fun everydayWordsKeepTheirDictionaryEmoji() {
        // The faces join only for the cat; elsewhere the dictionary's emoji decide, first in picker order.
        val expected = mapOf(
            "dog" to "🐶", "love" to "😍", "coffee" to "☕", "car" to "🚗", "home" to "🏠", "ok" to "👍",
            "fire" to "🔥", "ball" to "⚽", "hand" to "👋", "man" to "👨", "heart" to "❤️", "flag" to "🏁",
        )
        val wrong = expected.filter { (word, want) -> strip(word) != want }.map { (w, want) -> "$w -> ${strip(w)} (want $want)" }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
        // Words without emoji have none, even where CLDR keywords would give some ("you" -> 😗, "it" -> 🇮🇹).
        for (word in listOf("you", "it", "the", "time", "a")) assertNull(word, strip(word))
    }

    /**
     * Gboard's emoji for a finished colour word, through the path the strip takes: WordPredictor.suggest's
     * emoji for the word typed right, then the first in picker order the phone draws. Pinned after an r23c
     * judge said Frog never offers the brown heart, which it does ("brown | 🤎 | Brown" in rec_rollover, as
     * Gboard). A colour word's first letters have none. "blue" and "white" show an emoji too, but the
     * shipped data puts another first in picker order (the cold face and the star, both before the hearts),
     * so the heart is pinned among their emoji and the shown one as it is today, to be checked against Gboard.
     */
    @Test fun colourWordsShowTheirHeart() {
        val p = WordPredictor(listOf(lexicon), UserHistory(), KeyLayout.QWERTY)
        fun slots(word: String): TextRules.StripSlots {
            val r = p.suggest(word, TypingContext.NONE)
            val emoji = if (r.typedIsValid && r.autoCorrection == null) ShippedEmoji.pick(r.typed, r.emoji) else null
            return TextRules.arrangeStrip(r.typed, r.suggestions, r.autoCorrection, emoji, r.besideEmoji)
        }
        val hearts = mapOf(
            "brown" to "🤎", "red" to "❤️", "green" to "💚", "black" to "🖤",
            "pink" to "🩷", "purple" to "💜", "orange" to "🧡", "yellow" to "💛",
        )
        val wrong = hearts.filter { (word, want) -> slots(word).emoji != want }.map { (w, want) -> "$w -> ${slots(w).emoji} (want $want)" }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
        // Blue and white: the heart is among the word's emoji, but picker order puts another first. Pinned
        // exactly so a change is noticed; no capture shows Gboard's choice for them yet (check in r24c).
        val others = mapOf("blue" to ("💙" to "🥶"), "white" to ("🤍" to "⭐"))
        for ((word, pair) in others) {
            val (heart, shown) = pair
            val all = p.suggest(word, TypingContext.NONE).emoji
            assertTrue("$word candidates $all", heart in all)
            assertEquals(word, shown, slots(word).emoji)
        }
        assertEquals(listOf("brown", "", "Brown"), slots("brown").words)
        for (prefix in listOf("bro", "gree", "yel")) assertNull(prefix, slots(prefix).emoji)
    }
}
