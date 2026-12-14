package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.GlideInput
import xyz.beffa.frog.companion.keyboard.GlideStroke
import xyz.beffa.frog.companion.keyboard.GlideTrail
import xyz.beffa.frog.companion.keyboard.Lexicon
import xyz.beffa.frog.companion.keyboard.ShiftState
import java.io.File
import kotlin.math.hypot

/**
 * The live word during a glide, end to end on the JVM: the emulator eval's paths replayed through
 * [GlideInput] at a 60 Hz touch rate, each live update decoded at once the way GlideEngine's worker
 * does and shown through [GlideLiveGuess], as FrogKeyboardService does. Gboard (rec_glide) has a first
 * live word up within a frame of its trail, whatever it is ("https" for h-e), and its first real one
 * ("he", "we") about 100 ms into the trail. Frog's first word is the common word the path so far fits
 * as a finished glide, else the short word it has spelt or the one it is on its way to
 * ([GlideRules.beginningGuess]: "he", "we"), or any common one its start comes near
 * ([GlideRules.LIVE_FIRST_MIN_FIT]), up within 100 ms, the noisy hello that starts hesitantly too.
 */
class GlideLiveTest {
    private val kb = GlideTestKit.captureKeyboard()
    private val index = GlideIndex.build(kb.chars.concatToString(), listOf(GlideTestKit.shippedEnglish()))
    private val decoder = GestureDecoder(index)
    private val beginnings = GestureDecoder(GlideIndex.beginnings(index))

    /**
     * The decode GlideEngine runs on its worker for a live update, word beginnings ([open]) included, and
     * the live completions from [index] when [decoder] decodes with it, as GlideEngine hands its indexes over.
     */
    private fun liveDecode(
        decoder: GestureDecoder,
        xs: FloatArray,
        ys: FloatArray,
        n: Int,
        open: GestureDecoder? = beginnings,
        context: GestureDecoder.Context? = null,
        time: Long = GlideLiveGuess.NO_TIME,
        ts: LongArray? = null,
    ): GlideLiveGuess.Decode =
        GlideLiveGuess.decode(decoder, open, kb, xs, ys, n, context, time, ts, if (decoder === this.decoder) listOf(index) else emptyList())

    /** The live word for the path's first [n] points on their own (a fresh [GlideLiveGuess]). */
    private fun liveWord(xs: FloatArray, ys: FloatArray, n: Int): String? = GlideLiveGuess().next(liveDecode(decoder, xs, ys, n))

    private class Replay(val startedAt: Long, val shownAt: Long, val guesses: List<Pair<Long, String>>, val updates: List<Long>)

    /** Replays [path] at 60 Hz over [strokeMs], the finger moving at an even pace along it. */
    private fun replay(path: GlideTestKit.EvalPath, strokeMs: Long = 700): Replay {
        var now = 0L
        var startedAt = -1L
        var shownAt = -1L
        val guesses = ArrayList<Pair<Long, String>>()
        val updates = ArrayList<Long>()
        val liveGuess = GlideLiveGuess()
        val timer = GlideTestKit.GlideTimer()
        val host = object : GlideInput.Host {
            override val shift = ShiftState.OFF
            override fun glideKeyboard(): GlideKeyboard = kb
            override fun onGlideStarted(pointerId: Int) = Unit
            override fun onGlideShown(pointerId: Int) {
                shownAt = now
            }
            override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
            override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) = Unit
            override fun glideTrail(offset: FloatArray): GlideTrail? = null
            override fun invalidateTrail() = Unit
        }
        val input = GlideInput(host)
        input.listener = object : GlideInput.Listener {
            override fun onGlideStart() {
                startedAt = now
                liveGuess.reset()
            }

            override fun onGlideUpdate(stroke: GlideStroke) {
                updates.add(now)
                liveGuess.next(liveDecode(decoder, stroke.xs, stroke.ys, stroke.size, time = now, ts = stroke.ts), now)?.let { guesses.add(now to it) }
            }

            override fun onGlideEnd(stroke: GlideStroke): Boolean = true
            override fun onGlideCancel() = Unit
        }
        input.enabled = true

