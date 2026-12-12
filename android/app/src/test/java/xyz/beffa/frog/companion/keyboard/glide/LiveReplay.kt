package xyz.beffa.frog.companion.keyboard.glide

import xyz.beffa.frog.companion.keyboard.GlideInput
import xyz.beffa.frog.companion.keyboard.GlideStroke
import xyz.beffa.frog.companion.keyboard.GlideTrail
import xyz.beffa.frog.companion.keyboard.ShiftState
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import kotlin.math.ceil

/**
 * A glide's live words as the device puts them on the strip, on a test clock: the touch samples handed
 * to [GlideInput] in their batches, its live updates decoded one at a time on a worker taking [Run]'s
 * decode time each (a request still waiting replaced by a newer one, a result handed over only as
 * [GlideLiveRequests] allows), each result read by [GlideLiveGuess] and held by [GlideLiveOnset] until
 * the frame after the ribbon's first, a word [GlideLiveGuess.dueAt] keeps waiting shown when it is due,
 * and the strip drawn at 60 Hz vsyncs, as FrogKeyboardService and KeyboardView do it:
 * - vsyncs at the frame batches' times ([GlideTestKit.frameBatches]: the DOWN plus whole ms, [phase] on);
 * - the ribbon: the glide shows at a move or a timer, the frame of recognition is the next vsync (or
 *   that move's own), the trail holds [TrailPoints.RECOGNITION_EMPTY_MS] from it, the first vsync after
 *   draws the ribbon ([GlideLiveOnset.trailFirstFrame]), and the one after that runs [GlideLiveOnset.frame];
 * - a word shown from a frame callback is drawn in that frame, any other at the next vsync.
 *
 * [Run.shown] are the strip's live words with the vsync each was first drawn in, as recording_metrics
 * reads them off the recording's frames.
 */
