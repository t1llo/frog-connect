package xyz.beffa.frog.companion.keyboard.glide

import xyz.beffa.frog.companion.keyboard.SuggestionLanguage
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The live word of one glide, update by update: the finished word the path drawn so far decodes to, as
 * Gboard's is ("he hey hell hello" while hello is drawn, "we work world" for world), not a word the
 * path is only on its way to ("help" from l towards o). Each update's word is the common whole word
 * [GlideRules.liveGuess] picks from the whole-word decode, or a rare word the path fits clearly best or
 * keeps meaning from one update to the next ([GlideRules.steadyShows]: "glide", "penguin", a word the
 * person typed, one of a second language), unless the path is clearly still on its way to another word
 * ([GlideRules.headsOn]: "hr" from h towards e, "wept" through w-o-r) or, once a word is up, spells
 * another one better ([GlideRules.spellsOther]: not "who" for w-o). Word beginnings
 * ([GlideRules.beginningGuess]) and the short word the path has spelt show only before the first word,
 * when no such whole word fits, so a word is up with the trail ("he" from h towards e); after it, only
 * the word whose last stretch the path is on ([Decode.finishing]: "world" from l towards d), once the
 * word shown no longer fits, or, once the word shown has had its time ([hadItsTime]: no decode fits it any
 * more, or it has been up [GlideRules.LIVE_HOLD_MS] while the path grew a key), the word whose first
 * keys the path has spelt ([GlideRules.reachedGuess]: "would" on o, "work" back on r), so the live word
 * follows the path through a sweep as Gboard's does ("we would work world"; r18c held "we" from w to
 * past o and back). A whole word that has had its time gives way too once the path has left its end
 * ([worn]: "work" with the finger on l, not while it is on k). When nothing follows a word that has had
 * its time, it stays: no beginning the path only heads for takes its place (that put "help" in hello
 * and doubled the words that come back). Until a glide has a live word, any common word near its start
 * will do ([GlideRules.LIVE_FIRST_MIN_FIT]). Once one is up, the strip changes at most every
 * [GlideRules.LIVE_MIN_SHOW_MS] and only to a clearly likelier word unless the word shown has had its
 * time, prefers one that extends the word shown and does not bring back a word it replaced ([settle])
 * except as the word lifting now would type, which shows at once, so the strip ends on the word the
 * lift types ("first fired first" on f-i-r-e-d-s-t, as Gboard's "world work world").
 *
 * r22, the cadence (off with Schweizerdeutsch among the languages, whose live words stay r21's, update for
 * update; and for a decode of a path alone, without its touch-down): the first live word is the short
 * word the keys passed spell, else those keys ("we", "hg": [first]), never a word the path has not
 * reached, and reaches the strip [GlideRules.LIVE_FIRST_MS] after the touch-down; a later one waits its
 * turn ([strip]: [GlideRules.LIVE_CADENCE_GAP_MS] after the word before it, [GlideRules.LIVE_LIFT_GAP_MS]
 * for the word the lift would type); and a word up [GlideRules.LIVE_CADENCE_MS] while the path grew a key
 * gives way to the path's word then, the whole word a lift would have typed meanwhile included
 * ([aside]), so the strip changes about as often as Gboard's (rec_glide r21c: hg he hey hell hello, we
 * WI wit worry work world, about every 115 ms). r23: when no rule has replaced the word on the strip by its
 * turn and the path has moved on, the word the path is on then takes it ([turn]: "would" on i back from o).
 *
 * One per keyboard, main thread: [reset] when a glide starts, [next] for each live decode, in order,
 * and [due] at [dueAt].
 */
class GlideLiveGuess {
    private var lastBest: String? = null
    private var lastFit = 0f
    private var shown = false
    /** Whether the last update's best word was the one before's too, fitting as well ([GlideRules.steadyShows]). */
    private var steady = false

    /** The word on the strip, null before this glide's first. */
    private var current: String? = null
    /** Words this glide showed and then replaced: they do not come back ([settle]). */
    private val replaced = ArrayList<String>()
    /** When [current] came up on the strip ([Decode.time], [ONSET_MS] on for the first word), [NO_TIME] when unknown. */
    private var shownAt = NO_TIME
    /** The time of this glide's first update ([Decode.time]), [NO_TIME] before it. */
    private var startedAt = NO_TIME
    /** How long the path was ([Decode.length]) when [current] came up, NaN when unknown. */
    private var shownLength = Float.NaN
    /** Whether [current] came up as a word whose first keys the path had spelt ([GlideRules.reachedGuess]). */
    private var currentSpelt = false
    /** The first point of the key the path ended in at the last update ([Decode.keyRun]), -1 before the first. */
    private var lastRun = -1

    /** Whether the cadence applies to this glide ([reset]: not with Schweizerdeutsch). */
    private var cadence = true
    /** The glide's languages, for [GlideRules.liveKeySpelling]. */
    private var languages: List<SuggestionLanguage> = emptyList()
    /** Words the strip must not show ([reset]). */
    private var hidden: (String) -> Boolean = NOTHING_HIDDEN
    /** The glide's touch-down ([Decode.down]), [NO_TIME] while unknown: then each word shows as it is decided. */
    private var downAt = NO_TIME
    /** With the cadence, the word on the strip ([next] or [due] returned it last), null before the first. */
    private var onStrip: String? = null
    /** When [onStrip] came up (the host's clock), [NO_TIME] before the first. */
    private var onStripAt = NO_TIME
    /** Whether [current] is the word a lift would type, fitting as a finished glide ([strip]'s shorter wait). */
    private var currentLift = false
    /** Whether a lift at the last decode would type [current] ([liftWord]). */
    private var liftsCurrent = false
    /** Whether, besides, the finger was on [current]'s last key at the last decode ([strip]'s completion). */
    private var liftArrived = false
    /** The word a lift at the decode being read would type, fitting as a finished glide fits its word, else null. */
    private var liftWord: String? = null
    /** How long the path was ([Decode.length]) when [onStrip] came up, NaN when unknown. */
    private var onStripLength = Float.NaN
    /** How long the path was ([Decode.length]) at the last update, NaN when unknown. */
    private var lastLength = Float.NaN
    /** Whether the cadence's first word is the keys the path passed ("hg"), not a word ([first]). */
    private var literal = false
    /** Words the strip showed and then passed over for a word a lift would have typed ([cadence]): they do not come back. */
    private val passedOver = ArrayList<String>()
    /** With the cadence, the word a lift would have typed since [onStrip] came up that the strip passed over ([aside]), and its fit. */
    private var asideWord: String? = null
    private var asideFit = 0f
    /** When [asideWord] was last the word a lift would type ([next]'s now). */
    private var asideAt = NO_TIME
    /** With the cadence, the decision the word shown's [GlideRules.LIVE_MIN_SHOW_MS] held back ([Held]), null when none. */
    private var heldBack: Held? = null
    /** With the cadence, the newest decode [next] read, for the strip's turn ([turn]); null before the first. */
    private var lastDecode: Decode? = null
    /** With the cadence, when the strip drew [onStrip] ([drawn]), [NO_TIME] until it has. */
    private var drawnAt = NO_TIME
    /** With the cadence, when [current] is a live completion ([completion]), when the finger reached the last key of the word it completes; else [NO_TIME]. */
    private var completedAt = NO_TIME
    /** With the cadence, the word to follow the glide's first on the strip's next turn ([followOf]) and its decode, until the first is up. */
    private var follow: String? = null
    private var followDecode: Decode? = null
    /** Whether [current] is such a follower: it stood for an older path than any decode since ([hadItsTime]). */
    private var interim = false

    /**
     * With the cadence, when the word decided last waits for its turn on the strip ([strip]), or a word
     * the hold kept back for the hold's end ([conclude]), on the host's clock (the uptime clock on
     * Android), [NO_TIME] when none waits: the host calls [due] then, as no decode need come (a finger
     * resting on a key gets no update).
     */
    var dueAt = NO_TIME
        private set

    /** The live word decided last: on the strip or, with the cadence, waiting its turn ([dueAt]); null before the first. */
    val decided: String? get() = current

    /** With the cadence, when the word on the strip came up there ([reachedStrip]); [NO_TIME] before the first, and without the cadence. */
    val stripSince: Long get() = onStripAt

