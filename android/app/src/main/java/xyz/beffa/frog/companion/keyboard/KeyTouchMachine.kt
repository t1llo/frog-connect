package xyz.beffa.frog.companion.keyboard

import kotlin.math.abs

/** What [KeyTouchMachine] needs to know about the drawn keyboard. Coordinates are keyboard-view pixels. */
interface KeyBoard<S : Any> {
    /** The key whose touch area holds ([x], [y]); every point of the key area belongs to a key. */
    fun slotAt(x: Float, y: Float): S?
    fun keyOf(slot: S): Key
    /** Squared distance from ([x], [y]) to the visible face of [slot]; 0 inside it. */
    fun faceDistanceSq(slot: S, x: Float, y: Float): Float
    fun faceCenterX(slot: S): Float
    fun faceTop(slot: S): Float
    val boardWidth: Float
    /** Highest y a long-press panel may reach; negative when the overlay reaches above the keys. */
    val popupMinTop: Float
    val shiftState: ShiftState
}

enum class TouchHaptic { TICK, LONG_PRESS }

/** Everything a touch sequence makes the keyboard do, in the order it must happen. */
interface TouchOutput<S : Any> {
    fun press(slot: S, down: Boolean)
    /**
     * [slot]'s key was typed and let go at a newer key's down (rollover), in the same call that presses
     * the newer key and shows its bubble: [press] up, drawn at rest in that frame where
     * [PreviewTiming.holdsAtNewerDown] says the key keeps no hold (the space bar), else as [press]
     * ([PreviewTiming.letGoAt] with atNewerDown). No default, so no keyboard can miss it.
     */
    fun letGoAtNewerDown(slot: S)
    /** Finger [pointer]'s bubble shows [slot]: its own bubble moves along (a slide, a glide's follow). */
    fun showPreview(pointer: Int, slot: S)
    /**
     * A finger went down on [slot]: its bubble is a new one, never an earlier touch's still held under
     * the same pointer id ([PreviewTiming.Pool.show] with newTouch). Only [down] calls it.
     */
    fun downPreview(pointer: Int, slot: S) = showPreview(pointer, slot)
    fun hidePreview(pointer: Int, linger: Boolean)
    /** Every bubble still lingering after its finger lifted goes at once ([PreviewTiming.Pool.dropReleased]). */
    fun dropLingeringPreviews() = Unit
    /** Haptic and sound for a key going down. */
    fun keyDownFeedback(kind: KeyFeedback)
    fun haptic(kind: TouchHaptic)
    /** Types the character of [slot] (cased by the current Shift state). */
    fun commitKey(slot: S)
    /**
     * [commitKey], the finger having gone down at ([x], [y]) on [slot]: where on the key it aimed. NaN when it
     * went down on another key and slid onto this one, where it never aimed.
     */
    fun commitKey(slot: S, x: Float, y: Float) = commitKey(slot)
    /** Types a long-press choice (cased by the current Shift state). */
    fun commitChoice(text: String)
    /**
     * Delete: 0 for a tap (on its release, or as another key lands while it is down), else 1, 2, 3, …
     * for a hold's repeats (from 400 ms, then 51.55 ms apart on average). Touch-down deletes nothing.
     */
    fun delete(repeat: Int)
    /** Thinned feedback for a held Delete (every other repeat, like LatinIME). */
    fun deleteRepeatFeedback()
    /**
     * A swipe from Delete reached [TouchConfig.deleteSwipeStrip], before any word is selected: once per
     * press, never for a tap, once a hold repeats, or for a swipe lifted short of it (whose
     * [deleteSwipeEnd] then comes alone). Gboard's strip goes idle here until the lift.
     */
    fun deleteSwipeStart() = Unit
    fun deleteSwipe(words: Int)
    fun deleteSwipeEnd(commit: Boolean)
    fun deleteRelease()
    fun space()
    fun enter()
    /** Shift changed; [held] is true while a finger is on Shift (letters typed meanwhile keep it on). */
    fun shift(state: ShiftState, held: Boolean)
    /** A layout, emoji or language key acted (layout keys on touch-down, emoji and globe on release). */
    fun switchKey(type: KeyType)
    /** ?123 was held while typing, or slid onto a symbol: go back to letters. */
    fun symbolChordEnd()
    /** Space (2+ languages only) or the globe was long-pressed: show the language card. */
    fun spaceLongPress()
    /** The finger that long-pressed space dragged sideways after all: close the card, a cursor drag follows. */
    fun spaceLongPressCancelled()
    fun trackpad(active: Boolean)
    fun cursor(steps: Int)
    /**
     * [pointer]'s long-press opens [panel] on [slot]; its bubble is hidden right after ([hidePreview], at
     * once), which the view may keep on screen until the panel's first frame ([PanelReveal]).
     */
    fun showMoreKeys(pointer: Int, slot: S, items: List<String>, panel: MoreKeysPanel)
    /** [index] is -1 when the finger left the panel (lifting then types nothing). */
    fun selectMoreKey(index: Int)
    fun hideMoreKeys()
    /**
     * The long-press panel's text choice is about to be typed (in the same event, right after this; a
     * shortcut choice is typed first and closes it with [hideMoreKeys] instead): the panel closes,
     * though it may stay on screen a moment, the strip under it unchanged until it goes (Gboard). It
     * no longer owns any touch.
     */
    fun closeMoreKeysAfterChoice() = hideMoreKeys()
}

