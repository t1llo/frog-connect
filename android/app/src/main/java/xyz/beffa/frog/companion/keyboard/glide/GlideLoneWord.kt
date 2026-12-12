package xyz.beffa.frog.companion.keyboard.glide

/**
 * Whether the strip shows a glided word alone right after its lift ([GlideRules.afterLiftSlots]): Gboard
 * keeps the typed word centred for a frame or two before its alternatives come. Two clocks (r23): the
 * alternatives are due [GlideRules.LONE_WORD_MS] after the lift was handled ([lifted]), and no sooner
 * than [GlideRules.LONE_MIN_SHOWN_MS] after the strip's first rebuild that shows the word alone
 * ([msLeft] notes it), so the word is drawn alone at least once however late that first frame is.
 * r22c counted from the lift alone (the first frame came after the time was up: the alternatives at
 * once), r22d from the first rebuild alone (which the lift's main-thread work held back: 80 and 117 ms
 * after the trail's last growth against Gboard's 25 and 19).
 *
 * It ends early when [end] says so (a key goes down, a new glide starts, the glide is cancelled, the field
 * closes), when the session's word is another (a strip pick swapped it), and once its time is up: [msLeft]
 * is what the strip reads, so a lost timer cannot keep the word alone. Display only: the commit, the learn
 * and the glide session are not touched.
 *
 * One per keyboard, main thread; times on the host's clock (SystemClock.uptimeMillis).
 */
class GlideLoneWord {
    /** The word the last lift typed while it shows alone, else null. */
    var word: String? = null
        private set
    /** When the lift that typed [word] was handled. */
    private var liftedAt = 0L
    /** When the strip first showed [word] alone, [NOT_SHOWN] before that. */
    private var shownAt = NOT_SHOWN

    val active: Boolean get() = word != null

    /**
     * The lift handled at [handledAt] (taken before the lift's editor work) typed [word]: it shows alone
     * from the strip's next rebuild until [dueAt].
     */
    fun lifted(word: String, handledAt: Long) {
        this.word = word
        liftedAt = handledAt
        shownAt = NOT_SHOWN
    }

    /** It ends now: true when the word was showing alone (the host then shows its alternatives). */
    fun end(): Boolean {
        if (word == null) return false
        word = null
        return true
    }

    /**
     * When the word's alternatives are due: [GlideRules.LONE_WORD_MS] after the handled lift, and, once the
     * strip has shown the word ([msLeft]), [GlideRules.LONE_MIN_SHOWN_MS] after that at the soonest.
     * [NO_TIME] while no word shows alone. The host's timer runs at this time, armed by the rebuild that
     * first shows the word, never before it: a timer run before the strip's first frame after the lift
     * would end the state with the word never drawn alone.
     */
    val dueAt: Long
        get() = when {
            word == null -> NO_TIME
            shownAt == NOT_SHOWN -> liftedAt + GlideRules.LONE_WORD_MS
            else -> maxOf(liftedAt + GlideRules.LONE_WORD_MS, shownAt + GlideRules.LONE_MIN_SHOWN_MS)
        }

    /**
     * How long (ms, at [now], a strip rebuild) the strip is still to show [sessionWord], the glide
     * session's word, alone, for [GlideRules.afterLiftSlots]: more than 0 while it is. The first rebuild
     * after the lift starts the minimum, so it is always alone. 0 when no word shows alone, and when the
     * session's word is another (a strip pick swapped it), the clock reads before the lift (another clock),
     * or the time is up: each of those ends the state.
     */
    fun msLeft(sessionWord: String, now: Long): Long {
        val w = word ?: return 0L
        if (w != sessionWord || now < liftedAt) {
            word = null
            return 0L
        }
        if (shownAt == NOT_SHOWN) shownAt = now
        val left = dueAt - now
        if (left <= 0L) word = null
        return left.coerceAtLeast(0L)
    }

    companion object {
        /** No time: no word shows alone ([dueAt]). */
        const val NO_TIME = Long.MIN_VALUE

        private const val NOT_SHOWN = Long.MIN_VALUE
    }
}
