package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays the uinput touch timelines of the r18c captures (`tools/touchscript.py`) through
 * [PreviewTiming.Pool] at 1 ms steps, drawing at 60 Hz frame boundaries as the overlay does. A
 * key's bubble reaches the pool at its down, as in the app (KeyTouchMachine's down -> `downPreview`
 * -> `KeyOverlay.showPreview` -> [PreviewTiming.Pool.show] and an invalidate; nothing waits), and is
 * first drawn in the next frame; its lift reaches the pool at its up. What the screen shows between
 * two frames is what the last frame drew.
 *
 * On r18c Gboard showed no rec_typing frame with two bubbles (0 of 158 light, 0 of 151 dark) and in
 * rec_rollover two only while two keys were held, one recorded frame at a time, never three. Frog
 * shows two for the whole 30 ms overlap of two held keys, one or two 60 Hz frames (at most 34 ms),
 * which a 30 fps recording sees in about one frame per overlap.
 */
class PreviewReplayTest {

    /** One touch: its key ([NO_PREVIEW] for keys without a bubble), pointer id, down and up (ms). */
    private class Touch(val key: Char, val pointer: Int, val down: Long, val up: Long?) {
        val previewed get() = key != NO_PREVIEW
        /** A slide of this finger onto [slideKey] at [slideAt], or none. */
        var slideKey: Char = NO_PREVIEW
        var slideAt = 0L
    }

    /** One bubble as the screen showed it: the touch, its first frame and the first frame without it. */
    private class Seen(val touch: Touch, var slot: Int = -1, var firstFrame: Long = -1L, var gone: Long = -1L)

    /**
     * Runs [touches] at 1 ms steps from 0 to [end]. Frames come every 60 Hz vsync (the first at or
     * after each n * 1000 / 60 ms) except while [busy] says the UI thread misses them.
     */
    private class Replay(val touches: List<Touch>, val end: Long, val busy: (Long) -> Boolean = { false }) {
        val pool = PreviewTiming.Pool(4)
        private val order = IntArray(4)
        /** Per ms, the keys on screen (as the last frame drew them), sorted. */
        val screen = Array(end.toInt() + 1) { "" }
        val seen = touches.filter { it.previewed }.map { Seen(it) }
        /** Which bubble owns each pool slot right now. */
        private val owner = arrayOfNulls<Seen>(4)
        /** Frames actually drawn. */
        val frames = ArrayList<Long>()
        /** For each touch whose lift had a newer bubble held: whether its bubble was still up right after. */
        val liftedBesideNewer = ArrayList<Pair<Touch, Boolean>>()

        init {
            var nextVsync = 0L
            var n = 0L
            var shown = ""
            for (t in 0L..end) {
                // Lifts first, then slides, then bubbles that reach the pool now.
                for (s in seen) {
                    val up = s.touch.up ?: continue
                    if (up != t || s.slot < 0) continue
                    val newerHeld = seen.any { o ->
                        o !== s && o.touch.down > s.touch.down && o.slot >= 0 && o.touch.down <= t &&
                            (o.touch.up ?: Long.MAX_VALUE) > t
                    }
                    pool.release(s.touch.pointer, t, linger = true)
                    if (newerHeld) liftedBesideNewer += s.touch to pool.isVisible(s.slot, t)
                }
                for (s in seen) {
                    if (s.touch.slideKey != NO_PREVIEW && s.touch.slideAt == t) {
                        val slot = pool.show(s.touch.pointer, t, keyId = s.touch.slideKey.code)
                        assertEquals("a slide moves the finger's own bubble", s.slot, slot)
                    }
                }
                for (s in seen) {
                    if (s.touch.down != t) continue
                    val slot = pool.show(s.touch.pointer, t, keyId = s.touch.key.code, newTouch = true)
                    owner[slot] = s
                    s.slot = slot
                }
                if (t >= nextVsync) {
                    n++
                    nextVsync = (n * 1000 + 59) / 60
                    if (!busy(t)) {
                        frames += t
                        val count = pool.drawOrder(t, order)
                        val keys = CharArray(count)
                        val drawn = BooleanArray(4)
                        for (k in 0 until count) {
                            val i = order[k]
                            drawn[i] = true
                            val s = owner[i]!!
                            if (s.firstFrame < 0) s.firstFrame = t
                            keys[k] = s.touch.slideKey.takeIf { it != NO_PREVIEW && t >= s.touch.slideAt } ?: s.touch.key
                        }
                        for (s in seen) {
                            // Taken back by a later touch of the same key, or no longer drawn: gone now.
                            val ownsSlot = s.slot >= 0 && owner[s.slot] === s
                            if (s.firstFrame >= 0 && s.gone < 0 && (!ownsSlot || !drawn[s.slot])) s.gone = t
                        }
                        keys.sort()
                        shown = String(keys)
                    }
                }
                screen[t.toInt()] = shown
            }
        }

