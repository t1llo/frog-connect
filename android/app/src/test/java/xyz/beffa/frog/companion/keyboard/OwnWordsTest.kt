package xyz.beffa.frog.companion.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Schweizerdeutsch's own-words mode ([WordPredictor] with ownWordsFirst, chosen by [SuggestionEngine] when
 * it is the primary language), against the real German dictionary that backs it up: words learned from
 * their first use and offered first, German after them and never put in on its own, next words from what
 * the person wrote, German emoji, and glide. The other languages are left as they were.
 */
class OwnWordsTest {
    private fun own(history: UserHistory) =
        WordPredictor(listOf(Dictionaries.lexicon("de")), history, KeyLayout.QWERTZ, ownWordsFirst = true)

    private fun german(history: UserHistory) = WordPredictor(listOf(Dictionaries.lexicon("de")), history, KeyLayout.QWERTZ)

    private fun learned(vararg words: String) = UserHistory().apply { for (w in words) learn(w, null) }

    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    @After fun stop() {
        worker.shutdownNow()
    }

    // region suggestions

    @Test fun aWordTypedOnceIsAWordFromThenOn() {
        val history = learned("chunsch")
        val p = own(history)
        assertEquals("chunsch", p.suggest("chu", TypingContext.NONE).suggestions.first())
        assertEquals("chunsch", p.suggest("c", TypingContext.NONE).suggestions.first())
        assertTrue(p.suggest("chunsch", TypingContext.NONE).typedIsValid)
        // German typing keeps a word used once out of the way, as before.
        val g = german(history)
        assertFalse("chunsch" in g.suggest("chu", TypingContext.NONE).suggestions)
        assertFalse(g.suggest("chunsch", TypingContext.NONE).typedIsValid)
    }

    @Test fun ownWordsComeBeforeGermanOnes() {
        val history = learned("gäll", "grüezi")
        val p = own(history)
        val g = p.suggest("g", TypingContext.NONE).suggestions
        assertEquals(setOf("gäll", "grüezi"), g.take(2).toSet())
        // German fills the slots the person's words leave.
        assertTrue(g.drop(2).isNotEmpty())
        assertTrue(g.drop(2).none { history.count(it) > 0 })
        val ga = p.suggest("gä", TypingContext.NONE).suggestions
        assertEquals("gäll", ga.first())
        assertTrue(ga.size > 1)
        // "is" is far likelier German "ist", but the person writes "isch".
        assertEquals("isch", own(learned("isch")).suggest("is", TypingContext.NONE).suggestions.first())
    }

    @Test fun theWordsWrittenMostLead() {
        val history = learned("hüüt", "hüt", "hüt", "hüt")
        assertEquals(listOf("hüt", "hüüt"), own(history).suggest("hü", TypingContext.NONE).suggestions.take(2))
        history.learn("hüüt", null)
        history.learn("hüüt", null)
        history.learn("hüüt", null)
        assertEquals(listOf("hüüt", "hüt"), own(history).suggest("hü", TypingContext.NONE).suggestions.take(2))
    }

    /** Whatever was typed, Space, punctuation and Enter keep it: no German word is put in for it. */
    @Test fun nothingIsCorrectedIntoGerman() {
        val history = UserHistory()
        val p = own(history)
        val g = german(history)
        for ((typed, germanFix) in listOf("hallp" to "hallo", "isch" to "sich", "znacht" to "Nacht", "wsa" to "was", "hüt" to "Hut")) {
            assertEquals(typed, germanFix, g.suggest(typed, TypingContext.NONE).autoCorrection)
            val result = p.suggest(typed, TypingContext.NONE, allowAutoCorrect = true)
            assertNull(typed, result.autoCorrection)
            // The strip's left slot keeps the word as typed, and nothing is bold.
            val slots = TextRules.arrangeStrip(result.typed, result.suggestions, result.autoCorrection)
            assertEquals(typed, slots.words.first())
            assertEquals(-1, slots.autoIndex)
        }
    }

    /** With its auto-correction turned on (off by default), a slip is fixed into a word of the person's own, never into German. */
    @Test fun turnedOnItFixesSlipsIntoOwnWordsOnly() {
        val history = learned("grüezi", "grüezi", "gsi", "gsi", "merci")
        val p = own(history)
        assertEquals("grüezi", p.suggest("grüezu", TypingContext.NONE).autoCorrection)
        assertEquals("Grüezi", p.suggest("Grüezu", TypingContext.NONE).autoCorrection)
        assertNull(p.suggest("hallp", TypingContext.NONE).autoCorrection)
        // A short word is more often a new spelling than a slip, and a word used once is no target yet.
        assertNull(p.suggest("gso", TypingContext.NONE).autoCorrection)
        assertNull(p.suggest("mervi", TypingContext.NONE).autoCorrection)
        // Typed right (theirs or German), it stays.
        assertNull(p.suggest("grüezi", TypingContext.NONE).autoCorrection)
        assertNull(p.suggest("gestern", TypingContext.NONE).autoCorrection)
    }

