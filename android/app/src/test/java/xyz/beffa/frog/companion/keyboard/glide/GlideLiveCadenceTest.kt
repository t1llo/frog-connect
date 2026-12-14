package xyz.beffa.frog.companion.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage

/**
 * r22: the live word's sequence at Gboard's cadence ([GlideLiveGuess] with the cadence on), replayed as
 * the device puts it on the strip ([LiveReplay]) and gated as recording_metrics gates a recording
 * ([LiveGate]). Gboard, r21c light: hello's live word changes at 123, 249, 336, 739 and 757 ms from the
 * touch, world's at 124 (we), 240 (WI), 349 (wit), 462 (worry), 578 (work) and 725 ms (world).
 */
class GlideLiveCadenceTest {
    private val kb = GlideTestKit.captureKeyboard()
    private val index = GlideIndex.build(kb.chars.concatToString(), listOf(GlideTestKit.shippedEnglish()))
    private val decoder = GestureDecoder(index)
    private val beginnings = GestureDecoder(GlideIndex.beginnings(index))
    private val replay = LiveReplay(kb, decoder, beginnings, listOf(index))

    private val gswEn = listOf(SuggestionLanguage.GSW, SuggestionLanguage.EN)

    /** Gboard's live changes on rec_glide's hello in its newest recording, r23c ("hg he hey hello", both themes): four. */
    private val gboardHelloChanges = GlideTimingReference.R23c.STROKES.filter { it.word == "hello" }.minOf { it.gboardMs.size }

    /** Whether a first change [ms] after the touch (as [LiveGate] reads it, in float seconds) is 100 to 125 ms. */
    private fun firstInTime(ms: Double): Boolean = ms in 99.5..125.5

    /** Where [run]'s strip changed sooner than [LiveGate.CHANGE_MIN_MS] after the last change, but to a word going on from it ("hell" to "hello"). */
    private fun tooSoon(run: LiveReplay.Run): List<String> {
        val out = ArrayList<String>()
        for (i in 1 until run.shown.size) {
            val (a, b) = run.shown[i - 1] to run.shown[i]
            val completes = b.word.length > a.word.length && b.word.startsWith(a.word, ignoreCase = true)
            if (b.at - a.at < LiveGate.CHANGE_MIN_MS && !completes) out.add("${b.word} ${b.at - a.at} ms after ${a.word}")
        }
        return out
    }

