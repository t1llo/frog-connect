package xyz.beffa.frog.companion.keyboard

import kotlin.math.abs
import kotlin.math.floor

/**
 * Timings and distances of touch typing, matched to Gboard (and AOSP LatinIME's config values where
 * Gboard behaves the same). Distances are pixels, built from dp by the density. [longPressMs] is a
 * plain var so a future "Key long press delay" setting can change it without touching the machine.
 */
class TouchConfig(
    density: Float,
    var longPressMs: Long = LONG_PRESS_MS,
    /**
     * The clock touches are handled by, on the base of every event time (SystemClock.uptimeMillis on a
     * device); null in tests that run on event times alone. Delete's repeat runs on it ([handledAt]).
     */
    val clock: Clock? = null,
) {
    /** A millisecond clock that allocates nothing per reading. */
    fun interface Clock {
        fun now(): Long
    }

    /**
     * When the event at [eventTime] is being handled: the [clock]'s time, never before the event. The input
     * pipeline hands a touch over some ms after its event time; LatinIME (and Gboard) arm a held Delete's
     * first repeat as they handle the touch-down (Handler.sendMessageDelayed, [REPEAT_START_MS]), so Frog
     * counts it from here too, not from the event ([RepeatSchedule] for the repeats after it).
     */
    fun handledAt(eventTime: Long): Long {
        val c = clock ?: return eventTime
        return maxOf(c.now(), eventTime)
    }

    /** A sliding finger moves to the neighbouring letter only once it is this far outside the key face. */
    val keyHysteresis = 8f * density
    /** Sliding off Shift or ?123 onto a letter needs only a small step outside the modifier's face. */
    val modifierSlideHysteresis = 2f * density
    /** Space, Enter, emoji and globe count as "slid off" (no action on release) this far outside their face. */
    val actionSlideOff = 18f * density
    val spaceSlideOff = 20f * density

    /**
     * Space opens the language card on a long-press only while 2+ languages are enabled, as on Gboard
     * (with one language a held space does nothing until it is lifted or dragged). The service sets it.
     */
    var spaceLongPressEnabled = false
    /** Space's long-press waits longer than a letter's, so resting on space before a cursor drag never opens it. */
    var spaceLongPressMs = SPACE_LONG_PRESS_MS
    /** Moving this far (Android's touch slop) before space's long-press fires cancels it. */
    val touchSlop = 8f * density

    /**
     * A sideways drag this long on the space bar, once [TRACKPAD_MIN_MS] have passed since touch-down,
     * turns it into a cursor trackpad and moves the cursor its first character; a lift before then
     * types a space however far the finger drifted. Gboard 15.1, measured by Hex (about 45 px on a
     * 2.625 density Pixel 8).
     */
    val trackpadStart = 17f * density
    /** One more character of cursor movement per this much further travel (Gboard: about 33 px at 2.625). */
    val cursorStep = 12.6f * density

    /**
     * A leftward drag this long from Delete is a swipe: the key no longer repeats or deletes on its lift,
     * and from [deleteSwipeStrip] the strip shows its idle state until the lift.
     */
    val deleteSwipeStart = 18f * density
    /**
     * A swipe from Delete this long turns the strip idle ([TouchOutput.deleteSwipeStart]), once per swipe and
     * before its first word ([deleteSwipeBase]). r19c rec_undo_chip (the drag moving 0.46 px/ms from 100 ms
     * after the down): Gboard's strip first changed 252 / 254 ms after the Delete down (light / dark), Frog's
     * at 18 dp 192 / 188 ms, so Gboard's comes about 28 px (9-10 dp) further, at about 27 dp.
     */
    val deleteSwipeStrip = 27f * density
    /**
     * Words a swipe across Delete selects ([TouchRules.swipeWords]): the first at [deleteSwipeBase], one
     * more per [deleteSwipeStep] (165, 270, 375, 480, 585 px at 3 px per dp). Gboard 15.1, measured by
     * the lead with 500 ms swipes from Delete: word 1 comes in at 141-170 px, word 2 at 261-300, word 3
     * at 361-380, word 4 at 461-500, word 5 at 501-600, the same for long and one-letter words. A word
     * goes again only [deleteSwipeHysteresis] short of its threshold, so jitter never flickers.
     */
    val deleteSwipeBase = 55f * density
    val deleteSwipeStep = 35f * density
    val deleteSwipeHysteresis = 4f * density

    val moreKeys = MoreKeysMetrics.forDensity(density)

    companion object {
        /** Gboard's default "Key long press delay" (LatinIME config_default_longpress_key_timeout). */
        const val LONG_PRESS_MS = 300L
        /** Space's long-press (language card, 2+ languages only); the globe keeps [LONG_PRESS_MS]. */
        const val SPACE_LONG_PRESS_MS = 500L
        /**
         * The space bar becomes a cursor trackpad only this long after touch-down ([trackpadStart]): a
         * quick flick that drifts sideways still types its space (Gboard 15.1, measured by Hex).
         */
        const val TRACKPAD_MIN_MS = 180L
        /** A second Shift press this soon after the first tap's release locks caps (ViewConfiguration double-tap timeout). */
        const val DOUBLE_TAP_SHIFT_MS = 300L
        /**
         * A held Delete deletes its first character after this hold, then one every 51.55 ms on average
         * ([REPEAT_PERIOD_CENTI_MS]: LatinIME's 400/50 as Gboard runs it on a device) for as long as it is
         * held, never a whole word.
         * Gboard 15.1, rec_delete_hold (r04b): pressed at 1.297 s, first character gone at 1.734 s. The first
         * is counted from when the keyboard handled the touch-down ([handledAt]), the rest as
         * [RepeatSchedule] says.
         */
        const val REPEAT_START_MS = 400L

        /**
         * How much nearer the handled touch-down than [REPEAT_START_MS] a held Delete's first repeat is
         * due ([RepeatSchedule.start]): Gboard's first repeat lands about 6 ms nearer its touch than Frog's
         * did from its handled clock. rec_delete_hold (a 4.0 s hold), first change after the press on the
         * recording clock: Gboard 398 384 411 380 431 393 406 375 ms (r19c-r22d both themes, mean 397),
         * Frog at the full 400 402 401 388 408 410 411 (r21c-r22d, mean 403); time per character the same
         * (pooled r20c-r22d, light / dark: Gboard 51.05 / 51.10, Frog 51.09 / 50.93). With the full 400
         * Frog's 71st delete was due 4009 ms after the handled down, so a 4.0 s lift never reached it and
         * Frog deleted 70 in all six r21c-r22d holds, while Gboard's count falls either side with its phase
         * (70 in r20c and r22c, 70 / 71 in r21c, 71 in r22d, r19c and r07c). From 394 the 70th is due at
         * 3951 and the 71st at 4003: a 4.0 s hold deletes 70, or 71 when its lift is handled 4 ms or more
         * later after its event than the down was ([DeleteRepeatTimingTest]). The period is unchanged.
         */
        const val REPEAT_ANCHOR_LEAD_MS = 6L

        /** LatinIME's nominal repeat interval; Gboard's repeats come [REPEAT_PERIOD_CENTI_MS] apart on a device. */
        const val REPEAT_INTERVAL_MS = 50L

        /**
         * How far apart a held Delete's repeats come on average, in hundredths of a ms: 51.55 ms
         * ([repeatDueAt]). LatinIME re-arms the repeat timer 50 ms after it handles a repeat
         * (PointerTracker.onKeyRepeat), so Gboard's period is 50 ms plus its main looper's lateness. Measured
         * on r20c rec_delete_hold (a 4.0 s hold over "The quick brown fox jumps over the lazy dog and then
         * runs back home again before dinner"), recording clock, light / dark: Gboard deleted 70 / 70
         * characters at 51.11 / 51.29 ms each and kept "The quick brown f" (first change +398 / +384 ms after
         * the press); Frog, on an anchored 51 ms, deleted 71 / 71 at 50.68 / 50.64 (+385 / +391). Frog's own
         * 51 ms measuring 50.66 puts the recording clock at about 0.9934 of real time, so Gboard's true period
         * is about 51.45 / 51.63 ms, 51.55 on average; 51 (fitted to r07c's 51.0 on the recording clock) was
         * 0.55 ms short a repeat, 38 ms over 70, enough for a 71st delete before a 4.0 s lift. Gboard deleted
         * 71 in r07c and r19c: its count flips with its phase, its period does not. With 51.55 the 70th
         * delete (k = 69) is due 3557 ms after the first and the 71st 3609 (3608.5 rounded up): from the
         * first at 394 ms ([REPEAT_ANCHOR_LEAD_MS]) 3951 and 4003 ms after the handled down. A whole 52 ms
         * would run 0.45 ms slow a repeat.
         */
        const val REPEAT_PERIOD_CENTI_MS = 5_155L

        /**
         * When repeat [index] (0 = the first) of a held Delete's series whose first is due at [anchor] is
         * due: [anchor] + [index] x 51.55 ms ([REPEAT_PERIOD_CENTI_MS]), rounded to the nearest ms (halves
         * up). The fraction is carried by the index, so it never drifts. Allocation-free.
         */
        fun repeatDueAt(anchor: Long, index: Int): Long = anchor + (index * REPEAT_PERIOD_CENTI_MS + 50L) / 100L

        /**
         * Two spaces this close together end the sentence. Gboard 15.1 (Hex's black-box test): a 0.87 s
         * gap gave "word. ", a 1.07 s gap did not; 1 s sits inside that bracket (LatinIME's is 1.1 s).
         */
        const val DOUBLE_SPACE_MS = 1_000L
    }
}

