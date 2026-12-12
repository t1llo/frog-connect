package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Key preview bookkeeping and the pressed look of keys, as Gboard shows them on r18c (both keyboards
 * driven by the same uinput timeline): a released bubble lingers opaque [PreviewTiming.LINGER_MS] and
 * goes in one frame, but never stays beside a newer touch's bubble; a key with a preview is back the
 * moment it is let go, one without keeps its pressed colour its [PreviewTiming.pressHoldMs] longer.
 * [PreviewReplayTest] replays the recorded scenes' timelines.
 */
class PreviewTimingTest {

    @Test fun timingIsGboardsOnR18c() {
        // r18c rec_typing, on-screen linger after the lift (median, light / dark): Gboard 33 / 39 ms
        // word-final and 59 / 63 mid-word. 48 is within 15 ms of both, under one 60 Hz frame. The
        // metrics tool's "set LINGER to 62" read Frog's old overlap with the next bubble, not a linger.
        assertEquals(48L, PreviewTiming.LINGER_MS)
        assertEquals(32L, PreviewTiming.MIN_ON_SCREEN_MS)
        assertEquals(17L, PreviewTiming.SHOW_MS)
        assertEquals(0L, PreviewTiming.DISMISS_MS)
        assertEquals(20L, PreviewTiming.PRESS_HOLD_MS)
        assertEquals(8L, PreviewTiming.SPACE_PRESS_HOLD_MS)
    }

    @Test fun releasedBubblesStayOpaqueUntilTheyGoInOneFrame() {
        val pool = PreviewTiming.Pool(4)
        val i = pool.show(0, 0L, keyId = 1, newTouch = true)
        pool.release(0, 30L, linger = true)
        for (now in 30L until 30L + PreviewTiming.LINGER_MS) {
            assertTrue("at $now", pool.isVisible(i, now))
            assertEquals(1f, pool.alpha(i, now), 0f)
            assertEquals(1f, pool.scale(i, now), 0f)
        }
        assertFalse(pool.isVisible(i, 30L + PreviewTiming.LINGER_MS))
    }

    @Test fun aNewKeyDownRemovesEveryLingeringBubbleOfAnotherKey() {
        // r18c rec_typing: Gboard never shows a released bubble next to a newer one (0 of 158 and 151
        // frames with two bubbles); the new bubble replaces them in the frame it first draws.
        val pool = PreviewTiming.Pool(4)
        val order = IntArray(4)
        val h = pool.show(0, 0L, keyId = 'h'.code, newTouch = true)
        pool.release(0, 10L, linger = true)
        // A second, earlier-lifted bubble left by a slide-off rollover, to show all of them go.
        val e = pool.show(1, 12L, keyId = 'e'.code)
        pool.release(1, 14L, linger = true)
        assertEquals(2, pool.drawOrder(20L, order))
        val l = pool.show(2, 30L, keyId = 'l'.code, newTouch = true)
        // Even inside their MIN_ON_SCREEN_MS: the newer bubble overrides it. (A freed index is reused.)
        assertEquals(1, pool.visibleCount(30L))
        assertTrue(pool.isVisible(l, 30L))
        assertTrue(l == h || l == e || !pool.isVisible(h, 30L) && !pool.isVisible(e, 30L))
        assertEquals(1, pool.drawOrder(31L, order))
        assertEquals(l, order[0])
    }

    @Test fun droppingReleasedBubblesKeepsTheHeldOnes() {
        // The trackpad or the language card taking over: a lingering bubble goes at once, a held one stays.
        val pool = PreviewTiming.Pool(4)
        val e = pool.show(0, 0L, keyId = 'e'.code, newTouch = true)
        pool.release(0, 10L, linger = true)
        val r = pool.show(1, 12L, keyId = 'r'.code)
        assertTrue(pool.isVisible(e, 20L))
        assertTrue(pool.dropReleased())
        assertFalse(pool.isVisible(e, 20L))
        assertTrue(pool.isVisible(r, 20L))
        assertFalse(pool.dropReleased())
        assertTrue(pool.isVisible(r, 20L))
    }

