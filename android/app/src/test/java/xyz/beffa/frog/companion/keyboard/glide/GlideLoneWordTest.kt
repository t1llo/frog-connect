package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage

/**
 * r22 review: [GlideLoneWord], the glided word alone on the strip for [GlideRules.LONE_WORD_MS] from the
 * strip's first rebuild after its lift, and every way it ends early, as FrogKeyboardService drives it (a
 * key down, a new glide, a cancel or the field closing call [GlideLoneWord.end]; the strip reads
 * [GlideLoneWord.sinceShown]).
 */
class GlideLoneWordTest {
    private val en = listOf(SuggestionLanguage.EN)
    private val hello = GlideRules.withKeySpelling("hello", listOf("hello", "help", "hero"), en)

    /** The strip as glideStripSlots builds it for the session's [word] at [now]. */
    private fun strip(lone: GlideLoneWord, word: String, now: Long) =
        GlideRules.afterLiftSlots(word, hello, "🤗", lone.sinceShown(word, now))

    @Test fun theWordShowsAloneForThirtyThreeMsFromItsFirstFrameThenItsAlternatives() {
        val lone = GlideLoneWord()
        lone.lifted("hello")
        assertTrue(lone.active)
        assertEquals(0L, lone.sinceShown("hello", 1_000L))
        for (now in listOf(1_000L, 1_016L, 1_032L)) assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", now))
        // From 33 ms on, even with the timer lost: the time alone ends it.
        for (now in listOf(1_033L, 1_050L)) assertEquals(listOf("helo", "", "help"), strip(lone, "hello", now).words)
        // The timer then ends it, once.
        assertTrue(lone.end())
        assertFalse(lone.end())
        assertEquals(listOf("helo", "", "help"), strip(lone, "hello", 1_010L).words)
    }

    /**
     * r22 review: the first frame after the lift comes late, as on the device, where the lift came with the
     * stroke's last moves in a burst (r22c light rec_glide: the alternatives in the frame of the trail's
     * last growth, 38 ms after the scripted up, never the word alone). However late that frame, the word
     * shows alone for its time from it: a lift handled at 1000 whose first rebuild runs at 1060 shows it
     * until 1093. A new lift starts the time again.
     */
    @Test fun aLateFirstFrameStillShowsTheWordAloneForItsTime() {
        val lone = GlideLoneWord()
        lone.lifted("hello")
        for (now in listOf(1_060L, 1_076L, 1_092L)) assertEquals(GlideRules.liveSlots("hello"), strip(lone, "hello", now))
        assertEquals(listOf("helo", "", "help"), strip(lone, "hello", 1_093L).words)
        lone.lifted("hello")
        assertEquals(0L, lone.sinceShown("hello", 2_000L))
        assertEquals(32L, lone.sinceShown("hello", 2_032L))
    }

    /** A key down, a new glide, a cancel or the field closing: the alternatives at once. */
    @Test fun anyOfTheEndsShowsTheAlternativesAtOnce() {
        val lone = GlideLoneWord()
        lone.lifted("hello")
        assertTrue(lone.end())
        assertFalse(lone.active)
        assertEquals(listOf("helo", "", "help"), strip(lone, "hello", 1_005L).words)
        // Nothing showing alone: nothing to end, no refresh.
        assertFalse(GlideLoneWord().end())
    }

    /** The session's word swapped (a strip pick): no lone word, and it stays ended. */
    @Test fun aChangedSessionWordEndsIt() {
        val lone = GlideLoneWord()
        lone.lifted("hello")
        assertEquals(Long.MAX_VALUE, lone.sinceShown("help", 1_005L))
        assertFalse(lone.active)
        assertEquals(Long.MAX_VALUE, lone.sinceShown("hello", 1_010L))
        assertFalse(lone.end())
    }
}
