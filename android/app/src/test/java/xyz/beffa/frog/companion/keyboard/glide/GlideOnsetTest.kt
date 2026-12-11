package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideInput
import xyz.beffa.frog.companion.keyboard.GlideStroke
import xyz.beffa.frog.companion.keyboard.GlideTrail
import xyz.beffa.frog.companion.keyboard.ShiftState

/**
 * The frame a glide's first live word shows in, against Gboard's r10 rec_glide: the strip keeps what it
 * showed before the stroke (the clip chip; the last glide's alternatives) through the empty frame of
 * recognition and through the frame the ribbon first draws in, and the first live word shows from the
 * frame after (stroke 1 light #8 0.889 s ribbon with the chip, #9 0.919 'https'; stroke 2 #68 2.787
 * ribbon with 'helo | hug | help', #69 2.815 'we'). r10 Frog had the ribbon and 'he' in one frame.
 *
 * Replayed on a virtual clock as the device runs it: [GlideInput] fed touch samples every 8 ms, the trail
 * as [GlideTrail] draws it ([TrailPoints.beginFrame], [TrailPoints.drawFrame], the first-frame report
 * from inside the draw), each live update decoded [Rig.decodeMs] later on the "worker", the service's
 * glide functions with [GlideLiveOnset] in between, and the strip rebuilt the way FrogKeyboardService
 * does it (refreshStrip on the next frame's callbacks, refreshStripNow in this one). Each frame runs its
 * callbacks (the onset's, then the strip's), then draws the trail; what it shows is recorded.
 *
 * A worker result is dropped once a newer one has been handed over or [GlideLiveOnset.Host.wordNow] has
 * decoded the newest stroke on the main thread ([GlideLiveRequests], as GlideEngine); [Rig.decodeMs] longer than the
 * trail's hold stands for a first decode whose post sits behind the frame after the ribbon's first.
 */
class GlideOnsetTest {
    private val kb = GlideTestKit.keyboard()

    private fun cx(c: Char) = kb.centerX[kb.indexOf(c)]
    private fun cy(c: Char) = kb.centerY[kb.indexOf(c)]

    /** One drawn frame: when, what the strip showed, whether the current stroke's trail drew in it. */
    private data class Frame(val time: Long, val strip: String, val ribbon: Boolean)

    /**
     * [trailOn]: the "show gesture trail" setting ([GlideInput.showTrail]); [overlay]: the view has an
     * overlay to draw the trail in (KeyboardView's GlideHost.glideTrail). The ribbon draws with both.
     */
    private inner class Rig(
        private val frameMs: Double,
        private val trailOn: Boolean = true,
        private val overlay: Boolean = true,
    ) : GlideInput.Host, GlideInput.Listener, GlideLiveOnset.Host {
        private val drawsTrail = trailOn && overlay
        var decodeMs = 5L
        /** Frames from the end of each hold on that draw nothing ([GlideTrail.draw]'s early return). */
        var blankFrames = 0
        private var blankLeft = 0
        var now = 0L
        private var frameIndex = 1L

        /** What the strip shows without a live word, and the live word ([FrogKeyboardService.glideLive]). */
        var base = CLIP
        var live: String? = null
        /** What the strip draws. */
        var drawn = CLIP
        private var rebuild = false
        private var onsetFrame = false
        private var capAt = NONE
        val frames = ArrayList<Frame>()
        /** Live words the onset handed to the strip, with when. */
        val shown = ArrayList<Pair<Long, String>>()
        /** When the glide became input (toolbar, Undo chip): the stroke's first live word. */
        val inputAt = ArrayList<Long>()
        /** Decoded live words as they came back from the worker. */
        val decoded = ArrayList<Pair<Long, String>>()
        var startedAt = NONE
        var shownAt = NONE
        val frameRequests: Boolean get() = onsetFrame
        val capRequest: Long get() = capAt

        private val points = TrailPoints(GlideTrail.CAPACITY)
        private var trailStarted = false
        private var strokeFrom = 0L
        private val samples = ArrayList<FloatArray>()
        private val sampleTimes = ArrayList<Long>()
        /** Worker results on their way back: when they land, the word, their request's number. */
        private val deliveries = ArrayList<Triple<Long, String, Int>>()
        /** The live requests, kept as GlideEngine keeps them. */
        private val requests = GlideLiveRequests<String>()
        /** When the current stroke's live updates were sent. */
        private val updateTimes = ArrayList<Long>()
        /** Words [wordNow] decoded on the main thread, with when. */
        val decodedNow = ArrayList<Pair<Long, String>>()
        private var updates = 0
        private var stroke = 0
        private val timer = GlideTestKit.GlideTimer()
        val input = GlideInput(this).also {
            it.listener = this
            it.enabled = true
            it.showTrail = trailOn
        }
        val onset = GlideLiveOnset(this)

        // GlideInput.Host: KeyboardView.
        override val shift = ShiftState.OFF
        override fun glideKeyboard(): GlideKeyboard = kb
        override fun onGlideStarted(pointerId: Int) = Unit
        override fun onGlideShown(pointerId: Int) {
            // GlideInput.show: the trail starts with the whole path so far.
            if (!drawsTrail) return
            points.start()
            trailStarted = true
            for (i in samples.indices) points.add(samples[i][0], samples[i][1], sampleTimes[i], 3f, 9f)
        }
        override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
        override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) = Unit
        override fun glideTrail(offset: FloatArray): GlideTrail? = null
        override fun invalidateTrail() = Unit