/**
 * When a held Delete repeats: one series per Delete (each touch pointer's, the emoji bar's), reused press
 * after press, so nothing is allocated per press or repeat.
 *
 * Repeat k (0 = the first, [TouchConfig.REPEAT_START_MS] less [TouchConfig.REPEAT_ANCHOR_LEAD_MS] after
 * the handled touch-down) is due at
 * [TouchConfig.repeatDueAt] of the series' anchor and k: 51.55 ms apart on average, however late each
 * timer runs or however long its delete takes, so lateness never adds up. Chained from each handling
 * (r19), Frog's timer ran about 1-3 ms late a repeat and its light r19c hold took 51.73 ms a character
 * against Gboard's 50.56 (recording clock). A repeat handled at or after the next one's due time (a busy
 * main thread) starts a new series at its handling, the next one [TouchConfig.repeatDueAt] (52 ms) after
 * it: never two repeats back to back, never a burst to catch up.
 */
class RepeatSchedule {
    /** When the series' first repeat is due (or, after a re-anchor, the repeat that started it was handled). */
    private var anchor = 0L
    /** The index in the series of the repeat due next. */
    private var index = 0

    /**
     * A press whose touch-down was handled at [handledDownAt] starts a series: returns its first repeat's
     * due time, 394 ms on ([TouchConfig.REPEAT_START_MS] - [TouchConfig.REPEAT_ANCHOR_LEAD_MS]).
     */
    fun start(handledDownAt: Long): Long {
        anchor = handledDownAt + TouchConfig.REPEAT_START_MS - TouchConfig.REPEAT_ANCHOR_LEAD_MS
        index = 0
        return anchor
    }