    @Test fun pressingAKeyAgainTakesBackItsLingeringBubble() {
        // The second "l" of "hello" gets the first one's bubble back, as before.
        val pool = PreviewTiming.Pool(4)
        val first = pool.show(0, 0L, keyId = 'l'.code, newTouch = true)
        pool.release(0, 10L, linger = true)
        val again = pool.show(0, 40L, keyId = 'l'.code, newTouch = true)
        assertEquals(first, again)
        assertEquals(1, pool.visibleCount(41L))
        pool.release(0, 50L, linger = true)
        // It lingers from its latest key-up.
        assertTrue(pool.isVisible(again, 50L + PreviewTiming.LINGER_MS - 1))
        assertFalse(pool.isVisible(again, 50L + PreviewTiming.LINGER_MS))
    }

    @Test fun aKeyLiftedWhileANewerOneIsHeldGoesAtOnce() {
        // r18c rec_rollover: two bubbles only while two keys are held, never a lifted one beside them.
        val pool = PreviewTiming.Pool(4)
        val a = pool.show(0, 0L, keyId = 1, newTouch = true)
        val b = pool.show(1, 70L, keyId = 2, newTouch = true)
        assertEquals(2, pool.visibleCount(70L))
        assertEquals(a, pool.release(0, 100L, linger = true))
        assertFalse(pool.isVisible(a, 100L))
        assertTrue(pool.isVisible(b, 100L))
        // The newest held lifts with nothing newer held: it lingers.
        pool.release(1, 170L, linger = true)
        assertTrue(pool.isVisible(b, 170L + PreviewTiming.LINGER_MS - 1))
        assertFalse(pool.isVisible(b, 170L + PreviewTiming.LINGER_MS))
    }

    @Test fun anOlderHeldKeyDoesNotCutANewerOnesLinger() {
        // The newer finger lifts first while an older one is still down: nothing newer is held, so it
        // lingers; the older finger's later lift lingers too.
        val pool = PreviewTiming.Pool(4)
        val a = pool.show(0, 0L, keyId = 1, newTouch = true)
        val b = pool.show(1, 30L, keyId = 2, newTouch = true)
        pool.release(1, 60L, linger = true)
        assertTrue(pool.isVisible(b, 60L + PreviewTiming.LINGER_MS - 1))
        assertTrue(pool.isVisible(a, 60L + PreviewTiming.LINGER_MS - 1))
        pool.release(0, 90L, linger = true)
        assertTrue(pool.isVisible(a, 90L + PreviewTiming.LINGER_MS - 1))
        assertFalse(pool.isVisible(a, 90L + PreviewTiming.LINGER_MS))
    }

    @Test fun overlappingTouchesNeverShowALiftedBubbleBesideHeldOnes() {
        val pool = PreviewTiming.Pool(4)
        val a = pool.show(0, 0L, keyId = 1, newTouch = true)
        val b = pool.show(1, 20L, keyId = 2, newTouch = true)
        val c = pool.show(2, 40L, keyId = 3, newTouch = true)
        assertEquals(3, pool.visibleCount(40L))
        pool.release(0, 50L, linger = true)
        assertFalse(pool.isVisible(a, 50L))
        pool.release(1, 60L, linger = true)
        assertFalse(pool.isVisible(b, 60L))
        pool.release(2, 70L, linger = true)
        assertTrue(pool.isVisible(c, 70L + PreviewTiming.LINGER_MS - 1))
        assertFalse(pool.isVisible(c, 70L + PreviewTiming.LINGER_MS))
    }

    @Test fun overflowDropsTheOldestReleasedBubble() {
        val pool = PreviewTiming.Pool(4)
        val held = pool.show(9, 0L, keyId = 100)
        val oldest = pool.show(0, 5L, keyId = 1)
        pool.release(0, 6L, linger = true)
        for (k in 2..3) {
            pool.show(k, k * 10L, keyId = k)
            pool.release(k, k * 10L + 1, linger = true)
        }
        assertEquals(4, pool.visibleCount(40L))
        val next = pool.show(7, 50L, keyId = 7)
        // The held finger's bubble stays; the oldest lifted one makes room.
        assertEquals(oldest, next)
        assertTrue(pool.isVisible(held, 51L))
        assertEquals(4, pool.visibleCount(51L))
    }

