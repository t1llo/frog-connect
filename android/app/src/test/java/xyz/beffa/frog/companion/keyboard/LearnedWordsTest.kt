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
