package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.Dictionaries
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.UserHistory
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One copy of each dictionary per process, read once however many sessions ask. */
class SharedLexiconsTest {
    private val lexicon: Lexicon by lazy { Dictionaries.lexicon("nl") }

    @Test fun readsALanguageOnceWhileItIsHeld() {
        val reads = AtomicInteger()
        val first = SharedLexicons.open("test-once") { reads.incrementAndGet(); lexicon }
        val second = SharedLexicons.open("test-once") { reads.incrementAndGet(); lexicon }
        assertSame(first, second)
        assertEquals(1, reads.get())
    }

    @Test fun sessionsAskingAtOnceShareOneRead() {
        val reads = AtomicInteger()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        val answers = (1..8).map {
            pool.submit<Lexicon?> {
                start.await()
                SharedLexicons.open("test-shared") {
                    reads.incrementAndGet()
                    Thread.sleep(20)
                    lexicon
                }
            }
        }
        start.countDown()
        for (a in answers) assertSame(lexicon, a.get(10, TimeUnit.SECONDS))
        assertEquals(1, reads.get())
        pool.shutdown()
    }

    @Test fun aLanguageWithoutADictionaryIsNotLookedForAgain() {
        val reads = AtomicInteger()
        repeat(3) { assertNull(SharedLexicons.open("test-missing") { reads.incrementAndGet(); throw FileNotFoundException() }) }
        assertEquals(1, reads.get())
    }

    @Test fun aBrokenReadIsThrownAndTriedAgain() {
        val reads = AtomicInteger()
        repeat(2) {
            assertThrows(IOException::class.java) { SharedLexicons.open("test-broken") { reads.incrementAndGet(); throw IOException("bad") } }
        }
        assertSame(lexicon, SharedLexicons.open("test-broken") { reads.incrementAndGet(); lexicon })
        assertEquals(3, reads.get())
    }

    /**
     * The keyboard (SuggestionEngine's openLexicon) and the spell checker (SpellModels) open dictionaries
     * through [SharedLexicons]: the spell checker gets the keyboard's copy, without reading it again.
     */
    @Test fun theKeyboardAndTheSpellCheckerShareOneCopy() {
        val reads = AtomicInteger()
        val read = { reads.incrementAndGet(); Dictionaries.lexicon("nl") }
        // The keyboard's suggestion engine holds its copy for as long as the keyboard runs.
        val keyboardsCopy = SharedLexicons.open("test-keyboard-nl", read)
        val models = SpellModels(
            open = { SharedLexicons.open("test-keyboard-$it", read) },
            keyLayout = { KeyLayout.QWERTY },
            history = { UserHistory() },
            loader = Executor { it.run() },
        )
        val model = models.get(listOf("nl"))!!
        assertSame(keyboardsCopy, model.lexicons.single())
        // Android unbinds the spell checker and binds it again: still nothing read.
        models.release()
        assertSame(keyboardsCopy, models.get(listOf("nl"))!!.lexicons.single())
        assertEquals(1, reads.get())
    }
}