    @Test fun theNewestBubbleDrawsOnTop() {
        val pool = PreviewTiming.Pool(4)
        val order = IntArray(4)
        val a = pool.show(0, 0L, keyId = 1)
        pool.release(0, 5L, linger = true)
        val b = pool.show(1, 20L, keyId = 2)
        val c = pool.show(2, 20L, keyId = 3)
        assertEquals(3, pool.drawOrder(21L, order))
        assertEquals(listOf(a, b, c), order.take(3))
        // Pressing the first key again brings its bubble to the top.
        pool.show(3, 30L, keyId = 1)
        assertEquals(3, pool.drawOrder(31L, order))
        assertEquals(listOf(b, c, a), order.take(3))
    }

    @Test fun aBubbleCanGoWithoutLingering() {
        val pool = PreviewTiming.Pool(8)
        val i = pool.show(3, 0L)
        assertEquals(i, pool.release(3, 10L, linger = false))
        assertFalse(pool.isVisible(i, 10L))
        assertEquals(-1, pool.release(3, 20L, linger = true))
    }

    @Test fun aNewTouchNeverTakesOverAnEarlierTouchsBubble() {
        // The lift reached the pool first ("o" up and "r" down in one frame, pointer id 0 both times):
        // "r" gets its own bubble, and "o" goes in the frame "r" first draws.
        var pool = PreviewTiming.Pool(4)
        val o = pool.show(0, 0L, keyId = 'o'.code, newTouch = true)
        pool.release(0, 40L, linger = true)
        val r = pool.show(0, 40L, keyId = 'r'.code, newTouch = true)
        assertEquals(1, pool.visibleCount(40L))
        assertTrue(pool.isVisible(r, 40L))
        assertTrue(r == o || !pool.isVisible(o, 40L))
        // The lift never reached it (lost, or the down came first): the older bubble counts as lifted at
        // the down, so it goes with the other released ones...
        pool = PreviewTiming.Pool(4)
        val o2 = pool.show(0, 0L, keyId = 'o'.code, newTouch = true)
        val r2 = pool.show(0, 40L, keyId = 'r'.code, newTouch = true)
        assertEquals(1, pool.visibleCount(40L))
        assertTrue(r2 == o2 || !pool.isVisible(o2, 40L))
        // ...and the new touch's own lift releases its own bubble, not the older one.
        assertEquals(r2, pool.release(0, 60L, linger = true))
        assertTrue(pool.isVisible(r2, 60L + PreviewTiming.LINGER_MS - 1))
        assertFalse(pool.isVisible(r2, 60L + PreviewTiming.LINGER_MS))
        // The same key again over a lost lift ("ll") takes its own bubble back.
        pool = PreviewTiming.Pool(4)
        val l = pool.show(0, 0L, keyId = 'l'.code, newTouch = true)
        assertEquals(l, pool.show(0, 40L, keyId = 'l'.code, newTouch = true))
        assertEquals(1, pool.visibleCount(40L))
        assertEquals(l, pool.release(0, 80L, linger = true))
        assertTrue(pool.isVisible(l, 80L + PreviewTiming.LINGER_MS - 1))
    }

    @Test fun aLateFirstFrameStillShowsTheBubbleItsMinimumTime() {
        // r07c rec_typing light "world": the "o" tap was let go, then its first frame came late. On
        // screen it stays at least MIN_ON_SCREEN_MS from the frame that first drew it, when nothing
        // newer comes.
        val linger = PreviewTiming.LINGER_MS
        val min = PreviewTiming.MIN_ON_SCREEN_MS
        val pool = PreviewTiming.Pool(4)
        val order = IntArray(4)
        val o = pool.show(0, 0L, keyId = 'o'.code, newTouch = true)
        pool.release(0, 0L, linger = true)
        val firstFrame = 40L
        assertEquals(1, pool.drawOrder(firstFrame, order))
        assertTrue(pool.isVisible(o, linger))
        assertTrue(pool.isAnimating(o, firstFrame + min - 1))
        assertTrue(pool.isVisible(o, firstFrame + min - 1))
        assertFalse(pool.isVisible(o, firstFrame + min))
        // Its linger ran out before any frame drew it: the first frame still shows it, for the minimum.
        val p = pool.show(1, 200L, keyId = 'p'.code, newTouch = true)
        pool.release(1, 200L, linger = true)
        assertEquals(1, pool.drawOrder(200L + linger + 10, order))
        assertTrue(pool.isVisible(p, 200L + linger + 10 + min - 1))
        assertFalse(pool.isVisible(p, 200L + linger + 10 + min))
        // A newer key's bubble still removes it inside the minimum.
        val q = pool.show(2, 400L, keyId = 'q'.code, newTouch = true)
        pool.release(2, 400L, linger = true)
        assertEquals(1, pool.drawOrder(400L + linger + 5, order))
        val w = pool.show(3, 400L + linger + 10, keyId = 'w'.code, newTouch = true)
        assertEquals(1, pool.visibleCount(400L + linger + 10))
        assertTrue(w == q || !pool.isVisible(q, 400L + linger + 10))
    }