        // GlideInput.Listener: FrogKeyboardService's glide functions.
        override fun onGlideStart() {
            startedAt = now
            live = null
            requests.cancel()
            onset.end()
        }
        override fun onGlideShown() {
            shownAt = now
            onset.shown(now)
        }
        override fun onGlideTrailFirstFrame() = onset.trailFirstFrame()
        override fun onGlideUpdate(stroke: GlideStroke) {
            updates++
            val word = "s${this.stroke}w$updates"
            updateTimes.add(now)
            deliveries.add(Triple(now + decodeMs, word, requests.request(word)))
        }
        override fun onGlideCancel() {
            onset.end()
            requests.cancel()
            if (live != null) {
                live = null
                rebuild = true
            }
        }
        override fun onGlideEnd(stroke: GlideStroke): Boolean {
            onset.end()
            requests.cancel()
            live = null
            base = "after stroke ${this.stroke}"
            rebuild = true
            return true
        }

        // GlideLiveOnset.Host: Choreographer, the main handler and showGlideLive.
        override fun postFrame() {
            onsetFrame = true
        }
        override fun cancelFrame() {
            onsetFrame = false
        }
        override fun postCap(time: Long) {
            capAt = time
        }
        override fun cancelCap() {
            capAt = NONE
        }
        override fun showLive(word: String, thisFrame: Boolean) {
            if (live == word) return
            if (live == null) inputAt.add(now)
            live = word
            shown.add(now to word)
            if (thisFrame) drawn = live ?: base else rebuild = true
        }
        override fun wordNow(): String? {
            // GlideEngine.takePendingLive and decodeLiveNow: the newest stroke decoded here, every result before it dropped.
            val word = requests.takeNow() ?: return null
            decodedNow.add(now to word)
            return word
        }

        private fun nextFrameAt(): Long = Math.round(frameIndex * frameMs)

        /**
         * Runs everything due before a touch event at [t]: frames before it (one at [t] itself comes after
         * the event, which is dispatched first in that frame), decodes, the cap and GlideInput's timer up
         * to and including [t]; [inclusive] also runs a frame at [t].
         */
        fun advanceTo(t: Long, inclusive: Boolean = false) {
            while (true) {
                val f = nextFrameAt()
                val d = deliveries.minOfOrNull { it.first } ?: NONE_LATE
                val c = if (capAt == NONE) NONE_LATE else capAt
                val g = if (timer.at == GlideInput.NO_TIMER) NONE_LATE else timer.at
                val other = minOf(d, c, g)
                if (other <= t && other <= f) {
                    now = other
                    when (other) {
                        d -> {
                            val delivery = deliveries.first { it.first == d }
                            deliveries.remove(delivery)
                            // GlideEngine drops a result a newer one (or decodeLiveNow) overtook.
                            if (!requests.deliver(delivery.third)) continue
                            decoded.add(delivery.first to delivery.second)
                            // FrogKeyboardService drops a decode whose glide has ended.
                            if (input.isGliding) onset.word(delivery.second)
                        }
                        c -> {
                            capAt = NONE
                            onset.cap()
                        }
                        else -> timer.runUntil(input, now)
                    }
                    continue
                }
                if (f < t || inclusive && f == t) {
                    frame(f)
                    continue
                }
                break
            }
            now = t
        }

        private fun frame(f: Long) {
            now = f
            frameIndex++
            // Animation callbacks: the onset's next-frame callback, then the strip's coalesced rebuild.
            if (onsetFrame) {
                onsetFrame = false
                onset.frame()
            }
            if (rebuild) {
                rebuild = false
                drawn = live ?: base
            }
            // Traversal: the overlay draws the trail (GlideTrail.draw), reporting its first drawn frame after.
            var ribbon = false
            if (trailStarted) {
                if (points.beginFrame(f)) blankLeft = blankFrames
                if (blankLeft > 0) {
                    // Nothing to draw: GlideTrail.draw marks the frame shown and returns early.
                    blankLeft--
                    points.markShown()
                } else {
                    points.forEachPiece { _, _, _, _, time -> if (time >= strokeFrom && TrailPoints.widthAt(f - time, 36f) > 0f) ribbon = true }
                    points.drawFrame(f, 36f, 1f) { _, _, _, _, _, _ -> }
                    if (points.takeFirstDrawn()) input.onTrailFirstFrame()
                }
            }
            frames.add(Frame(f, drawn, ribbon))
        }