        /** The next bubble's first frame after [s]'s, or -1. */
        fun nextFirstFrame(s: Seen): Long =
            seen.filter { it.touch.down > s.touch.down && it.firstFrame >= 0 }.minOfOrNull { it.firstFrame } ?: -1L

        /** Every run of ms with at least [count] bubbles on screen, as its length. */
        fun runsOf(count: Int): List<Int> {
            val runs = ArrayList<Int>()
            var run = 0
            for (keys in screen) {
                if (keys.length >= count) run++ else if (run > 0) { runs += run; run = 0 }
            }
            if (run > 0) runs += run
            return runs
        }
    }

    // region timelines (tools/touchscript.py)

    /**
     * rec_typing: each word with its trailing space as taps 100 ms apart (40 ms down), 250 ms from a
     * word's last lift to the next word; 600 ms more, Delete x4 at 120 ms, 520 ms, "world". Pointer
     * id 0 throughout, as Android reuses it for every tap.
     */
    private fun recTyping(t0: Long): List<Touch> {
        val touches = ArrayList<Touch>()
        var t = t0
        var end = t0
        fun taps(keys: List<Char>, from: Long, gap: Long) {
            keys.forEachIndexed { i, k ->
                val down = from + i * gap
                touches += Touch(k, 0, down, down + TAP_DOWN_MS)
                end = down + TAP_DOWN_MS
            }
        }
        for (w in Regex("""\S+\s*|\s+""").findAll(TYPING_WORDS).map { it.value }) {
            taps(w.map { if (it == ' ') NO_PREVIEW else it }, t, TAP_GAP_MS)
            t = end + 250
        }
        taps(List(4) { NO_PREVIEW }, end + 250 + 600, 120)
        taps("world".toList(), end + 520, TAP_GAP_MS)
        return touches
    }

    /** rec_rollover: a key every 70 ms, each held 100 ms (neighbours overlap 30 ms), pointers 0 and 1 in turn. */
    private fun recRollover(t0: Long): List<Touch> =
        "the quick brown fox jumps".mapIndexed { i, ch ->
            val down = t0 + i * 70L
            Touch(if (ch == ' ') NO_PREVIEW else ch, i % 2, down, down + 100)
        }

    // endregion

    @Test fun typingNeverShowsTwoBubbles() {
        val replay = Replay(recTyping(1_000L), 8_000L)
        replay.screen.forEachIndexed { t, keys -> assertTrue("$t ms: '$keys'", keys.length <= 1) }
        assertEquals(26, replay.seen.size)
        for (s in replay.seen) assertTrue("'${s.touch.key}' at ${s.touch.down} never drawn", s.firstFrame >= 0)
    }

    @Test fun typingLingersItsTimeAfterEachLift() {
        val replay = Replay(recTyping(1_000L), 8_000L)
        val linger = PreviewTiming.LINGER_MS
        for (s in replay.seen) {
            val up = s.touch.up!!
            assertTrue("'${s.touch.key}' at ${s.touch.down} still up", s.gone > 0)
            val onScreen = s.gone - up
            // 48 ms after the lift (the frame at or after it), or until the next bubble is first drawn.
            val inTime = onScreen in linger - 16..linger + 16
            assertTrue("'${s.touch.key}' at ${s.touch.down}: gone ${onScreen} ms after its lift", inTime || s.gone == replay.nextFirstFrame(s))
        }
    }

    @Test fun rolloverNeverShowsThreeAndTwoOnlyWhileTwoKeysAreHeld() {
        val replay = Replay(recRollover(1_000L), 5_000L)
        assertTrue(replay.runsOf(3).isEmpty())
        // Two bubbles once per pair of letters held together (16), each for that pair's 30 ms overlap
        // as the 60 Hz frames round it: one or two vsyncs, never more (at 30 fps about one recorded frame).
        val pairs = replay.runsOf(2)
        assertEquals(16, pairs.size)
        for (run in pairs) assertTrue("two bubbles for $run ms", run <= 34)
        for (s in replay.seen) assertTrue("'${s.touch.key}' at ${s.touch.down} never drawn", s.firstFrame >= 0)
    }

    @Test fun rolloverRemovesALiftedKeyBesideANewerHeldOneAtItsLift() {
        val replay = Replay(recRollover(1_000L), 5_000L)
        // Every letter followed by a letter lifts while that newer one is held: 16 of them.
        assertEquals(16, replay.liftedBesideNewer.size)
        for ((touch, visible) in replay.liftedBesideNewer) assertFalse("'${touch.key}' at ${touch.down}", visible)
        for (s in replay.seen) {
            val lifted = replay.liftedBesideNewer.any { it.first === s.touch }
            // Gone in the first frame at or after its lift.
            if (lifted) assertTrue("'${s.touch.key}' gone at ${s.gone}, lifted ${s.touch.up}", s.gone - s.touch.up!! in 0L..16L)
        }
    }

