package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.Dictionaries
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.KeyboardPrefs
import xyz.beffa.frog.companion.keyboard.LearnedWords
import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.MemoryPrefs
import xyz.beffa.frog.companion.keyboard.PrefsHistoryStore
import xyz.beffa.frog.companion.keyboard.UserHistory
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The Frog spell checker without Android around it: verdicts, offsets, switches, learned words, loading. */
class FrogSpellCheckerTest {
    private val runNow = Executor { it.run() }
    private val opened = Collections.synchronizedList(ArrayList<String>())

    private fun open(language: String): Lexicon? {
        opened.add(language)
        return if (language in setOf("en", "de", "fr")) Dictionaries.lexicon(language) else null
    }

    private fun checker(
        settings: SpellSettings = SpellSettings(languages = listOf("de")),
        known: KnownWords = KnownWords { false },
        history: UserHistory = UserHistory(),
        loader: Executor = runNow,
        waitMs: Long = SpellModels.WAIT_MS,
    ): FrogSpellChecker {
        val models = SpellModels(::open, { KeyLayout.QWERTZ }, { history }, loader, waitMs)
        return FrogSpellChecker({ settings }, known, models)
    }

    private fun flagged(results: List<FrogSpellChecker.Checked>, text: String): List<String> =
        results.filter { it.verdict.misspelled }.map { text.substring(it.start, it.start + it.length) }

    @Test fun flagsOnlyTheUnknownWordAtItsOffset() {
        val text = "Das ist ein Hauss, oder?"
        val results = checker().checkSentence(text, 5, swissSpelling = false)
        assertEquals(listOf("Das", "ist", "ein", "Hauss", "oder"), results.map { text.substring(it.start, it.start + it.length) })
        val typo = results.single { it.verdict.misspelled }
        assertEquals(12, typo.start)
        assertEquals(5, typo.length)
        // The keyboard's own corrections, its best first.
        assertEquals("Haus", typo.verdict.suggestions.first())
        assertTrue(typo.verdict.suggestions.size <= 5)
    }

    @Test fun suggestionsKeepToTheLimitAsked() {
        val results = checker().checkSentence("Tset", 2, swissSpelling = false)
        assertTrue(results.single().verdict.suggestions.size <= 2)
        assertTrue(checker().checkSentence("Tset", 0, swissSpelling = false).single().verdict.suggestions.isEmpty())
    }

    @Test fun swissGermanNeverFlagsAndLoadsNoDictionary() {
        val gsw = SpellSettings(underline = true, swissGerman = true, languages = emptyList())
        val text = "Grüezi mitenand, chunsch hüt zum Znacht?"
        val results = checker(gsw).checkSentence(text, 5, swissSpelling = true)
        assertEquals(6, results.size)
        assertTrue(results.none { it.verdict.misspelled })
        assertTrue(opened.isEmpty())
    }

    @Test fun theSwitchOffNeverFlags() {
        val off = SpellSettings(underline = false, swissGerman = false, languages = emptyList())
        val results = checker(off).checkSentence("Das ist ein Tset qzxv", 5, swissSpelling = false)
        assertTrue(results.none { it.verdict.misspelled })
        assertTrue(opened.isEmpty())
    }

    @Test fun learnedWordsNeverFlag() {
        val text = "Grüezi mitenand"
        assertEquals(listOf("Grüezi", "mitenand"), flagged(checker().checkSentence(text, 5, false), text))
        val known = KnownWords { UserHistory.keyOf(it) == "grüezi" }
        assertEquals(listOf("mitenand"), flagged(checker(known = known).checkSentence(text, 5, false), text))
    }

    @Test fun learnedWordsCountInsideWords() {
        val deEn = SpellSettings(languages = listOf("de", "en"))
        val text = "Zorbix's Tastatur, Zorbixs Haus und das Zorbix-Haus"
        assertEquals(listOf("Zorbix's", "Zorbixs", "Zorbix-Haus"), flagged(checker(deEn).checkSentence(text, 5, false), text))
        val known = KnownWords { UserHistory.keyOf(it) == "zorbix" }
        assertTrue(flagged(checker(deEn, known = known).checkSentence(text, 5, false), text).isEmpty())
    }

    @Test fun otherScriptsAreNotUnderlined() {
        val text = "Привет мир, 日本語のテキスト und مرحبا, aber Tset"
        assertEquals(listOf("Tset"), flagged(checker(SpellSettings(languages = listOf("de", "en"))).checkSentence(text, 5, false), text))
    }

    @Test fun theKeyboardsSavedWordsAreKnown() {
        val prefs = MemoryPrefs("learned_words" to "grüezi\t3\tGrüezi\nfrog\t2", "kept_words" to "helo")
        val known = SavedKnownWords(KeyboardPrefs(prefs))
        assertTrue(known.knows("Grüezi"))
        assertTrue(known.knows("grüezi"))
        assertTrue(known.knows("Frog"))
        assertTrue(known.knows("helo"))
        assertFalse(known.knows("mitenand"))
        // The keyboard saves again: read from then on.
        val before = known.history()
        assertSame(before, known.history())
        prefs.edit().putString("learned_words", "grüezi\t3\tGrüezi\nmitenand\t2").apply()
        assertTrue(known.knows("mitenand"))
        assertFalse(known.knows("frog"))
        assertTrue(known.history() !== before)
    }