    @Test fun germanEmojiComeWithWordsTypedRight() {
        val p = own(learned("chunsch", "katze"))
        assertTrue(p.suggest("Katze", TypingContext.NONE).emoji.isNotEmpty())
        // Written in small letters, as many write Swiss German: a word of theirs, and German's emoji for it.
        assertTrue(p.suggest("katze", TypingContext.NONE).emoji.isNotEmpty())
        assertTrue(p.suggest("chunsch", TypingContext.NONE).emoji.isEmpty())
    }

    // endregion

    // region next words

    @Test fun nextWordsAreTheOwnersFirstFromTheirFirstUse() {
        val history = UserHistory()
        history.learn("ich", null)
        history.learn("ha", "ich")
        val after = own(history).predict(TypingContext("ich"), 3)
        assertEquals("ha", after.first())
        assertEquals(3, after.size)
        // German knows "ich" and backs the person's words up.
        assertTrue(after.drop(1).all { history.count(it) == 0 })
        assertNotEquals("ha", german(history).predict(TypingContext("ich"), 3).first())
    }

    @Test fun afterTwoWordsTheirContinuationLeads() {
        val history = UserHistory()
        history.learn("gäll", "chunsch", beforePrevious = "du")
        history.learn("au", "chunsch")
        history.learn("au", "chunsch")
        // After "chunsch" alone, "au" (twice) leads; after "du chunsch", what followed both words does.
        assertEquals("au", own(history).predict(TypingContext("chunsch"), 3).first())
        assertEquals("gäll", own(history).predict(TypingContext("chunsch", "du"), 3).first())
    }

    /** After a word German does not know, the strip offers the words the person writes most, not German's commonest. */
    @Test fun afterAnUnknownWordComeTheWordsWrittenMost() {
        val history = learned("grüezi", "grüezi", "grüezi", "merci", "merci", "gäll", "chunsch")
        val after = own(history).predict(TypingContext("chunsch"), 3)
        assertEquals(listOf("grüezi", "merci", "gäll"), after)
        // Never the word just written, nor one the person removed.
        history.block("grüezi")
        assertEquals(listOf("merci", "gäll"), own(history).predict(TypingContext("chunsch"), 3).take(2))
    }

    /** The words written most fill the strip in order of use, however many words the person has. */
    @Test fun theWordsWrittenMostAreFoundAmongMany() {
        val history = UserHistory()
        fun word(i: Int) = "wort" + ('a' + i / 26) + ('a' + i % 26)
        for (i in 0 until 400) history.learn(word(i), null, weight = 1 + i % 7)
        history.learn("chunsch", null, weight = 50)
        history.learn("grüezi", null, weight = 40)
        history.learn("merci", null, weight = 30)
        history.learn("gäll", null, weight = 30)
        // Never the word just written; ties in key order ("gäll" before "merci", then the first of the 7s).
        assertEquals(listOf("grüezi", "gäll", "merci", "wortag"), own(history).predict(TypingContext("chunsch"), 4))
    }

    @Test fun aNewPersonStillGetsWords() {
        assertEquals(3, own(UserHistory()).predict(TypingContext("chunsch"), 3).size)
    }

    // endregion

    // region the engine

    private class Store(val history: UserHistory = UserHistory()) : SuggestionEngine.HistoryStore {
        override fun load() = history
        override fun save(history: UserHistory) = Unit
    }

    private val direct = Executor { it.run() }

    private fun engine(store: Store, opened: MutableList<String> = ArrayList()) = SuggestionEngine(
        openLexicon = { lang ->
            synchronized(opened) { opened.add(lang) }
            Dictionaries.lexicon(lang)
        },
        store = store,
        deliver = direct,
        worker = worker,
    )

    private fun ask(e: SuggestionEngine, typed: String, languages: List<String>, autoCorrect: Boolean = true) =
        e.await(SuggestionEngine.Query(typed, TypingContext.NONE, languages, KeyLayout.QWERTZ, autoCorrect), timeoutMs = 10_000)!!

    @Test fun schweizerdeutschReadsGermanOnceAndPutsTheOwnersWordsFirst() {
        val opened = ArrayList<String>()
        val e = engine(Store(), opened)
        e.learn("chunsch", TypingContext.NONE)
        val answer = ask(e, "chu", listOf("gsw", "de"))
        assertEquals(listOf("de"), opened)
        assertEquals("chunsch", answer.result.suggestions.first())
        assertNull(ask(e, "hallp", listOf("gsw", "de")).result.autoCorrection)
        // German leading corrects as it always has, from the same dictionary.
        assertEquals("hallo", ask(e, "hallp", listOf("de", "gsw")).result.autoCorrection)
        assertEquals(listOf("de"), opened)
    }

    /** Behind English, Schweizerdeutsch opens no German: English typing gets no German words and no German corrections. */
    @Test fun behindEnglishItBringsNoGerman() {
        val opened = ArrayList<String>()
        val e = engine(Store(), opened)
        val answer = ask(e, "nacht", listOf("en", "gsw"))
        assertEquals(listOf("en"), opened)
        assertFalse("Nacht" in answer.result.suggestions)
        assertNotEquals("Nacht", answer.result.autoCorrection)
    }