/**
 * The keyboard's touch behaviour as a pure state machine, matched to Gboard and AOSP LatinIME:
 *
 * - Rollover, as Gboard does it on the device (r18c-r21c rec_rollover: a key every 70 ms, each held
 *   100 ms): a letter or space going down types every older letter or space still down, oldest first,
 *   before it shows, and lets go of its press. Gboard commits the older key and ends its pressed fill
 *   at the newer key's down, not at the older one's lift (its letter is drawn pressed about 66-70 ms,
 *   never two keys at once; a held space is drawn pressed in two frames and let go at q's down, 50 ms
 *   before its lift), but keeps the older letter's bubble beside the newer one until the older finger
 *   lifts (r20c light: t and h both up at 1066 ms, t's label unfaded and its face at rest, t's bubble
 *   gone at 1100, t's lift), never three. The newer letter's press and bubble are drawn in the same
 *   frame at its down: they go out in the same call (r21c: every Gboard frame with two bubbles shows
 *   the newer key pressed with its bubble; Frog, which then held that bubble back 12 ms, showed the
 *   newer key pressed with no bubble in 11-14 pairs a recording). The older bubble stays
 *   ([Pointer.bubbleKept]) until its own lift, then goes at once beside a newer letter's bubble (held,
 *   or still lingering after that finger lifted first) or a held space (a word's last letter rolled
 *   into it: Gboard r21c and r22c, gone a median 33 ms after the space first shows pressed, 16 taps),
 *   else lingers as a lifted one. The next key's down, a long-press panel or language card, a glide's
 *   trail, the trackpad, a cancel or the pointer's end removes it sooner; the trackpad and the language card also remove one lingering after a lift
 *   just before them. A finger in a gesture (glide, trackpad, Delete swipe), long-pressed, slid on
 *   from Shift or ?123, or holding a modifier stays live; a finger typed this way first types the
 *   older fingers its own lift would, so the order stays exact. A modifier (Shift, ?123, ABC, =\<) going down types
 *   every older finger first, their bubbles lingering as lifted ones. Delete, Enter, emoji and the
 *   globe leave older fingers live: they are typed when a newer finger lifts (older ones first,
 *   LatinIME's releaseAllPointersOlderThan, so the order is exact) or just before Delete first acts
 *   (its first repeat or a swipe), whose repeat may start while they are still down. A key landing
 *   while Delete waits for its release deletes first.
 * - Shift: shown on touch-down; a tap gives one capital, a second press within 300 ms of the first
 *   tap's release locks caps (a quick second tap after the tap that unlocks is ignored); held while
 *   typing with the other thumb it types capitals and drops on release; slid onto a letter it types
 *   one capital.
 * - ?123: switches on touch-down; held while typing, or slid onto a symbol, it returns to letters.
 * - Long-press (300 ms): the panel opens with the default item selected, right above the finger;
 *   from then on the cell nearest to where the finger really is gets selected (a finger still on
 *   the key picks from the bottom row); lifting types the selection.
 * - Delete, as on Gboard: touch-down deletes nothing; a tap deletes one character on release; a hold
 *   lets go of the pressed look and deletes its first character at 400 ms, then one every 51.55 ms on
 *   average ([RepeatSchedule]; never whole words), with nothing more on release; a swipe left before
 *   400 ms selects words to delete, nothing gone until it ends.
 * - Space types on release; a sideways drag of 17 dp, from 180 ms after touch-down, turns it into a
 *   cursor trackpad (a quicker flick still types its space). Its long-press (the
 *   language card) is armed only with 2+ languages, after 500 ms, and never steals a drag: moving
 *   past touch slop first cancels it, and a sideways drag after it fired closes the card and moves
 *   the cursor anyway.
 *
 * Time is passed in by the caller (event time), and timers are deadlines the caller schedules via
 * [nextDeadline] / [onTimer], so tests run without a looper. Pointers are pooled: steady-state touch
 * handling allocates nothing.
 */
