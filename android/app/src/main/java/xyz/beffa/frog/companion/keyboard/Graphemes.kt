package xyz.beffa.frog.companion.keyboard

import java.text.BreakIterator

/**
 * How much text one backspace removes: a whole emoji, however many code points it is built from
 * (👍🏽, ❤️, 🇨🇭, 1️⃣, 👨‍👩‍👧‍👦, 🏳️‍🌈, 🏴󠁧󠁢󠁳󠁣󠁴󠁿), CR+LF as one, and one code point for everything else.
 *
 * This follows what Android's own text fields do on KEYCODE_DEL (and what Gboard does): emoji
 * sequences are deleted as one unit, while letters with combining marks and Indic syllables lose
 * one code point at a time, so a mistyped accent or vowel sign can be fixed without retyping the
 * letter.
 */
object Graphemes {
    private const val ZWJ = 0x200D
    private const val KEYCAP = 0x20E3
    private const val CANCEL_TAG = 0xE007F

    /** UTF-16 length of the unit that ends [text] (or its first [end] chars), or 0 when that is empty. */
    fun lastLength(text: CharSequence, end: Int = text.length): Int {
        if (end <= 0) return 0
        // A read cut in the middle of a surrogate pair: drop the dangling low half from the start.
        val start = if (Character.isLowSurrogate(text[0])) 1 else 0
        if (end <= start) return end

        val last = cpBefore(text, end)
        if (last == '\n'.code) {
            return if (end - 2 >= start && text[end - 2] == '\r') 2 else 1
        }
        if (isRegionalIndicator(last)) {
            // Flags pair regional indicators from the start of the run, so an odd run ends in a lone one.
            var count = 0
            var i = end
            while (i > start) {
                val cp = cpBefore(text, i)
                if (!isRegionalIndicator(cp)) break
                count++
                i -= Character.charCount(cp)
            }
            return if (count % 2 == 0) 4 else 2
        }
        if (isTag(last)) {
            // Subdivision flag: black flag + tag letters + cancel tag.
            var i = end
            while (i > start) {
                val cp = cpBefore(text, i)
                if (!isTag(cp)) break
                i -= Character.charCount(cp)
            }
            if (i > start) {
                val base = cpBefore(text, i)
                if (isPictographic(base)) i -= Character.charCount(base)
            }
            return end - i
        }

        // One emoji: trailing modifiers, its base, and any ZWJ-joined emoji before it.
        var i = end
        while (true) {
            var sawExtend = false
            var keycap = false
            while (i > start) {
                val cp = cpBefore(text, i)
                if (!isEmojiExtend(cp)) break
                if (cp == KEYCAP) keycap = true
                sawExtend = true
                i -= Character.charCount(cp)
            }
            if (i == start) return end - i
            val base = cpBefore(text, i)
            val baseJoins = isPictographic(base) || (keycap && isKeycapBase(base))
            if (sawExtend && !baseJoins) {
                // Modifiers after plain text (a stray selector or tone): delete the modifiers alone.
                return end - i
            }
            i -= Character.charCount(base)
            if (!isPictographic(base) || i - 1 < start || text[i - 1].code != ZWJ) return end - i
            // ZWJ: join with the emoji before it, if there is one.
            var j = i - 1
            while (j > start) {
                val cp = cpBefore(text, j)
                if (!isEmojiExtend(cp) || cp == KEYCAP) break
                j -= Character.charCount(cp)
            }
            if (j == start || !isPictographic(cpBefore(text, j))) return end - i
            i -= 1 // the ZWJ; the loop continues with the emoji before it
        }
    }

    private fun cpBefore(text: CharSequence, index: Int): Int = Character.codePointBefore(text, index)

    private fun isRegionalIndicator(cp: Int) = cp in 0x1F1E6..0x1F1FF

    private fun isTag(cp: Int) = cp in 0xE0020..CANCEL_TAG