    /**
     * A new glide: nothing is known about its path yet. Its [languages] (the strip's, primary first): with
     * Schweizerdeutsch among them the cadence is off and every update decides as before r22. [hidden] says
     * which words the strip must not show (the blocklist, words the person removed), as after a glide.
     */
    fun reset(languages: List<SuggestionLanguage> = emptyList(), hidden: (String) -> Boolean = NOTHING_HIDDEN) {
        this.languages = languages
        this.hidden = hidden
        cadence = SuggestionLanguage.GSW !in languages
        downAt = NO_TIME
        onStrip = null
        onStripAt = NO_TIME
        currentLift = false
        literal = false
        passedOver.clear()
        liftsCurrent = false
        liftArrived = false
        heldBack = null
        lastDecode = null
        drawnAt = NO_TIME
        completedAt = NO_TIME
        follow = null
        followDecode = null
        interim = false
        onStripLength = Float.NaN
        lastLength = Float.NaN
        asideWord = null
        asideAt = NO_TIME
        dueAt = NO_TIME
        lastBest = null
        shown = false
        steady = false
        current = null
        shownAt = NO_TIME
        startedAt = NO_TIME
        shownLength = Float.NaN
        currentSpelt = false
        lastRun = -1
        replaced.clear()
    }

    /**
     * The word to show for live decode [d] ([decode]), handed over at [now] (the host's clock, as
     * [Decode.time]), or null to keep what is shown. With the cadence, the word decided shows only when
     * its turn has come ([strip]), else [dueAt] says when.
     */
    fun next(d: Decode, now: Long = d.time): String? {
        if (downAt == NO_TIME) downAt = d.down
        val cad = cadence && downAt != NO_TIME
        liftWord = null
        // A newer decode decides afresh: what the hold kept back from the one before is no longer due, nor
        // the word the one before had to follow the first ([first]).
        heldBack = null
        follow = null
        followDecode = null
        val word = decide(d, cad, now)
        if (!cad) return word
        lastDecode = d
        lifts(d)
        if (!d.length.isNaN()) lastLength = d.length
        return strip(now).also { holdUntil() }
    }

    /** With the cadence, whether a lift at [d] would type [current], the finger on its last key or not ([strip]). */
    private fun lifts(d: Decode) {
        liftsCurrent = liftWord != null && liftWord == current
        liftArrived = liftsCurrent && d.atKey != NO_KEY && current?.let { d.atKey == lastLetter(it) } == true
    }

    /**
     * [dueAt] comes no later than the end of the hold on a decision kept back ([heldBack]), unless the word
     * decided waits for its turn on the strip: that one goes up first, so the decision kept back does not
     * replace it unseen ("he" waiting for its turn, "hey" kept back: "he" then "hey" a turn later).
     */
    private fun holdUntil() {
        val h = heldBack ?: return
        if (waits()) return
        if (dueAt == NO_TIME || h.until < dueAt) dueAt = h.until
    }

    /** With the cadence, whether the word decided waits for its turn on the strip ([dueAt] says when). */
    private fun waits(): Boolean = current != onStrip && dueAt != NO_TIME

    /**
     * With the cadence, the strip draws the word [next] or [due] handed out last at [now] (the host's
     * clock). GlideLiveOnset holds the first until the frame after the ribbon's first, which a touch-down
     * handled late pushes past its turn (GlideInput's onset counts from the handled down): the next word's
     * turn ([strip]) and the word's hold ([cadence]) count from when it really came up, so the strip's
     * changes stay [GlideRules.LIVE_CADENCE_GAP_MS] apart ("134:hg 200:he" with the touch-down handled
     * 30 ms late, before r22's review). [dueAt] moves with it; the host asks for [due] again.
     */
    fun reachedStrip(now: Long) {
        if (!cadence || onStrip == null || now == NO_TIME || onStripAt == NO_TIME || now <= onStripAt) return
        val late = now - onStripAt
        onStripAt = now
        onStripLength = lastLength
        if (dueAt != NO_TIME) dueAt += late
    }

    /**
     * r24, with the cadence: the strip drew the word handed out last at [now] (the host's clock). Its
     * turns count from when it reached the strip ([reachedStrip]), as the strip draws a word in the frame
     * after ([STRIP_FRAME_MS]): [GlideRules.LIVE_LIFT_GAP_MS] apart, the soonest the strip changes, keeps two
     * words on screen 79 ms apart at the least, as recording_metrics' LIVE HOLD gate asks. A main thread
     * busy when it was handed over draws it later, and the next word that much sooner after it: r23c's
     * dark rec_glide had "hey" handed over 350 ms after the touch-down and drawn at 387, behind a busy span,
     * and the next word drawn at 472, 70 ms after it as the recording's frames show it (373 and 443 ms
     * from the touch; [LiveReplay] with the device's frames and busy spans). So a word drawn more than
     * that frame late stays [GlideRules.LIVE_LIFT_GAP_MS] at least from when it was drawn ([turnFrom]); a
     * word drawn in time changes nothing.
     */
    fun drawn(now: Long) {
        if (!cadence || onStrip == null || now == NO_TIME || drawnAt != NO_TIME) return
        drawnAt = now
    }

    /** With the cadence, the strip's next change at [at], or later: [GlideRules.LIVE_LIFT_GAP_MS] after the word on it was drawn late ([drawn]). */
    private fun turnFrom(at: Long): Long =
        if (drawnAt == NO_TIME || onStripAt == NO_TIME || drawnAt - onStripAt <= STRIP_FRAME_MS) at else maxOf(at, drawnAt + GlideRules.LIVE_LIFT_GAP_MS)

    /**
     * The word decided last, due on the strip at [now] (the host's clock) with no decode since, else null
     * (none waits, or its turn has not come: [dueAt] says when). A word the hold kept back ([conclude])
     * is decided now, if its hold has ended with no decode since.
     */
    fun due(now: Long): String? {
        if (dueAt == NO_TIME || now < dueAt) return null
        dueAt = NO_TIME
        strip(now)?.let {
            holdUntil()
            return it
        }
        val h = heldBack
        if (h != null && now >= h.until && !waits()) {
            heldBack = null
            dueAt = NO_TIME
            if (conclude(h, hold = false, at = now) != null) lifts(h.d)
            return strip(now).also { holdUntil() }
        }
        holdUntil()
        return null
    }

    /**
     * With the cadence, what the strip shows at [now]: the word decided last ([current]) once its turn has
     * come, else null with [dueAt] set to when it does. The first word's turn is
     * [GlideRules.LIVE_FIRST_MS] after the touch-down, as Gboard's first change (105 to 124 ms); a later
     * word's [GlideRules.LIVE_CADENCE_GAP_MS] after the word on the strip came up, the word a lift would
     * type [GlideRules.LIVE_LIFT_GAP_MS], or at once when it completes the word on the strip with the
     * finger on its last key ("hello" on o after "hell": Gboard shows it 17 ms after "hell"). A word
     * decided and replaced before its turn never shows.
     */
    private fun strip(now: Long): String? {
        val word = current
        if (word == null) {
            dueAt = NO_TIME
            return null
        }
        if (word == onStrip) return cadence(now)
        // A word the strip showed and replaced comes back only as the word a lift now would type, as it is
        // decided ([settle]): not once the path has gone on by its turn ("work" past k after "worry", where
        // "world" takes its turn).
        if (word in replaced && !liftsCurrent) {
            dueAt = NO_TIME
            return null
        }
        val at = when {
            onStrip == null -> downAt + GlideRules.LIVE_FIRST_MS
            onStripAt == NO_TIME -> NO_TIME
            // A completion the lift would type now, the finger on its last key, need not wait: the strip
            // ends on the word the lift types, as Gboard's (rule iii), not on the one it completes.
            liftArrived && onStrip?.let { it.length >= COMPLETES_FROM && extends(word, it) } == true -> NO_TIME
            // The word a lift would type, as it was decided or by now ("world" kept back on h, then
            // the decode on d), waits less.
            currentLift || liftsCurrent -> turnFrom(onStripAt + GlideRules.LIVE_LIFT_GAP_MS)
            // A live completion stands for the word it completes, which would have come up as the finger
            // reached its last key: it takes the turn after that ([completion]).
            completedAt != NO_TIME -> turnFrom(maxOf(onStripAt, completedAt) + GlideRules.LIVE_CADENCE_GAP_MS)
            else -> turnFrom(onStripAt + GlideRules.LIVE_CADENCE_GAP_MS)
        }
        if (at != NO_TIME && (now == NO_TIME || now < at)) {
            dueAt = at
            return null
        }
        val first = onStrip == null
        return show(word, now).also { if (first) followUp(now) }
    }

    /**
     * r24: the glide's first word is up at [now]; the word [first] found to follow it ([follow]), if any,
     * is the word decided from now, and takes the strip's next turn ([strip]) unless a newer decode
     * decides another first. It stood for its decode's path only ([interim]).
     */
    private fun followUp(now: Long) {
        val f = follow ?: return
        val d = followDecode ?: return
        follow = null
        followDecode = null
        adopt(f, d, cad = true, spelt = true, lifted = false, at = now)
        interim = true
        dueAt = onStripAt + GlideRules.LIVE_CADENCE_GAP_MS
    }

    /** [word] goes on the strip at [now]. */
    private fun show(word: String, now: Long): String {
        dueAt = NO_TIME
        drawnAt = NO_TIME
        onStrip = word
        onStripAt = now
        onStripLength = lastLength
        asideWord = null
        asideAt = NO_TIME
        return word
    }

