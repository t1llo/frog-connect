package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.AutofillCarry.Carry
import xyz.beffa.frog.companion.keyboard.AutofillReveal.Step

/**
 * A rebuilt input view keeps a password manager's logins (R24-06): replays of the service's autofill
 * events (FrogKeyboardService's onInlineSuggestionsResponse, showAutofill, stepAutofill,
 * takeAutofillForRebuild, restageAutofill and onFinishInputView, mirrored by [Service] below) against
 * [AutofillReveal] and [AutofillCarry], with rows that hold login names instead of views.
 */
class AutofillCarryTest {
    /** An AutofillRow: its staged (back) and shown (front) logins, and whether the strip shows them. */
    private class Row(val id: Int) {
        var staged: List<String> = emptyList()
        var front: List<String> = emptyList()

        /** The frame that put the front logins on, the lead chip and the AUTOFILL mode with them; -1 before. */
        var revealedAtFrame = -1
        var leadAtFrame = -1
        var modeAtFrame = -1

        fun stage(views: List<String>) {
            staged = views
        }

        fun reveal(): Int {
            front = staged
            staged = emptyList()
            return front.size
        }

        fun clear() {
            staged = emptyList()
            front = emptyList()
        }

        fun takeLogins(stagedPage: Boolean): List<String> {
            val taken = if (stagedPage) staged else front
            if (stagedPage) staged = emptyList() else front = emptyList()
            return taken
        }
    }

    /** The service's autofill glue, event for event; time in ms, frames counted. */
    private class Service {
        val reveal = AutofillReveal()
        val carry = AutofillCarry()
        var generation = 0
        var rows = 0
        var row = Row(rows++)
        var count = 0
        var now = 0L
        var frame = 0
        var field: AutofillCarry.Field? = AutofillCarry.Field("playground", 16908291, 0x81)

        /** Inflates still on their way: their generation and views. */
        val inflating = ArrayList<Pair<Int, List<String>>>()

        /** Posted to the main thread (restageAutofill). */
        val posted = ArrayList<() -> Unit>()

        /** Timeouts asked for: (generation, due). */
        val timeouts = ArrayList<Pair<Int, Long>>()

        /** Generations waiting for their AWAIT_FRAME frame. */
        val frameAsked = ArrayList<Int>()

        fun response(vararg logins: String) {
            val g = ++generation
            carry.onResponse(field)
            inflating += g to logins.toList()
        }

        /** The oldest inflate lands (AutofillRow.inflate's callback). */
        fun inflated() {
            val (g, views) = inflating.removeAt(0)
            if (g == generation) showAutofill(views, g)
        }

        fun showAutofill(views: List<String>, g: Int) {
            val step = reveal.onLogins(g, views.size, now)
            if (step != Step.HOLD) {
                reveal.cancel()
                carry.onCleared()
                row.clear()
                count = 0
                return
            }
            row.stage(views)
            timeouts += g to now + AutofillReveal.TIMEOUT_MS
        }

        /** The current row's staged login [i] got its surface. */
        fun surface(i: Int) = step(reveal.onSurfaceCreated(generation, i), generation)

        /** A frame goes by: the AWAIT_FRAME callbacks run (and SYNC answers at once, as before Android 16). */
        fun nextFrame() {
            frame++
            val asked = ArrayList(frameAsked)
            frameAsked.clear()
            for (g in asked) step(reveal.onFrame(g), g)
        }

        fun advance(ms: Long) {
            now += ms
            val due = timeouts.filter { it.second <= now }
            timeouts.removeAll(due.toSet())
            for ((g, _) in due) step(reveal.onTimeout(g, now, shown = true), g)
        }

        fun step(step: Step, g: Int) {
            when (step) {
                Step.HOLD -> timeouts += g to now + AutofillReveal.TIMEOUT_MS
                Step.AWAIT_FRAME -> frameAsked += g
                Step.SYNC -> step(reveal.onSynced(g), g)
                Step.REVEAL -> {
                    count = row.reveal()
                    carry.onRevealed(g, count)
                    // syncAutofillVisibility: the lead chip and the strip's mode, in the same frame.
                    row.revealedAtFrame = frame
                    if (count > 0) {
                        row.leadAtFrame = frame
                        row.modeAtFrame = frame
                    }
                }
                Step.NONE, Step.HIDE -> Unit
            }
        }

        /** onCreateInputView: a new row, the old one's logins carried over when [AutofillCarry] says so. */
        fun rebuild(): Carry {
            val old = row
            val held = reveal.heldGeneration
            val staged = if (held != null) old.staged.size else 0
            val c = carry.onRebuild(generation, held, staged, old.front.size, carry.fieldUnchanged(field))
            reveal.cancel()
            val taken = if (c.carries) old.takeLogins(stagedPage = c == Carry.STAGED).takeIf { it.isNotEmpty() } else null
            row = Row(rows++)
            count = 0
            if (taken != null) {
                val g = ++generation
                posted += { if (g == generation) showAutofill(taken, g) }
            }
            return c
        }