class KeyTouchMachine<S : Any>(
    private val board: KeyBoard<S>,
    private val out: TouchOutput<S>,
    val config: TouchConfig,
) {
    private class Pointer<S : Any> {
        var id = 0
        lateinit var slot: S
        var downX = 0f
        var downY = 0f
        var downAt = 0L
        var lastX = 0f
        var lastY = 0f
        /** Went down while a long-press panel was open: types nothing. */
        var ignored = false
        /** Already acted (typed by rollover, or a layout key that switched on touch-down): ignore until it lifts. */
        var released = false
        /** [released] and its press let go already (typed by rollover or settled): its lift sends nothing. */
        var letGo = false
        /**
         * Typed at a newer key's down, its bubble stays up until this finger lifts (Gboard's rollover);
         * at most one pointer keeps one ([keepBubbleUntilLift], [dropKeptBubble]).
         */
        var bubbleKept = false
        /**
         * With [bubbleKept]: until when the bubble of a newer finger that lifted first still lingers. The
         * kept bubble goes at once at its own lift before then, so it never outlasts the newer one.
         */
        var newerLingersUntil = 0L
        var longPressAt = NO_DEADLINE
        var repeatAt = NO_DEADLINE
        var repeats = 0
        /** When a held Delete repeats; [RepeatSchedule.start] resets it per press, so one serves every press. */
        val repeatSchedule = RepeatSchedule()
        var longPressed = false
        /** Space trackpad or Delete swipe in progress. */
        var dragging = false
        /** A Delete swipe went [TouchConfig.deleteSwipeStrip] far and said so ([TouchOutput.deleteSwipeStart]). */
        var swipeStripIdle = false
        /** Characters the space-bar trackpad has moved the cursor so far, from where the finger went down. */
        var cursorSteps = 0
        var swipeWords = 0
        var slidOff = false
        var chord = CHORD_NONE
        var chordTyped = false
        /** Slid from Shift or ?123 onto a character key. */
        var slid = false
        /** [slot] is the key the finger went down on, at ([downX], [downY]): no slide re-targeted it. */
        var aimed = true
        var shiftPress = SHIFT_FROM_OFF
        var shiftBefore = ShiftState.OFF
        var choices: List<String> = emptyList()
        /** Glide typing owns this finger: its moves and lift are the glide's, and rollover never types its key. */
        var gliding = false

        fun reset(id: Int, slot: S, x: Float, y: Float, time: Long) {
            this.id = id
            this.slot = slot
            downX = x
            downY = y
            downAt = time
            lastX = x
            lastY = y
            ignored = false
            released = false
            letGo = false
            bubbleKept = false
            newerLingersUntil = 0L
            longPressAt = NO_DEADLINE
            repeatAt = NO_DEADLINE
            repeats = 0
            longPressed = false
            dragging = false
            swipeStripIdle = false
            cursorSteps = 0
            swipeWords = 0
            slidOff = false
            chord = CHORD_NONE
            chordTyped = false
            slid = false
            aimed = true
            shiftPress = SHIFT_FROM_OFF
            shiftBefore = ShiftState.OFF
            choices = emptyList()
            gliding = false
        }
    }

    private val pool = ArrayList<Pointer<S>>(MAX_POINTERS)
    /** Pointers in the order they went down. */
    private val active = ArrayList<Pointer<S>>(MAX_POINTERS)
    private val moreKeys = MoreKeysPanel()
    private var moreKeysOwner: Pointer<S>? = null
    /** The last Shift release was a plain tap that may start a double tap to caps lock. */
    private var hasShiftTap = false
    /** The last Shift release was a plain tap that left caps lock; a quick second tap is ignored. */
    private var hasShiftUnlockTap = false
    private var shiftTapUpAt = 0L
    private var trackpadActive = false

    val isMoreKeysOpen: Boolean get() = moreKeysOwner != null
    val pointerCount: Int get() = active.size

    /** A finger is still holding ?123 (it has not slid off or been released): a chord may be in progress. */
    val isSymbolKeyHeld: Boolean
        get() {
            for (i in 0 until active.size) {
                val p = active[i]
                if (p.chord == CHORD_SYMBOL && !p.released && !p.ignored && !p.slid) return true
            }
            return false
        }

    // region events

    fun down(id: Int, x: Float, y: Float, time: Long) {
        find(id)?.let { stale ->
            // Same guard as cancel(): a pointer that already acted (or was ignored) must not be undone.
            // Its lift was lost, so its bubble (a kept one too) lingers as a lifted one would instead of
            // being cut.
            if (!stale.ignored && !stale.released) abandon(stale, lingerPreview = true)
            dropKeptBubble(stale, linger = true)
            free(stale)
        }
        if (active.size >= MAX_POINTERS) return
        val slot = board.slotAt(x, y) ?: return
        val p = obtain(id, slot, x, y, time)
        if (moreKeysOwner != null) {
            // Gboard ignores other fingers while a long-press panel is open.
            p.ignored = true
            active.add(p)
            return
        }
        val type = board.keyOf(slot).type
        // A bubble kept from an earlier rollover stays only until the next key goes down: it goes at once
        // now, so with the one this down may keep there are never three.
        dropKeptBubbles()
        when {
            isModifier(type) -> releaseAll(except = null, time = time)
            // A letter or space landing types the older letters and spaces still down, oldest first,
            // before it shows (Gboard), and lets go of their press; a letter's bubble stays beside the new
            // one until its own lift. Every other older finger only settles. A finger typed early first
            // releases every finger older than itself (an Enter, a slid Shift letter), as its own lift
            // would, so the text keeps the order the fingers went down in.
            type == KeyType.CHAR || type == KeyType.SPACE -> for (i in 0 until active.size) {
                val o = active[i]
                if (typesAtNewerDown(o)) {
                    releaseOlderThan(o, time)
                    release(o, time, atNewerDown = true)
                } else {
                    settleForNewKey(o)
                }
            }
            // Delete, Enter, emoji and globe: older fingers stay live and type on their own release, or
            // just before Delete first acts on the text (its first repeat or a swipe).
            else -> for (i in 0 until active.size) settleForNewKey(active[i])
        }
        if (active.isNotEmpty() && board.slotAt(x, y) != slot) {
            // An older finger typed just now replaced the layout (a space or apostrophe that returns from
            // symbols to letters): the key under this finger is gone, and the view ends the old layout's
            // touches after this event. It types nothing, so it neither shows pressed nor clicks.
            p.ignored = true
            active.add(p)
            return
        }
        if (type != KeyType.SHIFT) clearShiftTap()
        active.add(p)
        out.press(slot, true)
        out.keyDownFeedback(feedbackOf(type))
        when (type) {
            KeyType.CHAR -> {
                // Its bubble goes out in the same call as its press, so both are drawn in the same frame,
                // beside an older finger's kept bubble too (Gboard r21c rec_rollover).
                out.downPreview(id, slot)
                scheduleLongPress(p, time)
            }
            // Nothing is deleted yet: a tap deletes on release, a hold from its first repeat.
            KeyType.DELETE -> p.repeatAt = p.repeatSchedule.start(config.handledAt(time))
            KeyType.SHIFT -> pressShift(p, time)
            KeyType.TO_SYMBOLS -> {
                p.chord = CHORD_SYMBOL
                out.switchKey(KeyType.TO_SYMBOLS)
            }
            KeyType.TO_LETTERS, KeyType.TO_MORE_SYMBOLS, KeyType.TO_NUMBERS -> {
                p.released = true
                out.switchKey(type)
            }
            KeyType.SPACE -> if (config.spaceLongPressEnabled) p.longPressAt = config.handledAt(time) + config.spaceLongPressMs
            KeyType.LANGUAGE -> p.longPressAt = config.handledAt(time) + config.longPressMs
            KeyType.EMOJI, KeyType.ENTER -> Unit
        }
    }

    fun move(id: Int, x: Float, y: Float, time: Long) {
        val p = find(id) ?: return
        if (p.ignored || p.released || p.gliding) return
        moveInternal(p, x, y, time, lifting = false)
    }

    fun up(id: Int, x: Float, y: Float, time: Long) {
        val p = find(id) ?: return
        if (p.released) {
            // A layout key acted on its touch-down and still shows pressed. A finger already typed (a
            // newer key went down) or settled let go of its press then: its lift types nothing more, and
            // never lets go of the same key held by a newer finger.
            if (!p.letGo) out.press(p.slot, false)
            // Its bubble, kept since then, goes now (Gboard removes it at this lift): at once beside a newer
            // letter's bubble, held or still lingering after that finger lifted first, so it never outlasts
            // it, and at once while a newer space is held (a word's last letter rolled into the space);
            // else it lingers as a lifted one does.
            dropKeptBubble(p, linger = !goesAtLift(p) && time >= p.newerLingersUntil)
        } else if (!p.ignored) {
            moveInternal(p, x, y, time, lifting = true)
            if (isHeldModifier(p)) releaseAll(except = p, time = time) else releaseOlderThan(p, time)
            val lingers = board.keyOf(p.slot).type == KeyType.CHAR && p !== moreKeysOwner
            release(p, time)
            // Its bubble lingers now: an older finger's kept bubble must not outlast it.
            if (lingers) {
                for (i in 0 until active.size) {
                    val o = active[i]
                    if (o === p) break
                    if (o.bubbleKept) o.newerLingersUntil = time + PreviewTiming.LINGER_MS
                }
            }
        }
        free(p)
    }

    // region glide typing

    /**
     * Whether pointer [id] can no longer become a glide: it is unknown, ignored, already acted
     * (typed by rollover), or long-pressed.
     */
    fun blocksGlide(id: Int): Boolean {
        val p = find(id) ?: return true
        return p.ignored || p.released || p.longPressed || p === moreKeysOwner
    }

    /** The gliding pointer whose glide shows (its trail is up, its key let go), or -1. */
    private var glideShownId = -1

    /**
     * Pointer [id] was recognised as a glide: no long-press, and until [glideReverted] or [glideTyped]
     * no rollover, chord release or Delete types its key. Its press and preview stay, following the
     * finger ([glideFollow]), until the glide shows ([glideShown]).
     */
    fun glideStarted(id: Int) {
        val p = find(id) ?: return
        if (p.ignored || p.released) return
        p.gliding = true
        p.longPressAt = NO_DEADLINE
        glideShownId = -1
    }

    /**
     * The glide on [id] doesn't show yet: its press and preview follow the finger at ([x], [y]) across
     * the letters, as a slide's do (same hysteresis), without arming a long-press.
     */
    fun glideFollow(id: Int, x: Float, y: Float) {
        val p = find(id) ?: return
        if (!p.gliding || glideShownId == id) return
        val h = config.keyHysteresis
        if (board.faceDistanceSq(p.slot, x, y) < h * h) return
        val next = board.slotAt(x, y) ?: return
        if (next == p.slot || board.keyOf(next).type != KeyType.CHAR) return
        out.press(p.slot, false)
        p.slot = next
        p.aimed = false
        out.press(next, true)
        out.showPreview(p.id, next)
    }

    /**
     * The glide on [id] shows its trail: its key lets go silently, press and preview gone, an older
     * finger's kept bubble too. KeyboardView calls it in the frame the trail's ribbon first draws in (r23,
     * GlideKeyHold: the bubble stays through the frame of recognition and the trail's hold), or at the
     * show when no ribbon will draw.
     */
    fun glideShown(id: Int) {
        val p = find(id) ?: return
        if (!p.gliding) return
        dropKeptBubbles()
        glideShownId = id
        out.press(p.slot, false)
        out.hidePreview(p.id, linger = false)
    }

    /**
     * The glide on [id] typed nothing: the pointer is a key press again, on [retarget] when given (the
     * letter under the finger), so the [up] that follows types that key. A glide that never showed
     * keeps its press and preview, now on [retarget].
     */
    fun glideReverted(id: Int, retarget: S?) {
        val p = find(id) ?: return
        val shown = glideShownId == id
        p.gliding = false
        glideShownId = -1
        if (retarget == null || retarget == p.slot || board.keyOf(retarget).type != KeyType.CHAR) return
        if (!shown) out.press(p.slot, false)
        p.slot = retarget
        p.aimed = false
        if (!shown) {
            out.press(retarget, true)
            out.showPreview(p.id, retarget)
        }
    }

    /**
     * The gliding pointer [id] is about to lift: older fingers still down are typed now, so they land
     * before the glided word (as rollover does for a tapped key).
     */
    fun flushOlderThanGlide(id: Int, time: Long) {
        val p = find(id) ?: return
        if (p.gliding) releaseOlderThan(p, time)
    }

    /**
     * The gliding pointer [id] lifted and typed its word: it is forgotten without typing its key (a
     * glide lifted before it showed lets go of its press and preview now).
     */
    fun glideTyped(id: Int) {
        val p = find(id) ?: return
        if (glideShownId != id) {
            out.press(p.slot, false)
            out.hidePreview(p.id, linger = false)
        }
        glideShownId = -1
        p.released = true
        p.longPressAt = NO_DEADLINE
        p.repeatAt = NO_DEADLINE
        free(p)
    }

    // endregion

    /**
     * The system cancelled one pointer (palm or accidental touch, MotionEvent.FLAG_CANCELED): it types
     * nothing, and its bubble (a kept one too) goes at once.
     */
    fun cancel(id: Int) {
        val p = find(id) ?: return
        if (!p.ignored && !p.released) abandon(p)
        dropKeptBubble(p, linger = false)
        free(p)
    }

    /**
     * Ends every pointer without typing (gesture cancelled, layout replaced, keyboard hidden). With
     * [lingerPreviews] (a new gesture began while fingers were still tracked: their lifts were lost)
     * their bubbles, kept ones too, linger as lifted ones do instead of going at once.
     */
    fun cancelAll(lingerPreviews: Boolean = false) {
        for (i in 0 until active.size) {
            val p = active[i]
            if (!p.ignored && !p.released) abandon(p, lingerPreviews)
            dropKeptBubble(p, lingerPreviews)
        }
        while (active.isNotEmpty()) free(active[active.lastIndex])
        clearShiftTap()
        moreKeysOwner = null
    }

    /** The earliest time [onTimer] has work, or [NO_DEADLINE]. */
    fun nextDeadline(): Long {
        var at = NO_DEADLINE
        for (i in 0 until active.size) {
            val p = active[i]
            if (p.ignored || p.released) continue
            if (p.longPressAt < at) at = p.longPressAt
            if (p.repeatAt < at) at = p.repeatAt
        }
        return at
    }

    /**
     * When the earliest letter long-press still to come is due, the one that will open a panel
     * ([fireLongPress]), or [NO_DEADLINE]. The view prepares that panel's drawing a little before.
     */
    fun upcomingMoreKeysAt(): Long = upcomingMoreKeys()?.longPressAt ?: NO_DEADLINE

    /**
     * Lays [into] out as the [upcomingMoreKeysAt] panel will be when its long-press fires (unless the
     * finger moves on first), and returns its key; null when no letter long-press is pending.
     */
    fun layoutUpcomingMoreKeys(into: MoreKeysPanel): S? {
        val p = upcomingMoreKeys() ?: return null
        val n = board.keyOf(p.slot).popup.size
        if (n == 0) return null
        layoutMoreKeys(into, p.slot, n)
        return p.slot
    }

    private fun upcomingMoreKeys(): Pointer<S>? {
        var due: Pointer<S>? = null
        for (i in 0 until active.size) {
            val p = active[i]
            if (p.ignored || p.released || p.longPressAt == NO_DEADLINE) continue
            if (board.keyOf(p.slot).type != KeyType.CHAR) continue
            if (due == null || p.longPressAt < due.longPressAt) due = p
        }
        return due
    }

    private fun layoutMoreKeys(panel: MoreKeysPanel, slot: S, count: Int) {
        panel.layout(count, board.faceCenterX(slot), board.faceTop(slot), board.boardWidth, board.popupMinTop, config.moreKeys)
    }

    /** Runs long-presses and Delete repeats due at [now]. */
    fun onTimer(now: Long) {
        var guard = 0
        while (guard++ < MAX_TIMER_STEPS) {
            var due: Pointer<S>? = null
            var dueAt = NO_DEADLINE
            var kind = TIMER_LONG_PRESS
            for (i in 0 until active.size) {
                val p = active[i]
                if (p.ignored || p.released) continue
                if (p.longPressAt <= now && p.longPressAt < dueAt) {
                    due = p
                    dueAt = p.longPressAt
                    kind = TIMER_LONG_PRESS
                }
                if (p.repeatAt <= now && p.repeatAt < dueAt) {
                    due = p
                    dueAt = p.repeatAt
                    kind = TIMER_REPEAT
                }
            }
            if (due == null) return
            when (kind) {
                TIMER_REPEAT -> fireRepeat(due, now)
                else -> fireLongPress(due)
            }
        }
    }

    // endregion

    // region per-key behaviour

    /** [lifting]: the finger's last position, read as it lifts (a space press no longer becomes a drag then). */
    private fun moveInternal(p: Pointer<S>, x: Float, y: Float, time: Long, lifting: Boolean) {
        p.lastX = x
        p.lastY = y
        if (p === moreKeysOwner) {
            trackMoreKeys(x, y)
            return
        }
        when (board.keyOf(p.slot).type) {
            KeyType.CHAR -> slideChar(p, x, y, time)
            KeyType.SHIFT, KeyType.TO_SYMBOLS -> if (p.chord != CHORD_NONE && !p.chordTyped) slideFromModifier(p, x, y, time)
            KeyType.SPACE -> moveSpace(p, x, y, time, lifting)
            KeyType.DELETE -> moveDelete(p, x, time)
            KeyType.ENTER, KeyType.EMOJI, KeyType.LANGUAGE -> slideOff(p, x, y, config.actionSlideOff)
            KeyType.TO_LETTERS, KeyType.TO_MORE_SYMBOLS, KeyType.TO_NUMBERS -> Unit
        }
    }

    /** Sliding across letters re-targets the press once the finger is [TouchConfig.keyHysteresis] past the key face. */
    private fun slideChar(p: Pointer<S>, x: Float, y: Float, time: Long) {
        if (p.longPressed) return
        val h = config.keyHysteresis
        if (board.faceDistanceSq(p.slot, x, y) < h * h) return
        val next = board.slotAt(x, y) ?: return
        if (next == p.slot || board.keyOf(next).type != KeyType.CHAR) return
        moveTo(p, next, time)
    }

    private fun slideFromModifier(p: Pointer<S>, x: Float, y: Float, time: Long) {
        val next = board.slotAt(x, y) ?: return
        if (next == p.slot || board.keyOf(next).type != KeyType.CHAR) return
        val h = config.modifierSlideHysteresis
        if (board.faceDistanceSq(p.slot, x, y) < h * h) return
        p.slid = true
        moveTo(p, next, time)
    }

    private fun moveTo(p: Pointer<S>, next: S, time: Long) {
        out.press(p.slot, false)
        p.slot = next
        p.aimed = false
        out.press(next, true)
        out.showPreview(p.id, next)
        scheduleLongPress(p, time)
    }

    private fun scheduleLongPress(p: Pointer<S>, time: Long) {
        val key = board.keyOf(p.slot)
        // Same test as Key.popup.isNotEmpty(), without building the list on every key press. Counted from
        // when the touch is handled, as LatinIME arms it (sendMessageDelayed) and as Delete's repeat is.
        p.longPressAt = if (key.hint != null || key.more.isNotEmpty()) config.handledAt(time) + config.longPressMs else NO_DEADLINE
    }

    /**
     * Space: a sideways drag of [TouchConfig.trackpadStart] that starts [TouchConfig.TRACKPAD_MIN_MS] or
     * more after touch-down becomes the cursor trackpad; before that (and on the lift itself) the press
     * stays a space, however far it drifted sideways (only a vertical exit of [TouchConfig.spaceSlideOff]
     * cancels it). The cursor then follows the finger from where it went down.
     */
    private fun moveSpace(p: Pointer<S>, x: Float, y: Float, time: Long, lifting: Boolean) {
        val dx = x - p.downX
        if (!p.dragging) {
            val dy = y - p.downY
            // A finger that moves before the long-press fires is dragging, not holding.
            val slop = config.touchSlop
            if (p.longPressAt != NO_DEADLINE && dx * dx + dy * dy > slop * slop) p.longPressAt = NO_DEADLINE
            val starts = !lifting && abs(dx) >= config.trackpadStart && abs(dx) > abs(dy) &&
                time - p.downAt >= TouchConfig.TRACKPAD_MIN_MS
            if (starts) {
                if (p.longPressed) {
                    // The long-press fired, but a sideways drag still wins: close the card, move the cursor.
                    p.longPressed = false
                    out.spaceLongPressCancelled()
                }
                p.dragging = true
                p.longPressAt = NO_DEADLINE
                // The bar is a trackpad now: an older finger's bubble goes with the typing, kept or
                // lingering after a lift just before (a letter this space left live, slid on from Shift).
                dropKeptBubbles()
                out.dropLingeringPreviews()
                if (p.slidOff) {
                    p.slidOff = false
                    out.press(p.slot, true)
                }
                if (!trackpadActive) {
                    trackpadActive = true
                    out.trackpad(true)
                }
            } else {
                // Only leaving the bar upwards or downwards cancels the space: sideways travel is the
                // trackpad's, so a quick flick that ends past the bar's end still types its space.
                if (!p.longPressed) slideOff(p, board.faceCenterX(p.slot), y, config.spaceSlideOff)
                return
            }
        }
        // The cursor follows the finger from where it went down: the first character at trackpadStart,
        // then one per cursorStep.
        val steps = TouchRules.cursorSteps(dx, config)
        if (steps != p.cursorSteps) {
            val delta = steps - p.cursorSteps
            p.cursorSteps = steps
            out.cursor(delta)
        }
    }

    private fun moveDelete(p: Pointer<S>, x: Float, time: Long) {
        if (p.repeats > 0) return
        val dx = p.downX - x
        if (!p.dragging) {
            if (dx <= config.deleteSwipeStart) return
            // Older fingers type before the swipe starts marking words, so they never land in its selection.
            releaseOlderThan(p, time)
            p.dragging = true
            p.repeatAt = NO_DEADLINE
        }
        // Gboard's strip goes idle 9 dp after the swipe took over (r19c rec_undo_chip), before its first word.
        if (!p.swipeStripIdle && dx >= config.deleteSwipeStrip) {
            p.swipeStripIdle = true
            out.deleteSwipeStart()
        }
        val words = TouchRules.swipeWords(dx, p.swipeWords, config)
        if (words != p.swipeWords) {
            p.swipeWords = words
            out.haptic(TouchHaptic.TICK)
            out.deleteSwipe(words)
        }
    }

    private fun slideOff(p: Pointer<S>, x: Float, y: Float, limit: Float) {
        val off = board.faceDistanceSq(p.slot, x, y) > limit * limit
        if (off == p.slidOff) return
        p.slidOff = off
        out.press(p.slot, !off)
        if (off) p.longPressAt = NO_DEADLINE
    }

    private fun trackMoreKeys(x: Float, y: Float) {
        val before = moreKeys.selected
        val now = moreKeys.track(x, y)
        if (now != before) {
            out.selectMoreKey(now)
            if (now >= 0) out.haptic(TouchHaptic.TICK)
        }
    }

    private fun fireLongPress(p: Pointer<S>) {
        p.longPressAt = NO_DEADLINE
        when (board.keyOf(p.slot).type) {
            KeyType.CHAR -> {
                val items = board.keyOf(p.slot).popup
                if (items.isEmpty()) return
                p.longPressed = true
                p.choices = items
                layoutMoreKeys(moreKeys, p.slot, items.size)
                moreKeys.beginTracking(p.lastX, p.lastY)
                moreKeysOwner = p
                // The panel owns the keyboard: no bubble stays beside it, not even an older finger's kept one.
                dropKeptBubbles()
                out.haptic(TouchHaptic.LONG_PRESS)
                out.showMoreKeys(p.id, p.slot, items, moreKeys)
                // After the panel is shown, so the view can keep this bubble until the panel's first frame
                // replaces it (Gboard: no frame without both).
                out.hidePreview(p.id, linger = false)
            }
            KeyType.SPACE, KeyType.LANGUAGE -> {
                p.longPressed = true
                // The language card owns the keyboard, as a letter's panel does: no bubble beside it,
                // kept or lingering after a lift just before (a letter the globe left live).
                dropKeptBubbles()
                out.dropLingeringPreviews()
                out.haptic(TouchHaptic.LONG_PRESS)
                out.spaceLongPress()
            }
            else -> Unit
        }
    }

    private fun fireRepeat(p: Pointer<S>, now: Long) {
        // Older fingers still down type before the first delete, keeping the order they landed in.
        if (p.repeats == 0) releaseOlderThan(p, now)
        p.repeats++
        // Armed before this one's delete, on the series anchored at the first repeat (51.55 ms apart, not
        // counted from the handling): neither the delete's work nor the timer's lateness delays the next,
        // so lateness never adds up over a long hold.
        p.repeatAt = p.repeatSchedule.next(config.handledAt(now))
        // Gboard's held Delete shows its rest colour from the first repeat on, in one frame (no fade).
        if (p.repeats == 1) out.press(p.slot, false)
        // Thinned like LatinIME's PERIOD_FOR_AUDIO_AND_HAPTIC_FEEDBACK_IN_KEY_REPEAT (2): repeats 1, 3, 5, …
        if (p.repeats % 2 == 1) out.deleteRepeatFeedback()
        out.delete(p.repeats)
    }

    private fun pressShift(p: Pointer<S>, time: Long) {
        p.chord = CHORD_SHIFT
        val current = board.shiftState
        p.shiftBefore = current
        val elapsed = time - shiftTapUpAt
        val inDoubleTap = elapsed >= 0 && elapsed < TouchConfig.DOUBLE_TAP_SHIFT_MS
        if (inDoubleTap && hasShiftTap) {
            clearShiftTap()
            p.shiftPress = SHIFT_DOUBLE_TAP
            out.shift(ShiftState.LOCKED, held = true)
            return
        }
        if (inDoubleTap && hasShiftUnlockTap) {
            // The second tap of a double tap that left caps lock: ignore it, as LatinIME does, so
            // double-tapping out of caps lock does not lock again.
            clearShiftTap()
            p.shiftPress = SHIFT_IGNORED
            out.shift(current, held = true)
            return
        }
        clearShiftTap()
        p.shiftPress = when (current) {
            ShiftState.OFF -> SHIFT_FROM_OFF
            ShiftState.ON -> SHIFT_FROM_ON
            ShiftState.LOCKED -> SHIFT_FROM_LOCKED
        }
        out.shift(if (current == ShiftState.OFF) ShiftState.ON else current, held = true)
    }

    private fun releaseShift(p: Pointer<S>, time: Long, slidOntoKey: Boolean) {
        val chorded = p.chordTyped || slidOntoKey
        val state = when (p.shiftPress) {
            SHIFT_DOUBLE_TAP -> ShiftState.LOCKED
            SHIFT_FROM_LOCKED -> if (chorded) ShiftState.LOCKED else ShiftState.OFF
            SHIFT_FROM_OFF -> if (chorded) ShiftState.OFF else ShiftState.ON
            SHIFT_IGNORED -> p.shiftBefore
            else -> ShiftState.OFF
        }
        // Only a plain tap from the unlocked states can start a double tap that locks; a chord or a
        // slide never does. A plain tap that unlocks starts a window in which Shift is ignored.
        val plain = !chorded
        hasShiftTap = plain && (p.shiftPress == SHIFT_FROM_OFF || p.shiftPress == SHIFT_FROM_ON)
        hasShiftUnlockTap = plain && p.shiftPress == SHIFT_FROM_LOCKED
        shiftTapUpAt = time
        out.shift(state, held = false)
    }

    private fun cancelShift(p: Pointer<S>) {
        clearShiftTap()
        if (p.chordTyped) {
            releaseShift(p, 0L, slidOntoKey = true)
            clearShiftTap()
        } else {
            out.shift(p.shiftBefore, held = false)
        }
    }

    private fun clearShiftTap() {
        hasShiftTap = false
        hasShiftUnlockTap = false
    }

    // endregion

    // region rollover

    /**
     * Whether older finger [o] is typed the moment a newer letter or space goes down: a letter or space
     * still down as a plain press. Not one in a gesture (a glide, the space trackpad, a Delete swipe), one
     * whose long-press fired (its panel or the language card), one slid on from Shift or ?123 (the chord
     * ends on its lift), a held modifier, or one already released or ignored.
     */
    private fun typesAtNewerDown(o: Pointer<S>): Boolean {
        if (o.ignored || o.released || o.slid || o === moreKeysOwner || isHeldModifier(o) || inGesture(o)) return false
        val type = board.keyOf(o.slot).type
        return type == KeyType.CHAR || type == KeyType.SPACE
    }

    /**
     * A key went down: an older finger not typed by it ([typesAtNewerDown]) stays live, but stops
     * long-pressing and repeating. A Delete still waiting for its release deletes now, before the new
     * key acts (as a rolled-over letter types before the next); one already repeating just stops.
     */
    private fun settleForNewKey(o: Pointer<S>) {
        if (o.ignored || o.released) return
        when (board.keyOf(o.slot).type) {
            KeyType.CHAR, KeyType.SPACE, KeyType.LANGUAGE -> if (!o.longPressed) o.longPressAt = NO_DEADLINE
            KeyType.DELETE -> if (!o.dragging) {
                o.repeatAt = NO_DEADLINE
                o.released = true
                o.letGo = true
                out.press(o.slot, false)
                if (o.repeats == 0) out.delete(0)
                out.deleteRelease()
            }
            KeyType.SHIFT, KeyType.TO_SYMBOLS -> if (o.chord != CHORD_NONE) o.chordTyped = true
            else -> Unit
        }
    }

    private fun releaseOlderThan(p: Pointer<S>, time: Long) {
        for (i in 0 until active.size) {
            val o = active[i]
            if (o === p) return
            if (o.ignored || o.released || isHeldModifier(o) || inGesture(o)) continue
            release(o, time)
        }
    }

    private fun releaseAll(except: Pointer<S>?, time: Long) {
        for (i in 0 until active.size) {
            val o = active[i]
            if (o === except || o.ignored || o.released || inGesture(o)) continue
            release(o, time)
        }
    }

    /**
     * Acts on a pointer as if it lifted now: types its key or ends its modifier. A letter's bubble
     * lingers as a lifted one does. With [atNewerDown] (a newer letter or space went down while this
     * finger is still down) its press goes as [TouchOutput.letGoAtNewerDown] says, in the call that draws
     * the newer key's press and bubble, and a letter's bubble stays until the finger's own lift
     * ([keepBubbleUntilLift], [up]).
     */
    private fun release(p: Pointer<S>, time: Long, atNewerDown: Boolean = false) {
        p.released = true
        p.letGo = true
        p.longPressAt = NO_DEADLINE
        p.repeatAt = NO_DEADLINE
        val slot = p.slot
        if (atNewerDown) out.letGoAtNewerDown(slot) else out.press(slot, false)
        when (board.keyOf(slot).type) {
            KeyType.CHAR -> {
                if (p === moreKeysOwner) {
                    val i = moreKeys.selected
                    moreKeysOwner = null
                    if (i >= 0 && i < p.choices.size) {
                        // Typed on the lift itself, before the panel goes, as Gboard does. Only typed
                        // text may leave the panel on screen a moment: a shortcut (emoji, one-handed,
                        // settings) can switch or resize the keyboard, so its panel goes at once. A text
                        // choice starts the close just before it is typed, so the strip refresh the
                        // text asks for already waits for the panel to go ([KeyboardView.Listener.onChoicesClosing]).
                        val choice = p.choices[i]
                        if (Choice.shortcutOf(choice) != null) {
                            out.commitChoice(choice)
                            out.hideMoreKeys()
                        } else {
                            out.closeMoreKeysAfterChoice()
                            out.commitChoice(choice)
                        }
                    } else {
                        out.hideMoreKeys()
                    }
                } else {
                    if (p.aimed) out.commitKey(slot, p.downX, p.downY) else out.commitKey(slot, Float.NaN, Float.NaN)
                    if (atNewerDown) keepBubbleUntilLift(p) else out.hidePreview(p.id, linger = true)
                }
                if (p.slid) endModifierSlide(p, time)
            }
            KeyType.SHIFT -> releaseShift(p, time, slidOntoKey = false)
            KeyType.TO_SYMBOLS -> if (p.chord == CHORD_SYMBOL && p.chordTyped) out.symbolChordEnd()
            KeyType.SPACE -> if (p.dragging) endTrackpad(p) else if (!p.longPressed && !p.slidOff) out.space()
            KeyType.DELETE -> if (p.dragging) {
                out.deleteSwipeEnd(p.swipeWords > 0)
            } else {
                // A tap deletes on its release; a hold already deleted from its first repeat on.
                if (p.repeats == 0) out.delete(0)
                out.deleteRelease()
            }
            KeyType.ENTER -> if (!p.slidOff) out.enter()
            KeyType.EMOJI -> if (!p.slidOff) out.switchKey(KeyType.EMOJI)
            KeyType.LANGUAGE -> if (!p.longPressed && !p.slidOff) out.switchKey(KeyType.LANGUAGE)
            KeyType.TO_LETTERS, KeyType.TO_MORE_SYMBOLS, KeyType.TO_NUMBERS -> Unit
        }
    }

    /**
     * [p] was typed at a newer key's down but its finger is still down: its bubble stays beside the
     * newer one until [p] lifts, as Gboard's does (r20c, r21c rec_rollover). Only one bubble is kept at
     * a time, so one kept before goes at once: with the newer key's own there are never three.
     */
    private fun keepBubbleUntilLift(p: Pointer<S>) {
        dropKeptBubbles()
        p.bubbleKept = true
    }

    /** Hides [p]'s kept bubble, if it has one: lingering as a lifted one does with [linger], else at once. */
    private fun dropKeptBubble(p: Pointer<S>, linger: Boolean) {
        if (!p.bubbleKept) return
        p.bubbleKept = false
        out.hidePreview(p.id, linger)
    }

    /** Hides every kept bubble at once (a newer key went down, a long-press panel opened). */
    private fun dropKeptBubbles() {
        for (i in 0 until active.size) dropKeptBubble(active[i], linger = false)
    }

    /**
     * Whether [p]'s kept bubble goes at once at its lift, beside a finger that went down after it:
     * - one that shows a letter's bubble now: still down on a letter (its bubble held), or typed by
     *   rollover and keeping its bubble. One in a glide (its trail replaces the bubble), long-pressed
     *   (the panel replaces it) or ignored has none.
     * - a space still held: a word's last letter rolled into the space. Gboard removes that bubble at
     *   the letter's lift, not 48 ms later (r21c and r22c rec_rollover, 16 taps: gone a median 33 ms,
     *   19-60, after the first frame with the space pressed, the lift being 30 ms after the space's
     *   down, and in 15 of 16 one or two frames show the space pressed with no bubble before the next
     *   letter's; Frog r21c, which removed it here, 16-29 ms; r22, which let it linger, kept it until
     *   the next letter's bubble).
     * Delete, Enter, a modifier, emoji or the globe never type [p] early, so [p] keeps no bubble then.
     */
    private fun goesAtLift(p: Pointer<S>): Boolean {
        for (i in active.size - 1 downTo 0) {
            val o = active[i]
            if (o === p) return false
            if (o.ignored || o.gliding) continue
            when (board.keyOf(o.slot).type) {
                KeyType.CHAR -> if (o.bubbleKept || (!o.released && !o.longPressed)) return true
                KeyType.SPACE -> if (!o.released) return true
                else -> Unit
            }
        }
        return false
    }

    /** Ends a pointer without typing anything; its bubble goes at once, or with [lingerPreview] lingers. */
    private fun abandon(p: Pointer<S>, lingerPreview: Boolean = false) {
        p.released = true
        p.longPressAt = NO_DEADLINE
        p.repeatAt = NO_DEADLINE
        out.press(p.slot, false)
        when (board.keyOf(p.slot).type) {
            KeyType.CHAR -> {
                if (p === moreKeysOwner) {
                    moreKeysOwner = null
                    out.hideMoreKeys()
                } else {
                    out.hidePreview(p.id, linger = lingerPreview)
                }
                if (p.slid) endModifierSlide(p, 0L)
            }
            KeyType.SHIFT -> cancelShift(p)
            KeyType.TO_SYMBOLS -> if (p.chord == CHORD_SYMBOL && p.chordTyped) out.symbolChordEnd()
            KeyType.SPACE -> if (p.dragging) endTrackpad(p)
            KeyType.DELETE -> if (p.dragging) out.deleteSwipeEnd(false) else out.deleteRelease()
            else -> Unit
        }
    }

    private fun endModifierSlide(p: Pointer<S>, time: Long) {
        when (p.chord) {
            CHORD_SHIFT -> releaseShift(p, time, slidOntoKey = true)
            CHORD_SYMBOL -> out.symbolChordEnd()
        }
    }

    private fun endTrackpad(p: Pointer<S>) {
        for (i in 0 until active.size) {
            val o = active[i]
            if (o !== p && !o.released && o.dragging && board.keyOf(o.slot).type == KeyType.SPACE) return
        }
        if (trackpadActive) {
            trackpadActive = false
            out.trackpad(false)
        }
    }

    private fun isHeldModifier(p: Pointer<S>): Boolean =
        p.chord != CHORD_NONE && !p.slid && !p.ignored

    private fun inGesture(p: Pointer<S>): Boolean = p.dragging || p.longPressed || p.gliding

    // endregion

    // region pointer pool

    private fun find(id: Int): Pointer<S>? {
        for (i in 0 until active.size) if (active[i].id == id) return active[i]
        return null
    }

    private fun obtain(id: Int, slot: S, x: Float, y: Float, time: Long): Pointer<S> {
        val p = if (pool.isEmpty()) Pointer() else pool.removeAt(pool.lastIndex)
        p.reset(id, slot, x, y, time)
        return p
    }

    /**
     * Forgets [p]. A bubble it still keeps goes at once, so no path that ends a pointer leaves one on
     * screen with nothing left to remove it (the paths above drop it first, lingering where they should).
     */
    private fun free(p: Pointer<S>) {
        dropKeptBubble(p, linger = false)
        if (p === moreKeysOwner) moreKeysOwner = null
        active.remove(p)
        p.choices = emptyList()
        if (pool.size < MAX_POINTERS) pool.add(p)
    }

    // endregion

    companion object {
        const val NO_DEADLINE = Long.MAX_VALUE
        const val MAX_POINTERS = 10
        private const val MAX_TIMER_STEPS = 64
        private const val TIMER_LONG_PRESS = 0
        private const val TIMER_REPEAT = 1

        private const val CHORD_NONE = 0
        private const val CHORD_SHIFT = 1
        private const val CHORD_SYMBOL = 2

        private const val SHIFT_FROM_OFF = 0
        private const val SHIFT_FROM_ON = 1
        private const val SHIFT_FROM_LOCKED = 2
        private const val SHIFT_DOUBLE_TAP = 3
        private const val SHIFT_IGNORED = 4

        fun isModifier(type: KeyType): Boolean = when (type) {
            KeyType.SHIFT, KeyType.TO_SYMBOLS, KeyType.TO_LETTERS, KeyType.TO_MORE_SYMBOLS, KeyType.TO_NUMBERS -> true
            else -> false
        }

        fun feedbackOf(type: KeyType): KeyFeedback = when (type) {
            KeyType.DELETE -> KeyFeedback.DELETE
            KeyType.SPACE -> KeyFeedback.SPACE
            KeyType.ENTER -> KeyFeedback.ENTER
            else -> KeyFeedback.STANDARD
        }
    }
}