    private fun isKeycapBase(cp: Int) = cp in '0'.code..'9'.code || cp == '#'.code || cp == '*'.code

    /** Code points that attach to the emoji before them: selectors, skin tones, keycap, ZWJ at the end. */
    private fun isEmojiExtend(cp: Int) =
        cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF || cp == KEYCAP || cp == ZWJ || cp in 0xE0100..0xE01EF

    /** Unicode Extended_Pictographic, compacted to ranges (a superset is harmless here). */
    fun isPictographic(cp: Int): Boolean = when {
        cp < 0xA9 -> false
        cp == 0xA9 || cp == 0xAE -> true
        cp < 0x203C -> false
        cp < 0x3300 -> cp == 0x203C || cp == 0x2049 || cp == 0x2122 || cp == 0x2139 ||
            cp in 0x2194..0x2199 || cp in 0x21A9..0x21AA || cp in 0x231A..0x231B || cp == 0x2328 ||
            cp == 0x2388 || cp == 0x23CF || cp in 0x23E9..0x23F3 || cp in 0x23F8..0x23FA || cp == 0x24C2 ||
            cp in 0x25AA..0x25AB || cp == 0x25B6 || cp == 0x25C0 || cp in 0x25FB..0x25FE ||
            cp in 0x2600..0x27BF || cp in 0x2934..0x2935 || cp in 0x2B05..0x2B07 || cp in 0x2B1B..0x2B1C ||
            cp == 0x2B50 || cp == 0x2B55 || cp == 0x3030 || cp == 0x303D || cp == 0x3297 || cp == 0x3299
        cp < 0x1F000 -> false
        cp in 0x1F1E6..0x1F1FF || cp in 0x1F3FB..0x1F3FF -> false
        cp <= 0x1FAFF -> true
        else -> cp in 0x1FC00..0x1FFFD
    }
}

// CursorTrack adapts Hex's CursorSlide (android/app/src/main/java/ly/anoma/hex/keyboard/SpaceCursor.kt):
// Adapted from Hex (https://github.com/anomalyco/hex), Copyright (c) 2026 Christopher Langton, MIT License
// (see app/src/main/assets/licenses/hex-mit.txt).

/**
 * Where the space-bar trackpad puts the cursor: whole characters (grapheme clusters, so 👍🏽, 👨‍👩‍👧,
 * 🇨🇭 and é written as e + U+0301 are one step each), counted from where the drag began, left from the
 * selection's start and right from its end, as Hex measured Gboard doing. The text on both sides is
 * read once per drag ([start]); every step is then a lookup, with no editor read. Without the text
 * ([known] false) the caller steps with arrow keys instead.
 *
 * Boundaries are where [BreakIterator]'s character instance and [Graphemes] both allow a stop: the
 * platform's grapheme rules for letters with marks, Hangul and Indic scripts, and [Graphemes]'
 * emoji units even on a runtime whose break rules predate an emoji sequence.
 */
class CursorTrack {
    /** UTF-16 distances from [originStart] to each stop on its left, nearest first. */
    private var left = IntArray(0)
    /** UTF-16 distances from [originEnd] to each stop on its right, nearest first. */
    private var right = IntArray(0)
    private var leftCount = 0
    private var rightCount = 0
    var originStart = -1
        private set
    var originEnd = -1
        private set

    /** True between a [start] that had the text and selection, and [clear]. */
    var known = false
        private set

    /** Characters the drag has moved from where it began (negative = left), kept inside the text read. */
    var steps = 0
        private set

    /** The selection after the last [move] that returned true. */
    var targetStart = -1
        private set
    var targetEnd = -1
        private set

    /** Stops on the left of the origin within the text read. */
    val stopsLeft: Int get() = leftCount

    /** Stops on the right of the origin within the text read. */
    val stopsRight: Int get() = rightCount

