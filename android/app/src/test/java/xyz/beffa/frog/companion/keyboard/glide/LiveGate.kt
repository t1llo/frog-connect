package xyz.beffa.frog.companion.keyboard.glide

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The live-word gates of android/tools/recording_metrics.py, ported line for line so the JVM replays
 * judge Frog's live words exactly as the device recordings are judged: [liveHolds] is `live_holds`,
 * [liveHoldLine] the LIVE HOLD verdict of `_glide_verdicts`, [liveChangesLine] `_live_changes_line`.
 *
 * - Only states with `live` true count as changes; a state that is not live (a preview bubble over the
 *   strip, the clip chip) ends the hold before it but is no change.
 * - A hold runs from a change to the next state's time (live or not), or to the window's end [t1].
 * - The time before the first change (the previous stroke's words) is no hold.
 * - LIVE HOLD: Frog's longest hold at most Gboard's longest + [FRAME_MS], its shortest gap at least
 *   min([CHANGE_MIN_MS], Gboard's shortest).
 * - LIVE CHANGES: per stroke, Frog's changes at least Gboard's - [LIVE_COUNT_TOL], its first within
 *   [FRAME_MS] of Gboard's.
 *
 * Times are seconds, as the metric's frame times are; the results are ms from the window's start.
 */
object LiveGate {
    /** recording_metrics.FRAME_MS: one 60 Hz frame, the tolerance of every gate. */
    const val FRAME_MS = 17.0

    /** recording_metrics.CHANGE_MIN_MS: LIVE HOLD's shortest gap is at least min(this, Gboard's shortest). */
    const val CHANGE_MIN_MS = 79.0

    /** recording_metrics.LIVE_COUNT_TOL: LIVE CHANGES' Frog changes >= Gboard's - this. */
    const val LIVE_COUNT_TOL = 1

    /** One state of the live word: its frame time [t] (s) and whether it shows a new live word. */
    class State(val t: Double, val live: Boolean = true)

    /** `live_holds`' result: change times, the gaps between them, the shortest, and the longest hold and where. */
    class Holds(
        val changesMs: List<Double>,
        val gapsMs: List<Double>,
        val minGapMs: Double?,
        val longestHoldMs: Double?,
        val longestHoldAtMs: Double?,
    )

    /**
     * `live_holds(states, t0, t1)`: the live word's changes while a stroke's trail grows (states with
     * [t0] <= t <= [t1], s), the gaps between consecutive changes and the shortest, and the longest hold:
     * from a change to the next state (or to [t1]).
     */
    fun liveHolds(states: List<State>, t0: Double, t1: Double): Holds {
        val win = states.filter { t0 <= it.t && it.t <= t1 }
        val ms = win.filter { it.live }.map { (it.t - t0) * 1000 }
        val gaps = ms.zipWithNext { a, b -> b - a }
        // Python's max() of (hold, at) tuples: the hold first, then where; the first of equals.
        var top: Pair<Double, Double>? = null
        for ((k, st) in win.withIndex()) {
            if (!st.live) continue
            val end = if (k + 1 < win.size) win[k + 1].t else t1
            val hold = (end - st.t) * 1000 to (st.t - t0) * 1000
            val t = top
            if (t == null || hold.first > t.first || hold.first == t.first && hold.second > t.second) top = hold
        }
        return Holds(ms, gaps, gaps.minOrNull(), top?.first, top?.second)
    }

    /**
     * The LIVE HOLD line of `_glide_verdicts` for one theme, from each stroke's [Holds] on [gboard] and on
     * [frog], and whether it passes.
     */
    fun liveHoldLine(theme: String, gboard: List<Holds>, frog: List<Holds>): Pair<String, Boolean> {
        val holdG = gboard.mapNotNull { it.longestHoldMs }
        val holdF = frog.mapNotNull { it.longestHoldMs }
        val gapG = gboard.mapNotNull { it.minGapMs }
        val gapF = frog.mapNotNull { it.minGapMs }
        val holdMax = if (holdG.isNotEmpty()) holdG.max() + FRAME_MS else null
        val gapMin = (listOf(CHANGE_MIN_MS) + gapG).min()
        val ok = holdF.isNotEmpty() && holdMax != null && holdF.max() <= holdMax && (gapF.isEmpty() || gapF.min() >= gapMin)
        val line = "LIVE HOLD ($theme): longest hold Gboard ${joined(holdG)}, Frog ${joined(holdF)} ms; shortest gap Gboard ${joined(gapG)}, " +
            "Frog ${joined(gapF)} ms (gate: Frog's longest <= Gboard's longest + ${FRAME_MS.toInt()} = ${f0(holdMax)}, shortest gap >= " +
            "min(${CHANGE_MIN_MS.toInt()}, Gboard's shortest) = ${pyInt(gapMin)}): ${if (ok) "pass" else "FAIL"}"
        return line to ok
    }

    /**
     * `_live_changes_line`: per stroke, Frog's live-word changes before the lift >= Gboard's -
     * [LIVE_COUNT_TOL] and its first within [FRAME_MS] of Gboard's (ms from the touch); and whether it passes.
     */
    fun liveChangesLine(theme: String, gboard: List<Holds>, frog: List<Holds>): Pair<String, Boolean> {
        var ok = gboard.size == frog.size && frog.isNotEmpty()
        val desc = ArrayList<String>()
        for (k in 0 until maxOf(gboard.size, frog.size)) {
            val ca = gboard.getOrNull(k)?.changesMs.orEmpty()
            val cb = frog.getOrNull(k)?.changesMs.orEmpty()
            ok = ok && ca.isNotEmpty() && cb.isNotEmpty() && cb.size >= ca.size - LIVE_COUNT_TOL && kotlin.math.abs(cb[0] - ca[0]) <= FRAME_MS
            desc.add("stroke ${k + 1} Gboard ${ca.size} (first ${f0(ca.firstOrNull())}), Frog ${cb.size} (first ${f0(cb.firstOrNull())})")
        }
        val line = "LIVE CHANGES ($theme): ${desc.joinToString("; ")} ms from the touch (gate: Frog's changes before the lift >= Gboard's - " +
            "$LIVE_COUNT_TOL, its first within ${FRAME_MS.toInt()} ms of Gboard's): ${if (ok) "pass" else "FAIL"}"
        return line to ok
    }

    /** The per-stroke rows of the metrics table: "live changes ms" and "live min gap / hold ms". */
    fun changesCell(h: Holds): String = h.changesMs.joinToString(" ") { f0(it) }

    fun gapHoldCell(h: Holds): String = "${f0(h.minGapMs)} / ${f0(h.longestHoldMs)} @${f0(h.longestHoldAtMs)}"

    /** Python's `'%.0f' % v` (the exact binary value rounded half to even), '-' for None. */
    fun f0(v: Double?): String = if (v == null) "-" else BigDecimal(v).setScale(0, RoundingMode.HALF_EVEN).toPlainString().let { if (it == "-0") "0" else it }

    private fun joined(vs: List<Double>): String = if (vs.isEmpty()) "-" else vs.joinToString("/") { f0(it) }

    /** Python's `'%d' % v`: truncated towards zero. */
    private fun pyInt(v: Double): String = v.toLong().toString()
}
