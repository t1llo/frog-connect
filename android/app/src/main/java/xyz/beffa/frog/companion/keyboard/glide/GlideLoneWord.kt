package xyz.beffa.frog.companion.keyboard.glide

/**
 * Whether the strip shows a glided word alone right after its lift (r22, [GlideRules.afterLiftSlots]):
 * Gboard keeps the typed word centred for about two frames before its alternatives come. [lifted] at
 * the lift; the host shows the word's alternatives at the time it returns, or as soon as [end] says
 * the state ended early (a key goes down, a new glide starts, the glide is cancelled, the field closes).
 * [sinceLift] is what the strip reads, and the time alone ends it, so a lost timer cannot keep the word
 * alone. Display only: the commit, the learn and the glide session are not touched.
 *
 * One per keyboard, main thread.
 */
class GlideLoneWord {
    /** The word the last lift typed while it shows alone, else null. */
    var word: String? = null
        private set
    private var liftAt = 0L

    val active: Boolean get() = word != null

    /** The lift at [liftAt] (the host's clock) typed [word]: returns when it stops showing alone. */
    fun lifted(word: String, liftAt: Long): Long {
        this.word = word
        this.liftAt = liftAt
        return liftAt + GlideRules.LONE_WORD_MS
    }

    /** It ends now: true when the word was showing alone (the host then shows its alternatives). */
    fun end(): Boolean {
        if (word == null) return false
        word = null
        return true
    }

    /**
     * How long ago (ms, at [now]) the lift typed [sessionWord], the glide session's word, for
     * [GlideRules.afterLiftSlots]: [Long.MAX_VALUE] when no word shows alone, and when the session's word
     * is another one (a strip pick swapped it), which ends the state.
     */
    fun sinceLift(sessionWord: String, now: Long): Long {
        val w = word ?: return Long.MAX_VALUE
        if (w != sessionWord) {
            word = null
            return Long.MAX_VALUE
        }
        return now - liftAt
    }
}
