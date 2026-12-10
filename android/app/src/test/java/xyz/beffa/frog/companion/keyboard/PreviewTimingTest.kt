package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Key preview bookkeeping, replayed against Gboard's typing recording (r02 rec_typing, light, about
 * 30 fps): bubbles linger opaque on their own, stack two or three deep while typing fast, and go in
 * one frame; keys come back at once.
 */
class PreviewTimingTest {

    /**
     * One tap of the recording: its key, when it went down and up (ms), and Gboard's bubble: the first
     * frame showing it, the last frame showing it and the first frame without it.
     */
    private class Tap(val key: Int, val down: Long, val up: Long, val shown: Long, val lastSeen: Long, val goneBy: Long)

    private val frame = 33L

    /**
     * How much longer than its own clock says a Frog bubble stays on screen, compared with when it
     * appeared: with LINGER_MS at 100, Frog's bubbles were on screen a median 130 ms from their first
     * frame to the first frame without them (r03, r04 and r05 rec_typing, both themes, the recorder
     * writing a frame on every change), Gboard's 100 ms (r02, r03, r05). Gboard's frames below are
     * screen times, so a Frog key-up is replayed this much later to land on the same screen.
     * Recalibrated in round 17 on r14c, r15c and r16c rec_typing (both themes): at LINGER_MS 70 Frog's
     * top-row bubbles lived a mean 97.8 ms from their first frame to the first frame without them;
     * here a bubble lives its key-up's lead over Gboard's first frame (a mean 2.1 ms over [taps]),
     * plus this lag, plus LINGER_MS, so the lag is 97.8 - 70 - 2.1, about 26 (it was 30).
     */
    private val screenLag = 26L

    // "hello how are you teh": Gboard's frames, taps placed just before the frame that first shows them
    // (`input tap` lifts within about 10 ms). The second "l" is not visible as its own bubble (it
    // lands on the first one), only as that bubble staying on.
    private val taps = listOf(
        Tap('h'.code, 745, 760, 750, 857, 885),
        Tap('e'.code, 775, 785, 784, 885, 903),
        Tap('l'.code, 778, 788, 784, 903, 930),
        Tap('l'.code, 840, 850, 784, 903, 930),
        Tap('o'.code, 895, 905, 903, 958, 982),
        Tap('h'.code, 1245, 1255, 1255, 1328, 1344),
        Tap('o'.code, 1250, 1260, 1255, 1328, 1344),
        Tap('w'.code, 1265, 1275, 1272, 1344, 1380),
        Tap('a'.code, 1570, 1580, 1580, 1682, 1700),
        Tap('r'.code, 1575, 1585, 1580, 1682, 1700),
        Tap('e'.code, 1620, 1630, 1634, 1682, 1700),
        Tap('y'.code, 1875, 1885, 1884, 2004, 2036),
        Tap('o'.code, 1880, 1890, 1884, 2004, 2036),
        Tap('u'.code, 1940, 1950, 1949, 2004, 2036),
        Tap('t'.code, 2245, 2255, 2251, 2350, 2368),
        Tap('e'.code, 2285, 2295, 2299, 2350, 2368),
        Tap('h'.code, 2288, 2298, 2299, 2350, 2368),
    )

    /** Gboard's frames with two or three bubbles at once, and the keys they showed. */
    private val stacked = mapOf(
        816L to "ehl", 857L to "ehl", 1303L to "how", 1652L to "aer", 1983L to "ouy", 2312L to "eht",
    )

    /**
     * Every frame of Gboard's recording from 0.70 to 2.40 s (ms, keys with a bubble), read per frame by
     * sampling each key's bubble area (rec_typing__gboard__light). The recorder only writes a frame
     * when the screen changes, so a set holds until the next frame.
     */
    private val gboardFrames = listOf(
        750L to "h", 784L to "ehl", 816L to "ehl", 835L to "ehl", 857L to "ehl", 885L to "el",
        903L to "lo", 930L to "o", 958L to "o", 982L to "", 1001L to "",
        1255L to "ho", 1272L to "how", 1303L to "how", 1328L to "how", 1344L to "w", 1380L to "",
        1580L to "ar", 1610L to "ar", 1634L to "aer", 1652L to "aer", 1682L to "aer", 1700L to "",
        1884L to "oy", 1911L to "oy", 1949L to "ouy", 1983L to "ouy", 2004L to "ouy", 2036L to "",
        2066L to "", 2085L to "", 2251L to "t", 2282L to "t", 2299L to "eht", 2312L to "eht",
        2350L to "eht", 2368L to "", 2397L to "",
    )