    @Test fun aWordTypedOnceIsTheOneBeingChecked() {
        // The keyboard learns each word it commits at once: a typo typed once is in the history, and still a typo.
        val prefs = MemoryPrefs("learned_words" to "tset\t1\nmitenand\t2")
        val known = SavedKnownWords(KeyboardPrefs(prefs))
        assertFalse(known.knows("Tset"))
        assertTrue(known.knows("mitenand"))
        val text = "Das ist ein Tset"
        assertEquals(listOf("Tset"), flagged(checker(known = known).checkSentence(text, 5, false), text))
        // Typed a second time, it is the person's word.
        prefs.edit().putString("learned_words", "tset\t2\nmitenand\t2").apply()
        assertTrue(flagged(checker(known = known).checkSentence(text, 5, false), text).isEmpty())
    }

    /**
     * The service asks [TypedWords]: [LearnedWords] at the keyboard's bar. Before the keyboard runs, the
     * last save answers; once it has loaded its history, a word stops being underlined at its second use,
     * before the keyboard saves again, and is underlined again once removed from the strip.
     */
    @Test fun typedWordsFollowTheKeyboardLive() {
        val raw = MemoryPrefs("learned_words" to "tset\t1\nmitenand\t2\nzorbixx\t1", "kept_words" to "zorbixx")
        val prefs = KeyboardPrefs(raw)
        val known = TypedWords(prefs)
        val text = "Das ist ein Tset von Zorbix"
        val underlined = { flagged(checker(known = known).checkSentence(text, 5, false), text) }
        LearnedWords.attach(null)
        try {
            assertTrue(known.knows("Mitenand"))
            assertTrue(known.knows("zorbixx"))
            assertFalse(known.knows("tset"))
            assertEquals(listOf("Tset", "Zorbix"), underlined())
            // The keyboard loads its history: from now on it answers.
            val history = PrefsHistoryStore(prefs).load()
            history.learn("zorbix", null)
            assertEquals(listOf("Tset", "Zorbix"), underlined())
            history.learn("tset", null)
            history.learn("Zorbix", null)
            assertEquals(emptyList<String>(), underlined())
            assertEquals("tset\t1\nmitenand\t2\nzorbixx\t1", raw.values["learned_words"])
            history.block("tset")
            assertEquals(listOf("Tset"), underlined())
        } finally {
            LearnedWords.attach(null)
        }
    }

    @Test fun removedSuggestionsAreNoCorrections() {
        val prefs = MemoryPrefs()
        val known = SavedKnownWords(KeyboardPrefs(prefs))
        val suggested = { checker(known = known, history = known.history()).checkSentence("Hauss", 5, false).single().verdict.suggestions }
        assertTrue(suggested().toString(), "Haus" in suggested())
        // Removed from the strip with "Remove suggestion": the keyboard blocks it, and so does the spell checker.
        prefs.edit().putString("blocked_words", "haus").apply()
        assertTrue(known.history().isBlocked("Haus"))
        assertFalse(suggested().toString(), "Haus" in suggested())
    }

    @Test fun suggestsThePersonsOwnWords() {
        val history = UserHistory().apply { repeat(5) { learn("Chuchichäschtli", null) } }
        val results = checker(history = history).checkSentence("Chuchichäschtlu", 5, false)
        assertTrue(results.single().verdict.suggestions.toString(), "Chuchichäschtli" in results.single().verdict.suggestions)
    }

    @Test fun nothingIsUnderlinedWhileTheDictionariesLoad() {
        val never = Executor { }
        val results = checker(loader = never, waitMs = 20).checkSentence("Das ist ein Tset", 5, false)
        assertEquals(4, results.size)
        assertTrue(results.none { it.verdict.misspelled })
    }

    @Test fun nothingIsUnderlinedWithoutAnyDictionary() {
        val results = checker(SpellSettings(languages = listOf("xx"))).checkSentence("qzxv tset", 5, false)
        assertTrue(results.none { it.verdict.misspelled })
        assertEquals(listOf("xx"), opened)
    }

    @Test fun wordQuestions() {
        val c = checker(SpellSettings(languages = listOf("en")))
        assertFalse(c.checkWord("hello,", 5, false).misspelled)
        val helo = c.checkWord("helo", 5, false)
        assertTrue(helo.misspelled)
        assertTrue(helo.suggestions.toString(), "hello" in helo.suggestions)
        val two = c.checkWord("hello,wrold", 5, false)
        assertTrue(two.misspelled)
        assertTrue(two.suggestions.isEmpty())
        assertFalse(c.checkWord("https://example.com", 5, false).misspelled)
        assertFalse(c.checkWord("", 5, false).misspelled)
    }