    /**
     * The repeat due now was handled at [handledAt]: returns when the next one is due. Called as the
     * repeat is handled, before its delete runs, as LatinIME's PointerTracker.onKeyRepeat re-arms it.
     */
    fun next(handledAt: Long): Long {
        index++
        val due = TouchConfig.repeatDueAt(anchor, index)
        if (handledAt < due) return due
        anchor = handledAt
        index = 1
        return TouchConfig.repeatDueAt(anchor, index)
    }
}

/** Pure rules behind delete, the space-bar trackpad and the double-space period, kept apart from Android for tests. */
object TouchRules {
    /**
     * Whether Delete's [repeat] removes a whole word: never. Gboard's held Delete takes one character
     * every 51.55 ms however long it is held (rec_delete_hold, over 4 s of repeats, no word jump); only a
     * swipe across Delete takes words.
     */
    @Suppress("UNUSED_PARAMETER")
    fun deletesWord(repeat: Int): Boolean = false

    /**
     * Whether a held Delete's [repeat] (1, 2, …) clicks or buzzes: every other one, 1, 3, 5, …, as
     * LatinIME thins it (PERIOD_FOR_AUDIO_AND_HAPTIC_FEEDBACK_IN_KEY_REPEAT, 2). The emoji panel's
     * Delete ([DeleteHold]) asks; the keys' ([KeyTouchMachine]) apply the same period.
     */
    fun repeatFeedback(repeat: Int): Boolean = repeat % 2 == 1

