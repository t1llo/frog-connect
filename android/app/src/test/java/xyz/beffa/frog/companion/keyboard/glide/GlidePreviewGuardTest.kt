package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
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
}
