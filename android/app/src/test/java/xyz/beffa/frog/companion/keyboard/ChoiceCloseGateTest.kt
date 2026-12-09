package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The strip's hold while a typed long-press choice's panel lingers ([ChoiceCloseGate]), driven the way
 * FrogKeyboardService drives it: [ChoiceCloseGate.closing] from onChoicesClosing, [ChoiceCloseGate.holds]
 * at the top of every strip rebuild, [ChoiceCloseGate.release] from onChoicesClosed and the cap.
 */
class ChoiceCloseGateTest {

    /** The service's strip side: rebuilds that pass the gate, and the cap posted at [ChoiceCloseGate.closing]. */
    private class Service {
        val gate = ChoiceCloseGate()
        var rebuilds = 0
        var capAt = NO_CAP
        /** Whether the strip is on screen (the cap and the close rebuild only then). */
        var attached = true

        fun rebuildStrip(now: Long) {
            if (gate.holds(now)) return
            rebuilds++
        }

        fun onChoicesClosing(now: Long) {
            gate.closing(now)
            capAt = now + ChoiceCloseGate.CAP_MS
        }

        fun onChoicesClosed(now: Long) {
            capAt = NO_CAP
            if (gate.release() && attached) rebuildStrip(now)
        }

        /** endChoiceClose: onStartInputView, onFinishInputView (before the panel is dropped) and onDestroy. */
        fun endChoiceClose() {
            capAt = NO_CAP
            gate.release()
        }

        /** onStartInputView: the hold ends first, the field's own refresh comes at its end. */
        fun onStartInputView(now: Long) {
            endChoiceClose()
            rebuildStrip(now)
        }

        /** onFinishInputView: the hold ends, then keys.cancelAll() drops the panel (its close callback). */
        fun onFinishInputView(now: Long) {
            endChoiceClose()
            onChoicesClosed(now)
        }

        /** Runs the cap if it is due at [now]. */
        fun tick(now: Long) {
            if (capAt == NO_CAP || now < capAt) return
            capAt = NO_CAP
            if (gate.release() && attached) rebuildStrip(now)
        }

        companion object {
            const val NO_CAP = -1L
        }
    }

    @Test fun rebuildsDuringTheLingerAreHeldAndTheCloseRebuildsOnce() {
        val s = Service()
        s.rebuildStrip(1_000)
        assertEquals(1, s.rebuilds)
        s.onChoicesClosing(1_000)
        // The commit's refresh (next frame), a suggestion answer and a second frame: all held.
        s.rebuildStrip(1_016)
        s.rebuildStrip(1_020)
        s.rebuildStrip(1_033)
        assertEquals(1, s.rebuilds)
        assertEquals(3, s.gate.held)
        assertTrue(s.gate.isClosing)
        // The panel goes: exactly one rebuild, in that callback.
        s.onChoicesClosed(1_050)
        assertEquals(2, s.rebuilds)
        assertFalse(s.gate.isClosing)
        assertEquals(0, s.gate.held)
        // The cap was dropped with it: nothing more later.
        s.tick(1_000 + ChoiceCloseGate.CAP_MS)
        assertEquals(2, s.rebuilds)
        // Rebuilds pass again.
        s.rebuildStrip(1_066)
        assertEquals(3, s.rebuilds)
    }

    @Test fun theCapOpensTheGateOnce() {
        val s = Service()
        s.onChoicesClosing(1_000)
        s.rebuildStrip(1_016)
        s.tick(1_000 + ChoiceCloseGate.CAP_MS - 1)
        assertEquals(0, s.rebuilds)
        s.tick(1_000 + ChoiceCloseGate.CAP_MS)
        assertEquals(1, s.rebuilds)
        // A close arriving after the cap, or the cap running again, rebuilds nothing more.
        s.onChoicesClosed(1_300)
        s.tick(1_400)
        assertEquals(1, s.rebuilds)
        assertFalse(s.gate.release())
    }

    @Test fun aGateLeftOpenPastTheCapStopsHoldingByItself() {
        // The cap's runnable is late (or never comes): rebuilds pass once the cap's time is over.
        val g = ChoiceCloseGate()
        g.closing(1_000)
        assertTrue(g.holds(1_000 + ChoiceCloseGate.CAP_MS - 1))
        assertFalse(g.holds(1_000 + ChoiceCloseGate.CAP_MS))
        // A clock read before the close never holds either.
        assertFalse(g.holds(999))
        // It still reports the linger once when released.
        assertTrue(g.release())
        assertFalse(g.release())
    }

    @Test fun aDroppedPanelOrANewFieldOpensTheGate() {
        // hideMoreKeys, a new panel, a layout swap or the keyboard reset for a new or finished field drop
        // the panel: the overlay runs its close callback then, which opens the gate and rebuilds once.
        val s = Service()
        s.onChoicesClosing(1_000)
        s.rebuildStrip(1_016)
        s.onChoicesClosed(1_020)
        assertEquals(1, s.rebuilds)
        assertFalse(s.gate.holds(1_021))
        // A refresh for the new field right after is not held.
        s.rebuildStrip(1_021)
        assertEquals(2, s.rebuilds)
    }

    @Test fun aSecondClosingKeepsTheFirstStart() {
        val g = ChoiceCloseGate()
        g.closing(1_000)
        g.closing(1_200)
        assertFalse(g.holds(1_000 + ChoiceCloseGate.CAP_MS))
        // Nothing lingering: nothing to release, nothing held.
        g.release()
        assertFalse(g.release())
        assertFalse(g.holds(1_300))
        assertEquals(0, g.held)
    }

    @Test fun aNewFieldEndsTheHoldAndItsOwnRefreshIsNotHeld() {
        // onStartInputView during a linger (an app restarting its input after the typed choice): the
        // strip is rebuilt for the new field at once, and the panel's later close rebuilds nothing more.
        val s = Service()
        s.onChoicesClosing(1_000)
        s.rebuildStrip(1_016)
        s.onStartInputView(1_020)
        assertEquals(1, s.rebuilds)
        assertEquals(Service.NO_CAP, s.capAt)
        s.onChoicesClosed(1_033)
        s.tick(1_000 + ChoiceCloseGate.CAP_MS)
        assertEquals(1, s.rebuilds)
    }

    @Test fun aFinishingFieldDropsThePanelWithoutRebuildingTheStrip() {
        // onFinishInputView: the panel cancelAll drops is closed, but the strip is not rebuilt for a field
        // that is going, and no cap is left to run later.
        val s = Service()
        s.onChoicesClosing(1_000)
        s.rebuildStrip(1_016)
        s.onFinishInputView(1_020)
        assertEquals(0, s.rebuilds)
        assertFalse(s.gate.isClosing)
        s.tick(1_000 + ChoiceCloseGate.CAP_MS)
        assertEquals(0, s.rebuilds)
    }

    @Test fun aPanelClosedWhileTheStripIsOffScreenRebuildsNothing() {
        // The window going away detaches the views: the panel's close (or the cap) opens the gate only.
        val s = Service()
        s.onChoicesClosing(1_000)
        s.attached = false
        s.onChoicesClosed(1_020)
        assertEquals(0, s.rebuilds)
        assertFalse(s.gate.isClosing)
    }
}