    /**
     * A drag starts with the selection at [selStart]..[selEnd], [before] the text read before it and
     * [after] the text read after it (either may be cut short at its far end). Null text or a
     * negative selection leaves the track unknown.
     */
    fun start(before: CharSequence?, after: CharSequence?, selStart: Int, selEnd: Int) {
        clear()
        if (before == null || after == null || selStart < 0 || selEnd < selStart) return
        originStart = selStart
        originEnd = selEnd
        // Text the editor says is before the cursor can't be longer than the cursor's position.
        val b = if (before.length > selStart) before.subSequence(before.length - selStart, before.length) else before
        left = stopsBackward(b, left)
        leftCount = stopCount
        right = stopsForward(after, right)
        rightCount = stopCount
        targetStart = selStart
        targetEnd = selEnd
        known = true
    }

    fun clear() {
        known = false
        steps = 0
        targetStart = -1
        targetEnd = -1
        leftCount = 0
        rightCount = 0
        originStart = -1
        originEnd = -1
    }

    /** [steps] (negative = left) kept inside the text read. */
    fun clamp(steps: Int): Int = steps.coerceIn(-leftCount, rightCount)

    /**
     * The collapsed cursor [steps] characters from the origin ([clamp]ed first), or -1 for 0 steps: the
     * drag is back where it began, so the original selection ([originStart]..[originEnd]) stands.
     */
    fun positionAt(steps: Int): Int {
        val n = clamp(steps)
        return when {
            n < 0 -> originStart - left[-n - 1]
            n > 0 -> originEnd + right[n - 1]
            else -> -1
        }
    }

    /**
     * Moves the drag [delta] more characters. False when that changes nothing (the track is unknown, or
     * the step would leave the text read): the cursor stays. Otherwise [targetStart]..[targetEnd] is
     * where it goes: a collapsed cursor on a whole-character stop, or the original selection when the
     * drag is back where it began. Steps past either end of the text are dropped rather than banked,
     * so turning back moves at once.
     */
    fun move(delta: Int): Boolean {
        if (!known) return false
        val next = clamp(steps + delta)
        if (next == steps) return false
        steps = next
        val at = positionAt(next)
        targetStart = if (at < 0) originStart else at
        targetEnd = if (at < 0) originEnd else at
        return true
    }

    private var stopCount = 0

    /** Distances back from the end of [text] to each stop, nearest first, into [into] (grown when short). */
    private fun stopsBackward(text: CharSequence, into: IntArray): IntArray {
        var out = into
        var n = 0
        val str = text.toString()
        val it = BreakIterator.getCharacterInstance().apply { setText(str) }
        var pos = str.length
        while (pos > 0) {
            val byBreaks = it.preceding(pos).let { b -> if (b == BreakIterator.DONE) 0 else b }
            val next = minOf(byBreaks, pos - Graphemes.lastLength(str, pos)).coerceAtLeast(0)
            if (n == out.size) out = out.copyOf(maxOf(16, out.size * 2))
            out[n++] = str.length - next
            pos = next
        }
        stopCount = n
        return out
    }

    /**
     * Distances from the start of [text] to each stop after it, nearest first. [Graphemes] only reads
     * backwards, so the stops are found from the end of the read and turned round; a cluster cut by the
     * read's far end only changes the stops furthest away.
     */
    private fun stopsForward(text: CharSequence, into: IntArray): IntArray {
        val back = stopsBackward(text, into)
        val n = stopCount
        val len = text.length
        // The backward stops are the positions len - back[k], falling to 0; the forward ones are the
        // same positions rising, without 0 and with len itself.
        var i = 0
        var j = n - 1
        while (i < j) {
            val t = back[i]
            back[i] = back[j]
            back[j] = t
            i++
            j--
        }
        for (k in 0 until n) back[k] = len - back[k]
        for (k in 1 until n) back[k - 1] = back[k]
        if (n > 0) back[n - 1] = len
        stopCount = n
        return back
    }
}