    /**
     * With the cadence, the word on the strip, decided last too and shown as a word whose first keys the
     * path had spelt ([GlideRules.reachedGuess]: "work" on r), once it has been up
     * [GlideRules.LIVE_CADENCE_MS] while the path grew [GlideRules.LIVE_HOLD_KEYS], gives way at [now] to the
     * word a lift would have typed meanwhile ([aside]: "worry" on r-t-y), unless a lift now would type it
     * still, nor when the word set aside was a lift's more than [GlideRules.LIVE_MIN_SHOW_MS] ago. A whole
     * word the path fitted stays, and so does a spelt word the word set aside does not go on from ("great",
     * not "grass" as the finger nears t). Null when it stays ([dueAt] then says when it has had its time,
     * if a word waits).
     */
    private fun cadence(now: Long): String? {
        dueAt = NO_TIME
        aside(now)?.let { return it }
        // The word set aside waits for its time ([dueAt]); else the strip may take its turn.
        return if (dueAt == NO_TIME) turn(now) else null
    }

    /** [cadence]'s word set aside ([asideWord]), at [now], or null ([dueAt] then says when it has had its time, if it waits). */
    private fun aside(now: Long): String? {
        val aside = asideWord ?: return null
        if (!currentSpelt || liftsCurrent || onStripAt == NO_TIME || now == NO_TIME) return null
        // Only while it is fresh: on a quick glide the path is far past it by then ("worry" with the finger
        // on l at 17 ms an event).
        if (asideAt == NO_TIME || now - asideAt > GlideRules.LIVE_MIN_SHOW_MS) {
            asideWord = null
            return null
        }
        // Only a word that goes on from the keys of the word up but its last, the path having turned off
        // at that key ("worry" on r-t-y after "work"), not one that leaves keys the path spelt ("grass"
        // after "great", the finger on its way from a to t) nor one the word up goes on from ("thin" on n
        // after "think").
        val up = onStrip ?: return null
        if (!aside.startsWith(up.dropLast(1), ignoreCase = true) || extends(up, aside)) return null
        val at = turnFrom(onStripAt + GlideRules.LIVE_CADENCE_MS)
        if (now < at) {
            dueAt = at
            return null
        }
        if (lastLength.isNaN() || onStripLength.isNaN() || lastLength - onStripLength < GlideRules.LIVE_HOLD_KEYS) return null
        val was = current
        if (was != null && was !in replaced) replaced.add(was)
        if (was != null) passedOver.add(was)
        current = aside
        currentSpelt = false
        currentLift = false
        shownAt = now
        shownLength = lastLength
        return show(aside, now)
    }

    /**
     * r23, with the cadence: the strip's turn. The word on the strip, decided last too, once it has been up
     * [GlideRules.LIVE_CADENCE_GAP_MS] (the turn Gboard's strip changes at) while the path grew
     * [GlideRules.LIVE_HOLD_KEYS], gives way at [now] to the word the newest decode ([lastDecode]) finds the
     * path on ([turnWord]) once no decode fits it any more. [decide] then takes the word whose first keys the
     * path has spelt only when the path spells it well ([GlideRules.reachedGuess]: within
     * [GlideRules.LIVE_SPELT_FIT], at most [GlideRules.LIVE_CADENCE_SPELT_KEYS] keys in), so on a sweep away
     * and back the old word stayed, the longer the slower the decodes came. r22d's stroke 2 (world after
     * hello): "we" stayed 150 to 230 ms while the finger crossed e-r-t-y-u-i and back, and the strip changed
     * three or four times ("we work world", "we would work world") against Gboard's six (we WI Wii wit with
     * workhorse); replayed on the device's timing ([LiveReplay]: decodes of 50 ms, the main thread busy
     * between the recording's frames) it now has "would" on its turn, on i back from o, and "worry" after
     * "work" in time. Not early in the glide ([Decode.early]: Gboard's first words are the short ones the
     * path has spelt), and nothing new without the cadence. Null when it stays ([dueAt] then says when its
     * turn comes, if it has not).
     */
    private fun turn(now: Long): String? {
        val d = lastDecode ?: return null
        val up = onStrip ?: return null
        if (up != current || d.early || onStripAt == NO_TIME || now == NO_TIME) return null
        if (lastLength.isNaN() || onStripLength.isNaN() || lastLength - onStripLength < GlideRules.LIVE_HOLD_KEYS) return null
        val at = turnFrom(onStripAt + GlideRules.LIVE_CADENCE_GAP_MS)
        if (now < at) {
            dueAt = at
            return null
        }
        val word = turnWord(d, up) ?: return null
        adopt(word, d, cad = true, spelt = d.words.firstOrNull()?.word != word, lifted = false, at = now)
        return show(word, now)
    }

    /**
     * The word the path of [d] is on, for the strip's turn after [up] ([turn]): the likeliest word the path
     * is on its way to ([ahead]: its first keys spelt, heading for the next), when the path, as a finished
     * glide, fits it ([Decode.reached], within [GlideRules.LIVE_MIN_FIT]) better than every other common
     * whole word ("would" on i back from o after "we", "who" fitting worse; not "help" on k, where "hero"
     * fits better). Null while a decode still fits [up] ([fits]: the path on its way to it, on its last
     * stretch, or not far past it: "gray" on u, not "graduated"), when a common whole
     * word fits as a finished glide does ([decide] has it), and for a rare word, a name or an all-capitals
     * entry, an apostrophe form, a word the strip showed and replaced or passed over, one it must not show
     * ([hidden]: the blocklist, words the person removed), or one that adds the key the path is only passing
     * through to [up] ([passing]).
     */
    private fun turnWord(d: Decode, up: String): String? {
        if (fits(up, d)) return null
        for (c in d.words) if (c.common && c.fit >= -GlideRules.LIVE_GOOD_FIT) return null
        val ahead = ahead(d) ?: return null
        val word = ahead.word
        if (!ahead.common || word == up || !word[0].isLowerCase() || word.any { it == '\'' || it == '’' }) return null
        val c = d.reached.firstOrNull { it.word == word } ?: return null
        if (c.fit < -GlideRules.LIVE_MIN_FIT) return null
        for (w in d.words) if (w.common && w.word != word && w.fit >= c.fit) return null
        if (word in replaced || word in passedOver || hidden(word) || passing(word, d)) return null
        return word
    }

    /** The likeliest beginning the path of [d] is on its way to ([Decode.between], [Decode.onKeys]) within [GlideRules.LIVE_GOOD_FIT]. */
    private fun ahead(d: Decode): GestureDecoder.Candidate? = likelier(likelier(null, d.between), d.onKeys)

    /** The likelier of [pick] and [candidates]' likeliest fitting within [GlideRules.LIVE_GOOD_FIT]. */
    private fun likelier(pick: GestureDecoder.Candidate?, candidates: List<GestureDecoder.Candidate>): GestureDecoder.Candidate? {
        var best = pick
        for (b in candidates) if (b.fit >= -GlideRules.LIVE_GOOD_FIT && (best == null || b.score > best.score)) best = b
        return best
    }