    @Test fun onlyTheFirstTyposOfAQuestionGetCorrections() {
        val text = (1..20).joinToString(" ") { "Tset" }
        val results = checker().checkSentence(text, 3, false)
        assertEquals(20, results.count { it.verdict.misspelled })
        assertEquals(FrogSpellChecker.MAX_CORRECTED, results.count { it.verdict.suggestions.isNotEmpty() })
    }

    @Test fun answersQuicklyAfterWarmUp() {
        val c = checker(SpellSettings(languages = listOf("de", "en")))
        val text = "Morgen gehen wir mit den Kindern auf den Spielplatz, danach essen wir Frühlingsrollen. Das wird ein shcöner Tag mit vile Sonne"
        repeat(20) { c.checkSentence(text, 5, false) }
        val words = SpellRules.words(text).size
        val started = System.nanoTime()
        repeat(20) { c.checkSentence(text, 5, false) }
        val perWordMs = (System.nanoTime() - started) / 1e6 / (20 * words)
        assertTrue("$perWordMs ms a word", perWordMs < 5)
    }

    @Test fun correctsQuicklyAfterWarmUp() {
        // Misspelled words alone, each with up to five corrections: the costly case.
        val history = UserHistory().apply { for (i in 0 until 3000) learn("wort$i", null) }
        val c = checker(SpellSettings(languages = listOf("de", "en", "fr")), history = history)
        val typos = listOf("shcöner", "Fereinn", "Hauss", "Spielpaltz", "Frühlingsfrien", "recieve", "helo", "Kindre", "gehne", "Sonen")
        for (t in typos) assertTrue(t, c.checkWord(t, 5, false).misspelled)
        repeat(5) { for (t in typos) c.checkWord(t, 5, false) }
        val started = System.nanoTime()
        repeat(5) { for (t in typos) c.checkWord(t, 5, false) }
        val perTypoMs = (System.nanoTime() - started) / 1e6 / (5 * typos.size)
        assertTrue("$perTypoMs ms a misspelled word", perTypoMs < 20)
    }

    @Test fun safeFromManyThreadsAtOnce() {
        val c = checker(SpellSettings(languages = listOf("de", "en")))
        val text = "Das ist ein Tset mit vile Fehlern und helo world"
        val expected = flagged(c.checkSentence(text, 5, false), text)
        val pool = Executors.newFixedThreadPool(4)
        val answers = (1..40).map { pool.submit<List<String>> { flagged(c.checkSentence(text, 5, false), text) } }
        for (a in answers) assertEquals(expected, a.get(30, TimeUnit.SECONDS))
        pool.shutdown()
    }

    @Test fun modelsLoadOncePerLanguagesAndLayout() {
        var layout = KeyLayout.QWERTZ
        val models = SpellModels(::open, { layout }, { UserHistory() }, runNow)
        val de = models.get(listOf("de"))
        assertSame(de, models.get(listOf("de")))
        assertEquals(listOf("de"), opened)
        val deEn = models.get(listOf("de", "en"))
        assertEquals(listOf("de", "en"), deEn!!.dictionary.languages)
        layout = KeyLayout.QWERTY
        assertTrue(models.get(listOf("de", "en")) !== deEn)
        models.release()
        assertTrue(models.get(listOf("de", "en")) !== deEn)
        assertNull(models.get(emptyList()))
    }

    @Test fun aLoadThatFailedIsTriedAgain() {
        var fail = true
        val models = SpellModels(
            { if (fail) throw OutOfMemoryError("busy") else open(it) },
            { KeyLayout.QWERTZ }, { UserHistory() }, runNow,
        )
        val c = FrogSpellChecker({ SpellSettings(languages = listOf("de", "en")) }, { false }, models)
        // Nothing underlined while a dictionary is missing for a passing reason, rather than all of its words.
        assertTrue(c.checkSentence("Das ist ein Tset", 5, false).none { it.verdict.misspelled })
        fail = false
        assertEquals(listOf("Tset"), flagged(c.checkSentence("Das ist ein Tset", 5, false), "Das ist ein Tset"))
    }

    @Test fun oneLanguageFailingUnderlinesNothing() {
        val models = SpellModels(
            { if (it == "en") throw java.io.IOException("broken") else open(it) },
            { KeyLayout.QWERTZ }, { UserHistory() }, runNow,
        )
        val c = FrogSpellChecker({ SpellSettings(languages = listOf("de", "en")) }, { false }, models)
        // German alone would underline "weekend"; with English failing, nothing is.
        assertTrue(c.checkSentence("Das weekend", 5, false).none { it.verdict.misspelled })
    }

    @Test fun aFailingLoadUnderlinesNothing() {
        val models = SpellModels({ throw IllegalStateException("broken") }, { KeyLayout.QWERTY }, { UserHistory() }, runNow)
        val c = FrogSpellChecker({ SpellSettings(languages = listOf("de")) }, { false }, models)
        assertTrue(c.checkSentence("qzxv", 5, false).none { it.verdict.misspelled })
    }
}
