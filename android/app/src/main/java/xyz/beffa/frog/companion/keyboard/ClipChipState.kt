package xyz.beffa.frog.companion.keyboard

import android.content.SharedPreferences
import java.security.MessageDigest

/**
 * The bar's centred chip, Gboard's "suggested paste", and its Undo, built to what Gboard does in the
 * r04 to r06 captures:
 * - A copy is on offer for [CHIP_MS] from the first copy of its text ([CopyAnchors]): Gboard's dark r06
 *   run offered "Call Anna back" in fields opened up to 311 s after its first copy and showed its toolbar
 *   from the field opened at 314 s, although the same text had been copied again 6 s, 187 s and 192 s
 *   after the first. A copy made once that lifetime is over starts a new offer.
 * - The lifetime is judged when a field opens ([onFieldStart]): a chip on screen stays for the rest of
 *   its field (r06's capslock field opened 311 s after the copy and still showed it at 313.7 s).
 * - Every new field offers it again while it is that young, also after words were committed in earlier
 *   fields: r06 committed words in glide_hello_world, then showed the copy at the start of rec_typing,
 *   rec_accent_cursor, rec_glide and rec_delete_hold.
 * - The first word committed with a separator hides it for the rest of that field only
 *   ([onWordCommitted]): the sentence scene shows the toolbar after "i think its fine. ". A restart of
 *   the same field keeps it hidden; a field closed and opened again is a new one ([onFieldStart]).
 * - A character, a cursor move ("é" and a drag in rec_accent_cursor), a delete, a whole held delete
 *   (rec_delete_hold: 4 s, the chip throughout) and the clipboard panel keep it. The strip shows it only
 *   while idle: words (typed, glided or predicted) and an Undo chip come first ([StripModeRules]).
 * - It ends for good with a paste through the chip, a delete's Undo used in its place, the clip's
 *   deletion from history, a newer copy (from either side), its lifetime running out, clipboard history
 *   turned off, an emptied clipboard and, for the debug build's demo Mac clip, the demo ending
 *   ([onDemoEnded]). A real end is recorded ([ended]): a paste, a delete's Undo used in its place, a
 *   deletion, its lifetime, history turned off, a newer clip from the Mac. A newer phone copy and an
 *   emptied clipboard are not: the copy is no longer on the clipboard.
 * - The same copy told again changes nothing ([onLocalCopy]): Android 12 and later notify clipboard
 *   listeners twice for one text copy, when it is set and again once the system has classified its
 *   text (ClipboardService.applyClassificationAndSendBroadcastLocked).
 * - A copy made while another keyboard was in use is offered when a field opens, from when it was
 *   copied, or from the first copy of its text when Frog saw that one ([onSystemClip]).
 * - A clip from the Mac (a Frog extra) follows the same rules and lifetime.
 * After a paste the chip turns into an Undo chip for [UNDO_CHIP_MS]; after a swipe across Delete the strip
 * shows the text it took instead, which a tap puts back ([deleteUndo], [Strip.ChipKind.RESTORE]). Pure
 * (the caller passes the clocks: SystemClock.elapsedRealtime() for `now`, System.currentTimeMillis() for
 * `wallNow`), so the rules are tested on the JVM; the service only maps the result onto the strip.
 */
class ClipChipState {
    /**
     * What the chip offers. [at] is when its offer started (the first copy of its text, [CopyAnchors]) and
     * [copied] when this copy was made or arrived, both on the caller's clock. [key] says which system clip
     * a phone copy is (null when unknown); a [sensitive] clip is masked everywhere. A [demo] clip is the
     * debug build's pretend Mac clip ([onDemoEnded]).
     */
    data class Recent(
        val text: String,
        val at: Long,
        val fromMac: Boolean = false,
        val undo: Boolean = false,
        val key: ClipKey? = null,
        val sensitive: Boolean = false,
        val demo: Boolean = false,
        val copied: Long = at,
    )

    /**
     * One copy on the system clipboard: when it was copied (ClipDescription.getTimestamp, [UNKNOWN] when
     * it could not be read) and a hash of its text, so the same copy read again is known, and a new copy
     * of the same text is not.
     */
    data class ClipKey(val copiedAt: Long, val textHash: Int) {
        /**
         * The same copy: the same text hash and the same stamp. Only a stamp that could not be read
         * ([UNKNOWN]) matches any stamp of the same text, so a copy whose stamp is unknown still counts
         * as pasted or ended once it was.
         */
        fun sameCopy(other: ClipKey): Boolean =
            textHash == other.textHash && (copiedAt == other.copiedAt || copiedAt == UNKNOWN || other.copiedAt == UNKNOWN)

        /** "copiedAt:textHash", as [decode] reads it. */
        fun encode(): String = "$copiedAt:$textHash"

        companion object {
            const val UNKNOWN = -1L

            fun of(copiedAt: Long, text: String) = ClipKey(copiedAt, text.hashCode())

            /** The key [encode] wrote, or null for anything else. */
            fun decode(raw: String): ClipKey? {
                val sep = raw.indexOf(':')
                if (sep <= 0) return null
                val at = raw.substring(0, sep).toLongOrNull() ?: return null
                val hash = raw.substring(sep + 1).toIntOrNull() ?: return null
                return ClipKey(at, hash)
            }
        }
    }

    /** What a tap on the chip has to do in the editor. */
    sealed interface Tap {
        /** Commit [text] at the cursor; the chip is now an Undo chip. */
        data class Paste(val text: String) : Tap
        /** Take back [text] if it still sits right before the cursor ([undoLength]); the chip is gone. */
        data class Undo(val text: String) : Tap
        /** Put back [text], which a run of deletes removed, at the cursor; the chip is gone. */
        data class Restore(val text: String) : Tap
    }