    /** [next]'s decision for [d]: the live word ([current] from now), or null to keep the one decided; [cad] with the cadence. */
    private fun decide(d: Decode, cad: Boolean, now: Long): String? {
        if (startedAt == NO_TIME) startedAt = d.time
        val whole = wholeWord(d.words)
        // The first update the strip gets with the path in the key it ends in (any before it may have been dropped).
        val newKey = d.keyRun >= 0 && d.keyRun != lastRun
        lastRun = d.keyRun
        // A rare word the path fits as a finished glide fits its word, clearly best (GlideRules.liveGuess
        // shows it), is what the lift would type ("multiply", "qwerty" glided to their end): it stands,
        // not a common word it begins or a beginning near it ("multiple", "quite"). So does, unless a far
        // likelier beginning lies ahead ([headsOn]), a rare word the path keeps meaning update after
        // update, fitting it as well ("buffers", "durum"), but not a name or a short word, which the
        // first keys of a longer word often fit ("Etty", "et" on the way to "eindeutige"); a common word
        // needs no help.
        val best = d.words.firstOrNull()
        val rare = best?.takeIf { !it.common && it.word == whole }
        val clear = rare != null && GlideRules.liveGuess(d.words) == rare.word
        val stands = clear || rare != null && steady && rare.fit >= -GlideRules.LIVE_RARE_FIT &&
            rare.word.length >= STANDS_LENGTH && rare.word[0].isLowerCase()
        val movedOn = hadItsTime(d, cad)
        // The word shown is still the live word while the path fits it, unless it has had its time and the
        // path has left its end ([worn]: "work" with the finger on l, then back past k).
        val worn = movedOn && whole != null && whole == current && worn(whole, d)
        // What lifting now would type, fitting the path as a finished glide fits its word ([lift] below; the
        // cadence's [liftsCurrent]).
        liftWord = whole?.takeIf {
            best != null && (it == best.word || it == GlideRules.plainTwin(best.word, d.words)) && (stands || steady || best.fit >= -GlideRules.LIVE_GOOD_FIT)
        }
        // r24, with the cadence: a far commoner word that goes on from the whole word, the finger on its
        // last key, stands for it ([completion]: "hello" at the l-l rest).
        val completes = if (cad && current != null && !worn && whole != null) completion(whole, d) else null
        if (whole != null && whole == current && !worn && completes == null) return whole
        val lift = liftWord != null
        // The finished word the path so far decodes to, unless the path is clearly still on its way to
        // another word ("hr" on the way from h to e, "worth" on the way through w-o-r-l-d to l) or, once
        // a word is up, spells another one better ("woo", which the strip does not show, not "who").
        val finished = whole?.takeUnless {
            worn || !clear && headsOn(it, d, stands) || current != null && !lift && GlideRules.spellsOther(it, d.words)
        }
        // A common word the finger has just reached the last key of, fitting about as well as a rare word
        // must to stand, is what lifting now types too ("wolltet" on t after "Weiler" on r).
        val arrived = best != null && best.common && whole == best.word && best.fit >= -GlideRules.LIVE_RARE_FIT &&
            d.atKey != NO_KEY && d.atKey == lastLetter(best.word)
        // With the cadence, nothing on the strip yet: the first word, from the keys the path has passed.
        if (cad && onStrip == null) return first(d, finished, (lift || arrived) && finished != null)
        // A word that adds just the key the path has entered to the word shown, the path having reached the
        // shown word's last key only just before, waits for the next update: the finger may be passing
        // through that key ("her" on r on the way from e to l in hello, where Gboard keeps "he"); still
        // there then, it shows ([passing]).
        if (finished != null && newKey && passing(finished, d)) return null
        if (cad && !d.early && finished == null && !worn && best != null && best.common && whole == best.word && best.fit >= -GlideRules.LIVE_GOOD_FIT) aside(best, now)
        val stretch = if (finished == null && current != null) finishing(d, movedOn) else null
        // With no finished word and no last stretch, a word that has had its time gives way to the word
        // whose first keys the path has spelt: three keys in at most, unless the word shown is [worn],
        // when the path has spelt more of the next one ("world" on l after "work" up through r-t-y-u-j-k).
        val spelt = if (finished == null && stretch == null && movedOn) {
            GlideRules.reachedGuess(
                d.reached, d.between, d.onKeys, d.words, d.atKey,
                if (worn) Int.MAX_VALUE else if (cad) GlideRules.LIVE_CADENCE_SPELT_KEYS else GlideRules.LIVE_SPELT_KEYS,
                if (cad) GlideRules.LIVE_SPELT_FIT else GlideRules.LIVE_GOOD_FIT,
            )
        } else null
        val completed = if (finished != null) completes else null
        val fresh = when {
            completed != null -> completed
            finished != null -> finished
            // Nothing on the strip yet: the short word the path has spelt or the one it is on its way to
            // ("he" from h towards e), so a word is up with the trail, as on Gboard.
            current == null -> GlideRules.beginningGuess(d.between, d.onKeys, d.words, whole).let { earlyWord(d, whole, it) ?: it }
            else -> stretch ?: spelt
        }
        return conclude(Held(fresh, d, lift, arrived, movedOn, finished, stretch, spelt, newKey, if (completed != null) finished else null), hold = true, cad = cad)
    }

    /**
     * r24, with the cadence: the live completion of [word], the finished word the path decodes to, or
     * null. Gboard's live word for h-e-l-l-o is "hello" while the finger rests on l (rec_glide r23c: "hg he
     * hey hello", 464 and 482 ms after the touch, the l-l rest 350 to 525 ms after the touch-down), where
     * the path fits only the 4-letter beginning of hello, which Frog showed until the lift came near (r23c:
     * at 544 and 443 ms, hello at 744 and 687). So, once a word is up and past the glide's start
     * ([Decode.early]): when [word] is common, fits the path as a finished glide fits its word
     * ([GlideRules.LIVE_GOOD_FIT]), ends in a double letter ([endsDoubled]) and the finger is on its last
     * key ([Decode.atKey]), the commonest common
     * word that goes on from it by at most [GlideRules.LIVE_COMPLETE_LETTERS] letters and is
     * [GlideRules.LIVE_COMPLETE_PRIOR] commoner ([Decode.completions]) is the live word: the path drawn so far
     * fits its keys up to [word]'s end. Never one the strip must not show ([hidden]: the blocklist, words
     * the person removed), a rare word, one in capitals, or one the strip showed and replaced or passed
     * over; never a word [word] does not begin ("help" in hello: h-e-l-p is no completion of h-e-l-l). The
     * finger on its way from [word]'s last key to the completion's next key is the completion's last
     * stretch, which [finishing] already follows. The lift and the finished glide's decode are untouched:
     * lifting on l types the beginning, as before. A word that ends on a single letter has no completion:
     * the finger resting on its last key may as well be done, and a short glide that rests there before
     * the lift ends on the word the lift types ("man", never "many").
     */
    private fun completion(word: String, d: Decode): String? {
        if (d.early || d.completions.isEmpty() || d.atKey == NO_KEY || d.atKey != lastLetter(word) || !endsDoubled(word)) return null
        val w = d.words.firstOrNull { it.word == word } ?: return null
        if (!w.common || w.fit < -GlideRules.LIVE_GOOD_FIT || !word.all { it.isLowerCase() }) return null
        var pick: GestureDecoder.Candidate? = null
        for (c in d.completions) {
            if (!extends(c.word, word) || c.word.length > word.length + GlideRules.LIVE_COMPLETE_LETTERS) continue
            if (c.prior - w.prior < GlideRules.LIVE_COMPLETE_PRIOR || !c.word.all { it.isLowerCase() }) continue
            if (c.word in replaced || c.word in passedOver || hidden(c.word)) continue
            if (pick == null || c.prior > pick.prior) pick = c
        }
        return pick?.word
    }

    /**
     * A decision [decide] reached for live decode [d]: [fresh], from the path's [finished] word, its last
     * [stretch] or the word it has [spelt] (with [lift], [arrived], [movedOn] and [newKey] as there), or
     * the [completion] of the finished word [completes] (whose fit and score it has), and with the cadence,
     * when the word shown's [GlideRules.LIVE_MIN_SHOW_MS] held it back ([settle]), the time that hold ends
     * ([until]).
     */
    private class Held(
        val fresh: String?,
        val d: Decode,
        val lift: Boolean,
        val arrived: Boolean,
        val movedOn: Boolean,
        val finished: String?,
        val stretch: String?,
        val spelt: String?,
        val newKey: Boolean,
        val completes: String? = null,
    ) {
        var until = NO_TIME
    }

    /**
     * [decide]'s word for decision [h] ([settle], then what the strip must not show), or null to keep the
     * one decided; [hold]: the word shown's [GlideRules.LIVE_MIN_SHOW_MS] applies. With the cadence
     * ([cad]), a decision that hold keeps back, of a word a lift would not type now, waits for the hold's
     * end ([heldBack]): [due] takes it then, unless a newer decode decides first. Before r22's review it
     * was dropped, and with decodes far enough apart the next one could find the path past the keys it
     * had spelt: in r22c's light rec_glide "we" stayed up 290 ms to "work" (3.503 to 3.793 s), never
     * "would" on o, which Gboard shows. An early lift word the hold keeps back never shows later ("we",
     * not "wet": [settle]).
     */
    private fun conclude(h: Held, hold: Boolean, cad: Boolean = true, at: Long = h.d.time): String? {
        val d = h.d
        val fresh = h.fresh
        // The finished word, or its live completion, which stands for it: the finger has reached its last key.
        val whole = fresh != null && (fresh == h.finished || h.completes != null)
        val guess = settle(fresh, d, (h.lift || h.arrived) && whole, h.arrived && whole, h.movedOn, hold, h.completes)
        if (guess == null) {
            val cur = current
            if (cad && hold && fresh != null && cur != null && fresh != cur && !((h.lift || h.arrived) && whole) && holds(d.time)) {
                h.until = shownAt + GlideRules.LIVE_MIN_SHOW_MS
                heldBack = h
            }
            return null
        }
        // Never a word the strip must not show: the word decided stays.
        if (cad && guess != current && hidden(guess)) return null
        // Nor, with the cadence, a word the one decided goes on from while the path still fits that one,
        // unless the finger stays on the last key of a word a lift there types: "thin" on n is "think" on
        // its way to k, "quick" kept on k is not "quickly".
        val cur = current
        if (cad && cur != null && extends(cur, guess) && fits(cur, d) && !(h.arrived && !h.newKey && guess == liftWord)) return null
        // A word the strip passed over for a word a lift would have typed ([cadence]) does not come back.
        if (cad && guess in passedOver) return null
        // The word a lift would type, or the one the path is on the last stretch of ("world" from l towards
        // d), comes sooner with the cadence ([strip]).
        adopt(guess, d, cad, h.spelt != null && guess == h.spelt, (h.lift || h.arrived) && guess == h.finished || h.stretch != null && guess == h.stretch, at)
        if (cad && h.completes != null && guess == h.fresh && guess != h.finished) completedAt = d.keyAt
        return guess
    }