        val cum = FloatArray(path.size)
        for (i in 1 until path.size) cum[i] = cum[i - 1] + hypot(path.xs[i] - path.xs[i - 1], path.ys[i] - path.ys[i - 1])
        val total = cum.last()
        input.down(1, path.xs[0], path.ys[0], 0L, letterKey = true)
        var seg = 1
        var frame = 1
        // The handler's timer and the live word due ([GlideLiveGuess.dueAt]), in time order, up to [to].
        fun runUntil(to: Long) {
            while (true) {
                val timerAt = if (timer.at == GlideInput.NO_TIMER) Long.MAX_VALUE else timer.at
                val dueAt = if (liveGuess.dueAt == GlideLiveGuess.NO_TIME) Long.MAX_VALUE else maxOf(liveGuess.dueAt, now)
                val t = minOf(timerAt, dueAt)
                if (t > to) break
                now = t
                if (t == timerAt) timer.runUntil(input, t) else liveGuess.due(t)?.let { if (input.isGliding) guesses.add(t to it) }
            }
        }
        while (true) {
            val next = frame * 1000L / 60
            runUntil(next)
            now = next
            val d = (now.toFloat() / strokeMs).coerceAtMost(1f) * total
            while (seg < path.size - 1 && cum[seg] < d) seg++
            val span = (cum[seg] - cum[seg - 1]).coerceAtLeast(1e-3f)
            val f = ((d - cum[seg - 1]) / span).coerceIn(0f, 1f)
            val x = path.xs[seg - 1] + (path.xs[seg] - path.xs[seg - 1]) * f
            val y = path.ys[seg - 1] + (path.ys[seg] - path.ys[seg - 1]) * f
            if (input.startMove(1, blocked = false)) {
                input.sample(x, y, now)
                input.finishMove(now)
            }
            if (now >= strokeMs) break
            frame++
        }
        val liftAt = now + 16
        runUntil(liftAt)
        input.up(1, path.xs.last(), path.ys.last(), liftAt)
        return Replay(startedAt, shownAt, guesses, updates)
    }

    @Test fun theFirstLiveWordComesAsSoonAsGboardsFirstRealOne() {
        for (path in GlideTestKit.evalPaths().filter { it.word in setOf("world", "hello") && it.set != "holdout" }) {
            val r = replay(path)
            assertTrue("${path.set} ${path.word} never glided", r.startedAt >= 0)
            // Shown (trail, live word) the moment it is recognised, GlideInput.ONSET_MIN_MS after the touch-down at the soonest.
            assertEquals("${path.set} ${path.word} shown", maxOf(r.startedAt, GlideInput.ONSET_MIN_MS), r.shownAt)
            // The first update is the moment the glide shows: no live word before its trail.
            assertEquals(r.shownAt, r.updates.first())
            val first = r.guesses.firstOrNull()
            assertNotNull("${path.set} ${path.word}: no live word", first)
            println("first live word ${path.set} ${path.word}: ${first!!.second} at +${first.first - r.shownAt} ms after the trail")
            assertTrue("${path.set} ${path.word}: first live word at +${first.first - r.shownAt} ms", first.first - r.shownAt <= 100)
            // Then at most every 50 ms, or a frame after the last on reaching a new key.
            for (i in 1 until r.updates.size) assertTrue(r.updates[i] - r.updates[i - 1] >= GlideInput.KEY_UPDATE_MS)
        }
    }

    /**
     * Where the live words [shown] (one per update, or with repeats dropped) take turns instead of
     * growing like Gboard's ("hell help hello", "with work with"): a word back after another replaced
     * it, or "help" right after "hell". Empty when the sequence is steady.
     */
    private fun flicker(shown: List<String>): List<String> {
        val seq = ArrayList<String>()
        for (w in shown) if (seq.lastOrNull() != w) seq.add(w)
        val out = ArrayList<String>()
        for (i in seq.indices) if (seq.subList(0, i).contains(seq[i])) out.add("${seq[i]} back in $seq")
        for (i in 1 until seq.size) if (seq[i - 1] == "hell" && seq[i] == "help") out.add("help after hell in $seq")
        return out
    }

    /** Words half of h-e-l-l-o or w-o-r-l-d fits that rounds 4 and 5 showed, where Gboard shows common ones. */
    private val junk = setOf("hajj", "weepy", "whorl", "wort", "wiki", "wept", "he'll", "Wei", "WWII", "Wii", "Weldon", "HF", "Hedi")

    @Test fun noRareWordShowsUpWhileGlidingHelloOrWorld() {
        for (path in GlideTestKit.evalPaths().filter { it.word in setOf("world", "hello") && it.set != "holdout" }) {
            val r = replay(path)
            val shown = r.guesses.map { it.second }
            println("live ${path.set} ${path.word}: $shown")
            assertTrue("${path.set}: $shown", shown.none { it in junk })
            assertEquals(path.word, shown.last())
            // A steady sequence, no word taking turns with another (r6 review: "hell help hello" on the
            // eval's clean hello, "with work with" on its hard world).
            assertEquals(emptyList<String>(), flicker(shown))
            // Every prefix of the path, not only those the updates happen to hit.
            for (n in 3..path.size) {
                val guess = liveWord(path.xs, path.ys, n)
                assertTrue("${path.set} prefix $n: $guess", guess !in junk)
            }
        }
    }

    /**
     * A live run: the words shown before the lift, each with the time it came up and the word a lift at
     * that moment would have typed ([lifts]), the word the lift types, and how long the path rested on
     * its last key before the lift ([restMs]).
     */
    private class LiveRun(
        val shown: List<Pair<Long, String>>,
        val lifts: List<String?>,
        val typed: String?,
        val restMs: Long,
        val offered: List<String> = emptyList(),
        val liftAt: Long = 0L,
    ) {
        val words: List<String> get() = shown.map { it.second }

        /**
         * r22: whether the last live word came up less than [GlideRules.LIVE_LIFT_GAP_MS] before the
         * lift and the typed word does not go on from it. The strip changes at Gboard's pace, never sooner
         * than that after the last change but for a completion with the finger on its last key ("hello"
         * after "hell", which shows at once), so another word decided after it waits for the lift, which
         * then shows the typed word alone ([GlideRules.LONE_WORD_MS]).
         */
        val heldToLift: Boolean get() = shown.lastOrNull()?.let { (at, word) ->
            liftAt - at < GlideRules.LIVE_LIFT_GAP_MS && typed?.let { it.length > word.length && it.startsWith(word, ignoreCase = true) } != true
        } == true
    }

    /**
     * The words the strip shows while [xs], [ys] (touch samples at times [ts]) are glided over [kb] with
     * [decoder] (each live update decoded at once, the way GlideEngine's worker does, through a
     * [GlideLiveGuess] as FrogKeyboardService does), then the word the lift types, [liftAfter] ms after
     * the last sample.
     */
    private fun glideLive(
        decoder: GestureDecoder,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray,
        open: GestureDecoder? = beginnings,
        context: GestureDecoder.Context? = null,
        liftAfter: Long = 16,
    ): Pair<List<String>, String?> {
        val run = liveRun(decoder, xs, ys, ts, open, context, liftAfter)
        return run.words to run.typed
    }

    /** [glideLive] as a [LiveRun], with the times the words came up. */
    private fun liveRun(
        decoder: GestureDecoder,
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray,
        open: GestureDecoder? = beginnings,
        context: GestureDecoder.Context? = null,
        liftAfter: Long = 16,
    ): LiveRun {
        val batches = (1 until xs.size).map { GlideTestKit.Batch(ts[it], floatArrayOf(xs[it]), floatArrayOf(ys[it]), longArrayOf(ts[it])) }
        return glideLive(decoder, xs[0], ys[0], ts[0], batches, ts.last() + liftAfter, open, context)
    }

    /**
     * [glideLive] for touches delivered in [batches] (each at its [GlideTestKit.Batch.at], the handler's
     * timer firing in between when due), the finger down at [x0], [y0] at [t0] and lifted at [liftAt].
     * Each update is decoded at once and stamped with the time it runs ([GlideLiveGuess.Decode.time]).
     */
    private fun glideLive(
        decoder: GestureDecoder,
        x0: Float,
        y0: Float,
        t0: Long,
        batches: List<GlideTestKit.Batch>,
        liftAt: Long,
        open: GestureDecoder? = beginnings,
        context: GestureDecoder.Context? = null,
    ): LiveRun {
        val shown = ArrayList<Pair<Long, String>>()
        val lifts = ArrayList<String?>()
        var typed: String? = null
        var offered = emptyList<String>()
        var now = t0
        val liveGuess = GlideLiveGuess()
        val timer = GlideTestKit.GlideTimer()
        val host = object : GlideInput.Host {
            override val shift = ShiftState.OFF
            override fun glideKeyboard(): GlideKeyboard = kb
            override fun onGlideStarted(pointerId: Int) = Unit
            override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
            override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) = Unit
            override fun glideTrail(offset: FloatArray): GlideTrail? = null
            override fun invalidateTrail() = Unit
        }
        val input = GlideInput(host)
        // The stroke of the last live update, for what a lift then would type.
        var last: GlideStroke? = null
        fun show(guess: String?) {
            val stroke = last
            if (guess == null || stroke == null || shown.lastOrNull()?.second == guess) return
            shown.add(now to guess)
            lifts.add(decoder.decodeWithAlternatives(stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context).firstOrNull()?.word)
        }
        input.listener = object : GlideInput.Listener {
            override fun onGlideStart() = liveGuess.reset()
            override fun onGlideUpdate(stroke: GlideStroke) {
                last = stroke
                show(liveGuess.next(liveDecode(decoder, stroke.xs, stroke.ys, stroke.size, open, context, time = now, ts = stroke.ts), now))
            }
            override fun onGlideEnd(stroke: GlideStroke): Boolean {
                val all = decoder.decodeWithAlternatives(stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context).map { it.word }
                typed = all.firstOrNull()
                offered = all
                return true
            }
            override fun onGlideCancel() = Unit
        }
        // The handler's timer and the live word due ([GlideLiveGuess.dueAt]), in time order, up to [to].
        fun runTimer(to: Long) {
            while (true) {
                val timerAt = if (timer.at == GlideInput.NO_TIMER) Long.MAX_VALUE else timer.at
                val dueAt = if (liveGuess.dueAt == GlideLiveGuess.NO_TIME) Long.MAX_VALUE else maxOf(liveGuess.dueAt, now)
                val t = minOf(timerAt, dueAt)
                if (t > to) break
                now = t
                if (t == timerAt) timer.runUntil(input, t) else liveGuess.due(t).let { if (input.isGliding) show(it) }
            }
            now = to
        }
        var x = x0
        var y = y0
        var key = kb.nearestKey(x0, y0)
        var keyAt = t0
        input.enabled = true
        input.down(0, x0, y0, t0, letterKey = true)
        for (b in batches) {
            runTimer(b.at)
            if (input.startMove(0, blocked = false)) {
                for (i in 0 until b.size) input.sample(b.xs[i], b.ys[i], b.ts[i])
                input.finishMove(b.ts[b.size - 1])
            }
            for (i in 0 until b.size) {
                val k = kb.nearestKey(b.xs[i], b.ys[i])
                if (k != key) {
                    key = k
                    keyAt = b.ts[i]
                }
            }
            x = b.xs[b.size - 1]
            y = b.ys[b.size - 1]
        }
        runTimer(liftAt)
        input.up(0, x, y, liftAt)
        return LiveRun(shown, lifts, typed, liftAt - keyAt, offered, liftAt)
    }

    /**
     * rec_glide's [word] as the r18c capture plays it through `uinput` ([GlideTestKit.uinputGlide]: a
     * sample about every 7 ms over 700 ms), the samples handed over in 60 Hz frame batches starting
     * [phase] ms after the DOWN, then lifted a sample after the last.
     */
    private fun uinputLive(word: String, context: GestureDecoder.Context? = null, phase: Double = 0.0): LiveRun {
        val stroke = GlideTestKit.uinputGlide(word, t0 = 5_000L)
        val s = stroke.samples
        return glideLive(decoder, s.xs[0], s.ys[0], s.ts[0], GlideTestKit.frameBatches(s, phase = phase), stroke.liftAt, context = context)
    }

    /**
     * rec_glide's [word] at `input motionevent`'s pace ([GlideTestKit.recGlidePath], one event every
     * [eventMs]), lifted [liftAfter] ms after the last.
     */
    private fun eventLive(word: String, eventMs: Long, context: GestureDecoder.Context? = null, liftAfter: Long = 16): LiveRun {
        val path = GlideTestKit.recGlidePath(word)
        val batches = GlideTestKit.eventBatches(path, eventMs)
        return glideLive(decoder, path.xs[0], path.ys[0], 5_000L, batches, batches.last().at + liftAfter, context = context)
    }

    /**
     * Where the live word of [run] changed sooner than [GlideRules.LIVE_MIN_SHOW_MS] after the last change
     * to a word a lift at that moment would not have typed (nor its plain twin, "hell" for "he'll", which
     * the strip shows for it).
     */
    private fun tooSoon(run: LiveRun): List<String> {
        val out = ArrayList<String>()
        for (i in 1 until run.shown.size) {
            val (at, word) = run.shown[i]
            val after = at - run.shown[i - 1].first
            val lift = run.lifts[i]?.filter { it != '\'' && it != '’' }
            if (after < GlideRules.LIVE_MIN_SHOW_MS && !word.equals(lift, ignoreCase = true)) {
                out.add("$word $after ms after ${run.shown[i - 1].second} (a lift then: ${run.lifts[i]})")
            }
        }
        return out
    }

    /**
     * r22: hello's live words as Gboard shows them at its pace (r21c: five changes, the first about
     * 120 ms after the down): the keys the path has passed when the strip's first word is due, 100 ms
     * after the down ([GlideRules.liveKeySpelling]: "hg" or "hgr", from h towards e, where Gboard shows
     * "hg"), "he" once the path has spelt it (not when "hey" is due first), "hey" or not, the 4-letter
     * prefix of hello or not (r24: at the l-l rest its live completion, hello, as Gboard's r23c "hg he hey
     * hello"), "hello".
     */
    private val helloLive = Regex("(hg[a-z]?( he)?|he)( hey)?( ${"hello".take(4)})? hello")

    /** Whether [shown] is a literal first state: two or three keys, no word of the dictionary ([GlideRules.liveKeySpelling]). */
    private fun literal(shown: String): Boolean = shown.length in GlideRules.LIVE_LITERAL_MIN..GlideRules.LIVE_LITERAL_MAX && index.idOf(shown) < 0

    /**
     * r08's rec_glide left "work" on the strip until the lift typed "world": the last stretch into d
     * came after the last live update. A key the path newly reaches now brings an update of its own
     * (a frame after the last, [GlideInput.KEY_UPDATE_MS]), so the last live word is the word the lift types, at
     * the capture's 40 ms per event and at 20 ms, the lift one event's time after the last move.
     */
    @Test fun theLastLiveWordIsTheGlidedOneAtBothPaces() {
        val wrong = ArrayList<String>()
        for (pace in longArrayOf(40L, 20L)) {
            for (word in listOf("world", "hello")) {
                val run = eventLive(word, pace, liftAfter = pace)
                val shown = run.words
                val typed = run.typed
                println("rec_glide $word @${pace}ms, lifted $pace ms after the last move: $shown -> $typed")
                assertEquals(word, typed)
                if (shown.lastOrNull() != word) wrong.add("$word @$pace: $shown")
            }
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * The strip as the device shows it: GlideEngine decodes each live update on its worker, one at a
     * time, [decodeMs] each, a request still waiting replaced by a newer one, and FrogKeyboardService
     * drops a result that lands once the glide has lifted. [xs], [ys] at times [ts], lifted [liftAfter]
     * ms after the last sample; returns the live words shown before the lift (the times they came up
     * added to [times], when given).
     */
    private fun glideLiveOnWorker(
        xs: FloatArray,
        ys: FloatArray,
        ts: LongArray,
        decodeMs: Long,
        liftAfter: Long,
        times: MutableList<Long>? = null,
    ): List<String> {
        var now = 0L
        val shown = ArrayList<String>()
        fun show(word: String?) {
            if (word == null || shown.lastOrNull() == word) return
            shown.add(word)
            times?.add(now)
        }
        val liveGuess = GlideLiveGuess()
        val timer = GlideTestKit.GlideTimer()
        // The decode running (its stroke, when it is done) and the one waiting for the worker.
        var running: GlideStroke? = null
        var runningEnd = Long.MAX_VALUE
        var waiting: GlideStroke? = null
        lateinit var input: GlideInput
        fun post(stroke: GlideStroke) {
            if (running == null) {
                running = stroke
                runningEnd = now + decodeMs
            } else {
                waiting = stroke
            }
        }
        val host = object : GlideInput.Host {
            override val shift = ShiftState.OFF
            override fun glideKeyboard(): GlideKeyboard = kb
            override fun onGlideStarted(pointerId: Int) = Unit
            override fun scheduleGlideTimer(time: Long) = timer.schedule(time)
            override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) = Unit
            override fun glideTrail(offset: FloatArray): GlideTrail? = null
            override fun invalidateTrail() = Unit
        }
        input = GlideInput(host)
        input.listener = object : GlideInput.Listener {
            override fun onGlideStart() = liveGuess.reset()
            override fun onGlideUpdate(stroke: GlideStroke) = post(stroke)
            override fun onGlideEnd(stroke: GlideStroke): Boolean {
                running = null
                waiting = null
                return true
            }
            override fun onGlideCancel() = Unit
        }
        // The handler's timer and the worker's results, in time order, up to [to].
        fun advance(to: Long) {
            while (true) {
                val dueAt = if (liveGuess.dueAt == GlideLiveGuess.NO_TIME) Long.MAX_VALUE else maxOf(liveGuess.dueAt, now)
                val t = minOf(if (timer.at == GlideInput.NO_TIMER) Long.MAX_VALUE else timer.at, runningEnd, dueAt)
                if (t > to) break
                now = t
                if (t == dueAt && t != runningEnd) {
                    // The live word due ([GlideLiveGuess.dueAt]): FrogKeyboardService's glideLiveDue.
                    liveGuess.due(t)?.let { if (input.isGliding) show(it) }
                } else if (t == runningEnd) {
                    val done = running!!
                    running = null
                    runningEnd = Long.MAX_VALUE
                    val result = liveDecode(decoder, done.xs, done.ys, done.size, time = now, ts = done.ts)
                    if (input.isGliding) {
                        show(liveGuess.next(result, now))
                    }
                    waiting?.let {
                        waiting = null
                        post(it)
                    }
                } else {
                    timer.runUntil(input, t)
                }
            }
            now = to
        }
        input.enabled = true
        input.down(0, xs[0], ys[0], ts[0], letterKey = true)
        for (i in 1 until xs.size) {
            advance(ts[i])
            if (input.startMove(0, blocked = false)) {
                input.sample(xs[i], ys[i], ts[i])
                input.finishMove(ts[i])
            }
        }
        advance(ts.last() + liftAfter)
        input.up(0, xs.last(), ys.last(), ts.last() + liftAfter)
        return shown
    }

    /**
     * The r08 device case GlideLiveTest's at-once decodes can't show: rec_glide's 'world' left "work"
     * on the strip until the lift. A live update waiting out [GlideInput.UPDATE_MS] when the last moves
     * came was cancelled by the lift, and one already on the worker landed after it and was dropped.
     * A newly reached key decodes a frame after the last update ([GlideInput.KEY_UPDATE_MS]), so with
     * the worker taking 8 or 25 ms per decode the last live word is the glided one, at 16, 20 and 40 ms
     * per event and the lift 5 ms or one event after the last move. (With updates every 50 ms whatever
     * the key, 'world' at 16 ms per event ended on "working" in three of these four runs.)
     */
    @Test fun theLastLiveWordBeatsTheLiftWhenDecodesTakeTime() {
        val wrong = ArrayList<String>()
        for (pace in longArrayOf(16L, 20L, 40L)) for (lift in longArrayOf(5L, pace)) for (decodeMs in longArrayOf(8L, 25L)) {
            for (word in listOf("world", "hello")) {
                val path = GlideTestKit.recGlidePath(word)
                val shown = glideLiveOnWorker(path.xs, path.ys, LongArray(path.size) { 5_000L + it * pace }, decodeMs, liftAfter = lift)
                println("rec_glide $word @${pace}ms, decodes of $decodeMs ms, lifted after $lift ms: $shown")
                if (shown.lastOrNull() != word) wrong.add("$word @$pace, $decodeMs ms decodes, lift +$lift: $shown")
            }
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r20 review: very quick glides, rec_glide's paths at 10 and 12 ms per event (240 to 290 ms strokes,
     * faster than any golden above), decoded on the worker in 1, 8 and 25 ms. The onset floor
     * ([GlideInput.ONSET_MIN_MS]) holds their first update back, so their first word comes with more
     * path than before; it is still the short word the path has spelt ("he", "we"), never one of the
     * words Gboard never shows there, and with decodes of 8 ms or less the last live word is the glided
     * one. (At 8 ms per event, a 190 ms stroke, 'world' starts on "who" at a 50 ms floor; at 65 it was
     * "help" for hello and "would", not "we", for world.) r22: at Gboard's pace (the first word 100 ms
     * after the down, changes [GlideRules.LIVE_CADENCE_GAP_MS] apart) such a stroke has room for two
     * live words: the last may be one that came up less than [GlideRules.LIVE_LIFT_GAP_MS] before the
     * lift and stays to it ("work" at 10 ms an event), sharing the glided word's first three letters but
     * no word the glided one completes (that shows at once: "hell" then "hello"), and the lift shows the
     * typed word alone ([GlideRules.LONE_WORD_MS]).
     */
    @Test fun veryQuickGlidesStartOnTheShortWordTheyHaveSpelt() {
        val never = setOf("her", "help", "hero", "helps", "helped", "who", "whom", "working", "wet", "worth")
        val wrong = ArrayList<String>()
        for (pace in longArrayOf(10L, 12L)) for (decodeMs in longArrayOf(1L, 8L, 25L)) for (word in listOf("hello", "world")) {
            val path = GlideTestKit.recGlidePath(word)
            val times = ArrayList<Long>()
            val ts = LongArray(path.size) { 5_000L + it * pace }
            val shown = glideLiveOnWorker(path.xs, path.ys, ts, decodeMs, liftAfter = pace, times = times)
            println("rec_glide $word @${pace}ms, decodes of $decodeMs ms: $shown")
            if (shown.firstOrNull() != (if (word == "hello") "he" else "we")) wrong.add("$word @$pace, $decodeMs ms decodes: starts ${shown.firstOrNull()}")
            for (w in shown) if (w in never) wrong.add("$word @$pace, $decodeMs ms decodes: shows $w")
            val last = shown.lastOrNull()
            val held = last != null && word.startsWith(last.take(3)) && !word.startsWith(last) && ts.last() + pace - times.last() < GlideRules.LIVE_LIFT_GAP_MS
            if (decodeMs <= 8 && last != word && !held) wrong.add("$word @$pace, $decodeMs ms decodes: ends $last")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * Over the eval's 30 clean strokes, glided in 0.6 s and in 1.2 s at 60 Hz (as keyboard_quality.py
     * does on the emulator) and lifted a frame after the last move or after resting 100 ms on the last
     * key: whenever the finger reached the word's last key 50 ms or more before the lift, the last live
     * word is the word the lift types.
     */
    @Test fun overTheCleanStrokesTheLastLiveWordIsTheTypedOne() {
        val wrong = ArrayList<String>()
        var checked = 0
        for (path in GlideTestKit.evalPaths().filter { it.set == "clean" }) {
            for (strokeMs in longArrayOf(600L, 1_200L)) for (liftAfter in longArrayOf(16L, 100L)) {
                val cum = FloatArray(path.size)
                for (i in 1 until path.size) cum[i] = cum[i - 1] + hypot(path.xs[i] - path.xs[i - 1], path.ys[i] - path.ys[i - 1])
                val frames = (strokeMs * 60 / 1000).toInt()
                val xs = FloatArray(frames + 1)
                val ys = FloatArray(frames + 1)
                val ts = LongArray(frames + 1) { 5_000L + it * 1000L / 60 }
                var seg = 1
                for (f in 0..frames) {
                    val d = f.toFloat() / frames * cum.last()
                    while (seg < path.size - 1 && cum[seg] < d) seg++
                    val span = (cum[seg] - cum[seg - 1]).coerceAtLeast(1e-3f)
                    val k = ((d - cum[seg - 1]) / span).coerceIn(0f, 1f)
                    xs[f] = path.xs[seg - 1] + (path.xs[seg] - path.xs[seg - 1]) * k
                    ys[f] = path.ys[seg - 1] + (path.ys[seg] - path.ys[seg - 1]) * k
                }
                val lift = ts.last() + liftAfter
                val lastKey = kb.nearestKey(xs.last(), ys.last())
                var reached = frames
                while (reached > 0 && kb.nearestKey(xs[reached - 1], ys[reached - 1]) == lastKey) reached--
                val (shown, typed) = glideLive(decoder, xs, ys, ts, liftAfter = liftAfter)
                if (lift - ts[reached] < 50) continue
                checked++
                if (shown.lastOrNull() != typed) wrong.add("${path.word} in $strokeMs ms, lifted after $liftAfter: $shown -> $typed")
            }
        }
        println("clean strokes: the last live word is the typed one in ${checked - wrong.size} of $checked; $wrong")
        // Every stroke that rests before the lift, and most of those lifted on the move.
        assertTrue("$checked", checked >= 80)
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * rec_glide: Gboard shows "he hey hell hello" and "we ... work world" while hello and world are
     * drawn; round 4 showed "hajj", "he'll", "wiki", "weepy", "wept" and "whorl", words half the path
     * happens to fit. Every word shown is a common one now, at the pace the capture sends its events
     * (Gboard's ~34 ms, Frog's ~45 ms before unbuffered touch, slower) and as the r18c capture plays
     * the stroke through uinput, and the last one before the lift is the word the lift types. r22: the
     * first state may be no word but the keys the path has passed ("hg", as on Gboard: [helloLive]).
     */
    @Test fun recGlideShowsCommonWordsEndingOnTheWord() {
        val rare = junk
        val wrong = ArrayList<String>()
        for (word in listOf("hello", "world")) {
            val runs = longArrayOf(17, 34, 45, 60).map { "@$it" to eventLive(word, it) } +
                doubleArrayOf(0.0, 5.0, 11.0).map { "uinput+$it" to uinputLive(word, phase = it) }
            for ((pace, run) in runs) {
                val shown = run.words
                println("rec_glide live $word $pace: $shown -> ${run.typed}")
                assertEquals(word, run.typed)
                // r22: but the keys the path has passed, as the first state ("hg", [helloLive]).
                val words = shown.drop(if (shown.firstOrNull()?.let(::literal) == true) 1 else 0)
                val ok = words.none { it in rare } && words.all { index.prior[index.idOf(it)] >= GlideRules.COMMON_PRIOR } && shown.lastOrNull() == word
                if (!ok) wrong.add("$word $pace: $shown")
            }
            // Whatever prefix an update happens to land on.
            val path = GlideTestKit.recGlidePath(word)
            for (n in 2..path.size) {
                val guess = liveWord(path.xs, path.ys, n) ?: continue
                if (guess in rare || index.prior[index.idOf(guess)] < GlideRules.COMMON_PRIOR) wrong.add("$word prefix $n: $guess")
            }
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * Golden, rec_glide: in 8 of 8 runs (r14c-r17c) Gboard's live word while hello is drawn is "he hey
     * hell hello" (r20: never "her", which r18 to r19 showed as the path passed r on its way from e; Gboard
     * keeps "he" through r and t, 4 of 4 runs), and while world is drawn "we", a word or two, then
     * "work world": at each moment the finished word the path drawn so far decodes to, never a word it
     * is only on its way to ("help" from l towards o, which r6 to r17 showed). Here the same, after
     * "hello" as before nothing, at every pace the capture sends its events (one `input motionevent`
     * every 17 to 60 ms; at 17 ms the glide shows a move later, the path past h-e-r by then) and as
     * the r18c capture plays the stroke through uinput (a sample every ~7 ms, in 60 Hz frame batches,
     * nothing for the 175 ms the l-l pair rests on l). The word shown changes at most every
     * [GlideRules.LIVE_MIN_SHOW_MS], as Gboard's does, except to the word a lift then would type.
     */
    @Test fun recGlideLiveWordsFollowGboards() {
        val neverHello = setOf("her", "help", "hero", "helps", "helped")
        val neverWorld = setOf("who", "working", "wet", "week", "weekly", "weepy", "wept", "warrior", "wrote", "worth")
        val beforeWor = setOf("we", "were", "will", "would", "with", "wit", "woo")
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val wrong = ArrayList<String>()
        // A pace, whether it is slow enough for each of Gboard's words to show (uinput, 27 ms or more), and its run.
        class Pace(val name: String, val full: Boolean, val run: (String, GestureDecoder.Context?) -> LiveRun)
        val paces = longArrayOf(17, 27, 34, 45, 60).map { ms -> Pace("@$ms", ms >= 27) { w, c -> eventLive(w, ms, c) } } +
            doubleArrayOf(0.0, 5.0, 11.0).map { ph -> Pace("uinput+$ph", true) { w, c -> uinputLive(w, c, phase = ph) } }
        for (pace in paces) {
            val hello = pace.run("hello", null)
            val h = hello.words
            println("rec_glide golden ${pace.name}: ${hello.shown.map { "${it.first - 5_000}:${it.second}" }} -> ${hello.typed}")
            assertEquals("hello", hello.typed)
            // A first word or not, then he, hey, hell, and hello once the path rests on o. r22: the first
            // state is the keys the path has passed ("hg"), then he, which a fast pace ("hgr" at 17 ms an
            // event) or a late decode may skip for "hey". r24: hello for the 4-letter prefix at the l-l rest
            // (its live completion, as Gboard's r23c "hg he hey hello").
            val after = if (h.firstOrNull() == "he") h else h.drop(1)
            val prefix = "hello".take(4)
            val golden = Regex(if (pace.full) "(he )?hey ($prefix( hello)?|hello)" else "(he )?(hey )?($prefix( hello)?|hello)")
            if (!golden.matches(after.joinToString(" "))) wrong.add("hello ${pace.name}: $h")
            if (hello.restMs >= 50 && h.lastOrNull() != "hello") wrong.add("hello ${pace.name} rests ${hello.restMs} ms on o, ends ${h.lastOrNull()}")
            for ((i, w) in h.withIndex()) if (w in neverHello || !w.startsWith("he") && !(i == 0 && literal(w) && w[0] == 'h')) wrong.add("hello ${pace.name} shows $w")
            for (w in tooSoon(hello)) wrong.add("hello ${pace.name}: $w")
            for (context in listOf(null, afterHello)) {
                val world = pace.run("world", context)
                val w = world.words
                val name = "world ${pace.name}${if (context != null) " after hello" else ""}"
                println("rec_glide golden $name: ${world.shown.map { "${it.first - 5_000}:${it.second}" }} -> ${world.typed}")
                assertEquals("world", world.typed)
                if (pace.full && w.firstOrNull() != "we") wrong.add("$name starts ${w.firstOrNull()}")
                // Short common words on w-o, then wor- words: work, ending on world.
                val early = w.takeWhile { !it.startsWith("wor") }
                if (early.any { it !in beforeWor }) wrong.add("$name early: $early")
                if ("work" !in w) wrong.add("$name: no work in $w")
                if (w.lastOrNull() != "world") wrong.add("$name ends ${w.lastOrNull()}")
                for (x in w) if (x in neverWorld) wrong.add("$name shows $x")
                wrong.addAll(flicker(w))
                for (x in tooSoon(world)) wrong.add("$name: $x")
            }
        }
        // Whatever prefix an update happens to land on: one at every event.
        val never = neverHello + neverWorld + setOf("hut", "hug", "hurt", "huge", "hr")
        for (word in listOf("hello", "world")) {
            val path = GlideTestKit.recGlidePath(word)
            val g = GlideLiveGuess()
            g.reset()
            val ts = LongArray(path.size) { it * 17L }
            for (n in 2..path.size) {
                val guess = g.next(liveDecode(decoder, path.xs, path.ys, n, time = n * 17L, ts = ts))
                if (guess in never) wrong.add("$word prefix $n: $guess")
            }
            // The last update before the lift shows what the lift types.
            assertEquals(word, liveWord(path.xs, path.ys, path.size))
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * Golden, r19: the live word never freezes. r18c's 'world' kept "we" up from 40 to 490 ms into the
     * stroke, while the finger swept w-e-r-t-y-u-i-o and came back to r (Gboard: we, WI, would, world,
     * work, world; its live word changes 79 ms apart at the fastest, about every 125 ms): r18's rule kept
     * the word shown until another whole word beat it, and on the top row none did (would, with and
     * work are word beginnings there; who, wet, week, wrote only resemble the path). Now a word that no
     * longer explains the path ([GlideLiveGuess]: the decode fits it no more, or, a whole word, the path
     * has left its end) or has been up [GlideRules.LIVE_HOLD_MS] while the path grew a key gives way,
     * without the hysteresis, to the finished word, else the last stretch, else the word whose beginning
     * the path has spelt ([GlideRules.reachedGuess]: "would" on o, "work" back on r, "world" on l).
     * Replayed as the r18c capture plays rec_glide through uinput ([GlideTestKit.recGlideStroke], three
     * frame phases) and at 17, 40 and 60 ms per event, world with and without "hello" before it (the
     * capture glides it second). Where the waypoints' times matter (the 100-300 and 350-450 ms windows)
     * they are scaled to the stroke's length (the capture's 707 ms); hold times are wall-clock:
     * - world: we first; another whole word between 100 and 300 ms (at 17 ms per event the scaled window,
     *   53-159 ms, closes before "we" has been up its 80 ms, so there the window is wall-clock, as on
     *   Gboard's clock); work up at some time between 350 and 450 ms; world before the lift; never who,
     *   whom, working; changes at least [GlideRules.LIVE_MIN_SHOW_MS] apart;
     * - hello: he, hey or not, hell, hello (r20: never her; r22: "hg" first, [helloLive]); never help or hero; changes 80 ms apart except
     *   to the word a lift then would type (open, as in r18, as the word the lift types shows at once and
     *   GlideInput sends no later update for a held one while the finger rests);
     * - both: no word up while the path grows a key or more longer than 240 ms at the uinput pace (the
     *   r19c gate is 250); at an event pace, 250 ms plus two events (the update after the cap comes with
     *   an event, and a whole word stays while the finger is on its last key: "work" on k at 60 ms per
     *   event, up 360 ms from r through r-t-y-u-j to k, where the kept r18 rule shows no beginning such
     *   as "world" while a common whole word fits); the lift's word and alternatives as before.
     */
    @Test fun recGlideLiveWordNeverFreezes() {
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val wrong = ArrayList<String>()
        class Pace(val name: String, val eventMs: Long?, val phase: Double = 0.0)
        val paces = doubleArrayOf(0.0, 5.0, 11.0).map { Pace("uinput+$it", null, it) } + longArrayOf(17, 40, 60).map { Pace("@$it", it) }
        for (pace in paces) for ((word, context) in listOf("world" to null, "world" to afterHello, "hello" to null)) {
            val stroke = GlideTestKit.recGlideStroke(word, pace.eventMs, pace.phase)
            val down = stroke.samples.ts[0]
            val run = glideLive(decoder, stroke.samples.xs[0], stroke.samples.ys[0], down, stroke.batches, stroke.liftAt, context = context)
            val name = "$word ${pace.name}${if (context != null) " after hello" else ""}"
            // Times as on the capture's 707 ms stroke.
            val scale = (stroke.liftAt - down) / 707.0
            fun at(ms: Int) = down + (ms * scale).toLong()
            val shown = run.shown
            val w = run.words
            println("rec_glide never frozen $name: ${shown.map { "${it.first - down}:${it.second}" }} -> ${run.typed} ${run.offered.take(3)}")
            assertEquals(word, run.typed)
            assertEquals(if (word == "world") listOf("world", "works", "worlds") else listOf("hello", "help", "hero"), run.offered.take(3))
            if (w.lastOrNull() != word) wrong.add("$name ends ${w.lastOrNull()} before the lift")
            if (word == "world") {
                if (w.firstOrNull() != "we") wrong.add("$name starts ${w.firstOrNull()}")
                // Another whole word in the window, on the stroke's clock or, at a faster pace, on the wall clock.
                val windowFrom = minOf(at(100), down + 100)
                val windowTo = maxOf(at(300), down + 300)
                if (shown.none { it.first in windowFrom..windowTo && it.second != "we" }) wrong.add("$name: no change between 100 and 300 ms")
                // "work" on the strip at some moment from 350 to 450 ms.
                val workUp = shown.indices.any { i ->
                    val (from, x) = shown[i]
                    val to = if (i + 1 < shown.size) shown[i + 1].first else stroke.liftAt
                    x == "work" && from <= at(450) && to > at(350)
                }
                if (!workUp) wrong.add("$name: work not up between 350 and 450 ms")
                for (x in w) if (x in setOf("who", "whom", "working")) wrong.add("$name shows $x")
                for (i in 1 until shown.size) {
                    val gap = shown[i].first - shown[i - 1].first
                    if (gap < GlideRules.LIVE_MIN_SHOW_MS) wrong.add("$name: ${shown[i].second} $gap ms after ${shown[i - 1].second}")
                }
            } else {
                if (!helloLive.matches(w.joinToString(" "))) wrong.add("$name: $w")
                for (x in w) if (x in setOf("her", "help", "hero")) wrong.add("$name shows $x")
                wrong.addAll(tooSoon(run).map { "$name: $it" })
            }
            // No word up longer than 240 ms (uinput) or 250 ms plus two events while the path grows a key width.
            val limit = if (pace.eventMs == null) 240L else 250L + 2 * pace.eventMs
            for (i in 0 until shown.size - 1) {
                val (from, x) = shown[i]
                val to = shown[i + 1].first
                val grew = stroke.lengthAt(to, kb.keyWidth) - stroke.lengthAt(from, kb.keyWidth)
                if (to - from > limit && grew >= 1f) wrong.add("$name: $x up ${to - from} ms while the path grew ${"%.1f".format(grew)} keys")
            }
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r19 review: over the eval's 120 strokes glided in 0.6 and 1.2 s at 60 Hz, a word the strip showed
     * and replaced comes back only as the word a lift at that moment would type ("first fired first" on
     * f-i-r-e-d-s-t, "about anno about", as Gboard's "world work world"), never as a word the path is
     * only passing; and the r19 rule adds few such comebacks (lifted a frame after the last move: 32 of
     * 240 runs at r19-base, 38 now, most "people put ... people", the target first shown early).
     */
    @Test fun aReplacedWordComesBackOnlyAsTheWordTheLiftTypes() {
        val wrong = ArrayList<String>()
        var back = 0
        var runs = 0
        for (path in GlideTestKit.evalPaths()) for (strokeMs in longArrayOf(600L, 1_200L)) {
            val cum = FloatArray(path.size)
            for (i in 1 until path.size) cum[i] = cum[i - 1] + hypot(path.xs[i] - path.xs[i - 1], path.ys[i] - path.ys[i - 1])
            val frames = (strokeMs * 60 / 1000).toInt()
            val xs = FloatArray(frames + 1)
            val ys = FloatArray(frames + 1)
            val ts = LongArray(frames + 1) { 5_000L + it * 1000L / 60 }
            var seg = 1
            for (f in 0..frames) {
                val d = f.toFloat() / frames * cum.last()
                while (seg < path.size - 1 && cum[seg] < d) seg++
                val span = (cum[seg] - cum[seg - 1]).coerceAtLeast(1e-3f)
                val k = ((d - cum[seg - 1]) / span).coerceIn(0f, 1f)
                xs[f] = path.xs[seg - 1] + (path.xs[seg] - path.xs[seg - 1]) * k
                ys[f] = path.ys[seg - 1] + (path.ys[seg] - path.ys[seg - 1]) * k
            }
            val batches = (1 until xs.size).map { GlideTestKit.Batch(ts[it], floatArrayOf(xs[it]), floatArrayOf(ys[it]), longArrayOf(ts[it])) }
            val run = glideLive(decoder, xs[0], ys[0], ts[0], batches, ts.last() + 16)
            runs++
            val w = run.words
            var cameBack = false
            for (i in w.indices) {
                if (w[i] !in w.subList(0, i)) continue
                cameBack = true
                val lift = run.lifts[i]?.filter { it != '\'' && it != '’' }
                if (!w[i].filter { it != '\'' && it != '’' }.equals(lift, ignoreCase = true)) wrong.add("${path.set}/${path.word} in $strokeMs ms: ${w[i]} back, a lift then: ${run.lifts[i]} ($w)")
            }
            if (cameBack) back++
        }
        println("eval strokes: a replaced word came back in $back of $runs runs")
        assertTrue("$wrong", wrong.isEmpty())
        assertTrue("$back of $runs", back <= 40)
    }

    /**
     * The short words a path has spelt from its start: common, lowercase, up to four letters, their
     * first key the path's first and the rest passed over in order, the commonest first.
     */
    @Test fun aPathSpellsTheShortCommonWordsItHasPassed() {
        fun through(keys: String): Pair<FloatArray, FloatArray> {
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            for (i in keys.indices) {
                val k = kb.chars.indexOf(keys[i])
                val x = kb.centerX[k]
                val y = kb.centerY[k]
                if (i > 0) {
                    val p = kb.chars.indexOf(keys[i - 1])
                    for (s in 1..3) {
                        xs.add(kb.centerX[p] + (x - kb.centerX[p]) * s / 4f)
                        ys.add(kb.centerY[p] + (y - kb.centerY[p]) * s / 4f)
                    }
                }
                xs.add(x)
                ys.add(y)
            }
            return xs.toFloatArray() to ys.toFloatArray()
        }
        val (wx, wy) = through("wer")
        val we = decoder.prefixWords(kb, wx, wy, wx.size, minPrior = GlideRules.EARLY_MIN_PRIOR).map { it.word }
        println("prefix w-e-r: $we")
        assertTrue("$we", "we" in we)
        assertTrue("$we", we.all { it.length in 2..4 && it.startsWith("w") && it.all { c -> c in "wer" } })
        val (hx, hy) = through("hgfder")
        val he = decoder.prefixWords(kb, hx, hy, hx.size, minPrior = GlideRules.EARLY_MIN_PRIOR).map { it.word }
        println("prefix h-e-r: $he")
        assertTrue("$he", "he" in he && "her" in he)
        assertEquals("he", he.first())
        // Rare words never, and nothing before the path has left its first key.
        assertTrue(decoder.prefixWords(kb, hx, hy, hx.size, minPrior = 0f).isEmpty())
        assertTrue(decoder.prefixWords(kb, hx, hy, 1).isEmpty())
    }

    /** A finger glide for [word] ([GlideTestKit.trace], some aiming error) at 6 key widths a second. */
    private fun fingerGlide(word: String, seed: Long, aim: Float = 0.15f): GlideTestKit.Trace {
        val t = GlideTestKit.trace(kb, word.lowercase(), aimSigma = aim, cornerSigma = 0.1f, seed = seed)
        return GlideTestKit.Trace(t.xs, t.ys, LongArray(t.size) { t.ts[0] + (t.ts[it] - t.ts[0]) / 2 })
    }

    /**
     * Words outside the ~1800 common ones: once the whole path is drawn the strip shows the word the lift
     * types, as Gboard's does (round 5's first cut showed "glove" for glide and nothing for penguin: a
     * common word, or none, whenever the path fitted a rare word less than nearly perfectly).
     */
    @Test fun aRareWordGlidedToTheEndIsTheLastLiveWord() {
        // The live decode runs every 50 ms or so: a lift soon after the last update can leave the word
        // before it on the strip until the lift types the word. Most glides end on it.
        val wrong = ArrayList<String>()
        var named = 0
        for (word in listOf("glide", "penguin", "buffers", "genial", "mealtime", "threats", "tiles")) {
            for (seed in 1L..3L) {
                val t = fingerGlide(word, seed)
                val (shown, typed) = glideLive(decoder, t.xs, t.ys, t.ts)
                println("live $word #$seed: $shown -> $typed")
                if (typed != word) continue
                named++
                if (shown.lastOrNull() != word) wrong.add("$word #$seed: $shown")
            }
        }
        assertTrue("$wrong", wrong.size <= named / 5)
        for (word in listOf("glide", "penguin", "threats")) {
            val t = fingerGlide(word, 1)
            assertEquals(word, glideLive(decoder, t.xs, t.ys, t.ts).first.last())
        }

        // And across the dictionary's rarer words: the live word ends on the typed one for most of them,
        // where the first cut managed about one in ten.
        val rnd = java.util.Random(11)
        val rare = (0 until index.wordCount).filter {
            val w = index.word(it)
            !index.common[it] && index.prior[it] > -11f && w.length >= 4 && w.all { c -> c.isLowerCase() }
        }.shuffled(rnd).take(300)
        var typedRight = 0
        var endsOnIt = 0
        for (id in rare) {
            val word = index.word(id)
            val t = fingerGlide(word, id.toLong())
            val (shown, typed) = glideLive(decoder, t.xs, t.ys, t.ts)
            if (typed != word) continue
            typedRight++
            if (shown.lastOrNull() == word) endsOnIt++
        }
        println("rare words: the live word ends on the typed one in $endsOnIt of $typedRight")
        // Before word beginnings came to the live word (r6) it was 227 of 257 on this sample (225 of 246
        // on the dictionary before round 6's vocabulary changes, which reshuffle the sample): they must
        // not cost any.
        assertTrue("$endsOnIt of $typedRight", endsOnIt >= typedRight * 0.883f)
    }

    /**
     * A short, quick glide that then rests on its last key: the last live decode comes as the finger
     * reaches that key, and none after it while the finger rests (GlideInput sends no update while the
     * path does not grow). Short common words glided in 100 to 300 ms at 60 Hz along the line through
     * their key centres, resting 100 or 200 ms on the last key before the lift: the last live word is
     * the word the lift types, as on Gboard. r18's 80 ms floor once held such a word back for good when
     * it came within 80 ms of the glide's first ("as" then "at", "going" then "go"). Not "hot" and
     * "sit", whose live decode reads "how" and "sorry" where the lift's types them (as before r18).
     * r22: one stroke in a hundred at most may hold its last live word to the lift ([LiveRun.heldToLift]:
     * no completion, which shows at once): "win" glided in 200 and 300 ms, resting 100, where the live
     * decode on n still reads "win" (up 85 ms before the lift) and the lift's decode "won"; a word decided
     * after it keeps Gboard's spacing (79 ms and more between changes but for a completion).
     */
    @Test fun aShortQuickGlideThatRestsEndsOnTheTypedWord() {
        val words = listOf(
            "at", "go", "are", "he", "it", "is", "in", "on", "to", "of", "an", "as", "be", "by", "do", "if", "me",
            "my", "no", "or", "so", "up", "we", "and", "the", "for", "you", "was", "not", "can", "how", "new",
            "she", "his", "her", "one", "all", "out", "day", "get", "has", "him", "now", "old", "see", "two", "way", "who",
            "did", "its", "let", "put", "say", "too", "use", "yes", "yet", "ago", "big", "car", "dog", "eat", "far", "few",
            "got", "job", "lot", "man", "off", "own", "red", "run", "top", "try", "war", "why", "win", "boy",
            "that", "with", "have", "this", "from", "they", "will", "what", "when", "your", "said", "each", "time", "very",
        )
        val wrong = ArrayList<String>()
        val held = ArrayList<String>()
        var checked = 0
        for (word in words) {
            val keys = word.map { kb.indexOf(it) }.filterIndexed { i, k -> i == 0 || k != kb.indexOf(word[i - 1]) }
            if (keys.size < 2) continue
            for (strokeMs in longArrayOf(100L, 150L, 200L, 300L)) for (rest in longArrayOf(100L, 200L)) {
                val frames = (strokeMs * 60 / 1000).toInt()
                val xs = FloatArray(frames + 1)
                val ys = FloatArray(frames + 1)
                val ts = LongArray(frames + 1) { 5_000L + it * 1000L / 60 }
                val segs = keys.size - 1
                for (f in 0..frames) {
                    val at = f.toFloat() / frames * segs
                    val seg = minOf(at.toInt(), segs - 1)
                    val k = at - seg
                    xs[f] = kb.centerX[keys[seg]] + (kb.centerX[keys[seg + 1]] - kb.centerX[keys[seg]]) * k
                    ys[f] = kb.centerY[keys[seg]] + (kb.centerY[keys[seg + 1]] - kb.centerY[keys[seg]]) * k
                }
                val run = liveRun(decoder, xs, ys, ts, liftAfter = rest)
                val typed = run.typed ?: continue
                checked++
                if (run.words.lastOrNull() == typed) continue
                val what = "$word in $strokeMs ms, resting $rest: ${run.words} -> $typed"
                if (run.heldToLift) held.add(what) else wrong.add(what)
            }
        }
        println("short quick glides: the last live word is the typed one in ${checked - wrong.size - held.size} of $checked; held to the lift: $held; $wrong")
        assertTrue("$checked", checked >= 600)
        assertTrue("$wrong", wrong.isEmpty())
        assertTrue("$held", held.size <= checked / 100)
    }

    private fun c(word: String, score: Float, fit: Float) = GestureDecoder.Candidate(word, score, prior = score - fit, fit = fit)

    /**
     * The decodes of the eval's clean hello from l on (GlideLiveTest's replay): "hell" on l, then on the
     * way to o the beginnings "help" (heading for p, more common) and "hello" score about the same. The
     * strip goes on to "hello", which extends the word shown, not to "help" and back.
     */
    @Test fun theLiveWordGrowsIntoAWordItBeginsRatherThanASiblingOne() {
        val g = GlideLiveGuess()
        g.reset()
        assertEquals("hell", g.next(GlideLiveGuess.Decode(listOf(c("he'll", -4.8f, -0.6f), c("hell", -5.2f, -0.6f), c("heel", -5.9f, -0.6f)), emptyList(), emptyList())))
        val between = listOf(c("help", -3.6f, -1.1f), c("hello", -3.9f, -0.5f), c("helicopter", -5.5f, -0.8f))
        val words = listOf(c("hello", -5.8f, -2.4f), c("help", -6.1f, -3.6f), c("he'll", -6.7f, -2.5f), c("hell", -7.2f, -2.5f))
        assertEquals("hello", g.next(GlideLiveGuess.Decode(words, between, emptyList())))
        assertEquals("hello", g.next(GlideLiveGuess.Decode(listOf(c("hello", -3.9f, -0.5f), c("help", -6.0f, -3.6f)), emptyList(), emptyList())))
    }

    /**
     * The eval's hard world: "we" up from w to e, "work" once the path is on w-o-r-k, then a decode that
     * reads w-e again, no better fitted. The strip keeps "work" instead of going back to "we".
     */
    @Test fun aReplacedLiveWordDoesNotComeBack() {
        val g = GlideLiveGuess()
        g.reset()
        assertEquals("we", g.next(GlideLiveGuess.Decode(listOf(c("we", -3.0f, -1.0f), c("were", -6.3f, -4.5f)), emptyList(), emptyList(), time = 0)))
        assertEquals("work", g.next(GlideLiveGuess.Decode(listOf(c("work", -4.0f, -1.5f), c("we", -6.5f, -3.5f)), emptyList(), emptyList(), time = 200)))
        val back = GlideLiveGuess.Decode(listOf(c("we", -4.5f, -2.6f), c("work", -5.0f, -3.0f), c("worry", -9.7f, -5.5f)), emptyList(), emptyList(), time = 400)
        assertEquals("work", g.next(back))
        // Fitted as a finished glide fits its word, it is what the lift types, and shows.
        assertEquals("we", g.next(GlideLiveGuess.Decode(listOf(c("we", -2.0f, -0.5f)), emptyList(), emptyList(), time = 600)))
    }

    /**
     * The word shown stays [GlideRules.LIVE_MIN_SHOW_MS] at least, as Gboard's does, unless the new one
     * is what lifting now would type: "her" 30 ms after "he" waits for a later update, "hey" fitted as
     * a finished glide fits its word does not. A glide's first word counts its 80 ms from when it
     * reaches the strip, [GlideLiveGuess.ONSET_MS] after the glide's first update (GlideLiveOnset holds
     * it until the frame after the ribbon's first), so it too is on screen 80 ms. (A decode that reads
     * "he" again between those of "her" keeps "her" from being the steady best, which the lift would type.)
     */
    @Test fun aLiveWordStaysUpEightyMilliseconds() {
        val g = GlideLiveGuess()
        g.reset()
        val he = listOf(c("he", -2.0f, -0.8f))
        val her = listOf(c("her", -4.4f, -2.4f), c("he", -6.2f, -4.6f))
        fun at(words: List<GestureDecoder.Candidate>, time: Long) = g.next(GlideLiveGuess.Decode(words, emptyList(), emptyList(), time = time))
        assertEquals("he", at(he, 1_000))
        val onScreen = 1_000 + GlideLiveGuess.ONSET_MS
        assertEquals(null, at(her, 1_030))
        assertEquals("he", at(he, 1_050))
        assertEquals(null, at(her, 1_080))
        assertEquals("he", at(he, 1_090))
        assertEquals(null, at(her, onScreen + GlideRules.LIVE_MIN_SHOW_MS - 1))
        assertEquals("he", at(he, onScreen + GlideRules.LIVE_MIN_SHOW_MS - 1))
        val herAt = onScreen + GlideRules.LIVE_MIN_SHOW_MS
        assertEquals("her", at(her, herAt))
        // Later words count from their own update; the word a lift would type shows at once.
        assertEquals("hey", at(listOf(c("hey", -3.0f, -1.0f), c("her", -6.0f, -4.0f)), herAt + 20))
    }

    /**
     * r19: "we" up on w-e, then the path sweeps on to o (r18c held "we" there for 350 ms). Once no decode
     * fits "we" any more, the strip takes the word whose beginning the path has spelt to the key it is on
     * ("would" on o), without the hysteresis, but not before "we" has been up 80 ms.
     */
    @Test fun aWordTheDecodeNoLongerFitsGivesWayToTheSpeltWord() {
        val g = GlideLiveGuess()
        g.reset()
        fun at(time: Long, words: List<GestureDecoder.Candidate>, reached: List<GestureDecoder.Candidate>, key: Char, length: Float) =
            g.next(GlideLiveGuess.Decode(words, emptyList(), emptyList(), time = time, atKey = key, reached = reached, length = length))
        assertEquals("we", at(1_000, listOf(c("we", -4.7f, -3.2f)), listOf(c("we", -4.7f, -3.2f)), 'e', 1.2f))
        // On o the path spells the rare "woo" better than "who", which therefore does not show (r18).
        val onO = listOf(c("who", -5.4f, -3.4f), GestureDecoder.Candidate("woo", -7.2f, prior = -8.1f, fit = -1.2f))
        val would = listOf(c("would", -3.3f, -1.2f), c("wrote", -4.7f, -1.2f))
        // Within the first word's 80 ms on the strip (GlideLiveGuess.ONSET_MS after its update), nothing changes.
        assertEquals(null, at(1_000 + GlideLiveGuess.ONSET_MS + GlideRules.LIVE_MIN_SHOW_MS - 1, emptyList(), would, 'o', 7.0f))
        assertEquals("would", at(1_000 + GlideLiveGuess.ONSET_MS + GlideRules.LIVE_MIN_SHOW_MS, onO, would, 'o', 7.3f))
        // While the decode still fits "would" (w-o-u on u), it stays (null: no change).
        assertEquals(null, at(1_250, emptyList(), listOf(c("would", -3.0f, -0.9f), c("wrote", -4.2f, -0.9f)), 'u', 8.8f))
    }

    /**
     * r19: a word up [GlideRules.LIVE_HOLD_MS] while the path grew a key or more gives way to the word the
     * path has spelt, though the decode still fits it; a finger resting on a key keeps it.
     */
    @Test fun aWordUpTooLongWhileThePathGrowsGivesWay() {
        fun guess() = GlideLiveGuess().also { it.reset() }
        val first = GlideLiveGuess.Decode(listOf(c("with", -2.0f, -0.7f)), emptyList(), emptyList(), time = 1_000, atKey = 'h', length = 3f)
        // Later decodes still fit "with" as a word the path may be on its way to, and "work" as spelt.
        fun later(time: Long, length: Float) = GlideLiveGuess.Decode(
            emptyList(), listOf(c("with", -4.0f, -0.7f)), emptyList(), time = time, atKey = 'r', reached = listOf(c("work", -3.3f, -0.7f)), length = length,
        )
        val g = guess()
        assertEquals("with", g.next(first))
        val upAt = 1_000 + GlideLiveGuess.ONSET_MS
        assertEquals(null, g.next(later(upAt + GlideRules.LIVE_HOLD_MS - 1, 4.5f)))
        assertEquals("work", g.next(later(upAt + GlideRules.LIVE_HOLD_MS, 4.5f)))
        // Resting: the path has not grown a key since the word came up.
        val resting = guess()
        assertEquals("with", resting.next(first))
        assertEquals(null, resting.next(later(upAt + 400, 3.5f)))
    }

    /**
     * r19 review: a whole word up [GlideRules.LIVE_HOLD_MS] while the path grew a key stays while the
     * finger is on its last key ("work" on k), and gives way once the path has left its end ("worn": no
     * decode fits it as a finished glide fits its word) to the word the path has spelt, though more than
     * [GlideRules.LIVE_SPELT_KEYS] keys in ("world" on l after w-o-r-...-k-l).
     */
    @Test fun aWholeWordWhoseEndThePathHasLeftGivesWayAfterItsTime() {
        var g = GlideLiveGuess()
        fun at(time: Long, words: List<GestureDecoder.Candidate>, reached: List<GestureDecoder.Candidate>, key: Char, length: Float) =
            g.next(GlideLiveGuess.Decode(words, emptyList(), emptyList(), time = time, atKey = key, reached = reached, length = length))
        fun start() {
            g = GlideLiveGuess().also { it.reset() }
            assertEquals("work", at(1_000, listOf(c("work", -3.3f, -0.7f)), listOf(c("work", -3.3f, -0.7f)), 'k', 12f))
        }
        val upAt = 1_000 + GlideLiveGuess.ONSET_MS
        val world = listOf(c("world", -4.0f, -0.9f), c("work", -6.5f, -3.9f))
        // On k, long after, the path four keys longer: still the word a lift would type.
        start()
        assertEquals("work", at(upAt + 400, listOf(c("work", -3.5f, -1.0f)), listOf(c("work", -3.5f, -1.0f)), 'k', 16f))
        // On l before its time: "work" fits poorly but has not been up long enough.
        start()
        assertEquals("work", at(upAt + GlideRules.LIVE_HOLD_MS - 1, listOf(c("work", -6.5f, -3.9f)), world, 'l', 17f))
        // On l after its time: the path has spelt four keys of "world".
        assertEquals("world", at(upAt + GlideRules.LIVE_HOLD_MS, listOf(c("work", -6.5f, -3.9f)), world, 'l', 17.5f))
        // Back past k, "work" fits better again but was replaced: "world" stays.
        assertEquals("world", at(upAt + GlideRules.LIVE_HOLD_MS + GlideRules.LIVE_MIN_SHOW_MS + 20, listOf(c("work", -9.7f, -7.2f)), emptyList(), 'k', 18.8f))
    }

    /**
     * Which word whose beginning the path has spelt may show ([GlideRules.reachedGuess]): one fitting as a
     * finished glide fits its word, with no likelier word ahead unless that one goes on from the same
     * letters, no common whole word fitting as well, and three keys spelt at most.
     */
    @Test fun theSpeltWordFollowsTheRulesOfTheLiveWord() {
        val none = emptyList<GestureDecoder.Candidate>()
        assertEquals("would", GlideRules.reachedGuess(listOf(c("would", -3.3f, -1.2f)), listOf(c("will", -5.4f, -3.4f)), none, none, 'o'))
        // Fitting too poorly.
        assertEquals(null, GlideRules.reachedGuess(listOf(c("would", -4.6f, -2.6f)), none, none, none, 'y'))
        // "wrote" (w-r-o-t) on t, coming back from o: the path is likelier on its way back to r for "work".
        assertEquals(null, GlideRules.reachedGuess(listOf(c("wrote", -4.8f, -1.4f)), listOf(c("work", -3.3f, -0.7f)), none, none, 't'))
        // "work" on r, though "world" (after "hello") is likelier: both go on from w-o-r.
        assertEquals("work", GlideRules.reachedGuess(listOf(c("work", -3.3f, -0.7f)), none, listOf(c("world", -2.3f, -0.7f)), none, 'r'))
        // A common whole word fitting as well is the live word: "thin" on n, not "think".
        assertEquals(null, GlideRules.reachedGuess(listOf(c("think", -3.3f, -1.4f)), none, none, listOf(c("thin", -5.9f, -1.4f)), 'n'))
        // A rare one does not count.
        assertEquals("would", GlideRules.reachedGuess(listOf(c("would", -3.3f, -1.2f)), none, none, listOf(GestureDecoder.Candidate("woo", -7.2f, prior = -8.1f, fit = -1.2f)), 'o'))
        // Four keys spelt: further in, the whole-word decode and the last stretch carry the strip.
        assertEquals(null, GlideRules.reachedGuess(listOf(c("meeting", -3.0f, -0.8f)), none, none, none, 'i'))
    }

    /**
     * A word shown because the path spelt its beginning is measured by that beginning while the path still
     * spells it: "types", which fits the path no better than a finished glide fits its word, does not
     * replace "today" on the way from d to a.
     */
    @Test fun aSpeltWordStaysWhileThePathStillSpellsIt() {
        val g = GlideLiveGuess()
        g.reset()
        fun at(time: Long, words: List<GestureDecoder.Candidate>, reached: List<GestureDecoder.Candidate>, key: Char, length: Float) =
            g.next(GlideLiveGuess.Decode(words, emptyList(), emptyList(), time = time, atKey = key, reached = reached, length = length))
        assertEquals("to", at(1_000, listOf(c("to", -0.8f, -0.6f)), listOf(c("to", -0.8f, -0.6f)), 'o', 3.7f))
        // On d the path spells the rare "Todd" better than "told", which does not show (r18).
        val onD = listOf(c("told", -4.5f, -2.3f), GestureDecoder.Candidate("Todd", -7.4f, prior = -9.0f, fit = -0.7f))
        assertEquals("today", at(1_316, onD, listOf(c("today", -3.4f, -0.7f)), 'd', 9.8f))
        assertEquals("today", at(1_448, listOf(c("types", -6.9f, -2.9f)), listOf(c("today", -4.2f, -1.5f)), 'a', 11.3f))
    }

    /** A glide's first word that comes after the onset (no word for the first updates) counts from its own update. */
    @Test fun aLateFirstWordCountsFromItsOwnUpdate() {
        val g = GlideLiveGuess()
        g.reset()
        val he = listOf(c("he", -2.0f, -0.8f))
        val her = listOf(c("her", -4.4f, -2.4f), c("he", -6.2f, -4.6f))
        fun at(words: List<GestureDecoder.Candidate>, time: Long) = g.next(GlideLiveGuess.Decode(words, emptyList(), emptyList(), time = time))
        assertEquals(null, at(emptyList(), 1_000))
        assertEquals("he", at(he, 1_200))
        assertEquals(null, at(her, 1_279))
        assertEquals("he", at(he, 1_279))
        assertEquals("her", at(her, 1_280))
    }

    /**
     * r20: hello's path turns at e, where "he" is the word, and the next update has it on r, on its way
     * to l, where h-e-r fits "her" as a finished glide (r18c to r19c showed "her"; Gboard keeps "he"
     * through r and t). A word that goes on from the word shown by just the key the path has come into
     * from the shown word's last key, within [GlideRules.LIVE_MIN_SHOW_MS] of the path reaching that last
     * key (by its samples' times), waits for the next update: gone on, it never shows; still on that key
     * (a "her" glide resting on r), it does. It is read from the path, so it holds when the update with
     * the path on e was never decoded (a waiting update replaced by a newer one on a slow worker).
     */
    @Test fun aWordOneKeyOnWaitsForTheNextUpdate() {
        // Each update: its time, the key the path ends in, where it came into that key (its first point
        // there), the key before and how long ago the path came into that one.
        class U(val time: Long, val key: Char, val run: Int, val from: Char, val since: Long)
        fun run(vararg updates: U): List<String?> {
            val g = GlideLiveGuess()
            g.reset()
            val he = listOf(c("he", -1.5f, -0.5f), c("her", -4.7f, -3.0f))
            val her = listOf(c("her", -2.3f, -0.6f), c("here", -5.0f, -2.8f))
            val hey = listOf(c("hey", -7.5f, -4.5f), c("heart", -9.8f, -6.2f))
            val head = listOf(c("help", -3.2f, -0.8f))
            return updates.map { u ->
                val words = when (u.key) { 'g', 'e' -> he; 'r' -> her; else -> hey }
                g.next(
                    GlideLiveGuess.Decode(
                        words, if (u.key == 'g') listOf(c("he", -1.7f, -0.7f)) else head, emptyList(), time = u.time, atKey = u.key,
                        length = (u.time - 900) / 60f, keyRun = u.run, cameFrom = u.from, sinceCameFrom = u.since,
                    ),
                )
            }
        }
        val g = U(1_065L, 'g', 8, 'h', 40)
        val e = U(1_183L, 'e', 22, 'r', 10)
        // hello: on e at 1183, r 16 ms later, then t: "he" throughout.
        assertEquals(listOf("he", "he", null, null), run(g, e, U(1_199L, 'r', 25, 'e', 16), U(1_234L, 't', 31, 'r', 30)))
        // The update on e never decoded: the same.
        assertEquals(listOf("he", null, null), run(g, U(1_232L, 'r', 25, 'e', 40), U(1_272L, 't', 31, 'r', 30)))
        // her: still on r at the next update, it shows.
        assertEquals(listOf("he", "he", null, "her"), run(g, e, U(1_199L, 'r', 25, 'e', 16), U(1_249L, 'r', 25, 'e', 66)))
        // On e 80 ms or more before the path's newest point on r: the finger dwelt there, and "her" shows at once.
        assertEquals(listOf("he", "he", "he", "her"), run(g, e, U(1_233L, 'e', 22, 'r', 60), U(1_263L, 'r', 27, 'e', 85)))
        // Sample times unknown: nothing waits.
        assertEquals(listOf("he", "he", "her"), run(g, e, U(1_199L, 'r', 25, 'e', GlideLiveGuess.NO_TIME)))
    }

    /**
     * r20 review: on the device GlideEngine decodes live updates on a worker and replaces one still
     * waiting with a newer one, so with slow decodes the update with hello's path on e is often never
     * decoded. rec_glide's uinput strokes, samples handed over as they come, decodes of 1 to 60 ms: no
     * "her" (r20's first rule, comparing update with update, showed "he her hell hello" at 40 ms, Frog's
     * r19c dark sequence), and world as at once. r22: hello as [helloLive] ("hg" first), and world may
     * show "worry" after "work", as Gboard does on r-t-y (r21c: we, WI, wit, worry, work, world). r22
     * review: with "we" up less than [GlideRules.LIVE_MIN_SHOW_MS] when the path reaches i, the word it
     * spells there is kept back to the hold's end rather than dropped, so world may show "with" after "we",
     * as Gboard's "WI" there (r22c light: we, WI, would, woot, work).
     */
    @Test fun noHerWhileGlidingHelloWhateverTheDecodesTake() {
        val wrong = ArrayList<String>()
        for (decodeMs in longArrayOf(1, 8, 16, 25, 33, 40, 50, 60)) for (word in listOf("hello", "world")) {
            val stroke = GlideTestKit.uinputGlide(word, t0 = 5_000L)
            val s = stroke.samples
            val shown = glideLiveOnWorker(s.xs, s.ys, s.ts, decodeMs, liftAfter = stroke.liftAt - s.ts.last())
            println("rec_glide uinput $word, decodes of $decodeMs ms: $shown")
            if (shown.lastOrNull() != word) wrong.add("$word @$decodeMs ms: $shown")
            if (word == "hello" && !helloLive.matches(shown.joinToString(" "))) wrong.add("hello @$decodeMs ms: $shown")
            if (word == "world" && !Regex("we( with)?( would)? work( worry)? world").matches(shown.joinToString(" "))) wrong.add("world @$decodeMs ms: $shown")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r20: after "he", hello's path from e past r and t towards y is on "hey"'s last stretch while "help"
     * leads the beginnings, heading on to l ([GlideLiveGuess.Decode.finishing] takes a common beginning
     * that fits as a finished glide does when the leading one is not on its last stretch). "He" has had
     * its time, so "hey" shows, as "world" does from l towards d; not "heart", a whole word that goes on
     * from "he" too but which the path fits no better.
     */
    @Test fun aWordOnItsLastStretchFollowsTheWordItGoesOnFrom() {
        val g = GlideLiveGuess()
        g.reset()
        fun at(time: Long, words: List<GestureDecoder.Candidate>, between: List<GestureDecoder.Candidate>, finishing: GestureDecoder.Candidate?, key: Char, length: Float) =
            g.next(GlideLiveGuess.Decode(words, between, emptyList(), time = time, finishing = finishing, atKey = key, length = length))
        assertEquals("he", at(1_000, listOf(c("he", -1.5f, -0.5f)), emptyList(), null, 'e', 3.5f))
        val hey = c("hey", -4.1f, -1.1f)
        val words = listOf(c("hat", -10.0f, -5.8f), c("heart", -10.2f, -6.5f), c("hey", -10.4f, -7.4f))
        assertEquals("hey", at(1_230, words, listOf(c("help", -3.2f, -0.8f), hey), hey, 't', 5.8f))
    }

    /**
     * The person's own words and a second language's common ones are common: the strip shows them live.
     * r22: but for one German word at most that holds its last live word to the lift
     * ([LiveRun.heldToLift]: no completion, which shows at once): "eintritt", whose live decode on its
     * last t reads "Einheit" (up 75 ms before the lift), where "eintritt", decided after it, keeps Gboard's
     * spacing of 79 ms and more between changes that are no completion.
     */
    @Test fun learnedAndSecondLanguageWordsShowLive() {
        val chars = kb.chars.concatToString()
        val learned = GlideIndex.build(chars, listOf(LearnedLexicon(listOf("zorbly" to 3, "quokkas" to 3), minCount = 3)), commonFrom = Float.NEGATIVE_INFINITY)
        assertTrue(learned.common.all { it })
        // Typed three times: ranked like a word around #2000, below COMMON_PRIOR, common all the same.
        assertTrue(learned.prior.all { it < GlideRules.COMMON_PRIOR })
        val withLearned = GestureDecoder(listOf(index, learned))
        for (word in listOf("zorbly", "quokkas")) {
            val t = fingerGlide(word, 5, aim = 0.1f)
            val (shown, typed) = glideLive(withLearned, t.xs, t.ys, t.ts)
            println("learned $word: $shown -> $typed")
            assertEquals(word, typed)
            assertEquals(word, shown.lastOrNull())
        }

        val f = listOf("src/main/assets/dict/de.dict", "app/src/main/assets/dict/de.dict").map(::File).first { it.exists() }
        val german = CoreWords.withCoreWords("de", f.inputStream().use(Lexicon::read).glideLexicon())!!
        val both = GlideIndex.build(chars, listOf(GlideTestKit.shippedEnglish(), german))
        val bilingual = GestureDecoder(both)
        val bilingualOpen = GestureDecoder(GlideIndex.beginnings(both))
        // German words common in German, though the second language's penalty puts their prior below
        // COMMON_PRIOR, and not English words.
        val words = (0 until both.wordCount).filter {
            val w = both.word(it)
            both.common[it] && both.prior[it] < GlideRules.COMMON_PRIOR && index.idOf(w) < 0 && w.length >= 5 && w.all { c -> c in 'a'..'z' }
        }.sortedByDescending { both.prior[it] }.take(20).map { both.word(it) }
        assertTrue(words.size >= 10)
        var typedRight = 0
        var endsOnIt = 0
        var held = 0
        for (word in words) {
            val t = fingerGlide(word, 7, aim = 0.1f)
            val run = liveRun(bilingual, t.xs, t.ys, t.ts, bilingualOpen)
            println("german $word: ${run.words} -> ${run.typed}")
            if (run.typed != word) continue
            typedRight++
            if (run.words.lastOrNull() == word) endsOnIt++ else if (run.heldToLift) held++
        }
        println("german: the live word ends on the typed one in $endsOnIt of $typedRight, held to the lift in $held")
        assertTrue("$endsOnIt of $typedRight", typedRight >= 10 && endsOnIt + held == typedRight && held <= 1)
    }
}
