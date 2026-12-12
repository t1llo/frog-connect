package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage

/**
 * r23: [GlideLoneWord], the glided word alone on the strip until [GlideRules.LONE_WORD_MS] after its lift
 * was handled and [GlideRules.LONE_MIN_SHOWN_MS] at the least after the strip's first rebuild that shows
 * it, and every way it ends early, as FrogKeyboardService drives it (a key down, a new glide, a cancel or
 * the field closing call [GlideLoneWord.end]; the strip reads [GlideLoneWord.msLeft]; glideLoneWordEnd
 * runs at [GlideLoneWord.dueAt]).
 */
class GlideLoneWordTest {
    private val en = listOf(SuggestionLanguage.EN)
    private val hello = GlideRules.withKeySpelling("hello", listOf("hello", "help", "hero"), en)
    private val alternatives = listOf("helo", "", "help")

    /** The strip as glideStripSlots builds it for the session's [word] at [now]. */
    private fun strip(lone: GlideLoneWord, word: String, now: Long) =
        GlideRules.afterLiftSlots(word, hello, "🤗", lone.msLeft(word, now))

    @Test fun theAlternativesComeSixtyMsAfterTheHandledLift() {
        assertEquals(60L, GlideRules.LONE_WORD_MS)
        assertEquals(17L, GlideRules.LONE_MIN_SHOWN_MS)
        val lone = GlideLoneWord()
        lone.lifted("hello", handledAt = 1_000L)
        assertTrue(lone.active)
        // LONE_WORD_MS from the lift.
        assertEquals(1_060L, lone.dueAt)
        // The first rebuild, a frame later, shows it alone; the minimum (1 033) is sooner: still 1 060.
        assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", 1_016L))
        assertEquals(1_060L, lone.dueAt)
        for (now in listOf(1_032L, 1_059L)) assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", now))
        // From 1 060 on, even with the timer lost: the time alone ends it.
        assertEquals(alternatives, strip(lone, "hello", 1_060L).words)
        assertFalse(lone.active)
        assertEquals(alternatives, strip(lone, "hello", 1_076L).words)
        // The timer, when it runs then, has nothing to end and asks for no rebuild.
        assertFalse(lone.end())
    }

    /** The timer ends it at its time (before any rebuild reads the time as up): once. */
    @Test fun theTimerEndsItOnce() {
        val lone = GlideLoneWord()
        lone.lifted("hello", handledAt = 1_000L)
        assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", 1_016L))
        assertTrue(lone.end())
        assertFalse(lone.end())
        assertEquals(GlideLoneWord.NO_TIME, lone.dueAt)
        assertEquals(alternatives, strip(lone, "hello", 1_040L).words)
    }

    /**
     * The first frame after the lift comes late (the main thread busy after the lift, or the lift handled
     * just after a vsync): the word still shows alone for a frame from it. A lift handled at 1 000 whose
     * first rebuild runs at 1 070 shows it until 1 087. A new lift starts both clocks again.
     */
    @Test fun aLateFirstFrameStillShowsTheWordAloneForAFrame() {
        val lone = GlideLoneWord()
        lone.lifted("hello", handledAt = 1_000L)
        assertEquals(1_060L, lone.dueAt)
        assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", 1_070L))
        assertEquals(1_087L, lone.dueAt)
        assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", 1_086L))
        assertEquals(alternatives, strip(lone, "hello", 1_087L).words)
        lone.lifted("hello", handledAt = 2_000L)
        assertEquals(2_060L, lone.dueAt)
        assertEquals(60L, lone.msLeft("hello", 2_000L))
        assertEquals(28L, lone.msLeft("hello", 2_032L))
    }

    /** A key down, a new glide, a cancel or the field closing: the alternatives at once. */
    @Test fun anyOfTheEndsShowsTheAlternativesAtOnce() {
        for (shown in listOf(false, true)) {
            val lone = GlideLoneWord()
            lone.lifted("hello", handledAt = 1_000L)
            if (shown) assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", 1_016L))
            assertTrue(lone.end())
            assertFalse(lone.active)
            assertEquals(GlideLoneWord.NO_TIME, lone.dueAt)
            assertEquals(alternatives, strip(lone, "hello", 1_020L).words)
        }
        // Nothing showing alone: nothing to end, no refresh.
        assertFalse(GlideLoneWord().end())
        assertEquals(0L, GlideLoneWord().msLeft("hello", 0L))
    }