    /** [guess] is the live word from [d] on ([cad] with the cadence), [spelt] when the path spelt its first keys, [lifted] when a lift would type it. */
    private fun adopt(guess: String, d: Decode, cad: Boolean, spelt: Boolean, lifted: Boolean, at: Long = d.time) {
        shown = true
        val was = current
        if (was != guess) {
            currentSpelt = spelt
            currentLift = lifted
            literal = false
            interim = false
            completedAt = NO_TIME
            // With the cadence, a word decided and replaced before it reached the strip may still come.
            if (was != null && was !in replaced && (!cad || was == onStrip)) replaced.add(was)
            // The first word reaches the strip only with the frame after the ribbon's first
            // (GlideLiveOnset): its 80 ms count from then, not from its decode.
            shownAt = if (was == null && d.time != NO_TIME && startedAt != NO_TIME) maxOf(d.time, startedAt + ONSET_MS) else at
            shownLength = d.length
        }
        current = guess
    }

    /**
     * With the cadence, the glide's first word while the strip has none, from [d] ([finished]: its
     * finished word, [lifted] when a lift would type it): the common short word the keys the path has
     * passed spell from its start ([Decode.spelling]: "we" on w-e-r, "he" past e on a quick hello, not
     * "her"), else those keys ([GlideRules.liveKeySpelling]: "hg" from h towards e, where Gboard shows
     * "hg"), else the finished word; never a word the path has not reached ("he" from h towards e, "with"
     * on i), nor one the strip must not show. Null to keep the one decided (or none).
     */
    private fun first(d: Decode, finished: String?, lifted: Boolean): String? {
        val word = d.spelling.firstOrNull()?.word?.takeUnless(hidden)
            ?: GlideRules.liveKeySpelling(d.keys, languages, hidden)
            ?: finished
            ?: return null
        if (hidden(word)) return null
        adopt(word, d, cad = true, spelt = false, lifted = lifted && word == finished)
        literal = word != finished && d.spelling.none { it.word == word }
        follow = followOf(d, word)
        followDecode = d.takeIf { follow != null }
        return word
    }

    /**
     * r24, with the cadence: the word to follow [first], the glide's first word, decided for decode [d], on
     * the strip's next turn: when the path has gone on from [first] (not [Decode.early], the finger off its
     * last key) and spelt the first keys of a common word in small letters ([GlideRules.reachedGuess], as
     * a word that has had its time gives way to one: "with" on i), else null. Never one the strip must not
     * show ([hidden]).
     */
    private fun followOf(d: Decode, first: String): String? {
        if (d.early || d.atKey == NO_KEY || d.atKey == lastLetter(first)) return null
        val w = GlideRules.reachedGuess(
            d.reached, d.between, d.onKeys, d.words, d.atKey, GlideRules.LIVE_CADENCE_SPELT_KEYS, GlideRules.LIVE_SPELT_FIT,
        ) ?: return null
        if (w.equals(first, ignoreCase = true) || !w.all { it.isLowerCase() } || hidden(w)) return null
        return w
    }

    /**
     * With the cadence, [c] is the word a lift would type now, a common whole word fitting the path as a
     * finished glide fits its word, that the strip passes over as the path seems to head for a likelier
     * word ([GlideRules.headsOn]: "worry" on r-t-y in w-o-r-l-d, "work" and "world" likelier): kept, the
     * best fitting since the word on the strip came up, for when that word has had its time with nothing
     * else decided to follow it ([cadence]; Gboard: "worry" on r-t-y after "wit", then "work", rec_glide
     * r20c and r21c). Not early in the glide ([Decode.early]), where Gboard's words are the short ones the
     * path has spelt ("we", never "wet" on w-e-r-t).
     */
    private fun aside(c: GestureDecoder.Candidate, now: Long) {
        if (c.word == current || c.word == onStrip || c.word in replaced || hidden(c.word)) return
        if (asideWord == null || c.fit > asideFit || c.word == asideWord) {
            if (c.word != asideWord || c.fit > asideFit) asideFit = c.fit
            asideWord = c.word
            asideAt = now
        }
    }

    /**
     * Whether the finished word [word] would replace the word shown just as the path goes on from that
     * word's last key to the next, at the first update with the path in that next key: [word] is the word
     * shown with the key the path ends in added ([Decode.atKey]), the path came into that key straight from
     * the shown word's last key ([Decode.cameFrom]), and reached that last key less than
     * [GlideRules.LIVE_MIN_SHOW_MS] before its newest point ([Decode.sinceCameFrom]). The finger is then as
     * likely passing through the key as stopping on it: rec_glide's hello turns at e, where "he" is the
     * finished word, and the next update has the path on r, on its way to l, where h-e-r fits "her" as a
     * finished glide (r18c and r19c Frog: "he her hey hell hello" in 4 of 4 runs; Gboard "he" through r and
     * t, then "hey" on y, 4 of 4). [word] waits for the next update: on another key it is gone; still on
     * this one (the finger slowing into it, or the last stretch decoded when the moves stop, GlideInput) it
     * shows, and after a finger that dwelt on the shown word's last key it shows at once. All of it is read
     * from the path and its sample times, not from which earlier updates were decoded: GlideEngine drops a
     * live update still waiting for its worker when a newer one comes, so the update with the path on e
     * may never be decoded (r20 review: decodes of 33 to 50 ms gave "he her hell hello" when this compared
     * update with update). A word ending further on ("hey" on y, three keys past e) does not wait, nor the
     * glide's first word.
     */
    private fun passing(word: String, d: Decode): Boolean {
        // With the cadence's keys first ("hg"), the word the path spelt before this key stands for the word shown.
        val cur = (if (literal && current != null) word.trimEnd { it.lowercaseChar() == d.atKey }.takeIf { it.isNotEmpty() } else current) ?: return false
        if (d.atKey == NO_KEY || d.cameFrom == NO_KEY || d.cameFrom != lastLetter(cur) || !extends(word, cur)) return false
        for (i in cur.length until word.length) if (word[i].lowercaseChar() != d.atKey) return false
        return d.sinceCameFrom != NO_TIME && d.sinceCameFrom < GlideRules.LIVE_MIN_SHOW_MS
    }

    /**
     * Whether the path is clearly still on its way to another word than [word] ([GlideRules.headsOn]). A
     * rare word that [stands] gives way only to a far likelier beginning between keys ("work" over "wept"
     * on the way from o to r), not to a more common one ("laboratory" over "labors") or one heading on
     * from the key the path is on ("during" over "durum" glided to its end).
     */
    private fun headsOn(word: String, d: Decode, stands: Boolean): Boolean =
        if (stands) GlideRules.headsOn(word, d.words, d.between, emptyList(), byPrior = false)
        else GlideRules.headsOn(word, d.words, d.between, d.onKeys)

    /**
     * Whether the word shown has had its time while the path moved on, so it gives way without
     * [GlideRules.LIVE_SWITCH] ([settle]) to the finished word or the one the path has spelt: Gboard's
     * live word follows the path about every 125 ms and is never frozen through a sweep. Either no
     * decode fits it any more ([fits]: "we" with the finger past r on w-o-r-l-d, where r18c held it 350
     * ms), or it has been up [GlideRules.LIVE_HOLD_MS] (on the decode's clock) while the path grew
     * [GlideRules.LIVE_HOLD_KEYS] or more ([Decode.length]; never when the time or the length is
     * unknown), [GlideRules.LIVE_CADENCE_MS] with the cadence ([cad]). False before the glide's first word.
     */
    private fun hadItsTime(d: Decode, cad: Boolean): Boolean {
        val cur = current ?: return false
        // r24: the first word's follower ([followUp]) stood for an older path than any decode after it.
        if (interim) return true
        if (!fits(cur, d)) return true
        if (d.time == NO_TIME || shownAt == NO_TIME || d.length.isNaN() || shownLength.isNaN()) return false
        val hold = if (cad) GlideRules.LIVE_CADENCE_MS else GlideRules.LIVE_HOLD_MS
        return d.time - shownAt >= hold && d.length - shownLength >= GlideRules.LIVE_HOLD_KEYS
    }

