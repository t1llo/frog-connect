package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EmojiFontGateTest {
    private fun gate() = EmojiFontGate<String>(retryAfterMs = 30_000L)

    @Test fun fontFirstThenCatalogMatchesOnceWhenTheCatalogArrives() {
        val g = gate()
        assertTrue(g.shouldLoad(0))
        assertNull(g.onFontReady())
        assertEquals("cat", g.onCatalog("cat"))
        assertNull(g.onCatalog("cat"))
        assertNull(g.onFontReady())
    }

    @Test fun catalogFirstThenFontMatchesOnceWhenTheFontArrives() {
        val g = gate()
        assertNull(g.onCatalog("cat"))
        assertTrue(g.shouldLoad(0))
        assertEquals("cat", g.onFontReady())
        assertNull(g.onFontReady())
        assertNull(g.onCatalog("cat"))
    }

    @Test fun onlyOneLoadRunsAtATimeAndNoneOnceTheFontIsIn() {
        val g = gate()
        assertTrue(g.shouldLoad(0))
        assertFalse(g.shouldLoad(1))
        assertFalse(g.shouldLoad(60_000))
        g.onFontReady()
        assertFalse(g.shouldLoad(120_000))
    }

    @Test fun aFailedLoadIsTriedAgainOnALaterOpenButNotSooner() {
        val g = gate()
        assertTrue(g.shouldLoad(1_000))
        g.onFailed(2_000)
        assertFalse(g.shouldLoad(2_000))
        assertFalse(g.shouldLoad(31_999))
        assertTrue(g.shouldLoad(32_000))
        // The second try succeeds: the catalog that was waiting is matched.
        assertNull(g.onCatalog("cat"))
        assertEquals("cat", g.onFontReady())
    }

    @Test fun aLateFailureReportAfterSuccessChangesNothing() {
        val g = gate()
        assertTrue(g.shouldLoad(0))
        assertNull(g.onFontReady())
        g.onFailed(10)
        assertFalse(g.shouldLoad(100_000))
        assertEquals("cat", g.onCatalog("cat"))
    }

    @Test fun racingArrivalsOnTwoThreadsMatchExactlyOnce() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(500) {
                val g = gate()
                g.shouldLoad(0)
                val matches = AtomicInteger()
                val go = CountDownLatch(1)
                val done = CountDownLatch(2)
                pool.execute { go.await(); if (g.onFontReady() != null) matches.incrementAndGet(); done.countDown() }
                pool.execute { go.await(); if (g.onCatalog("cat") != null) matches.incrementAndGet(); done.countDown() }
                go.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertEquals(1, matches.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