    /**
     * Whether Delete's [repeat] is the first delete of its press: a tap's (0, on release) or a hold's
     * first repeat (1, at [TouchConfig.REPEAT_START_MS]). Only that one undoes an autocorrection or a
     * double-space period and takes a whole glided word, as LatinIME's first backspace does. The emoji
     * panel's Delete sends the same ([DeleteHold]).
     */
    fun isFirstOfPress(repeat: Int): Boolean = repeat <= 1

    /** Characters at the end of [text] that [wordCount] whole words take, with the spaces after them. */
    fun spanForWordsFromEnd(text: CharSequence, wordCount: Int): Int {
        if (wordCount <= 0 || text.isEmpty()) return 0
        var i = text.length
        var found = 0
        while (i > 0 && found < wordCount) {
            while (i > 0 && text[i - 1].isWhitespace()) i--
            if (i == 0) break
            val end = i
            while (i > 0 && !text[i - 1].isWhitespace()) i--
            if (i < end) found++
        }
        return text.length - i
    }

    /**
     * Words a swipe [dx] pixels left from Delete selects, given the [current] count: none before
     * [TouchConfig.deleteSwipeBase], then one more per [TouchConfig.deleteSwipeStep], each exactly at its
     * threshold on the way out. Moving back, a word goes only [TouchConfig.deleteSwipeHysteresis] short
     * of its threshold, so jitter at a boundary never flickers.
     */
    fun swipeWords(dx: Float, current: Int, cfg: TouchConfig): Int {
        val exact = swipeWordsAt(dx, cfg)
        if (exact >= current) return exact
        return minOf(current, swipeWordsAt(dx + cfg.deleteSwipeHysteresis, cfg))
    }

    /** Words at [dx] without hysteresis: 0 before the base, then 1 + whole steps past it. */
    private fun swipeWordsAt(dx: Float, cfg: TouchConfig): Int =
        if (dx < cfg.deleteSwipeBase) 0 else floor((dx - cfg.deleteSwipeBase) / cfg.deleteSwipeStep).toInt() + 1

    /**
     * Characters the cursor moves for a trackpad drag [dx] px from where the finger went down (negative
     * = left): none before [TouchConfig.trackpadStart], the first one there, then one more per
     * [TouchConfig.cursorStep].
     */
    fun cursorSteps(dx: Float, cfg: TouchConfig): Int {
        val d = abs(dx)
        if (d < cfg.trackpadStart) return 0
        val n = ((d - cfg.trackpadStart) / cfg.cursorStep).toInt() + 1
        return if (dx < 0f) -n else n
    }

    /** Whether a space at [now] follows the previous one at [lastSpaceAt] closely enough for "word. " (0 = none). */
    fun isDoubleSpace(now: Long, lastSpaceAt: Long): Boolean =
        lastSpaceAt > 0L && now >= lastSpaceAt && now - lastSpaceAt < TouchConfig.DOUBLE_SPACE_MS

    /** What Backspace right after a double-space period puts back: the two spaces that were typed. */
    const val DOUBLE_SPACE_REVERT = "  "
}

/**
 * Key preview timing, as Gboard shows it: a 17 ms pop from 98% to full size; after release the bubble
 * stays fully opaque and full size for [LINGER_MS], then disappears in a single frame; nothing ever
 * fades translucent over the keys.
 *
 * Round 19 refit it on r18c, the first capture where both keyboards got the same uinput touch
 * timeline (rec_typing: 40 ms down, 60 ms up, 250 ms between words). Gboard's bubbles stay a median
 * 33 / 39 ms (light / dark) after a word-final lift and 59 / 63 ms after a mid-word one, and it never
 * shows a released bubble next to a newer one: 0 of 158 and 0 of 151 frames with two bubbles, where
 * Frog's 77 ms (fitted on older `input`-paced captures, whose lag it absorbed) showed 15 and 12. So
 * [LINGER_MS] is 48, within 15 ms (under one 60 Hz frame) of both classes, and [Pool] removes a
 * released bubble the moment a newer touch's bubble shows or a newer touch is held when it lifts.
 *
 * In rec_rollover (a key every 70 ms, each held 100 ms, so 30 ms of overlap) Gboard commits the older
 * key and draws it at rest at the newer key's down, draws the newer key's press and bubble in the same
 * frame there, and keeps the older bubble beside the newer one until the older finger lifts, never
 * three (r20c: t and h at 1066 ms light, t's label unfaded and its face at rest, t's bubble gone at its
 * lift at 1100). r21c shows two bubbles in 10 / 12 recorded frames (light / dark; longest runs 2), each
 * newer key's bubble in the frame that first shows it pressed. The older bubble goes at its own lift:
 * within about a frame beside a newer letter's bubble (median +16 / +12 ms after the lift), and so
 * does a word's last letter rolled into a held space (r21c and r22c, 16 taps: gone a median 33 ms
 * after the first frame with the space pressed, its lift being 30 ms after the space's down, with the
 * space pressed and no bubble for a frame or two before the next letter's in 15). The touch machine
 * keeps that bubble held in the pool (no release) and releases it at the older finger's lift: at once
 * beside a newer letter's bubble or a held space, else lingering.
 * Every key is drawn normally again the moment it is let go if it showed a bubble; one without a
 * bubble keeps its pressed colour a little longer ([pressHoldMs], [pressAmount]), but a held space let
 * go by the next letter's down is at rest in that letter's first frame ([holdsAtNewerDown]).
 */