    /**
     * Whether the live decode [d] still fits [word] within [GlideRules.LIVE_MIN_FIT]: as a whole word
     * ([Decode.words]), as a word the path is on its way to ([Decode.between], [Decode.onKeys]) or one
     * whose first keys it has spelt ([Decode.reached]), or as the word whose last stretch it is on
     * ([Decode.finishing]). A whole word's fit falls below that about a key past its last key.
     */
    private fun fits(word: String, d: Decode): Boolean =
        d.finishing?.word == word || fitsIn(word, d.words) || fitsIn(word, d.between) || fitsIn(word, d.onKeys) || fitsIn(word, d.reached)

    private fun fitsIn(word: String, candidates: List<GestureDecoder.Candidate>): Boolean {
        for (c in candidates) if (c.word == word && c.fit >= -GlideRules.LIVE_MIN_FIT) return true
        return false
    }

    /**
     * The word the path is on its last stretch to ([Decode.finishing]: "world" from l towards d), once
     * the word shown no longer fits the path ("work" past k) or has had its time ([movedOn]): the strip
     * has the word before a lift that comes as the finger reaches its last key, even when that key's own
     * decode lands after the lift.
     */
    private fun finishing(d: Decode, movedOn: Boolean): String? {
        val f = d.finishing ?: return null
        if (!f.common || f.fit < -GlideRules.LIVE_GOOD_FIT) return null
        val cur = current ?: return null
        // Not the likeliest beginning: only one that goes on from the word shown ("hey" after "he").
        if (f !== d.between.firstOrNull() && !extends(f.word, cur)) return null
        if (!movedOn) for (c in d.words) if (c.word == cur && c.fit >= -GlideRules.LIVE_MIN_FIT) return null
        return f.word
    }

    /**
     * Whether the path has left the end of [word], the whole word shown: no whole word of [d] fits it as a
     * finished glide fits its word ([GlideRules.LIVE_GOOD_FIT]), so a lift now would not type it. With the
     * finger on its last key ("work" on k) it is the live word still, however long it has been up.
     */
    private fun worn(word: String, d: Decode): Boolean {
        for (c in d.words) if (c.word == word && c.fit >= -GlideRules.LIVE_GOOD_FIT) return false
        return true
    }

    /**
     * Early in the glide ([Decode.short] is only filled then), the common short word the path has spelt
     * from its start ([GestureDecoder.prefixWords]) rather than the long word it may be on its way to or
     * a short one the whole path fits poorly: Gboard's "we" on the way from w to o, before "would".
     * Not when the path fits a common word as a finished glide does (what the lift would type: "he" with
     * the finger on e), nor when [beginning] is far likelier ([GlideRules.EARLY_BEGIN_LEAD]).
     */
    private fun earlyWord(d: Decode, whole: String?, beginning: String?): String? {
        val short = d.short.firstOrNull() ?: return null
        val best = d.words.firstOrNull()
        if (best != null && best.common && best.word == whole && best.fit >= -GlideRules.LIVE_GOOD_FIT) return null
        if (beginning != null) {
            val lead = maxOf(GlideRules.scoreOf(beginning, d.between), GlideRules.scoreOf(beginning, d.onKeys)) - short.score
            if (lead > GlideRules.EARLY_BEGIN_LEAD) return null
        }
        return short.word
    }

    /**
     * What the strip shows when this update's own word is [fresh] (the finished word the path decodes
     * to, else before the glide's first word a short word or a beginning, after it the word the path is
     * finishing or, once the word shown has had its time, the one whose first keys the path has spelt),
     * so that the live word grows like Gboard's ("he hey hell hello", "we would work world")
     * instead of flickering between words the path is about as likely to mean:
     * - the word lifting now would type ([lift]: fitting as a finished glide does, a rare word that
     *   stands, or a common one with the finger on its last key) shows at once, so the last update
     *   before the lift shows what the lift types; early in the glide ([Decode.early]) it too waits
     *   out the word shown ("we", not "wet" 30 ms later), unless the finger is on its last key
     *   ([arrived]): a held word is not shown later, and GlideInput sends no update while the finger
     *   rests there ("as" then "at" glided in 100 ms);
     * - else the word shown stays for [GlideRules.LIVE_MIN_SHOW_MS] at least, as Gboard's does ([hold];
     *   with the cadence, [conclude] keeps the word held back for the hold's end);
     * - else a whole word that extends the one shown, about as likely as [fresh], is preferred ("hell"
     *   goes on to "hello", not to "help");
     * - else, when the word shown has had its time ([movedOn], [hadItsTime]), [fresh] shows at once (r19:
     *   "we would work world", not "we" held through the sweep to o and back);
     * - else the word shown stays unless [fresh] is clearly likelier now ([GlideRules.LIVE_SWITCH]); a
     *   word shown before any fitted (a beginning) gives way at once, and one whose first keys the path
     *   has spelt counts as that while the path still spells it ("today" on d stays over "types" on s,
     *   which fits the path no better);
     * - and a word this glide showed and replaced does not come back ("with work with"), unless as the
     *   word lifting now would type (the first case).
     * A live completion ([completion]) is measured as the whole word it completes, [completes].
     */
    private fun settle(fresh: String?, d: Decode, lift: Boolean, arrived: Boolean, movedOn: Boolean, hold: Boolean, completes: String? = null): String? {
        val cur = current ?: return fresh
        if (fresh == null || fresh == cur) return fresh
        val held = hold && holds(d.time)
        if (lift && !(held && d.early && !arrived)) return fresh
        if (held) return null
        val measured = completes ?: fresh
        val own = d.words.firstOrNull { it.word == measured } ?: d.finishing?.takeIf { it.word == fresh } ?: d.reached.firstOrNull { it.word == fresh }
        val freshScore = own?.score ?: -Float.MAX_VALUE
        val ext = extension(cur, d, freshScore - GlideRules.LIVE_EXTEND, own?.fit ?: -Float.MAX_VALUE)
        if (ext != null) return if (extends(fresh, cur)) fresh else ext
        if (fresh in replaced) return cur
        if (movedOn) return fresh
        val curScore = maxOf(GlideRules.scoreOf(cur, d.words), if (currentSpelt) GlideRules.scoreOf(cur, d.reached) else -Float.MAX_VALUE)
        return if (curScore > freshScore - GlideRules.LIVE_SWITCH) cur else fresh
    }

    /** Whether, at [time] ([Decode.time]), the word shown has been up less than [GlideRules.LIVE_MIN_SHOW_MS]. */
    private fun holds(time: Long): Boolean = time != NO_TIME && shownAt != NO_TIME && time - shownAt < GlideRules.LIVE_MIN_SHOW_MS

    /**
     * The likeliest common whole word of [d] longer than [shown] that begins with it, fitting the path at
     * least as well as [fit] (the new word's) and scoring at least [atLeast]: never a beginning, so
     * "hell" waits for the path to near o before "hello", and "work" gives way to "world", not to
     * "working", on the way from l to d.
     */
    private fun extension(shown: String, d: Decode, atLeast: Float, fit: Float): String? {
        var pick: String? = null
        var pickScore = atLeast
        for (c in d.words) {
            if (!c.common || c.fit < fit || c.score < pickScore) continue
            if (!extends(c.word, shown) || c.word in replaced) continue
            pick = c.word
            pickScore = c.score
        }
        return pick
    }

    /** [next] for a whole-word decode alone (best first), without word beginnings. */
    fun next(candidates: List<GestureDecoder.Candidate>): String? = next(Decode(candidates, emptyList(), emptyList()))

    /**
     * One live decode: the whole [words] the path so far fits, best first (the first is what lifting now
     * would type), the word beginnings it is on its way to ([GestureDecoder.decodeOpen]): [between]
     * keys, and [onKeys] when the path may be read as heading on from the key it is on; and while the
     * path is short ([early], [EARLY_KEYS]), the [short] common words it has spelt from its start
     * ([GestureDecoder.prefixWords]). [time] is when the update ran ([clock], ms; [NO_TIME] when
     * unknown), [finishing] the beginning the path is on its last stretch to ([onLastStretch]: the
     * likeliest of [between], else a common one fitting as a finished glide fits its word), [atKey] the
     * letter of the key the path ends nearest ([NO_KEY] when unknown), [keyRun] the index of the path's
     * first point in that key since it last came into it (-1 when unknown), [cameFrom] the letter of the
     * key the path was in just before ([NO_KEY] when unknown or the path has not left its first key),
     * [sinceCameFrom] how long before the path's newest point it came into that key (ms, from the samples'
     * times; [NO_TIME] when unknown), [reached] the word beginnings the
     * path has spelt to their last key, decoded as finished glides (best first, each named by its
     * commonest word: "would" for w-o, "work" for w-o-r), and [length] how long the path is, in key
     * widths (NaN when unknown). [down] is the stroke's first sample time ([NO_TIME] when unknown); while
     * the path is no longer than [SPELLING_KEYS], [spelling] are the common short words it has spelt from
     * its start ([short] the same while [early]) and [keys] the keys it has passed ([speltKeys], up to one
     * more than [GlideRules.LIVE_LITERAL_MAX]), for the cadence's first word. [completions] are the
     * common words that go on from the likeliest whole words by at most [GlideRules.LIVE_COMPLETE_LETTERS]
     * letters and are [GlideRules.LIVE_COMPLETE_PRIOR] commoner ([completionsOf]; [Candidate.prior] their
     * prior, score and fit unused), for the live completion; none while [early].
     */
    class Decode(
        val words: List<GestureDecoder.Candidate>,
        val between: List<GestureDecoder.Candidate>,
        val onKeys: List<GestureDecoder.Candidate>,
        val short: List<GestureDecoder.Candidate> = emptyList(),
        val time: Long = NO_TIME,
        val early: Boolean = false,
        val finishing: GestureDecoder.Candidate? = null,
        val atKey: Char = NO_KEY,
        val reached: List<GestureDecoder.Candidate> = emptyList(),
        val length: Float = Float.NaN,
        val keyRun: Int = -1,
        val cameFrom: Char = NO_KEY,
        val sinceCameFrom: Long = NO_TIME,
        val down: Long = NO_TIME,
        val keys: String = "",
        val spelling: List<GestureDecoder.Candidate> = emptyList(),
        val completions: List<GestureDecoder.Candidate> = emptyList(),
        val keyAt: Long = NO_TIME,
    )