        fun runPosted() {
            val tasks = ArrayList(posted)
            posted.clear()
            tasks.forEach { it() }
        }

        /** onFinishInputView. */
        fun finish() {
            generation++
            showAutofill(emptyList(), generation)
        }

        /** Every staged surface of the current row is made, then the frame after. */
        fun surfacesThenFrame() {
            for (i in row.staged.indices) surface(i)
            nextFrame()
        }
    }

    @Test fun aRebuildMidHoldRevealsTheLoginsOnTheNewRowInOneFrame() {
        // (1) response -> stage -> rebuild while held -> the logins come on the new row, with the lead chip and
        // the AUTOFILL mode in one frame.
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        assertEquals(listOf("demo@frog.example"), s.row.staged)
        assertTrue(s.reveal.holds(s.generation))
        s.surface(0) // one surface made, the frame not yet gone by
        val oldRow = s.row
        assertEquals(Carry.STAGED, s.rebuild())
        assertTrue(oldRow.staged.isEmpty())
        // The old row's late events change nothing.
        s.nextFrame()
        assertEquals(0, s.count)
        assertTrue(s.row.staged.isEmpty())
        // The new view is in the window: the logins are staged there, under a new generation.
        s.runPosted()
        assertEquals(listOf("demo@frog.example"), s.row.staged)
        assertTrue(s.reveal.holds(s.generation))
        s.advance(50)
        s.surfacesThenFrame()
        assertEquals(1, s.count)
        assertEquals(listOf("demo@frog.example"), s.row.front)
        assertEquals(s.frame, s.row.revealedAtFrame)
        assertEquals(s.row.revealedAtFrame, s.row.leadAtFrame)
        assertEquals(s.row.revealedAtFrame, s.row.modeAtFrame)
        assertEquals(1, s.row.id)
    }

