package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live decodes' bookkeeping GlideEngine keeps: which worker results reach the strip and which stroke
 * GlideLiveOnset's frame decodes on the main thread when the first live word is due before the worker's.
 */
class GlideLiveRequestsTest {
    private val requests = GlideLiveRequests<String>()

    @Test
    fun theNewestResultIsHandedOverAndEndsThePending() {
        val a = requests.request("a")
        assertEquals("a", requests.pending)
        assertTrue(requests.deliver(a))
        assertNull(requests.pending)
        assertNull(requests.takeNow())
    }

    @Test
    fun aNewerUpdateReplacesThePendingOne() {
        requests.request("a")
        requests.request("b")
        assertEquals("b", requests.pending)
        assertEquals("b", requests.takeNow())
        assertNull(requests.pending)
    }

    @Test
    fun anOlderResultDoesNotEndTheNewerPendingStroke() {
        val a = requests.request("a")
        val b = requests.request("b")
        // The worker was decoding a when b came: a's result still comes back first.
        assertTrue(requests.deliver(a))
        assertEquals("b", requests.pending)
        assertTrue(requests.deliver(b))
        assertNull(requests.pending)
    }

    @Test
    fun aResultAfterANewerOneIsDropped() {
        val a = requests.request("a")
        val b = requests.request("b")
        assertTrue(requests.deliver(b))
        assertFalse(requests.deliver(a))
        assertNull(requests.pending)
    }

    @Test
    fun resultsInFlightWhenTheStrokeIsDecodedNowAreDropped() {
        val a = requests.request("a")
        val b = requests.request("b")
        assertEquals("b", requests.takeNow())
        assertFalse(requests.deliver(a))
        assertFalse(requests.deliver(b))
        assertNull(requests.pending)
        // Updates after it are handed over again, and the newest is the one pending.
        val c = requests.request("c")
        assertEquals("c", requests.pending)
        assertTrue(requests.deliver(c))
        assertNull(requests.pending)
    }

    @Test
    fun takeNowWithNothingPendingKeepsResultsInFlight() {
        val a = requests.request("a")
        val b = requests.request("b")
        assertTrue(requests.deliver(b))
        assertNull(requests.takeNow())
        // Nothing was decoded now, so nothing changes: a was overtaken by b already.
        assertFalse(requests.deliver(a))
        val c = requests.request("c")
        assertTrue(requests.deliver(c))
    }

    @Test
    fun cancelDropsEverythingInFlightAndThePending() {
        val a = requests.request("a")
        requests.cancel()
        assertNull(requests.pending)
        assertNull(requests.takeNow())
        assertFalse(requests.deliver(a))
        // The next glide's requests are handed over.
        val b = requests.request("b")
        assertTrue(requests.deliver(b))
    }
}