        fun down(c: Char, t: Long) = down(cx(c), cy(c), t)

        fun down(x: Float, y: Float, t: Long) {
            advanceTo(t)
            stroke++
            updates = 0
            updateTimes.clear()
            startedAt = NONE
            shownAt = NONE
            strokeFrom = t
            samples.clear()
            sampleTimes.clear()
            samples.add(floatArrayOf(x, y))
            sampleTimes.add(t)
            input.down(1, x, y, t, letterKey = true)
        }

        fun move(x: Float, y: Float, t: Long) {
            advanceTo(t)
            samples.add(floatArrayOf(x, y))
            sampleTimes.add(t)
            val wasShown = input.isShown
            if (input.startMove(1, blocked = false)) {
                input.sample(x, y, t)
                input.finishMove(t)
            }
            if (wasShown && drawsTrail) points.add(x, y, t, 3f, 9f)
        }

        /** Slides from key [a] to key [b] over [ms], a sample every 8 ms; returns the last sample's time. */
        fun slide(a: Char, b: Char, start: Long, ms: Long): Long = slide(cx(a), cy(a), cx(b), cy(b), start, ms)

        fun slide(x0: Float, y0: Float, x1: Float, y1: Float, start: Long, ms: Long): Long {
            var t = start
            while (t < start + ms) {
                t += 8
                val f = ((t - start).toFloat() / ms).coerceAtMost(1f)
                move(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, t)
            }
            return t
        }

        fun up(c: Char, t: Long): Boolean = up(cx(c), cy(c), t)

        fun up(x: Float, y: Float, t: Long): Boolean {
            advanceTo(t)
            val wasShown = input.isShown
            val typed = input.up(1, x, y, t)
            if (wasShown && drawsTrail) if (typed) points.finish(9f) else points.dropStroke()
            return typed
        }

        /** Live updates the current stroke had sent by [time]. */
        fun updatesBy(time: Long): Int = updateTimes.count { it <= time }

