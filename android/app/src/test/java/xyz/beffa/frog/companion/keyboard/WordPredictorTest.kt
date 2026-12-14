package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Corrections, completions and predictions against the real bundled dictionaries. */
class WordPredictorTest {
    private fun english(history: UserHistory = UserHistory()) =
        WordPredictor(listOf(Dictionaries.lexicon("en")), history, KeyLayout.QWERTY)

    private val en = english()

    private fun auto(typed: String, context: TypingContext = TypingContext.NONE, p: WordPredictor = en) =
        p.suggest(typed, context).autoCorrection

    @Test fun correctsCommonTypos() {
        val cases = mapOf(
            "teh" to "the", "helo" to "hello", "recieve" to "receive", "tgis" to "this", "Teh" to "The",
            "jsut" to "just", "waht" to "what", "thw" to "the", "becuase" to "because", "definately" to "definitely",
            "tommorow" to "tomorrow", "beutiful" to "beautiful", "accomodate" to "accommodate", "goign" to "going",
            "realy" to "really", "seperate" to "separate", "untill" to "until", "wich" to "which", "freind" to "friend",
            "happend" to "happened", "becaus" to "because", "rythm" to "rhythm",
        )
        val wrong = cases.filter { (typed, want) -> auto(typed) != want }.map { (t, w) -> "$t -> ${auto(t)} (want $w)" }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
    }

    @Test fun addsApostrophesAndCapitalisesI() {
        assertEquals("I'm", auto("im"))
        assertEquals("I", auto("i"))
        assertEquals("I'll", auto("ill"))
        assertEquals("don't", auto("dont"))
        assertEquals("can't", auto("cant"))
        assertEquals("you're", auto("youre"))
        assertEquals("I've", auto("ive"))
        assertEquals("I'm", auto("Im"))
        // "seriously ill": the context expects the word, so it stays.
        assertNull(auto("ill", TypingContext("seriously", "is")))
    }

    /** The unambiguous English contractions Hex forces, typed without the apostrophe. */
    @Test fun addsTheApostropheToUnambiguousContractions() {
        val pairs = mapOf(
            "thats" to "that's", "shes" to "she's", "hes" to "he's", "youll" to "you'll", "theyd" to "they'd",
            "theyll" to "they'll", "whod" to "who'd", "thered" to "there'd", "thatll" to "that'll", "therell" to "there'll",
            "whatll" to "what'll", "cmon" to "c'mon", "mightnt" to "mightn't",
        )
        val wrong = ArrayList<String>()
        for ((typed, want) in pairs) {
            for (context in listOf(TypingContext.NONE, TypingContext.START, TextRules.typingContext("I think "))) {
                if (auto(typed, context) != want) wrong.add("$typed -> ${auto(typed, context)} (want $want)")
            }
            val capital = typed.replaceFirstChar(Char::titlecase)
            if (auto(capital, TypingContext.START) != want.replaceFirstChar(Char::titlecase)) wrong.add("$capital -> ${auto(capital, TypingContext.START)}")
            // Typed with its apostrophe, the contraction is a word Space leaves alone.
            if (auto(want) != null) wrong.add("$want -> ${auto(want)}")
        }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
    }

    /**
     * Contractions that are words of their own keep their behaviour: "its" stays "its" at a field start (the
     * eval's trap), and so do "were", "wed", "well", "hell" and "shell"; the AOSP whitelist still makes "ill",
     * "id" and "lets" the contraction, and each is offered in the strip.
     */
    @Test fun ambiguousContractionsAreUnchanged() {
        for (word in listOf("its", "were", "wed", "well", "hell", "shell")) {
            for (context in listOf(TypingContext.NONE, TypingContext.START)) assertNull("$word in $context", auto(word, context))
        }
        assertEquals("I'll", auto("ill"))
        assertEquals("I'd", auto("id"))
        assertEquals("let's", auto("lets"))
        for ((word, contraction) in listOf("its" to "it's", "were" to "we're", "well" to "we'll", "hell" to "he'll")) {
            assertTrue(word, en.suggest(word, TypingContext.NONE).suggestions.contains(contraction))
        }
    }

    /** Brand and tech words the AOSP lists lack, written as their makers write them (build_dictionaries CURATED_NAMES). */
    @Test fun knowsBrandAndTechWordsWithTheirCasing() {
        val names = listOf("ChatGPT", "GitHub", "Covid", "TikTok", "OpenAI", "Nvidia", "Kyiv", "Spotify", "Venmo", "AirPods", "MacBook")
        for (name in names) {
            assertEquals(name, auto(name.lowercase()))
            assertNull(name, auto(name))
        }
        for (lang in listOf("fr", "es", "it", "pt")) {
            val p = predictor(lang, if (lang == "fr") KeyLayout.AZERTY else KeyLayout.QWERTY)
            for (name in listOf("ChatGPT", "TikTok", "Covid")) assertEquals("$lang $name", name, auto(name.lowercase(), p = p))
        }
        for (word in listOf("hashtag", "memes", "livestream", "unfollow", "chatbot")) assertNull(word, auto(word))
    }

    /**
     * A 2- or 3-letter non-word is corrected by margin: to the word one slip onto a touching key away, on the
     * first letter too, that its context makes clearly likelier than every other such word (the probes from
     * Hex's noisy-tap benchmark), never to one of two words about as likely, and never when it is a word.
     */
    @Test fun correctsShortNonWordsByMargin() {
        assertEquals("you", auto("uou", TextRules.typingContext("did ")))
        assertEquals("of", auto("kf", TextRules.typingContext("the sound ")))
        assertEquals("or", auto("lr", TextRules.typingContext("any gender ")))
        assertEquals("to", auto("tk", TextRules.typingContext("I want ")))
        assertEquals("is", auto("ks", TextRules.typingContext("it ")))
        assertEquals("The", auto("Rhe", TypingContext.START))
        // "yes" or "eggs" mid-sentence: neither is clearly likelier, so the letters stay. A message often starts
        // with "yes" (1.7% of sentence starts, "eggs" far rarer), so there it is.
        assertNull(auto("ges", TypingContext.NONE))
        assertEquals("yes", auto("ges", TypingContext.START))
        // Words, however likely a word next to them would be.
        for ((word, before) in listOf("if" to "the sound ", "us" to "did ", "be" to "I want ", "or" to "it ", "ok" to "")) {
            assertNull(word, auto(word, TextRules.typingContext(before)))
        }
    }

    /**
     * Chat forms and interjections stay as typed, as on Gboard, though each is one slip from a common word:
     * the curated chat words are words, a short non-word never becomes a shorter word ("hby" -> "by",
     * German "mmn" -> "mm") and a 2-letter one changes one letter at most ("ew" is not "we").
     */
    @Test fun shortChatFormsStayAsTyped() {
        val contexts = listOf(TypingContext.NONE, TypingContext.START, TextRules.typingContext("ok "))
        val cases = mapOf(
            predictor("en") to "aw ew ye ik ui js ie hr hw sm hbu wbu yea xo ofc welp hby",
            predictor("it") to "ke xke pk",
            predictor("fr", KeyLayout.AZERTY) to "ds",
            predictor("pt") to "td",
            predictor("es", KeyLayout.QWERTY_ES) to "ke",
            predictor("de", KeyLayout.QWERTZ_UMLAUT) to "mmn",
        )
        val wrong = ArrayList<String>()
        for ((p, words) in cases) {
            for (word in words.split(' ')) {
                for (context in contexts) auto(word, context, p)?.let { wrong.add("$word in $context -> $it") }
            }
        }
        assertTrue(wrong.joinToString(), wrong.isEmpty())
    }

    @Test fun itsBecomesItIsAfterAVerbOfThinkingOrSaying() {
        // The sentence scene: "I think its fine." -> "I think it's fine.", as on Gboard.
        assertEquals("it's", auto("its", TextRules.typingContext("I think ")))
        for (before in listOf("I guess ", "I hope ", "I believe ", "I suppose ", "I bet ", "I'm sure ", "I know ", "she said ")) {
            assertEquals(before, "it's", auto("its", TextRules.typingContext(before)))
        }
        assertEquals("It's", auto("Its", TextRules.typingContext("I Think ")))
        // Alone at a field or sentence start it stays: the eval's standalone "its".
        assertNull(auto("its"))
        assertNull(auto("its", TypingContext.START))
        assertNull(auto("its", TextRules.typingContext("I think so. ")))
        // A possessive stays: after a verb's object, a preposition or a conjunction.
        for (before in listOf("the dog wagged ", "the company and ", "on ", "the city lost ", "one of ")) {
            assertNull(before, auto("its", TextRules.typingContext(before)))
        }
        // A possessive after a thing that says or knows, or after "make sure": "the company said its results".
        for (before in listOf("the company said ", "the report said ", "make sure ", "makes sure ", "we know ")) {
            val want = if (before == "we know ") "it's" else null
            assertEquals(before, want, auto("its", TextRules.typingContext(before)))
        }
        // Someone who writes "its" there on purpose keeps it (an undone correction counts as explicit).
        val keeps = UserHistory().apply { learn("its", "think", UserHistory.EXPLICIT) }
        assertNull(auto("its", TextRules.typingContext("I think "), english(keeps)))
        // Writing the possessive elsewhere, however often, does not turn the correction off.
        val possessive = UserHistory().apply {
            repeat(5) {
                learn("its", "wagged", beforePrevious = "dog")
                learn("its", null)
            }
        }
        assertEquals("it's", auto("its", TextRules.typingContext("I think "), english(possessive)))
    }