object PreviewTiming {
    const val SHOW_MS = 17L
    const val LINGER_MS = 48L

    /**
     * The least time a bubble stays on screen from the first frame that drew it, whatever its
     * [LINGER_MS] says: a frame that comes late (the UI thread busy between a tap and its first
     * draw) must not eat the linger, as it did to the "o" of r07c rec_typing light "world". One 60 Hz
     * frame under [LINGER_MS], so a tap drawn in the frame after its release never outlives its linger.
     * A newer touch's bubble still overrides it ([Pool.show], [Pool.release]).
     */
    const val MIN_ON_SCREEN_MS = LINGER_MS - 16L

    /** Gboard removes a released bubble in one frame: no fade, no shrink. */
    const val DISMISS_MS = 0L

    /**
     * How long a key without a preview bubble (Delete, Enter, Shift, ?123, emoji, globe, the number
     * pads' keys) keeps its full pressed colour after release, then idle in one step: Gboard shows no
     * fade, but its pressed fill outlasts the touch. r18c rec_typing, recorded frames pressed per 40 ms
     * tap: Delete 1.9 on Gboard against Frog's 1.1 with no hold; with 20 ms r19c reads Frog 1.9
     * against Gboard's 2.0 (Gboard's visible span 44-63 ms light, 23-93 dark, mean about 55). Only
     * Delete is measured: Enter, Shift, ?123, globe, emoji and the pads' keys keep 20 ms unmeasured.
     * The space bar has its own, shorter hold ([SPACE_PRESS_HOLD_MS]); [pressHoldMs] picks per key.
     */
    const val PRESS_HOLD_MS = 20L

    /**
     * The space bar's pressed hold. rec_typing (40 ms taps, 100 ms down to down), visible press span per
     * space tap: Gboard 66 0 44 25 20 / 0 27 52 50 24 ms (r19c light / dark) and 28 0 21 52 60 /
     * 35 61 59 27 61 (r18c), a mean of about 36 ms or 1.2-1.4 recorded frames per tap. Frog spanned
     * about 20 ms (1.0 frame) with no hold (r18c) and 57-74 ms (2.6-3.0 frames) with [PRESS_HOLD_MS]
     * (r19c); between the two, Gboard's 36 ms falls at a hold of 7-8 ms. Read against the lift instead
     * (first recorded frame without the fill, ms after the up), Gboard goes idle about 10 ms after it
     * (r18c and r19c, both themes), Frog about -5 with no hold and +23 (r19c light) with 20, which also
     * puts it near 8. The view draws at vsync, so per tap the fill either ends at the first frame
     * after the lift (when that frame comes 8 ms or more after it, about half the taps at 60 Hz) or
     * one frame later: about half a frame more per tap on average. Only the letter and symbol
     * layouts' space bar: the pads' space key keeps [PRESS_HOLD_MS] ([pressHoldMs]).
     */
    const val SPACE_PRESS_HOLD_MS = 8L

    /** A key held under its preview bubble keeps 30% of its label contrast (Gboard). */
    const val PRESSED_LABEL_FADE = 0.7f

    private const val SHOW_FROM_SCALE = 0.98f

    /**
     * How long a key of [type] without a preview keeps its pressed colour after release ([pressAmount]);
     * [pad] is a number or phone pad, whose space key is unmeasured and keeps [PRESS_HOLD_MS].
     */
    fun pressHoldMs(type: KeyType, pad: Boolean): Long =
        if (type == KeyType.SPACE && !pad) SPACE_PRESS_HOLD_MS else PRESS_HOLD_MS

