package xyz.beffa.frog.companion.keyboard.glide

/**
 * Which of a glide's live decodes may still reach the strip, and which stroke is decoded now when the
 * first live word is due before the worker's is back ([GlideLiveOnset.Host.wordNow]). Main thread only.
 *
 * Each [request] (a stroke sent to the worker) gets a ticket. A result coming back is handed over
 * ([deliver]) unless a newer one has been handed over already, or [takeNow] or [cancel] overtook it. The
 * newest request with no result back is [pending]; [takeNow] takes it to be decoded on the main thread and
 * drops every result still on its way, as all of them are of that stroke or older.
 */
class GlideLiveRequests<T : Any> {
    private var seq = 0
    /** The newest ticket handed over, or dropped by [takeNow] or [cancel]. */
    private var done = 0

    /** The newest request whose result has not come back, or null. */
    var pending: T? = null
        private set

    /** A new request for [item], now the newest: its ticket, for [deliver]. */
    fun request(item: T): Int {
        pending = item
        return ++seq
    }

    /**
     * The result for [ticket] came back: true to hand it over, false to drop it (a newer one was handed
     * over, or [takeNow] or [cancel] came after its request). The newest request's result ends [pending].
     */
    fun deliver(ticket: Int): Boolean {
        if (ticket <= done) return false
        done = ticket
        if (ticket == seq) pending = null
        return true
    }

    /**
     * The newest request whose result has not come back, taken to be decoded now, or null when there is
     * none; every result still on its way is dropped from here on.
     */
    fun takeNow(): T? {
        val item = pending ?: return null
        pending = null
        done = seq
        return item
    }

    /** Drops every request and every result still on its way (the glide ended, or a new one starts). */
    fun cancel() {
        pending = null
        done = seq
    }
}
