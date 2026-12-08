package xyz.beffa.frog.companion.keyboard

/**
 * Which text sizes [EmojiFont] still has to place, against which catalog. Pure, thread-safe and
 * platform-free so the orderings can be unit tested:
 *
 * - Views register their emoji text sizes on the main thread ([register]); the catalog arrives once
 *   on a worker ([onCatalog]). Either can come first.
 * - Every distinct positive size is handed out for measuring exactly once, with the catalog, as soon
 *   as both are in: by [onCatalog] for the sizes registered before it, by [register] for later ones.
 */
internal class EmojiPlacementBook<C : Any> {
    private val sizes = ArrayList<Float>(4)
    private var catalog: C? = null

    /** A view draws emoji at [size]: the catalog to measure it against now, or null (not in yet, or a size already known). */
    @Synchronized
    fun register(size: Float): C? {
        if (!(size > 0f) || size in sizes) return null
        sizes.add(size)
        return catalog
    }

    /** The catalog has loaded: the sizes to measure against it now (none when a catalog was already in). */
    @Synchronized
    fun onCatalog(catalog: C): List<Float> {
        if (this.catalog != null) return emptyList()
        this.catalog = catalog
        return sizes.toList()
    }
}