    /** The session's word swapped (a strip pick): no lone word, and it stays ended. */
    @Test fun aChangedSessionWordEndsIt() {
        val lone = GlideLoneWord()
        lone.lifted("hello", handledAt = 1_000L)
        assertEquals(0L, lone.msLeft("help", 1_005L))
        assertFalse(lone.active)
        assertEquals(0L, lone.msLeft("hello", 1_010L))
        assertFalse(lone.end())
    }

    /** Never alone for long: at most LONE_WORD_MS after the lift, or a frame after a late first rebuild; a clock from before the lift ends it. */
    @Test fun neverAloneForever() {
        for (first in 1_000L..1_200L step 7) {
            val lone = GlideLoneWord()
            lone.lifted("hello", handledAt = 1_000L)
            val left = lone.msLeft("hello", first)
            assertTrue("first rebuild at $first", left in 1..GlideRules.LONE_WORD_MS)
            assertEquals(maxOf(1_060L, first + 17L), first + left)
            assertEquals(0L, lone.msLeft("hello", maxOf(1_060L, first + 17L)))
        }
        val back = GlideLoneWord()
        back.lifted("hello", handledAt = 1_000L)
        assertEquals(0L, back.msLeft("hello", 990L))
        assertFalse(back.active)
    }

    /**
     * The strip after a lift on the device's frame clock, as FrogKeyboardService runs it: the lift handled
     * at [handledAt] asks for a rebuild in the next frame the main thread runs ([frames]: a busy thread
     * runs fewer), and each rebuild that shows the word alone arms glideLoneWordEnd's timer at
     * [GlideLoneWord.dueAt]; a timer due by a frame runs before it (its message is older than the frame's)
     * and asks for a rebuild in it. Returns the first frame that shows the alternatives, and the frames
     * that showed the word alone.
     */
    private fun replay(handledAt: Long, frames: List<Long>): Pair<Long, List<Long>> {
        val lone = GlideLoneWord()
        lone.lifted("hello", handledAt)
        var rebuild = true
        var timerAt = GlideLoneWord.NO_TIME
        val aloneIn = ArrayList<Long>()
        for (f in frames) {
            if (f < handledAt) continue
            if (timerAt != GlideLoneWord.NO_TIME && timerAt <= f) {
                timerAt = GlideLoneWord.NO_TIME
                if (lone.end()) rebuild = true
            }
            if (!rebuild) continue
            rebuild = false
            val left = lone.msLeft("hello", f)
            if (left <= 0L) return f to aloneIn
            aloneIn.add(f)
            timerAt = lone.dueAt
        }
        fail("no frame with the alternatives in $frames")
        error("unreachable")
    }

    /**
     * r22d Frog dark s1: the trail's last growth (the lift's first frame) at +0, then frames at +60, +72 and
     * +133 only, the main thread busy after the lift; r22d showed the alternatives at +133 (the time alone
     * counted from the first rebuild, 33 ms, then the timer's rebuild a frame later). Now they come in the
     * first frame at or after max(lift + 60, first frame + 17): +60 for a lift handled up to 0 ms before
     * the last growth's frame, and with frames every vsync the first vsync from then.
     */
    @Test fun aBusyMainThreadAfterTheLiftShowsTheAlternativesInTheFirstFrameDue() {
        val last = 2_731L
        val busy = listOf(0L, 60L, 72L, 133L).map { last + it }
        for (handledLag in listOf(0L, 5L, 15L, 30L)) {
            val handledAt = last - handledLag
            val due = maxOf(handledAt + GlideRules.LONE_WORD_MS, last + GlideRules.LONE_MIN_SHOWN_MS)
            val (at, alone) = replay(handledAt, busy)
            assertEquals("lift handled $handledLag ms before the last growth", busy.first { it >= due }, at)
            assertEquals(listOf(last), alone)
            // At 60 Hz with every vsync run.
            val vsyncs = (0 until 12).map { last + Math.round(it * 1000.0 / 60) }
            val (at60, alone60) = replay(handledAt, vsyncs)
            assertEquals(vsyncs.first { it >= due }, at60)
            assertEquals(last, alone60.first())
            println("lift handled ${handledLag} ms before its frame: alternatives +${at - last} ms busy, +${at60 - last} ms at 60 Hz (r22d +133)")
        }
        // The first frame after the lift comes 70 ms after it: alone in it, the alternatives a frame later.
        val late = listOf(1_070L, 1_087L, 1_104L)
        assertEquals(1_087L to listOf(1_070L), replay(1_000L, late))
        // A lost timer: the next rebuild for anything else shows the alternatives once the time is up.
        val lone = GlideLoneWord()
        lone.lifted("hello", 1_000L)
        assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", 1_016L))
        assertEquals(alternatives, strip(lone, "hello", 1_200L).words)
    }
}
