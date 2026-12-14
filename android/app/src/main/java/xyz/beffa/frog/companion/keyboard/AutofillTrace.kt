package xyz.beffa.frog.companion.keyboard

import android.os.SystemClock
import android.util.Log

/**
 * A password manager's logins from the request to the strip, one logcat line per event under [TAG]:
 * whether the keyboard asked for logins in a field, whether they came, and what became of them (R24-06: in
 * r23c's dark extras_autofill the login never came on the strip, and nothing told whether no request was
 * made, no response came, or a rebuilt input view lost it).
 *
 * Off unless the tag is enabled when a field starts ([startField]: from the login request, which the
 * framework makes as input starts, and from the field's end): `adb shell setprop log.tag.FrogAutofill DEBUG`,
 * then focus a field; `adb logcat -s FrogAutofill` reads it. Works in every build type, the capture build
 * included. Off, every call returns after reading one boolean and allocates nothing. No login's text is
 * ever logged (the keyboard never sees it: the autofill service's process draws the chips). Main thread.
 *
 * One line per event, `t=<uptime ms> ev=<name> k=v ...`:
 * - `request field=<inputType hex> known=<0|1> width=<px> lead=<px> ok=<1|0> err=<exception class or ->`:
 *   the keyboard's login request (onCreateInlineSuggestionsRequest) for a field of that input type, known
 *   when it can tell the field (AutofillRequestField), sized for a strip [width] px wide after a lead chip
 *   [lead] px wide; ok=0 when it could not be built (err: why), and the field then gets no logins.
 * - `response n=<count> gen=<g>`: the service's logins came, n of them, as generation g.
 * - `inflated n=<views> gen=<g> current=<g>`: their views are made; shown only when gen is still current.
 * - `logins step=<HOLD|HIDE|AWAIT_FRAME|SYNC|REVEAL|NONE> gen=<g>`: what [AutofillReveal] answered.
 * - `stage n=<k>`: k logins laid out off the window, waiting for their surfaces.
 * - `surface i=<i>`: login i's surface was made.
 * - `reveal count=<n>`: the logins came on the strip, n of them.
 * - `rebuild staged=<n> shown=<n> gen=<g>`: the input view is rebuilt with n logins being revealed and n shown.
 * - `carry what=<reparent|none> reason=<why>`: what the rebuild did with them ([AutofillCarry]).
 * - `finish gen=<g>`: the field's input view ended; its logins go.
 */
object AutofillTrace {
    const val TAG = "FrogAutofill"

    /** What the trace reads and writes through: the device's, or a test's. */
    interface Env {
        /** Uptime in ms. */
        fun now(): Long

        /** Whether the tag is enabled for debug lines. */
        fun loggable(): Boolean

        fun write(line: String)
    }

    /** The device's: logcat and the uptime clock. */
    object AndroidEnv : Env {
        override fun now(): Long = SystemClock.uptimeMillis()
        override fun loggable(): Boolean = Log.isLoggable(TAG, Log.DEBUG)
        override fun write(line: String) {
            Log.d(TAG, line)
        }
    }

    var env: Env = AndroidEnv

    /** Read by every call: false, nothing is logged or allocated. */
    var on = false
        private set

    private val sb = StringBuilder(128)

    /** A field starts or ends: turns the trace on or off as the tag says. */
    fun startField() {
        on = runCatching { env.loggable() }.getOrDefault(false)
    }

    /** Turns the trace off (tests). */
    fun stop() {
        on = false
    }

    fun request(inputType: Int, known: Boolean, width: Int, lead: Int, error: Throwable?) {
        if (!on) return
        line("request").append(" field=0x").append(Integer.toHexString(inputType)).append(" known=").append(bit(known))
            .append(" width=").append(width).append(" lead=").append(lead).append(" ok=").append(bit(error == null))
            .append(" err=").append(error?.javaClass?.name ?: "-")
        flush()
    }

    fun response(count: Int, generation: Int) {
        if (!on) return
        line("response").append(" n=").append(count).append(" gen=").append(generation)
        flush()
    }

    fun inflated(count: Int, generation: Int, current: Int) {
        if (!on) return
        line("inflated").append(" n=").append(count).append(" gen=").append(generation).append(" current=").append(current)
        flush()
    }

    fun logins(step: AutofillReveal.Step, generation: Int) {
        if (!on) return
        line("logins").append(" step=").append(step.name).append(" gen=").append(generation)
        flush()
    }

    fun stage(count: Int) {
        if (!on) return
        line("stage").append(" n=").append(count)
        flush()
    }

    fun surface(index: Int) {
        if (!on) return
        line("surface").append(" i=").append(index)
        flush()
    }

    fun reveal(count: Int) {
        if (!on) return
        line("reveal").append(" count=").append(count)
        flush()
    }

    fun rebuild(staged: Int, shown: Int, generation: Int) {
        if (!on) return
        line("rebuild").append(" staged=").append(staged).append(" shown=").append(shown).append(" gen=").append(generation)
        flush()
    }

    fun carry(carry: AutofillCarry.Carry) {
        if (!on) return
        line("carry").append(" what=").append(carry.what).append(" reason=").append(carry.reason)
        flush()
    }

    fun finish(generation: Int) {
        if (!on) return
        line("finish").append(" gen=").append(generation)
        flush()
    }

    private fun bit(b: Boolean) = if (b) 1 else 0

    private fun line(event: String): StringBuilder {
        sb.setLength(0)
        return sb.append("t=").append(env.now()).append(" ev=").append(event)
    }

    private fun flush() {
        env.write(sb.toString())
    }
}
