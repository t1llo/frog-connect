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

    /**
     * The gate with the first letter's hold ([FirstLetterHold]), run as the service runs them for "é"
     * chosen from the "e" panel over a clip chip (rec_accent_cursor): onChoicesClosing, the choice's
     * commit (noteFirstLetter, then a refresh on the next frame), the panel drawn for two linger frames,
     * onChoicesClosed's rebuild. Each frame records what is on screen: P for the panel, then C for the
     * chip or W for words.
     */
    private class AccentRig(private val passClosing: Boolean = true) {
        val gate = ChoiceCloseGate()
        val hold = FirstLetterHold<String>()
        var showing = StripMode.CHIP
        var typed = ""
        var panelUp = false
        /** The typed text's words, once its answer is in (asked for at the commit). */
        var words: String? = null
        private var switchAt = -1L
        val frames = ArrayList<String>()

        fun choice(now: Long, c: Char) {
            gate.closing(now)
            panelUp = true
            key(now, c)
        }

        fun key(now: Long, c: Char) {
            typed += c
            val replaces = StripModeRules.waitsForWords(typed = true, showing = showing)
            hold.noteLetter(now, typed.length, replaces, choiceClosing = passClosing && gate.isClosing)
        }

        fun rebuild(now: Long) {
            if (gate.holds(now)) return
            // Not in yet: the strip's hold for words keeps the chip until they come.
            val answer = words ?: return
            if (hold.active && StripModeRules.waitsForWords(typed = true, showing = showing)) {
                // The words answer the text as typed now.
                when (val step = hold.offer(now, answer, typed, true, typed, showing)) {
                    is FirstLetterHold.Step.Show -> show()
                    is FirstLetterHold.Step.Wait -> switchAt = step.untilMs
                    FirstLetterHold.Step.Pass -> Unit
                }
            } else {
                show()
            }
        }

        private fun show() {
            showing = StripMode.SUGGESTIONS
            hold.end()
        }

        /** The panel's close, in the frame callback that removes it ([ChoiceCloseGate.release]). */
        fun panelGone(now: Long) {
            panelUp = false
            if (gate.release()) rebuild(now)
        }

        /** A frame at [now]: the switch posted for the floor runs first, then the screen is recorded. */
        fun frame(now: Long) {
            if (switchAt in 0..now) {
                switchAt = -1L
                rebuild(now)
            }
            frames += (if (panelUp) "P" else "") + (if (showing == StripMode.CHIP) "C" else "W")
        }
    }

    /**
     * "é" released at 1 000 ms (closing, then its commit), its words in at [wordsAt], the commit's refresh
     * and the panel's two linger frames at 1 005 and 1 021, the panel gone at 1 038 (about 33 ms on, as
     * r12 measured it), one more frame at 1 054.
     */
    private fun AccentRig.releaseOnAccent(wordsAt: Long = 1_003): AccentRig {
        choice(1_000, 'é')
        if (wordsAt <= 1_005) words = "é | everything | even"
        rebuild(1_005)
        frame(1_005)
        frame(1_021)
        panelGone(1_038)
        frame(1_038)
        if (wordsAt > 1_005) {
            words = "é | everything | even"
            rebuild(wordsAt)
        }
        frame(1_054)
        return this
    }

    @Test fun aPanelChoiceGoesFromThePanelStraightToWords() {
        // Gboard r09-r12, eight runs: never the chip alone after the panel; Frog r10 and r11 the same.
        assertEquals(listOf("PC", "PC", "W", "W"), AccentRig().releaseOnAccent().frames)
    }

    @Test fun aFirstLetterClockFromThePanelsCommitShowedTheChipAlone() {
        // r12's sequence (2.230 PC, 2.254 PC, 2.279 C, 2.299 W): the commit's 45 ms floor outlived the
        // two linger frames, so the panel's close found the words waiting for it.
        assertEquals(listOf("PC", "PC", "C", "W"), AccentRig(passClosing = false).releaseOnAccent().frames)
    }

    @Test fun wordsLateForThePanelsCloseShowAsTheyCome() {
        // Not in when the panel goes: the strip's hold for words keeps the chip, then shows them as they
        // come, with no first letter's floor on top (1 042 is before that floor's 1 045).
        val rig = AccentRig().releaseOnAccent(wordsAt = 1_042)
        assertEquals(listOf("PC", "PC", "C", "W"), rig.frames)
        assertEquals(StripMode.SUGGESTIONS, rig.showing)
        assertFalse(rig.hold.active)
    }

    @Test fun aTypedFirstLetterOverTheChipStillWaitsItsFloor() {
        // No panel: "h" typed at 1 000 ms with its words in at 1 003 keeps the chip until 1 045.
        val rig = AccentRig()
        rig.key(1_000, 'h')
        rig.words = "how | hey | hi"
        rig.rebuild(1_005)
        for (t in longArrayOf(1_005, 1_021, 1_038, 1_054)) rig.frame(t)
        assertEquals(listOf("C", "C", "C", "W"), rig.frames)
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