    var recent: Recent? = null
        private set

    /**
     * The last system clip whose offer really ended (pasted, expired, deleted, history turned off, a newer
     * clip from the Mac): a field opening later does not offer it again ([onSystemClip]). A copy pushed
     * out by a newer phone copy, or gone with an emptied clipboard, is not recorded: it is no longer there
     * to offer. Kept through [endedStore] when its stamp is known, so a restarted keyboard does not offer it
     * again either; it never names a copy whose offer still runs ([onLocalCopy]).
     */
    var ended: ClipKey? = null
        private set(value) {
            if (field == value) return
            field = value
            log?.invoke("ended set ${value?.encode()}")
            if (value != null && value.copiedAt != ClipKey.UNKNOWN) runCatching { endedStore?.write(value.encode()) }
        }

    /**
     * Where [ended] is kept between runs of the keyboard ([PrefsCopyAnchorStore] with
     * [PrefsCopyAnchorStore.ENDED_KEY]); setting it reads back the one kept when none ended in this run.
     */
    var endedStore: CopyAnchors.Store? = null
        set(value) {
            field = value
            if (ended == null) {
                val kept = runCatching { value?.read() }.getOrNull()?.let(ClipKey::decode)
                log?.invoke("ended read ${kept?.encode()}")
                kept?.let { ended = it }
            }
        }

    /**
     * Where the transitions are told, for a debug build's log (the service sets it only there): stamps,
     * text hashes and reasons, never a clip's text. Null in release builds and tests.
     */
    var log: ((String) -> Unit)? = null

    /** The stamp of the last system clip [onSystemClip] looked at. */
    private var seen = ClipKey.UNKNOWN

    /**
     * A word was committed in this field: the clip on offer stays alive ([recent]) but is not shown or
     * pasted here; the next new field offers it again ([onFieldStart]), and any new offer clears it.
     */
    var endedInField = false
        private set

    /** When each recent text was first copied, so a copy of the same text does not start its offer again. */
    val anchors = CopyAnchors()

    /** The field opened last ([onFieldStart]), and whether it closed since ([onFieldClosed]). */
    private var lastField: FieldKey? = null
    private var fieldClosed = true

    /**
     * When this keyboard's process started, on the caller's clock (Process.getStartElapsedRealtime()): a
     * Mac clip that arrived before it is not offered from the stored history ([mayOffer]), which a
     * restarted keyboard reads again. 0 (boot) until the caller sets it. Phone copies have no such rule.
     */
    var processStart = 0L

    /**
     * The phone copy the debug build's demo Mac clip stands in front of: the demo is not a real newer
     * clip, so the copy is offered again when the demo ends ([onDemoEnded]), as Gboard (no Mac) still
     * offers it there.
     */
    private var behindDemo: Recent? = null

    /** Undo for the text a bulk delete removed; it hides the clip on offer while it shows. */
    val deleteUndo = DeleteUndo()

    /**
     * The clip chip still alive at [now] (shown or hidden in this field). A paste's Undo goes after
     * [UNDO_CHIP_MS]; a clip's own lifetime is judged only when a field opens ([onFieldStart]).
     */
    fun current(now: Long): Recent? {
        val r = recent ?: return null
        if (r.undo && now - r.at >= UNDO_CHIP_MS) {
            drop("undo over", record = false)
            return null
        }
        return r
    }

    /** The clip on offer in this field at [now]: [current], unless a word committed here hid it (an Undo always shows). */
    fun offered(now: Long): Recent? = current(now)?.takeUnless { endedInField && !it.undo }

    /** Whether a copy made [age] ms ago is young enough to be offered when a field opens. */
    fun young(age: Long?): Boolean = age != null && age in 0L until CHIP_MS

    /**
     * Whether a Mac clip from the stored history, [age] ms old, may still be offered at [now]: [young], and
     * it arrived after this process started, so a restarted keyboard reading the history again does not
     * offer it a second time.
     */
    fun mayOffer(age: Long?, now: Long): Boolean = young(age) && age!! < now - processStart

    /** Milliseconds until the chip changes by itself: a paste's Undo goes, or a delete's Undo shows up or goes. */
    fun msUntilChange(now: Long): Long? {
        val undo = current(now)?.takeIf { it.undo }?.let { (UNDO_CHIP_MS - (now - it.at)).coerceAtLeast(50L) }
        val deletes = deleteUndo.msUntilChange(now)
        return if (undo == null) deletes else if (deletes == null) undo else minOf(undo, deletes)
    }

    /**
     * The strip's chip at [now]. The text a swipe across Delete took ([Strip.ChipKind.RESTORE], whole: the
     * strip cuts its line) takes the slot while it shows; the clip on offer waits behind it and comes
     * back when it goes unused. A clip hidden in this field by a committed word ([endedInField]) gives no
     * chip. In password fields, and for a clip the app marked sensitive, the clip is masked, one dot per
     * character, so the strip never holds the secret (a paste's Undo chip shows no text).
     *
     * While a finger is [deleteSwiping], the strip is idle as Gboard's is until the lift: the clip on
     * offer even where a committed word hid it (rec_undo_chip: 'Call Anna b…' after 'you '), never the
     * text an earlier swipe took.
     */
    fun chip(
        now: Long,
        password: Boolean,
        selStart: Int = DeleteUndo.UNCHECKED,
        selEnd: Int = DeleteUndo.UNCHECKED,
        deleteSwiping: Boolean = false,
    ): Strip.Chip? {
        if (deleteSwiping) return current(now)?.let { clipChip(it, password) }
        deleteUndo.text(now)?.let {
            // The cursor went elsewhere since the deletes: the text is not offered back (Gboard drops it
            // too). The editor's own echoes of the deletes, due in just after the lift, do not count.
            if (deleteUndo.stillAt(selStart, selEnd) || deleteUndo.echoing(now)) return Strip.Chip(it, Strip.ChipKind.RESTORE)
            deleteUndo.end()
        }
        return offered(now)?.let { clipChip(it, password) }
    }

