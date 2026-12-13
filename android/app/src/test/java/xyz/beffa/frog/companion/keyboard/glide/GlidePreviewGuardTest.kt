package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideInput
import xyz.beffa.frog.companion.keyboard.GlideStroke
import xyz.beffa.frog.companion.keyboard.GlideTrail
import xyz.beffa.frog.companion.keyboard.Key
import xyz.beffa.frog.companion.keyboard.KeyBoard
import xyz.beffa.frog.companion.keyboard.KeyTouchMachine
import xyz.beffa.frog.companion.keyboard.RecordingOutput
import xyz.beffa.frog.companion.keyboard.ShiftState
import xyz.beffa.frog.companion.keyboard.TouchConfig
import kotlin.math.max

/**
 * r22 guard: a glide's key preview, as KeyboardView dispatches a touch (each move to [GlideInput] first,
 * to [KeyTouchMachine] only when the glide leaves it alone). Once the touch is recognised as a glide
 * ([GlideInput.Host.onGlideStarted]) its preview stays on the key it is on until the glide shows, its
 * trail up ([GlideInput.ONSET_MIN_MS] after the handled touch-down at the soonest), and then is gone:
 * it never moves to another key, however far the finger gets before the show.
 *
 * r23: with a trail to draw, "gone" means in the frame the ribbon first draws in ([GlideKeyHold]), replayed
 * on a 60 Hz vsync clock with the trail's hold ([TrailHoldFrames]) as KeyboardView and GlideTrail run it
 * ([VsyncRig]). r24: gone one frame before the ribbon's first ([GlideKeyHold.letGoDelay]), so one frame
 * shows neither bubble nor ribbon, as Gboard's.
 */
class GlidePreviewGuardTest {
    private val kb = GlideTestKit.captureKeyboard()

    /** The letter keys of [kb] as the machine sees them: the slot is the key's index, its face the key's cell inset 2 px. */
    private inner class Letters : KeyBoard<Int> {
        override var shiftState = ShiftState.OFF
        override val boardWidth = 1080f
        override val popupMinTop = 0f
        override fun slotAt(x: Float, y: Float): Int = kb.nearestKey(x, y)
        override fun keyOf(slot: Int): Key = Key.char(kb.chars[slot].toString())
        override fun faceDistanceSq(slot: Int, x: Float, y: Float): Float {
            val dx = max(0f, kotlin.math.abs(x - kb.centerX[slot]) - (kb.keyWidth / 2f - 2f))
            val dy = max(0f, kotlin.math.abs(y - kb.centerY[slot]) - (kb.rowHeight / 2f - 2f))
            return dx * dx + dy * dy
        }
        override fun faceCenterX(slot: Int): Float = kb.centerX[slot]
        override fun faceTop(slot: Int): Float = kb.centerY[slot] - kb.rowHeight / 2f + 2f
    }

    /** The previews the machine shows (key letters) and hides, in order. */
    private class Previews : RecordingOutput() {
        val log = ArrayList<String>()
        override fun showPreview(pointer: Int, slot: Int) { log += "show:$slot" }
        override fun downPreview(pointer: Int, slot: Int) { log += "show:$slot" }
        override fun hidePreview(pointer: Int, linger: Boolean) { log += "hide" }
    }

