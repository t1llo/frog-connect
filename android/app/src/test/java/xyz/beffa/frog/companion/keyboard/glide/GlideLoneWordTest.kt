package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import xyz.beffa.frog.companion.keyboard.TextRules

/**
 * r24: [GlideLoneWord], frame-chained: the glided word alone on the strip in the frame of the strip's first
 * rebuild after the lift, its alternatives in the next frame (or at once when that rebuild comes
 * [GlideRules.LONE_LATE_MS] or more after the handled lift), and every way it ends early, as
 * FrogKeyboardService drives it: the strip's rebuilds ask [GlideLoneWord.showsAlone] (glideStripSlots),
 * its own frame callback, posted at the lift after the strip's frame request, tells it each frame
 * ([GlideLoneWord.frame], glideLoneFrame) and rebuilds the strip at once when it ends; a key down, a new
 * glide, a cancel or the field closing call [GlideLoneWord.end].
 */
class GlideLoneWordTest {
    private val en = listOf(SuggestionLanguage.EN)
    private val hello = GlideRules.withKeySpelling("hello", listOf("hello", "help", "hero"), en)
    private val alternatives = listOf("helo", "", "help")
    private val alone = GlideRules.liveSlots("hello")

    /** The strip as glideStripSlots builds it for the session's [word] at [now]. */
    private fun strip(lone: GlideLoneWord, word: String, now: Long): TextRules.StripSlots =
        GlideRules.afterLiftSlots(word, hello, "🤗", lone.showsAlone(word, now))

    /**
     * FrogKeyboardService after a lift handled at [handledAt], on a frame clock: the lift asks for the
     * strip's frame (refreshStrip) and then posts glideLoneFrame; each frame (Choreographer's callbacks,
     * [frame] at its frame time, in µs) runs the strip's rebuild if asked for, then glideLoneFrame, which
     * rebuilds the strip at once when the word stops showing alone; what the strip holds then is what that
     * frame draws. [rebuild] is a rebuild between frames (an answer, a runNow), drawn in the next frame.
     */
    private inner class Host(private val handledAt: Long) {
        val steps = ArrayList<String>()
        val lone = GlideLoneWord { step, reason -> steps += "${step.trace}:${reason.trace}" }
        private var stripAsked = false
        private var tickPosted = false
        var showing: TextRules.StripSlots? = null
        val drawn = ArrayList<Pair<Long, TextRules.StripSlots?>>()
        val rebuilds = ArrayList<Long>()

        fun lift() {
            lone.lifted("hello", handledAt)
            stripAsked = true
            tickPosted = true
        }

        fun rebuild(nowUs: Long) {
            rebuilds += nowUs
            showing = strip(lone, "hello", nowUs / 1_000L)
        }

        fun frame(us: Long) {
            if (stripAsked) {
                stripAsked = false
                rebuild(us)
            }
            if (tickPosted) {
                tickPosted = false
                when (lone.frame(us, us / 1_000L)) {
                    GlideLoneWord.Tick.AGAIN -> tickPosted = true
                    GlideLoneWord.Tick.ALTERNATIVES -> rebuild(us)
                    GlideLoneWord.Tick.DONE -> Unit
                }
            }
            drawn += us to showing
        }

        /** The frames (µs) that drew the word alone, and the first that drew its alternatives (-1: none). */
        fun aloneFrames(): List<Long> = drawn.filter { it.second == alone }.map { it.first }
        fun alternativesAt(): Long = drawn.firstOrNull { it.second?.words == alternatives }?.first ?: -1L
    }

    /**
     * A lift handled at t whose first rebuild runs at t+8: the word alone in that frame; the next frame
     * (t+24.7) shows the alternatives, its own callback rebuilding the strip before the frame is drawn.
     */
    @Test fun theWordShowsAloneInTheFirstFrameAndItsAlternativesInTheNext() {
        assertEquals(17L, GlideRules.LONE_LATE_MS)
        val host = Host(handledAt = 1_000L)
        host.lift()
        assertTrue(host.lone.active)
        host.frame(1_008_000L)
        assertEquals(alone, host.showing)
        host.frame(1_024_700L)
        assertEquals(alternatives, host.showing?.words)
        assertEquals("🤗", host.showing?.emoji)
        assertFalse(host.lone.active)
        assertEquals(listOf(1_008_000L), host.aloneFrames())
        assertEquals(1_024_700L, host.alternativesAt())
        assertEquals(listOf("lifted:none", "alone:none", "alts:frame"), host.steps)
        // Later frames and rebuilds keep the alternatives; the frame callback has stopped.
        host.frame(1_041_300L)
        host.rebuild(1_050_000L)
        assertEquals(alternatives, host.showing?.words)
        assertEquals(GlideLoneWord.Tick.DONE, host.lone.frame(1_058_000L, 1_058L))
        assertEquals(3, host.steps.size)
    }