    /**
     * Whether a key of [type] let go by a newer key's down (rollover: [KeyTouchMachine] types it there,
     * in the call that presses the newer key and shows its bubble) still keeps its [pressHoldMs]. The
     * letter and symbol space bar does not: Gboard draws it at rest in the frame that first shows the
     * newer key pressed with its bubble (r21c and r22c rec_rollover, 12 of 12 space taps whose next
     * letter's bubble is seen, both themes). With [SPACE_PRESS_HOLD_MS] there, that frame, drawn under
     * 8 ms after the down, still showed the space pressed and its end waited for one more redraw: r22c
     * Frog let it go 30-50 ms after the newer bubble, 4.8 / 5.8 recorded frames a tap against Gboard's
     * 2.2. A space let go at its own lift keeps its hold. Every other key keeps it too (a letter with a
     * bubble has none; the rest are unmeasured).
     */
    fun holdsAtNewerDown(type: KeyType, pad: Boolean): Boolean = type != KeyType.SPACE || pad

    /**
     * The release time a key of [type] let go at [now] keeps for [pressAmount] (the view's
     * `Slot.releasedAt`): [now], or 0 (idle at once) for one let go at a newer key's down ([atNewerDown])
     * that [holdsAtNewerDown] says keeps no hold.
     */
    fun letGoAt(now: Long, type: KeyType, pad: Boolean, atNewerDown: Boolean): Long =
        if (atNewerDown && !holdsAtNewerDown(type, pad)) 0L else now

    /**
     * How pressed a key looks at [now]: 1 while [pressed]; a key without a preview keeps 1 for
     * [holdMs] ([pressHoldMs]) after [releasedAt] and is idle (-1) from then on, in one step. A key
     * that showed a preview ([previewed]) is idle the moment it is released: its face and label come
     * back at full strength under the lingering bubble.
     */
    fun pressAmount(pressed: Boolean, releasedAt: Long, now: Long, previewed: Boolean, holdMs: Long): Float {
        if (pressed) return 1f
        if (releasedAt == 0L || previewed) return -1f
        return if (now - releasedAt in 0 until holdMs) 1f else -1f
    }

    /**
     * When a key released at [releasedAt] with [previewed] and [holdMs] as for [pressAmount] next
     * changes its look (its hold ends), or 0 when it already is idle at release. The view redraws then.
     */
    fun pressChangesAt(releasedAt: Long, previewed: Boolean, holdMs: Long): Long =
        if (releasedAt == 0L || previewed || holdMs <= 0L) 0L else releasedAt + holdMs

    /**
     * Label alpha (0..255) of a key at [press] ([pressAmount]). Only a key held under its own preview
     * bubble is faded; nothing else dims, also not while the space bar is a cursor trackpad.
     */
    fun labelAlpha(press: Float, underPreview: Boolean): Int =
        if (press > 0f && underPreview) (255f * (1f - PRESSED_LABEL_FADE * press)).toInt() else 255

    /**
     * The bubbles on screen, as plain bookkeeping (the overlay keeps their rects and labels in arrays
     * of the same [capacity]). Nothing is allocated after construction.
     *
     * A released bubble lingers [LINGER_MS] only while nothing newer is up, as Gboard's do on the
     * r18c uinput captures (no frame of rec_typing with a released bubble beside a newer one):
     *  - a new touch's bubble ([show] with newTouch) removes every released bubble of another key in
     *    the frame that first draws it, so the screen never goes blank between them; a key pressed
     *    again while its own bubble lingers ("ll" of "hello") gets that bubble back;
     *  - a key lifted while a newer touch's bubble is held goes at once ([release]): in rollover the
     *    two held keys show together, a lifted one never stays beside them.
     * A bubble its touch keeps after its key was typed (rollover: the older finger is still down) is
     * still held here, so a new touch's bubble, shown at its down in the same frame as its press, leaves
     * it alone; it is released when that finger lifts (at once while the newer touch's bubble is still
     * up, held or lingering, or a newer space is held, else lingering: [KeyTouchMachine] decides), so two
     * show for each pair's overlap and never three.
     * Two held bubbles and a lingering one fit in a capacity of 3 or more. A finger sliding to a
     * neighbour moves its own bubble and removes nothing else.
     */
    class Pool(val capacity: Int) {
        private val pointer = IntArray(capacity) { -1 }
        private val key = IntArray(capacity) { NO_KEY }
        private val shownAt = LongArray(capacity)
        /** Order of showing, for drawing the newest bubble on top (equal timestamps still order). */
        private val serial = LongArray(capacity)
        /** Order of the touches the bubbles belong to: a slide keeps its touch's, a key down takes a new one. */
        private val touch = LongArray(capacity)
        private val releasedAt = LongArray(capacity)
        /** When the bubble was first drawn ([drawOrder]), 0 until then: [MIN_ON_SCREEN_MS] counts from it. */
        private val drawnAt = LongArray(capacity)
        private val active = BooleanArray(capacity)
        private var nextSerial = 1L
        private var nextTouch = 1L