    /** The chip for [r]: masked in a password field or when the app marked it sensitive, cut to [PREVIEW_CHARS]. */
    private fun clipChip(r: Recent, password: Boolean): Strip.Chip =
        if ((password || r.sensitive) && !r.undo) {
            Strip.Chip(MASK.repeat(r.text.length.coerceIn(1, MAX_MASK)), kindOf(r), masked = true)
        } else {
            Strip.Chip(r.text.take(PREVIEW_CHARS), kindOf(r))
        }

    /**
     * A copy made on the phone at [now] ([wallNow] on the wall clock), stamped [copiedAt] by the clipboard
     * ([ClipKey.UNKNOWN] when not known). Any copy replaces the older phone clip on offer; Mac clips and
     * the Undo chip are not about the phone's clipboard and stay. The new copy is offered only when it has
     * text and clipboard history is on, also in a field where a word hid the older one; its offer runs
     * from the first copy of the same text while that is young ([CopyAnchors.copied]). The same copy told
     * again (the same [copiedAt] and text hash as the copy on offer or the last ended one) changes
     * nothing: Android 12 and later notify a text copy twice, and the second notice once dropped the
     * offer, recorded the copy still on the clipboard as [ended] and offered it again, so a restarted
     * keyboard, reading that record back, never offered it.
     */
    fun onLocalCopy(text: String?, historyOn: Boolean, now: Long, copiedAt: Long = ClipKey.UNKNOWN, wallNow: Long = now) {
        log?.invoke("local copy $copiedAt:${text?.hashCode()} history=$historyOn")
        // The same copy told again (Android 12+ tells a text copy twice): no drop, no new anchor or offer.
        if (repeats(text, copiedAt)) {
            log?.invoke("local copy repeated: no change")
            return
        }
        // Pushed out by this newer copy: the old one is off the clipboard, so its end is not recorded.
        if (recent?.let { !it.fromMac && !it.undo } == true) drop("pushed out", record = false)
        if (text.isNullOrBlank() || !historyOn) return
        val first = anchors.copied(text, wallNow)
        offer(Recent(text, now - (wallNow - first), key = ClipKey.of(copiedAt, text), copied = now))
    }

    /**
     * Whether the copy stamped [copiedAt] with [text] (null: not readable, a sensitive clip) is the phone
     * copy on offer or the last one whose offer ended, told again: the same stamp and the same text hash.
     * A copy whose stamp could not be read is always a new one.
     */
    private fun repeats(text: String?, copiedAt: Long): Boolean {
        if (copiedAt == ClipKey.UNKNOWN) return false
        val hash = text?.hashCode()
        fun same(k: ClipKey?) = k != null && k.copiedAt == copiedAt && (hash == null || k.textHash == hash)
        return same(recent?.takeUnless { it.fromMac }?.key) || same(ended)
    }

    /**
     * The clip on the system clipboard when a field opens at [now] ([wallNow] on the wall clock): [text],
     * copied [age] ms ago ([ageOf]) and stamped [copiedAt] by the clipboard. Gboard offers a copy made while
     * another keyboard was in use too. Its offer runs from when it was copied, or from the first copy of
     * its text that Frog saw while that is young ([CopyAnchors.found]); it is not offered once that is
     * [CHIP_MS] old, when its offer already [ended], when Frog already offers it or something newer, or
     * with clipboard history off. A [sensitive] clip is offered masked. True when it is now on offer.
     */
    fun onSystemClip(
        text: String?,
        copiedAt: Long,
        age: Long?,
        sensitive: Boolean,
        historyOn: Boolean,
        now: Long,
        wallNow: Long = now,
    ): Boolean {
        if (!historyOn) return false
        // Read once: a copy passed over now (too old, or older than the offer) stays passed over.
        seen = copiedAt
        val offered = systemClip(text, copiedAt, age, sensitive, now, wallNow)
        log?.invoke("system clip $copiedAt:${text?.hashCode()} age=$age: $offered")
        return offered == "offered"
    }

    /** [onSystemClip]'s decision: "offered", or why not. */
    private fun systemClip(text: String?, copiedAt: Long, age: Long?, sensitive: Boolean, now: Long, wallNow: Long): String {
        if (text.isNullOrBlank()) return "no text"
        if (age == null || !young(age)) return "too old"
        val key = ClipKey.of(copiedAt, text)
        // The same stamp and the same text: this very copy's offer ended (a restart reads it back).
        if (ended?.sameCopy(key) == true) return "ended"
        val copied = now - age
        val at = now - (wallNow - anchors.found(text, wallNow - age))
        // An identical copy before this one started the offer, and it is over.
        if (now - at >= CHIP_MS) return "offer over"
        current(now)?.let { r ->
            // Never a second offer of the same copy, and never over a paste's Undo or a newer clip.
            if (r.undo) return "undo"
            if (r.key?.sameCopy(key) == true) return "on offer"
            if (r.copied >= copied) return "older"
        }
        offer(Recent(text, at, key = key, sensitive = sensitive, copied = copied))
        return "offered"
    }