    /** The first rebuild at t+40 (a busy main thread): the alternatives at once, the word never drawn alone. */
    @Test fun aLateFirstRebuildShowsTheAlternativesAtOnce() {
        val host = Host(handledAt = 1_000L)
        host.lift()
        host.frame(1_040_000L)
        assertEquals(alternatives, host.showing?.words)
        assertFalse(host.lone.active)
        assertEquals(emptyList<Long>(), host.aloneFrames())
        assertEquals(listOf("lifted:none", "alts:late"), host.steps)
        // At exactly LONE_LATE_MS too; one ms sooner it is still alone.
        for ((first, isAlone) in listOf(1_017L to false, 1_016L to true)) {
            val lone = GlideLoneWord()
            lone.lifted("hello", 1_000L)
            assertEquals("first rebuild at $first", isAlone, lone.showsAlone("hello", first))
        }
    }

    /**
     * Two rebuilds in one frame (an answer arriving, a runNow), and one between frames, do not move it on:
     * only the frame after the one that drew it does.
     */
    @Test fun rebuildsInTheSameFrameDoNotAdvance() {
        val host = Host(handledAt = 1_000L)
        host.lift()
        host.frame(1_008_000L)
        assertEquals(alone, host.showing)
        // Another rebuild in that frame, and two between it and the next.
        host.rebuild(1_009_000L)
        assertEquals(alone, host.showing)
        host.rebuild(1_015_000L)
        host.rebuild(1_020_000L)
        assertEquals(alone, host.showing)
        assertTrue(host.lone.active)
        host.frame(1_024_700L)
        assertEquals(alternatives, host.showing?.words)
        assertEquals(listOf(1_008_000L), host.aloneFrames())
        // The pure state: any number of rebuilds keep it alone until a second frame comes.
        val lone = GlideLoneWord()
        lone.lifted("hello", 1_000L)
        repeat(5) { assertTrue(lone.showsAlone("hello", 1_008L + it)) }
        assertEquals(GlideLoneWord.Tick.AGAIN, lone.frame(1_008_000L, 1_008L))
        // The same frame again changes nothing.
        assertEquals(GlideLoneWord.Tick.AGAIN, lone.frame(1_008_000L, 1_010L))
        assertTrue(lone.showsAlone("hello", 1_012L))
        assertEquals(GlideLoneWord.Tick.ALTERNATIVES, lone.frame(1_024_700L, 1_024L))
        assertFalse(lone.showsAlone("hello", 1_025L))
    }

    /**
     * The first rebuild runs between frames (before the lift's first frame): its word alone is drawn in the
     * next frame, and the alternatives come in the one after, never in the frame that first draws it.
     */
    @Test fun aRebuildBetweenFramesDrawsTheWordAloneInTheNextFrame() {
        val host = Host(handledAt = 1_000L)
        host.lift()
        host.rebuild(1_004_000L)
        assertEquals(alone, host.showing)
        host.frame(1_010_000L)
        assertEquals(alone, host.showing)
        host.frame(1_026_700L)
        assertEquals(alternatives, host.showing?.words)
        assertEquals(listOf(1_010_000L), host.aloneFrames())
    }

    /** No rebuild shows the word (the strip held, frozen or gone): the frame callback gives up at the late time. */
    @Test fun noRebuildByTheLateTimeEndsItAndTheFramesStop() {
        val lone = GlideLoneWord()
        lone.lifted("hello", 1_000L)
        assertEquals(GlideLoneWord.Tick.AGAIN, lone.frame(1_008_000L, 1_008L))
        assertEquals(GlideLoneWord.Tick.ALTERNATIVES, lone.frame(1_024_700L, 1_024L))
        assertFalse(lone.active)
        assertEquals(GlideLoneWord.Tick.DONE, lone.frame(1_041_300L, 1_041L))
        assertEquals(alternatives, strip(lone, "hello", 1_042L).words)
    }