    @Test fun aRebuildAfterTheRevealBringsTheLoginsBackBeforeTheTimeout() {
        // (2) response -> reveal -> rebuild (dark mode switched with the field focused) -> back on the new row
        // before TIMEOUT_MS.
        val s = Service()
        s.response("demo@frog.example", "second@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        assertEquals(2, s.count)
        s.advance(2_000)
        assertEquals(Carry.SHOWN, s.rebuild())
        assertEquals(0, s.count)
        s.runPosted()
        val staged = s.now
        assertEquals(listOf("demo@frog.example", "second@frog.example"), s.row.staged)
        s.advance(40)
        s.surfacesThenFrame()
        assertEquals(2, s.count)
        assertEquals(listOf("demo@frog.example", "second@frog.example"), s.row.front)
        assertTrue(s.now - staged < AutofillReveal.TIMEOUT_MS)
        assertEquals(s.row.revealedAtFrame, s.row.leadAtFrame)
        // Without its surfaces it still shows at the timeout, on the new row.
        s.advance(1_000)
        s.rebuild()
        s.runPosted()
        s.advance(AutofillReveal.TIMEOUT_MS)
        assertEquals(2, s.count)
        assertEquals(2, s.row.id)
    }

    @Test fun aSecondRebuildCarriesTheLoginsAgain() {
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        s.rebuild()
        s.runPosted()
        // Rebuilt again while the carried logins are still being revealed: they move on again.
        assertEquals(Carry.STAGED, s.rebuild())
        s.runPosted()
        s.surfacesThenFrame()
        assertEquals(1, s.count)
        assertEquals(2, s.row.id)
    }

    @Test fun twoRebuildsBeforeTheCarriedLoginsAreStagedLandThemOnTheLastRow() {
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        assertEquals(Carry.SHOWN, s.rebuild())
        // The second view is built before the first one's post ran: nothing is on the first's row yet, and
        // the post lands the logins on the row of the moment.
        assertEquals(Carry.EMPTY, s.rebuild())
        s.runPosted()
        assertEquals(listOf("demo@frog.example"), s.row.staged)
        s.surfacesThenFrame()
        assertEquals(1, s.count)
        assertEquals(2, s.row.id)
    }

    @Test fun theFieldsEndBeforeTheRebuildCarriesNothing() {
        // (3) response -> onFinishInputView -> rebuild: the logins went with the field.
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        s.finish()
        assertEquals(0, s.count)
        assertEquals(Carry.EMPTY, s.rebuild())
        s.runPosted()
        assertTrue(s.row.staged.isEmpty())
        assertFalse(s.reveal.holding)
    }

    @Test fun theFieldsEndWhileStillInflatingCarriesNothing() {
        val s = Service()
        s.response("demo@frog.example")
        s.finish()
        assertEquals(Carry.EMPTY, s.rebuild())
        s.inflated() // the late inflate: dropped by generation
        s.runPosted()
        assertTrue(s.row.staged.isEmpty())
        assertEquals(0, s.count)
    }

    @Test fun theFieldsEndBeforeACarriedPostRunsDropsIt() {
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        assertEquals(Carry.SHOWN, s.rebuild())
        s.finish()
        s.runPosted()
        assertTrue(s.row.staged.isEmpty())
        assertEquals(0, s.count)
    }

    @Test fun anEmptyResponseAfterAFullOneClearsTheRow() {
        // (4) as before the carry.
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        assertEquals(1, s.count)
        s.response()
        s.inflated()
        assertEquals(0, s.count)
        assertTrue(s.row.front.isEmpty())
        assertEquals(Carry.EMPTY, s.rebuild())
    }

    @Test fun aLateInflateOfAnOlderGenerationIsDropped() {
        // (5) as before: two responses, the first one's inflate lands after the second's response.
        val s = Service()
        s.response("old@frog.example")
        s.response("new@frog.example")
        s.inflated()
        assertTrue(s.row.staged.isEmpty())
        s.inflated()
        assertEquals(listOf("new@frog.example"), s.row.staged)
        // A rebuild drops the carried generation's late inflate too.
        val c = s.rebuild()
        assertEquals(Carry.STAGED, c)
        s.response("newest@frog.example")
        s.runPosted() // the carry's post is older than the newest response: dropped
        assertTrue(s.row.staged.isEmpty())
        s.inflated()
        assertEquals(listOf("newest@frog.example"), s.row.staged)
    }

    @Test fun aRebuildWhileANewerResponseInflatesLeavesItToThatInflate() {
        val s = Service()
        s.response("old@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        s.response("new@frog.example")
        assertEquals(Carry.STALE, s.rebuild())
        s.runPosted()
        s.inflated()
        assertEquals(listOf("new@frog.example"), s.row.staged)
        s.surfacesThenFrame()
        assertEquals(listOf("new@frog.example"), s.row.front)
    }

    @Test fun anotherFieldsStartKeepsTheOldFieldsLogins() {
        // A WebView's next field restarted input without the input view ending: its logins are not this field's.
        val s = Service()
        s.response("demo@frog.example")
        s.inflated()
        s.surfacesThenFrame()
        s.field = AutofillCarry.Field("browser", 4242, 0x21)
        assertEquals(Carry.OTHER_FIELD, s.rebuild())
        s.runPosted()
        assertTrue(s.row.staged.isEmpty())
    }

    @Test fun decideFromTheGenerationsAndCounts() {
        val none = Int.MIN_VALUE
        assertEquals(Carry.SAME_ROW, AutofillCarry.decide(3, 3, 1, none, 0, fieldUnchanged = true, rowReplaced = false))
        assertEquals(Carry.EMPTY, AutofillCarry.decide(3, null, 0, none, 0, fieldUnchanged = true))
        // A held generation with nothing staged (its views not laid out) is nothing to carry.
        assertEquals(Carry.EMPTY, AutofillCarry.decide(3, 3, 0, none, 0, fieldUnchanged = true))
        assertEquals(Carry.STAGED, AutofillCarry.decide(3, 3, 2, none, 0, fieldUnchanged = true))
        // Staged wins over shown: it is the newer response's.
        assertEquals(Carry.STAGED, AutofillCarry.decide(3, 3, 2, 2, 1, fieldUnchanged = true))
        assertEquals(Carry.STALE, AutofillCarry.decide(4, 3, 2, 2, 1, fieldUnchanged = true))
        assertEquals(Carry.SHOWN, AutofillCarry.decide(2, null, 0, 2, 1, fieldUnchanged = true))
        assertEquals(Carry.STALE, AutofillCarry.decide(3, null, 0, 2, 1, fieldUnchanged = true))
        assertEquals(Carry.OTHER_FIELD, AutofillCarry.decide(2, null, 0, 2, 1, fieldUnchanged = false))
        assertTrue(Carry.STAGED.carries && Carry.SHOWN.carries)
        assertFalse(Carry.EMPTY.carries || Carry.STALE.carries || Carry.OTHER_FIELD.carries || Carry.SAME_ROW.carries)
        assertEquals("reparent", Carry.SHOWN.what)
        assertEquals("none", Carry.STALE.what)
    }

    @Test fun theFieldIsTheOneTheResponseCameFor() {
        val carry = AutofillCarry()
        val password = AutofillCarry.Field("playground", 16908291, 0x81)
        assertFalse(carry.fieldUnchanged(password))
        carry.onResponse(password)
        assertTrue(carry.fieldUnchanged(AutofillCarry.Field("playground", 16908291, 0x81)))
        assertFalse(carry.fieldUnchanged(AutofillCarry.Field("playground", 16908291, 0x1)))
        assertFalse(carry.fieldUnchanged(null))
        carry.onResponse(null)
        assertFalse(carry.fieldUnchanged(null))
    }
}