        /**
         * A finger's bubble shows for [keyId] at [now], and the index to draw into is returned: on a key
         * down ([newTouch]) or as the finger slides onto another key. A sliding finger's own held bubble
         * moves along; a key whose bubble still lingers gets that bubble back; otherwise a free index is
         * used, and with none left the oldest released bubble (or, with every bubble held, the oldest
         * one) is taken over. On a key down every other released bubble goes (the new one is drawn in
         * the same frame, so no frame is blank between them).
         *
         * A new touch never takes over another touch's bubble: a bubble still held under the same
         * pointer id belongs to an earlier touch whose lift never reached the pool (a lost or late up
         * in a fast burst, where Android reuses pointer id 0 for every tap), so it is released at [now]
         * as a lifted bubble would be (and so goes with the other released ones unless it is this same
         * key's), and the new key gets a bubble of its own.
         */
        fun show(pointerId: Int, now: Long, keyId: Int = NO_KEY, newTouch: Boolean = false): Int {
            var slot = held(pointerId)
            if (newTouch && slot >= 0) {
                releasedAt[slot] = now.coerceAtLeast(1L)
                slot = -1
            }
            val touchOrder = if (slot >= 0) touch[slot] else nextTouch++
            if (keyId != NO_KEY) {
                val lingering = lingering(keyId, now)
                if (lingering >= 0) {
                    // The finger slid here: its bubble on the key it left goes, as a sliding bubble would.
                    if (slot >= 0 && slot != lingering) active[slot] = false
                    slot = lingering
                }
            }
            if (newTouch) {
                for (i in 0 until capacity) if (i != slot && active[i] && releasedAt[i] != 0L) active[i] = false
            }
            if (slot < 0) slot = takeSlot(now)
            pointer[slot] = pointerId
            key[slot] = keyId
            shownAt[slot] = now
            serial[slot] = nextSerial++
            touch[slot] = touchOrder
            releasedAt[slot] = 0L
            drawnAt[slot] = 0L
            active[slot] = true
            return slot
        }

        /**
         * The finger lifted at [now]: its bubble lingers for [LINGER_MS], or goes at once with [linger]
         * false or while a newer touch's bubble is held (rollover). Other bubbles are left alone.
         * Returns its index or -1.
         */
        fun release(pointerId: Int, now: Long, linger: Boolean): Int {
            val i = held(pointerId)
            if (i < 0) return -1
            if (linger && !newerHeld(i)) releasedAt[i] = now.coerceAtLeast(1L) else active[i] = false
            return i
        }

        fun clear() {
            for (i in 0 until capacity) active[i] = false
        }

        /**
         * Every released bubble still lingering goes at once (a gesture took over the keyboard: the
         * space trackpad, the language card); held ones stay. Returns whether any went.
         */
        fun dropReleased(): Boolean {
            var any = false
            for (i in 0 until capacity) {
                if (active[i] && releasedAt[i] != 0L) {
                    active[i] = false
                    any = true
                }
            }
            return any
        }

        /** Whether bubble [i] is still on screen at [now]; a bubble whose linger is over is freed. */
        fun isVisible(i: Int, now: Long): Boolean {
            if (!active[i]) return false
            if (PreviewTiming.isGone(now, releasedAt[i], drawnAt[i])) {
                active[i] = false
                return false
            }
            return true
        }

        fun visibleCount(now: Long): Int {
            var n = 0
            for (i in 0 until capacity) if (isVisible(i, now)) n++
            return n
        }