    /** A key down, a new glide, a cancel or the field closing: it ends at once, shown or not, once. */
    @Test fun aKeyANewGlideACancelOrTheFieldClosingEndsIt() {
        val reasons = listOf(GlideLoneWord.Reason.KEY, GlideLoneWord.Reason.GLIDE, GlideLoneWord.Reason.CANCEL, GlideLoneWord.Reason.FIELD)
        for (reason in reasons) for (shown in listOf(false, true)) {
            val steps = ArrayList<String>()
            val lone = GlideLoneWord { step, why -> steps += "${step.trace}:${why.trace}" }
            lone.lifted("hello", handledAt = 1_000L)
            if (shown) {
                assertEquals(alone, strip(lone, "hello", 1_008L))
                assertEquals(GlideLoneWord.Tick.AGAIN, lone.frame(1_008_000L, 1_008L))
            }
            assertTrue(lone.end(reason))
            assertFalse(lone.active)
            assertFalse(lone.end(reason))
            assertEquals(alternatives, strip(lone, "hello", 1_010L).words)
            assertEquals(GlideLoneWord.Tick.DONE, lone.frame(1_024_700L, 1_024L))
            val expected = listOf("lifted:none") + (if (shown) listOf("alone:none") else emptyList()) + "end:${reason.trace}"
            assertEquals("$reason shown $shown", expected, steps)
        }
        // Nothing showing alone: nothing to end, no refresh.
        assertFalse(GlideLoneWord().end(GlideLoneWord.Reason.KEY))
        assertFalse(GlideLoneWord().showsAlone("hello", 0L))
        assertEquals(GlideLoneWord.Tick.DONE, GlideLoneWord().frame(0L, 0L))
    }

    /** The session's word swapped (a strip pick), before or after it showed: no lone word, and it stays ended. */
    @Test fun aPickSwapOrAnotherSessionWordEndsIt() {
        for (shown in listOf(false, true)) {
            val steps = ArrayList<String>()
            val lone = GlideLoneWord { step, why -> steps += "${step.trace}:${why.trace}" }
            lone.lifted("hello", handledAt = 1_000L)
            if (shown) assertTrue(lone.showsAlone("hello", 1_005L))
            assertFalse(lone.showsAlone("help", 1_009L))
            assertFalse(lone.active)
            assertFalse(lone.showsAlone("hello", 1_010L))
            assertFalse(lone.end(GlideLoneWord.Reason.KEY))
            assertEquals("end:swap", steps.last())
            // The strip after a pick is the new session word's alternatives, never the old word alone.
            val strip = GlideRules.afterLiftSlots("help", hello, "🤗", lone.showsAlone("help", 1_011L))
            assertEquals(GlideRules.afterGlideSlots("help", hello, "🤗"), strip)
            assertNotEquals(alone, strip)
        }
    }

    /** A clock from before the lift (another clock) ends it; a new lift starts again from its own. */
    @Test fun aClockBeforeTheLiftEndsItAndANewLiftStartsAgain() {
        val lone = GlideLoneWord()
        lone.lifted("hello", handledAt = 1_000L)
        assertFalse(lone.showsAlone("hello", 990L))
        assertFalse(lone.active)
        lone.lifted("hello", handledAt = 2_000L)
        assertTrue(lone.showsAlone("hello", 2_010L))
        assertEquals(10L, lone.msSinceLift(2_010L))
        assertEquals(Long.MAX_VALUE, GlideLoneWord().msSinceLift(2_010L))
    }

