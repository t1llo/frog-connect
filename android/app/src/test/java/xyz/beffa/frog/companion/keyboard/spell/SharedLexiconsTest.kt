package xyz.beffa.frog.companion.keyboard.spell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.Dictionaries
import xyz.beffa.frog.companion.keyboard.Lexicon
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CountDownLatch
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

    @Test fun aBrokenReadIsTriedAgain() {
        val reads = AtomicInteger()
        repeat(2) { assertNull(SharedLexicons.open("test-broken") { reads.incrementAndGet(); throw IOException("bad") }) }
        assertEquals(2, reads.get())
    }
}