    @Test fun aFrameOnTimeKeepsTheFittedLinger() {
        // A tap drawn up to one 60 Hz frame after its lift goes exactly LINGER_MS after the lift: the
        // minimum never lengthens it.
        val linger = PreviewTiming.LINGER_MS
        assertTrue(PreviewTiming.MIN_ON_SCREEN_MS in 16L until linger)
        for (lag in 0L..16L) {
            val pool = PreviewTiming.Pool(4)
            val order = IntArray(4)
            val i = pool.show(0, 100L, keyId = 1, newTouch = true)
            pool.release(0, 100L, linger = true)
            pool.drawOrder(100L + lag, order)
            assertTrue(pool.isVisible(i, 100L + linger - 1))
            assertFalse("lag $lag", pool.isVisible(i, 100L + linger))
        }
        // Held for a while before the lift, the bubble's linger alone decides.
        val pool = PreviewTiming.Pool(4)
        val order = IntArray(4)
        val i = pool.show(0, 0L, keyId = 1, newTouch = true)
        pool.drawOrder(8L, order)
        pool.release(0, 60L, linger = true)
        assertTrue(pool.isVisible(i, 60L + linger - 1))
        assertFalse(pool.isVisible(i, 60L + linger))
    }

    @Test fun aSlidingFingerMovesItsOwnBubbleAndRemovesNothingElse() {
        val pool = PreviewTiming.Pool(8)
        val first = pool.show(0, 0L, keyId = 1, newTouch = true)
        assertEquals(first, pool.show(0, 50L, keyId = 2))
        assertEquals(1, pool.visibleCount(51L))
        // Another finger, down later, lifts while the first is still held: older held, so it lingers.
        val other = pool.show(1, 60L, keyId = 3, newTouch = true)
        pool.release(1, 80L, linger = true)
        // The first finger slides on: the lingering bubble stays, the slide is no new touch.
        assertEquals(first, pool.show(0, 90L, keyId = 4))
        assertTrue(pool.isVisible(other, 90L))
        assertEquals(2, pool.visibleCount(90L))
        // Nothing newer is held when the first finger lifts, so it lingers.
        pool.release(0, 100L, linger = true)
        assertTrue(pool.isVisible(first, 100L + PreviewTiming.LINGER_MS - 1))
    }

    @Test fun aSlideKeepsItsTouchsAgeForTheRolloverRule() {
        // A down, B down, then A slides: the slide makes A no newer touch, so B, lifting while A is
        // still down, lingers (it would go at once if the slide counted as a new touch).
        val pool = PreviewTiming.Pool(4)
        val a = pool.show(0, 0L, keyId = 1, newTouch = true)
        val b = pool.show(1, 30L, keyId = 2, newTouch = true)
        assertEquals(a, pool.show(0, 40L, keyId = 3))
        pool.release(1, 60L, linger = true)
        assertTrue(pool.isVisible(b, 60L + PreviewTiming.LINGER_MS - 1))
        pool.release(0, 70L, linger = true)
        assertTrue(pool.isVisible(a, 70L + PreviewTiming.LINGER_MS - 1))
    }

    @Test fun moreFingersThanBubblesTakeOverTheOldest() {
        val pool = PreviewTiming.Pool(2)
        val a = pool.show(0, 0L)
        pool.show(1, 10L)
        assertEquals(a, pool.show(2, 20L))
        assertEquals(2, pool.visibleCount(21L))
    }