    @Test fun leavesValidWordsAndChatSpellingAlone() {
        for (word in listOf("the", "pizza", "hello", "lol", "gonna", "thx", "ok", "gmail", "wanna", "hey", "a", "Pizza",
            "selfie", "u", "www", "http", "tbh", "omw")) {
            assertNull(word, auto(word))
        }
        assertTrue(en.suggest("pizza", TypingContext.NONE).typedIsValid)
    }

    @Test fun neverCorrectsCapsDigitsOrKeptWords() {
        val teh = en.suggest("TEH", TypingContext.NONE)
        assertNull(teh.autoCorrection)
        assertEquals("THE", teh.suggestions.first())
        assertNull(auto("NASA"))
        assertNull(auto("4u"))
        assertNull(auto("b4"))
        val kept = UserHistory().apply { learn("teh", null, UserHistory.EXPLICIT) }
        assertNull(auto("teh", p = english(kept)))
        assertNull(en.suggest("teh", TypingContext.NONE, allowAutoCorrect = false).autoCorrection)
    }

    @Test fun fixesTheCaseOfNamesAndDays() {
        assertEquals("Monday", auto("monday"))
        assertEquals("London", auto("london"))
        assertNull(auto("Monday"))
    }

    @Test fun offersCompletionsAndTheCapitalOnlyBesideTheEmoji() {
        val th = en.suggest("th", TypingContext.NONE)
        assertNull(th.autoCorrection)
        assertTrue(th.suggestions.take(3).containsAll(listOf("the", "that")))
        val pizza = en.suggest("pizza", TypingContext.NONE)
        assertEquals("Pizza", pizza.besideEmoji)
        assertTrue("${pizza.suggestions}", pizza.suggestions.none { it.equals("pizza", ignoreCase = true) })
        assertEquals("Tomorrow", en.suggest("Tomorr", TypingContext.NONE).suggestions.first())
    }

    @Test fun predictsTheNextWordFromContext() {
        assertTrue(en.predict(TypingContext("are", "how")).take(3).contains("you"))
        assertEquals("for", en.predict(TypingContext("you", "thank")).first())
        assertEquals("to", en.predict(TypingContext("going", "I'm")).first())
        assertEquals("I", en.predict(TypingContext.START).first())
        // Unknown context backs off to common words, so the strip keeps three.
        assertEquals(3, en.predict(TypingContext("zxqv")).size)
        assertEquals(3, en.predict(TypingContext.NONE).size)
    }

    @Test fun contextPicksTheLikelierCorrection() {
        // "thank yuo" -> "you"; "how are yoi" -> "you".
        assertEquals("you", auto("yuo", TypingContext("thank")))
        assertEquals("you", auto("yoi", TypingContext("are", "how")))
    }

    @Test fun restoresGermanUmlautsAndEszett() {
        val de = WordPredictor(listOf(Dictionaries.lexicon("de")), UserHistory(), KeyLayout.QWERTZ)
        assertEquals("für", auto("fuer", p = de))
        assertEquals("über", auto("uber", p = de))
        assertEquals("müssen", auto("mussen", p = de))
        assertEquals("schön", auto("schoen", p = de))
        assertEquals("tschüss", auto("tschuss", p = de))
        assertEquals("Zürich", auto("zuerich", p = de))
        assertNull(auto("schon", p = de))
        assertTrue(de.predict(TypingContext("ich")).isNotEmpty())
    }

    @Test fun typesInTwoLanguagesAtOnce() {
        val p = WordPredictor(listOf(Dictionaries.lexicon("en"), Dictionaries.lexicon("de")), UserHistory(), KeyLayout.QWERTY)
        assertNull(auto("danke", p = p))
        assertNull(auto("the", p = p))
        assertEquals("für", auto("fuer", p = p))
        assertEquals("the", auto("teh", p = p))
        // German typing shifts the mix toward German: "ich" stays, "Haus" is offered for "haus".
        repeat(5) { p.noteCommitted("und") }
        assertNull(auto("ich", p = p))
    }

    @Test fun learnsThePersonsWords() {
        val history = UserHistory()
        val p = english(history)
        assertEquals("till", auto("tillo", p = p))
        history.learn("Tillo", null, UserHistory.EXPLICIT)
        // Their word is kept as they write it: valid as typed, capitalised like a name otherwise.
        assertNull(auto("Tillo", p = p))
        assertEquals("Tillo", auto("tillo", p = p))
        assertTrue(p.suggest("till", TypingContext.NONE).suggestions.contains("Tillo"))
        assertEquals("Tillo", auto("Tilo", p = p))
        history.learn("frogger", null, UserHistory.EXPLICIT)
        assertNull(auto("frogger", p = p))
    }

    /**
     * Gboard's typo_helo scene: "helo" was left in the field as it closed, and from that one keep Gboard leaves
     * "helo" alone ("helo | hello | help", nothing bold). Kept once, the word stays as typed while the strip
     * still offers "hello" in the centre, and it stays modest: no completion of "he" or "hel" before the
     * dictionary's words, no correction for another typo, no next word.
     */
    @Test fun aKeptWordStaysAsTypedAndModest() {
        val history = UserHistory()
        val p = english(history)
        val context = TextRules.typingContext("hello how are you ")
        val heBefore = p.suggest("he", context).suggestions.take(2)
        val helBefore = p.suggest("hel", context).suggestions.take(2)
        val predicted = p.predict(context)
        assertEquals("hello", auto("helo", context, p))
        // What the keyboard does as the field closes: the word is learned once, in its context, and kept.
        history.learn("helo", context.previous, 1, context.sentenceStart, context.secondWord)
        history.keep("helo")
        for (typed in listOf("helo", "Helo")) {
            for (where in listOf(context, TypingContext.START, TypingContext.NONE)) {
                val r = p.suggest(typed, where)
                assertNull("$typed in $where", r.autoCorrection)
                val strip = TextRules.arrangeStrip(r.typed, r.suggestions, r.autoCorrection)
                assertEquals(typed, strip.words[0])
                assertEquals(TextRules.matchCase("hello", typed), strip.words[1])
                assertEquals("nothing bold", -1, strip.autoIndex)
            }
        }
        assertEquals(heBefore, p.suggest("he", context).suggestions.take(2))
        assertEquals(helBefore, p.suggest("hel", context).suggestions.take(2))
        assertTrue(p.suggest("hel", context).suggestions.first() != "helo")
        // Kept once, it completes no shorter word anywhere, however few words compete.
        for (typed in listOf("h", "he", "hel")) {
            for (where in listOf(context, TypingContext.START, TypingContext.NONE)) {
                assertFalse("$typed in $where", p.suggest(typed, where).suggestions.contains("helo"))
            }
        }
        assertTrue(auto("hwlo", context, p) != "helo")
        assertTrue(auto("hrlo", TypingContext.NONE, p) != "helo")
        assertEquals(predicted, p.predict(context))
        // Typed again (Space keeps it now), it becomes one of the person's words like any other.
        history.learn("helo", null)
        assertTrue(p.suggest("hel", context).suggestions.contains("helo"))
        // Deleting the learned words (the eval's reset) forgets it.
        history.clear()
        assertEquals("hello", auto("helo", context, p))
    }

    /** The strip [p] shows for [typed] in [context], as the keyboard arranges it (emoji from the shipped data). */
    private fun stripOf(p: WordPredictor, typed: String, context: TypingContext): TextRules.StripSlots {
        val r = p.suggest(typed, context)
        val emoji = if (r.typedIsValid && r.autoCorrection == null) ShippedEmoji.pick(typed, r.emoji) else null
        return TextRules.arrangeStrip(typed, r.suggestions, r.autoCorrection, emoji, r.besideEmoji)
    }

    /**
     * The capture's scenes in their order (tools' capture.py), as Frog learns from them: each scene's field
     * closes with its last word kept as typed ([SuggestionEngine.keep]), Space commits its autocorrection, a
     * glided word is learned as committed. [atTyping] sees the rec_typing scene's context once
     * "hello how are you teh " is typed, before "helo" (later deleted) and "world".
     */
    private fun captureRun(p: WordPredictor, history: UserHistory, atTyping: (TypingContext) -> Unit) {
        fun type(text: String): TypingContext {
            var context = TypingContext.START
            for (word in text.split(' ')) {
                val committed = p.suggest(word, context).autoCorrection ?: word
                history.learn(committed, context.previous, 1, context.sentenceStart, context.secondWord)
                context = context.then(committed)
            }
            return context
        }
        fun keep(word: String, context: TypingContext) {
            val corrected = p.suggest(word, context).autoCorrection
            history.learn(word, context.previous, 1, context.sentenceStart, context.secondWord)
            if (corrected != null && !SuggestionEngine.sameSpelling(corrected, word)) history.keep(word)
        }
        keep("th", TypingContext.START) // typing_partial
        keep("helo", TypingContext.START) // typo_helo
        type("teh") // autocorrect_teh
        type("how are") // nextword
        type("i think its fine") // sentence
        keep("pizza", type("i love")) // emoji_suggest
        type("hello world") // glide_hello_world
        val context = type("hello how are you teh") // rec_typing
        atTyping(context)
        keep("world", context)
        type("hello world") // rec_glide
    }