    /**
     * Whether the copy stamped [copiedAt] was already read in this run of the keyboard ([onSystemClip]) or
     * is on offer, so the clip itself need not be read for it. A copy whose offer [ended] is not known by
     * its stamp alone: it is matched by its stamp and its text hash once read ([onSystemClip]), so a stamp
     * kept from an earlier run never hides another copy.
     */
    fun knows(copiedAt: Long): Boolean =
        copiedAt != ClipKey.UNKNOWN && (copiedAt == seen || recent?.key?.copiedAt == copiedAt)

    /**
     * The system clipboard is empty when a field opens (an app cleared it): the phone's copy on offer is
     * gone from it, so its offer ends, and nothing on it was read. The copy is not recorded as [ended]: it
     * is no longer there to offer, and an empty answer can also mean the clipboard could not be read. A
     * Mac clip and a paste's Undo stay.
     */
    fun onClipboardEmpty() {
        behindDemo = null
        seen = ClipKey.UNKNOWN
        if (recent?.let { !it.fromMac && !it.undo } == true) drop("clipboard empty", record = false)
    }

    /**
     * A clip that arrived from the Mac at [at] (may be in the past, for a clip that waited); [demo] for
     * the debug build's pretend Mac ([onDemoEnded]). It takes the place of any clip on offer.
     */
    fun onMacClip(text: String, at: Long, demo: Boolean = false) {
        if (text.isEmpty()) return
        log?.invoke("mac clip demo=$demo")
        val phone = recent?.takeIf { !it.fromMac && !it.undo }
        if (demo && phone != null) {
            // Not ended: the pretend clip only stands in front of it.
            recent = null
            drop("demo in front", record = false)
            offer(Recent(text, at, fromMac = true, demo = true))
            behindDemo = phone
            return
        }
        val keep = if (demo) behindDemo else null
        // A newer clip from the Mac, which Frog also puts on the clipboard: the phone copy's offer is over.
        drop("mac clip", record = true)
        offer(Recent(text, at, fromMac = true, demo = demo))
        behindDemo = keep
    }

    /**
     * The debug build's pretend Mac is off when a field opens at [now]: its clip is no longer on offer, and
     * the phone copy it stood in front of is offered again while it is younger than [CHIP_MS]. A real Mac
     * clip stays.
     */
    fun onDemoEnded(now: Long) {
        if (recent?.demo != true) return
        val behind = behindDemo
        val hidden = endedInField
        drop("demo ended", record = false)
        if (behind == null) return
        if (now - behind.at < lifetime(behind)) {
            offer(behind)
            endedInField = hidden
        } else {
            // Its lifetime ran out behind the demo.
            behind.key?.let { ended = it }
        }
    }

    /**
     * A tap on the chip at [now]: says what to do and moves on (paste → Undo chip, undo → gone, a
     * delete's Undo → the deleted text back, and the clip it stood in for is not offered again).
     */
    fun tap(now: Long, selStart: Int = DeleteUndo.UNCHECKED, selEnd: Int = DeleteUndo.UNCHECKED): Tap? {
        if (deleteUndo.text(now) != null) {
            // Put back only where the deletes left the cursor, never at another spot or over a selection.
            // Right after the lift the swipe's own selection of its words may still be all the keyboard
            // has heard: that is where the cursor is ([DeleteUndo.swipeEcho]).
            if (!deleteUndo.stillAt(selStart, selEnd) && !deleteUndo.swipeEcho(selStart, selEnd, now)) {
                deleteUndo.end()
                return null
            }
            deleteUndo.take(now)?.let {
                if (recent?.undo == false) drop("undo used in its place", record = true)
                return Tap.Restore(it)
            }
        }
        // A paste (or its Undo) is input too: any run of deletes is over.
        deleteUndo.end()
        val r = offered(now) ?: return null
        return if (r.undo) {
            recent = null
            Tap.Undo(r.text)
        } else {
            drop("pasted", record = true)
            onPasted(r.text, now)
            Tap.Paste(r.text)
        }
    }

    /** [text] went in through the chip at [now]: the chip is its Undo ([tap] makes it so). */
    fun onPasted(text: String, now: Long) = offer(Recent(text, now, undo = true))

    /**
     * Clipboard history was turned off: the phone's clip on offer goes with it, as a copy made now would
     * not be offered either ([onLocalCopy]), and no first copy is remembered ([anchors]). A Mac clip and a
     * paste's Undo stay.
     */
    fun onHistoryOff() {
        behindDemo = null
        // It stays on the clipboard: recorded, so turning history on again does not bring it back.
        if (recent?.let { !it.fromMac && !it.undo } == true) drop("history off", record = true)
        anchors.clear()
    }

    /** A clip with [text] was deleted from history. */
    fun onDeleted(text: String?) {
        if (text != null && behindDemo?.text == text) behindDemo = null
        if (text != null && recent?.text == text) drop("deleted", record = true)
    }

    /**
     * Typing or a glide: a run of deletes and a paste's Undo are over. The clip on offer stays: a single
     * character does not end it (Gboard's rec_accent_cursor offers the copy again after an "é" and a
     * cursor move), and the strip offers it again once it is idle.
     */
    fun onInput() {
        if (recent?.undo == true) recent = null
        deleteUndo.end()
    }

    /**
     * A word was committed with a separator (Space, a picked suggestion with its space, punctuation or
     * Enter after it, the next word after a glided one): input like [onInput], and the clip on offer,
     * shown or waiting behind the suggestions, a Mac clip too, is hidden for the rest of this field
     * ([endedInField]): Gboard's sentence scene shows its toolbar (or a password field's number row)
     * after "i think its fine. ", while the next field offers the copy again.
     */
    fun onWordCommitted() {
        onInput()
        if (recent != null) endedInField = true
    }