    /** Only a primary Schweizerdeutsch gets the own-words predictor; every other mix gets the one it always had. */
    @Test fun otherLanguagesKeepTheirPredictor() {
        val built = ArrayList<String>()
        fun stand(kind: String) = object : SuggestionEngine.Predictor {
            override fun suggest(typed: String, context: TypingContext, allowAutoCorrect: Boolean) =
                WordPredictor.Result(typed, listOf(kind), null, false, emptyList())
            override fun predict(context: TypingContext, limit: Int) = emptyList<String>()
            override fun noteCommitted(word: String) = Unit
        }
        val e = SuggestionEngine(
            openLexicon = { Dictionaries.lexicon(it) },
            store = Store(),
            deliver = direct,
            worker = worker,
            newPredictor = { lexicons, _, _ -> built.add(lexicons.joinToString(",") { it.language }); stand("dictionary") },
            newOwnWordsPredictor = { lexicons, _, _ -> built.add("own:" + lexicons.joinToString(",") { it.language }); stand("own") },
        )
        assertEquals("dictionary", ask(e, "a", listOf("en")).result.suggestions.single())
        assertEquals("dictionary", ask(e, "a", listOf("de", "gsw")).result.suggestions.single())
        assertEquals("own", ask(e, "a", listOf("gsw", "en")).result.suggestions.single())
        assertEquals("dictionary", ask(e, "a", listOf("en", "de")).result.suggestions.single())
        assertEquals(listOf("en", "de", "own:de,en", "en,de"), built)
    }

    /** Space's decision ([SpaceCorrector.decide], Enter's wait) finds nothing to put in for a word typed in Schweizerdeutsch. */
    @Test fun spaceCommitsWhatWasTyped() {
        val e = engine(Store())
        val corrector = SpaceCorrector(e, object : SpaceCorrector.Host {
            override val mirror = BeforeCursorMirror { 0L }
            override val composing: CharSequence = ""
            override fun editor(): LateCorrection.Editor? = null
            override fun textBeforeCursor(length: Int): CharSequence? = null
            override fun relearn(typed: String, fix: String, context: TypingContext) = Unit
            override fun corrected(late: LateCorrection, fix: String, undoable: Boolean) = Unit
        })
        for (typed in listOf("hallp", "isch", "znacht")) {
            val swiss = corrector.decide(SuggestionEngine.Query(typed, TypingContext.NONE, listOf("gsw"), KeyLayout.QWERTZ, autoCorrect = true), waitMs = 10_000)
            assertNull(typed, swiss!!.result.autoCorrection)
            val german = corrector.decide(SuggestionEngine.Query(typed, TypingContext.NONE, listOf("de"), KeyLayout.QWERTZ, autoCorrect = true), waitMs = 10_000)
            assertNotEquals(typed, null, german!!.result.autoCorrection)
        }
    }

    /** Touch and hold "Remove suggestion" forgets a word in Schweizerdeutsch too. */
    @Test fun aRemovedWordIsForgotten() {
        val store = Store()
        val e = engine(store)
        e.learn("chunsch", TypingContext.NONE)
        assertEquals("chunsch", ask(e, "chu", listOf("gsw")).result.suggestions.first())
        e.block("chunsch")
        assertFalse("chunsch" in ask(e, "chu", listOf("gsw")).result.suggestions)
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertFalse(store.history.knows("chunsch"))
    }

    @Test fun glideTakesTheOwnersWordsFromTheirFirstUse() {
        val store = Store()
        val e = engine(store)
        e.learn("chunsch", TypingContext.NONE)
        e.learn("Grüezi", TypingContext.NONE)
        e.learn("Grüezi", TypingContext.NONE)
        e.learn("Grüezi", TypingContext.NONE)
        var swiss: Pair<Set<String>, List<Pair<String, Int>>>? = null
        e.glideWords(listOf("gsw"), KeyLayout.QWERTZ, minLearned = 3) { lexicons, learned -> swiss = lexicons.keys to learned }
        // glideWords is newest-wins: a task the worker has not started yet is dropped once a newer one is asked,
        // so let the Swiss one run before asking for German (CI failed here on 2026-12-12 with swiss still null).
        worker.submit {}.get(10, TimeUnit.SECONDS)
        var german: Pair<Set<String>, List<Pair<String, Int>>>? = null
        e.glideWords(listOf("de"), KeyLayout.QWERTZ, minLearned = 3) { lexicons, learned -> german = lexicons.keys to learned }
        worker.submit {}.get(10, TimeUnit.SECONDS)
        assertEquals(setOf("de"), swiss!!.first)
        val weight = SuggestionEngine.OWN_GLIDE_WEIGHT
        assertTrue(weight >= GlideEngine.LEARNED_MIN_COUNT)
        assertEquals(setOf("chunsch" to weight, "Grüezi" to 3 * weight), swiss!!.second.toSet())
        // German glides a learned word from its third use, as before.
        assertEquals(setOf("de"), german!!.first)
        assertEquals(listOf("Grüezi" to 3), german!!.second)
    }

    // endregion
}
