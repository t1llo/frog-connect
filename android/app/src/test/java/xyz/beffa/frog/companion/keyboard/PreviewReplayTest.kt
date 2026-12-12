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
 * two frames is what the last frame drew. The rollover replays run the touches through
 * [KeyTouchMachine] itself, whose `downPreview` and `hidePreview` drive the pool as the overlay does.
 *
 * On r18c Gboard showed no rec_typing frame with two bubbles (0 of 158 light, 0 of 151 dark). In
 * rec_rollover (r18c-r21c) it commits a held key and lets go of its press as the next key goes down,
 * draws the newer key's press and bubble in the same frame, and keeps the older bubble beside the
 * newer one until the held key's own lift, never three: two bubbles in 10 / 12 recorded frames on r21c
 * (light / dark, runs of at most 2). At that lift the older bubble goes at once beside a newer letter's
 * bubble, but a word's last letter rolled into a held space (no bubble) stays: gone a median +68 / +60
 * ms after the space's down. Frog does the same: the newer bubble reaches the pool at its down, in the
 * same event as its press, and the older finger's lift releases the kept one at once beside a newer
 * letter's bubble, else lingering.
 */
class PreviewReplayTest {

    /** One touch: its key ([NO_PREVIEW] for keys without a bubble), pointer id, down and up (ms). */
    private class Touch(val key: Char, val pointer: Int, val down: Long, val up: Long?) {
        val previewed get() = key != NO_PREVIEW && key != SPACE
        /** A slide of this finger onto [slideKey] at [slideAt], or none. */
        var slideKey: Char = NO_PREVIEW
        var slideAt = 0L
    }

    /** One bubble as the screen showed it: the touch, its first frame and the first frame without it. */
    private class Seen(val touch: Touch, var slot: Int = -1, var firstFrame: Long = -1L, var gone: Long = -1L)