    @Test fun aPreviewedKeyIsBackAtFullStrengthTheMomentItIsReleased() {
        val releasedAt = 1_000L
        // Held under its bubble: faded label.
        val hold = PreviewTiming.pressHoldMs(KeyType.CHAR, pad = false)
        val held = PreviewTiming.pressAmount(pressed = true, releasedAt = 0L, now = 990L, previewed = true, holdMs = hold)
        assertTrue(PreviewTiming.labelAlpha(held, underPreview = true) < 255)
        for (dt in listOf(0L, 1L, 16L, 19L, 20L)) {
            val after = PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt + dt, previewed = true, holdMs = hold)
            assertEquals("at +$dt ms", -1f, after, 0f)
            assertEquals(255, PreviewTiming.labelAlpha(after, underPreview = after > 0f))
        }
        assertEquals(0L, PreviewTiming.pressChangesAt(releasedAt, previewed = true, holdMs = hold))
    }

    @Test fun aKeyWithoutAPreviewHoldsItsPressedColourThenGoesInOneStep() {
        // r18c rec_typing, recorded frames pressed per 40 ms tap: Delete 1.9 on Gboard against Frog's
        // 1.1 with no hold; at 20 ms r19c reads 1.9 against Gboard's 2.0. Gboard shows no fade, so a
        // hold, then idle at once.
        val releasedAt = 1_000L
        val delete = PreviewTiming.pressHoldMs(KeyType.DELETE, pad = false)
        assertEquals(20L, delete)
        for (dt in 0L until delete) {
            assertEquals("at +$dt ms", 1f, PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt + dt, previewed = false, holdMs = delete), 0f)
        }
        assertEquals(1f, PreviewTiming.pressAmount(false, releasedAt, releasedAt + 19L, previewed = false, holdMs = delete), 0f)
        for (dt in listOf(20L, 21L, 33L, 100L)) {
            assertEquals("at +$dt ms", -1f, PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt + dt, previewed = false, holdMs = delete), 0f)
        }
        // The space bar holds 8 ms: Gboard's visible span per space tap is about 36 ms (1.2-1.4
        // recorded frames) in r18c and r19c rec_typing, where Frog spanned about 20 ms with no hold
        // and 57-74 ms (2.6-3.0 frames) with 20.
        val space = PreviewTiming.pressHoldMs(KeyType.SPACE, pad = false)
        assertEquals(8L, space)
        for (dt in 0L..7L) {
            assertEquals("space at +$dt ms", 1f, PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt + dt, previewed = false, holdMs = space), 0f)
        }
        for (dt in listOf(8L, 9L, 19L, 20L, 33L)) {
            assertEquals("space at +$dt ms", -1f, PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt + dt, previewed = false, holdMs = space), 0f)
        }
        // Every other key without a preview keeps the measured Delete's 20 ms (unmeasured on Gboard),
        // the number and phone pads' space key too: only the letter and symbol space bar is measured.
        for (type in KeyType.entries.filter { it != KeyType.SPACE }) {
            assertEquals(type.name, PreviewTiming.PRESS_HOLD_MS, PreviewTiming.pressHoldMs(type, pad = false))
        }
        for (type in KeyType.entries) {
            assertEquals("pad ${type.name}", PreviewTiming.PRESS_HOLD_MS, PreviewTiming.pressHoldMs(type, pad = true))
        }
        // The view redraws once, when the key's hold ends.
        assertEquals(releasedAt + 20L, PreviewTiming.pressChangesAt(releasedAt, previewed = false, holdMs = delete))
        assertEquals(releasedAt + 8L, PreviewTiming.pressChangesAt(releasedAt, previewed = false, holdMs = space))
        assertEquals(0L, PreviewTiming.pressChangesAt(0L, previewed = false, holdMs = delete))
        assertEquals(0L, PreviewTiming.pressChangesAt(0L, previewed = false, holdMs = space))
        // While held it is fully pressed, and its label never dims; a resting key is idle.
        for (hold in listOf(delete, space)) {
            assertEquals(1f, PreviewTiming.pressAmount(pressed = true, releasedAt = 0L, now = 1_000L, previewed = false, holdMs = hold), 0f)
            assertEquals(-1f, PreviewTiming.pressAmount(pressed = false, releasedAt = 0L, now = 1_000L, previewed = false, holdMs = hold), 0f)
        }
        assertEquals(255, PreviewTiming.labelAlpha(1f, underPreview = false))
        // A release in the future (clock skew) reads idle, never a NaN.
        val early = PreviewTiming.pressAmount(pressed = false, releasedAt = 1_000L, now = 999L, previewed = false, holdMs = delete)
        assertEquals(-1f, early, 0f)
        assertFalse(early.isNaN())
    }

    @Test fun aQuietBubbleLingersTheSameTimeWithoutAFramePerVsync() {
        // A kept bubble lingering beside a held space (KeyTouchMachine): on screen exactly as long as a
        // lifted one, but it asks for no frame until the one it goes in.
        val pool = PreviewTiming.Pool(4)
        val order = IntArray(4)
        val quiet = pool.show(0, 0L, keyId = 'e'.code, newTouch = true)
        val loud = pool.show(1, 0L, keyId = 'k'.code, newTouch = true)
        assertTrue("popping in", pool.isAnimating(quiet, 5L))
        assertEquals(0L, pool.quietUntil(quiet))
        assertEquals(2, pool.drawOrder(10L, order))
        pool.release(1, 100L, linger = true)
        pool.release(0, 100L, linger = true, quiet = true)
        val linger = PreviewTiming.LINGER_MS
        for (now in 100L until 100L + linger) {
            assertTrue("at $now", pool.isVisible(quiet, now))
            assertTrue("at $now", pool.isVisible(loud, now))
            assertFalse("at $now", pool.isAnimating(quiet, now))
            assertTrue("at $now", pool.isAnimating(loud, now))
        }
        assertEquals(100L + linger, pool.quietUntil(quiet))
        assertEquals(0L, pool.quietUntil(loud))
        assertFalse(pool.isVisible(quiet, 100L + linger))
        assertFalse(pool.isVisible(loud, 100L + linger))
        assertEquals(0L, pool.quietUntil(quiet))

        // Drawn late, it still stays MIN_ON_SCREEN_MS from its first frame, and quietUntil says so.
        val late = pool.show(0, 1_000L, keyId = 'e'.code, newTouch = true)
        pool.release(0, 1_010L, linger = true, quiet = true)
        assertEquals(1, pool.drawOrder(1_050L, order))
        assertEquals(1_050L + PreviewTiming.MIN_ON_SCREEN_MS, pool.quietUntil(late))
        assertTrue(pool.isVisible(late, 1_050L + PreviewTiming.MIN_ON_SCREEN_MS - 1))
        assertFalse(pool.isVisible(late, 1_050L + PreviewTiming.MIN_ON_SCREEN_MS))

        // A new touch's bubble in the same index is no longer quiet, and a newer key's down still
        // replaces a quiet one at once.
        val again = pool.show(0, 2_000L, keyId = 'e'.code, newTouch = true)
        pool.release(0, 2_040L, linger = true)
        assertTrue(pool.isAnimating(again, 2_050L))
        val e = pool.show(0, 3_000L, keyId = 'e'.code, newTouch = true)
        pool.release(0, 3_030L, linger = true, quiet = true)
        val q = pool.show(1, 3_070L, keyId = 'q'.code, newTouch = true)
        assertFalse(pool.isVisible(e, 3_070L) && e != q)
        assertEquals(1, pool.visibleCount(3_070L))
    }

    @Test fun onlyTheSpaceBarDropsItsHoldWhenANewerKeyLetsItGo() {
        // r21c and r22c rec_rollover: Gboard's held space is at rest in the frame that first shows the
        // next letter pressed with its bubble (12 of 12 taps). Its own lift keeps the 8 ms hold.
        assertFalse(PreviewTiming.holdsAtNewerDown(KeyType.SPACE, pad = false))
        assertEquals(8L, PreviewTiming.pressHoldMs(KeyType.SPACE, pad = false))
        // Every other key, and the pads' unmeasured space key, keep their hold either way.
        for (type in KeyType.entries.filter { it != KeyType.SPACE }) {
            assertTrue(type.name, PreviewTiming.holdsAtNewerDown(type, pad = false))
        }
        for (type in KeyType.entries) assertTrue("pad ${type.name}", PreviewTiming.holdsAtNewerDown(type, pad = true))
    }

    @Test fun nothingDimsAtRestOrOnTheTrackpad() {
        // The space-bar trackpad has no say in label alpha: a resting or pressed non-preview key is opaque.
        assertEquals(255, PreviewTiming.labelAlpha(-1f, underPreview = false))
        assertEquals(255, PreviewTiming.labelAlpha(0f, underPreview = true))
        assertEquals(255, PreviewTiming.labelAlpha(1f, underPreview = false))
    }
}
