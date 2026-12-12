package xyz.beffa.frog.companion.keyboard.glide

/**
 * Whether the strip shows a glided word alone right after its lift (r22, [GlideRules.afterLiftSlots]):
 * Gboard keeps the typed word centred for about two frames before its alternatives come. [lifted] at
 * the lift; the time alone starts with the strip's first rebuild that shows it ([sinceShown] returns 0
 * then, and the host shows the word's alternatives [GlideRules.LONE_WORD_MS] later), or ends early when
 * [end] says so (a key goes down, a new glide starts, the glide is cancelled, the field closes). Counted
 * from the frame, not from the lift: on the device the lift came with the stroke's last moves in a burst,
 * and the time had run out before the strip's first frame after it (r22c light rec_glide: the
 * alternatives in the frame of the trail's last growth, 38 ms after the scripted up; Gboard's 57 to 65
 * ms after it), and more main-thread work between the lift and that frame would do the same. [sinceShown]
 * is what the strip reads, and the time alone ends it, so a lost timer cannot keep the word alone. Display
 * only: the commit, the learn and the glide session are not touched.
 *
 * One per keyboard, main thread.
 */
class GlideLoneWord {
    /** The word the last lift typed while it shows alone, else null. */
    var word: String? = null
        private set
    /** When the strip first showed [word] alone (the host's clock), [NOT_SHOWN] before that. */
    private var shownAt = NOT_SHOWN

    val active: Boolean get() = word != null

    /** The lift typed [word]: it shows alone from the strip's next rebuild ([sinceShown]). */
    fun lifted(word: String) {
        this.word = word
        shownAt = NOT_SHOWN
    }

    /** It ends now: true when the word was showing alone (the host then shows its alternatives). */
    fun end(): Boolean {
        if (word == null) return false
        word = null
        return true
    }

    /**
     * How long (ms, at [now]) the strip has shown [sessionWord], the glide session's word, alone, for
     * [GlideRules.afterLiftSlots]: 0 at the first rebuild after the lift, which starts the time alone (the
     * host then schedules its end), [Long.MAX_VALUE] when no word shows alone, and when the session's word
     * is another one (a strip pick swapped it), which ends the state.
     */
    fun sinceShown(sessionWord: String, now: Long): Long {
        val w = word ?: return Long.MAX_VALUE
        if (w != sessionWord) {
            word = null
            return Long.MAX_VALUE
        }
        if (shownAt == NOT_SHOWN) shownAt = now
        return now - shownAt
    }

    private companion object {
        const val NOT_SHOWN = Long.MIN_VALUE
    }
}