    /** Gboard's bubbles at [at] ms: the set of its last frame at or before then. */
    private fun gboardAt(at: Long): String = gboardFrames.lastOrNull { it.first <= at }?.second ?: ""

    /** Replays [taps] (one finger per tap) and returns, per ms, which keys have a visible bubble. */
    private fun replay(pool: PreviewTiming.Pool, from: Long, to: Long, each: (now: Long, keys: String) -> Unit) {
        val keyAt = IntArray(pool.capacity)
        for (now in from..to) {
            taps.forEachIndexed { n, t ->
                if (t.down == now) keyAt[pool.show(pointerId = n, now = now, keyId = t.key)] = t.key
                if (t.up + screenLag == now) pool.release(pointerId = n, now = now, linger = true)
            }
            val keys = StringBuilder()
            for (i in 0 until pool.capacity) {
                if (!pool.isVisible(i, now)) continue
                assertEquals("bubble alpha at $now ms", 1f, pool.alpha(i, now), 0f)
                keys.append(keyAt[i].toChar())
            }
            each(now, keys.toList().sorted().joinToString(""))
        }
    }

    @Test fun replayedTypingShowsGboardsBubblesWithinAFrame() {
        val pool = PreviewTiming.Pool(4)
        val visible = HashMap<Long, String>()
        replay(pool, 700L, 2_500L) { now, keys -> visible[now] = keys }
        for (t in taps) {
            val ch = t.key.toChar()
            // Shown when Gboard first shows it (within a frame)...
            val firstShown = (t.down - frame..t.down + frame).first { ch in visible.getValue(it) }
            assertTrue("$ch shown at $firstShown, Gboard ${t.shown}", kotlin.math.abs(firstShown - t.shown) <= frame)
            // ...and gone when Gboard's is, within a frame: still there in Gboard's last frame showing
            // it (less a frame), gone by its first frame without it (plus a frame).
            var gone = t.down
            while (ch in visible.getValue(gone) || gone < t.up + screenLag) gone++
            assertTrue("$ch gone at $gone, Gboard between ${t.lastSeen} and ${t.goneBy}", gone > t.lastSeen - frame && gone <= t.goneBy + frame)
        }
        for ((at, keys) in stacked) {
            assertEquals("bubbles at $at ms", keys, visible.getValue(at))
        }
    }

    @Test fun everyRecordedFrameMatchesGboardsBubblesWithinAFrame() {
        val pool = PreviewTiming.Pool(4)
        val visible = HashMap<Long, String>()
        replay(pool, 700L, 2_500L) { now, keys -> visible[now] = keys }
        // At each of Gboard's frames, every key's bubble is on in Frog exactly when Gboard's is on a frame
        // (33 ms) earlier, then or a frame later. Key-ups are not visible in the video, so a bubble may
        // go a few ms before or after a neighbour's appears; the frame tolerance is per key for that.
        // replay() also checks that every visible bubble is opaque.
        val keys = taps.map { it.key.toChar() }.toSet()
        for ((at, _) in gboardFrames) {
            val frog = visible.getValue(at)
            val near = listOf(gboardAt(at - frame), gboardAt(at), gboardAt(at + frame))
            for (ch in keys) {
                val shown = ch in frog
                assertTrue(
                    "at $at ms Frog ${if (shown) "shows" else "lacks"} '$ch' ('$frog'), Gboard ${near.joinToString("/") { "'$it'" }}",
                    near.any { (ch in it) == shown },
                )
            }
        }
        // And Frog stacks like Gboard, within a frame: wherever Gboard shows two or three bubbles at once,
        // so does Frog then, a frame earlier or a frame later.
        for ((at, gboard) in gboardFrames) {
            if (gboard.length < 2) continue
            val frog = listOf(visible.getValue(at - frame), visible.getValue(at), visible.getValue(at + frame))
            assertTrue("at $at ms Frog shows ${frog.joinToString("/") { "'$it'" }}, Gboard '$gboard'", frog.any { it.length >= 2 })
        }
    }