    /**
     * onStartInputView at [now] for the field [key]. It is the field opened last only when the editor
     * [restarting] it says so, its [FieldKey] matches and it was not closed since ([onFieldClosed]); an
     * activity opened again with the very same field (r06's playground before every scene) is a new
     * field, as it closed in between. See [onNewField].
     */
    fun onFieldStart(restarting: Boolean, key: FieldKey, now: Long) {
        val same = restarting && !fieldClosed && lastField == key
        lastField = key
        fieldClosed = false
        onNewField(now, newField = !same)
        log?.invoke("field start new=${!same} offer=${recent?.let { "${it.key?.encode()} age=${now - it.at}" }} hidden=$endedInField")
    }

    /** The field closed (onFinishInputView, onFinishInput): whatever opens next is a new field. */
    fun onFieldClosed() {
        if (!fieldClosed) log?.invoke("field closed")
        fieldClosed = true
    }

    /**
     * A field opened at [now]: an Undo (of a paste or of deletes) belongs to the old one, and a clip on
     * offer for [CHIP_MS] or longer is over. A [newField] offers a clip a committed word hid again; a
     * restart of the same field keeps it hidden.
     */
    fun onNewField(now: Long, newField: Boolean = true) {
        onInput()
        recent?.let { if (!it.undo && now - it.at >= lifetime(it)) drop("lifetime over", record = true) }
        if (newField) endedInField = false
    }

    /** Something other than a delete happened: a delete's Undo is no longer offered. */
    fun endDeleteRun() = deleteUndo.end()

    /**
     * What tells one editor field from another (EditorInfo's packageName, fieldId, fieldName, inputType
     * and hintText). An input restart is not always the same field: a WebView moves between its form
     * inputs through restartInput, so a restart counts as the same field only when these match too.
     */
    data class FieldKey(
        val packageName: String?,
        val fieldId: Int,
        val fieldName: String?,
        val inputType: Int,
        val hint: String?,
    )

    /** [r] is now on offer, also in this field; anything newer than a demo clip's stand-in replaces that too. */
    private fun offer(r: Recent) {
        log?.invoke("offer ${r.key?.encode()} mac=${r.fromMac} undo=${r.undo} age=${r.copied - r.at}")
        recent = r
        endedInField = false
        behindDemo = null
    }

    /**
     * The offer on the chip ends ([reason]). With [record], the copy is still on the clipboard and a
     * system clip's [ClipKey] is kept so it is not offered again ([ended]); a copy pushed out or gone
     * from the clipboard is not recorded.
     */
    private fun drop(reason: String, record: Boolean) {
        val r = recent
        if (r != null) log?.invoke("drop ${r.key?.encode()} ($reason) record=$record")
        if (record) r?.key?.let { ended = it }
        recent = null
        endedInField = false
        behindDemo = null
    }

    companion object {
        /**
         * How long a copy is on offer, from the first copy of its text: 312 s, inside Gboard's measured
         * bracket. Its dark r06 run still offered the copy in the capslock field, opened about 311 s after
         * the first copy, and showed its toolbar in the symbols field, opened about 314 s after it.
         */
        const val CHIP_MS = 312_000L
        /** A clip from the Mac (a Frog extra) lives as long as a phone copy, under the same rules. */
        const val MAC_CHIP_MS = CHIP_MS
        const val UNDO_CHIP_MS = 8_000L
        const val PREVIEW_CHARS = 160
        const val MASK = "•"
        /** A masked clip shows one dot per character (Gboard: 14 for "Call Anna back"), up to this many. */
        const val MAX_MASK = 24
        /** 2000-01-01 in ms: a clip stamp below it is on the elapsedRealtime clock, not the wall clock. */
        private const val WALL_CLOCK_FLOOR = 946_684_800_000L
        /** A stamp this little ahead of the clock still means "just now" (the clocks are read apart). */
        internal const val CLOCK_SLACK_MS = 2_000L
        private val LINK = Regex("^\\s*(https?://|www\\.)", RegexOption.IGNORE_CASE)

        fun lifetime(r: Recent): Long = when {
            r.undo -> UNDO_CHIP_MS
            r.fromMac -> MAC_CHIP_MS
            else -> CHIP_MS
        }

        fun kindOf(r: Recent): Strip.ChipKind = when {
            r.undo -> Strip.ChipKind.UNDO
            r.fromMac -> Strip.ChipKind.MAC
            LINK.containsMatchIn(r.text.take(64)) -> Strip.ChipKind.LINK
            else -> Strip.ChipKind.CLIP
        }

        /**
         * How long ago a clip stamped [stamp] (ClipDescription.getTimestamp) was copied. Android stamps
         * clips with System.currentTimeMillis() ([wallNow]); a stamp too small for that clock is read on
         * the elapsedRealtime one ([elapsedNow]). Null when there is no stamp or it lies ahead (the clock
         * was changed since), so such a clip is not offered.
         */
        fun ageOf(stamp: Long, wallNow: Long, elapsedNow: Long): Long? {
            if (stamp <= 0L) return null
            val age = if (stamp >= WALL_CLOCK_FLOOR) wallNow - stamp else elapsedNow - stamp
            return when {
                age >= 0L -> age
                age >= -CLOCK_SLACK_MS -> 0L
                else -> null
            }
        }

        /**
         * How many characters an Undo removes: the whole paste while it still sits right before the
         * cursor ([before] is the text before the cursor, as long as the paste), else nothing.
         */
        fun undoLength(pasted: String, before: CharSequence?): Int =
            if (before != null && before.toString() == pasted) pasted.length else 0

        /**
         * Whether a separator typed after [before] (the text before the cursor; only its last character
         * counts) commits a word and so ends the offer ([onWordCommitted]). The service asks this in fields
         * that do not compose words (a password field, a field without suggestions), where no composed
         * word is ever finished.
         */
        fun separatorCommitsWord(before: CharSequence?): Boolean =
            !before.isNullOrEmpty() && TextRules.isWordChar(before[before.length - 1])
    }
}

