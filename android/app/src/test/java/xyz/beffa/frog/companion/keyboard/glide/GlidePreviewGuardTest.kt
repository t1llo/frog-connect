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
 * ([VsyncRig]).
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
     * order, the touch events and timers due by then, the hold-end callback (the key lets go there, the
     * keys redrawn in that frame), and the overlay's draw.
     */
    private inner class VsyncRig(private val holdKey: Boolean, private val g0: Double, private val vsyncMs: Double = 1000.0 / 60) {
        val out = Screen()
        val machine = KeyTouchMachine(Letters(), out, TouchConfig(3f))
        private val timer = GlideTestKit.GlideTimer()
        private val keyHold = GlideKeyHold()
        private val points = TrailPoints(GlideTrail.CAPACITY)
        private val holdFrames = TrailHoldFrames()
        private var drawing = false
        private var frameAsked = false
        private var holdEndAt = TrailHoldFrames.NONE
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

        private fun letGo() {
            // KeyboardView.letGoGlideKey.
            val id = keyHold.ribbonFrame()
            if (id == GlideKeyHold.NONE || !glide.isGlidingPointer(id) || !glide.isShown) return
            machine.glideShown(id)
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

        /** One vsync: the hold-end callback when due, then the overlay's draw if anything asked for one. */
        private fun frame(v: Long) {
            out.now = v
            // Animation: the hold-end callback (KeyboardView.glideTrailHoldEnd): the key lets go, the overlay draws.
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
            // Traversal: GlideTrail.draw, then the bubbles.
            var ribbon = false
            var next = false
            if (points.dropExpired(v - TrailPoints.LIFETIME_MS)) {
                points.beginFrame(v)
                val at = holdFrames.requestAt(points.holdEnd, canAsk = true)
                if (at != TrailHoldFrames.NONE) holdEndAt = v + TrailHoldFrames.delay(at, v)
                val any = points.shownSize > 0 || (points.restTime != TrailPoints.NO_REST && !points.holding)
                if (!any) {
                    points.markShown()
                } else {
                    points.forEachPiece { _, _, _, _, time -> if (time >= strokeFrom && TrailPoints.widthAt(v - time, HEAD) > 0f) ribbon = true }
                    points.drawFrame(v, HEAD, 1f) { _, _, _, _, _, _ -> }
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
            for (b in GlideTestKit.frameBatches(s, phase = rig.phaseFor(down))) rig.moves(b)
            rig.up(s.xs.last(), s.ys.last(), stroke.liftAt)
            rig.advance(stroke.liftAt + 400, inclusive = true)
            onsets.add(onset(rig.frames, down))
        }
        return onsets
    }

    /**
     * r23: rec_glide's strokes ('hello', then 'world' 700 ms after its lift, with its trail still ageing),
     * a sample every 7-8 ms, replayed at 60 Hz with the touch-down at every phase of the vsync and handled
     * 0 or 6 ms late. The key's bubble is on screen in every frame from the touch-down to the one before the
     * ribbon's first, and gone in that one (blank 0, at most a frame), never in a drawn frame with the
     * ribbon; its key face lets go in the same frame. The ribbon's first frame is where it was when the key
     * let go at the show (r22: the bubble gone from the frame of recognition on, a 33 ms blank), and no
     * frame more is drawn in the trail's hold.
     */
    @Test fun theBubbleStaysUntilTheFrameBeforeTheRibbonsFirstAt60Hz() {
        val before = Array(2) { ArrayList<Onset>() }
        val after = Array(2) { ArrayList<Onset>() }
        for (lag in longArrayOf(0L, 6L)) for (phase in 0 until 17) {
            val g0 = 1_000.0 - phase
            val base = VsyncRig(holdKey = false, g0 = g0)
            val held = VsyncRig(holdKey = true, g0 = g0)
            val was = recGlide(base, 1_000L, 2_407L, lag)
            val now = recGlide(held, 1_000L, 2_407L, lag)
            for (i in 0..1) {
                val label = "stroke ${i + 1} phase $phase lag $lag: before $was, after $now"
                // The trail is untouched: its first ribbon frame, and every frame drawn up to it but those
                // the bubble's own changes ask for.
                assertEquals(label, was[i].ribbonAt, now[i].ribbonAt)
                assertTrue(label, now[i].blank in 0L..17L)
                assertTrue(label, now[i].previewFrames >= 2)
                assertTrue(label, now[i].span > was[i].span)
            }
            for (i in 0..1) {
                before[i].add(was[i])
                after[i].add(now[i])
            }
            for ((rig, down) in listOf(held to 1_000L, held to 2_407L)) {
                val frames = rig.frames.filter { it.time >= down }
                val first = frames.first { it.ribbon }
                val touch = frames.first { it.bubble }
                // Every vsync from the touch-down's first frame to the one before the ribbon's first shows the
                // bubble and the pressed key; the ribbon's first shows neither.
                for (f in frames.filter { it.time >= touch.time && it.time < first.time }) {
                    assertTrue("bubble at ${f.time} (ribbon ${first.time})", f.bubble)
                    assertTrue("key face at ${f.time}", f.pressed)
                }
                assertFalse(first.bubble)
                assertFalse(first.pressed)
                // Never a drawn frame with both.
                assertTrue(rig.frames.none { it.drawn && it.bubble && it.ribbon })
            }
            // No frame drawn in the hold that the key-let-go-at-the-show replay did not draw.
            val drawnHeld = held.frames.filter { it.drawn }.map { it.time }.toSet()
            val drawnBase = base.frames.filter { it.drawn }.map { it.time }.toSet()
            assertTrue("phase $phase lag $lag: ${drawnHeld - drawnBase}", (drawnHeld - drawnBase).isEmpty())
        }
        fun ranges(o: List<Onset>): String {
            fun r(f: (Onset) -> Number) = o.map { f(it).toLong() }.let { "${it.min()}-${it.max()}" }
            return "${r { it.previewFrames }} previews, span ${r { it.span }} / blank ${r { it.blank }} / touch->trail ${r { it.trail }} ms"
        }
        for (i in 0..1) {
            println("rec_glide stroke ${i + 1} at 60 Hz, every phase: key let go at the show (r22) ${ranges(before[i])}; held to the ribbon (r23) ${ranges(after[i])}")
        }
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
        assertEquals(3, hold.ribbonFrame())
        assertEquals(GlideKeyHold.NONE, hold.ribbonFrame())
        // The trail off or no overlay: the key lets go at the show, nothing held.
        assertTrue(hold.shown(4, ribbonFollows = false))
        assertEquals(GlideKeyHold.NONE, hold.ribbonFrame())
        // Handed back (or a new touch-down with no glide in progress): nothing to let go at the hold's end.
        hold.shown(5, ribbonFollows = true)
        hold.drop()
        assertEquals(GlideKeyHold.NONE, hold.ribbonFrame())
    }

    private companion object {
        const val HEAD = 36f
    }
}
