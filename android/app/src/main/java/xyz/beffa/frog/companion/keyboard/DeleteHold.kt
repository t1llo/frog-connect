package xyz.beffa.frog.companion.keyboard

/**
 * A Delete button pressed outside the keys (the emoji panel's bar), timed as the keys' Delete is
 * ([KeyTouchMachine], [TouchConfig]): a tap deletes on its release (repeat 0); a hold deletes its
 * first [RepeatSchedule.start] says after the handled touch-down (repeat 1, 394 ms: [TouchConfig.REPEAT_START_MS]
 * less [TouchConfig.REPEAT_ANCHOR_LEAD_MS]), then as
 * [RepeatSchedule] says (51.55 ms apart on average, anchored), one character each ([TouchRules.deletesWord]
 * never speeds up), every other one with the keys' click or buzz ([feedback]); a release after a hold deletes
 * nothing more. As on the keys, a tap deletes wherever the finger lifts (the keys' Delete has no
 * slide-off; only its leftward word swipe, which the bar has not, takes the tap back). Times on one
 * monotonic clock; the caller posts [nextAt] and calls [fire] when it comes.
 */
class DeleteHold {
    /** Repeats sent in this press so far. */
    var repeats = 0
        private set

    /** When the next repeat is due, or [NONE] while no press repeats. */
    var nextAt = NONE
        private set

    private val schedule = RepeatSchedule()

    fun down(handledAt: Long) {
        repeats = 0
        nextAt = schedule.start(handledAt)
    }

    /**
     * The repeat due now, handled at [handledAt]: its number to send as the delete's repeat. The next
     * one is armed first, as the keys arm theirs before the delete runs.
     */
    fun fire(handledAt: Long): Int {
        if (nextAt == NONE) return NO_DELETE
        repeats++
        nextAt = schedule.next(handledAt)
        return repeats
    }

    /** The finger lifted: the delete to send (0 for a tap), else [NO_DELETE]. */
    fun up(): Int {
        val tap = nextAt != NONE && repeats == 0
        nextAt = NONE
        return if (tap) 0 else NO_DELETE
    }

    /** The press was cancelled: nothing more is deleted. */
    fun cancel() {
        nextAt = NONE
    }

    companion object {
        /** Whether repeat [repeat], as [fire] returned it, plays the keys' Delete feedback. */
        fun feedback(repeat: Int): Boolean = repeat > 0 && TouchRules.repeatFeedback(repeat)

        const val NONE = Long.MAX_VALUE
        const val NO_DELETE = -1
    }
}