    /**
     * At 60 Hz with every vsync run, the lift handled at every phase (0 to 16 ms before the next vsync) and
     * the frame's callbacks 0 to 3 ms after its vsync: the word alone in exactly one frame and the three
     * slots in the next whenever the first rebuild comes within LONE_LATE_MS of the lift, at once otherwise;
     * the three slots at most two vsyncs after the handled lift.
     */
    @Test fun atSixtyHzTheThreeSlotsComeWithinTwoVsyncsOfTheLift() {
        val periodUs = 16_667L
        var alones = 0
        var lates = 0
        for (gapMs in 0L..16L) for (callbackMs in 0L..3L) {
            val vsync0 = 2_000_000L
            val handledAt = (vsync0 - gapMs * 1_000L) / 1_000L
            val host = Host(handledAt)
            host.lift()
            for (k in 0 until 6) host.frame(vsync0 + k * periodUs + callbackMs * 1_000L)
            val at = host.alternativesAt()
            val label = "lift ${gapMs} ms before the vsync, callbacks +$callbackMs ms"
            assertTrue(label, at > 0L)
            assertTrue(label, at - handledAt * 1_000L <= 2 * periodUs + callbackMs * 1_000L + gapMs * 1_000L)
            val first = vsync0 + callbackMs * 1_000L
            if (gapMs + callbackMs < GlideRules.LONE_LATE_MS) {
                assertEquals(label, listOf(first), host.aloneFrames())
                assertEquals(label, first + periodUs, at)
                alones++
            } else {
                assertEquals(label, emptyList<Long>(), host.aloneFrames())
                assertEquals(label, first, at)
                lates++
            }
        }
        println("60 Hz, every lift phase and callback lag: word alone one frame then three slots in $alones cases, three slots at once in $lates")
    }

    /**
     * r23c rec_glide light stroke 1: the glided word's text appears at 2.671 s and the frames run 2.671,
     * 2.724, 2.741, 2.802, 2.818 (the main thread's frames 16 and 53-61 ms apart); r23c's clocks showed the
     * word alone at 2.724 and the three slots at 2.818 (147 ms after the text; Gboard: the same frame). The
     * lift was handled about 2.650.
     */
    @Test fun replayOfR23cLightStrokeOne() {
        val frames = listOf(2_671L, 2_724L, 2_741L, 2_802L, 2_818L).map { it * 1_000L }
        fun replay(handledAt: Long, from: Int): Host = Host(handledAt).also { h ->
            h.lift()
            for (f in frames.drop(from)) h.frame(f)
        }
        // Handled at 2.650, 21 ms before the first frame: a vsync went by, the three slots at once, with the text.
        val at2650 = replay(2_650L, 0)
        assertEquals(2_671_000L, at2650.alternativesAt())
        assertEquals(emptyList<Long>(), at2650.aloneFrames())
        // Handled within LONE_LATE_MS of the first frame: the word alone there, the three slots in the frame
        // after the first frame that showed it alone, 2.724 (r23c 2.818).
        for (handledAt in 2_655L..2_670L) {
            val h = replay(handledAt, 0)
            assertEquals("handled $handledAt", listOf(2_671_000L), h.aloneFrames())
            assertEquals("handled $handledAt", 2_724_000L, h.alternativesAt())
        }
        // As r23c recorded it, the strip's first rebuild only in the 2.724 frame: late, the three slots there.
        val missed = replay(2_650L, 1)
        assertEquals(2_724_000L, missed.alternativesAt())
        println(
            "r23c light s1 replay: three slots at ${at2650.alternativesAt() / 1e6} s (lift at 2.650), " +
                "${replay(2_660L, 0).alternativesAt() / 1e6} s (lift at 2.660), ${missed.alternativesAt() / 1e6} s " +
                "(first rebuild at 2.724); r23c's clocks 2.818",
        )
    }

    /**
     * r22d Frog dark s1's busy frames after the lift (+0, +60, +72, +133 from the trail's last growth): with
     * the lift handled within LONE_LATE_MS of the first, the word alone there and the three slots at +60
     * (r22d +133, r23's clocks +60 or +72); handled earlier, at +0.
     */
    @Test fun aBusyMainThreadAfterTheLiftShowsTheThreeSlotsInTheNextFrameItRuns() {
        val last = 2_731L
        val busy = listOf(0L, 60L, 72L, 133L).map { (last + it) * 1_000L }
        for (handledLag in listOf(0L, 5L, 15L, 30L)) {
            val host = Host(last - handledLag)
            host.lift()
            for (f in busy) host.frame(f)
            val expected = if (handledLag < GlideRules.LONE_LATE_MS) busy[1] else busy[0]
            assertEquals("lift handled $handledLag ms before the last growth", expected, host.alternativesAt())
            println("lift handled $handledLag ms before its frame: three slots +${(host.alternativesAt() / 1_000L) - last} ms (r22d +133)")
        }
    }
}