    /**
     * Gboard learns modestly, as its rec_typing strips show after the capture's scenes. In the first run
     * ("hello" and "how" used twice, "helo" kept once) the learned words do not yet complete a prefix before
     * the dictionary's words for "the ...": hel / hell / help, h / house / hospital. In the second run
     * ("hello" used five times, "how" four, "helo" kept twice) they do: hel / hello / hell, he / hello / hell,
     * h / how / house, while the kept "helo" completes nothing and is never offered in capitals.
     */
    @Test fun learningStaysModestLikeGboardsInTheCapturedTypingScene() {
        val history = UserHistory()
        val p = english(history)
        captureRun(p, history) { context ->
            assertEquals(TypingContext("the", "you", third = "are"), context)
            assertEquals(StripSlotsOf("helo", "hello", "help"), stripOf(p, "helo", context))
            assertEquals("help", stripOf(p, "hel", context).words[1])
            assertEquals("house", stripOf(p, "h", context).words[1])
            assertTrue(listOf("hel", "he", "h").none { "hello" in stripOf(p, it, context).words.take(2) })
            assertEquals(StripSlotsOf("w", "way", "whole"), stripOf(p, "w", context))
        }
        captureRun(p, history) { context ->
            assertEquals(2, history.count("helo"))
            assertEquals(StripSlotsOf("helo", "hello", "help"), stripOf(p, "helo", context))
            for ((typed, centre) in listOf("hel" to "hello", "he" to "hello")) {
                val strip = stripOf(p, typed, context)
                assertEquals(typed, listOf(typed, centre), strip.words.take(2))
                assertTrue("$typed: ${strip.words}", strip.words.none { it.equals("helo", ignoreCase = true) })
            }
            assertEquals(StripSlotsOf("h", "how", "house"), stripOf(p, "h", context))
            // "w" -> world, where Gboard shows what / with after "teh ": Frog committed "the", and "the world" is
            // the dictionary's own third "the w..." word (after way, whole), which four uses put first, as "how"
            // for "h". The learned "the world" barely counts on one letter ([aLearnedPairDoesNotTakeOverOneLetter]).
            assertEquals("world", stripOf(p, "w", context).words[1])
        }
    }

    /**
     * A word used once or twice does not outrank a dictionary word 20 times likelier on a one- or two-letter
     * prefix: "hello" (8.5) under "he" (5.3) for "h", "world" (8.2) under "was" (5.2) for "w".
     */
    @Test fun aWordUsedTwiceNeverJumpsAFarLikelierWord() {
        val history = UserHistory()
        val p = english(history)
        val fresh = english()
        repeat(2) {
            history.learn("hello", null)
            history.learn("world", null)
        }
        for (typed in listOf("h", "he", "w", "wo")) {
            assertEquals(typed, fresh.suggest(typed, TypingContext.NONE).suggestions.take(2), p.suggest(typed, TypingContext.NONE).suggestions.take(2))
        }
        // Used often, it is completed first: "he" -> hello.
        repeat(3) { history.learn("hello", null) }
        assertEquals("hello", p.suggest("he", TypingContext.NONE).suggestions.first())
    }

    /**
     * rec_typing dark: Gboard, having written "teh world" once (and "world" four times), predicts "world" after
     * "teh " but completes "teh w" with what / with, and "teh wor" with world. A pair used once at most doubles
     * a word on one or two letters, and counts fully from three on and for the next word.
     */
    @Test fun aLearnedPairDoesNotTakeOverOneLetter() {
        val history = UserHistory()
        val p = english(history)
        val fresh = english()
        val teh = TypingContext("teh", "you", third = "are")
        repeat(3) { history.learn("world", "hello") }
        history.learn("teh", "you", 1, beforePrevious = "are")
        history.keep("teh")
        history.learn("world", "teh", 1, beforePrevious = "you")
        assertEquals("world", p.predict(teh).first())
        val w = p.suggest("w", teh).suggestions
        assertEquals("$w", fresh.suggest("w", teh).suggestions.first(), w.first())
        assertEquals("world", p.suggest("wor", teh).suggestions.first())
        // Nor do the four uses alone, anywhere.
        assertTrue(p.suggest("w", TypingContext.NONE).suggestions.first() != "world")
    }

    /**
     * Past six uses learning keeps growing with use: a word of their own written 50 times ("tixel", a term of
     * their trade) is the first completion of "ti", before "time", which six uses do not make it.
     */
    @Test fun aWordWrittenAllTheTimeCompletesItsFirstLetters() {
        val history = UserHistory()
        val p = english(history)
        repeat(6) { history.learn("tixel", null) }
        assertFalse(p.suggest("ti", TypingContext.NONE).suggestions.take(2).contains("tixel"))
        repeat(44) { history.learn("tixel", null) }
        val ti = p.suggest("ti", TypingContext.NONE)
        // "ti" is still Space's "to"; the strip's first completion is theirs.
        val completions = ti.suggestions.filter { it.startsWith("ti") }
        assertEquals("$ti", "tixel", completions.first())
        assertTrue("${ti.suggestions}", ti.suggestions.take(2).contains("tixel"))
    }