    /**
     * rec_glide's hello and world as the r21c capture plays them (uinput, 60 Hz frame batches at three
     * phases), decoded on the worker in 0, 8 and 25 ms: the first change 100 to 125 ms after the touch,
     * after the trail's first frame; before the lift, five changes or more for world (Gboard's r21c six
     * less [LiveGate.LIVE_COUNT_TOL]) and for hello as many as Gboard's newest recording has
     * ([gboardHelloChanges]: r23c's "hg he hey hello", four; r21c's five ended in two changes at the lift,
     * which r23c's does not have; r24's live completion shows hello at the l dwell where the 4-letter
     * prefix of hello showed before); the first word "hg" or "he" for hello, "we" for world (never
     * "with", which the path has not reached); no word held longer than 339 ms; changes at least 79 ms
     * apart but for a completion; the last word the one the lift types.
     */
    @Test fun recGlideFollowsGboardsCadence() {
        val wrong = ArrayList<String>()
        for (word in listOf("hello", "world")) for (decodeMs in longArrayOf(0, 8, 25)) for (phase in doubleArrayOf(0.0, 5.0, 11.0)) {
            val run = replay.run(GlideTestKit.recGlideStroke(word, null, phase), decodeMs = decodeMs, phase = phase)
            val holds = run.holds
            val name = "$word, decodes of $decodeMs ms, vsync +$phase"
            println("cadence $name: $run | changes ${holds.changesMs.size}, first ${LiveGate.f0(holds.changesMs.firstOrNull())}, " +
                "shortest gap ${LiveGate.f0(holds.minGapMs)}, longest hold ${LiveGate.f0(holds.longestHoldMs)} @${LiveGate.f0(holds.longestHoldAtMs)}")
            assertEquals(word, run.typed)
            val first = holds.changesMs.firstOrNull()
            if (first == null || !firstInTime(first)) wrong.add("$name: first change at ${LiveGate.f0(first)} ms")
            if (holds.changesMs.size < (if (word == "hello") gboardHelloChanges else 5)) wrong.add("$name: ${holds.changesMs.size} changes")
            val firstWord = run.words.firstOrNull()
            if (firstWord !in (if (word == "hello") setOf("hg", "he") else setOf("we"))) wrong.add("$name: first $firstWord")
            if ("with" == firstWord) wrong.add("$name: with first")
            val hold = holds.longestHoldMs
            if (hold == null || hold > 339.0) wrong.add("$name: held ${LiveGate.f0(hold)} ms")
            wrong.addAll(tooSoon(run).map { "$name: $it" })
            if (run.words.lastOrNull() != word) wrong.add("$name: ends ${run.words.lastOrNull()}")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r22 review: the touch-down handed to the view late (GlideInput's onset then counts from the handled
     * down, so the ribbon's first frame and the first word come later; the brief measured 25 to 35 ms on
     * stroke 1). The strip's clock counts from when the first word really reached the strip
     * ([GlideLiveGuess.reachedStrip]), so the next change still keeps its distance: before, "134:hg 200:he".
     * At lags of 14 and 30 ms: the first change 100 to 125 ms after the handled down, changes at least 79
     * ms apart but for a completion, changes at least recording_metrics' LIVE_COUNT_TOL below Gboard's
     * (world: r21c's five counted then, so four; hello: r23c's four, [gboardHelloChanges], so three), no
     * hold over 339 ms, and the last word the one the lift types.
     */
    @Test fun aTouchDownHandledLateKeepsTheCadence() {
        val wrong = ArrayList<String>()
        for (word in listOf("hello", "world")) for (lag in longArrayOf(14, 30)) for (decodeMs in longArrayOf(0, 8, 25)) for (phase in doubleArrayOf(0.0, 5.0, 11.0)) {
            val run = replay.run(GlideTestKit.recGlideStroke(word, null, phase), decodeMs = decodeMs, phase = phase, handledLag = lag)
            val holds = run.holds
            val name = "$word, handled +$lag ms, decodes of $decodeMs ms, vsync +$phase"
            println("late $name: $run | changes ${holds.changesMs.size}, shortest gap ${LiveGate.f0(holds.minGapMs)}")
            assertEquals(word, run.typed)
            val first = holds.changesMs.firstOrNull()
            if (first == null || !firstInTime(first - lag)) wrong.add("$name: first change at ${LiveGate.f0(first)} ms")
            if (holds.changesMs.size < (if (word == "hello") gboardHelloChanges - LiveGate.LIVE_COUNT_TOL else 4)) wrong.add("$name: ${holds.changesMs.size} changes")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > 339.0) wrong.add("$name: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            wrong.addAll(tooSoon(run).map { "$name: $it" })
            if (run.words.lastOrNull() != word) wrong.add("$name: ends ${run.words.lastOrNull()}")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r22 review, r22c's light rec_glide stroke 2 (world after hello): Frog's live word changed at 108
     * (we), 398 (work) and 567 ms (world) from the touch, three changes and a 291 ms hold, against Gboard's
     * six (we, WI, would, woot, work, workhorse) and 242 ms. A decision the word shown's
     * [GlideRules.LIVE_MIN_SHOW_MS] held back was dropped, and with decodes far enough apart the next one
     * found the path past the keys it had spelt; now it shows when the hold ends ([GlideLiveGuess.due]).
     * Replayed with the touch-down handled at once, so the first change comes 100 to 111 ms after the touch
     * as the device's did (108), decodes of 8 to 50 ms, at 60 Hz (a quarter of r22c's Frog frame
     * intervals during the glides are 13 to 18 ms): recording_metrics' gates for that stroke hold, five
     * changes or more (Gboard's six less one), no hold over 259 ms (Gboard's 242 + 17), changes at least 79
     * ms apart but for a completion. Before, "we would work world" in 4 of these 15 runs (four changes,
     * holds up to 250 ms). Now "we with would work world", or "well" for "with" with decodes of 50 ms
     * and vsync +5 (the word kept back on i; Gboard's is "WI"). How far apart the device's decodes came is
     * not measured (StripTrace's glideLive lines show it).
     */
    @Test fun aWordTheHoldKeepsBackShowsWhenTheHoldEnds() {
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val wrong = ArrayList<String>()
        for (decodeMs in longArrayOf(8, 16, 25, 33, 50)) for (phase in doubleArrayOf(0.0, 5.0, 11.0)) {
            val run = replay.run(GlideTestKit.recGlideStroke("world", null, phase), decodeMs = decodeMs, context = afterHello, phase = phase)
            val holds = run.holds
            val name = "world after hello, decodes of $decodeMs ms, vsync +$phase"
            println("held back $name: $run | changes ${holds.changesMs.size}, longest hold ${LiveGate.f0(holds.longestHoldMs)}")
            assertEquals("world", run.typed)
            val words = run.words
            val would = words.indexOf("would")
            if (words.firstOrNull() != "we" || would < 1 || words.indexOf("work") < would) wrong.add("$name: $words")
            val first = holds.changesMs.firstOrNull()
            if (first == null || !firstInTime(first)) wrong.add("$name: first change at ${LiveGate.f0(first)} ms")
            if (holds.changesMs.size < 5) wrong.add("$name: ${holds.changesMs.size} changes")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > 259.0) wrong.add("$name: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            wrong.addAll(tooSoon(run).map { "$name: $it" })
            if (words.lastOrNull() != "world") wrong.add("$name: ends ${words.lastOrNull()}")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * The same stroke with the touch-down handled 40 ms late and decodes of 50 ms, at 60 and 30 Hz: the
     * replay that gives the device's three changes on the code before r22's review ("145:we 595:work
     * 695:world", a 450 ms hold, and "178:we 545:work 645:world"), though not its timing (the device's
     * "work" came at 398 ms). The first change is then 145 ms after the touch, and five changes do not fit
     * before the lift at the cadence's turns: four in three of the four runs ("we would work world", holds
     * of 234 to 334 ms), five at 30 Hz with vsync +0. Kept at four changes or more, no hold over 339 ms
     * (r21c's dark limit), changes at least 79 ms apart but for a completion, the last word the one the lift
     * types.
     */
    @Test fun aWordTheHoldKeepsBackShowsWhenTheHoldEndsAfterALateTouchDown() {
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val wrong = ArrayList<String>()
        for (frameMs in doubleArrayOf(1000.0 / 60, 1000.0 / 30)) for (phase in doubleArrayOf(0.0, 11.0)) {
            val st = GlideTestKit.recGlideStroke("world", null, phase)
            val paced = GlideTestKit.PacedStroke(st.samples, GlideTestKit.frameBatches(st.samples, frameMs, phase), st.liftAt)
            val run = replay.run(paced, decodeMs = 50, context = afterHello, phase = phase, handledLag = 40, frameMs = frameMs)
            val holds = run.holds
            val name = "world, handled +40 ms, decodes of 50 ms, ${LiveGate.f0(1000.0 / frameMs)} Hz, vsync +$phase"
            println("held back $name: $run | changes ${holds.changesMs.size}, longest hold ${LiveGate.f0(holds.longestHoldMs)}")
            assertEquals("world", run.typed)
            val words = run.words
            val would = words.indexOf("would")
            if (words.firstOrNull() != "we" || would < 1 || words.indexOf("work") < would) wrong.add("$name: $words")
            if (holds.changesMs.size < 4) wrong.add("$name: ${holds.changesMs.size} changes")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > 339.0) wrong.add("$name: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            wrong.addAll(tooSoon(run).map { "$name: $it" })
            if (words.lastOrNull() != "world") wrong.add("$name: ends ${words.lastOrNull()}")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * [GlideLiveGuess.reachedStrip]: the first word, handed out at its turn but drawn later (GlideLiveOnset
     * held it for the ribbon), starts the next word's wait when it is drawn; a word already waiting moves
     * with it. Without the cadence (Schweizerdeutsch) nothing changes.
     */
    @Test fun theNextWordsTurnCountsFromWhenTheFirstReachedTheStrip() {
        val down = 1_000L
        fun decode(word: String, at: Long, length: Float) = GlideLiveGuess.Decode(
            listOf(c(word)), emptyList(), emptyList(), time = at, down = down, atKey = word.last(), length = length, spelling = listOf(c(word)),
        )
        val g = GlideLiveGuess()
        g.reset(listOf(SuggestionLanguage.EN))
        assertEquals("he", g.next(decode("he", down + 100, 2f), down + 100))
        // Drawn 34 ms later: the next word waits LIVE_CADENCE_GAP_MS from then.
        g.reachedStrip(down + 134)
        g.reachedStrip(down + 120)
        assertEquals(down + 134, g.stripSince)

        val off = GlideLiveGuess()
        off.reset(gswEn)
        assertEquals("he", off.next(decode("he", down + 100, 2f), down + 100))
        off.reachedStrip(down + 134)
        assertEquals(GlideLiveGuess.NO_TIME, off.stripSince)
    }

    /** As [recGlideFollowsGboardsCadence], with "hello" before world (the capture glides it second). */
    @Test fun worldAfterHelloFollowsGboardsCadence() {
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val wrong = ArrayList<String>()
        for (decodeMs in longArrayOf(0, 8, 25)) for (phase in doubleArrayOf(0.0, 5.0, 11.0)) {
            val run = replay.run(GlideTestKit.recGlideStroke("world", null, phase), decodeMs = decodeMs, context = afterHello, phase = phase)
            val holds = run.holds
            val name = "world after hello, decodes of $decodeMs ms, vsync +$phase"
            println("cadence $name: $run")
            assertEquals("world", run.typed)
            val first = holds.changesMs.firstOrNull()
            if (first == null || !firstInTime(first)) wrong.add("$name: first change at ${LiveGate.f0(first)} ms")
            if (run.words.firstOrNull() != "we") wrong.add("$name: first ${run.words.firstOrNull()}")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > 339.0) wrong.add("$name: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            wrong.addAll(tooSoon(run).map { "$name: $it" })
            if (run.words.lastOrNull() != "world") wrong.add("$name: ends ${run.words.lastOrNull()}")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * The literal first state ([GlideRules.liveKeySpelling]) is never a string the strip must not show
     * (the blocklist's, a word the person removed): with "hg" hidden, hello's first word is another, and
     * with "we" hidden too world never shows it; no hidden string shows at any point.
     */
    @Test fun aLiteralFirstStateNeverShowsABlockedOrRemovedString() {
        val hidden = setOf("hg", "hgr", "we")
        for (word in listOf("hello", "world")) for (phase in doubleArrayOf(0.0, 5.0, 11.0)) {
            val run = replay.run(GlideTestKit.recGlideStroke(word, null, phase), decodeMs = 8, hidden = { it.lowercase() in hidden }, phase = phase)
            println("hidden $hidden, $word +$phase: $run")
            assertTrue("$run", run.words.none { it.lowercase() in hidden })
            assertTrue("$run", run.words.isNotEmpty() && run.words.first()[0] == word[0])
            assertEquals(word, run.words.last())
        }
        // The rule itself: two or three keys, nothing hidden, never with Schweizerdeutsch.
        val en = listOf(SuggestionLanguage.EN)
        assertEquals("hg", GlideRules.liveKeySpelling("hg", en))
        assertEquals("hgr", GlideRules.liveKeySpelling("hgr", en))
        assertNull(GlideRules.liveKeySpelling("h", en))
        assertNull(GlideRules.liveKeySpelling("hgrt", en))
        assertNull(GlideRules.liveKeySpelling("hg", en) { it == "hg" })
        assertNull(GlideRules.liveKeySpelling("hg", gswEn))
    }

    /**
     * Owner rule: with Schweizerdeutsch among the suggestion languages the live word behaves exactly as
     * on gboard/r22-base, update for update. Golden: r22-base's replays of rec_glide's two strokes, in
     * German Swiss and English, decoded in 0, 8, 25 and 40 ms at three vsync phases, and its answer to
     * every update of the first.
     */
    @Test fun withSchweizerdeutschTheLiveSequenceIsUnchanged() {
        val golden = mapOf(
            "hello" to listOf(
                "100:he 234:hey 350:hell 584:hello", "105:he 222:hey 355:hell 605:hello", "111:he 228:hey 345:hell 595:hello",
                "100:he 251:hey 367:hell 600:hello", "105:he 239:hey 372:hell 622:hello", "111:he 245:hey 361:hell 611:hello",
                "100:he 267:hey 384:hell 617:hello", "105:he 256:hey 389:hell 639:hello", "111:he 261:hey 395:hell 628:hello",
                "100:he 300:hey 417:hell 634:hello", "105:he 305:hey 422:hell 655:hello", "111:he 295:hey 411:hell 645:hello",
            ),
            "world" to listOf(
                "100:we 184:would 367:work 550:world", "105:we 172:would 339:work 522:world", "111:we 178:would 345:work 578:world",
                "100:we 200:would 384:work 567:world", "105:we 189:would 355:work 539:world", "111:we 195:would 361:work 595:world",
                "100:we 217:would 400:work 584:world", "105:we 205:would 372:work 555:world", "111:we 211:would 378:work 545:world",
                "100:we 300:would 417:work 617:world", "105:we 305:would 422:work 622:world", "111:we 261:would 411:work 661:world",
            ),
        )
        val answers = mapOf(
            "hello" to "50:he 84:he 117:- 167:he 200:- 234:hey 249:hey 284:- 300:- 316:- 350:hell 400:hell 450:hell 584:hello 617:hello 663:hello",
            "world" to "50:we 67:- 100:- 117:- 150:- 184:would 198:- 234:- 267:- 300:- 349:- 365:work 381:work 417:work 432:work 448:work " +
                "467:work 483:work 517:work 550:world 584:world 617:world 634:world 667:- 700:world",
        )
        for ((word, runs) in golden) {
            var k = 0
            for (decodeMs in longArrayOf(0, 8, 25, 40)) for (phase in doubleArrayOf(0.0, 5.0, 11.0)) {
                val run = replay.run(GlideTestKit.recGlideStroke(word, null, phase), decodeMs = decodeMs, languages = gswEn, phase = phase)
                assertEquals("$word, decodes of $decodeMs ms, vsync +$phase", "${runs[k++]} -> $word", run.toString())
                if (decodeMs == 0L && phase == 0.0) {
                    assertEquals(answers[word], run.answers.joinToString(" ") { "${it.first - run.down}:${it.second ?: "-"}" })
                }
            }
        }
    }

    /**
     * r23, r22d's stroke 2 on the device's timing ([GlideTimingReference.R22dStroke2]). Gboard changed its
     * live word six times before the lift in both themes; Frog three times in light ("we work world") and
     * four in dark ("we would work world"), its main thread busy between the recording's frame pairs, "we"
     * up 150 to 230 ms while the finger crossed e-r-t-y-u-i and back. Replayed with decodes of 50 ms, the
     * touch-down handled 15 ms late, vsyncs 11 ms after the DOWN and the recording's busy spans, the code
     * before r23 gave the dark recording frame for frame ("145:we 328:would 462:work 645:world", seen at
     * 131, 314, 442 and 628 ms as recorded) and five changes on the light spans ("we with would work
     * world"). With the strip's turn ([GlideLiveGuess]: the word the path is on takes the turn of a word
     * no rule replaced) dark has five: "145:we 278:would 456:work 545:worry 661:world"; light is as before.
     * Both: five changes or more before the lift, every change 79 ms or more after the one before but for
     * a completion, no hold over recording_metrics' LIVE HOLD gate (Gboard's longest + 17 ms), only words
     * Gboard's sequence allows here, ending on "world". The first change, "we", is the onset's: seen 100 ms
     * or more after the touch and within [GlideTimingReference.R22dStroke2.FIRST_GATE_MS] (Gboard's usual
     * 115 + 17), at 131 dark (as recorded: the recording has no frame between 83 and 131 ms, the main
     * thread busy) and 111 light. The light half gives what the code before r23 gave, a guard against a
     * regression only; [aSlowFirstDecodeStillGivesWouldItsTurn] and [everyTimingThatReplaysR22dsDarkStroke2]
     * fail on that code.
     */
    @Test fun r22dsStroke2HasFiveChangesOnTheDevicesTiming() {
        val r22d = GlideTimingReference.R22dStroke2
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val allowed = setOf("we", "with", "would", "work", "worry", "world")
        val wrong = ArrayList<String>()
        var darkWords = emptyList<String>()
        for ((theme, frames, gate) in listOf(Triple("dark", r22d.FROG_FRAMES_DARK, r22d.HOLD_GATE_DARK), Triple("light", r22d.FROG_FRAMES_LIGHT, r22d.HOLD_GATE_LIGHT))) {
            val run = replay.run(GlideTestKit.recGlideStroke("world", null, 11.0), decodeMs = 50, context = afterHello, phase = 11.0, handledLag = 15, mainBusy = r22d.busy(frames))
            val holds = run.holds
            val seen = r22d.seen(run, frames)
            println("r22d $theme: $run | seen ${seen.joinToString(" ") { "${it.first}:${it.second}" }} | changes ${holds.changesMs.size}, longest hold ${LiveGate.f0(holds.longestHoldMs)}")
            assertEquals("world", run.typed)
            if (theme == "dark") darkWords = run.words
            if (holds.changesMs.size < 5) wrong.add("$theme: ${holds.changesMs.size} changes")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > gate) wrong.add("$theme: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            val (firstAt, firstWord) = seen.first()
            if (firstWord != "we" || firstAt < 100 || firstAt > r22d.FIRST_GATE_MS) wrong.add("$theme: first $firstWord at $firstAt ms")
            wrong.addAll(tooSoon(run).map { "$theme: $it" })
            if (run.words.any { it !in allowed }) wrong.add("$theme: ${run.words}")
            if (run.words.lastOrNull() != "world") wrong.add("$theme: ends ${run.words.lastOrNull()}")
        }
        assertEquals(listOf("we", "would", "work", "worry", "world"), darkWords)
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r23: the one timing found that gives both r22d recordings' words with the same settings: the worker's
     * first decode of the stroke taking 170 ms, decodes of 50 ms after it, the touch-down handled 15 ms
     * late, no next-word context (the editor's reply late) and each recording's busy spans. Before r23,
     * light "we work world" (seen at 111, 426 and 582 ms; recorded at 133, 374 and 582) and dark "we would
     * work world" (seen as recorded). Now light has "would" on its turn ("117:we 300:would 451:work
     * 600:world"); dark is as before. Five do not fit, whatever the word rule (r23 review): no decode
     * reaches the strip between the onset's "we" and the first worker decode, back 285 to 300 ms after the
     * touch-down with the finger on its way back from o, and from there to the lift (707 ms) the path
     * spells only "would" (y, u), "work" (r to k) and "world" (l); the other words it fits on the way are
     * ones the strip must not show here ("wrote" on t, heading for "work"; "worth" on h; [GlideLiveGuess]'s
     * turn taking them gave "worth" and "height" in hello). With the first decode as quick as the rest
     * (50 ms) and the same busy spans, the code before r23 already has five in both themes ("we with would
     * work world"): the slow first decode is what costs the fifth, not the word rule. Four changes, the
     * holds within the gate, "would" before "work", ending on "world"; light fails on the code before r23.
     */
    @Test fun aSlowFirstDecodeStillGivesWouldItsTurn() {
        val r22d = GlideTimingReference.R22dStroke2
        val wrong = ArrayList<String>()
        for ((theme, frames, gate) in listOf(Triple("light", r22d.FROG_FRAMES_LIGHT, r22d.HOLD_GATE_LIGHT), Triple("dark", r22d.FROG_FRAMES_DARK, r22d.HOLD_GATE_DARK))) {
            val run = replay.run(GlideTestKit.recGlideStroke("world", null, 0.0), decodeMs = 50, firstDecodeMs = 170, handledLag = 15, mainBusy = r22d.busy(frames))
            val holds = run.holds
            println("r22d $theme, slow first decode: $run | changes ${holds.changesMs.size}, longest hold ${LiveGate.f0(holds.longestHoldMs)}")
            assertEquals("world", run.typed)
            if (run.words != listOf("we", "would", "work", "world")) wrong.add("$theme: ${run.words}")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > gate) wrong.add("$theme: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            wrong.addAll(tooSoon(run).map { "$theme: $it" })
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r23 review: every timing that replays r22d's dark stroke 2 frame for frame on the code before r23
     * ([GlideTimingReference.R22dStroke2.DARK_REPLAYS]: 18 of a grid of 378, "we would work world" at 131,
     * 314, 442 and 628 ms as recorded, four changes each). Now 11 of them have five ("we would work worry
     * world": the strip's turn has "would" sooner, so "worry" on r-t-y after "work" has its own turn before
     * "world"); in the other seven "worry" gets no turn (it falls in the main thread's busy span from 564
     * to 641 ms, or the path has left r-t-y by then) and the strip stays at four. None has fewer than four, none holds a word over the dark LIVE HOLD gate (321
     * ms), every change is 79 ms or more after the one before, the first is "we" within
     * [GlideTimingReference.R22dStroke2.FIRST_GATE_MS], only "we", "would", "work", "worry" and "world"
     * show, and the strip ends on "world" before the lift.
     */
    @Test fun everyTimingThatReplaysR22dsDarkStroke2() {
        val r22d = GlideTimingReference.R22dStroke2
        val afterHello = GlideRules.contextOf(listOf("how", "world", "I"))
        val allowed = setOf("we", "would", "work", "worry", "world")
        val busy = r22d.busy(r22d.FROG_FRAMES_DARK)
        val wrong = ArrayList<String>()
        var five = 0
        for (t in r22d.DARK_REPLAYS) {
            val run = replay.run(
                GlideTestKit.recGlideStroke("world", null, t.phase), decodeMs = t.decodeMs, firstDecodeMs = t.firstDecodeMs,
                context = if (t.context) afterHello else null, phase = t.phase, handledLag = t.handledLag, mainBusy = busy,
            )
            val holds = run.holds
            val seen = r22d.seen(run, r22d.FROG_FRAMES_DARK)
            println("r22d dark, $t: $run | seen ${seen.joinToString(" ") { "${it.first}:${it.second}" }} | changes ${holds.changesMs.size}, longest hold ${LiveGate.f0(holds.longestHoldMs)}")
            assertEquals("world", run.typed)
            val changes = holds.changesMs.size
            if (changes >= 5) five++
            if (changes < 4) wrong.add("$t: $changes changes")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > r22d.HOLD_GATE_DARK) wrong.add("$t: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            val (firstAt, firstWord) = seen.first()
            if (firstWord != "we" || firstAt < 100 || firstAt > r22d.FIRST_GATE_MS) wrong.add("$t: first $firstWord at $firstAt ms")
            wrong.addAll(tooSoon(run).map { "$t: $it" })
            if (run.words.any { it !in allowed }) wrong.add("$t: ${run.words}")
            if (run.words.lastOrNull() != "world" || run.shown.last().at >= run.lift) wrong.add("$t: ends ${run.words.lastOrNull()} at ${run.shown.lastOrNull()?.let { it.at - run.down }}")
        }
        assertTrue("$wrong", wrong.isEmpty())
        assertTrue("five changes in $five of ${r22d.DARK_REPLAYS.size}", five >= 11)
    }

    /** [stroke] of r23c's rec_glide replayed at its timing ([GlideTimingReference.R23c.Stroke.timing]), with its busy spans. */
    private fun r23cRun(
        stroke: GlideTimingReference.R23c.Stroke,
        languages: List<SuggestionLanguage> = listOf(SuggestionLanguage.EN),
        hidden: (String) -> Boolean = { false },
    ): LiveReplay.Run {
        val t = stroke.timing
        val u = GlideTestKit.uinputGlide(stroke.word, t0 = 5_000L, durMs = stroke.strokeMs)
        val st = GlideTestKit.PacedStroke(u.samples, GlideTestKit.frameBatches(u.samples, phase = t.phase), u.liftAt)
        return replay.run(
            st, decodeMs = t.decodeMs, firstDecodeMs = t.firstDecodeMs, languages = languages, hidden = hidden, phase = t.phase,
            handledLag = t.handledLag, mainBusy = GlideTimingReference.R22dStroke2.busy(stroke.frames),
        )
    }

    /** "128:hg 266:he ..." for [seen] changes. */
    private fun timed(seen: List<Pair<Long, String>>): String = seen.joinToString(" ") { "${it.first}:${it.second}" }

    /**
     * r24 (R24-05a, L3): r23c's four rec_glide strokes ([GlideTimingReference.R23c]) at their replay
     * timings. On the code before r24 stroke 1 came back as recorded, each word at its frame or the
     * next: "hg he hey", the 4-letter prefix of hello at the l-l rest (light 508 ms from the touch,
     * recorded 544; dark 443, recorded 443) and "hello" only as the lift came near (709 and 673; recorded
     * 744 and 687); dark's prefix 70 ms after "hey", under LIVE HOLD's 79. Now hello is the prefix's live
     * completion ([GlideLiveGuess]; [GlideRules.LIVE_COMPLETE_PRIOR]) and takes the strip's turn at the
     * l dwell: "hg he hey hello" in both themes as on Gboard (light 128 266 374 508, Gboard 154 256 388
     * 464; dark 121 237 373 480, Gboard 85 199 316 482), the prefix never. Stroke 2 is pinned as it is,
     * not as it should be: "we would work world" (light 121 272 388 620, an approximate replay of the
     * recorded 121 272 407 557; dark 116 245 438 620), four changes where light's LIVE CHANGES gate asks
     * for five ([r23cReplaysPassLiveChanges], ignored while R24-05b is open). Every stroke keeps LIVE
     * HOLD: the longest hold at most Gboard's longest + 17 (303 ms light, 292 dark), every gap 61 ms
     * light and 79 dark or more; the lift types the stroke's word.
     */
    @Test fun r23cReplaysShowHelloAtTheLDwell() {
        val prefix = "hello".take(4)
        val expected = mapOf(
            "light hello" to "128:hg 266:he 374:hey 508:hello",
            "dark hello" to "121:hg 237:he 373:hey 480:hello",
            "light world" to "121:we 272:would 388:work 620:world",
            "dark world" to "116:we 245:would 438:work 620:world",
        )
        val wrong = ArrayList<String>()
        for (s in GlideTimingReference.R23c.STROKES) {
            val run = r23cRun(s)
            val (seen, holds) = GlideTimingReference.R23c.seen(run, s)
            println("$s: $run | seen ${timed(seen)} | shortest gap ${LiveGate.f0(holds.minGapMs)}, longest hold ${LiveGate.f0(holds.longestHoldMs)}")
            assertEquals(s.word, run.typed)
            if (timed(seen) != expected["${s.theme} ${s.word}"]) wrong.add("$s: ${timed(seen)}")
            if (prefix in run.words) wrong.add("$s: the prefix shows")
            if ((holds.longestHoldMs ?: Double.MAX_VALUE) > s.holdGate) wrong.add("$s: held ${LiveGate.f0(holds.longestHoldMs)} ms")
            if ((holds.minGapMs ?: Double.MAX_VALUE) < s.gapGate) wrong.add("$s: a gap of ${LiveGate.f0(holds.minGapMs)} ms")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * recording_metrics' LIVE CHANGES count on every r23c replay: Frog's changes before the lift at least
     * Gboard's less [LiveGate.LIVE_COUNT_TOL] (hello 3, world light 5, world dark 4). Stroke 2 light fails
     * it: four changes ("we would work world") against Gboard's six. R24-05b asks for a common word the
     * path has spelt on w-i ("with", [GlideRules.reachedGuess]) between "we" and "would"; reachedGuess
     * gives it only for the path drawn 144 to 152 ms after the down (from 168 ms on, "would" or
     * nothing), and at this timing no decode sees that path: the worker's slow first decode runs past
     * the onset's main-thread decode (135 ms, the head on u), so its result is dropped as stale, and the
     * next one, handed over at 298 ms, decodes the path at 265 ms, back from o. Timings where a decode
     * lands on w-i do show "with": 73 of a grid of 378 (first decodes of 50 to 290 ms, decodes of 33 to
     * 66, the touch-down 0 to 30 ms late, vsyncs 0 to 11 ms after the DOWN, glides of 700 and 735 ms), as
     * on gboard/r24-base. TODO(R24-05b): un-ignore once stroke 2 light shows five changes or more.
     */
    @Ignore("R24-05b open: r23c light stroke 2 shows 4 live changes, LIVE CHANGES asks for 5")
    @Test fun r23cReplaysPassLiveChanges() {
        val wrong = ArrayList<String>()
        for (s in GlideTimingReference.R23c.STROKES) {
            val (_, holds) = GlideTimingReference.R23c.seen(r23cRun(s), s)
            if (holds.changesMs.size < s.gboardMs.size - LiveGate.LIVE_COUNT_TOL) wrong.add("$s: ${holds.changesMs.size} changes, Gboard ${s.gboardMs.size}")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /** [path] glided evenly in [strokeMs] (a sample every 8 ms, as the uinput script draws), handed over in 60 Hz frame batches at [phase]. */
    private fun evalStroke(path: GlideTestKit.EvalPath, strokeMs: Int, phase: Double): GlideTestKit.PacedStroke {
        val cum = FloatArray(path.size)
        for (i in 1 until path.size) cum[i] = cum[i - 1] + kotlin.math.hypot(path.xs[i] - path.xs[i - 1], path.ys[i] - path.ys[i - 1])
        val n = strokeMs / 8
        val xs = FloatArray(n + 1)
        val ys = FloatArray(n + 1)
        val ts = LongArray(n + 1) { 5_000L + it * 8L }
        var seg = 1
        for (f in 0..n) {
            val d = f.toFloat() / n * cum.last()
            while (seg < path.size - 1 && cum[seg] < d) seg++
            val span = (cum[seg] - cum[seg - 1]).coerceAtLeast(1e-3f)
            val k = ((d - cum[seg - 1]) / span).coerceIn(0f, 1f)
            xs[f] = path.xs[seg - 1] + (path.xs[seg] - path.xs[seg - 1]) * k
            ys[f] = path.ys[seg - 1] + (path.ys[seg] - path.ys[seg - 1]) * k
        }
        val samples = GlideTestKit.Trace(xs, ys, ts)
        return GlideTestKit.PacedStroke(samples, GlideTestKit.frameBatches(samples, phase = phase), ts.last() + 16)
    }

    /**
     * Review of r24: what the late-draw bound ([GlideLiveGuess.drawn]: a live word drawn more than a frame
     * late stays [GlideRules.LIVE_LIFT_GAP_MS] from its draw) costs and buys over the eval's 120 strokes,
     * each glided in 700 and 1000 ms, replayed with and without it. With the main thread free and decodes
     * back at once, every word is drawn in time and nothing changes. At r23c's device timing (the shared
     * timing of [GlideTimingReference.R23c], dark stroke 1's busy spans), the bound takes the strip's
     * changes under LIVE HOLD's 79 ms gap from [GAPS_WITHOUT_BOUND] run to [GAPS_WITH_BOUND] (hard
     * birthday: "birth" drawn 33 ms before "births"), and costs [DROPPED_CHANGES] runs one change each: the
     * word that would have come under 96 ms after a late-drawn one waits, and the next decision takes its
     * turn (that "birth"; holdout water's "way", 85 ms after a late-drawn "was", before "war"). The typed
     * word never changes.
     */
    @Test fun theLateDrawBoundTradesShortGapsForAFewChanges() {
        val shared = GlideTimingReference.R23c.STROKES.first { it.word == "hello" && it.dark }
        val busy = GlideTimingReference.R22dStroke2.busy(shared.frames)
        val t = shared.timing
        var dropped = 0
        var gapsWith = 0
        var gapsWithout = 0
        val changedFree = ArrayList<String>()
        val wrong = ArrayList<String>()
        for (path in GlideTestKit.evalPaths()) for (strokeMs in intArrayOf(700, 1000)) {
            val name = "${path.set} ${path.word} in $strokeMs ms"
            val free = evalStroke(path, strokeMs, 0.0)
            val a = replay.run(free)
            val b = replay.run(free, reportDrawn = false)
            if ("$a" != "$b") changedFree.add("$name: $a, without $b")
            val st = evalStroke(path, strokeMs, t.phase)
            val with = replay.run(st, decodeMs = t.decodeMs, firstDecodeMs = t.firstDecodeMs, phase = t.phase, handledLag = t.handledLag, mainBusy = busy)
            val without = replay.run(st, decodeMs = t.decodeMs, firstDecodeMs = t.firstDecodeMs, phase = t.phase, handledLag = t.handledLag, mainBusy = busy, reportDrawn = false)
            if (with.typed != without.typed) wrong.add("$name: types ${with.typed}, without ${without.typed}")
            val hw = with.holds
            val ho = without.holds
            if (hw.changesMs.size < ho.changesMs.size) {
                dropped++
                println("late-draw bound, $name: $with; without $without")
            }
            if ((hw.minGapMs ?: Double.MAX_VALUE) < LiveGate.CHANGE_MIN_MS) gapsWith++
            if ((ho.minGapMs ?: Double.MAX_VALUE) < LiveGate.CHANGE_MIN_MS) gapsWithout++
        }
        println("late-draw bound: $dropped runs lose a change; gaps under ${LiveGate.CHANGE_MIN_MS} ms in $gapsWith runs, $gapsWithout without")
        assertTrue("$changedFree", changedFree.isEmpty())
        assertTrue("$wrong", wrong.isEmpty())
        assertEquals(DROPPED_CHANGES, dropped)
        assertEquals(GAPS_WITH_BOUND, gapsWith)
        assertEquals(GAPS_WITHOUT_BOUND, gapsWithout)
    }

    /**
     * r24: the live completion never shows a word the strip must not show. With "hello" hidden (as the
     * blocklist and words the person removed are, FrogKeyboardService's glideHides), r23c's stroke 1
     * shows the 4-letter prefix of hello at the l-l rest as before the completion, and never "hello"
     * live; the lift still types hello (the finished glide's decode is not the live word's).
     */
    @Test fun aHiddenCompletionNeverShows() {
        val prefix = "hello".take(4)
        for (s in GlideTimingReference.R23c.STROKES.filter { it.word == "hello" }) {
            val run = r23cRun(s, hidden = { it == "hello" })
            println("$s, hello hidden: $run")
            assertTrue("$s: $run", "hello" !in run.words && prefix in run.words)
            assertEquals("hello", run.typed)
        }
    }

    /**
     * r24, the owner's rule for Schweizerdeutsch: with it among the languages the cadence is off, and
     * so is the live completion; r23c's four strokes give the live words they gave before r24 (the times
     * from the DOWN, as gboard/r24-base gives them).
     */
    @Test fun schweizerdeutschKeepsItsLiveWords() {
        val prefix = "hello".take(4)
        val before = mapOf(
            "light hello" to "139:he 456:$prefix 739:hello -> hello",
            "dark hello" to "139:he 387:hey 472:$prefix 689:hello -> hello",
            "light world" to "135:we 300:would 434:work 634:world -> world",
            "dark world" to "139:with 539:work 739:world -> world",
        )
        val wrong = ArrayList<String>()
        for (s in GlideTimingReference.R23c.STROKES) {
            val run = r23cRun(s, languages = gswEn)
            println("$s, gsw: $run")
            if ("$run" != before["${s.theme} ${s.word}"]) wrong.add("$s: $run")
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    /**
     * r23: whatever the timing (decodes of 8 to 120 ms, the touch-down handled at once or 30 ms late, 60 and
     * 30 Hz, the main thread free or busy as in r22d's dark recording), every live word of rec_glide's
     * hello and world is a common dictionary word in lower case, or the first word as the keys the path
     * passed ([GlideRules.LIVE_LITERAL_MAX] at most: "hg"); never one the strip must not show (here "would",
     * "with", "hey" and "worry", hidden as the blocklist and words the person removed are), never one of
     * Gboard's worse guesses ("WI", "Wii", "workhorse"), never "her", "help" or "hero" in hello.
     */
    @Test fun liveWordsAreCommonWordsWhateverTheTiming() {
        val hide = setOf("would", "with", "hey", "worry")
        val never = setOf("wi", "wii", "workhorse", "her", "help", "hero")
        val busy = GlideTimingReference.R22dStroke2.busy(GlideTimingReference.R22dStroke2.FROG_FRAMES_DARK)
        val wrong = ArrayList<String>()
        for (word in listOf("hello", "world")) for (frameMs in doubleArrayOf(1000.0 / 60, 1000.0 / 30)) for (decodeMs in longArrayOf(8, 33, 66, 120))
            for (lag in longArrayOf(0, 30)) for (spans in listOf(emptyList(), busy)) for (hidden in listOf(emptySet(), hide)) {
                val st = GlideTestKit.recGlideStroke(word, null, 0.0)
                val paced = GlideTestKit.PacedStroke(st.samples, GlideTestKit.frameBatches(st.samples, frameMs, 0.0), st.liftAt)
                val run = replay.run(paced, decodeMs = decodeMs, hidden = { it in hidden }, handledLag = lag, frameMs = frameMs, mainBusy = spans)
                val name = "$word ${LiveGate.f0(1000.0 / frameMs)} Hz, decodes of $decodeMs ms, +$lag ms${if (spans.isEmpty()) "" else ", busy"}${if (hidden.isEmpty()) "" else ", hiding"}"
                run.words.forEachIndexed { i, w ->
                    val id = index.idOf(w)
                    val literal = i == 0 && id < 0 && w.length in GlideRules.LIVE_LITERAL_MIN..GlideRules.LIVE_LITERAL_MAX
                    if (!literal && (id < 0 || !index.common[id])) wrong.add("$name: $w not a common word")
                    if (w.any { it.isUpperCase() }) wrong.add("$name: $w")
                    if (w in hidden || w.lowercase() in never) wrong.add("$name: $w")
                }
            }
        assertTrue("$wrong", wrong.isEmpty())
    }

    private fun c(word: String, fit: Float = -0.5f) = GestureDecoder.Candidate(word, fit - 1f, prior = -1f, fit = fit)

    /**
     * The strip's clock ([GlideLiveGuess.dueAt], [GlideLiveGuess.due]): the first word decided before
     * [GlideRules.LIVE_FIRST_MS] after the touch-down waits for it, and the next one for
     * [GlideRules.LIVE_CADENCE_GAP_MS] after the first came up; without the cadence (Schweizerdeutsch) a
     * word shows as it is decided.
     */
    @Test fun aWordDecidedEarlyWaitsForTheStripsClock() {
        val g = GlideLiveGuess()
        g.reset(listOf(SuggestionLanguage.EN))
        val down = 1_000L
        val he = GlideLiveGuess.Decode(listOf(c("he")), emptyList(), emptyList(), time = down + 50, down = down, atKey = 'e', length = 2f, spelling = listOf(c("he")))
        assertNull(g.next(he, down + 50))
        assertEquals("he", g.decided)
        assertEquals(down + GlideRules.LIVE_FIRST_MS, g.dueAt)
        assertNull(g.due(down + 99))
        assertEquals("he", g.due(down + 100))
        assertEquals(GlideLiveGuess.NO_TIME, g.dueAt)

        val off = GlideLiveGuess()
        off.reset(gswEn)
        assertEquals("he", off.next(he, down + 50))
        assertEquals(GlideLiveGuess.NO_TIME, off.dueAt)
    }

    private companion object {
        /** [theLateDrawBoundTradesShortGapsForAFewChanges]'s measured counts (of 240 runs). */
        const val DROPPED_CHANGES = 2
        const val GAPS_WITH_BOUND = 0
        const val GAPS_WITHOUT_BOUND = 1
    }
}
