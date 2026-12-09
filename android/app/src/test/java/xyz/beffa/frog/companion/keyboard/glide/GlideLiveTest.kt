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
 * ("he", "we") about 100 ms into the trail. Frog's first word is the word the path is on its way to
 * ([GlideRules.beginningGuess]: "he", "with") or any common one its start comes near
 * ([GlideRules.LIVE_FIRST_MIN_FIT]), up within 100 ms, the noisy hello that starts hesitantly too.
 */
class GlideLiveTest {
    private val kb = GlideTestKit.captureKeyboard()
    private val index = GlideIndex.build(kb.chars.concatToString(), listOf(GlideTestKit.shippedEnglish()))
    private val decoder = GestureDecoder(index)
    private val beginnings = GestureDecoder(GlideIndex.beginnings(index))

    /** The decode GlideEngine runs on its worker for a live update, word beginnings ([open]) included. */
    private fun liveDecode(
        decoder: GestureDecoder,
        xs: FloatArray,
        ys: FloatArray,
        n: Int,
        open: GestureDecoder? = beginnings,
        context: GestureDecoder.Context? = null,
    ): GlideLiveGuess.Decode = GlideLiveGuess.decode(decoder, open, kb, xs, ys, n, context)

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
                liveGuess.next(liveDecode(decoder, stroke.xs, stroke.ys, stroke.size))?.let { guesses.add(now to it) }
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
        while (true) {
            val next = frame * 1000L / 60
            while (timer.at != GlideInput.NO_TIMER && timer.at <= next) {
                now = timer.at
                timer.runUntil(input, now)
            }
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
        while (timer.at != GlideInput.NO_TIMER && timer.at <= now + 16) {
            now = timer.at
            timer.runUntil(input, now)
        }
        input.up(1, path.xs.last(), path.ys.last(), now + 16)
        return Replay(startedAt, shownAt, guesses, updates)
    }