    /**
     * Like Gboard, no slot repeats the typed word or another slot in another case ("helo | Helo | hello" was
     * Frog's): the one capital is the one beside the emoji ("pizza | 🍕 | Pizza"). A word only its case is
     * off for ("monday") still gets its casing as the correction, with autocorrect off too.
     */
    @Test fun noSlotRepeatsTheTypedWordOrAnotherSlotInAnotherCase() {
        val history = UserHistory().apply {
            repeat(2) { learn("helo", null) }
            keep("helo")
        }
        val p = english(history)
        val words = "the he hel hello helo world today party ice pizza pasta coffee love cat rain monkey thanks birthday us its were well hell happy bye lol".split(' ')
        val wrong = ArrayList<String>()
        for (typed in words) {
            for (context in listOf(TypingContext.NONE, TypingContext.START, TextRules.typingContext("hello how are you the "))) {
                val r = p.suggest(typed, context)
                if (r.suggestions.any { it.equals(typed, ignoreCase = true) }) wrong.add("$typed: ${r.suggestions}")
                if (r.suggestions.map { it.lowercase() }.toSet().size != r.suggestions.size) wrong.add("$typed: ${r.suggestions}")
                val strip = stripOf(p, typed, context)
                val shown = strip.words.filter { it.isNotEmpty() }
                val capital = typed.replaceFirstChar(Char::titlecase)
                val twins = shown.filterIndexed { i, w -> shown.indexOfFirst { it.equals(w, ignoreCase = true) } != i }
                if (twins.isNotEmpty() && !(strip.emoji != null && twins == listOf(capital))) wrong.add("$typed in $context: ${strip.words}")
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
        assertEquals("Monday", auto("monday"))
        assertEquals("Monday", en.suggest("monday", TypingContext.NONE, allowAutoCorrect = false).suggestions.first())
    }

    /** rec_typing: "helo" kept as typed and typed again shows helo / hello / help, never "Helo", nothing bold. */
    @Test fun aKeptWordShowsTheWordItIsNear() {
        for (uses in 1..3) {
            val history = UserHistory()
            val p = english(history)
            repeat(uses) { history.learn("helo", null, 1, sentenceStart = true) }
            history.keep("helo")
            for (context in listOf(TextRules.typingContext("hello how are you the "), TypingContext.START, TypingContext.NONE)) {
                assertEquals("$uses in $context", StripSlotsOf("helo", "hello", "help"), stripOf(p, "helo", context))
            }
        }
    }

    @Suppress("TestFunctionName")
    private fun StripSlotsOf(vararg words: String) = TextRules.StripSlots(words.toList())

    /** A word no dictionary knows, typed once and left as typed, is no correction, completion or next word yet. */
    @Test fun aWordTypedOnceStaysModest() {
        val history = UserHistory()
        val p = english(history)
        val fresh = english()
        history.learn("worrld", "the", 1, beforePrevious = "and")
        assertEquals(fresh.suggest("wor", TypingContext.NONE).suggestions.take(2), p.suggest("wor", TypingContext.NONE).suggestions.take(2))
        assertTrue(auto("worrlf", p = p) != "worrld")
        assertEquals(fresh.predict(TypingContext("the", "and")), p.predict(TypingContext("the", "and")))
        // With nothing else to offer, it is still offered: "zorb" -> zorbix.
        history.learn("zorbix", null)
        assertEquals("zorbix", p.suggest("zorb", TypingContext.NONE).suggestions.first())
        // Used twice it is theirs: valid as typed, completed first where they wrote it ("and the worr"), and
        // elsewhere offered after the dictionary's likelier words, as a common word used twice would be.
        history.learn("worrld", "the", 1, beforePrevious = "and")
        assertTrue(p.suggest("worrld", TypingContext.NONE).typedIsValid)
        assertEquals("worrld", p.suggest("worr", TypingContext("the", "and")).suggestions.first())
        assertEquals(fresh.suggest("wor", TypingContext.NONE).suggestions.take(2), p.suggest("wor", TypingContext.NONE).suggestions.take(2))
        assertTrue(p.suggest("worrl", TypingContext.NONE).suggestions.contains("worrld"))
    }

    /** The keyboard's path: what the field left is kept through [SuggestionEngine.keep], stored, and reset with the rest. */
    @Test fun theEngineKeepsWhatAFieldLeftAsTyped() {
        var stored: UserHistory? = null
        val store = object : SuggestionEngine.HistoryStore {
            override fun load() = UserHistory()
            override fun save(history: UserHistory) {
                stored = UserHistory.decode(history.encodeWords(), history.encodePairs(), history.encodeBlocked(), kept = history.encodeKept())
            }
        }
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val e = SuggestionEngine({ Dictionaries.lexicon(it) }, store, { it.run() }, worker)
        val context = TextRules.typingContext("hello how are you ")
        fun query(typed: String) = SuggestionEngine.Query(typed, context, listOf("en"), KeyLayout.QWERTY, autoCorrect = true)
        assertEquals("hello", e.await(query("helo"), 10_000)?.result?.autoCorrection)
        e.keep("helo", context)
        // Learned, but not kept: a word typed right, and a contraction whose apostrophe the keyboard adds.
        e.keep("hello", context)
        e.keep("dont", context)
        val helo = e.await(query("helo"), 10_000)!!.result
        assertNull(helo.autoCorrection)
        assertTrue(helo.suggestions.contains("hello"))
        assertEquals("don't", e.await(query("dont"), 10_000)?.result?.autoCorrection)
        e.close()
        assertTrue(worker.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
        val saved = stored!!
        assertTrue(saved.isKept("helo"))
        assertFalse(saved.isKept("hello"))
        assertFalse(saved.isKept("dont"))
        assertEquals(1, saved.count("helo"))
        assertNull(english(saved).suggest("helo", context).autoCorrection)
        assertEquals("hello", english(UserHistory.decode(null)).suggest("helo", context).autoCorrection)
    }

    /**
     * Delete right after an autocorrection: a spelling undone ("hello" back to "helo") is kept for good, but an
     * apostrophe or a capital undone ("its" after "think", "i") is only learned, so the rules for those words
     * (per context for "its") still decide, and the same correction elsewhere is still made.
     */
    @Test fun anUndoneSpellingIsKeptButNotAnUndoneApostropheOrCapital() {
        var stored: UserHistory? = null
        val store = object : SuggestionEngine.HistoryStore {
            override fun load() = UserHistory()
            override fun save(history: UserHistory) {
                stored = UserHistory.decode(history.encodeWords(), history.encodePairs(), history.encodeBlocked(), kept = history.encodeKept())
            }
        }
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val e = SuggestionEngine({ Dictionaries.lexicon(it) }, store, { it.run() }, worker)
        val think = TextRules.typingContext("I think ")
        e.keep("its", think, undone = "it's")
        e.keep("i", TypingContext.NONE, undone = "I")
        e.keep("helo", TextRules.typingContext("say "), undone = "hello")
        e.close()
        assertTrue(worker.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
        val saved = stored!!
        assertFalse(saved.isKept("its"))
        assertFalse(saved.isKept("i"))
        assertTrue(saved.isKept("helo"))
        val p = english(saved)
        assertEquals("it's", auto("its", TextRules.typingContext("I guess "), p))
        assertEquals("I", auto("i", TypingContext.NONE, p))
        assertNull(auto("helo", TypingContext.NONE, p))
        // Kept after "think" once it is undone there again (the session's second use), as before.
        saved.learn("its", think.previous, 1, think.sentenceStart, think.secondWord)
        assertNull(auto("its", think, p))
        assertEquals("it's", auto("its", TextRules.typingContext("I guess "), p))
        assertTrue(SuggestionEngine.sameSpelling("its", "it's"))
        assertTrue(SuggestionEngine.sameSpelling("i", "I"))
        assertFalse(SuggestionEngine.sameSpelling("helo", "hello"))
    }

    /** Learns "[words] [next]" as the keyboard does: each word typed and committed with Space, [next] picked. */
    private fun learnPhrase(history: UserHistory, words: String, next: String) {
        var context = TypingContext.START
        for (word in words.split(' ')) {
            history.learn(word, context.previous, 1, context.sentenceStart, context.secondWord)
            context = context.then(word)
        }
        history.learn(next, context.previous, 1, false, context.secondWord, picked = true)
    }

    @Test fun learnsContinuationsModestly() {
        val history = UserHistory()
        val p = english(history)
        val talk = p.predict(TextRules.typingContext("talk to you ")).first()
        val doYou = p.predict(TextRules.typingContext("do you ")).first()
        // One "what are you going" does not take over what follows "you" elsewhere.
        learnPhrase(history, "what are you", "going")
        assertEquals(talk, p.predict(TextRules.typingContext("talk to you ")).first())
        assertEquals(doYou, p.predict(TextRules.typingContext("do you ")).first())
        // One pick does not beat a continuation the dictionaries are sure of.
        learnPhrase(history, "talk to you", "tonight")
        assertEquals(talk, p.predict(TextRules.typingContext("talk to you ")).first())
        // Two picks of "send" after "can you" make it the first prediction there.
        assertTrue(p.predict(TextRules.typingContext("can you ")).first() != "send")
        repeat(2) { learnPhrase(history, "can you", "send") }
        assertEquals("send", p.predict(TextRules.typingContext("can you ")).first())
        // A continuation of "you" alone, however often, only re-ranks what the dictionaries give "can you".
        val often = UserHistory()
        repeat(6) { learnPhrase(often, "what are you", "doing") }
        val oftenP = english(often)
        assertEquals("doing", oftenP.predict(TextRules.typingContext("what are you ")).first())
        for (typed in listOf("can you ", "thank you ", "talk to you ")) {
            assertFalse(typed, oftenP.predict(TextRules.typingContext(typed)).contains("doing"))
        }
        // Words typed count less than picks: typed twice, "see ya" does not lead yet.
        val typedOnly = UserHistory()
        repeat(2) {
            typedOnly.learn("see", null, 1, true, null)
            typedOnly.learn("ya", "see", 1, false, UserHistory.SENTENCE_START)
        }
        assertTrue(english(typedOnly).predict(TextRules.typingContext("see ")).first() != "ya")
    }

    /**
     * rec_typing r15c at "hello ", after one glided "hello world": Gboard (light run) offers no learned word,
     * and shows "world" only once it was written two or more times (dark run). "world" is in neither the
     * dictionary's "hello" nor its "<start> hello" list, so one typed use is no prediction yet; a second use,
     * or one pick from the strip, is. A continuation the dictionary does list keeps its boost from one use.
     */
    @Test fun oneUseOfAnUnlistedContinuationIsNoPredictionYet() {
        fun helloWorld(history: UserHistory, picked: Boolean = false) {
            history.learn("hello", null, 1, true, null)
            history.learn("world", "hello", 1, false, UserHistory.SENTENCE_START, picked = picked)
        }
        fun top3(p: WordPredictor) = p.predict(TextRules.typingContext("hello ")).take(3)
        val history = UserHistory()
        val p = english(history)
        assertFalse("fresh: ${top3(p)}", "world" in top3(p))
        helloWorld(history)
        assertFalse("one use: ${top3(p)}", "world" in top3(p))
        helloWorld(history)
        assertTrue("two uses: ${top3(p)}", "world" in top3(p))
        val picked = UserHistory()
        val pickedP = english(picked)
        helloWorld(picked, picked = true)
        assertTrue("one pick: ${top3(pickedP)}", "world" in top3(pickedP))
        // "hello sir" is the dictionary's own (eighth after "hello"): one typed use lifts it.
        val listed = UserHistory()
        val listedP = english(listed)
        fun rankOfSir() = listedP.predict(TextRules.typingContext("hello "), 20).indexOf("sir")
        val before = rankOfSir()
        assertTrue("sir listed after hello: $before", before >= 3)
        listed.learn("hello", null, 1, true, null)
        listed.learn("sir", "hello", 1, false, UserHistory.SENTENCE_START)
        assertTrue("sir after one use: ${rankOfSir()} (was $before)", rankOfSir() in 0 until before)
    }

    /**
     * Most dictionary words (a place name, a rarer noun) have no list of words after them, so, as after a word
     * no dictionary knows ("teh world"), the person's one use is all there is to go on and is predicted.
     */
    @Test fun oneUseCountsAfterADictionaryWordWithNoList() {
        val lex = Dictionaries.lexicon("en")
        val ottawa = lex.find("ottawa")
        assertTrue("ottawa is a dictionary word", ottawa >= 0)
        assertNull("no list after ottawa", lex.followers(ottawa))
        assertNull("no list after <start> ottawa", lex.followers(Lexicon.SENTENCE_START, ottawa))
        val history = UserHistory()
        val p = english(history)
        fun top3() = p.predict(TextRules.typingContext("ottawa ")).take(3)
        assertFalse("fresh: ${top3()}", "senators" in top3())
        history.learn("ottawa", null, 1, true, null)
        history.learn("senators", "ottawa", 1, false, UserHistory.SENTENCE_START)
        assertEquals("one use: ${top3()}", "senators", top3().first())
    }

    @Test fun neverPredictsTheWordJustWritten() {
        for (word in listOf("the", "very", "so", "no", "bye", "ha", "really", "that", "had", "is", "you")) {
            for (before in listOf("$word ", "I $word ", "and $word ", "${word.replaceFirstChar(Char::titlecase)} ")) {
                val predictions = en.predict(TextRules.typingContext(before))
                assertTrue("'$before' -> $predictions", predictions.none { it.equals(word, ignoreCase = true) })
            }
        }
        // Not even once the person wrote it twice.
        val history = UserHistory()
        val p = english(history)
        repeat(3) { learnPhrase(history, "so", "so") }
        assertTrue(p.predict(TextRules.typingContext("so ")).none { it == "so" })
    }

    @Test fun removedAndOffensiveWordsAreNeverOffered() {
        val history = UserHistory()
        val p = english(history)
        assertTrue(p.suggest("helo", TypingContext.NONE).suggestions.contains("hello"))
        history.block("hello")
        val res = p.suggest("helo", TypingContext.NONE)
        assertFalse(res.suggestions.contains("hello"))
        assertTrue(res.autoCorrection != "hello")
        assertFalse(p.predict(TypingContext("say")).contains("hello"))
        // A flagged word typed in full is still a word (never corrected away), but never suggested.
        assertNull(auto("fuck"))
        assertFalse(en.suggest("fuc", TypingContext.NONE).suggestions.any { it.startsWith("fuck") })
    }

    private fun predictor(lang: String, layout: KeyLayout = KeyLayout.QWERTY) =
        WordPredictor(listOf(Dictionaries.lexicon(lang)), UserHistory(), layout)

    /** Words [typed] brings up anywhere: the strip's suggestions and what Space commits. */
    private fun offered(p: WordPredictor, typed: String): List<String> {
        val r = p.suggest(typed, TypingContext.NONE)
        return r.suggestions + listOfNotNull(r.autoCorrection)
    }

    @Test fun profanityIsNeverOfferedInAnyLanguage() {
        // The AOSP lists mark most of these with possibly_offensive, or not at all, rather than flags=offensive.
        val cases = mapOf(
            "en" to mapOf("bitc" to "bitch", "slu" to "slut", "retar" to "retard", "bitche" to "bitches"),
            "de" to mapOf("arschl" to "arschloch", "fick" to "ficken", "neg" to "neger"),
            "fr" to mapOf("puta" to "putain", "putai" to "putain", "merd" to "merde", "salop" to "salope", "conna" to "connard",
                "putin" to "putains"),
            "es" to mapOf("mierd" to "mierda", "jode" to "joder", "pendej" to "pendejo", "cabro" to "cabrón"),
            "it" to mapOf("cazz" to "cazzo", "stronz" to "stronzo", "puttan" to "puttana", "vaffanc" to "vaffanculo"),
            "nl" to mapOf("klootz" to "klootzak", "kur" to "kut", "neuk" to "neuken"),
            "pt" to mapOf("caralh" to "caralho", "porr" to "porra", "merd" to "merda", "buce" to "buceta"),
        )
        val leaks = cases.flatMap { (lang, words) ->
            val p = predictor(lang)
            words.mapNotNull { (typed, bad) ->
                offered(p, typed).firstOrNull { UserHistory.keyOf(it) == bad }?.let { "$lang: $typed -> $it" }
            }
        }
        assertTrue(leaks.joinToString(), leaks.isEmpty())
        // The slurs build_dictionaries.py adds by hand (OFFENSIVE_EXTRA): never offered from any of their prefixes,
        // and typed in full never corrected into another word (German's capital noun is the same word).
        val slurs = mapOf(
            "en" to listOf("coon", "coons", "honky", "spastic", "mongoloid", "mongoloids", "mong", "bimbo"),
            "de" to listOf("zigeuner", "zigeunerin", "zigeunern"),
            "fr" to listOf("pd", "négresse"),
            "it" to listOf("negra", "negre", "zingaro", "zingara", "zingari", "zingare"),
        )
        val slurLeaks = slurs.flatMap { (lang, words) ->
            val p = predictor(lang)
            words.flatMap { bad ->
                (2 until bad.length).mapNotNull { n ->
                    val typed = bad.take(n)
                    val r = p.suggest(typed, TypingContext.NONE)
                    val leak = (r.suggestions + listOfNotNull(r.autoCorrection)).firstOrNull { UserHistory.keyOf(it) == bad }
                    leak?.let { "$lang: $typed -> $it" }
                } + listOfNotNull(p.suggest(bad, TypingContext.NONE).autoCorrection?.takeUnless { it.equals(bad, ignoreCase = true) }
                    ?.let { "$lang: $bad corrected to $it" })
            }
        }
        assertTrue(slurLeaks.joinToString(), slurLeaks.isEmpty())
        // Typed in full they are still words: left alone, and not offered again capitalised.
        val es = predictor("es")
        val puta = es.suggest("puta", TypingContext.NONE)
        assertTrue(puta.typedIsValid)
        assertNull(puta.autoCorrection)
        assertFalse(puta.suggestions.contains("Puta"))
    }

    @Test fun ordinaryWordsTheListsMarkAsOffensiveAreStillOffered() {
        // possibly_offensive also marks "kommen", "crianças", "au sein de" or "sedere": these stay.
        val cases = mapOf(
            "de" to mapOf("komm" to "kommen", "jüdis" to "jüdisch", "schrit" to "schritt"),
            "fr" to mapOf("relatio" to "relation", "poitri" to "poitrine", "sei" to "sein"),
            "es" to mapOf("amaril" to "amarillo", "perr" to "perro"),
            "it" to mapOf("seder" to "sedere", "ragazz" to "ragazze"),
            "pt" to mapOf("crianc" to "crianças", "botao" to "botão"),
            "nl" to mapOf("gezich" to "gezicht", "volwass" to "volwassen"),
            "en" to mapOf("scre" to "screw", "urin" to "urine"),
        )
        val missing = cases.flatMap { (lang, words) ->
            val p = predictor(lang)
            words.mapNotNull { (typed, want) ->
                "$lang: $typed -> ${offered(p, typed)}".takeIf { offered(p, typed).none { UserHistory.keyOf(it) == want } }
            }
        }
        assertTrue(missing.joinToString(), missing.isEmpty())
        // A word one language flags never hides the same word of another ("after" is flagged in German).
        val both = WordPredictor(listOf(Dictionaries.lexicon("en"), Dictionaries.lexicon("de")), UserHistory(), KeyLayout.QWERTY)
        assertTrue(both.suggest("afte", TypingContext.NONE).suggestions.contains("after"))
    }

    @Test fun predictionsNeverOfferFlaggedWords() {
        for (lang in listOf("en", "de", "fr", "es", "it", "pt", "nl")) {
            val lex = Dictionaries.lexicon(lang)
            val p = predictor(lang)
            for (rank in 0 until 400) {
                val w = lex.wordByRank(rank)
                for (word in p.predict(TypingContext(lex.display(w)), limit = 3)) {
                    val i = lex.find(UserHistory.keyOf(word))
                    val flagged = i >= 0 && (i until lex.sameKeyEnd(i)).any { lex.display(it) == word && lex.isOffensive(it) }
                    assertFalse("$lang: ${lex.display(w)} -> $word", flagged)
                }
            }
        }
    }

    @Test fun addsApostrophesToFrenchAndItalianElisions() {
        val fr = predictor("fr", KeyLayout.AZERTY)
        for ((typed, want) in listOf("cest" to "c'est", "jai" to "j'ai", "jaime" to "j'aime", "quil" to "qu'il",
            "daccord" to "d'accord", "aujourdhui" to "aujourd'hui", "Cest" to "C'est")) {
            assertEquals(typed, want, auto(typed, p = fr))
        }
        val it = predictor("it")
        for ((typed, want) in listOf("cè" to "c'è", "dovè" to "dov'è", "comè" to "com'è", "lho" to "l'ho")) {
            assertEquals(typed, want, auto(typed, p = it))
        }
        assertNull(auto("dove", p = it))
        assertNull(auto("come", p = it))
    }

    @Test fun offersTheDictionarysEmojiOnlyForAWordTypedRight() {
        assertEquals(listOf("🍕"), en.suggest("pizza", TypingContext.NONE).emoji)
        assertEquals(listOf("👋", "🤗"), en.suggest("hello", TypingContext.NONE).emoji)
        // Neither a word nor corrected: none.
        assertTrue(en.suggest("qwzx", TypingContext.NONE).emoji.isEmpty())
        // A typo has none, corrected or not: Gboard shows "helo | hello | help".
        assertTrue(en.suggest("helo", TypingContext.NONE).emoji.isEmpty())
        assertTrue(en.suggest("helo", TypingContext.NONE, allowAutoCorrect = false).emoji.isEmpty())
        // Nor does a valid word Space will change ("I think its" -> "it's").
        assertTrue(en.suggest("its", TextRules.typingContext("I think ")).emoji.isEmpty())
        // Strict, the emoji the word itself names.
        assertEquals(listOf("🌎", "🌍"), en.emojiFor("world", strict = true))
        assertTrue(en.emojiFor("hello", strict = true).isEmpty())
        // Only a word tied to an emoji itself or curated gets one, as on Gboard: "hello" (curated) and "jump"
        // (🦘) do, "yo" (👋), "bro" (😎) and "quick" (🏃), whose emoji only a mood or greeting gives, do not.
        assertEquals(listOf("🦘"), en.suggest("jump", TypingContext.NONE).emoji)
        for (typed in listOf("yo", "bro", "quick", "pi", "fine")) {
            assertTrue(typed, en.emojiFor(typed).isNotEmpty())
            assertTrue(typed, en.suggest(typed, TypingContext.NONE).emoji.isEmpty())
        }
    }

    /** A curated chat word of each other language keeps its emoji though CLDR ties none to it strictly. */
    @Test fun curatedWordsOfEveryLanguageKeepTheirEmoji() {
        val words = mapOf("de" to "tschüss", "fr" to "coucou", "es" to "hola", "it" to "ciao", "pt" to "tchau", "nl" to "doei")
        for ((lang, word) in words) {
            val p = WordPredictor(listOf(Dictionaries.lexicon(lang)), UserHistory(), KeyLayout.QWERTY)
            assertTrue("$lang $word", CuratedEmojiWords.contains(lang, word))
            assertTrue("$lang $word", p.suggest(word, TypingContext.NONE, allowAutoCorrect = false).emoji.isNotEmpty())
        }
    }

    /**
     * Gboard's "hello how are yo": yo | **you** | your. "yo" is a word, but no dictionary lists it after "are"
     * while "you" is far likelier there than every other word "yo" starts, so Space completes it; "your" is
     * offered right of it. Captured in r18c (rec_typing, rec_undo_chip).
     */
    @Test fun aRareShortWordTheContextRulesOutCompletesToTheWordItPredicts() {
        val strip = typingStrip("yo", TextRules.typingContext("hello how are "))
        assertEquals(TextRules.StripSlots(listOf("yo", "you", "your"), 1, null), strip)
        assertEquals("you", auto("yo", TextRules.typingContext("how are ")))
        // Words the context does list, or common ones, stay: "i am so", "he is", "the cat", "wagged its".
        assertNull(auto("so", TextRules.typingContext("i am ")))
        assertNull(auto("is", TextRules.typingContext("he ")))
        assertNull(auto("cat", TextRules.typingContext("the ")))
        assertNull(auto("its", TextRules.typingContext("the dog wagged ")))
        // Valid words a person means stay: the completion must add one letter and be the context's first
        // prediction ("my sis" sister, "a lit" little, "what kin" kind add more or are not first; nothing
        // shows Gboard turning "hey yo" into you). Found by a sweep of rare 2-3 letter words over chat contexts.
        val meant = listOf(
            "my " to "sis", "a " to "lit", "hey " to "yo", "how are " to "bot", "we are " to "bot",
            "what " to "kin", "what " to "doe", "can you " to "pic", "to " to "tel", "it was " to "jus", "thanks " to "aga",
        )
        for ((before, typed) in meant) assertNull("$before$typed", auto(typed, TextRules.typingContext(before)))
        assertNull(auto("sis", TextRules.typingContext("hey ")))
        assertNull(auto("yo", TextRules.typingContext("thanks ")))
        // Where the context's first prediction is one letter on, it completes, as "how are yo".
        assertEquals("you", auto("yo", TextRules.typingContext("i love ")))
        // The eval's words typed right stay as typed.
        for (typed in listOf("the", "cat", "quaint", "zephyr", "its")) assertNull(typed, auto(typed))
        // Never at a field start or a sentence start without a word before, nor typed with a capital.
        assertNull(auto("yo", TypingContext.START))
        assertNull(auto("yo", TypingContext.NONE))
        assertNull(auto("Yo", TextRules.typingContext("how are ")))
        // Nor once the person has typed the word, or kept it as typed.
        val typedBefore = english(UserHistory().apply { learn("yo", null, UserHistory.EXPLICIT) })
        assertNull(auto("yo", TextRules.typingContext("how are "), typedBefore))
        val kept = english(UserHistory().apply { keep("yo") })
        assertNull(auto("yo", TextRules.typingContext("how are "), kept))
    }

    /**
     * Keywords come from CLDR 49 and emoji-test 18.0, as the emoji panel's, but an emoji newer than phones'
     * fonts draw (Emoji 17.0 and up) only follows the emoji every phone draws: "ballet" keeps its shoes before
     * the ballet dancer, "forest" its trees before the hairy creature. Alone it is still offered ("trombone").
     */
    @Test fun newerEmojiNeverDisplaceOnesEveryPhoneDraws() {
        assertEquals(listOf("🥿", "🩰"), en.emojiFor("ballet").take(2))
        assertTrue(en.emojiFor("forest").take(2).containsAll(listOf("🌲", "🌳")))
        assertTrue(en.emojiFor("trombone").contains("🪊"))
    }

    // region Gboard 15's emoji moments: one test per strip captured on Gboard (typed -> left / centre / right)

    private fun typingStrip(typed: String, context: TypingContext = TypingContext.NONE): TextRules.StripSlots {
        val r = en.suggest(typed, context)
        val emoji = if (r.typedIsValid && r.autoCorrection == null) ShippedEmoji.pick(typed, r.emoji) else null
        return TextRules.arrangeStrip(typed, r.suggestions, r.autoCorrection, emoji, r.besideEmoji)
    }

    /** Types [text] as the keyboard commits it (Space autocorrects); the context after it and its strip. */
    private fun committed(text: String): TypingContext {
        var context = TypingContext.START
        for (word in text.trim().split(' ')) context = context.then(en.suggest(word, context).autoCorrection ?: word)
        return context
    }

    private fun predictionStrip(text: String): TextRules.StripSlots = TextRules.arrangePredictions(en.predict(committed(text)))

    /** "hello": hello / 🤗 / …, the one emoji in the centre. */
    @Test fun helloTypedRightShowsTheHuggingFace() {
        val strip = typingStrip("hello", committed("I said "))
        assertEquals("\uD83E\uDD17", strip.emoji)
        assertEquals(listOf("hello", ""), strip.words.take(2))
        assertTrue(strip.words[2].isNotEmpty())
    }

    /** "pizza": pizza / 🍕 / Pizza. */
    @Test fun pizzaShowsItsEmojiThenTheCapitalisedWord() {
        val strip = typingStrip("pizza", committed("I love "))
        assertEquals(TextRules.StripSlots(listOf("pizza", "", "Pizza"), -1, "\uD83C\uDF55"), strip)
    }

    /**
     * typing_partial, "th" at a sentence start: Gboard shows th / the / that's. The bundled sentence starts
     * rank "that" (4.44) before "that's" (4.56), as the corpora count them (chat sentences 18,068 to 15,818,
     * Tatoeba 12,567 to 10,045; "thats" starts 433), so Frog keeps th / the / that: "that's" is completed from
     * "th" with its own count, three letters on, and never folded into "that". Mid-sentence "th" is
     * th / that / this. A dictionary rebuilt to rank "that's" first fails the first check: revisit the strip then.
     */
    @Test fun thAtASentenceStartFollowsTheSentenceStartCounts() {
        val lex = Dictionaries.lexicon("en")
        val starts = lex.followers(Lexicon.SENTENCE_START)!!
        assertTrue(starts.costOf(lex.find("that")) < starts.costOf(lex.find("that's")))
        assertEquals(StripSlotsOf("th", "the", "that"), stripOf(en, "th", TypingContext.START))
        assertEquals(StripSlotsOf("th", "that", "this"), stripOf(en, "th", TextRules.typingContext("i think ")))
    }

    /** "world": world / 🌍 / worlds, the Europe-Africa globe first, as in Google's picker. */
    @Test fun worldShowsTheEuropeAfricaGlobe() {
        // rec_typing: "hello how are you teh world" (Gboard leaves "teh"); also after "the" and "hello".
        for (before in listOf("hello how are you teh ", "hello how are you the ", "hello ")) {
            val strip = typingStrip("world", TextRules.typingContext(before))
            // Gboard shows the plural, not the typed word again in capitals ("World"), its possessive
            // ("world's") or the longer "worldwide".
            assertEquals(before, TextRules.StripSlots(listOf("world", "", "worlds"), -1, "🌍"), strip)
        }
    }

    /**
     * rec_typing, "hello" at the field start: Gboard shows hello / 🤗 / hellos, never "Hello". The shipped
     * dictionary lacks "hellos" (AOSP frequency 25, outside its 100,000 words) and no other word continues
     * "hello", so the next best word takes the slot: "hello" is too common a word to be written as a name.
     */
    @Test fun helloAtTheFieldStartNeverOffersItsCapital() {
        for (context in listOf(TypingContext.START, TypingContext.NONE, committed("I said "))) {
            val strip = typingStrip("hello", context)
            assertEquals(listOf("hello", ""), strip.words.take(2))
            assertEquals("🤗", strip.emoji)
            assertTrue(strip.words[2], strip.words[2] in setOf("hellos", "help"))
        }
    }

    /** The capitalised typed word ("He", "World") only fills a slot no common continuing word takes. */
    @Test fun theCapitalisedWordNeverPushesOutACommonContinuation() {
        // rec_typing: Gboard shows he / hey / he's, never "He" while hey, help or hell are there.
        for (before in listOf("", "hello how are you teh ", "hello how are you the ", "I think ")) {
            val r = en.suggest("he", TextRules.typingContext(before))
            assertFalse("'$before': ${r.suggestions}", r.suggestions.contains("He"))
            assertTrue("'$before': ${r.suggestions}", r.suggestions.take(2).all { it.startsWith("he") && it != "he" })
        }
        // Nor "The", "World", "Cat" or "Love" while "they", "worlds", "catch" or "loved" are there.
        for ((typed, twin) in listOf("the" to "The", "world" to "World", "cat" to "Cat", "love" to "Love")) {
            val r = en.suggest(typed, TypingContext.NONE)
            assertFalse("$typed: ${r.suggestions}", r.suggestions.take(3).contains(twin))
        }
        // When only rare words continue it ("pizzas", "pizzazz"), the capital sits beside the emoji, as on Gboard.
        assertEquals("Pizza", en.suggest("pizza", TextRules.typingContext("I love ")).besideEmoji)
        // A name the dictionary writes with a capital is no twin: it is the word's own spelling.
        assertEquals("London", en.suggest("london", TypingContext.NONE).autoCorrection)
    }

    /**
     * A word typed right is being completed or respelt with an apostrophe, not cut short: rec_typing's
     * "hel" gives hel / hell / help on Gboard, never "he", which the person typed past.
     */
    @Test fun aWordTypedRightOffersItsContinuationsBeforeShorterWordsAndItsCapital() {
        for (before in listOf("", "hello how are you the ")) {
            val context = TextRules.typingContext(before)
            val hel = en.suggest("hel", context).suggestions
            assertTrue("'$before' hel: $hel", hel.take(2).all { it.startsWith("hel") })
            val hell = typingStrip("hell", context)
            assertEquals("'$before'", listOf("hell", "hello", "help"), hell.words)
        }
        // "were" -> "weren't", "we're": spelt with an apostrophe it is another common word, not "Were".
        val were = en.suggest("were", TypingContext.NONE).suggestions
        assertTrue("$were", were.take(2).containsAll(listOf("weren't", "we're")))
    }

    /**
     * The right of the emoji follows the same rule whether the emoji comes from the dictionary or from the
     * word's smiley faces ([StripEmoji]): the predictor gives it for every word typed right.
     */
    @Test fun theWordBesideTheEmojiIsSetForEveryWordTypedRight() {
        for (typed in listOf("world", "cat", "pizza", "hello", "monkey", "rain")) {
            val beside = en.suggest(typed, TypingContext.NONE).besideEmoji
            assertTrue("$typed: $beside", beside != null && beside != typed)
        }
        // A typo or a pending correction has no emoji moment, so nothing beside it.
        assertNull(en.suggest("helo", TypingContext.NONE).besideEmoji)
        // The strip uses it with a face emoji too ("monkey" -> 🙈 from the faces table).
        val monkey = en.suggest("monkey", TypingContext.NONE)
        val strip = TextRules.arrangeStrip("monkey", monkey.suggestions, monkey.autoCorrection, "🙈", monkey.besideEmoji)
        assertEquals(monkey.besideEmoji, strip.words[2])
        assertFalse(strip.words[2], strip.words[2] == "Monkey" && monkey.suggestions.any { it.startsWith("monkey") && it != "monkey" })
    }

    /**
     * Beside the emoji, neither the possessive ("party's", the typed word again) nor a name ("Iceland" for
     * "ice") counts as the typed word's continuation: with no common lower-case one, a rarer inflection takes
     * the slot ("partying", "iced"), as "party" and "ice" are too common to be written as names.
     */
    @Test fun neitherThePossessiveNorANameSitsBesideTheEmoji() {
        for (typed in listOf("party", "today", "ice", "cat", "world", "pizza")) {
            val beside = en.suggest(typed, TypingContext.NONE).besideEmoji
            assertTrue("$typed: $beside", beside != null && beside != "$typed's")
            // Only the typed word's own capital may start with one.
            assertTrue("$typed: $beside", beside!![0].isLowerCase() || beside.equals(typed, ignoreCase = true))
        }
        assertEquals("partying", en.suggest("party", TypingContext.NONE).besideEmoji)
        assertEquals("iced", en.suggest("ice", TypingContext.NONE).besideEmoji)
        // A rarer word often written as a name keeps its capital beside the emoji.
        for (typed in listOf("pizza", "pasta", "sushi")) assertEquals(typed.replaceFirstChar(Char::titlecase), en.suggest(typed, TypingContext.NONE).besideEmoji)
    }

    /** "cat" (the emoji search strip): cat / 😺 / …, the grinning cat before the animals, "catch" not "Cat". */
    @Test fun catShowsTheGrinningCat() {
        val strip = typingStrip("cat")
        assertEquals("\uD83D\uDE3A", strip.emoji)
        assertEquals(listOf("cat", "", "catch"), strip.words)
        // The emoji search strip asks without autocorrection and shows the same.
        assertEquals("catch", en.suggest("cat", TypingContext.NONE, allowAutoCorrect = false).besideEmoji)
    }

    /** "helo": helo / **hello** / help, no emoji for a typo or a pending correction. */
    @Test fun aTypoShowsItsCorrectionAndNoEmoji() {
        val strip = typingStrip("helo")
        assertEquals(TextRules.StripSlots(listOf("helo", "hello", "help"), 1), strip)
        // "worl" is completed, not decorated: worl / world / work.
        val worl = typingStrip("worl")
        assertNull(worl.emoji)
        assertEquals("world", worl.words[1])
    }

    /** "th": th / the / …, no emoji for a word still being typed. */
    @Test fun aWordBeingTypedHasNoEmoji() {
        val strip = typingStrip("th")
        assertEquals("the", strip.words[1])
        assertNull(strip.emoji)
    }

    /**
     * rec_typing, "how ar": the context's "are" (P 0.06 after "how" in the corpus; "how at" not listed) is the
     * bold centre and what Space commits, never the slip "at" for "ar". Likewise after "what", "you", "they".
     * The right slot never holds a shorter word the letters type past ("a"), not even where the context
     * predicts it ("what a"): with common completions to show, it ranks behind them and the slips (r23 C263),
     * so "what ar" shows the completion "area" too.
     */
    @Test fun aShortNonWordCompletesTheWordTheContextPredictsRatherThanASlip() {
        for (before in listOf("hello how ", "how ", "what ", "you ", "they ")) {
            assertEquals(before, TextRules.StripSlots(listOf("ar", "are", "area"), 1), typingStrip("ar", TextRules.typingContext(before)))
            // Space commits the bold word, as the keyboard commits each word typed ([committed]).
            val after = committed(before + "ar")
            assertEquals(before, "are", after.previous)
            assertEquals(before, TextRules.typingContext("${before}are ").beforePrevious, after.beforePrevious)
        }
        // With no word before to predict it, "ar" is not completed by Space.
        for (context in listOf(TypingContext.NONE, TypingContext.START)) assertTrue(auto("ar", context) != "are")
    }

    /**
     * Sentence-start completions follow how sentences start (en.dict's sentence-start table), not the unigram:
     * the equal mixture of Tatoeba's and the dialog corpora's own sentence starts, Frog's few hundred messages
     * added as counts at their 2% share, for the words both corpora often start with (tools/build_dictionaries.py
     * start_mixture). A completion also pays [WordPredictor]'s 0.2 a letter it adds.
     *
     * typing_partial, "th" at a field start: Gboard shows th / the / that's. The table gives the 3.0%, thank
     * 1.4%, that 1.2%, that's 1.0%, they 1.0% (Tatoeba: the 5.3, they 1.9, that 0.6, that's 0.5; dialogs:
     * thank 2.8, that 1.7, that's 1.5, the 1.1, they 0.2), so "that" (two letters on) takes the right slot.
     *
     * rec_accent_cursor, "é" (and "e") at a field start: Gboard shows eat / everything. "everything" is the one
     * 'e' word both corpora often start with (table 0.063%: Tatoeba 0.08%, dialogs 0.05%; "eat" 0.015% and
     * 0.006%); "even" follows on its unigram. The accented letter is folded to e.
     */
    @Test fun sentenceStartCompletionsFollowHowSentencesStart() {
        assertEquals(TextRules.StripSlots(listOf("th", "the", "that")), typingStrip("th", TypingContext.START))
        assertEquals(TextRules.StripSlots(listOf("e", "everything", "even")), typingStrip("e", TypingContext.START))
        assertEquals(TextRules.StripSlots(listOf("é", "everything", "even")), typingStrip("é", TypingContext.START))
        val lex = Dictionaries.lexicon("en")
        val starts = lex.followers(Lexicon.SENTENCE_START)!!
        fun percent(word: String) = Math.round(Math.exp(-starts.costOf(lex.find(word)).toDouble()) * 1000) / 10.0
        assertEquals(listOf(3.0, 1.4, 1.2, 1.0, 1.0), listOf("the", "thank", "that", "that's", "they").map(::percent))
        assertEquals(0.063, Math.exp(-starts.costOf(lex.find("everything")).toDouble()) * 100, 0.001)
        // The other captured scenes at a field start keep Gboard's words.
        assertEquals(TextRules.StripSlots(listOf("helo", "hello", "help"), 1), typingStrip("helo", TypingContext.START))
        assertEquals(listOf("cat", "", "catch"), typingStrip("cat", TypingContext.START).words)
        assertEquals(TextRules.StripSlots(listOf("pizza", "", "Pizza"), -1, "\uD83C\uDF55"), typingStrip("pizza", committed("I love ")))
    }

    /** After a committed word Gboard never shows an emoji: "hello " -> my / I / how. */
    @Test fun noEmojiAfterACommittedWord() {
        for (text in listOf("hello ", "how are you ", "hello how are you ", "how are ", "teh ", "I love pizza ")) {
            val strip = predictionStrip(text)
            assertNull(text, strip.emoji)
            assertTrue(text, strip.words[1].isNotEmpty())
        }
    }

    // endregion

    @Test fun aWordInCapitalsIsNeverTheCorrectionOrTheCentreForLowerCaseTyping() {
        // Gboard: "wor" -> work / world / word.
        assertEquals(listOf("work", "world", "word"), en.suggest("wor", TypingContext.NONE).suggestions.take(3))
        for (typed in listOf("wor", "usa", "nasa", "fbi", "uk", "sms")) {
            val r = en.suggest(typed, TypingContext.NONE)
            val centre = TextRules.arrangeStrip(typed, r.suggestions, r.autoCorrection).words[1]
            assertTrue("$typed -> auto ${r.autoCorrection}", r.autoCorrection == null || r.autoCorrection.any { it.isLowerCase() })
            assertTrue("$typed -> centre $centre", centre.any { it.isLowerCase() })
        }
        // "usa": "USA" would be the best correction, so the word stays as typed rather than becoming "us".
        assertNull(auto("usa"))
        // Typed capitals ask for it.
        assertTrue(en.suggest("NAS", TypingContext.NONE).suggestions.contains("NASA"))
        // "hel" never bolds "he'll".
        assertNull(auto("hel"))
        // Only when the dictionary has nothing else for the letters ("tv": TV, TV's, TVs) is the entry in
        // capitals the centre, unbolded: Space keeps what was typed.
        for (typed in listOf("tv", "pc")) assertNull(typed, auto(typed))
    }

    @Test fun weakFollowersStayOutOfTheTopThree() {
        // "hello" is followed by a name or "how", never by the dialogs' "assistant".
        assertFalse(en.predict(TextRules.typingContext("hello ")).contains("assistant"))
        // The commonest words follow "the", never a rare one a few sentences start with.
        val lex = Dictionaries.lexicon("en")
        val rank = HashMap<Int, Int>()
        for (r in 0 until 1000) rank[lex.wordByRank(r)] = r
        for (word in en.predict(TextRules.typingContext("the "))) {
            assertTrue("the -> $word", (rank[lex.find(UserHistory.keyOf(word))] ?: Int.MAX_VALUE) < 500)
        }
    }

    @Test fun passesTheAutocorrectEval() {
        // tools/keyboard_quality.py AUTOCORRECT: typed (tapped exactly), expected; the last five must stay.
        val cases = listOf(
            "teh" to "the", "helo" to "hello", "recieve" to "receive", "becuase" to "because", "definately" to "definitely",
            "wierd" to "weird", "tommorow" to "tomorrow", "occured" to "occurred", "seperate" to "separate", "untill" to "until",
            "thier" to "their", "freind" to "friend", "beleive" to "believe", "jsut" to "just", "taht" to "that",
            "waht" to "what", "knwo" to "know", "yuo" to "you", "hte" to "the", "adn" to "and",
            "dont" to "don't", "im" to "I'm", "i" to "I", "cant" to "can't", "wont" to "won't",
            "thnaks" to "thanks", "tgis" to "this", "wprld" to "world", "peopel" to "people", "realy" to "really",
            "goign" to "going", "abuot" to "about", "meetign" to "meeting", "tomorow" to "tomorrow", "woudl" to "would",
            "the" to "the", "cat" to "cat", "quaint" to "quaint", "zephyr" to "zephyr", "its" to "its",
        )
        val wrong = cases.filter { (typed, want) -> (auto(typed) ?: typed) != want }
            .map { (typed, want) -> "$typed -> ${auto(typed)} (want $want)" }
        println("autocorrect eval: ${cases.size - wrong.size}/${cases.size} $wrong")
        assertTrue("${cases.size - wrong.size}/${cases.size}: $wrong", wrong.size <= 1)
        // Swapped letters are the commonest slip.
        for ((typed, want) in listOf("thier" to "their", "teh" to "the", "hte" to "the", "adn" to "and", "taht" to "that")) {
            assertEquals(want, auto(typed))
        }
    }

    @Test fun shortPrefixesAndRareCapitalsStayAsTyped() {
        // "hel" starts "hello" and "help" far more often than it misses "he'll"'s apostrophe and second l.
        assertTrue(auto("hel") != "he'll")
        assertTrue(auto("hel") != "Hel")
        // A rare entry spelt with a capital ("Hel", the goddess) is only offered when a capital is typed.
        assertTrue(en.suggest("hel", TypingContext.NONE).suggestions.none { it == "Hel" })
        // The apostrophe alone is still added to short words.
        assertEquals("I've", auto("ive"))
    }

    @Test fun anAccentedLetterAloneCompletesLikeItsPlainLetter() {
        val accented = en.suggest("ë", TypingContext.NONE)
        assertTrue("${accented.suggestions}", accented.suggestions.isNotEmpty())
        assertTrue(accented.suggestions.all { it.first().lowercaseChar() in "eë" })
        assertNull(accented.autoCorrection)
    }

    @Test fun suggestsWithinTheKeystrokeBudget() {
        val words = listOf("t", "th", "the", "teh", "helo", "hello", "recieve", "tomorr", "definately", "accomodate",
            "becaus", "x", "qwertyuiop", "a", "im", "monday", "pizza", "goign", "jsut", "something")
        val contexts = listOf(TypingContext.NONE, TypingContext.START, TypingContext("are", "how"))
        repeat(WARM_UP) { for (w in words) en.suggest(w, contexts[it % 3]) }
        var worst = 0L
        val t0 = System.nanoTime()
        var n = 0
        repeat(ROUNDS) { round ->
            for (w in words) {
                val t = System.nanoTime()
                en.suggest(w, contexts[round % 3])
                worst = maxOf(worst, System.nanoTime() - t)
                n++
            }
            en.predict(contexts[round % 3])
        }
        val avgMs = (System.nanoTime() - t0) / 1e6 / n
        assertTrue("average $avgMs ms", avgMs < AVERAGE_BUDGET_MS)
        assertTrue("worst ${worst / 1e6} ms", worst / 1e6 < WORST_BUDGET_MS)
    }

    /**
     * Learning pins for the held Delete's one-behind strip ([DeleteSettle.Behind.queryContext]): "fox" used 4
     * times after "The quick brown" (as SuggestionEngine.keep learns a word typed: its previous word and the
     * one before) leaves the bare prefix "fo" with "for" first, Gboard r23c's "fo | for | football"; with the
     * words before it "fox" leads, as Gboard's rec_rollover shows "f | fox | for" after "brown ".
     */
    @Test fun fourUsesOfFoxLeaveTheBarePrefixToFor() {
        val history = UserHistory()
        val brown = TextRules.typingContext("The quick brown ")
        repeat(4) { history.learn("fox", brown.previous, 1, brown.sentenceStart, brown.secondWord) }
        assertEquals(4, history.count("fox"))
        val p = english(history)
        assertEquals("for", p.suggest("fo", TypingContext.NONE, false).suggestions.first())
        assertEquals("for", p.suggest("f", TypingContext.NONE, false).suggestions.first())
        assertEquals("fox", p.suggest("fo", brown, false).suggestions.first())
        assertEquals("fox", en.suggest("fo", brown, false).suggestions.first())
    }

    private companion object {
        const val WARM_UP = 30
        const val ROUNDS = 30
        /** A JVM budget a few times below what a keystroke can spend on a phone. */
        const val AVERAGE_BUDGET_MS = 3.0
        const val WORST_BUDGET_MS = 40.0
    }
}
