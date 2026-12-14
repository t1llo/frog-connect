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
 * reads them off the recording's frames. [lexicons] are the indexes [decoder] decodes with, for the live
 * completion ([GlideLiveGuess.Decode.completions]), as GlideEngine hands them over; none for none.
 */
class LiveReplay(
    private val kb: GlideKeyboard,
    private val decoder: GestureDecoder,
    private val beginnings: GestureDecoder?,
    private val lexicons: List<GlideIndex> = emptyList(),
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
        /** Each decode [GlideLiveGuess.next] read, with when it was handed over and the answer it gave. */
        val decodes: List<Triple<Long, GlideLiveGuess.Decode, String?>> = emptyList(),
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
     * [frameMs] apart (60 Hz by default; 30 Hz for a device that draws every other vsync), the DOWN
     * handed to the view [handledLag] ms after its event time ([GlideInput.down]'s handledAt), and the main
     * thread busy through [mainBusy] (ms from the DOWN, each start inclusive, end exclusive): whatever falls
     * due on it then (a batch of moves, a decode's result, a timer, a frame) runs when the span ends, and the
     * worker goes on decoding meanwhile ([GlideTimingReference.R22dStroke2.busy] makes r22d's pattern); the
     * worker's first decode of the stroke takes [firstDecodeMs]. With [reportDrawn] off, the strip's frame
     * does not tell the guess when it drew a word (no [GlideLiveGuess.drawn]), as before r24.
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
        mainBusy: List<LongRange> = emptyList(),
        firstDecodeMs: Long = decodeMs,
        reportDrawn: Boolean = true,
    ): Run {
        val s = stroke.samples
        val down = s.ts[0]
        /** When the main thread is free at or after [t]. */
        fun free(t: Long): Long {
            var at = t
            var moved = true
            while (moved) {
                moved = false
                for (span in mainBusy) if (at - down in span) {
                    at = down + span.last + 1
                    moved = true
                }
            }
            return at
        }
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
        val decodes = ArrayList<Triple<Long, GlideLiveGuess.Decode, String?>>()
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
        // Results the worker posted while the main thread was busy, handed over when it is free.
        val posted = ArrayList<Pair<Int, GlideLiveGuess.Decode>>()
        var postedAt = Long.MAX_VALUE
        // When the first of them was posted, and when the due word's message fell due: Android's
        // MessageQueue runs a busy span's messages in that order once the main thread is free.
        var postedSince = Long.MAX_VALUE
        var dueSince = Long.MAX_VALUE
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

        var started = 0
        fun startWorker(item: Pair<GlideStroke, Int>) {
            running = item
            runningStart = now
            runningEnd = now + if (started++ == 0) firstDecodeMs else decodeMs
        }

        fun decode(st: GlideStroke, time: Long): GlideLiveGuess.Decode =
            GlideLiveGuess.decode(decoder, beginnings, kb, st.xs, st.ys, st.size, context, time, st.ts, lexicons)

        fun scheduleDue() {
            dueAt = if (guess.dueAt == GlideLiveGuess.NO_TIME) Long.MAX_VALUE else maxOf(guess.dueAt, now)
            dueSince = dueAt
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
                val d = decode(st, now)
                val w = guess.next(d, now)
                scheduleDue()
                answers.add(now to w)
                decodes.add(Triple(now, d, w))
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

        /** The worker's [result] for [ticket] handed to the main thread ([GlideEngine.decodeLive]'s post). */
        fun deliver(ticket: Int, result: GlideLiveGuess.Decode) {
            if (requests.deliver(ticket) && input.isGliding) {
                val w = guess.next(result, now)
                scheduleDue()
                answers.add(now to w)
                decodes.add(Triple(now, result, w))
                if (w != null) {
                    decided.add(now to w)
                    onset.word(w)
                }
            }
        }

        /** The due word's message ([GlideLiveGuess.dueAt]): FrogKeyboardService's glideLiveDue. */
        fun runDue() {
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

        /** Runs everything due up to [to] in time order, the vsync's own work last at its time. */
        fun advance(to: Long) {
            while (true) {
                val timerAt = if (timer.at == GlideInput.NO_TIMER) Long.MAX_VALUE else timer.at
                val t = minOf(minOf(timerAt, runningEnd, dueAt, capAt), minOf(onsetFrameAt, ribbonAt, stripAt), postedAt)
                if (t > to) break
                now = t
                // The main thread's work waits for the end of a busy span; the worker's does not.
                val freeAt = free(t)
                if (freeAt != t && t != runningEnd) {
                    if (timerAt == t) timer.schedule(freeAt)
                    if (dueAt == t) dueAt = freeAt
                    if (capAt == t) capAt = freeAt
                    if (onsetFrameAt == t) onsetFrameAt = freeAt
                    if (ribbonAt == t) ribbonAt = freeAt
                    if (stripAt == t) stripAt = freeAt
                    if (postedAt == t) postedAt = freeAt
                    continue
                }
                // A due word's message that fell due in the busy span before a result was posted there runs
                // first (Android's MessageQueue orders messages by when they fell due).
                if (t == dueAt && t == postedAt && dueSince < postedSince) {
                    runDue()
                    continue
                }
                when (t) {
                    runningEnd -> {
                        val (st, ticket) = running!!
                        running = null
                        runningEnd = Long.MAX_VALUE
                        val result = decode(st, runningStart)
                        if (freeAt == t) {
                            deliver(ticket, result)
                        } else {
                            if (posted.isEmpty()) postedSince = t
                            posted.add(ticket to result)
                            postedAt = minOf(postedAt, freeAt)
                        }
                        waiting?.let {
                            waiting = null
                            startWorker(it)
                        }
                    }
                    postedAt -> {
                        postedAt = Long.MAX_VALUE
                        postedSince = Long.MAX_VALUE
                        val all = ArrayList(posted)
                        posted.clear()
                        for ((ticket, result) in all) deliver(ticket, result)
                    }
                    timerAt -> timer.runUntil(input, t)
                    // The onset's frame callback runs before a due word's message at the same ms (the
                    // Choreographer's frame jumps the queue): it must find that word itself ([wordNow]).
                    onsetFrameAt -> {
                        onsetFrameAt = Long.MAX_VALUE
                        onset.frame()
                    }
                    dueAt -> runDue()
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
                            // The strip's frame tells the guess when the word was drawn (FrogKeyboardService's glideLiveDrawn).
                            if (reportDrawn) {
                                guess.drawn(now)
                                scheduleDue()
                            }
                        }
                    }
                }
            }
            now = to
        }

        var x = s.xs[0]
        var y = s.ys[0]
        for (b in stroke.batches) {
            // Moves that come while the main thread is busy reach it together when it is free.
            val at = free(b.at)
            if (at - 1 > now) advance(at - 1)
            now = at
            if (input.startMove(0, blocked = false)) {
                for (i in 0 until b.size) input.sample(b.xs[i], b.ys[i], b.ts[i])
                input.finishMove(b.ts[b.size - 1])
            }
            x = b.xs[b.size - 1]
            y = b.ys[b.size - 1]
            advance(at)
        }
        val liftAt = free(stroke.liftAt)
        if (liftAt - 1 > now) advance(liftAt - 1)
        now = liftAt
        input.up(0, x, y, stroke.liftAt)
        return Run(down, stroke.liftAt, shown, decided, answers, typed, offered, decodes)
    }
}