/**
 * When each recently copied text was first copied, on the wall clock, so the chip's offer runs from that
 * first copy ([ClipChipState.CHIP_MS]): Gboard's r06 run kept offering "Call Anna back" from its first
 * copy through three identical copies made 6 s to 192 s later, two of them while another keyboard was in
 * use, and offered it anew for a copy made after that offer was over.
 *
 * Only copies the keyboard sees being made ([copied]) set an anchor. A copy first found on the clipboard
 * when a field opens ([found]) runs from the anchor of its text when one is young, else from its own
 * stamp, without anchoring it: Gboard's runs say nothing about that case, and anchoring it would tie the
 * offer to copies made while another keyboard was in use rather than to the ones made under this one.
 *
 * Texts are kept as a hash of their text only (never the text), at most [MAX_ENTRIES] of them and none
 * older than [KEEP_MS]; a [Store] keeps them across restarts of the keyboard's process, so a restart does
 * not start an offer again. Pure: the caller passes the wall clock.
 */
class CopyAnchors {
    /** Where the anchors are kept between runs of the keyboard ([PrefsCopyAnchorStore]); null keeps them in memory. */
    interface Store {
        fun read(): String?
        fun write(value: String)
    }

    var store: Store? = null
        set(value) {
            field = value
            loaded = false
        }

    /** Text hash to the wall-clock time of its first copy, oldest first. */
    private val first = LinkedHashMap<String, Long>()
    private var loaded = false

    /** How many texts are anchored. */
    val size: Int get() = first.size

    /**
     * A copy of [text] made now ([wallNow]): when its offer starts. That is the first copy of the same text
     * while it is younger than [ClipChipState.CHIP_MS]; otherwise this copy, which becomes the anchor.
     */
    fun copied(text: String, wallNow: Long): Long {
        load()
        var changed = prune(wallNow)
        val key = keyOf(text)
        val anchor = first[key]
        val result = if (anchor != null && youngAt(anchor, wallNow)) {
            anchor
        } else {
            first.remove(key)
            first[key] = wallNow
            while (first.size > MAX_ENTRIES) first.remove(first.keys.first())
            changed = true
            wallNow
        }
        if (changed) save()
        return result
    }

    /**
     * A copy of [text] found on the clipboard, made at [copiedAt] (wall clock): when its offer starts. The
     * anchor of its text when the copy came within [ClipChipState.CHIP_MS] of it, else [copiedAt]. Nothing
     * is recorded.
     */
    fun found(text: String, copiedAt: Long): Long {
        load()
        val anchor = first[keyOf(text)] ?: return copiedAt
        return if (youngAt(anchor, copiedAt)) anchor else copiedAt
    }

    /** Forgets every anchor (clipboard history cleared). */
    fun clear() {
        load()
        if (first.isEmpty()) return
        first.clear()
        save()
    }

    /** Whether a copy made at [at] is an identical copy within the offer that started at [anchor]. */
    private fun youngAt(anchor: Long, at: Long): Boolean =
        at - anchor in -ClipChipState.CLOCK_SLACK_MS until ClipChipState.CHIP_MS

    /** Drops anchors too old to matter, or ahead of the clock (it was changed since). True when any went. */
    private fun prune(wallNow: Long): Boolean {
        val it = first.values.iterator()
        var changed = false
        while (it.hasNext()) {
            val at = it.next()
            if (wallNow - at >= KEEP_MS || at - wallNow > ClipChipState.CLOCK_SLACK_MS) {
                it.remove()
                changed = true
            }
        }
        return changed
    }

    private fun load() {
        if (loaded) return
        loaded = true
        first.clear()
        val raw = runCatching { store?.read() }.getOrNull() ?: return
        for (entry in raw.split(',')) {
            val sep = entry.indexOf(':')
            if (sep <= 0) continue
            val at = entry.substring(sep + 1).toLongOrNull() ?: continue
            first[entry.substring(0, sep)] = at
        }
        // Oldest first, whatever order they were stored in.
        val sorted = first.entries.sortedBy { it.value }.map { it.key to it.value }
        first.clear()
        for ((k, v) in sorted.takeLast(MAX_ENTRIES)) first[k] = v
    }

    private fun save() {
        val s = store ?: return
        runCatching { s.write(first.entries.joinToString(",") { "${it.key}:${it.value}" }) }
    }

    companion object {
        const val MAX_ENTRIES = 16
        /** Anchors older than two lifetimes can no longer decide anything. */
        const val KEEP_MS = 2 * ClipChipState.CHIP_MS

        /** The first 8 bytes of the text's SHA-256, in hex: enough to tell recent copies apart, never the text. */
        fun keyOf(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val out = StringBuilder(16)
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xff
                out.append(HEX[b ushr 4]).append(HEX[b and 0xf])
            }
            return out.toString()
        }

        private const val HEX = "0123456789abcdef"
    }
}

/**
 * [CopyAnchors] (or, under [ENDED_KEY], [ClipChipState.ended]) kept in the keyboard's preferences, so
 * resetting them forgets them too.
 */
class PrefsCopyAnchorStore(private val prefs: SharedPreferences, private val key: String = KEY) : CopyAnchors.Store {
    override fun read(): String? = prefs.getString(key, null)

    override fun write(value: String) {
        prefs.edit().putString(key, value).apply()
    }

    companion object {
        const val KEY = "clip_offer_anchors"
        const val ENDED_KEY = "clip_offer_ended"
    }
}