        /**
         * Writes the visible bubbles' indices into [out], oldest first (so drawing in that order puts
         * the newest on top), and returns how many there are; the overlay draws them at [now]. A bubble
         * drawn for the first time is noted then: it stays at least [MIN_ON_SCREEN_MS] from this frame,
         * and one not drawn before is drawn now even if its linger ran out while no frame came.
         * Allocation-free.
         */
        fun drawOrder(now: Long, out: IntArray): Int {
            var n = 0
            for (i in 0 until capacity) {
                if (active[i] && drawnAt[i] == 0L) drawnAt[i] = now.coerceAtLeast(1L)
                if (!isVisible(i, now)) continue
                // Insertion sort by serial: at most a handful of bubbles.
                var j = n
                while (j > 0 && serial[out[j - 1]] > serial[i]) {
                    out[j] = out[j - 1]
                    j--
                }
                out[j] = i
                n++
            }
            return n
        }

        /** True while bubble [i] still changes: popping in, or lingering towards its removal frame. */
        fun isAnimating(i: Int, now: Long): Boolean = active[i] && PreviewTiming.isAnimating(now, shownAt[i], releasedAt[i], drawnAt[i])

        /** Always opaque: Gboard never fades a bubble. */
        fun alpha(i: Int, now: Long): Float = PreviewTiming.alpha(now, releasedAt[i])

        fun scale(i: Int, now: Long): Float = PreviewTiming.scale(now, shownAt[i], releasedAt[i])

        private fun held(pointerId: Int): Int {
            for (i in 0 until capacity) if (active[i] && releasedAt[i] == 0L && pointer[i] == pointerId) return i
            return -1
        }

        /** Whether a touch newer than bubble [i]'s still holds a bubble. */
        private fun newerHeld(i: Int): Boolean {
            for (j in 0 until capacity) if (j != i && active[j] && releasedAt[j] == 0L && touch[j] > touch[i]) return true
            return false
        }

        private fun lingering(keyId: Int, now: Long): Int {
            for (i in 0 until capacity) if (isVisible(i, now) && releasedAt[i] != 0L && key[i] == keyId) return i
            return -1
        }

        /** A free index; else the oldest released bubble; with every bubble held, the oldest one. */
        private fun takeSlot(now: Long): Int {
            var oldestReleased = -1
            var oldest = 0
            for (i in 0 until capacity) {
                if (!isVisible(i, now)) return i
                if (releasedAt[i] != 0L && (oldestReleased < 0 || serial[i] < serial[oldestReleased])) oldestReleased = i
                if (serial[i] < serial[oldest]) oldest = i
            }
            return if (oldestReleased >= 0) oldestReleased else oldest
        }

        companion object {
            const val NO_KEY = Int.MIN_VALUE
        }
    }

    /**
     * True once a preview released at [releasedAt] (0 = still held) has lingered its time and, when
     * first drawn at [drawnAt] (0 = not yet), been on screen [MIN_ON_SCREEN_MS].
     */
    fun isGone(now: Long, releasedAt: Long, drawnAt: Long = 0L): Boolean =
        releasedAt != 0L && now - releasedAt >= LINGER_MS + DISMISS_MS && (drawnAt == 0L || now - drawnAt >= MIN_ON_SCREEN_MS)

    /**
     * True while the preview still needs frames: popping in, or released and waiting for its removal
     * frame (the overlay must draw again once [isGone] turns true).
     */
    fun isAnimating(now: Long, shownAt: Long, releasedAt: Long, drawnAt: Long = 0L): Boolean =
        now - shownAt < SHOW_MS || (releasedAt != 0L && !isGone(now, releasedAt, drawnAt))

    /** Opacity 0..1: a bubble is opaque for as long as it is on screen. */
    @Suppress("UNUSED_PARAMETER")
    fun alpha(now: Long, releasedAt: Long): Float = 1f

    /** Scale around the bubble's bottom centre: the short pop-in, then full size until it goes. */
    @Suppress("UNUSED_PARAMETER")
    fun scale(now: Long, shownAt: Long, releasedAt: Long): Float {
        val shown = ((now - shownAt).toFloat() / SHOW_MS).coerceIn(0f, 1f)
        val eased = 1f - (1f - shown) * (1f - shown)
        return SHOW_FROM_SCALE + (1f - SHOW_FROM_SCALE) * eased
    }
}
