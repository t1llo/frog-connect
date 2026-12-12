package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage

/**
 * r22 review: [GlideLoneWord], the glided word alone on the strip for [GlideRules.LONE_WORD_MS] after
 * its lift, and every way it ends early, as FrogKeyboardService drives it (a key down, a new glide, a
 * cancel or the field closing call [GlideLoneWord.end]; the strip reads [GlideLoneWord.sinceLift]).
 */
class GlideLoneWordTest {
    private val en = listOf(SuggestionLanguage.EN)
    private val hello = GlideRules.withKeySpelling("hello", listOf("hello", "help", "hero"), en)

    /** The strip as glideStripSlots builds it for the session's [word] at [now]. */
    private fun strip(lone: GlideLoneWord, word: String, now: Long) =
        GlideRules.afterLiftSlots(word, hello, "🤗", lone.sinceLift(word, now))

    @Test fun theWordShowsAloneUntilThirtyThreeMsAfterTheLiftThenItsAlternatives() {
        val lone = GlideLoneWord()
        assertEquals(1_033L, lone.lifted("hello", 1_000L))
        assertTrue(lone.active)
        for (now in listOf(1_000L, 1_016L, 1_032L)) assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", now))
        // From 33 ms on, even with the timer lost: the time alone ends it.
        for (now in listOf(1_033L, 1_050L)) assertEquals(listOf("helo", "", "help"), strip(lone, "hello", now).words)
        // The timer then ends it, once.
        assertTrue(lone.end())
        assertFalse(lone.end())
        assertEquals(listOf("helo", "", "help"), strip(lone, "hello", 1_010L).words)
    }

    /**
     * r22 review: the lift handled late, as on the device, where it comes with the stroke's last moves in a
     * burst (r22c light rec_glide: the alternatives 38 ms after the scripted up, in the frame of the
     * trail's last growth, never the word alone). The time alone counts from when the lift was handled:
     * an up at 1000 handled at 1040 shows the word alone until 1073, not until 1033.
     */
    @Test fun aLiftHandledLateStillShowsTheWordAloneForItsTime() {
        val lone = GlideLoneWord()
        assertEquals(1_073L, lone.lifted("hello", 1_000L, handledAt = 1_040L))
        for (now in listOf(1_040L, 1_056L, 1_072L)) assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", now))
        assertEquals(listOf("helo", "", "help"), strip(lone, "hello", 1_073L).words)
        // A handled time before the event's (another clock) changes nothing.
        assertEquals(1_033L, GlideLoneWord().lifted("hello", 1_000L, handledAt = 990L))
    }

    /** A key down, a new glide, a cancel or the field closing: the alternatives at once. */
    @Test fun anyOfTheEndsShowsTheAlternativesAtOnce() {
        val lone = GlideLoneWord()
        lone.lifted("hello", 1_000L)
        assertTrue(lone.end())
        assertFalse(lone.active)
        assertEquals(listOf("helo", "", "help"), strip(lone, "hello", 1_005L).words)
        // Nothing showing alone: nothing to end, no refresh.
        assertFalse(GlideLoneWord().end())
    }

    /** The session's word swapped (a strip pick): no lone word, and it stays ended. */
    @Test fun aChangedSessionWordEndsIt() {
        val lone = GlideLoneWord()
        lone.lifted("hello", 1_000L)
        assertEquals(Long.MAX_VALUE, lone.sinceLift("help", 1_005L))
        assertFalse(lone.active)
        assertEquals(Long.MAX_VALUE, lone.sinceLift("hello", 1_010L))
        assertFalse(lone.end())
    }
}