/**
 * Gboard's restore after a swipe delete. Consecutive deletes (taps, held repeats, a swipe across the
 * delete key) make one run; any other input ends it ([end]). Only a swipe across Delete offers its text
 * back ([swiped]). Taps never do, however much they took (Gboard's rec_typing: four taps removed "helo",
 * then the next words showed, nothing to restore), and neither does holding Delete (rec_delete_hold: a
 * 4 s hold took 71 characters across several words, then predictions). A run that ended with a swipe
 * shows its whole text on the strip [SWIPE_SETTLE_MS] after the lift, about a frame (Gboard 15.1,
 * rec_undo_chip: 'you' +25 / +5 ms after the lift in r21c, where Frog's, shown in the lift's own frame,
 * came 22 / 17 ms sooner), until [SHOW_MS] after it; one that went on with taps or a hold after its swipe
 * shows it once that key is up ([released]) and the deleting paused for [SETTLE_MS], for [SHOW_MS]. A tap
 * puts the text back at the cursor. A single character is never worth one.
 *
 * The run also keeps where its deletes left the cursor ([cursor]), counted from the first delete's
 * cursor by the deletes alone. From [SETTLE_MS] after the last delete, once the editor's echoes of the
 * deletes are in ([echoing]), a selection anywhere else (a tap in the app, a selection, the app
 * clearing the field, typed text the caller did not report) ends the run, so the text never goes back
 * in the wrong place or over a selection ([stillAt], [onSelection]).
 */
class DeleteUndo {
    private val removed = StringBuilder()
    /** A swipe across Delete took part of the run: its text is offered back. */
    private var bulk = false
    /** The run's latest press was a swipe across Delete: its text shows [SWIPE_SETTLE_MS] after the lift ([settleMs]). */
    private var swipeLast = false
    private var lastAt = 0L
    private var running = false
    /** The Delete key is down: the restore waits for the lift. */
    private var pressed = false
    // The run as it was before the latest delete, for [unrecordLast].
    private var lastLength = 0
    private var bulkBefore = false
    private var swipeLastBefore = false

    /** Where the run's deletes left the cursor; -1 when the first delete's cursor was not known. */
    var cursor = -1
        private set

    /**
     * The latest press of Delete repeated: it was held, not tapped. Read once the key is up, it tells how
     * the strip settles ([DeleteSettle.after]).
     */
    var heldPress = false
        private set

    /**
     * The first character the latest delete took, so the one right after where it left the cursor: a
     * separator there means a held run stopped right after a whole word ([DeleteSettle.after]). Null
     * while no run is tracked.
     */
    var lastDeleted: Char? = null
        private set

    /** True while a run of deletes is being tracked. */
    val active: Boolean get() = running

    /**
     * A press of Delete took [deleted] from just before the cursor at [now]; [held]: one of its repeats,
     * not the touch-down. [wordGone]: it reached a word's start (the word being typed went entirely, a
     * word was deleted at once, or a space or the field start precedes what it took). Taps and held
     * repeats only add to the run, so a swipe that follows them gives their text back too; by themselves
     * they offer no Undo, whatever [held] and [wordGone] say. [cursorBefore] is the cursor before this
     * delete; only the run's first delete uses it, later ones move the run's own [cursor] back, so a
     * stale reading mid-run cannot shift it.
     */
    @Suppress("UNUSED_PARAMETER")
    fun record(deleted: CharSequence, now: Long, held: Boolean = false, wordGone: Boolean = false, cursorBefore: Int = -1) {
        if (deleted.isEmpty()) return
        // A new press starts as a tap; one of its repeats makes it a held one.
        if (!running || !pressed) heldPress = false
        if (held) heldPress = true
        lastDeleted = deleted[0]
        if (!running) {
            removed.setLength(0)
            bulk = false
            swipeLast = false
            running = true
            cursor = if (cursorBefore >= 0) cursorBefore else -1
        }
        if (removed.length + deleted.length > MAX_CHARS) {
            // Too much to give back reliably: this run offers nothing.
            end()
            return
        }
        lastLength = removed.length
        bulkBefore = bulk
        swipeLastBefore = swipeLast
        swipeLast = false
        removed.insert(0, deleted)
        lastAt = now
        pressed = true
        if (cursor >= 0) cursor = (cursor - deleted.length).coerceAtLeast(0)
    }

    /**
     * A swipe across the delete key removed [deleted] (one or more words) at [now], its lift: the run's
     * text shows [SWIPE_SETTLE_MS] from now ([msUntilSwipeShows]).
     */
    fun swiped(deleted: CharSequence, now: Long, cursorBefore: Int = -1) {
        record(deleted, now, cursorBefore = cursorBefore)
        if (running && deleted.isNotEmpty()) {
            bulk = true
            swipeLast = true
        }
        pressed = false
    }

    /**
     * The Delete key went up at [now] (or a swipe across it was called off): a run with a swipe in it
     * shows its text [SETTLE_MS] later. True when it is due, so the caller wakes the strip for it.
     */
    fun released(now: Long): Boolean {
        if (!running || !pressed) return false
        pressed = false
        lastAt = now
        return offered()
    }

    /** The latest delete was put back (the press turned into a swipe): forgets it. */
    fun unrecordLast(restored: CharSequence) {
        if (!running || removed.length - lastLength != restored.length) return
        for (i in restored.indices) if (removed[i] != restored[i]) return
        removed.delete(0, restored.length)
        bulk = bulkBefore
        swipeLast = swipeLastBefore
        lastLength = removed.length
        if (cursor >= 0) cursor += restored.length
    }

