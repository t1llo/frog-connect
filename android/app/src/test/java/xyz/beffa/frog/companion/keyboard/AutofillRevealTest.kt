package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.AutofillReveal.Step

class AutofillRevealTest {
    @Test fun allSurfacesMadeThenAFrameThenTheirFramesDrawnReveals() {
        val gate = AutofillReveal()
        assertEquals(Step.HOLD, gate.onLogins(generation = 1, count = 2, now = 1_000))
        assertTrue(gate.holding)
        assertTrue(gate.holds(1))
        // Nothing shows while a surface is missing, nor on a frame before they all exist.
        assertEquals(Step.NONE, gate.onSurfaceCreated(1, 0))
        assertEquals(Step.NONE, gate.onFrame(1))
        assertEquals(Step.NONE, gate.onSynced(1))
        // The last surface asks for one more frame; that frame asks for the logins' own frames, once.
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(1, 1))
        assertEquals(Step.SYNC, gate.onFrame(1))
        assertEquals(Step.NONE, gate.onFrame(1))
        assertTrue(gate.holding)
        // Drawn (or where that cannot be told), they reveal, once.
        assertEquals(Step.REVEAL, gate.onSynced(1))
        assertFalse(gate.holding)
        assertEquals(Step.NONE, gate.onSynced(1))
        assertEquals(Step.NONE, gate.onFrame(1))
        assertEquals(Step.NONE, gate.onTimeout(1, 1_300))
    }

    @Test fun aSurfaceReportedTwiceCountsOnce() {
        val gate = AutofillReveal()
        gate.onLogins(1, 2, 0)
        assertEquals(Step.NONE, gate.onSurfaceCreated(1, 0))
        assertEquals(Step.NONE, gate.onSurfaceCreated(1, 0))
        assertEquals(Step.NONE, gate.onFrame(1))
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(1, 1))
        // An index the response does not have is not a surface of it.
        assertEquals(Step.NONE, gate.onSurfaceCreated(1, 2))
        assertEquals(Step.SYNC, gate.onFrame(1))
        assertEquals(Step.REVEAL, gate.onSynced(1))
    }

    @Test fun aMissingSurfaceRevealsAt300Ms() {
        val gate = AutofillReveal()
        gate.onLogins(4, 2, 5_000)
        gate.onSurfaceCreated(4, 0)
        assertEquals(Step.NONE, gate.onTimeout(4, 5_299))
        assertTrue(gate.holding)
        assertEquals(Step.REVEAL, gate.onTimeout(4, 5_000 + AutofillReveal.TIMEOUT_MS))
        assertFalse(gate.holding)
        // The surface that comes later changes nothing.
        assertEquals(Step.NONE, gate.onSurfaceCreated(4, 1))
        assertEquals(Step.NONE, gate.onFrame(4))
        assertEquals(Step.NONE, gate.onSynced(4))
    }

    @Test fun framesNeverHeldRevealAt300MsAndComeTooLateAfter() {
        // The service's process never answers: the logins show at the timeout, and its late answer
        // changes nothing (the service lets those frames go).
        val gate = AutofillReveal()
        gate.onLogins(5, 1, 0)
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(5, 0))
        assertEquals(Step.SYNC, gate.onFrame(5))
        assertEquals(Step.NONE, gate.onTimeout(5, 299))
        assertEquals(Step.REVEAL, gate.onTimeout(5, 300))
        assertEquals(Step.NONE, gate.onSynced(5))
    }

    @Test fun theTimeoutWaitsWhileTheKeyboardIsHidden() {
        // The response came before the keyboard showed: no surface can be made until it shows.
        val gate = AutofillReveal()
        gate.onLogins(2, 1, 0)
        assertEquals(Step.HOLD, gate.onTimeout(2, 300, shown = false))
        assertTrue(gate.holding)
        // The clock started again then: shown since, the logins still wait for their surface ...
        assertEquals(Step.NONE, gate.onTimeout(2, 599, shown = true))
        // ... which comes with the keyboard's first frames.
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(2, 0))
        assertEquals(Step.SYNC, gate.onFrame(2))
        assertEquals(Step.REVEAL, gate.onSynced(2))
        // Should it never report, the logins show 300 ms after the keyboard was found showing.
        gate.onLogins(3, 1, 1_000)
        assertEquals(Step.HOLD, gate.onTimeout(3, 1_300, shown = false))
        assertEquals(Step.REVEAL, gate.onTimeout(3, 1_600, shown = true))
    }

    @Test fun aStaleGenerationIsIgnored() {
        val gate = AutofillReveal()
        gate.onLogins(7, 1, 0)
        assertEquals(Step.NONE, gate.onSurfaceCreated(6, 0))
        assertEquals(Step.NONE, gate.onFrame(6))
        assertEquals(Step.NONE, gate.onSynced(6))
        assertEquals(Step.NONE, gate.onTimeout(6, 10_000))
        assertTrue(gate.holding)
        assertFalse(gate.holds(6))
        // The field ended (its generation bumped): the held logins' late events change nothing either.
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(7, 0))
        assertEquals(Step.SYNC, gate.onFrame(7))
        gate.cancel()
        assertEquals(Step.NONE, gate.onSynced(7))
        assertEquals(Step.NONE, gate.onSurfaceCreated(7, 0))
        assertEquals(Step.NONE, gate.onTimeout(7, 10_000))
        assertFalse(gate.holding)
    }

    @Test fun anEmptyResponseHidesAtOnce() {
        val gate = AutofillReveal()
        assertEquals(Step.HIDE, gate.onLogins(1, 0, 0))
        assertFalse(gate.holding)
        // Also while logins are held: they are dropped with it.
        gate.onLogins(2, 1, 0)
        assertEquals(Step.HIDE, gate.onLogins(3, 0, 10))
        assertFalse(gate.holding)
        assertEquals(Step.NONE, gate.onSurfaceCreated(2, 0))
        assertEquals(Step.NONE, gate.onTimeout(2, 1_000))
    }

    @Test fun aSecondResponseWhileHeldRevealsOnlyTheNewest() {
        val gate = AutofillReveal()
        gate.onLogins(1, 1, 0)
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(1, 0))
        assertEquals(Step.SYNC, gate.onFrame(1))
        // A newer response comes before the first one's frames are drawn: they reveal nothing.
        assertEquals(Step.HOLD, gate.onLogins(2, 2, 100))
        assertEquals(Step.NONE, gate.onSynced(1))
        assertEquals(Step.NONE, gate.onTimeout(1, 300))
        // The newest waits for both of its own surfaces, from its own start.
        assertEquals(Step.NONE, gate.onSurfaceCreated(2, 1))
        assertEquals(Step.NONE, gate.onFrame(2))
        assertEquals(Step.NONE, gate.onTimeout(2, 399))
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(2, 0))
        assertEquals(Step.SYNC, gate.onFrame(2))
        assertEquals(Step.REVEAL, gate.onSynced(2))
    }

    @Test fun theTimeoutCanBeTuned() {
        val gate = AutofillReveal(timeoutMs = 50)
        gate.onLogins(1, 1, 0)
        assertEquals(Step.NONE, gate.onTimeout(1, 49))
        assertEquals(Step.REVEAL, gate.onTimeout(1, 50))
    }

    @Test fun theHeldGenerationIsWhatARebuildMoves() {
        // AutofillCarry reads which response's logins are still being revealed (R24-06).
        val gate = AutofillReveal()
        assertEquals(null, gate.heldGeneration)
        gate.onLogins(7, 1, 0)
        assertEquals(7, gate.heldGeneration)
        // The rebuild cancels the old row's reveal; the carried logins are held again under a new generation.
        gate.cancel()
        assertEquals(null, gate.heldGeneration)
        assertEquals(Step.NONE, gate.onSurfaceCreated(7, 0))
        gate.onLogins(8, 1, 10)
        assertEquals(8, gate.heldGeneration)
        assertEquals(Step.AWAIT_FRAME, gate.onSurfaceCreated(8, 0))
        assertEquals(Step.SYNC, gate.onFrame(8))
        assertEquals(Step.REVEAL, gate.onSynced(8))
        assertEquals(null, gate.heldGeneration)
    }
}