    private fun replay(stroke: GlideTestKit.PacedStroke): Pair<List<String>, Pair<Int, Int>> {
        val out = Previews()
        val machine = KeyTouchMachine(Letters(), out, TouchConfig(3f))
        val timer = GlideTestKit.GlideTimer()
        var startedAt = -1
        var shownAt = -1
        val glide = GlideInput(object : GlideInput.Host {
            override val shift = ShiftState.OFF
            override fun glideKeyboard(): GlideKeyboard = kb
            override fun onGlideStarted(pointerId: Int) {
                machine.glideStarted(pointerId)
                startedAt = out.log.size
            }
            override fun onGlideFollow(pointerId: Int, x: Float, y: Float) = machine.glideFollow(pointerId, x, y)
            override fun onGlideShown(pointerId: Int) {
                shownAt = out.log.size
                machine.glideShown(pointerId)
            }
            override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
            override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) = machine.glideReverted(pointerId, null)
            override fun glideTrail(offset: FloatArray): GlideTrail? = null
            override fun invalidateTrail() = Unit
        })
        glide.listener = object : GlideInput.Listener {
            override fun onGlideStart() = Unit
            override fun onGlideUpdate(stroke: GlideStroke) = Unit
            override fun onGlideEnd(stroke: GlideStroke): Boolean = true
            override fun onGlideCancel() = Unit
        }
        glide.enabled = true
        val s = stroke.samples
        val down = s.ts[0]
        // KeyboardView.pointerDown: the machine first, then the glide, the touch-down handled 6 ms late.
        machine.down(0, s.xs[0], s.ys[0], down)
        glide.down(0, s.xs[0], s.ys[0], down, letterKey = true, handledAt = down + 6)
        var x = s.xs[0]
        var y = s.ys[0]
        for (b in stroke.batches) {
            timer.runUntil(glide, b.at)
            // ACTION_MOVE: the glide first; the machine only gets a move the glide leaves alone.
            val gliding = glide.startMove(0, blocked = machine.blocksGlide(0)) && run {
                for (i in 0 until b.size) glide.sample(b.xs[i], b.ys[i], b.ts[i])
                glide.finishMove(b.ts[b.size - 1])
            }
            if (!gliding) for (i in 0 until b.size) machine.move(0, b.xs[i], b.ys[i], b.ts[i])
            x = b.xs[b.size - 1]
            y = b.ys[b.size - 1]
        }
        timer.runUntil(glide, stroke.liftAt)
        if (glide.up(0, x, y, stroke.liftAt)) machine.glideTyped(0) else machine.up(0, x, y, stroke.liftAt)
        return out.log to (startedAt to shownAt)
    }

    @Test fun afterTheGlideStartsItsPreviewNeverChangesKey() {
        var checked = 0
        for (word in listOf("hello", "world")) {
            val strokes = listOf<Pair<String, GlideTestKit.PacedStroke>>(
                "uinput+0" to GlideTestKit.recGlideStroke(word, null, 0.0),
                "uinput+11" to GlideTestKit.recGlideStroke(word, null, 11.0),
            ) + longArrayOf(8, 10, 17, 34).map { "@$it" to GlideTestKit.recGlideStroke(word, it) }
            for ((pace, stroke) in strokes) {
                val (log, at) = replay(stroke)
                val (started, shown) = at
                val name = "$word $pace: $log (started at ${at.first}, shown at ${at.second})"
                assertTrue(name, started >= 1 && shown >= started)
                // The key it was on when recognised: the last preview shown by then.
                val key = log.subList(0, started).last { it.startsWith("show:") }
                // Until the show the preview stays there; then it goes, and nothing shows again.
                assertTrue(name, log.subList(started, shown).all { it == key })
                assertEquals(name, "hide", log.getOrNull(shown))
                assertTrue(name, log.drop(shown + 1).none { it.startsWith("show:") })
                checked++
            }
        }
        assertEquals(12, checked)
    }

    /** One vsync: whether a frame was drawn, and what the screen showed then (a frame not drawn keeps the last). */
    private data class Frame(val time: Long, val drawn: Boolean, val bubble: Boolean, val pressed: Boolean, val ribbon: Boolean)

    /** The machine's output as the overlay (the bubble) and the keys (the key face) draw it, for pointer 0. */
    private class Screen : RecordingOutput() {
        var bubble = false
        var bubbleAt = 0L
        val pressed = HashSet<Int>()
        /** The overlay asked for a frame (a bubble shown or hidden). */
        var invalidated = false
        val log = ArrayList<String>()
        var now = 0L
        override fun press(slot: Int, down: Boolean) {
            if (down) pressed.add(slot) else pressed.remove(slot)
        }
        override fun showPreview(pointer: Int, slot: Int) {
            bubble = true
            bubbleAt = now
            invalidated = true
            log += "show:$slot"
        }
        override fun downPreview(pointer: Int, slot: Int) = showPreview(pointer, slot)
        override fun hidePreview(pointer: Int, linger: Boolean) {
            bubble = false
            invalidated = true
            log += if (linger) "linger" else "hide"
        }
        override fun commitKey(slot: Int) {
            log += "commit:$slot"
        }
    }

    /**
     * KeyboardView and its overlay on a vsync clock ([vsyncMs] apart from [g0]): the touch events go to the
     * machine and [GlideInput] as KeyboardView dispatches them (a DOWN or an UP at its time, moves batched
     * at the vsyncs, [GlideTestKit.frameBatches]); GlideHost's [GlideKeyHold] when [holdKey] (else the key
     * lets go at the show, as up to r22); and the overlay's frames: one is drawn only when asked for (the
     * glide's show, a bubble shown or hidden, a lift, a draw with something ageing, the trail's hold-end
     * callback posted on the animation clock), its trail as GlideTrail.draw does it ([TrailPoints],
     * [TrailHoldFrames], the first-frame report from inside the draw), then its bubble. Each vsync runs, in
     * order, the touch events and timers due by then, the animation callbacks (the key's let-go a frame
     * before the hold's end when [early], r24's KeyboardView.glideKeyLetGo; the hold-end callback, where
     * the key lets go when it is still held, as in r23), the keys redrawn in that frame, and the overlay's
     * draw (in which the frame of recognition posts both, or lets the key go at once, before the bubbles).
     */
    private inner class VsyncRig(
        private val holdKey: Boolean,
        private val g0: Double,
        val vsyncMs: Double = 1000.0 / 60,
        private val early: Boolean = true,
        private val drawLag: Long = 0L,
    ) {
        val out = Screen()
        val machine = KeyTouchMachine(Letters(), out, TouchConfig(3f))
        private val timer = GlideTestKit.GlideTimer()
        private val keyHold = GlideKeyHold()
        private val points = TrailPoints(GlideTrail.CAPACITY)
        private val holdFrames = TrailHoldFrames()
        private var drawing = false
        private var frameAsked = false
        private var holdEndAt = TrailHoldFrames.NONE
        /** When the let-go callback runs (KeyboardView.glideKeyLetGo), [TrailHoldFrames.NONE] when none is posted. */
        private var letGoAt = TrailHoldFrames.NONE
        /** The vsyncs the key let go in from its let-go callback or at once in a draw (r24), not from the hold's end. */
        val letGoFrames = ArrayList<Long>()
        private var strokeFrom = 0L
        private val xs = ArrayList<Float>()
        private val ys = ArrayList<Float>()
        private val ts = ArrayList<Long>()
        var typed = true
        private var ended = false
        val frames = ArrayList<Frame>()
        val shownAt = ArrayList<Long>()
        private var k = 0
        private var lastBubble = false
        private var lastRibbon = false

        /** KeyboardView.letGoGlideKey: true when a held key let go. */
        private fun letGo(id: Int = keyHold.letGo()): Boolean {
            if (id == GlideKeyHold.NONE || !glide.isGlidingPointer(id) || !glide.isShown) return false
            machine.glideShown(id)
            return true
        }

        private fun invalidateTrail() {
            if (holdFrames.moveAsksFrame(points.holdEnd, out.now)) frameAsked = true
        }

        val glide = GlideInput(object : GlideInput.Host {
            override val shift = ShiftState.OFF
            override fun glideKeyboard(): GlideKeyboard = kb
            override fun onGlideStarted(pointerId: Int) = machine.glideStarted(pointerId)
            override fun onGlideFollow(pointerId: Int, x: Float, y: Float) {
                if (keyHold.held != pointerId) machine.glideFollow(pointerId, x, y)
            }
            override fun onGlideShown(pointerId: Int) {
                shownAt.add(out.now)
                if (!holdKey || keyHold.shown(pointerId, ribbonFollows = true)) machine.glideShown(pointerId)
                // GlideInput.show: the trail starts with the whole path so far.
                points.start()
                holdFrames.start()
                drawing = true
                for (i in xs.indices) points.add(xs[i], ys[i], ts[i], 3f, 9f)
            }
            override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
            override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) {
                keyHold.drop()
                machine.glideReverted(pointerId, if (retarget) kb.nearestKey(x, y) else null)
            }
            override fun glideTrail(offset: FloatArray): GlideTrail? = null
            override fun invalidateTrail() = this@VsyncRig.invalidateTrail()
        }).also {
            it.enabled = true
            it.listener = object : GlideInput.Listener {
                override fun onGlideStart() = Unit
                override fun onGlideUpdate(stroke: GlideStroke) = Unit
                override fun onGlideEnd(stroke: GlideStroke): Boolean {
                    ended = true
                    return typed
                }
                override fun onGlideCancel() = Unit
            }
        }

        fun vsync(i: Int): Long = kotlin.math.ceil(g0 + i * vsyncMs).toLong()

        /** The phase [GlideTestKit.frameBatches] needs for a stroke down at [down] to batch on this clock. */
        fun phaseFor(down: Long): Double {
            var i = 0
            while (g0 + i * vsyncMs < down) i++
            return g0 + i * vsyncMs - down
        }

        /** GlideInput's timer (KeyboardView's handler) for what is due by [until], each at its own time. */
        private fun runTimers(until: Long) {
            while (timer.at != GlideInput.NO_TIMER && timer.at <= until) {
                out.now = timer.at
                timer.runUntil(glide, timer.at)
            }
        }

        /** Runs the timers and vsyncs before [t] (and, with [inclusive], one at [t]) in time order, then the timers due by [t]. */
        fun advance(t: Long, inclusive: Boolean = false) {
            while (true) {
                val v = vsync(k)
                if (v > t || (v == t && !inclusive)) break
                runTimers(v)
                frame(v)
                k++
            }
            runTimers(t)
            out.now = t
        }

        fun down(x: Float, y: Float, t: Long, handledLag: Long) {
            advance(t)
            strokeFrom = t
            lastRibbon = false
            xs.clear()
            ys.clear()
            ts.clear()
            xs.add(x)
            ys.add(y)
            ts.add(t)
            // KeyboardView.pointerDown: the machine, the glide's down (a key an earlier glide held dropped).
            machine.down(0, x, y, t)
            if (holdKey && !glide.isGliding) keyHold.drop()
            glide.down(0, x, y, t, letterKey = true, handledAt = t + handledLag)
        }

        fun moves(b: GlideTestKit.Batch) {
            advance(b.at)
            val gliding = glide.startMove(0, blocked = machine.blocksGlide(0)) && run {
                for (i in 0 until b.size) {
                    xs.add(b.xs[i])
                    ys.add(b.ys[i])
                    ts.add(b.ts[i])
                    val shown = glide.isShown
                    glide.sample(b.xs[i], b.ys[i], b.ts[i])
                    // GlideInput.sample feeds a shown glide's trail.
                    if (shown && drawing) points.add(b.xs[i], b.ys[i], b.ts[i], 3f, 9f)
                }
                glide.finishMove(b.ts[b.size - 1])
            }
            if (!gliding) for (i in 0 until b.size) machine.move(0, b.xs[i], b.ys[i], b.ts[i])
        }

        fun up(x: Float, y: Float, t: Long) {
            advance(t)
            ended = false
            val glided = glide.up(0, x, y, t)
            // GlideInput.up: the trail lifts with a typed word, else its stroke is dropped (a lift before the
            // show showed it first).
            if (drawing) {
                if (ended && typed) points.finish(9f) else points.dropStroke()
                drawing = false
                invalidateTrail()
            }
            if (glided) machine.glideTyped(0) else machine.up(0, x, y, t)
        }

        /** The touch is cancelled at [t] (KeyboardView's ACTION_CANCEL): the glide, its stroke, then every pointer. */
        fun cancel(t: Long) {
            advance(t)
            glide.cancel()
            if (drawing) {
                points.dropStroke()
                drawing = false
                invalidateTrail()
            }
            machine.cancelAll()
        }

        /** One vsync: the animation callbacks when due, then the overlay's draw if anything asked for one. */
        private fun frame(v: Long) {
            out.now = v
            // Animation: the let-go callback (KeyboardView.glideKeyLetGo, r24), a frame before the hold's end.
            if (letGoAt != TrailHoldFrames.NONE && v >= letGoAt) {
                letGoAt = TrailHoldFrames.NONE
                if (letGo(keyHold.letGoArmed())) letGoFrames.add(v)
            }
            // Animation: the hold-end callback (KeyboardView.glideTrailHoldEnd): a key still held lets go, the overlay draws.
            if (holdEndAt != TrailHoldFrames.NONE && v >= holdEndAt) {
                holdEndAt = TrailHoldFrames.NONE
                if (holdKey) letGo()
                frameAsked = true
            }
            val pressed = out.pressed.isNotEmpty()
            if (out.invalidated) {
                out.invalidated = false
                frameAsked = true
            }
            if (!frameAsked) {
                frames.add(Frame(v, drawn = false, bubble = lastBubble, pressed = pressed, ribbon = lastRibbon))
                return
            }
            frameAsked = false
            // Traversal, [drawLag] after the vsync (the callbacks run at it): GlideTrail.draw, then the bubbles.
            val d = v + drawLag
            var ribbon = false
            var next = false
            if (points.dropExpired(d - TrailPoints.LIFETIME_MS)) {
                points.beginFrame(d)
                val at = holdFrames.requestAt(points.holdEnd, canAsk = true)
                if (at != TrailHoldFrames.NONE) {
                    // KeyboardView.glideTrailFrameAt: the hold-end callback, and the held key's let-go a frame before it.
                    holdEndAt = d + TrailHoldFrames.delay(at, d)
                    letGoAt = TrailHoldFrames.NONE
                    if (holdKey && early && keyHold.held != GlideKeyHold.NONE) {
                        val delay = GlideKeyHold.letGoDelay(at, v, d, vsyncMs.toFloat())
                        if (delay == GlideKeyHold.NOW) {
                            if (letGo()) letGoFrames.add(v)
                        } else {
                            letGoAt = d + delay
                            keyHold.arm()
                        }
                    }
                }
                val any = points.shownSize > 0 || (points.restTime != TrailPoints.NO_REST && !points.holding)
                if (!any) {
                    points.markShown()
                } else {
                    points.forEachPiece { _, _, _, _, time -> if (time >= strokeFrom && TrailPoints.widthAt(d - time, HEAD) > 0f) ribbon = true }
                    points.drawFrame(d, HEAD, 1f) { _, _, _, _, _, _ -> }
                    // GlideTrail.onFirstFrame, inside the draw, before the bubbles (KeyboardView.glideTrailFirstFrame).
                    if (points.takeFirstDrawn() && holdKey) letGo()
                }
                next = holdFrames.drawAsksNextFrame(points.holdEnd)
            } else if (!drawing) {
                points.clear()
            }
            // A bubble still popping in asks for the next frame (PreviewTiming.SHOW_MS).
            if (out.bubble && v - out.bubbleAt < 17) next = true
            out.invalidated = false
            if (next) frameAsked = true
            lastBubble = out.bubble
            lastRibbon = ribbon
            frames.add(Frame(v, drawn = true, bubble = out.bubble, pressed = pressed, ribbon = ribbon))
        }
    }

    /** The onset of one stroke as recording_metrics measures it: from the first frame with the bubble. */
    private data class Onset(val previewFrames: Int, val span: Long, val blank: Long, val trail: Long, val ribbonAt: Long)

    private fun onset(frames: List<Frame>, down: Long): Onset {
        val from = frames.filter { it.time >= down }
        val touch = from.first { it.bubble }
        val gone = from.first { it.time > touch.time && !it.bubble }
        val ribbon = from.first { it.ribbon }
        return Onset(from.count { it.bubble && it.time < gone.time }, gone.time - touch.time, ribbon.time - gone.time, ribbon.time - touch.time, ribbon.time)
    }

    /** rec_glide's two uinput strokes ('hello' at [d1], 'world' at [d2]) on a rig; the onset of each. */
    private fun recGlide(rig: VsyncRig, d1: Long, d2: Long, handledLag: Long): List<Onset> {
        val onsets = ArrayList<Onset>()
        for ((word, down) in listOf("hello" to d1, "world" to d2)) {
            val stroke = GlideTestKit.uinputGlide(word, t0 = down)
            val s = stroke.samples
            rig.down(s.xs[0], s.ys[0], down, handledLag)
            for (b in GlideTestKit.frameBatches(s, frameMs = rig.vsyncMs, phase = rig.phaseFor(down))) rig.moves(b)
            rig.up(s.xs.last(), s.ys.last(), stroke.liftAt)
            rig.advance(stroke.liftAt + 400, inclusive = true)
            onsets.add(onset(rig.frames, down))
        }
        return onsets
    }

    /**
     * rec_glide's strokes ('hello', then 'world' 700 ms after its lift, with its trail still ageing), a sample
     * every 7-8 ms, replayed with the touch-down at every phase of the vsync and handled 0 or 6 ms late, three
     * ways: the key let go at the show (r22), held to the ribbon's first frame (r23), let go a frame before it
     * (r24; [GlideKeyHold.blankFrames] frames, a 60 Hz frame's worth, on a faster display). Every stroke's
     * ribbon comes in the same frame all three ways (touch to trail unchanged). r24: the bubble and the
     * pressed key are on screen in every frame from the touch-down's first to the one before the blank; the
     * blank frames show neither, nor the ribbon (exactly that many, never none); the bubble is in that many
     * frames fewer than r23 and in two at the least; no drawn frame has both bubble and ribbon; and the one
     * frame r24 draws in the trail's hold that r22 did not is the let-go's own, the blank's first.
     */
    private fun checkOneFrameEarly(vsyncMs: Double, phases: Int, drawLags: LongArray = longArrayOf(0L)): List<List<String>> {
        val summary = List(3) { ArrayList<String>() }
        val stats = Array(3) { Array(2) { ArrayList<Onset>() } }
        for (drawLag in drawLags) for (lag in longArrayOf(0L, 6L)) for (phase in 0 until phases) {
            val g0 = 1_000.0 - phase
            val r22 = VsyncRig(holdKey = false, g0 = g0, vsyncMs = vsyncMs, drawLag = drawLag)
            val r23 = VsyncRig(holdKey = true, g0 = g0, vsyncMs = vsyncMs, early = false, drawLag = drawLag)
            val r24 = VsyncRig(holdKey = true, g0 = g0, vsyncMs = vsyncMs, drawLag = drawLag)
            val ons = listOf(recGlide(r22, 1_000L, 2_407L, lag), recGlide(r23, 1_000L, 2_407L, lag), recGlide(r24, 1_000L, 2_407L, lag))
            val blanks = GlideKeyHold.blankFrames(vsyncMs.toFloat())
            for (i in 0..1) {
                val label = "${"%.1f".format(1000.0 / vsyncMs)} Hz draw +$drawLag stroke ${i + 1} phase $phase lag $lag: r22 ${ons[0][i]}, r23 ${ons[1][i]}, r24 ${ons[2][i]}"
                assertEquals(label, ons[0][i].ribbonAt, ons[2][i].ribbonAt)
                assertEquals(label, ons[1][i].ribbonAt, ons[2][i].ribbonAt)
                assertTrue(label, ons[2][i].previewFrames >= 2)
                assertEquals(label, ons[1][i].previewFrames - blanks, ons[2][i].previewFrames)
                assertTrue(label, ons[2][i].span < ons[1][i].span)
                for (w in 0..2) stats[w][i].add(ons[w][i])
            }
            for ((n, down) in listOf(0 to 1_000L, 1 to 2_407L)) {
                val frames = r24.frames.filter { it.time >= down }
                val ribbon = frames.indexOfFirst { it.ribbon }
                val touch = frames.indexOfFirst { it.bubble }
                val label = "${"%.1f".format(1000.0 / vsyncMs)} Hz draw +$drawLag phase $phase lag $lag stroke ${n + 1}: ${frames.subList(touch, ribbon + 1)}"
                // Bubble and key face up to the blank; the blank frames, just before the ribbon's first, show none.
                for (f in frames.subList(touch, ribbon - blanks)) {
                    assertTrue(label, f.bubble)
                    assertTrue(label, f.pressed)
                }
                for (blank in frames.subList(ribbon - blanks, ribbon)) {
                    assertFalse(label, blank.bubble)
                    assertFalse(label, blank.pressed)
                    assertFalse(label, blank.ribbon)
                }
                assertFalse(label, frames[ribbon].bubble)
                assertFalse(label, frames[ribbon].pressed)
                // Let go from its own callback, or at once in the frame of recognition, in the blank's first frame.
                assertEquals(label, frames[ribbon - blanks].time, r24.letGoFrames[n])
            }
            assertTrue(r24.frames.none { it.drawn && it.bubble && it.ribbon })
            assertEquals(2, r24.letGoFrames.size)
            // The frames r24 draws that r22 (the key let go at the show) did not: the blank frames, at most.
            val drawn24 = r24.frames.filter { it.drawn }.map { it.time }.toSet()
            val drawn22 = r22.frames.filter { it.drawn }.map { it.time }.toSet()
            assertTrue("phase $phase lag $lag: ${drawn24 - drawn22}", (drawn24 - drawn22).all { it in r24.letGoFrames })
        }
        fun ranges(o: List<Onset>): String {
            fun r(f: (Onset) -> Number) = o.map { f(it).toLong() }.let { "${it.min()}-${it.max()}" }
            return "${r { it.previewFrames }} previews, span ${r { it.span }} / blank ${r { it.blank }} / touch->trail ${r { it.trail }} ms"
        }
        for (w in 0..2) for (i in 0..1) summary[w].add(ranges(stats[w][i]))
        return summary
    }

    /**
     * At 60 Hz, every phase, the overlay drawn at its vsync or 3 ms after it: [checkOneFrameEarly]; r24's blank
     * is one frame (16-17 ms on the whole-ms vsync clock).
     */
    @Test fun theKeyLetsGoOneFrameBeforeTheRibbonsFirstAt60Hz() {
        val s = checkOneFrameEarly(1000.0 / 60, phases = 17, drawLags = longArrayOf(0L, 3L))
        for (i in 0..1) {
            println("rec_glide stroke ${i + 1} at 60 Hz, every phase: key let go at the show (r22) ${s[0][i]}; held to the ribbon (r23) ${s[1][i]}; let go a frame before it (r24) ${s[2][i]}")
        }
    }

    /**
     * A glide cancelled during the trail's hold (ACTION_CANCEL), before the frame its key would let go in:
     * the key face and bubble go at once (the machine's cancel), no ribbon shows, and the let-go callback
     * that comes later lets nothing go.
     */
    @Test fun aGlideCancelledInTheHoldLetsGoAtOnce() {
        for (phase in 0 until 17) {
            val rig = VsyncRig(holdKey = true, g0 = 1_000.0 - phase)
            val stroke = GlideTestKit.uinputGlide("hello", t0 = 1_000L)
            val s = stroke.samples
            rig.down(s.xs[0], s.ys[0], 1_000L, handledLag = 0L)
            val batches = GlideTestKit.frameBatches(s, phase = rig.phaseFor(1_000L))
            var b = 0
            while (rig.shownAt.isEmpty()) rig.moves(batches[b++])
            val cancelAt = rig.shownAt.single() + 5
            rig.cancel(cancelAt)
            rig.advance(cancelAt + 200, inclusive = true)
            val after = rig.frames.filter { it.time > cancelAt }
            val label = "phase $phase: ${after.take(4)}"
            assertTrue(label, after.none { it.bubble || it.pressed || it.ribbon })
            assertEquals(label, emptyList<Long>(), rig.letGoFrames)
            val touch = rig.frames.first { it.time >= 1_000L && it.bubble }.time
            assertTrue(label, rig.frames.filter { it.time in touch until cancelAt }.all { it.bubble && it.pressed })
        }
    }

    /**
     * At 120 and 90 Hz the blank is two frames, as long as one at 60 Hz ([checkOneFrameEarly]), with the
     * overlay drawn 0, 2 or 4 ms after its vsync: the let-go frame's draw stays clear of the hold's end, so
     * the ribbon's first frame does not move (with one frame at 120 Hz the let-go frame, three frames of
     * 8.33 ms after the frame of recognition, would be drawn at the hold's end and show the ribbon early).
     */
    @Test fun theKeyLetsGoOneFrameBeforeTheRibbonsFirstAt90And120Hz() {
        for (hz in listOf(90.0, 120.0)) {
            assertEquals(2, GlideKeyHold.blankFrames((1000.0 / hz).toFloat()))
            val s = checkOneFrameEarly(1000.0 / hz, phases = (1000.0 / hz).toInt() + 1, drawLags = longArrayOf(0L, 2L, 4L))
            for (i in 0..1) println("rec_glide stroke ${i + 1} at ${hz.toInt()} Hz: r22 ${s[0][i]}; r23 ${s[1][i]}; r24 ${s[2][i]}")
        }
    }

    /**
     * At 30 Hz the hold's end (25 ms after the frame of recognition) is less than a frame away: the frame of
     * recognition is the one before the ribbon's first, and the key lets go at once inside its draw, before
     * the bubbles are drawn (the bubble gone in it, the key face in the next frame, the ribbon's).
     */
    @Test fun atThirtyHzTheKeyLetsGoInTheFrameOfRecognition() {
        for (phase in 0 until 34) {
            val rig = VsyncRig(holdKey = true, g0 = 1_000.0 - phase, vsyncMs = 1000.0 / 30)
            recGlide(rig, 1_000L, 2_407L, 0L)
            for ((n, down) in listOf(0 to 1_000L, 1 to 2_407L)) {
                val frames = rig.frames.filter { it.time >= down }
                val ribbon = frames.indexOfFirst { it.ribbon }
                val blank = frames[ribbon - 1]
                val label = "30 Hz phase $phase stroke ${n + 1}: ${frames.subList(0, ribbon + 1)}"
                assertEquals(label, blank.time, rig.letGoFrames[n])
                assertFalse(label, blank.bubble)
                assertTrue(label, frames[ribbon - 2].bubble)
                assertFalse(label, frames[ribbon].pressed)
            }
        }
    }

    /**
     * [GlideKeyHold.letGoDelay] on its own: a frame (the display's interval; a 60 Hz frame's worth of them on a
     * faster display, rounded to whole ms) before the hold's end, never negative; at once when the frame
     * being drawn is the let-go frame.
     */
    @Test fun theLetGoIsPostedOneFrameBeforeTheHoldsEnd() {
        // 60 Hz: the frame of recognition drawn at its vsync (1000) or 6 ms later; the hold's end 25 ms after the draw.
        assertEquals(8L, GlideKeyHold.letGoDelay(holdEnd = 1_025L, frameTime = 1_000L, now = 1_000L, frameMs = 1000f / 60))
        assertEquals(8L, GlideKeyHold.letGoDelay(holdEnd = 1_031L, frameTime = 1_000L, now = 1_006L, frameMs = 1000f / 60))
        // 120 Hz: two frames (16.67 ms); 90 Hz: two (22.2 ms); 144 Hz: three (20.8 ms); 59.94 and 61 Hz: one.
        assertEquals(8L, GlideKeyHold.letGoDelay(holdEnd = 1_025L, frameTime = 1_000L, now = 1_000L, frameMs = 1000f / 120))
        assertEquals(3L, GlideKeyHold.letGoDelay(holdEnd = 1_025L, frameTime = 1_000L, now = 1_000L, frameMs = 1000f / 90))
        assertEquals(4L, GlideKeyHold.letGoDelay(holdEnd = 1_025L, frameTime = 1_000L, now = 1_000L, frameMs = 1000f / 144))
        assertEquals(listOf(1, 1, 1, 2, 2, 3), listOf(30f, 59.94f, 61f, 90f, 120f, 144f).map { GlideKeyHold.blankFrames(1000f / it) })
        // Less than a frame from the frame's vsync: now; past the vsync but not this frame's: the next frame (0).
        assertEquals(GlideKeyHold.NOW, GlideKeyHold.letGoDelay(holdEnd = 1_025L, frameTime = 1_000L, now = 1_000L, frameMs = 1000f / 30))
        assertEquals(GlideKeyHold.NOW, GlideKeyHold.letGoDelay(holdEnd = 1_017L, frameTime = 1_000L, now = 1_003L, frameMs = 1000f / 60))
        assertEquals(0L, GlideKeyHold.letGoDelay(holdEnd = 1_020L, frameTime = 1_000L, now = 1_010L, frameMs = 1000f / 60))
        // An unknown interval counts as 60 Hz.
        assertEquals(8L, GlideKeyHold.letGoDelay(holdEnd = 1_025L, frameTime = 1_000L, now = 1_000L, frameMs = 0f))
        assertEquals(1000f / 60, GlideKeyHold.frameMs(0f))
        assertEquals(1000f / 120, GlideKeyHold.frameMs(120f))
    }

    /**
     * A short slide recognised as a glide and lifted during the trail's hold with no word for it: handed
     * back as a key press, it keeps its bubble and press (moved to the letter it ended on) through to the
     * lift, which types that letter with the bubble lingering as a tap's does; the hold's end, when it
     * comes, lets nothing go. With the key let go at the show (r22) the bubble was gone from the show on.
     */
    @Test fun aShortSlideHandedBackKeepsItsBubble() {
        for (holdKey in listOf(true, false)) {
            val rig = VsyncRig(holdKey = holdKey, g0 = 1_000.0)
            rig.typed = false
            val g = kb.indexOf('g')
            val h = kb.indexOf('h')
            val y = kb.centerY[g]
            rig.down(kb.centerX[g], y, 1_000L, handledLag = 0L)
            // A fast slide to h: recognised as a glide, shown 50 ms after the touch-down.
            var t = 1_000L
            var x = kb.centerX[g]
            while (rig.shownAt.isEmpty() && t < 1_200L) {
                t += 4
                x = (x + 8f).coerceAtMost(kb.centerX[h])
                rig.moves(GlideTestKit.Batch(t, floatArrayOf(x), floatArrayOf(y), longArrayOf(t)))
            }
            val shown = rig.shownAt.single()
            val lift = shown + 10
            rig.up(x, y, lift)
            rig.advance(lift + 200, inclusive = true)
            val label = "holdKey $holdKey: ${rig.out.log}"
            assertTrue(label, rig.frames.none { it.ribbon })
            if (holdKey) {
                assertTrue(label, rig.frames.filter { it.time in 1_000L until lift }.all { it.bubble && it.pressed })
                // Retargeted to h if it was elsewhere, then typed with its bubble lingering.
                assertEquals(label, listOf("commit:$h", "linger"), rig.out.log.takeLast(2))
                assertFalse(label, rig.out.log.contains("hide"))
            } else {
                assertTrue(label, "hide" in rig.out.log)
                assertTrue(label, rig.frames.filter { it.time in shown + 17 until lift }.none { it.bubble })
            }
        }
    }

    /**
     * r23 review: a recognised glide lifted before its show was due (sooner than GlideInput.ONSET_MIN_MS
     * after the touch-down) shows at the lift and is handed back there: a short fast slide with no word
     * for it. GlideInput.up has let go of the pointer by then, so its show names no pointer and the key
     * never let go, with the key let go at the show (r22) as with the hold: both keep the bubble and press
     * a tap has, moved to the letter the slide ended on, and type that letter with the bubble lingering.
     * A rolled tap that never became a glide does the same. (A glide handed back after a show that came
     * before its lift: [aShortSlideHandedBackKeepsItsBubble].)
     */
    @Test fun aGlideShownAtItsLiftAndHandedBackKeepsItsBubbleAsBefore() {
        val g = kb.indexOf('g')
        val h = kb.indexOf('h')
        val y = kb.centerY[g]
        for (slide in listOf(false, true)) for (holdKey in listOf(true, false)) {
            val rig = VsyncRig(holdKey = holdKey, g0 = 1_000.0)
            rig.typed = false
            rig.down(kb.centerX[g], y, 1_000L, handledLag = 0L)
            var t = 1_000L
            var x = kb.centerX[g]
            // A rolled tap: a few px inside g. A slide: to h within 24 ms, quick enough to be recognised.
            val to = if (slide) kb.centerX[h] else kb.centerX[g] + kb.keyWidth / 4f
            while (x < to) {
                t += 4
                x = (x + if (slide) 12f else 3f).coerceAtMost(to)
                rig.moves(GlideTestKit.Batch(t, floatArrayOf(x), floatArrayOf(y), longArrayOf(t)))
            }
            val lift = t + 4
            assertTrue(lift < 1_000L + GlideInput.ONSET_MIN_MS)
            rig.up(x, y, lift)
            rig.advance(lift + 200, inclusive = true)
            val label = "slide $slide holdKey $holdKey: ${rig.out.log}"
            assertTrue(label, rig.frames.none { it.ribbon })
            val key = if (slide) h else g
            assertEquals(label, if (slide) listOf(lift) else emptyList(), rig.shownAt)
            assertEquals(label, listOf("show:$g") + (if (slide) listOf("show:$h") else emptyList()) + listOf("commit:$key", "linger"), rig.out.log)
            assertTrue(label, rig.frames.filter { it.time in 1_000L until lift }.all { it.bubble && it.pressed })
        }
    }

    /**
     * r23 review: KeyboardView lets the held key go in the hold-end frame's callback, before that frame
     * draws, without asking the trail whether the frame will draw the new stroke: it always does. The
     * stroke's first sample, the touch-down, goes into the ring at the show (GlideInput.show adds the path
     * so far), the frame of recognition marks every sample there is as had, and the hold-end frame's
     * ribbon reaches at least those, so it has ink however long the finger rested before sliding, however
     * fast the touch samples come, and however late either frame draws. (A frame drawn at the hold's end
     * before that callback runs, asked for by something else, is the ribbon's first instead: the
     * first-frame report lets the key go there, GlideTrail.onFirstFrame.)
     */
    @Test fun theHoldEndFrameAlwaysDrawsTheNewStroke() {
        var checked = 0
        for (restMs in longArrayOf(0L, 300L, 1_200L)) for (sampleMs in longArrayOf(1L, 4L, 8L)) {
            for (recLag in 0L..16L) for (drawLag in 0L..16L) {
                val p = TrailPoints(GlideTrail.CAPACITY)
                val down = 1_000L
                val show = down + restMs + GlideInput.ONSET_MIN_MS
                var x = 100f
                // GlideInput.show: the trail starts with the whole path so far, each point as old as its sample.
                p.start()
                p.add(x, 300f, down, 3f, 9f)
                var t = down + restMs
                while (t <= show) {
                    x += 2f
                    p.add(x, 300f, t, 3f, 9f)
                    t += sampleMs
                }
                // The frame of recognition: nothing of the stroke, nothing older; the hold-end frame asked for.
                val rec = show + recLag
                assertTrue(p.dropExpired(rec - TrailPoints.LIFETIME_MS))
                assertFalse(p.beginFrame(rec))
                assertEquals(0, p.shownSize)
                p.markShown()
                val end = p.holdEnd
                assertTrue(end > rec)
                val now = end + drawLag
                while (t < now) {
                    x += 2f
                    p.add(x, 300f, t, 3f, 9f)
                    t += sampleMs
                }
                // GlideTrail.draw at the hold-end frame: something to draw.
                val label = "rest $restMs sample $sampleMs rec +$recLag draw +$drawLag"
                assertTrue(label, p.dropExpired(now - TrailPoints.LIFETIME_MS))
                assertTrue(label, p.beginFrame(now))
                assertTrue(label, p.shownSize > 0 || (p.restTime != TrailPoints.NO_REST && !p.holding))
                checked++
            }
        }
        assertEquals(9 * 17 * 17, checked)
    }

    /** [GlideKeyHold] itself: held from the show with a ribbon to come, let go once; none without a ribbon, none once dropped. */
    @Test fun theKeyHoldLetsGoOnce() {
        val hold = GlideKeyHold()
        assertFalse(hold.shown(3, ribbonFollows = true))
        assertEquals(3, hold.held)
        assertEquals(3, hold.letGo())
        assertEquals(GlideKeyHold.NONE, hold.letGo())
        // The trail off or no overlay: the key lets go at the show, nothing held.
        assertTrue(hold.shown(4, ribbonFollows = false))
        assertEquals(GlideKeyHold.NONE, hold.letGo())
        // Handed back (or a new touch-down with no glide in progress): nothing to let go at the hold's end.
        hold.shown(5, ribbonFollows = true)
        hold.drop()
        assertEquals(GlideKeyHold.NONE, hold.letGo())
    }

    /**
     * The posted let-go (KeyboardView.glideKeyLetGo) lets go only the show it was armed for: one left posted
     * by a glide that lifted, was cancelled or handed back never lets a later glide's held key go early.
     */
    @Test fun aStaleLetGoNeverLetsALaterGlidesKeyGo() {
        val hold = GlideKeyHold()
        // Armed for its own show: it lets go once, then nothing.
        hold.shown(1, ribbonFollows = true)
        hold.arm()
        assertEquals(1, hold.letGoArmed())
        assertEquals(GlideKeyHold.NONE, hold.letGoArmed())
        // Not armed (the let-go ran at once, or none was posted): the callback lets nothing go, the hold
        // end and the first-frame report still do.
        hold.shown(2, ribbonFollows = true)
        assertEquals(GlideKeyHold.NONE, hold.letGoArmed())
        assertEquals(2, hold.held)
        assertEquals(2, hold.letGo())
        // Armed, then the glide ended and a new touch-down dropped it; the next glide shows and holds its key.
        hold.shown(3, ribbonFollows = true)
        hold.arm()
        hold.drop()
        hold.shown(4, ribbonFollows = true)
        assertEquals(GlideKeyHold.NONE, hold.letGoArmed())
        assertEquals(4, hold.held)
        // Armed, then the next glide showed without a drop: the old callback is not its own either.
        hold.arm()
        hold.shown(5, ribbonFollows = true)
        assertEquals(GlideKeyHold.NONE, hold.letGoArmed())
        assertEquals(5, hold.held)
        // Armed, then the hold end or the first-frame report let go first: the callback finds nothing.
        hold.arm()
        assertEquals(5, hold.letGo())
        assertEquals(GlideKeyHold.NONE, hold.letGoArmed())
        // Nothing held: arming arms nothing.
        hold.arm()
        hold.shown(6, ribbonFollows = true)
        assertEquals(GlideKeyHold.NONE, hold.letGoArmed())
    }

    private companion object {
        const val HEAD = 36f
    }
}