    @Test fun aKeyPressedAgainWhileItsBubbleLingersKeepsOneBubbleOnScreen() {
        // "ll" faster than the linger: the second "l" takes the first one's bubble back, so the screen
        // shows one "l" throughout, then it lingers after the second lift.
        val touches = listOf(Touch('l', 0, 1_000, 1_040), Touch('l', 0, 1_070, 1_110))
        val replay = Replay(touches, 1_400L)
        val (first, second) = replay.seen
        assertEquals(first.slot, second.slot)
        val from = first.firstFrame.toInt()
        val to = (1_110 + PreviewTiming.LINGER_MS).toInt()
        for (t in from until to) assertEquals("$t ms", "l", replay.screen[t])
        assertTrue(second.gone - 1_110 in PreviewTiming.LINGER_MS..PreviewTiming.LINGER_MS + 16)
    }

    @Test fun aFingerSlidingToANeighbourMovesItsBubble() {
        // "o" held, slides to "i" at 1060, lifts at 1100; another finger's "p" tap lingers beside it.
        val o = Touch('o', 0, 1_000, 1_100).apply { slideKey = 'i'; slideAt = 1_060 }
        val p = Touch('p', 1, 1_020, 1_050)
        val replay = Replay(listOf(o, p), 1_400L)
        // "p" lifts with only the older "o" held: it lingers, and the slide removes nothing.
        assertTrue(replay.liftedBesideNewer.isEmpty())
        assertEquals("ip", replay.screen[1_080])
        assertEquals("i", replay.screen[1_120])
        val slid = replay.seen.first { it.touch === o }
        assertTrue(slid.gone - 1_100 in PreviewTiming.LINGER_MS..PreviewTiming.LINGER_MS + 16)
    }

    @Test fun aLostLiftHandsTheScreenToTheNewTouchWithoutABlankFrame() {
        // "o" never lifts (its up lost); "r" goes down under the same pointer id 0. The "o" bubble goes
        // in the frame "r" first draws, and "r"'s own lift releases "r".
        val o = Touch('o', 0, 1_000, null)
        val r = Touch('r', 0, 1_100, 1_140)
        val replay = Replay(listOf(o, r), 1_400L)
        val (so, sr) = replay.seen
        assertEquals(sr.firstFrame, so.gone)
        for (t in so.firstFrame.toInt() until sr.gone.toInt()) assertEquals("$t ms", 1, replay.screen[t].length)
        assertTrue(sr.gone - 1_140 in PreviewTiming.LINGER_MS..PreviewTiming.LINGER_MS + 16)
    }

    @Test fun aLateFirstFrameStillShowsTheBubbleItsMinimumTime() {
        // The UI thread misses every frame from 1000 to 1100: the "o" tap (up at 1040) is first drawn
        // at the first frame after that, after its linger has run out, and still stays MIN_ON_SCREEN_MS.
        val o = Touch('o', 0, 1_000, 1_040)
        val busy = { t: Long -> t in 1_000L..1_100L }
        val replay = Replay(listOf(o), 1_400L, busy)
        val s = replay.seen.single()
        assertTrue(s.firstFrame > 1_040 + PreviewTiming.LINGER_MS)
        assertTrue(s.gone - s.firstFrame in PreviewTiming.MIN_ON_SCREEN_MS..PreviewTiming.MIN_ON_SCREEN_MS + 16)
        // A newer key's bubble overrides the minimum: it goes down after "o"'s late first frame
        // (1117) and replaces "o" in its own first frame, before MIN_ON_SCREEN_MS has run.
        val r = Touch('r', 0, 1_120, 1_160)
        val again = Replay(listOf(o, r), 1_400L, busy)
        val (so, sr) = again.seen
        assertTrue("'o' drawn before 'r' goes down", so.firstFrame in 0L until r.down)
        assertTrue(sr.firstFrame - so.firstFrame < PreviewTiming.MIN_ON_SCREEN_MS)
        assertEquals(sr.firstFrame, so.gone)
    }

    private companion object {
        const val NO_PREVIEW = '\u0000'
        /** touchscript.py's TYPING_WORDS, TAP_GAP_MS and TAP_DOWN_MS. */
        const val TYPING_WORDS = "hello how are you teh helo"
        const val TAP_GAP_MS = 100L
        const val TAP_DOWN_MS = 40L
    }
}
