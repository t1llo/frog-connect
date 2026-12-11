package xyz.beffa.frog.companion.keyboard.glide

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * A fixed piece of decoder-like arithmetic (every trace point against every key, through sqrt and exp,
 * a set number of times), timed beside the decoder in the same JVM so a speed gate compares like with
 * like on any machine: the decoder's median over this one's says whether decoding got slower, wherever
 * the tests run. Never change it, or [GlideNoisyEvalTest]'s baseline ratio means nothing.
 */
object GlideTimingReference {
    private const val PASSES = 24

    fun work(kb: GlideKeyboard, xs: FloatArray, ys: FloatArray, count: Int): Float {
        var acc = 0f
        val inv = 1f / kb.keyWidth
        for (pass in 0 until PASSES) {
            val shift = pass * 0.01f
            for (i in 0 until count) {
                var best = Float.MAX_VALUE
                for (k in 0 until kb.size) {
                    val dx = (xs[i] - kb.centerX[k]) * inv + shift
                    val dy = (ys[i] - kb.centerY[k]) * inv
                    val d = sqrt(dx * dx + dy * dy)
                    if (d < best) best = d
                    acc += exp(-d)
                }
                acc += best
            }
        }
        return acc
    }

    /**
     * When Gboard's glide shows, frame by frame on r08's rec_glide (1080 x 2412 px, times on the frames'
     * clock), its `input motionevent`s [EVENT_MS] apart: about 62 px an event along h-e, 126 along w-o.
     * The start key's preview, at most one hop, one frame with nothing, then the trail from the start
     * key at the [SHOWN_AT_MOVE]th move event, about 80 ms and 1.2 to 2.4 key widths of path from the
     * touch-down: [GestureStartDetector]'s rule; GlideInput.ONSET_MIN_MS (50 ms since r20) comes before
     * that move at this pace, so it changes nothing here. GlideInputTest replays it.
     */
    object GboardOnset {
        /** One glide's onset: its previews (key, frame), the empty frame, the trail's first frame and its span in x. */
        class Run(
            val word: String,
            val dark: Boolean,
            val previews: List<Pair<Char, Double>>,
            val emptyAt: Double,
            val trailAt: Double,
            val trailX: IntRange,
        )

        val RUNS = listOf(
            Run("hello", dark = false, previews = listOf('g' to 0.757), emptyAt = 0.795, trailAt = 0.826, trailX = 482..665),
            Run("hello", dark = true, previews = listOf('h' to 0.754, 'g' to 0.787, 'g' to 0.811), emptyAt = 0.841, trailAt = 0.867, trailX = 504..665),
            Run("world", dark = false, previews = listOf('w' to 2.457, 'w' to 2.499, 'e' to 2.527, 'e' to 2.556), emptyAt = 2.581, trailAt = 2.612, trailX = 148..431),
        )

        const val EVENT_MS = 40L

        /** The move event after the touch-down at which the trail shows, in every run. */
        const val SHOWN_AT_MOVE = 2

        /** Previews besides the start key's before the trail. */
        const val HOPS = 1

        /** The first trail's path, in key widths, at most (Gboard's 1.2 to 2.4). */
        const val FIRST_TRAIL_MAX_KEYS = 2.5f

        /** The first live word ("we" on world, light) this long after the trail. */
        const val FIRST_LIVE_AFTER_TRAIL_MS = 35L

        /**
         * r08 Frog, for comparison (light 'hello'): previews g, r, e, y, j and k from 0.756 to 0.900 s, the
         * trail at 0.928 s, already spanning x 256-986 (dark: 0.942 s, x 256-871); its 110 ms floor after the
         * touch-down was fitted at Gboard's pace and let six keys go by at 20 ms per event.
         */
        const val R08_FROG_TRAIL_AT = 0.928
    }

    /**
     * Gboard's touch (its first key-preview frame) to first ribbon, ms, on the rec_glide captures whose
     * uinput script draws a sample every 7.3 ms ([GlideTestKit.uinputGlide]; recording_metrics' ONSET):
     * 'hello' then 'world', light then dark. Frog recognises both strokes 29 ms after the touch-down;
     * at round 19's 34 ms floor its own were 83 and 63 light, 81 and 54 dark (r19c), its dark 'world'
     * preview in one recorded frame where Gboard's was in two.
     */
    object GboardUinputOnset {
        val R18C_LIGHT = listOf(87, 86)
        val R18C_DARK = listOf(77, 111)
        val R19C_LIGHT = listOf(86, 95)
        val R19C_DARK = listOf(81, 99)

        val ALL: List<Int> = R18C_LIGHT + R18C_DARK + R19C_LIGHT + R19C_DARK

        /** Frog r19c at ONSET_MIN_MS = 34 ms, the same order. */
        val FROG_R19C_LIGHT = listOf(83, 63)
        val FROG_R19C_DARK = listOf(81, 54)

        /** The floor Frog's r19c ran with (GlideInput.ONSET_MIN_MS), ms. */
        const val FROG_R19C_FLOOR = 34L

        /** recording_metrics' ONSET gate: Frog's touch to trail within this of Gboard's, per stroke and theme. */
        const val GATE_MS = 17
    }
}