    /**
     * Runs [touches] at 1 ms steps from 0 to [end]. Frames come every 60 Hz vsync (the first at or
     * after each n * 1000 / 60 ms) except while [busy] says the UI thread misses them. With
     * [viaMachine] the touches go through a [KeyTouchMachine] (one key per character, [SPACE] the
     * space bar), and its output drives the pool; otherwise each touch drives the pool directly.
     */
    private class Replay(
        val touches: List<Touch>,
        val end: Long,
        val busy: (Long) -> Boolean = { false },
        val viaMachine: Boolean = false,
    ) {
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
        /** With [viaMachine], for each bubble still held as a newer key went down: whether it was still up right after. */
        val heldAtNewerDown = ArrayList<Pair<Touch, Boolean>>()
        /** With [viaMachine], when each touch's key was let go (the machine's press off), by touch. */
        val letGoAt = HashMap<Touch, Long>()
        /** With [viaMachine], when each touch's key was pressed (the machine's press on), by touch. */
        val pressedAt = HashMap<Touch, Long>()
        /**
         * With [viaMachine], when each touch's key is drawn at rest again, by touch: let go plus the hold the
         * view keeps ([PreviewTiming.pressHoldMs]; none for a letter with its bubble, none for the space
         * bar let go by a newer key's down: [PreviewTiming.holdsAtNewerDown]).
         */
        val restAt = HashMap<Touch, Long>()
        /** Frames after which the overlay asks for the next vsync (a bubble popping in or lingering loud). */
        val animatingFrames = ArrayList<Long>()
        /** With [viaMachine], what it typed. */
        val typed = StringBuilder()

        private var now = 0L
        /** The touch whose down the machine is handling. */
        private var downTouch: Touch? = null
        private val board = RowKeys(
            touches.map { it.key }.distinct().map { if (it == SPACE) Key(KeyType.SPACE, width = 4f) else Key.char(it.toString()) },
        )
        private val pressedBy = HashMap<Int, Touch>()
        private val machine = KeyTouchMachine(
            board,
            object : RecordingOutput() {
                override fun press(slot: Int, down: Boolean) {
                    if (down) {
                        val touch = downTouch ?: return
                        pressedBy[slot] = touch
                        pressedAt[touch] = now
                    } else {
                        letGo(slot, hold = true)
                    }
                }
                override fun letGoAtNewerDown(slot: Int) =
                    letGo(slot, hold = PreviewTiming.holdsAtNewerDown(board.keyOf(slot).type, pad = false))
                private fun letGo(slot: Int, hold: Boolean) {
                    val touch = pressedBy.remove(slot) ?: return
                    letGoAt[touch] = now
                    val type = board.keyOf(slot).type
                    restAt[touch] = now + if (!hold || type == KeyType.CHAR) 0L else PreviewTiming.pressHoldMs(type, pad = false)
                }
                override fun downPreview(pointer: Int, slot: Int) {
                    val i = pool.show(pointer, now, keyId = board.keyOf(slot).text[0].code, newTouch = true)
                    // Only ever at a down: the touch going down now.
                    val s = seen.first { it.touch === downTouch }
                    owner[i] = s
                    s.slot = i
                }
                override fun hidePreview(pointer: Int, linger: Boolean) {
                    pool.release(pointer, now, linger)
                }
                override fun hideKeptPreview(pointer: Int, linger: Boolean) {
                    pool.release(pointer, now, linger, quiet = true)
                }
                override fun commitKey(slot: Int) {
                    typed.append(board.keyOf(slot).text)
                }
                override fun space() {
                    typed.append(SPACE)
                }
            },
            TouchConfig(density = 1f),
        )

        private fun x(touch: Touch): Float =
            if (touch.key == SPACE) board.x(KeyType.SPACE) else board.x(KeyType.CHAR, touch.key.toString())

        init {
            var nextVsync = 0L
            var n = 0L
            var shown = ""
            for (t in 0L..end) {
                now = t
                if (viaMachine) {
                    // Lifts first, then downs, as the touch script's events come.
                    for (touch in touches) if (touch.up == t) machine.up(touch.pointer, x(touch), RowKeys.Y, t)
                    for (touch in touches) {
                        if (touch.down != t) continue
                        downTouch = touch
                        machine.down(touch.pointer, x(touch), RowKeys.Y, t)
                        downTouch = null
                        for (s in seen) {
                            val held = s.touch !== touch && s.touch.down < t && (s.touch.up ?: Long.MAX_VALUE) > t
                            if (held) heldAtNewerDown += s.touch to (owner[s.slot] === s && pool.isVisible(s.slot, t))
                        }
                    }
                    // The view posts the machine's next deadline (a long-press, a repeat) on its handler.
                    if (machine.nextDeadline() <= t) machine.onTimer(t)
                } else {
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
                }
                if (t >= nextVsync) {
                    n++
                    nextVsync = (n * 1000 + 59) / 60
                    if (!busy(t)) {
                        frames += t
                        val count = pool.drawOrder(t, order)
                        val keys = CharArray(count)
                        val drawn = BooleanArray(4)
                        if ((0 until count).any { pool.isAnimating(order[it], t) }) animatingFrames += t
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

        /** The first frame drawn at or after [t], or -1. */
        fun frameAtOrAfter(t: Long): Long = frames.firstOrNull { it >= t } ?: -1L

        /** The next bubble's first frame after [s]'s, or -1. */
        fun nextFirstFrame(s: Seen): Long =
            seen.filter { it.touch.down > s.touch.down && it.firstFrame >= 0 }.minOfOrNull { it.firstFrame } ?: -1L

        /**
         * What a 30 fps recording whose frames fall at [phase] + k * 1000 / 30 ms sees: the number of
         * bubbles on screen in each of its frames.
         */
        fun recordedCounts(phase: Int): List<Int> {
            val counts = ArrayList<Int>()
            var k = 0
            while (true) {
                val t = phase + k * 1000 / 30
                if (t > end) break
                counts += screen[t].length
                k++
            }
            return counts
        }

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
        ROLLOVER_TEXT.mapIndexed { i, ch ->
            val down = t0 + i * 70L
            Touch(ch, i % 2, down, down + 100)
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

    @Test fun rolloverShowsTwoOnlyWhileAnOlderFingerIsStillDownAndNeverThree() {
        val touches = recRollover(1_000L)
        val replay = Replay(touches, 5_000L, viaMachine = true)
        assertEquals(ROLLOVER_TEXT, replay.typed.toString())
        assertTrue(replay.runsOf(3).isEmpty())
        // Two bubbles only from the newer key's down (its bubble drawn in the first frame after it) to the
        // first frame at or after the older finger's lift (30 ms after that down): one or two 60 Hz
        // frames a pair.
        for ((t, keys) in replay.screen.withIndex()) {
            if (keys.length < 2) continue
            val pair = touches.withIndex().any { (i, older) ->
                val newer = touches.getOrNull(i + 1)
                newer != null && t >= newer.down && t < older.up!! + 17
            }
            assertTrue("$t ms: '$keys'", pair)
        }
        for (run in replay.runsOf(2)) assertTrue("a two-bubble run of $run ms", run <= 34)
        for (s in replay.seen) assertTrue("'${s.touch.key}' at ${s.touch.down} never drawn", s.firstFrame >= 0)
    }

    @Test fun rolloverShowsTwoInAboutAsManyRecordedFramesAsGboard() {
        // Gboard r21c rec_rollover, a 30 fps recording: two bubbles in 10 / 12 frames (light / dark, runs
        // of at most 2), never three, each newer bubble in the frame that first shows its key pressed.
        // The lead's gate: Frog within 3 frames of that, its longest run at most one frame longer, never
        // three. Every recording phase, with the touches at every offset to the 60 Hz vsync. Frog r21c,
        // which held the newer bubble back 12 ms, read 3 / 3 (runs of 1) where this replay predicted a
        // mean of 8.7 (4-12 per phase): the replay reads about 5 frames over the device. Drawn at the down,
        // as now, it gives about 14 (one recorded frame for most of the 16 letter pairs' 30 ms overlaps).
        var frames = 0
        var recordings = 0
        var longest = 0
        for (t0 in 1_000L until 1_017L) {
            val replay = Replay(recRollover(t0), 5_000L, viaMachine = true)
            for (phase in 0 until 34) {
                val counts = replay.recordedCounts(phase)
                assertTrue("t0 $t0 phase $phase: three bubbles", counts.none { it >= 3 })
                var run = 0
                for (c in counts) {
                    run = if (c >= 2) run + 1 else 0
                    longest = maxOf(longest, run)
                }
                val two = counts.count { it >= 2 }
                assertTrue("t0 $t0 phase $phase: $two frames with two", two <= 16)
                frames += two
                recordings++
            }
        }
        assertTrue("two bubbles in $longest recorded frames running", longest <= 3)
        // Gboard's 10 / 12 within the lead's 3 frames either way.
        val mean = frames.toDouble() / recordings
        assertTrue("$mean frames with two on average", mean in 7.0..15.0)
    }

    @Test fun rolloverDrawsEachBubbleInTheFrameThatFirstShowsItsKeyPressed() {
        // Gboard r21c: the newer key's bubble is drawn in the same frame as its pressed face (Frog's 12 ms
        // deferral left 11-14 pairs a recording pressed with no bubble). Every offset to the vsync.
        for (t0 in 1_000L until 1_017L) {
            val replay = Replay(recRollover(t0), 5_000L, viaMachine = true)
            for (s in replay.seen) {
                val pressed = replay.pressedAt.getValue(s.touch)
                assertEquals("t0 $t0 '${s.touch.key}' at ${s.touch.down}", replay.frameAtOrAfter(pressed), s.firstFrame)
            }
        }
    }

    @Test fun rolloverDrawsTheSpaceAtRestInTheFrameThatFirstShowsTheNextLettersBubble() {
        // Gboard r21c and r22c rec_rollover: the held space's fill ends in the frame that first shows the
        // next letter pressed with its bubble (12 of 12 taps, both themes), 30 ms before the space lifts:
        // 2.2 recorded frames a tap. Frog r22c kept the space's 8 ms hold there, so that frame, when drawn
        // within 8 ms of the down, still showed it pressed and its end waited for another redraw: 4.8 /
        // 5.8 frames a tap. Every offset to the vsync, every phase of a 30 fps recording.
        var taps = 0
        var recorded = 0
        for (t0 in 1_000L until 1_017L) {
            val touches = recRollover(t0)
            val replay = Replay(touches, 5_000L, viaMachine = true)
            for ((i, touch) in touches.withIndex()) {
                if (touch.key != SPACE) continue
                val next = touches[i + 1]
                val bubble = replay.seen.first { it.touch === next }
                val rest = replay.restAt.getValue(touch)
                assertEquals("t0 $t0 space at ${touch.down}", next.down, rest)
                assertEquals("t0 $t0 space at ${touch.down}", bubble.firstFrame, replay.frameAtOrAfter(rest))
                // Drawn pressed from the first frame after its down to the one before that frame.
                val from = replay.frameAtOrAfter(replay.pressedAt.getValue(touch))
                for (phase in 0 until 34) {
                    var k = 0
                    while (true) {
                        val t = phase + k * 1000L / 30
                        if (t > 5_000L) break
                        if (t >= from && t < bubble.firstFrame) recorded++
                        k++
                    }
                    taps++
                }
            }
        }
        val mean = recorded.toDouble() / taps
        assertTrue("$mean recorded frames a space tap", mean in 2.2 - 1.0..2.2 + 1.0)
    }

    @Test fun aWordsLastLetterLingeringBesideTheSpaceAsksForNoFrames() {
        // r22c rec_rollover: while a word's last letter lingered beside the held space, Frog drew a frame
        // every vsync though nothing changed (recorded frames with no change, none on r21c), and the next
        // letter's press and bubble, 40 ms after that lift, reached the screen 2-3 frames late. The kept
        // bubble lingers quiet now: from its lift to the next letter's down the overlay asks for no frame.
        // It still goes when the next letter's bubble shows (aWordsLastLetterRolledIntoSpaceEndsAsLateAsGboards).
        for (t0 in 1_000L until 1_017L) {
            val touches = recRollover(t0)
            val replay = Replay(touches, 5_000L, viaMachine = true)
            var words = 0
            for ((i, touch) in touches.withIndex()) {
                if (touches.getOrNull(i + 1)?.key != SPACE || touch.key == SPACE) continue
                val next = touches[i + 2]
                val asked = replay.animatingFrames.filter { it >= touch.up!! && it < next.down }
                assertEquals("t0 $t0 '${touch.key}' lifted at ${touch.up}", emptyList<Long>(), asked)
                words++
            }
            assertEquals(4, words)
        }
    }

    @Test fun rolloverKeepsAHeldKeysBubbleBesideTheNewerOneUntilItsOwnLift() {
        val touches = recRollover(1_000L)
        val replay = Replay(touches, 5_000L, viaMachine = true)
        // Every letter but the last is still held as the next key (a letter or space) goes down: 20 of
        // them, and each keeps its bubble past that down.
        assertEquals(20, replay.heldAtNewerDown.size)
        for ((touch, visible) in replay.heldAtNewerDown) assertTrue("'${touch.key}' at ${touch.down}", visible)
        for ((i, touch) in touches.withIndex()) {
            val next = touches.getOrNull(i + 1) ?: continue
            // Each key, a space too, is typed and let go at the next key's down, not at its own lift.
            assertEquals("'${touch.key}' at ${touch.down}", next.down, replay.letGoAt[touch])
            val s = replay.seen.firstOrNull { it.touch === touch } ?: continue
            if (next.key == SPACE) {
                // A word's last letter: the space has no bubble, so it lingers after its lift until the next
                // word's first bubble replaces it (Gboard r21c: a median +68 / +60 ms after the space's down).
                assertTrue("'${touch.key}' gone at ${s.gone}, the space down at ${next.down}", s.gone - next.down in 60L..100L)
            } else {
                // Beside the newer letter's bubble it goes in the first frame at or after its own lift.
                assertTrue("'${touch.key}' gone at ${s.gone}, its lift ${touch.up}", s.gone - touch.up!! in 0L..16L)
            }
        }
        // The last letter, with nothing newer, lingers after its own lift.
        val last = replay.seen.last()
        assertTrue(last.gone - last.touch.up!! in PreviewTiming.LINGER_MS - 16..PreviewTiming.LINGER_MS + 16)
    }

    @Test fun aWordsLastLetterRolledIntoSpaceEndsAsLateAsGboards() {
        // Gboard r21c rec_rollover: the last letter's bubble ends after the space's down by e +104, k +32
        // (light, median +68) and e +79, k +40 (dark, median +60); the lead's gate is Frog's median within
        // 40 ms. It lingers after its own lift, 30 ms after the space's down, until its 48 ms are up or the
        // next word's first bubble (70 ms after the space's down) replaces it. Every offset to the vsync.
        val ends = ArrayList<Long>()
        for (t0 in 1_000L until 1_017L) {
            val touches = recRollover(t0)
            val replay = Replay(touches, 5_000L, viaMachine = true)
            for ((i, touch) in touches.withIndex()) {
                val space = touches.getOrNull(i + 1)?.takeIf { it.key == SPACE && touch.key != SPACE } ?: continue
                val s = replay.seen.first { it.touch === touch }
                val end = s.gone - space.down
                assertTrue("t0 $t0 '${touch.key}': gone $end ms after the space's down", end in 60L..100L)
                ends += end
            }
        }
        ends.sort()
        val median = ends[ends.size / 2]
        assertTrue("median $median ms after the space's down", median in 68L - 40L..68L + 40L && median in 60L - 40L..60L + 40L)
    }

    @Test fun aKeptBubbleNeverOutlastsANewerOneWhoseFingerLiftedFirst() {
        // "a" held from 1000 to 1100; "b" tapped meanwhile (1050-1080) types "a" at its down and lifts
        // first. "b" lingers after its lift; "a", lifted while that bubble is still up, goes at once
        // instead of staying alone on screen after it.
        val a = Touch('a', 0, 1_000, 1_100)
        val b = Touch('b', 1, 1_050, 1_080)
        val replay = Replay(listOf(a, b), 1_400L, viaMachine = true)
        assertEquals("ab", replay.typed.toString())
        val (sa, sb) = replay.seen
        assertTrue("'b' drawn at ${sb.firstFrame}", sb.firstFrame >= b.down && sb.firstFrame - b.down < 17)
        assertTrue("'a' gone at ${sa.gone}, 'b' at ${sb.gone}", sa.gone <= sb.gone)
        assertTrue(sa.gone - a.up!! in 0L..16L)
        // With "b"'s bubble gone by the time "a" lifts, "a" lingers as any lifted key does.
        val late = Touch('a', 0, 1_000, 1_250)
        val alone = Replay(listOf(late, b), 1_500L, viaMachine = true).seen.first()
        assertTrue(alone.gone - 1_250 in PreviewTiming.LINGER_MS..PreviewTiming.LINGER_MS + 16)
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
        /** The space bar's touches in the machine replays (no bubble). */
        const val SPACE = ' '
        /** touchscript.py's rec_rollover text. */
        const val ROLLOVER_TEXT = "the quick brown fox jumps"
        /** touchscript.py's TYPING_WORDS, TAP_GAP_MS and TAP_DOWN_MS. */
        const val TYPING_WORDS = "hello how are you teh helo"
        const val TAP_GAP_MS = 100L
        const val TAP_DOWN_MS = 40L
    }
}
