package xyz.beffa.frog.companion.keyboard

/**
 * The debug build's pretend Mac clip ([KeyboardDemo]) on the Mac page: while the demo link is live,
 * the clip it handed out heads FROM YOUR MAC, as a real Mac clip would, without being written to any
 * history or store. Release builds never hand one out, so the page is unchanged there.
 */
object MacDemoClip {
    /** The page entry's id; no real clip uses it. */
    const val ID = "demo-mac-clip"

    /**
     * The demo clip to keep after a field opens: the one just [taken], else the one kept before
     * ([kept]); none once the demo is no longer [live].
     */
    fun kept(kept: String?, taken: String?, live: Boolean): String? = if (!live) null else taken ?: kept

    /**
     * [clips] (the Mac's, newest first) with the demo [clip] in front, at most [max]; an entry with
     * the same text is not repeated. Unchanged when there is no demo clip.
     */
    fun merged(clips: List<ClipEntry>, clip: String?, now: Long, max: Int = ClipPanelModel.MAX_CLIPS): List<ClipEntry> {
        if (clip.isNullOrBlank()) return clips
        val demo = ClipEntry(id = ID, text = clip, timeMillis = now, fromMac = true)
        return (listOf(demo) + clips.filter { it.text != clip }).take(max)
    }
}