    companion object {
        /** Candidates the whole-word live decode keeps, enough for [GlideRules.liveGuess] to pass over rare words. */
        const val WORDS = 12

        /** Letters a rare steady word needs to keep the strip over a word beginning ([next]). */
        const val STANDS_LENGTH = 4

        /** How far (key widths) from the line into a word's last key a path may be to be on its way there ([onLastStretch]). */
        const val LAST_STRETCH = 0.5f

        /** Word beginnings kept per live decode. */
        const val BEGINNINGS = 4

        /**
         * How long a path (key widths) may be for its short words and keys to be decoded ([Decode.spelling],
         * [Decode.keys]) for the cadence's first word, due [GlideRules.LIVE_FIRST_MS] after the touch-down:
         * w-o-r-l-d glided at 10 ms an event is 6.7 key widths long at its first update.
         */
        const val SPELLING_KEYS = 8f

        /** How near (key widths across, rows down) a key's centre the path passes to have passed it ([speltKeys]). */
        const val SPELT_RADIUS = 0.45f

        /**
         * How many letters the word on the strip needs for the word a lift would type that completes it to
         * show at once ([strip]): "hello" 17 ms after "hell" on Gboard (r21c light), but "hey" 87 and 137
         * ms after "he" (r21c, r20c light); a two-letter word on the strip is nearly always the glided
         * word's start, and keeps its turn.
         */
        const val COMPLETES_FROM = 3

        /**
         * The frame (ms) the strip takes to draw a live word handed over ([drawn]): [GlideRules.LIVE_LIFT_GAP_MS]
         * is [GlideRules.LIVE_MIN_SHOW_MS] and this 60 Hz frame.
         */
        const val STRIP_FRAME_MS = GlideRules.LIVE_LIFT_GAP_MS - GlideRules.LIVE_MIN_SHOW_MS

        /** [reset]'s default: every word may show. */
        private val NOTHING_HIDDEN: (String) -> Boolean = { false }

        /**
         * How long a path (key widths) is early, when the short word it has spelt may show ([Decode.short]):
         * w-o-r-l-d from w to past u, h-e-l-l-o from h to e and back towards r.
         */
        const val EARLY_KEYS = 5f

        /** Whole words of a live decode whose completions [decode] looks up ([completionsOf]), at most. */
        const val COMPLETED_WORDS = 3

        /**
         * The live decode of the path [xs], [ys] ([count] points on [keyboard], sampled at [ts] when known):
         * [words] decodes whole words, [beginnings] (null for none) word beginnings ([GlideIndex.beginnings]),
         * [lexicons] (the indexes [words] decodes with; none for no live completion) give the words that
         * complete the likeliest whole words ([Decode.completions]). Off the main thread; each decoder on
         * one thread only.
         */
        fun decode(
            words: GestureDecoder,
            beginnings: GestureDecoder?,
            keyboard: GlideKeyboard,
            xs: FloatArray,
            ys: FloatArray,
            count: Int,
            context: GestureDecoder.Context?,
            time: Long = clock(),
            ts: LongArray? = null,
            lexicons: List<GlideIndex> = emptyList(),
        ): Decode {
            val w = words.decode(keyboard, xs, ys, count, context, max = WORDS, margin = GlideRules.LIVE_DECODE_MARGIN)
            var length = 0f
            for (i in 1 until count) length += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            val down = if (ts != null && ts.size >= count && count > 0) ts[0] else NO_TIME
            if (beginnings == null) return Decode(w, emptyList(), emptyList(), time = time, length = length / keyboard.keyWidth, down = down)
            val between = beginnings.decodeOpen(keyboard, xs, ys, count, context, atKeys = false, max = BEGINNINGS)
            val onKeys = if (GlideRules.openAtKeys(w)) beginnings.decodeOpen(keyboard, xs, ys, count, context, atKeys = true, max = BEGINNINGS) else emptyList()
            // The word the path heads for, when it is on that word's last stretch: the likeliest beginning,
            // else a common one fitting as a finished glide fits its word ("hey" from e past r and t towards
            // y, where "help" leads but the path is not on its way from l to p; GlideLiveGuess.finishing).
            val head = between.firstOrNull()?.takeIf { it.score >= (onKeys.firstOrNull()?.score ?: -Float.MAX_VALUE) }
            val finishing = head?.let { h ->
                between.firstOrNull {
                    (it === h || it.common && it.fit >= -GlideRules.LIVE_GOOD_FIT) && onLastStretch(it.word, keyboard, xs, ys, count)
                }
            }
            val early = length <= keyboard.keyWidth * EARLY_KEYS
            val spelling = if (length <= keyboard.keyWidth * SPELLING_KEYS) {
                words.prefixWords(keyboard, xs, ys, count, context, max = BEGINNINGS, minPrior = GlideRules.EARLY_MIN_PRIOR)
            } else emptyList()
            val short = if (early) spelling else emptyList()
            val keys = if (length <= keyboard.keyWidth * SPELLING_KEYS) speltKeys(keyboard, xs, ys, count, GlideRules.LIVE_LITERAL_MAX + 1) else ""
            val key = if (count > 0) keyboard.nearestKey(xs[count - 1], ys[count - 1]) else -1
            val atKey = if (key >= 0) keyboard.chars[key] else NO_KEY
            // Walking back over the points in this key: where the path came into it, the key it came from
            // and when it came into that one.
            var run = -1
            var from = -1
            var sinceFrom = NO_TIME
            if (key >= 0) {
                var i = count - 2
                while (i >= 0 && keyboard.nearestKey(xs[i], ys[i]) == key) i--
                run = i + 1
                if (i >= 0) {
                    from = keyboard.nearestKey(xs[i], ys[i])
                    var j = i - 1
                    while (j >= 0 && keyboard.nearestKey(xs[j], ys[j]) == from) j--
                    if (ts != null && ts.size >= count) sinceFrom = ts[count - 1] - ts[j + 1]
                }
            }
            val cameFrom = if (from >= 0) keyboard.chars[from] else NO_KEY
            // The beginnings the path has spelt to their last key, decoded as finished glides.
            val reached = beginnings.decode(keyboard, xs, ys, count, context, max = BEGINNINGS)
            val completions = if (early || lexicons.isEmpty()) emptyList() else completionsOf(lexicons, w)
            val keyAt = if (run >= 0 && ts != null && ts.size >= count) ts[run] else NO_TIME
            return Decode(w, between, onKeys, short, time, early, finishing, atKey, reached, length / keyboard.keyWidth, run, cameFrom, sinceFrom, down, keys, spelling, completions, keyAt)
        }

        /**
         * The common words of [lexicons] that go on from one of the first [COMPLETED_WORDS] common whole
         * words of [words] (small letters only, fitting the path as a finished glide fits its word,
         * [GlideRules.LIVE_GOOD_FIT], ending in a double letter: [endsDoubled]) by one to [GlideRules.LIVE_COMPLETE_LETTERS] letters, in small
         * letters, with a prior [GlideRules.LIVE_COMPLETE_PRIOR] or more above that word's: "hello" for its
         * 4-letter beginning on h-e-l. Each once, with its best prior ([GestureDecoder.Candidate.prior]).
         * A word's lookup walks only the buckets of its first key down to that prior (most common first),
         * a few dozen words.
         */
        fun completionsOf(lexicons: List<GlideIndex>, words: List<GestureDecoder.Candidate>): List<GestureDecoder.Candidate> {
            var out: ArrayList<GestureDecoder.Candidate>? = null
            var scratch: IntArray? = null
            var looked = 0
            for (w in words) {
                if (looked >= COMPLETED_WORDS) break
                if (!w.common || w.fit < -GlideRules.LIVE_GOOD_FIT || !endsDoubled(w.word) || !w.word.all { it.isLowerCase() }) continue
                looked++
                val minPrior = w.prior + GlideRules.LIVE_COMPLETE_PRIOR
                val maxLength = w.word.length + GlideRules.LIVE_COMPLETE_LETTERS
                for (index in lexicons) {
                    val keys = scratch ?: IntArray(COMPLETE_KEYS).also { scratch = it }
                    if (index.keysOf(w.word, keys) < 1) continue
                    val kk = index.keyCount
                    val row = keys[0] * kk
                    for (last in 0 until kk) {
                        for (b in index.bucketStart[row + last] until index.bucketStart[row + last + 1]) {
                            val id = index.bucketWords[b]
                            // Most common first within a bucket: the rest are rarer still.
                            if (index.prior[id] < minPrior) break
                            if (!index.common[id]) continue
                            val c = index.words[id]
                            if (c.length <= w.word.length || c.length > maxLength || !c.startsWith(w.word) || !c.all { it.isLowerCase() }) continue
                            val list = out ?: ArrayList<GestureDecoder.Candidate>(2).also { out = it }
                            val have = list.indexOfFirst { it.word == c }
                            val p = index.prior[id]
                            if (have < 0) list.add(GestureDecoder.Candidate(c, p, prior = p, fit = 0f, common = true))
                            else if (p > list[have].prior) list[have] = GestureDecoder.Candidate(c, p, prior = p, fit = 0f, common = true)
                        }
                    }
                }
            }
            return out ?: emptyList()
        }

        /**
         * Whether [word] ends in a double letter, which a glide draws as a rest on its key (rec_glide's l-l
         * rest in hello): the path fits it no better than its twin with one letter ("heel", "he'll" on
         * h-e-l), and the finger resting there is spelling the double letter on its way on. Only such a
         * word has a live completion ([completion]).
         */
        fun endsDoubled(word: String): Boolean = word.length >= 2 && word[word.length - 1] == word[word.length - 2]

        /** Room for a live word's keys in [completionsOf] (GlideIndex's longest). */
        private const val COMPLETE_KEYS = 32

        /**
         * The keys the path [xs], [ys] ([count] points) has passed, in order, at most [max], small letters:
         * the key it went down on, then each key whose centre it came within [SPELT_RADIUS] of (key widths
         * across, rows down, as the decoder measures; between samples too) and has gone on from, by where
         * it came nearest. h-g on the way from h to e ("hg", Gboard's first live word for hello).
         */
        fun speltKeys(keyboard: GlideKeyboard, xs: FloatArray, ys: FloatArray, count: Int, max: Int): String {
            if (count < 2 || max < 1) return ""
            val n = keyboard.size
            val kw = keyboard.keyWidth
            val rh = keyboard.rowHeight
            val near = FloatArray(n) { Float.MAX_VALUE }
            val at = FloatArray(n)
            for (i in 0 until count - 1) {
                val ax = xs[i] / kw
                val ay = ys[i] / rh
                val dx = xs[i + 1] / kw - ax
                val dy = ys[i + 1] / rh - ay
                val len2 = dx * dx + dy * dy
                for (k in 0 until n) {
                    val cx = keyboard.centerX[k] / kw - ax
                    val cy = keyboard.centerY[k] / rh - ay
                    val t = if (len2 > 0f) ((cx * dx + cy * dy) / len2).coerceIn(0f, 1f) else 0f
                    val px = dx * t - cx
                    val py = dy * t - cy
                    val d2 = px * px + py * py
                    if (d2 < near[k]) {
                        near[k] = d2
                        at[k] = i + t
                    }
                }
            }
            val start = keyboard.nearestKey(xs[0], ys[0])
            if (start < 0) return ""
            val end = (count - 1).toFloat()
            val r2 = SPELT_RADIUS * SPELT_RADIUS
            // The keys passed, by where the path came nearest them (insertion order: a handful at most).
            val picked = IntArray(n)
            var m = 0
            for (k in 0 until n) {
                if (k == start || near[k] > r2 || at[k] >= end) continue
                var j = m++
                while (j > 0 && at[picked[j - 1]] > at[k]) {
                    picked[j] = picked[j - 1]
                    j--
                }
                picked[j] = k
            }
            val out = StringBuilder(minOf(max, m + 1))
            out.append(keyboard.chars[start].lowercaseChar())
            for (j in 0 until m) {
                if (out.length >= max) break
                out.append(keyboard.chars[picked[j]].lowercaseChar())
            }
            return out.toString()
        }

        /** Whether [word] is longer than [shown] and begins with it ("hey" and "hello" after "he"). */
        private fun extends(word: String, shown: String): Boolean =
            word.length > shown.length && word.startsWith(shown, ignoreCase = true)

        /** The last letter of [word] on a key, lowercase ([NO_KEY] for none). */
        private fun lastLetter(word: String): Char {
            for (i in word.indices.reversed()) {
                val ch = word[i]
                if (ch != '\'' && ch != '’' && ch != '-') return ch.lowercaseChar()
            }
            return NO_KEY
        }

        /**
         * Whether the path [xs], [ys] ([count] points) is on its way from the second-to-last key of [word]
         * to its last: it has left that key (within [GestureDecoder.AT_KEY] of its centre) along the line
         * to the last one, all its points since within [LAST_STRETCH] of that line, and is not yet within
         * [GestureDecoder.AT_KEY] of the last key. [GestureDecoder.decodeOpen] labels w-o-r-l and
         * w-o-r-l-d both "world": from l towards d the path is finishing the word, from r towards l not.
         */
        fun onLastStretch(word: String, keyboard: GlideKeyboard, xs: FloatArray, ys: FloatArray, count: Int): Boolean {
            var a = -1
            var b = -1
            for (ch in word) {
                if (ch == '\'' || ch == '’' || ch == '-') continue
                val k = keyboard.indexOf(ch.lowercaseChar())
                if (k < 0) return false
                if (k != b) {
                    a = b
                    b = k
                }
            }
            if (a < 0 || count < 1) return false
            // In key widths across and rows down, as the decoder measures.
            val kw = keyboard.keyWidth
            val rh = keyboard.rowHeight
            val ax = keyboard.centerX[a] / kw
            val ay = keyboard.centerY[a] / rh
            val sx = keyboard.centerX[b] / kw - ax
            val sy = keyboard.centerY[b] / rh - ay
            val len = hypot(sx, sy)
            for (i in count - 1 downTo 0) {
                val px = xs[i] / kw - ax
                val py = ys[i] / rh - ay
                val along = (px * sx + py * sy) / len
                if (i == count - 1 && (along < GestureDecoder.AT_KEY || len - along < GestureDecoder.AT_KEY)) return false
                if (hypot(px, py) <= GestureDecoder.AT_KEY) return true
                if (abs(px * sy - py * sx) / len > LAST_STRETCH || along < 0f) return false
            }
            return false
        }

        /**
         * About how long after the glide's first update its first live word reaches the strip:
         * GlideLiveOnset holds it through the trail's empty frames ([TrailPoints.RECOGNITION_EMPTY_MS])
         * and the frame the ribbon first draws in, and shows it in the next (r10: the ribbon 33 ms after
         * recognition at 60 Hz, the word a frame later). The first word's [GlideRules.LIVE_MIN_SHOW_MS]
         * count from then, so it is on screen that long, as Gboard's is.
         */
        const val ONSET_MS = TrailPoints.RECOGNITION_EMPTY_MS + 17L

        /** [Decode.atKey] unknown. */
        const val NO_KEY = '\u0000'

        /** [Decode.time] unknown: the update shows without regard to [GlideRules.LIVE_MIN_SHOW_MS]. */
        const val NO_TIME = Long.MIN_VALUE

        /** Now on a monotonic clock, ms (System.nanoTime is CLOCK_MONOTONIC on Android, as SystemClock.uptimeMillis). */
        fun clock(): Long = System.nanoTime() / 1_000_000L
    }

    /** The live word the whole-word decode gives, with what earlier updates told. */
    private fun wholeWord(candidates: List<GestureDecoder.Candidate>): String? {
        val best = candidates.firstOrNull()
        if (best == null) {
            lastBest = null
            steady = false
            return null
        }
        steady = best.word == lastBest && best.fit >= lastFit - GlideRules.LIVE_STEADY_DROP && GlideRules.steadyShows(candidates)
        lastBest = best.word
        lastFit = best.fit
        return if (steady) {
            GlideRules.plainTwin(best.word, candidates) ?: best.word
        } else {
            GlideRules.liveGuess(candidates, if (shown) GlideRules.LIVE_MIN_FIT else GlideRules.LIVE_FIRST_MIN_FIT)
        }
    }
}