class LiveReplay(
    private val kb: GlideKeyboard,
    private val decoder: GestureDecoder,
    private val beginnings: GestureDecoder?,
) {
    /** A live word on the strip from the vsync at [at] (ms). */
    class Shown(val at: Long, val word: String)

    /**
     * A replayed glide: the DOWN and the lift (ms), the strip's live words ([shown]), the words
     * [GlideLiveGuess] decided as the updates came ([decided]), every answer it gave to a decode or a due
     * call ([answers], null to keep what is shown), and what the lift typed with its alternatives.
     */
    class Run(
        val down: Long,
        val lift: Long,
        val shown: List<Shown>,
        val decided: List<Pair<Long, String>>,
        val answers: List<Pair<Long, String?>>,
        val typed: String?,
        val offered: List<String>,
    ) {
        val words: List<String> get() = shown.map { it.word }

        /** recording_metrics' live_holds over the stroke, from the DOWN to the lift. */
        val holds: LiveGate.Holds
            get() = LiveGate.liveHolds(shown.map { LiveGate.State(it.at / 1000.0) }, down / 1000.0, lift / 1000.0)

        /** The words with their times from the DOWN: "100:hg 217:he ...". */
        override fun toString(): String = shown.joinToString(" ") { "${it.at - down}:${it.word}" } + " -> $typed"
    }

    /**
     * Replays [stroke] (its samples handed over in its batches, lifted at its [GlideTestKit.PacedStroke.liftAt])
     * with live decodes of [decodeMs] each, in [languages] ([GlideLiveGuess.reset]), [hidden] the words the
     * strip must not show, [context] the next-word context, vsyncs [phase] ms after the DOWN and
     * [frameMs] apart (the emulator's compositor draws at 30 Hz), the DOWN handed to the view [handledLag]
     * ms after its event time ([GlideInput.down]'s handledAt), and the main thread busy for [mainBusyMs]
     * after the DOWN, so that the moves of that time reach it together at its end (r22c's light
     * rec_glide: stroke 2's moves came in a burst after the strip's work for stroke 1's lift).
     */
    fun run(
        stroke: GlideTestKit.PacedStroke,
        decodeMs: Long = 0L,
        languages: List<SuggestionLanguage> = listOf(SuggestionLanguage.EN),
        hidden: (String) -> Boolean = { false },
        context: GestureDecoder.Context? = null,
        phase: Double = 0.0,
        handledLag: Long = 0L,
        frameMs: Double = 1000.0 / 60,
        mainBusyMs: Long = 0L,
    ): Run {
        val s = stroke.samples
        val down = s.ts[0]
        fun vsync(k: Int): Long = down + ceil(phase + k * frameMs).toLong()
        /** The first vsync at or after [t]. */
        fun vsyncFrom(t: Long): Long {
            var k = 0
            while (vsync(k) < t) k++
            return vsync(k)
        }

        val shown = ArrayList<Shown>()
        val decided = ArrayList<Pair<Long, String>>()
        val answers = ArrayList<Pair<Long, String?>>()
        var typed: String? = null
        var offered = emptyList<String>()
        var now = down
        val guess = GlideLiveGuess()
        val timer = GlideTestKit.GlideTimer()
        val requests = GlideLiveRequests<GlideStroke>()

        // The worker: the stroke it decodes (with its ticket) and when it is done, and the one waiting.
        var running: Pair<GlideStroke, Int>? = null
        var runningStart = 0L
        var runningEnd = Long.MAX_VALUE
        var waiting: Pair<GlideStroke, Int>? = null
        // The main thread's pending work: the onset's frame callback and cap, the due word, a strip rebuild.
        var onsetFrameAt = Long.MAX_VALUE
        var capAt = Long.MAX_VALUE
        var dueAt = Long.MAX_VALUE
        var stripAt = Long.MAX_VALUE
        // The ribbon: the frame its hold ends in (its first), then reported.
        var ribbonAt = Long.MAX_VALUE
        // The live word last given to the strip, and the one drawn.
        var live: String? = null
        var drawn: String? = null
        lateinit var input: GlideInput

        fun startWorker(item: Pair<GlideStroke, Int>) {
            running = item
            runningStart = now
            runningEnd = now + decodeMs
        }

        fun decode(st: GlideStroke, time: Long): GlideLiveGuess.Decode =
            GlideLiveGuess.decode(decoder, beginnings, kb, st.xs, st.ys, st.size, context, time, st.ts)

        fun scheduleDue() {
            dueAt = if (guess.dueAt == GlideLiveGuess.NO_TIME) Long.MAX_VALUE else maxOf(guess.dueAt, now)
        }

        val onset = GlideLiveOnset(object : GlideLiveOnset.Host {
            override fun postFrame() {
                onsetFrameAt = vsyncFrom(now + 1)
            }
            override fun cancelFrame() {
                onsetFrameAt = Long.MAX_VALUE
            }
            override fun postCap(time: Long) {
                capAt = time
            }
            override fun cancelCap() {
                capAt = Long.MAX_VALUE
            }
            override fun showLive(word: String, thisFrame: Boolean) {
                if (live == word) return
                live = word
                // The strip's clock counts from here (FrogKeyboardService's showGlideLive).
                guess.reachedStrip(now)
                scheduleDue()
                if (thisFrame) {
                    drawn = word
                    shown.add(Shown(now, word))
                    stripAt = Long.MAX_VALUE
                } else {
                    stripAt = minOf(stripAt, vsyncFrom(now))
                }
            }
            override fun wordNow(): String? {
                if (!input.isGliding) return null
                // No stroke without its decode back: the word decided whose turn has come, if one waits
                // (FrogKeyboardService's glideLiveWordNow).
                val st = requests.takeNow() ?: return guess.due(now).also {
                    scheduleDue()
                    if (it != null) {
                        answers.add(now to it)
                        decided.add(now to it)
                    }
                }
                waiting = null
                val w = guess.next(decode(st, now), now)
                scheduleDue()
                answers.add(now to w)
                if (w != null) decided.add(now to w)
                return w
            }
        })

        val host = object : GlideInput.Host {
            override val shift = ShiftState.OFF
            override fun glideKeyboard(): GlideKeyboard = kb
            override fun onGlideStarted(pointerId: Int) = Unit
            override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
            override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) = Unit
            override fun glideTrail(offset: FloatArray): GlideTrail? = null
            override fun invalidateTrail() = Unit
            override fun onGlideShown(pointerId: Int) {
                // The frame of recognition (this move's own vsync, or the next), the hold, then the ribbon.
                ribbonAt = vsyncFrom(vsyncFrom(now) + TrailPoints.RECOGNITION_EMPTY_MS)
            }
        }
        input = GlideInput(host)
        input.listener = object : GlideInput.Listener {
            override fun onGlideStart() {
                guess.reset(languages, hidden)
                input.liveCadence = SuggestionLanguage.GSW !in languages
                requests.cancel()
                running = null
                waiting = null
                runningEnd = Long.MAX_VALUE
                onset.end()
                dueAt = Long.MAX_VALUE
            }
            override fun onGlideShown() = onset.shown(now)
            override fun onGlideTrailFirstFrame() = onset.trailFirstFrame()
            override fun onGlideUpdate(stroke: GlideStroke) {
                val item = stroke to requests.request(stroke)
                if (running == null) startWorker(item) else waiting = item
            }
            override fun onGlideEnd(stroke: GlideStroke): Boolean {
                onset.end()
                requests.cancel()
                dueAt = Long.MAX_VALUE
                val all = decoder.decodeWithAlternatives(stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context).map { it.word }
                typed = all.firstOrNull()
                offered = all
                return true
            }
            override fun onGlideCancel() {
                onset.end()
                requests.cancel()
                dueAt = Long.MAX_VALUE
            }
        }
        input.enabled = true
        input.down(0, s.xs[0], s.ys[0], down, letterKey = true, handledAt = down + handledLag)

        /** Runs everything due up to [to] in time order, the vsync's own work last at its time. */
        fun advance(to: Long) {
            while (true) {
                val timerAt = if (timer.at == GlideInput.NO_TIMER) Long.MAX_VALUE else timer.at
                val t = minOf(minOf(timerAt, runningEnd, dueAt, capAt), minOf(onsetFrameAt, ribbonAt, stripAt))
                if (t > to) break
                now = t
                when (t) {
                    runningEnd -> {
                        val (st, ticket) = running!!
                        running = null
                        runningEnd = Long.MAX_VALUE
                        val result = decode(st, runningStart)
                        if (requests.deliver(ticket) && input.isGliding) {
                            val w = guess.next(result, now)
                            scheduleDue()
                            answers.add(now to w)
                            if (w != null) {
                                decided.add(now to w)
                                onset.word(w)
                            }
                        }
                        waiting?.let {
                            waiting = null
                            startWorker(it)
                        }
                    }
                    timerAt -> timer.runUntil(input, t)
                    // The onset's frame callback runs before a due word's message at the same ms (the
                    // Choreographer's frame jumps the queue): it must find that word itself ([wordNow]).
                    onsetFrameAt -> {
                        onsetFrameAt = Long.MAX_VALUE
                        onset.frame()
                    }
                    dueAt -> {
                        dueAt = Long.MAX_VALUE
                        if (input.isGliding) {
                            val w = guess.due(now)
                            scheduleDue()
                            answers.add(now to w)
                            if (w != null) {
                                decided.add(now to w)
                                onset.word(w)
                            }
                        }
                    }
                    capAt -> {
                        capAt = Long.MAX_VALUE
                        onset.cap()
                    }
                    ribbonAt -> {
                        ribbonAt = Long.MAX_VALUE
                        if (input.isShown) input.listener?.onGlideTrailFirstFrame()
                    }
                    stripAt -> {
                        stripAt = Long.MAX_VALUE
                        val w = live
                        if (w != null && w != drawn) {
                            drawn = w
                            shown.add(Shown(now, w))
                        }
                    }
                }
            }
            now = to
        }

        var x = s.xs[0]
        var y = s.ys[0]
        for (b0 in stroke.batches) {
            val b = if (b0.at < down + mainBusyMs) GlideTestKit.Batch(down + mainBusyMs, b0.xs, b0.ys, b0.ts) else b0
            advance(b.at - 1)
            now = b.at
            if (input.startMove(0, blocked = false)) {
                for (i in 0 until b.size) input.sample(b.xs[i], b.ys[i], b.ts[i])
                input.finishMove(b.ts[b.size - 1])
            }
            x = b.xs[b.size - 1]
            y = b.ys[b.size - 1]
            advance(b.at)
        }
        advance(stroke.liftAt - 1)
        now = stroke.liftAt
        input.up(0, x, y, stroke.liftAt)
        return Run(down, stroke.liftAt, shown, decided, answers, typed, offered)
    }
}