    @Test fun releasedBubblesStayOpaqueUntilTheyGoInOneFrame() {
        val pool = PreviewTiming.Pool(4)
        val i = pool.show(0, 0L, keyId = 1)
        pool.release(0, 30L, linger = true)
        for (now in 30L until 30L + PreviewTiming.LINGER_MS) {
            assertTrue("at $now", pool.isVisible(i, now))
            assertEquals(1f, pool.alpha(i, now), 0f)
            assertEquals(1f, pool.scale(i, now), 0f)
        }
        assertFalse(pool.isVisible(i, 30L + PreviewTiming.LINGER_MS))
        // Fitted on screen: 30 ms under the 100 ms that kept Frog's bubbles up 30 ms longer than Gboard's.
        // Checked again on r07c and r08 rec_typing, both themes, each top-row bubble measured from the
        // first frame showing it to the first frame without it (midpoint of the two bounds), 16 taps
        // per recording: medians Gboard 84.8 / 95.0 ms light (r07c / r08) and 85.8 / 87.5 dark, Frog
        // 90.0 / 82.0 light and 81.0 / 91.0 dark; pooled Gboard 87.2 ms (64 bubbles), Frog 89.5 (63).
        // The 2.3 ms gap is under a 60 Hz frame (and per recording the sign flips), so it stayed 70.
        // Bubbles overlapping (three at once where Gboard shows two) follow each keyboard's tap timing
        // in the harness, not the linger.
        // Round 17, r14c, r15c and r16c rec_typing, both themes, mean lifetime per run (first frame
        // showing a top-row bubble to the first frame without it): Gboard 105.3 ms against Frog's 97.8
        // overall, Frog shorter in all six runs by a median 5 ms; 77 brings it to Gboard's. At most
        // three top-row bubbles at once on both keyboards, so the 7 ms adds no stacking.
        assertEquals(77L, PreviewTiming.LINGER_MS)
        assertEquals(61L, PreviewTiming.MIN_ON_SCREEN_MS)
        assertEquals(17L, PreviewTiming.SHOW_MS)
        assertEquals(0L, PreviewTiming.DISMISS_MS)
    }

    @Test fun aNewKeyDownNeverRemovesLingeringBubbles() {
        val pool = PreviewTiming.Pool(4)
        val h = pool.show(0, 0L, keyId = 'h'.code)
        pool.release(0, 10L, linger = true)
        val e = pool.show(1, 30L, keyId = 'e'.code)
        pool.release(1, 40L, linger = true)
        val l = pool.show(2, 60L, keyId = 'l'.code)
        assertTrue(pool.isVisible(h, 61L))
        assertTrue(pool.isVisible(e, 61L))
        assertTrue(pool.isVisible(l, 61L))
        assertEquals(3, pool.visibleCount(61L))
        // Each goes on its own, LINGER_MS after its own key-up.
        val linger = PreviewTiming.LINGER_MS
        assertFalse(pool.isVisible(h, 10L + linger))
        assertTrue(pool.isVisible(e, 10L + linger))
        assertFalse(pool.isVisible(e, 40L + linger))
        assertTrue(pool.isVisible(l, 40L + linger))
    }