    @Test fun theFirstLiveWordComesAsSoonAsGboardsFirstRealOne() {
        for (path in GlideTestKit.evalPaths().filter { it.word in setOf("world", "hello") && it.set != "holdout" }) {
            val r = replay(path)
            assertTrue("${path.set} ${path.word} never glided", r.startedAt >= 0)
            // Shown (trail, live word) the moment it is recognised, or once the finger is out of its first
            // key when it is recognised before (the hard hello starts hesitantly: 16 ms later).
            assertTrue("${path.set} ${path.word} shown at ${r.shownAt}", r.shownAt >= r.startedAt && r.shownAt - r.startedAt <= 34)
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
     * The words the strip shows while the rec_glide stroke for [word] is drawn ([GlideTestKit.recGlidePath],
     * one `input motionevent` every [eventMs]): each live update decoded at once and shown unless
     * [GlideLiveGuess] keeps the last word, then the word the lift types.
     */
    private fun recLive(word: String, eventMs: Long, context: GestureDecoder.Context? = null, liftAfter: Long = 16): Pair<List<String>, String?> {
        val path = GlideTestKit.recGlidePath(word)
        return glideLive(decoder, path.xs, path.ys, LongArray(path.size) { 5_000L + it * eventMs }, context = context, liftAfter = liftAfter)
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
        val shown = ArrayList<String>()
        var typed: String? = null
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
        input.listener = object : GlideInput.Listener {
            override fun onGlideStart() = liveGuess.reset()
            override fun onGlideUpdate(stroke: GlideStroke) {
                val guess = liveGuess.next(liveDecode(decoder, stroke.xs, stroke.ys, stroke.size, open, context)) ?: return
                if (shown.lastOrNull() != guess) shown.add(guess)
            }
            override fun onGlideEnd(stroke: GlideStroke): Boolean {
                typed = decoder.decodeWithAlternatives(stroke.keyboard, stroke.xs, stroke.ys, stroke.size, context).firstOrNull()?.word
                return true
            }
            override fun onGlideCancel() = Unit
        }
        input.enabled = true
        input.down(0, xs[0], ys[0], ts[0], letterKey = true)
        for (i in 1 until xs.size) {
            timer.runUntil(input, ts[i])
            if (input.startMove(0, blocked = false)) {
                input.sample(xs[i], ys[i], ts[i])
                input.finishMove(ts[i])
            }
        }
        timer.runUntil(input, ts.last() + liftAfter)
        input.up(0, xs.last(), ys.last(), ts.last() + liftAfter)
        return shown to typed
    }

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
                val (shown, typed) = recLive(word, pace, liftAfter = pace)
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
     * ms after the last sample; returns the live words shown before the lift.
     */
    private fun glideLiveOnWorker(xs: FloatArray, ys: FloatArray, ts: LongArray, decodeMs: Long, liftAfter: Long): List<String> {
        val shown = ArrayList<String>()
        val liveGuess = GlideLiveGuess()
        val timer = GlideTestKit.GlideTimer()
        var now = 0L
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
                val t = minOf(if (timer.at == GlideInput.NO_TIMER) Long.MAX_VALUE else timer.at, runningEnd)
                if (t > to) break
                now = t
                if (t == runningEnd) {
                    val done = running!!
                    running = null
                    runningEnd = Long.MAX_VALUE
                    val result = liveDecode(decoder, done.xs, done.ys, done.size)
                    if (input.isGliding) liveGuess.next(result)?.let { if (shown.lastOrNull() != it) shown.add(it) }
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
     * rec_glide: Gboard shows "he hey hell hello" and "we WI would woot work working world" while
     * hello and world are drawn; round 4 showed "hajj", "he'll", "wiki", "weepy", "wept" and "whorl",
     * words half the path happens to fit. Every word shown is a common one now, at the pace the
     * capture sends its events (Gboard's ~34 ms, Frog's ~45 ms before unbuffered touch, slower), and
     * the last one before the lift is the word the lift types.
     */
    @Test fun recGlideShowsCommonWordsEndingOnTheWord() {
        val rare = junk
        val wrong = ArrayList<String>()
        for (word in listOf("hello", "world")) {
            for (eventMs in longArrayOf(17, 34, 45, 60)) {
                val (shown, typed) = recLive(word, eventMs)
                println("rec_glide live $word @${eventMs}ms: $shown -> $typed")
                assertEquals(word, typed)
                val ok = shown.none { it in rare } && shown.all { index.prior[index.idOf(it)] >= GlideRules.COMMON_PRIOR } && shown.lastOrNull() == word
                if (!ok) wrong.add("$word @$eventMs: $shown")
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
     * Golden, rec_glide: Gboard shows "he hey hell hello" while hello is drawn (or "her" for "hey") and
     * "we WI would woot work working world" for world, short common words first, then the word the path
     * is heading for, ending on the word the lift types. Round 5 showed "hut" x5 then "hell hello", and
     * "wet week weekly worry work", still "work" on the last frame before the lift; round 7, with the
     * live word waiting for the trail's onset, "with" first on w-o, a long word the path was on its way
     * to. Now early in the stroke the common short word the path has spelt from its start shows
     * ([GestureDecoder.prefixWords]: "we" once it has crossed e), then the word the path heads for
     * ("would", "work"), and the last word before the lift is the one typed, at every pace the capture
     * sends its events and after "hello" as before nothing.
     */
    @Test fun recGlideLiveWordsFollowGboards() {
        val never = setOf("hut", "hug", "hurt", "huge", "hr", "wet", "week", "weekly", "worry", "warrior", "wrote", "worth", "weepy", "wept", "with")
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val wrong = ArrayList<String>()
        for (eventMs in longArrayOf(17, 27, 34, 45, 60)) {
            val (hello, typedHello) = recLive("hello", eventMs)
            println("rec_glide golden @${eventMs}ms: $hello -> $typedHello")
            assertEquals("hello", typedHello)
            if (hello.lastOrNull() != typedHello) wrong.add("hello @$eventMs ends ${hello.lastOrNull()}")
            if (hello.any { !it.startsWith("he") }) wrong.add("hello @$eventMs: $hello")
            for (context in listOf(null, afterHello)) {
                val (world, typedWorld) = recLive("world", eventMs, context)
                println("rec_glide golden @${eventMs}ms${if (context != null) " after hello" else ""}: $world -> $typedWorld")
                assertEquals("world", typedWorld)
                if (world.lastOrNull() != typedWorld) wrong.add("world @$eventMs ends ${world.lastOrNull()}")
                if (world.none { it in setOf("we", "would", "work") }) wrong.add("world @$eventMs: none of we, would, work")
                // Short common words on w-o, would among them, then wor- words.
                val early = world.takeWhile { !it.startsWith("wor") }
                if (early.any { it !in setOf("we", "were", "will", "would", "who") }) wrong.add("world @$eventMs early: $early")
                // At 17 ms per event the glide shows a move later (the detector's 20 ms), the path past w-o by then.
                if (eventMs >= 27) {
                    if (world.firstOrNull() !in setOf("we", "would", "work")) wrong.add("world @$eventMs starts ${world.firstOrNull()}")
                    if ("would" !in early) wrong.add("world @$eventMs: no would in $early")
                }
                for (w in world) if (w in never) wrong.add("@$eventMs shows $w")
                wrong.addAll(flicker(world))
            }
            // Gboard's short words show at every pace: he, hey, her or hell; we, would or work.
            if (hello.none { it.length <= 4 && it in setOf("he", "hey", "her", "hell") }) wrong.add("hello @$eventMs: no short word in $hello")
            // A short word first (he, hey, her, hell), then words on h-e-l-l-o, ending on hello.
            if (eventMs >= 27 && hello.firstOrNull().let { it == null || it.length > 4 || it !in setOf("he", "hey", "her", "hell") }) {
                wrong.add("hello @$eventMs starts ${hello.firstOrNull()}")
            }
            for (w in hello) if (w in never) wrong.add("@$eventMs shows $w")
            wrong.addAll(flicker(hello))
        }
        // Whatever prefix an update happens to land on.
        for (word in listOf("hello", "world")) {
            val path = GlideTestKit.recGlidePath(word)
            for (n in 3..path.size) {
                val guess = liveWord(path.xs, path.ys, n)
                if (guess in never) wrong.add("$word prefix $n: $guess")
            }
            // The last update before the lift shows what the lift types.
            assertEquals(word, liveWord(path.xs, path.ys, path.size))
        }
        assertTrue("$wrong", wrong.isEmpty())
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
     * The eval's hard world: "with" up from w to i, "work" once the path heads on past o, then a decode
     * that reads w-i-t-h again, no better fitted. The strip keeps "work" instead of going back to "with".
     */
    @Test fun aReplacedLiveWordDoesNotComeBack() {
        val g = GlideLiveGuess()
        g.reset()
        assertEquals("with", g.next(GlideLiveGuess.Decode(listOf(c("we", -6.4f, -4.9f), c("were", -9.3f, -7.5f)), listOf(c("with", -2.7f, -1.4f), c("would", -3.5f, -1.4f)), emptyList())))
        assertEquals("work", g.next(GlideLiveGuess.Decode(listOf(c("wit", -7.0f, -1.6f), c("wig", -9.9f, -4.3f)), listOf(c("work", -4.9f, -2.4f), c("wish", -5.3f, -1.8f)), emptyList())))
        val back = GlideLiveGuess.Decode(listOf(c("with", -4.2f, -2.9f), c("weigh", -8.8f, -3.6f), c("worry", -9.7f, -5.5f)), listOf(c("with", -3.1f, -1.8f), c("writing", -5.9f, -2.2f)), emptyList())
        assertEquals("work", g.next(back))
        // Fitted as a finished glide fits its word, it is what the lift types, and shows.
        assertEquals("with", g.next(GlideLiveGuess.Decode(listOf(c("with", -2.0f, -0.7f)), emptyList(), emptyList())))
    }

    /** The person's own words and a second language's common ones are common: the strip shows them live. */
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
        for (word in words) {
            val t = fingerGlide(word, 7, aim = 0.1f)
            val (shown, typed) = glideLive(bilingual, t.xs, t.ys, t.ts, bilingualOpen)
            println("german $word: $shown -> $typed")
            if (typed != word) continue
            typedRight++
            if (shown.lastOrNull() == word) endsOnIt++
        }
        println("german: the live word ends on the typed one in $endsOnIt of $typedRight")
        assertTrue("$endsOnIt of $typedRight", typedRight >= 10 && endsOnIt == typedRight)
    }
}
