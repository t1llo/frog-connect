package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchRulesTest {
    private val cfg = TouchConfig(density = 1f)

    @Test fun wordSpansIncludeTheSpacesAfterEachWord() {
        assertEquals(0, TouchRules.spanForWordsFromEnd("hello world", 0))
        assertEquals("world".length, TouchRules.spanForWordsFromEnd("hello world", 1))
        assertEquals("world ".length, TouchRules.spanForWordsFromEnd("hello world ", 1))
        assertEquals("hello world".length, TouchRules.spanForWordsFromEnd("hello world", 2))
        // Asking for more words than exist selects everything.
        assertEquals("  hi there".length, TouchRules.spanForWordsFromEnd("  hi there", 5))
        assertEquals(0, TouchRules.spanForWordsFromEnd("", 3))
    }

    /** Gboard's phone: 3 px per dp, as the lead's swipe lengths are measured. */
    private val phone = TouchConfig(density = 3f)

    @Test fun swipeWordsStepWithHysteresis() {
        // Rising from nothing, each word exactly at its threshold: 165, 270, 375, 480, 585 px.
        val rising = listOf(164 to 0, 165 to 1, 269 to 1, 270 to 2, 374 to 2, 375 to 3, 479 to 3, 480 to 4, 584 to 4, 585 to 5)
        for ((dx, words) in rising) assertEquals("$dx px from 0", words, TouchRules.swipeWords(dx.toFloat(), 0, phone))
        // The same rising one word at a time, as a swipe moves.
        var current = 0
        for ((dx, words) in rising) {
            current = TouchRules.swipeWords(dx.toFloat(), current, phone)
            assertEquals("$dx px rising", words, current)
        }
        // Moving back, a word goes only 4 dp (12 px) short of its threshold.
        assertEquals(2, TouchRules.swipeWords(259f, 2, phone))
        assertEquals(1, TouchRules.swipeWords(257f, 2, phone))
        assertEquals(1, TouchRules.swipeWords(153f, 1, phone))
        assertEquals(0, TouchRules.swipeWords(152f, 1, phone))
        // Back from three words in one move: straight to what the hysteresis leaves.
        assertEquals(1, TouchRules.swipeWords(200f, 3, phone))
        assertEquals(0, TouchRules.swipeWords(10f, 3, phone))
    }

    @Test fun swipeWordsFollowGboardsMeasuredSwipes() {
        // The lead's 500 ms swipes from Delete over 'hello how are you ' (Gboard 15.1): words deleted per length.
        val gboard = listOf(120 to 0, 170 to 1, 230 to 1, 300 to 2, 380 to 3, 460 to 3, 560 to 4, 680 to 5)
        for ((px, words) in gboard) {
            var current = 0
            // Rising in 8 px steps as the finger moves, as a swipe does, then the end.
            var dx = 0
            while (dx < px) {
                current = TouchRules.swipeWords(dx.toFloat(), current, phone)
                dx += 8
            }
            current = TouchRules.swipeWords(px.toFloat(), current, phone)
            assertEquals("$px px", words, current)
        }
        // Word-based, not character-based: 'internationalization is hard ' and one-letter words alike.
        val long = "internationalization is hard "
        assertEquals("hard ".length, TouchRules.spanForWordsFromEnd(long, TouchRules.swipeWords(220f, 0, phone)))
        assertEquals(long.length, TouchRules.spanForWordsFromEnd(long, TouchRules.swipeWords(420f, 0, phone)))
        assertEquals("j k ".length, TouchRules.spanForWordsFromEnd("a b c d e f g h i j k ", TouchRules.swipeWords(300f, 0, phone)))
        assertEquals("g h i j k ".length, TouchRules.spanForWordsFromEnd("a b c d e f g h i j k ", TouchRules.swipeWords(600f, 0, phone)))
    }

    @Test fun aHeldDeleteNeverSpeedsUpToWords() {
        // Gboard (rec_delete_hold): one character every 50 ms for over 4 s of holding, never a word.
        for (repeat in 0..200) assertFalse(TouchRules.deletesWord(repeat))
    }

    @Test fun onlyAPresssFirstDeleteUndoesAnAutocorrection() {
        // A tap's delete (0) or a hold's first repeat (1); later repeats are plain deletes.
        assertTrue(TouchRules.isFirstOfPress(0))
        assertTrue(TouchRules.isFirstOfPress(1))
        assertFalse(TouchRules.isFirstOfPress(2))
        assertFalse(TouchRules.isFirstOfPress(40))
    }

    @Test fun doubleSpaceWindowIsGboards() {
        // Gboard 15.1 (Hex): a 0.87 s gap gave a period, a 1.07 s gap did not.
        assertEquals(1_000L, TouchConfig.DOUBLE_SPACE_MS)
        assertTrue(TouchRules.isDoubleSpace(now = 10_000L + 870L, lastSpaceAt = 10_000L))
        assertTrue(TouchRules.isDoubleSpace(now = 10_000L + 999L, lastSpaceAt = 10_000L))
        assertFalse(TouchRules.isDoubleSpace(now = 10_000L + 1_000L, lastSpaceAt = 10_000L))
        assertFalse(TouchRules.isDoubleSpace(now = 10_000L + 1_070L, lastSpaceAt = 10_000L))
        assertFalse(TouchRules.isDoubleSpace(now = 500L, lastSpaceAt = 0L))
        assertEquals("  ", TouchRules.DOUBLE_SPACE_REVERT)
    }

    @Test fun longPressTimingsAreGboards() {
        assertEquals(300L, cfg.longPressMs)
        // Space opens the language card only with 2+ languages (the service turns it on), after 500 ms.
        assertFalse(cfg.spaceLongPressEnabled)
        assertEquals(500L, cfg.spaceLongPressMs)
        // A drag starts before the trackpad does: slop 8 dp, trackpad 17 dp.
        val dense = TouchConfig(density = 3f)
        assertEquals(24f, dense.touchSlop, 0.001f)
        assertEquals(51f, dense.trackpadStart, 0.001f)
        assertTrue(dense.touchSlop < dense.trackpadStart)
    }

    @Test fun trackpadDistancesAreGboards() {
        // Hex's Gboard measurements: about 45 px to the first character and 33 px per further one on a
        // 2.625 density Pixel 8, so 17 dp and 12.6 dp; and only from 180 ms after touch-down.
        val pixel8 = TouchConfig(density = 2.625f)
        assertEquals(45f, pixel8.trackpadStart, 0.7f)
        assertEquals(33f, pixel8.cursorStep, 0.2f)
        assertEquals(180L, TouchConfig.TRACKPAD_MIN_MS)
        assertEquals(0, TouchRules.cursorSteps(16.9f, cfg))
        assertEquals(1, TouchRules.cursorSteps(17f, cfg))
        assertEquals(1, TouchRules.cursorSteps(29.5f, cfg))
        assertEquals(2, TouchRules.cursorSteps(29.7f, cfg))
        assertEquals(-1, TouchRules.cursorSteps(-17f, cfg))
        assertEquals(-3, TouchRules.cursorSteps(-43f, cfg))
        assertEquals(0, TouchRules.cursorSteps(-5f, cfg))
        // The r05 rec_accent_cursor drag, 280 px at 480 dpi: seven characters.
        assertEquals(-7, TouchRules.cursorSteps(-280f, TouchConfig(density = 3f)))
    }

    @Test fun previewPopsThenLingersOpaqueAndGoesInOneFrame() {
        // Shown at 0: 98% then full size after 17 ms.
        assertEquals(0.98f, PreviewTiming.scale(0, shownAt = 0, releasedAt = 0), 0.001f)
        assertEquals(1f, PreviewTiming.scale(17, shownAt = 0, releasedAt = 0), 0.001f)
        // Released at 100: opaque and full size for its whole linger...
        val goneAt = 100L + PreviewTiming.LINGER_MS
        for (now in 100L until goneAt) {
            assertEquals(1f, PreviewTiming.alpha(now, releasedAt = 100), 0f)
            assertEquals(1f, PreviewTiming.scale(now, shownAt = 0, releasedAt = 100), 0f)
            assertFalse(PreviewTiming.isGone(now, releasedAt = 100))
        }
        // ...then gone at once, with no shrink or fade on the way.
        assertEquals(0L, PreviewTiming.DISMISS_MS)
        assertTrue(PreviewTiming.isGone(goneAt, releasedAt = 100))
        // It keeps asking for frames while it lingers, so its removal frame comes on time.
        assertTrue(PreviewTiming.isAnimating(goneAt - 1, shownAt = 0, releasedAt = 100))
        assertFalse(PreviewTiming.isAnimating(goneAt, shownAt = 0, releasedAt = 100))
        assertFalse(PreviewTiming.isAnimating(50, shownAt = 0, releasedAt = 0))
    }
}