    /** Any other input: the run is over and its Undo gone. */
    fun end() {
        running = false
        pressed = false
        heldPress = false
        lastDeleted = null
        removed.setLength(0)
        bulk = false
        swipeLast = false
        cursor = -1
    }

    /**
     * Whether the selection [selStart]..[selEnd] is the bare cursor where the run's deletes left it.
     * [UNCHECKED] skips the check (a swipe is still selecting the words it will take).
     */
    fun stillAt(selStart: Int, selEnd: Int): Boolean {
        if (selStart == UNCHECKED || selEnd == UNCHECKED) return true
        return selStart == selEnd && (cursor < 0 || selStart == cursor)
    }

    /**
     * The editor reported a selection at [now]. Echoes of the run's own deletes can arrive late, so only
     * once they are in ([echoing] over) does a selection away from [cursor] end the run. True when it did.
     */
    fun onSelection(selStart: Int, selEnd: Int, now: Long): Boolean {
        if (!running || echoing(now) || stillAt(selStart, selEnd)) return false
        end()
        return true
    }

    /**
     * Whether [selStart]..[selEnd] at [now] is the swipe's own selection of the words it took (from
     * [cursor], at most the run's text long), not yet replaced by the editor's report of the delete
     * ([echoing]). The delete went in before anything the caller sends now, so the cursor is at [cursor].
     */
    fun swipeEcho(selStart: Int, selEnd: Int, now: Long): Boolean =
        echoing(now) && cursor >= 0 && selStart == cursor && selEnd > selStart && selEnd - selStart <= removed.length

    /**
     * Whether the editor may still be echoing the run's deletes at [now]: [SETTLE_MS] from the last one
     * (a swipe's lift). A selection reported meanwhile, the swipe's own selection of its words among them,
     * does not end the run.
     */
    fun echoing(now: Long): Boolean = running && now - lastAt < SETTLE_MS

    private fun offered(): Boolean = running && bulk && !pressed && removed.length >= MIN_CHARS

    /** How long after the deleting paused the text shows: [SWIPE_SETTLE_MS] after a swipe's lift, else [SETTLE_MS]. */
    private fun settleMs(): Long = if (swipeLast) SWIPE_SETTLE_MS else SETTLE_MS

    /**
     * How long after the deleting paused the text goes unused: [SHOW_MS] from a swipe's lift, as before its
     * settle, else [SHOW_MS] after [SETTLE_MS].
     */
    private fun goneMs(): Long = if (swipeLast) SHOW_MS else SETTLE_MS + SHOW_MS

    /**
     * The text the strip offers back while it shows: from [settleMs] after the swipe's lift until [goneMs];
     * then the run is over and the clip on offer comes back. Null while there is none.
     */
    fun text(now: Long): String? {
        if (!offered()) return null
        val since = now - lastAt
        if (since < settleMs()) return null
        if (since >= goneMs()) {
            end()
            return null
        }
        return removed.toString()
    }

    /**
     * Milliseconds until a swipe's text shows ([SWIPE_SETTLE_MS] after its lift), while it is still to come;
     * null otherwise. Meanwhile the strip keeps the swipe's idle look, so nothing else shows in between.
     */
    fun msUntilSwipeShows(now: Long): Long? {
        if (!swipeLast || !offered()) return null
        val left = SWIPE_SETTLE_MS - (now - lastAt)
        return if (left > 0) left else null
    }

    /**
     * Milliseconds until the restore shows up or goes, or null when it will not change by itself. A
     * swipe's text, on show from just after its lift, is checked once more when the editor's echoes are in
     * ([echoing]), so a cursor moved meanwhile ends it ([ClipChipState.chip]).
     */
    fun msUntilChange(now: Long): Long? {
        if (!offered()) return null
        val since = now - lastAt
        val settle = settleMs()
        val gone = goneMs()
        return when {
            since < settle -> settle - since
            since < SETTLE_MS -> SETTLE_MS - since
            since < gone -> gone - since
            else -> null
        }
    }

    /** A tap on the restore: the text to put back; the run is over. */
    fun take(now: Long): String? {
        val t = text(now) ?: return null
        end()
        return t
    }

    companion object {
        /** A selection argument that is not checked against the run's cursor ([stillAt]). */
        const val UNCHECKED = Int.MIN_VALUE
        /**
         * How long the editor's echoes of the deletes are waited for ([echoing]), and how long after a
         * run that went on after its swipe (taps, a hold) its text shows: half a second.
         */
        const val SETTLE_MS = 500L
        /**
         * How long after a swipe's lift its text shows: about a frame, as Gboard's (r21c rec_undo_chip: Gboard
         * +25 / +5 ms after the lift, Frog +3 / -12 with the text in the lift's own frame; r20c -25 / -10 and
         * r19c -5 / +1 Frog minus Gboard).
         */
        const val SWIPE_SETTLE_MS = 15L
        /** How long an unused restore stays before the clip on offer comes back: as long as a paste's Undo. */
        const val SHOW_MS = ClipChipState.UNDO_CHIP_MS
        /** A single character is never worth a restore. */
        const val MIN_CHARS = 2
        const val MAX_CHARS = 20_000

        /**
         * Whether deleting the last [count] chars of [before] (text before the cursor) reached a word's
         * start: the deleted text begins with a word character and a space or punctuation precedes it, or
         * nothing does and [atFieldStart] says the delete went back to the start of the field.
         */
        fun reachesWordStart(before: CharSequence, count: Int, atFieldStart: Boolean): Boolean {
            val first = before.length - count
            if (count <= 0 || first < 0 || !TextRules.isWordChar(before[first])) return false
            return if (first > 0) !TextRules.isWordChar(before[first - 1]) else atFieldStart
        }
    }
}