    @Test fun pressingAKeyAgainTakesBackItsLingeringBubble() {
        val pool = PreviewTiming.Pool(4)
        val first = pool.show(0, 0L, keyId = 'l'.code)
        pool.release(0, 10L, linger = true)
        val again = pool.show(1, 40L, keyId = 'l'.code)
        assertEquals(first, again)
        assertEquals(1, pool.visibleCount(41L))
        pool.release(1, 50L, linger = true)
        // It lingers from its latest key-up.
        assertTrue(pool.isVisible(again, 50L + PreviewTiming.LINGER_MS - 1))
        assertFalse(pool.isVisible(again, 50L + PreviewTiming.LINGER_MS))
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

    @Test fun rolloverKeepsEveryFingersBubble() {
        val pool = PreviewTiming.Pool(4)
        // A down, B down while A is held, A up, B up: both stay until their own linger ends.
        val a = pool.show(0, 0L, keyId = 1)
        val b = pool.show(1, 60L, keyId = 2)
        pool.release(0, 90L, linger = true)
        pool.release(1, 120L, linger = true)
        assertTrue(pool.isVisible(a, 120L))
        assertTrue(pool.isVisible(b, 120L))
        assertFalse(pool.isVisible(a, 90L + PreviewTiming.LINGER_MS))
        assertTrue(pool.isVisible(b, 90L + PreviewTiming.LINGER_MS))
        assertEquals(0, pool.visibleCount(120L + PreviewTiming.LINGER_MS))
    }

    @Test fun aBubbleCanGoWithoutLingering() {
        val pool = PreviewTiming.Pool(8)
        val i = pool.show(3, 0L)
        assertEquals(i, pool.release(3, 10L, linger = false))
        assertFalse(pool.isVisible(i, 10L))
        assertEquals(-1, pool.release(3, 20L, linger = true))
    }

    @Test fun aNewTouchNeverTakesOverAnEarlierTouchsBubble() {
        val linger = PreviewTiming.LINGER_MS
        // The lift reached the pool first ("o" up and "r" down in one frame, pointer id 0 both times).
        var pool = PreviewTiming.Pool(4)
        val o = pool.show(0, 0L, keyId = 'o'.code, newTouch = true)
        pool.release(0, 40L, linger = true)
        val r = pool.show(0, 40L, keyId = 'r'.code, newTouch = true)
        assertTrue(o != r)
        assertEquals(2, pool.visibleCount(40L))
        assertTrue(pool.isVisible(o, 40L + linger - 1))
        assertFalse(pool.isVisible(o, 40L + linger))
        assertTrue(pool.isVisible(r, 40L + linger))
        // The lift never reached it (lost, or the down came first): the older bubble lingers from the down.
        pool = PreviewTiming.Pool(4)
        val o2 = pool.show(0, 0L, keyId = 'o'.code, newTouch = true)
        val r2 = pool.show(0, 40L, keyId = 'r'.code, newTouch = true)
        assertTrue(o2 != r2)
        assertTrue(pool.isVisible(o2, 40L + linger - 1))
        assertFalse(pool.isVisible(o2, 40L + linger))
        // The new touch's own lift releases its own bubble, not the older one.
        assertEquals(r2, pool.release(0, 60L, linger = true))
        assertTrue(pool.isVisible(r2, 60L + linger - 1))
        assertFalse(pool.isVisible(r2, 60L + linger))
    }

    @Test fun aLateFirstFrameStillShowsTheBubbleItsMinimumTime() {
        // r07c rec_typing light "world": the "o" tap was let go, then its first frame came late, and
        // the linger (counted from the lift) ran out 13 ms after that frame. On screen it now stays at
        // least MIN_ON_SCREEN_MS from the frame that first drew it.
        val linger = PreviewTiming.LINGER_MS
        val min = PreviewTiming.MIN_ON_SCREEN_MS
        val pool = PreviewTiming.Pool(4)
        val order = IntArray(4)
        val o = pool.show(0, 0L, keyId = 'o'.code, newTouch = true)
        pool.release(0, 0L, linger = true)
        val firstFrame = 57L
        assertEquals(1, pool.drawOrder(firstFrame, order))
        val r = pool.show(0, 70L, keyId = 'r'.code, newTouch = true)
        assertTrue(pool.isVisible(o, linger))
        assertTrue(pool.isAnimating(o, firstFrame + min - 1))
        assertEquals(2, pool.drawOrder(firstFrame + min - 1, order))
        assertFalse(pool.isVisible(o, firstFrame + min))
        assertTrue(pool.isVisible(r, firstFrame + min))
        // Its linger ran out before any frame drew it: the first frame still shows it, for the minimum.
        val p = pool.show(1, 200L, keyId = 'p'.code, newTouch = true)
        pool.release(1, 200L, linger = true)
        assertEquals(2, pool.drawOrder(200L + linger + 10, order))
        assertTrue(pool.isVisible(p, 200L + linger + 10 + min - 1))
        assertFalse(pool.isVisible(p, 200L + linger + 10 + min))
    }

    @Test fun aFrameOnTimeKeepsTheFittedLinger() {
        // A tap drawn up to one 60 Hz frame after its lift goes exactly LINGER_MS after the lift, as
        // fitted (r07c on-screen median 99 ms vs Gboard's 96): the minimum never lengthens it.
        val linger = PreviewTiming.LINGER_MS
        assertTrue(PreviewTiming.MIN_ON_SCREEN_MS in 50L until linger)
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

    @Test fun overlappingTouchesEachLingerOnTheirOwn() {
        val pool = PreviewTiming.Pool(4)
        val a = pool.show(0, 0L, keyId = 1, newTouch = true)
        val b = pool.show(1, 20L, keyId = 2, newTouch = true)
        val c = pool.show(2, 40L, keyId = 3, newTouch = true)
        pool.release(0, 50L, linger = true)
        pool.release(1, 60L, linger = true)
        pool.release(2, 70L, linger = true)
        assertEquals(3, pool.visibleCount(70L))
        val linger = PreviewTiming.LINGER_MS
        assertFalse(pool.isVisible(a, 50L + linger))
        assertTrue(pool.isVisible(b, 50L + linger))
        assertFalse(pool.isVisible(b, 60L + linger))
        assertTrue(pool.isVisible(c, 60L + linger))
        assertFalse(pool.isVisible(c, 70L + linger))
    }

    @Test fun aSlidingFingerMovesItsOwnBubble() {
        val pool = PreviewTiming.Pool(8)
        val first = pool.show(0, 0L, keyId = 1, newTouch = true)
        assertEquals(first, pool.show(0, 50L, keyId = 2))
        assertEquals(1, pool.visibleCount(51L))
    }

    @Test fun moreFingersThanBubblesTakeOverTheOldest() {
        val pool = PreviewTiming.Pool(2)
        val a = pool.show(0, 0L)
        pool.show(1, 10L)
        assertEquals(a, pool.show(2, 20L))
        assertEquals(2, pool.visibleCount(21L))
    }

    @Test fun aPreviewedKeyIsBackAtFullStrengthTheFrameAfterRelease() {
        val releasedAt = 1_000L
        // Held under its bubble: faded label.
        val held = PreviewTiming.pressAmount(pressed = true, releasedAt = 0L, now = 990L, previewed = true)
        assertTrue(PreviewTiming.labelAlpha(held, underPreview = true) < 255)
        // Next frame after release: idle, full label.
        val after = PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt + 16L, previewed = true)
        assertEquals(-1f, after, 0f)
        assertEquals(255, PreviewTiming.labelAlpha(after, underPreview = after > 0f))
        // Even on the very release frame.
        assertEquals(-1f, PreviewTiming.pressAmount(pressed = false, releasedAt = releasedAt, now = releasedAt, previewed = true), 0f)
    }

    @Test fun noKeyFadesItsPressedColourAfterRelease() {
        // Gboard (r03 rec_typing): space is pressed only in the frames it is touched and at rest in the
        // next; a tapped Delete never shows a tint. So every key is idle the moment it is let go.
        assertEquals(0L, PreviewTiming.PRESS_FADE_MS)
        for (dt in listOf(0L, 1L, 16L, 75L, 100L)) {
            assertEquals("at +$dt ms", -1f, PreviewTiming.pressAmount(pressed = false, releasedAt = 1_000L, now = 1_000L + dt, previewed = false), 0f)
        }
        // While held it is fully pressed, and its label never dims.
        assertEquals(1f, PreviewTiming.pressAmount(pressed = true, releasedAt = 0L, now = 1_000L, previewed = false), 0f)
        assertEquals(255, PreviewTiming.labelAlpha(1f, underPreview = false))
        // An empty fade range is no division by zero: a release in the future reads idle too.
        val early = PreviewTiming.pressAmount(pressed = false, releasedAt = 1_000L, now = 999L, previewed = false)
        assertEquals(-1f, early, 0f)
        assertFalse(early.isNaN())
    }

    @Test fun gboardsR03TypingShowsUpToFourBubblesAtOnce() {
        // r03 rec_typing (light), 2.516 s: Gboard shows "e", "h", "l" and "o" of the second "hello"
        // together. The pool keeps four, each lingering its own LINGER_MS (key-ups replayed at screen time).
        val pool = PreviewTiming.Pool(4)
        var t = 0L
        for (k in "helo") {
            pool.show(pointerId = k.code, now = t, keyId = k.code)
            pool.release(pointerId = k.code, now = t + 10L + screenLag, linger = true)
            t += 30L
        }
        assertEquals(4, pool.visibleCount(95L))
        // The first is gone LINGER_MS after its own key-up, the others stay.
        assertEquals(3, pool.visibleCount(10L + screenLag + PreviewTiming.LINGER_MS))
    }

    @Test fun replayedR03TypingEndsEachBubbleWithinAFrameOfGboards() {
        // r03 rec_typing (light), read per frame with one glyph template per key for both keyboards
        // (motion4/bub2.py). Each "e" of "hello", "are", "teh", "helo": Gboard's first frame showing its
        // bubble, last frame showing it and first frame without it (ms). `input tap` lifts within about
        // 10 ms, just before the frame that first shows the bubble.
        val gboardE = listOf(
            Triple(800L, 893L, 932L), Triple(1_560L, 1_635L, 1_653L), Triple(2_187L, 2_276L, 2_303L), Triple(2_481L, 2_563L, 2_580L),
        )
        val frame = 25L
        for ((shown, lastSeen, goneBy) in gboardE) {
            val pool = PreviewTiming.Pool(4)
            val down = shown - 5L
            val i = pool.show(pointerId = 0, now = down, keyId = 'e'.code)
            pool.release(pointerId = 0, now = down + 10L + screenLag, linger = true)
            var gone = down
            while (pool.isVisible(i, gone)) gone++
            // Still there in Gboard's last frame showing it, gone by its first frame without it (plus a
            // frame of the recorder), once Frog's own screen lag is counted.
            assertTrue("e shown at $shown gone at $gone, Gboard last $lastSeen", gone > lastSeen)
            assertTrue("e shown at $shown gone at $gone, Gboard gone by $goneBy", gone <= goneBy + frame)
        }
        // The second "hello": h, e, l land in one frame (2481 ms), the second l takes back the first l's
        // bubble, and o's frame (2516 ms) shows all four, as Gboard's does.
        val pool = PreviewTiming.Pool(4)
        val keyAt = IntArray(4)
        val taps = listOf('h' to 2_470L, 'e' to 2_474L, 'l' to 2_476L, 'l' to 2_500L, 'o' to 2_511L)
        taps.forEachIndexed { n, (k, t) ->
            keyAt[pool.show(pointerId = n, now = t, keyId = k.code)] = k.code
            pool.release(pointerId = n, now = t + 10L + screenLag, linger = true)
        }
        val at2516 = (0 until 4).filter { pool.isVisible(it, 2_516L) }.map { keyAt[it].toChar() }.sorted().joinToString("")
        assertEquals("ehlo", at2516)
        // Gboard's h: last seen 2536, gone by 2563.
        val h = (0 until 4).first { keyAt[it] == 'h'.code }
        assertTrue(pool.isVisible(h, 2_536L))
        assertFalse(pool.isVisible(h, 2_563L + frame))
    }

    @Test fun nothingDimsAtRestOrOnTheTrackpad() {
        // The space-bar trackpad has no say in label alpha any more: a resting or pressed non-preview key is opaque.
        assertEquals(255, PreviewTiming.labelAlpha(-1f, underPreview = false))
        assertEquals(255, PreviewTiming.labelAlpha(0f, underPreview = true))
    }
}
