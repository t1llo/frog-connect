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

    /**
     * r22d's rec_glide stroke 2 ('world' after 'hello', the scripted path [GlideTestKit.recGlideStroke]
     * draws), from the recordings' frames, in ms from the touch (the first frame with the key preview).
     * Frog's frames came in pairs about 16 ms apart with 40 to 95 ms between pairs (Gboard's every 15 to
     * 48 ms): its main thread was busy between them, from about 90 ms in dark and 180 ms in light.
     */
    object R22dStroke2 {
        val FROG_FRAMES_LIGHT = longArrayOf(-34, 0, 26, 50, 75, 111, 133, 167, 184, 225, 244, 284, 300, 315, 362, 374, 426, 442, 500, 516, 582, 598, 661, 677, 747, 765, 834, 851)
        val FROG_FRAMES_DARK = longArrayOf(-32, 0, 23, 44, 70, 83, 131, 149, 187, 205, 252, 265, 314, 330, 379, 392, 442, 458, 516, 533, 628, 662, 731, 785, 812, 893)

        /** Frog's live word as recorded, (first frame showing it, word). */
        val FROG_LIGHT = listOf(133L to "we", 374L to "work", 582L to "world")
        val FROG_DARK = listOf(131L to "we", 314L to "would", 442L to "work", 628L to "world")

        /** Gboard's changes before the lift ("we WI Wii wit with workhorse" light, "we WI would world work world" dark). */
        val GBOARD_LIGHT_MS = listOf(115, 212, 326, 406, 532, 706)
        val GBOARD_DARK_MS = listOf(76, 186, 307, 433, 539, 650)

        /** recording_metrics' LIVE HOLD gate on this stroke: Gboard's longest hold + 17 ms. */
        const val HOLD_GATE_LIGHT = 266.0
        const val HOLD_GATE_DARK = 321.0

        /** How far (ms) the recording's touch frame comes after the DOWN, as the replays that reproduce it take it. */
        const val SCREEN_MS = 30L

        /**
         * recording_metrics' LIVE CHANGES gate on the first change, Gboard's usual one + 17 ms: 115 ms light
         * (r21c 124 and 111, r22c 115 and 123); r22d dark's 76 is an outlier no replay of Frog's onset reaches.
         */
        const val FIRST_GATE_MS = 115L + 17L

        /** One [LiveReplay.run] timing: the worker's first decode, the rest, the touch-down's lag, the vsync phase, and whether the next-word context is there. */
        class Timing(val firstDecodeMs: Long, val decodeMs: Long, val handledLag: Long, val phase: Double, val context: Boolean) {
            override fun toString(): String = "first decode $firstDecodeMs, decodes $decodeMs, +$handledLag, vsync +$phase${if (context) ", context" else ""}"
        }

        /**
         * Every timing of a grid (the first decode 50, 120, 170, 200, 230, 260 or 290 ms, decodes of 33, 50 and
         * 66 ms, the touch-down handled 0, 15 or 30 ms late, vsyncs 0, 5 or 11 ms after the DOWN, with and
         * without the context) under which the code before r23 (gboard/r23-base) gives the dark recording's
         * stroke 2 frame for frame with [busy] of [FROG_FRAMES_DARK] ([seen]: "131:we 314:would 442:work
         * 628:world"); 18 of 378. Light has none: its words come back ("we work world") only with "work" 52 ms
         * or more late (426 against 374), so no light replay reproduces the device.
         */
        val DARK_REPLAYS = listOf(
            Timing(50, 50, 15, 11.0, false), Timing(50, 50, 15, 11.0, true),
            Timing(120, 33, 15, 5.0, false), Timing(120, 33, 15, 5.0, true),
            Timing(120, 33, 15, 11.0, false), Timing(120, 33, 15, 11.0, true),
            Timing(120, 33, 30, 5.0, false), Timing(120, 33, 30, 5.0, true),
            Timing(120, 50, 30, 0.0, false),
            Timing(170, 33, 15, 5.0, false), Timing(170, 33, 15, 5.0, true),
            Timing(170, 33, 15, 11.0, false), Timing(170, 33, 15, 11.0, true),
            Timing(170, 50, 15, 0.0, false), Timing(170, 50, 30, 0.0, false), Timing(170, 66, 30, 0.0, false),
            Timing(200, 33, 15, 0.0, false), Timing(200, 50, 15, 0.0, false),
        )

        /**
         * The main thread busy between [frames]' pairs, for [LiveReplay.run]'s mainBusy (ms from the DOWN):
         * from just after a frame followed by a gap of 40 ms or more (past the first 60 ms) to a frame
         * before the next one, the screen [SCREEN_MS] behind the DOWN.
         */
        fun busy(frames: LongArray): List<LongRange> =
            (1 until frames.size).filter { frames[it] - frames[it - 1] >= 40 && frames[it - 1] >= 60 }
                .map { (frames[it - 1] + 1 + SCREEN_MS) until (frames[it] - 16 + SCREEN_MS) }

        /** [run]'s changes as the recording would show them: (the first of [frames] showing each, word). */
        fun seen(run: LiveReplay.Run, frames: LongArray): List<Pair<Long, String>> = run.shown.map { s ->
            val t = s.at - run.down - SCREEN_MS
            (frames.firstOrNull { it >= t } ?: t) to s.word
        }
    }

    /**
     * r23c's rec_glide (the recordings of Dec 12), stroke 1 'hello' and stroke 2 'world' after it, light and
     * dark, in ms from the touch (the first frame with the key preview; the touch at 1.928, 1.926, 3.371 and
     * 3.369 s and the trail's first frame at 2.027, 2.008, 3.446 and 3.443 s into the recordings). Frog's
     * frames came in pairs about 16 ms apart with gaps between, as r22d's did ([R22dStroke2.busy],
     * [R22dStroke2.seen]); each [Stroke]'s [Stroke.timing] replays it on the code before r24
     * (gboard/r24-base): the uinput glide ([GlideTestKit.uinputGlide]) of [Stroke.strokeMs], frame batches
     * at its vsync phase, the stroke's own busy spans. Stroke 1 (both themes) and stroke 2 dark come back
     * word for word, each word at its recorded frame or the next one: "hg he hey", the 4-letter prefix of
     * hello and "hello"; "we would work world". Stroke 2 light is only approximate: no timing reproduces
     * it (see [STROKES]).
     */
    object R23c {
        val FRAMES_S1_LIGHT = longArrayOf(0, 30, 52, 99, 128, 150, 194, 214, 266, 281, 354, 374, 424, 436, 508, 544, 607, 631, 709, 744, 797, 813, 874, 890, 945, 977)
        val FRAMES_S1_DARK = longArrayOf(0, 22, 60, 82, 121, 138, 175, 193, 237, 257, 305, 322, 373, 386, 443, 480, 511, 542, 583, 603, 673, 687, 760, 792, 839, 875, 907, 951, 986)
        val FRAMES_S2_LIGHT = longArrayOf(-28, 0, 20, 58, 76, 121, 139, 180, 203, 251, 272, 320, 339, 388, 407, 462, 480, 540, 557, 620, 639, 682, 727, 743, 815, 831, 903, 922, 987)
        val FRAMES_S2_DARK = longArrayOf(-26, 0, 29, 57, 74, 116, 152, 171, 216, 245, 278, 296, 362, 384, 438, 460, 525, 545, 620, 638, 720, 738, 810, 828, 896, 913, 977, 993)

        /** recording_metrics' LIVE HOLD gates on r23c: Gboard's longest hold + 17 ms, and the shortest gap min(79, Gboard's shortest). */
        const val HOLD_GATE_LIGHT = 303.0
        const val HOLD_GATE_DARK = 292.0
        const val GAP_GATE_LIGHT = 61.0
        const val GAP_GATE_DARK = 79.0

        /**
         * One recorded stroke: its [word], [theme], [frames], Frog's changes as recorded ([frogMs]) and
         * Gboard's ([gboardMs]), the gates, and the replay timing that reproduces Frog's ([strokeMs], [timing]).
         */
        class Stroke(
            val word: String,
            val theme: String,
            val frames: LongArray,
            val frogMs: List<Long>,
            val gboardMs: List<Long>,
            val strokeMs: Int,
            val timing: R22dStroke2.Timing,
        ) {
            val dark: Boolean get() = theme == "dark"
            val holdGate: Double get() = if (dark) HOLD_GATE_DARK else HOLD_GATE_LIGHT
            val gapGate: Double get() = if (dark) GAP_GATE_DARK else GAP_GATE_LIGHT
            override fun toString(): String = "r23c $theme $word"
        }

        /**
         * The timing that replays three of the four strokes (stroke 1 in both themes, stroke 2 dark): a
         * 735 ms glide, the worker's first decode 120 ms and the rest 50, the touch-down handled 30 ms late,
         * vsyncs 5 ms after the DOWN. Stroke 2 light comes back with it only with "work" and "world" a frame
         * pair or more late (462 and 639 against 407 and 557). Its own timing, a 700 ms glide with a first
         * decode of 200 ms, decodes of 33 and the touch-down 15 ms late, is an approximation: "we would work
         * world" at 121, 272, 388 and 620, "world" 63 ms (two frame pairs) late. No timing of a grid of 378
         * (first decodes of 50 to 290 ms, decodes of 33 to 66, the touch-down 0 to 30 ms late, vsyncs 0 to 11
         * ms after the DOWN, glides of 700 and 735 ms) gives all four words within a frame pair on
         * gboard/r24-base; the closest are 63 ms off.
         */
        private val SHARED = R22dStroke2.Timing(120, 50, 30, 5.0, false)

        /** Frog's changes as recorded: hg he hey, the 4-letter prefix, hello; we would work world. Gboard's: hg he hey hello. */
        val STROKES = listOf(
            Stroke("hello", "light", FRAMES_S1_LIGHT, listOf(128, 266, 374, 544, 744), listOf(154, 256, 388, 464), 735, SHARED),
            Stroke("hello", "dark", FRAMES_S1_DARK, listOf(121, 237, 373, 443, 687), listOf(85, 199, 316, 482), 735, SHARED),
            Stroke("world", "light", FRAMES_S2_LIGHT, listOf(121, 272, 407, 557), listOf(144, 206, 358, 475, 626, 712), 700, R22dStroke2.Timing(200, 33, 15, 0.0, false)),
            Stroke("world", "dark", FRAMES_S2_DARK, listOf(116, 278, 460, 638), listOf(113, 226, 354, 442, 526), 735, SHARED),
        )

        /**
         * [stroke]'s replay as the recording would show it: the live changes ([R22dStroke2.seen]) and the
         * lift's frame, ms from the touch, judged by [LiveGate.liveHolds] from the touch to the lift.
         */
        fun seen(run: LiveReplay.Run, stroke: Stroke): Pair<List<Pair<Long, String>>, LiveGate.Holds> {
            val seen = R22dStroke2.seen(run, stroke.frames)
            val liftAt = run.lift - run.down - R22dStroke2.SCREEN_MS
            val lift = stroke.frames.firstOrNull { it >= liftAt } ?: liftAt
            val holds = LiveGate.liveHolds(seen.filter { it.first <= lift }.map { LiveGate.State(it.first / 1000.0) }, 0.0, lift / 1000.0)
            return seen to holds
        }
    }
}
