package xyz.beffa.frog.companion.keyboard

/**
 * When [EmojiFont] loads its font and matches the catalog against it. Pure, thread-safe and
 * platform-free so the orderings can be unit tested:
 *
 * - The font and the catalog arrive in either order, on different threads; the catalog is matched
 *   ([onFontReady] / [onCatalog] return it) exactly once, when both are in.
 * - Only one load runs at a time. After a failed load (no network, the provider still downloading
 *   the font) the next keyboard open loads again, but not sooner than [retryAfterMs] after the
 *   failure, so a phone without the font does not try on every open.
 */
internal class EmojiFontGate<C : Any>(private val retryAfterMs: Long) {
    private var loading = false
    private var failedAt: Long? = null
    private var fontReady = false
    private var catalog: C? = null
    private var matched = false

    /** Whether a load should start now ([nowMs] on a monotonic clock); true marks it running. */
    @Synchronized
    fun shouldLoad(nowMs: Long): Boolean {
        if (fontReady || loading) return false
        val failed = failedAt
        if (failed != null && nowMs - failed < retryAfterMs) return false
        loading = true
        return true
    }

    /** The running load failed at [nowMs]. */
    @Synchronized
    fun onFailed(nowMs: Long) {
        loading = false
        if (!fontReady) failedAt = nowMs
    }

    /** The font has loaded: the catalog to match now, or null (not in yet, or already matched). */
    @Synchronized
    fun onFontReady(): C? {
        loading = false
        failedAt = null
        fontReady = true
        return takeMatch()
    }

    /** The catalog has loaded: [catalog] when it should be matched now, else null. */
    @Synchronized
    fun onCatalog(catalog: C): C? {
        if (this.catalog == null) this.catalog = catalog
        return takeMatch()
    }

    private fun takeMatch(): C? {
        val cat = catalog
        if (!fontReady || cat == null || matched) return null
        matched = true
        return cat
    }
}