        /** The first frame since [from] in which the stroke's trail drew. */
        fun firstRibbon(from: Long): Int = frames.indexOfFirst { it.time >= from && it.ribbon }
    }

    /** Glides 'hello' from [start]; returns the lift's time. */
    private fun Rig.hello(start: Long): Long {
        down('h', start)
        var t = slide('h', 'e', start, 96)
        t = slide('e', 'l', t, 120)
        t = slide('l', 'o', t, 64)
        assertTrue(up('o', t + 8))
        return t + 8
    }

    /** The frame of recognition, the first ribbon frame and the frame after, checked against Gboard's rule. */
    private fun assertOnset(r: Rig, before: String, from: Long) {
        val i = r.firstRibbon(from)
        assertTrue("no ribbon", i > 0)
        val ribbon = r.frames[i]
        // The trail's hold: nothing of the stroke in the frame of recognition (the first after the glide
        // shows, GlideInput.ONSET_MIN_MS after the touch-down at the soonest) and those within 25 ms of it.
        assertTrue(r.shownAt >= r.startedAt && r.shownAt >= from + GlideInput.ONSET_MIN_MS)
        val recognition = r.frames.first { it.time >= r.shownAt }
        assertEquals(r.frames.first { it.time >= recognition.time + TrailPoints.RECOGNITION_EMPTY_MS }, ribbon)
        // The first decode was back long before (5 ms after the show), held for the ribbon.
        val firstDecode = r.decoded.first { it.first >= r.startedAt }
        assertEquals(r.shownAt + r.decodeMs, firstDecode.first)
        assertTrue(firstDecode.first < ribbon.time)
        // The old strip through the hold and the ribbon's first frame...
        for (f in r.frames.filter { it.time >= from && it.time <= ribbon.time }) assertEquals("at ${f.time}", before, f.strip)
        // ...and the newest live word from the very next frame.
        val next = r.frames[i + 1]
        val newest = r.decoded.last { it.first <= next.time }.second
        assertEquals("frame after the first ribbon at ${ribbon.time}", newest, next.strip)
        assertEquals(next.time, r.shown.first { it.first >= from }.first)
        assertEquals(next.time, r.inputAt.first { it >= from })
    }

    @Test fun theStripKeepsTheClipChipThroughTheFirstRibbonFrameAt60Hz() {
        val r = Rig(1000.0 / 60)
        val lift = r.hello(1_000L)
        r.advanceTo(lift + 300, inclusive = true)
        assertOnset(r, CLIP, 1_000L)
        // Words go on showing as they come (the next decode a frame after it was asked for).
        assertTrue(r.shown.size > 1)
        assertEquals("after stroke 1", r.frames.last().strip)
    }

    @Test fun theStripKeepsTheClipChipThroughTheFirstRibbonFrameAt120Hz() {
        val r = Rig(1000.0 / 120)
        val lift = r.hello(1_000L)
        r.advanceTo(lift + 300, inclusive = true)
        assertOnset(r, CLIP, 1_000L)
    }

    @Test fun everyRecognitionPhaseAgainstTheFrameClockKeepsTheRule() {
        // Recognition anywhere between two frames, at 60 and 120 Hz, and decodes up to 20 ms slow.
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) for (start in 1_000L until 1_017L) for (decodeMs in longArrayOf(1, 5, 12, 20)) {
            val r = Rig(frameMs)
            r.decodeMs = decodeMs
            val lift = r.hello(start)
            r.advanceTo(lift + 200, inclusive = true)
            val i = r.firstRibbon(start)
            val label = "frame $frameMs start $start decode $decodeMs"
            assertEquals(label, CLIP, r.frames[i].strip)
            assertTrue(label, r.frames[i + 1].strip.startsWith("s1w"))
            assertTrue(label, r.frames.subList(0, i + 1).all { it.strip == CLIP })
        }
    }

    /**
     * r20: rec_glide's uinput strokes ([GlideTestKit.uinputGlide]: 'hello' down at 1 000 ms, 'world' at
     * 2 407, a sample every 7-8 ms, both recognised 29 ms after the touch-down) replayed at 60 Hz, the
     * touch-down at every phase, counted as recording_metrics counts it: from the frame the key preview
     * first shows in (the first after the touch-down) to the stroke's first ribbon frame. The glide shows
     * [GlideInput.ONSET_MIN_MS] after the touch-down, the next frame is the frame of recognition and the
     * trail's hold ([TrailPoints.RECOGNITION_EMPTY_MS]) skips one more, so replayed the onset is the floor
     * plus 33 or 34 ms on both strokes (67 at round 19's 34 ms floor).
     *
     * On the device the strokes differ after that: r19c Frog was 83 and 63 light, 81 and 54 dark, 16 and
     * 14 ms over the replay on 'hello', 4 and 13 under on 'world' ([GlideTimingReference.GboardUinputOnset]).
     * Taking those offsets as they were, per stroke and theme, the floor must put 'hello' within a frame
     * (the metric's 17 ms gate) of Gboard's in both themes (a later floor, 65 ms, would put it about 113
     * against Gboard's 86 and 81) and 'world' in light; dark 'world' (99 on Gboard) stays short until the
     * cause of the second stroke's earlier ribbon on the device is found, as no floor reaches it without
     * taking 'hello' past the gate.
     */
    @Test fun theUinputStrokesFirstRibbonComesWithinGboardsTouchToTrailPerStroke() {
        val ref = GlideTimingReference.GboardUinputOnset
        val replayed = HashMap<String, ArrayList<Long>>()
        for (phase in 0 until 17) {
            val r = Rig(1000.0 / 60)
            for ((word, down) in listOf("hello" to 1_000L, "world" to 2_407L)) {
                val stroke = GlideTestKit.uinputGlide(word, t0 = down + phase)
                val s = stroke.samples
                r.down(s.xs[0], s.ys[0], s.ts[0])
                for (i in 1 until s.size) r.move(s.xs[i], s.ys[i], s.ts[i])
                assertTrue(r.up(s.xs.last(), s.ys.last(), stroke.liftAt))
                r.advanceTo(stroke.liftAt + 100, inclusive = true)
                assertEquals("$word phase $phase", s.ts[0] + GlideInput.ONSET_MIN_MS, r.shownAt)
                val preview = r.frames.first { it.time >= s.ts[0] }.time
                replayed.getOrPut(word) { ArrayList() }.add(r.frames[r.firstRibbon(s.ts[0])].time - preview)
            }
        }
        println("uinput touch (preview frame) -> first ribbon at 60 Hz: $replayed")
        // Replayed, both strokes alike: the floor plus the frame of recognition and the hold.
        for ((word, onsets) in replayed) for (o in onsets) assertTrue("$word: $o", o - GlideInput.ONSET_MIN_MS in 33L..34L)
        val r19Replayed = GlideTimingReference.GboardUinputOnset.FROG_R19C_FLOOR + 33
        val shift = GlideInput.ONSET_MIN_MS - GlideTimingReference.GboardUinputOnset.FROG_R19C_FLOOR
        fun predicted(frog: Int) = frog + shift
        val gaps = ArrayList<String>()
        for ((theme, frog, gboard) in listOf(Triple("light", ref.FROG_R19C_LIGHT, ref.R19C_LIGHT), Triple("dark", ref.FROG_R19C_DARK, ref.R19C_DARK))) {
            for ((i, word) in listOf("hello", "world").withIndex()) {
                val p = predicted(frog[i])
                gaps.add("$word $theme: ${frog[i] - r19Replayed} ms off the replay, about $p ms against Gboard's ${gboard[i]}")
                val within = kotlin.math.abs(p - gboard[i]) <= ref.GATE_MS
                if (word == "hello" || theme == "light") assertTrue(gaps.last(), within)
            }
        }
        println("device onset at a ${GlideInput.ONSET_MIN_MS} ms floor, from r19c's: $gaps")
    }

    /** The update number of a Rig word ("s2w7" -> 7). */
    private fun updateOf(word: String): Int = word.substringAfter('w').toInt()

    /**
     * Words after the stroke's first come in update order: a worker result older than the word on the
     * strip (one [GlideLiveOnset.Host.wordNow] decoded) never replaces it.
     */
    private fun assertNoOlderWordAfter(r: Rig, label: String, from: Long) {
        val words = r.shown.filter { it.first >= from }.map { updateOf(it.second) }
        assertEquals(label, words.sorted().distinct(), words)
    }

    @Test fun aFirstDecodeNotBackByTheFrameAfterTheRibbonsFirstIsDecodedThenAndShowsInIt() {
        // r12 light stroke 2: the worker's first result posted behind the frame after the ribbon's first,
        // and the old strip held a second frame. Decodes slower than the trail's hold stand for that.
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) for (start in 1_000L until 1_017L) for (decodeMs in longArrayOf(70, 90, 120)) {
            val r = Rig(frameMs)
            r.decodeMs = decodeMs
            val lift = r.hello(start)
            r.advanceTo(lift + 300, inclusive = true)
            val label = "frame $frameMs start $start decode $decodeMs"
            val i = r.firstRibbon(start)
            assertTrue(label, r.frames.subList(0, i + 1).all { it.strip == CLIP })
            // Nothing came back from the worker by the next frame: the newest update, decoded at its start.
            val next = r.frames[i + 1]
            assertTrue(label, r.decoded.none { it.first <= next.time })
            assertEquals(label, listOf(next.time to "s1w${r.updatesBy(next.time)}"), r.decodedNow)
            assertEquals(label, r.decodedNow.single().second, next.strip)
            assertEquals(label, listOf(next.time), r.inputAt)
            assertNoOlderWordAfter(r, label, start)
            assertEquals(label, "after stroke 1", r.frames.last().strip)
        }
    }

    @Test fun aSecondStrokeWithItsFirstDecodeLateShowsItsWordInTheFrameAfterTheRibbonsFirst() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) for (decodeMs in longArrayOf(5, 90)) {
            val r = Rig(frameMs)
            r.decodeMs = decodeMs
            val lift = r.hello(1_000L)
            val start = lift + 400
            r.down('w', start)
            var t = r.slide('w', 'o', start, 112)
            t = r.slide('o', 'r', t, 96)
            t = r.slide('r', 'l', t, 96)
            t = r.slide('l', 'd', t, 120)
            assertTrue(r.up('d', t + 8))
            r.advanceTo(t + 300, inclusive = true)
            val label = "frame $frameMs decode $decodeMs"
            val i = r.firstRibbon(start)
            for (f in r.frames.filter { it.time >= start && it.time <= r.frames[i].time }) assertEquals(label, "after stroke 1", f.strip)
            assertTrue(label, r.frames[i + 1].strip.startsWith("s2w"))
            assertEquals(label, r.frames[i + 1].time, r.inputAt.last())
            assertNoOlderWordAfter(r, label, start)
            assertEquals(label, "after stroke 2", r.frames.last().strip)
        }
    }

    @Test fun aSecondStrokeKeepsTheLastGlidesStripThroughItsFirstRibbonFrame() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) {
            val r = Rig(frameMs)
            val lift = r.hello(1_000L)
            // r10: 'world' 2.0 s after 'hello' began; hello's trail is still ageing out when it starts.
            val start = lift + 400
            r.down('w', start)
            var t = r.slide('w', 'o', start, 112)
            t = r.slide('o', 'r', t, 96)
            t = r.slide('r', 'l', t, 96)
            t = r.slide('l', 'd', t, 120)
            assertTrue(r.up('d', t + 8))
            r.advanceTo(t + 300, inclusive = true)
            // The previous word's after-glide strip through the hold and the ribbon's first frame.
            assertEquals("after stroke 1", r.frames.last { it.time < start }.strip)
            assertOnset(r, "after stroke 1", start)
            assertTrue(r.frames[r.firstRibbon(start) + 1].strip.startsWith("s2w"))
            assertEquals("after stroke 2", r.frames.last().strip)
        }
    }

    @Test fun withNoOverlayToDrawInTheFirstWordShowsAtTheCap() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) {
            val r = Rig(frameMs, overlay = false)
            val lift = r.hello(1_000L)
            r.advanceTo(lift + 300, inclusive = true)
            assertTrue(r.frames.none { it.ribbon })
            val cap = r.shownAt + GlideLiveOnset.CAP_MS
            val first = r.shown.first()
            assertEquals(cap, first.first)
            // The newest decode by then, drawn by the first frame from the cap on (or one newer still,
            // come in between: words show as they come once the cap is past).
            assertEquals(r.decoded.last { it.first <= cap }.second, first.second)
            val i = r.frames.indexOfFirst { it.strip != CLIP }
            assertEquals(r.frames.first { it.time >= cap }, r.frames[i])
            assertEquals(r.shown.last { it.first <= r.frames[i].time }.second, r.frames[i].strip)
            assertEquals(listOf(cap), r.inputAt)
        }
    }

    @Test fun withTheTrailSwitchedOffTheFirstWordShowsFromTheFrameAfterTheShowNotAtTheCap() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) for (start in 1_000L until 1_017L) for (decodeMs in longArrayOf(1, 5, 12, 20)) {
            val r = Rig(frameMs, trailOn = false)
            r.decodeMs = decodeMs
            val lift = r.hello(start)
            r.advanceTo(lift + 300, inclusive = true)
            val label = "frame $frameMs start $start decode $decodeMs"
            assertTrue(label, r.frames.none { it.ribbon })
            // The show stands for the ribbon's first frame: the onset's next-frame callback shows the
            // newest decode, or with none back yet the one decoded then (Host.wordNow), so the strip
            // changes in the first frame from the show on, far ahead of the cap.
            val i = r.frames.indexOfFirst { it.strip != CLIP }
            assertEquals(label, r.frames.first { it.time >= r.shownAt }, r.frames[i])
            val newest = (r.decoded + r.decodedNow).filter { it.first <= r.frames[i].time }.maxBy { it.first }
            assertEquals(label, newest.second, r.frames[i].strip)
            assertEquals(label, r.frames[i].time < r.shownAt + decodeMs, r.decodedNow.isNotEmpty())
            assertTrue(label, r.inputAt.single() < r.shownAt + GlideLiveOnset.CAP_MS)
            assertEquals("after stroke 1", r.frames.last().strip)
        }
    }

    @Test fun aHoldEndingOnAFrameWithNothingToDrawReportsTheNextDrawnFrame() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) for (blank in 1..2) {
            val r = Rig(frameMs)
            r.blankFrames = blank
            val lift = r.hello(1_000L)
            r.advanceTo(lift + 300, inclusive = true)
            val label = "frame $frameMs blank $blank"
            // The ribbon first draws [blank] frames after the hold's end...
            val recognition = r.frames.first { it.time >= r.shownAt }
            val holdEnd = r.frames.indexOfFirst { it.time >= recognition.time + TrailPoints.RECOGNITION_EMPTY_MS }
            val i = r.firstRibbon(1_000L)
            assertEquals(label, holdEnd + blank, i)
            // ...the clip chip stays through it, and the newest word shows in the frame after, not at the cap.
            assertTrue(label, r.frames.subList(0, i + 1).all { it.strip == CLIP })
            val next = r.frames[i + 1]
            assertEquals(label, r.decoded.last { it.first <= next.time }.second, next.strip)
            assertEquals(label, listOf(next.time), r.inputAt)
        }
    }

    @Test fun aLiftBeforeTheFirstRibbonFrameNeverShowsALiveWord() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) {
            val r = Rig(frameMs)
            r.down('h', 1_000L)
            // A fast flick: shown, then lifted 10 ms later, long before the trail's hold is over.
            var t = 1_000L
            val x0 = cx('h')
            while (r.shownAt == NONE) {
                t += 4
                r.move(x0 + (t - 1_000L) * 8f, cy('h'), t)
            }
            assertEquals(GlideLiveOnset.Phase.HELD, r.onset.phase)
            val lift = r.shownAt + 10
            assertTrue(r.up(x0 + (t - 1_000L) * 8f, cy('h'), lift))
            r.advanceTo(lift + 300, inclusive = true)
            // The decode came back before the lift, waited, and never showed.
            assertTrue(r.decoded.any { it.first < lift })
            assertTrue(r.shown.isEmpty())
            assertTrue(r.inputAt.isEmpty())
            assertEquals(GlideLiveOnset.Phase.IDLE, r.onset.phase)
            assertFalse(r.frameRequests)
            assertEquals(NONE, r.capRequest)
            // onGlideEnd as before: the after-glide strip from the next frame on, nothing in between.
            for (f in r.frames) assertEquals("at ${f.time}", if (f.time < lift) CLIP else "after stroke 1", f.strip)
        }
    }

    @Test fun aLiftBetweenTheFirstRibbonFrameAndTheNextNeverShowsALiveWord() {
        for (frameMs in listOf(1000.0 / 60, 1000.0 / 120)) {
            val r = Rig(frameMs)
            r.down('h', 1_000L)
            var t = 1_000L
            val x0 = cx('h')
            // Slide on towards l until the ribbon has drawn: the onset waits for the next frame.
            while (r.onset.phase != GlideLiveOnset.Phase.ARMED) {
                t += 1
                r.move(x0 + (t - 1_000L) * 4f, cy('h'), t)
            }
            assertTrue(r.frameRequests)
            assertTrue(r.up(x0 + (t - 1_000L) * 4f, cy('h'), t + 1))
            assertFalse(r.frameRequests)
            assertEquals(NONE, r.capRequest)
            r.advanceTo(t + 300, inclusive = true)
            assertTrue(r.shown.isEmpty())
            assertTrue(r.frames.none { it.strip.startsWith("s1w") })
            assertEquals("after stroke 1", r.frames.last().strip)
        }
    }

    @Test fun aRolledTapShowsNoLiveWordAndLeavesTheStripAlone() {
        val r = Rig(1000.0 / 60)
        // Down near g's left edge, a quick roll to just right of its centre: a glide that never leaves g.
        val x0 = cx('g') - kb.keyWidth * 0.45f
        r.down(x0, cy('g'), 1_000L)
        val t = r.slide(x0, cy('g'), cx('g') + kb.keyWidth * 0.15f, cy('g'), 1_000L, 40)
        assertTrue(r.input.isGliding)
        assertFalse(r.up(cx('g') + kb.keyWidth * 0.15f, cy('g'), t + 8))
        r.advanceTo(t + 300, inclusive = true)
        assertEquals(GlideLiveOnset.Phase.IDLE, r.onset.phase)
        assertFalse(r.frameRequests)
        assertEquals(NONE, r.capRequest)
        assertTrue(r.shown.none { it.first > t + 8 })
        // The tap types its key; the strip is the one from before (the view's key path handles the rest).
        assertEquals(CLIP, r.frames.last().strip)
    }

    // GlideLiveOnset on its own.

    private class Calls : GlideLiveOnset.Host {
        val log = ArrayList<String>()
        override fun postFrame() {
            log.add("frame")
        }
        override fun cancelFrame() {
            log.add("-frame")
        }
        override fun postCap(time: Long) {
            log.add("cap $time")
        }
        override fun cancelCap() {
            log.add("-cap")
        }
        override fun showLive(word: String, thisFrame: Boolean) {
            log.add(if (thisFrame) "now $word" else "show $word")
        }
        /** What [wordNow] decodes: null for no word. */
        var now: String? = null
        override fun wordNow(): String? {
            log.add("wordNow")
            return now
        }
    }

    @Test fun wordsWaitForTheFrameAfterTheRibbonsFirstThenShowAsTheyCome() {
        val h = Calls()
        val o = GlideLiveOnset(h)
        o.word("early")
        assertTrue(h.log.isEmpty())
        o.shown(100)
        o.word("he")
        o.word("hel")
        assertEquals("hel", o.waiting)
        o.frame()
        assertEquals(listOf("cap 200"), h.log)
        o.trailFirstFrame()
        o.trailFirstFrame()
        o.word("hell")
        o.frame()
        o.word("hello")
        o.cap()
        assertEquals(listOf("cap 200", "frame", "-cap", "now hell", "show hello"), h.log)
        assertNull(o.waiting)
        assertEquals(GlideLiveOnset.Phase.LIVE, o.phase)
    }

    @Test fun theCapShowsTheWaitingWordAndDropsTheNextFrameRequest() {
        val h = Calls()
        val o = GlideLiveOnset(h)
        o.shown(100)
        o.cap()
        o.word("he")
        assertEquals(listOf("cap 200", "-cap", "show he"), h.log)
        h.log.clear()
        o.shown(500)
        o.word("we")
        o.trailFirstFrame()
        o.cap()
        o.frame()
        assertEquals(listOf("cap 600", "frame", "-frame", "-cap", "show we"), h.log)
    }

    @Test fun withNoWordWaitingTheFrameShowsTheOneDecodedNow() {
        val h = Calls()
        val o = GlideLiveOnset(h)
        o.shown(100)
        o.trailFirstFrame()
        h.now = "we"
        o.frame()
        // Later words show as they come; the onset is live.
        o.word("would")
        assertEquals(listOf("cap 200", "frame", "wordNow", "-cap", "now we", "show would"), h.log)
        assertEquals(GlideLiveOnset.Phase.LIVE, o.phase)
        // No word decoded now either: live with nothing shown, the next word shows as it comes.
        h.log.clear()
        h.now = null
        o.shown(500)
        o.trailFirstFrame()
        o.frame()
        assertEquals(GlideLiveOnset.Phase.LIVE, o.phase)
        o.word("he")
        assertEquals(listOf("cap 600", "frame", "wordNow", "-cap", "show he"), h.log)
    }

    @Test fun aWaitingWordNeedsNoDecodeNowAndTheCapOrAnEndNeverAsksForOne() {
        val h = Calls()
        val o = GlideLiveOnset(h)
        h.now = "now"
        o.shown(100)
        o.word("he")
        o.trailFirstFrame()
        o.frame()
        assertEquals(listOf("cap 200", "frame", "-cap", "now he"), h.log)
        h.log.clear()
        // The cap with nothing waiting shows nothing, as before; so does a frame after an end.
        o.shown(300)
        o.cap()
        o.frame()
        o.shown(500)
        o.trailFirstFrame()
        o.end()
        o.frame()
        // A frame before the ribbon's first does not decode either.
        o.shown(700)
        o.frame()
        assertEquals(listOf("cap 400", "-cap", "cap 600", "frame", "-frame", "-cap", "cap 800"), h.log)
        assertTrue(h.log.none { it == "wordNow" })
    }

    @Test fun anEndDropsTheWaitingWordAndEveryRequest() {
        val h = Calls()
        val o = GlideLiveOnset(h)
        o.shown(100)
        o.word("he")
        o.trailFirstFrame()
        o.end()
        o.frame()
        o.cap()
        o.word("hel")
        assertEquals(listOf("cap 200", "frame", "-frame", "-cap"), h.log)
        assertEquals(GlideLiveOnset.Phase.IDLE, o.phase)
        assertNull(o.waiting)
        // A new stroke starts over.
        o.shown(300)
        o.word("we")
        assertEquals("we", o.waiting)
        o.end()
        assertEquals(listOf("cap 200", "frame", "-frame", "-cap", "cap 400", "-cap"), h.log)
    }

    @Test fun theTrailReportsItsFirstDrawnFrameOnce() {
        val p = TrailPoints(64)
        p.add(0f, 0f, 0L, 1f, 3f)
        p.finish(3f)
        // No stroke held: nothing to report.
        assertFalse(p.beginFrame(10))
        p.start()
        p.add(10f, 10f, 20L, 1f, 3f)
        assertFalse(p.beginFrame(33)) // the frame of recognition
        assertFalse(p.beginFrame(50))
        assertTrue(p.beginFrame(67)) // 33 + 25 ms: the first drawn frame
        assertFalse(p.beginFrame(67))
        assertFalse(p.beginFrame(83))
        // A stroke lifted or dropped while still held never reports.
        p.start()
        p.add(30f, 30f, 100L, 1f, 3f)
        assertFalse(p.beginFrame(100))
        p.finish(3f)
        assertFalse(p.beginFrame(150))
        p.start()
        assertFalse(p.beginFrame(200))
        p.dropStroke()
        assertFalse(p.beginFrame(250))
    }

    @Test fun aHoldEndingOnAnEmptyFrameLeavesTheReportForTheNextDrawnFrame() {
        val p = TrailPoints(64)
        p.start()
        p.add(10f, 10f, 20L, 1f, 3f)
        assertFalse(p.beginFrame(33)) // the frame of recognition
        assertFalse(p.takeFirstDrawn())
        // The hold ends on a frame that draws nothing (GlideTrail.draw returns early, no report)...
        assertTrue(p.beginFrame(67))
        p.markShown()
        // ...so the next frame that draws reports, once.
        assertFalse(p.beginFrame(83))
        assertTrue(p.takeFirstDrawn())
        assertFalse(p.takeFirstDrawn())
        assertFalse(p.beginFrame(100))
        assertFalse(p.takeFirstDrawn())
        // A lift, a dropped stroke or a new stroke before a frame drew the old one: no report for it.
        p.start()
        p.add(30f, 30f, 110L, 1f, 3f)
        p.beginFrame(117)
        assertTrue(p.beginFrame(142))
        p.finish(3f)
        assertFalse(p.takeFirstDrawn())
        p.start()
        p.add(40f, 40f, 150L, 1f, 3f)
        p.beginFrame(150)
        assertTrue(p.beginFrame(175))
        p.dropStroke()
        assertFalse(p.takeFirstDrawn())
        p.start()
        p.add(50f, 50f, 180L, 1f, 3f)
        p.beginFrame(183)
        assertTrue(p.beginFrame(208))
        p.start()
        assertFalse(p.takeFirstDrawn())
        p.add(60f, 60f, 210L, 1f, 3f)
        p.beginFrame(217)
        assertTrue(p.beginFrame(242))
        assertTrue(p.takeFirstDrawn())
    }

    private companion object {
        const val CLIP = "clip chip"
        const val NONE = Long.MIN_VALUE
        const val NONE_LATE = Long.MAX_VALUE
    }
}
