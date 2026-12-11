package xyz.beffa.frog.companion.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** [LearnedWords], the spell checker's view of the words the person typed, and the thread-safe [UserHistory.knows] under it. */
class LearnedWordsTest {
    @Before @After fun forget() {
        LearnedWords.attach(null)
    }

    @Test fun knowsTheSavedWordsInAnyCase() {
        val raw = MemoryPrefs("learned_words" to "grüezi\t3\nchunsch\t1\tChunsch\nhello\t2")
        val prefs = KeyboardPrefs(raw)
        assertTrue(LearnedWords.knows(prefs, "Grüezi"))
        assertTrue(LearnedWords.knows(prefs, "GRÜEZI"))
        assertTrue(LearnedWords.knows(prefs, " chunsch "))
        assertTrue(LearnedWords.knows(prefs, "hello"))
        assertFalse(LearnedWords.knows(prefs, "hallo"))
        assertFalse(LearnedWords.knows(prefs, ""))
        assertFalse(LearnedWords.knows(prefs, "  "))
        // A new save is read again.
        prefs.learnedWords = "hallo\t1"
        assertTrue(LearnedWords.knows(prefs, "hallo"))
        assertFalse(LearnedWords.knows(prefs, "grüezi"))
        assertFalse(LearnedWords.knows(KeyboardPrefs(MemoryPrefs()), "hallo"))
    }

    /** Once the keyboard has loaded its history, a word counts from the moment it is learned, and no longer once removed. */
    @Test fun followsTheKeyboardLive() {
        val raw = MemoryPrefs("learned_words" to "grüezi\t3")
        val prefs = KeyboardPrefs(raw)
        val history = PrefsHistoryStore(prefs).load()
        assertTrue(LearnedWords.knows(prefs, "grüezi"))
        assertFalse(LearnedWords.knows(prefs, "Chunsch"))
        history.learn("chunsch", null)
        assertTrue(LearnedWords.knows(prefs, "Chunsch"))
        // Not saved yet: the live history answers, not the prefs.
        assertEquals("grüezi\t3", raw.values["learned_words"])
        history.block("chunsch")
        assertFalse(LearnedWords.knows(prefs, "chunsch"))
        history.learn("gäll", "grüezi")
        history.unlearn("gäll", "grüezi")
        assertFalse(LearnedWords.knows(prefs, "gäll"))
        history.clear()
        assertFalse(LearnedWords.knows(prefs, "grüezi"))
    }

    /**
     * A caller can ask for more than one use, the bar the keyboard itself sets a word no dictionary has
     * ([UserHistory.EXPLICIT]); a word kept as typed passes any bar. Live and saved alike.
     */
    @Test fun countsUsesForACallerThatWantsMoreThanOne() {
        val raw = MemoryPrefs("learned_words" to "grüezi\t3\nhelo\t1\nteh\t1", "kept_words" to "helo")
        val prefs = KeyboardPrefs(raw)
        assertEquals(3, LearnedWords.uses(prefs, "Grüezi"))
        assertEquals(1, LearnedWords.uses(prefs, "teh"))
        assertEquals(0, LearnedWords.uses(prefs, "hallo"))
        assertEquals(0, LearnedWords.uses(prefs, " "))
        assertTrue(LearnedWords.knows(prefs, "teh"))
        assertFalse(LearnedWords.knows(prefs, "teh", minUses = UserHistory.EXPLICIT))
        assertTrue(LearnedWords.knows(prefs, "grüezi", minUses = UserHistory.EXPLICIT))
        assertTrue(LearnedWords.knows(prefs, "helo", minUses = UserHistory.EXPLICIT))

        val history = PrefsHistoryStore(prefs).load()
        history.learn("teh", null)
        assertEquals(2, LearnedWords.uses(prefs, "teh"))
        assertTrue(LearnedWords.knows(prefs, "teh", minUses = UserHistory.EXPLICIT))
        history.unlearn("teh", null)
        assertFalse(LearnedWords.knows(prefs, "teh", minUses = UserHistory.EXPLICIT))
        history.learn("gäll", null)
        history.keep("gäll")
        assertTrue(LearnedWords.knows(prefs, "gäll", minUses = UserHistory.EXPLICIT))
        history.block("gäll")
        assertFalse(LearnedWords.knows(prefs, "gäll"))
        assertEquals(0, LearnedWords.uses(prefs, "gäll"))
    }

    @Test fun forgetsWordsEvictedAsTheRarest() {
        val history = UserHistory(maxWords = 20)
        history.learn("bleibt", null, weight = 5)
        fun word(i: Int) = "wort" + ('a' + i / 26) + ('a' + i % 26)
        repeat(30) { history.learn(word(it), null) }
        assertTrue(history.wordCount <= 20)
        assertTrue(history.knows("bleibt"))
        var forgotten = 0
        repeat(30) {
            assertEquals(word(it), history.word(word(it)) != null, history.knows(word(it)))
            if (!history.knows(word(it))) forgotten++
        }
        assertTrue(forgotten > 0)
    }

    /**
     * Words are forgotten least used first and, among those, learned longest ago first; the word just
     * learned never goes, even used once (in Schweizerdeutsch it is a word from then on). The order of use
     * survives a save.
     */
    @Test fun forgetsTheOldestOfTheRarestButNeverTheWordJustLearned() {
        fun word(i: Int) = "wort" + ('a' + i / 26) + ('a' + i % 26)
        val history = UserHistory(maxWords = 20)
        history.learn("bleibt", null, weight = 5)
        repeat(19) { history.learn(word(it), null) }
        // Full: the next new word drops the two oldest words used once, not itself.
        history.learn("neu", null)
        assertTrue(history.knows("neu"))
        assertFalse(history.knows(word(0)))
        assertFalse(history.knows(word(1)))
        assertTrue(history.knows(word(2)))
        assertTrue(history.knows("bleibt"))
        // Using an old word again makes it recent (still used once, after the undo).
        history.learn(word(2), null)
        history.unlearn(word(2), null)
        assertEquals(1, history.count(word(2)))
        val back = UserHistory.decode(history.encodeWords(), maxWords = 20)
        repeat(3) { back.learn("neuer" + ('a' + it), null) }
        assertTrue(back.knows(word(2)))
        assertFalse(back.knows(word(3)))
        assertFalse(back.knows(word(4)))
        assertTrue(back.knows("neu"))
        assertTrue(back.knows("neuerc"))
    }

    /** The spell checker asks from its own threads while the suggestion worker learns. */
    @Test fun safeToAskWhileTheKeyboardLearns() {
        fun word(i: Int) = "wort" + ('a' + i / 26) + ('a' + i % 26)
        val history = UserHistory(maxWords = 200)
        LearnedWords.attach(history)
        val prefs = KeyboardPrefs(MemoryPrefs())
        val stop = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val readers = (1..3).map {
            Thread {
                try {
                    while (stop.count > 0) {
                        for (i in 0 until 50) LearnedWords.knows(prefs, word(i))
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }.apply { start() }
        }
        repeat(5_000) { history.learn(word(it % 400), null) }
        stop.countDown()
        readers.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }
        assertEquals(null, failure.get())
        var known = 0
        history.forEachWord { key, _ -> if (LearnedWords.knows(prefs, key)) known++ }
        assertEquals(history.wordCount, known)
        assertTrue(known > 100)
    }
}
