package xyz.beffa.frog.companion.keyboard

/**
 * What an emoji or emoticon pick writes to [prefs]: Recently used (and the use counts search ranks
 * by) only while [keep] is true, which it is not in incognito and password fields
 * ([EmojiUsage.keepsRecents]). A skin tone or gender picked from the popup is a setting, not history,
 * so it is saved either way. The emoji panel and the search results both record through this.
 */
class EmojiRecents(private val prefs: KeyboardPrefs) {
    var keep = true

    /** Records an emoji pick; the usage as it now stands, or null when nothing was recorded. */
    fun emoji(text: String): EmojiUsage? = if (keep) prefs.recordEmoji(text) else null

    /**
     * Records a pick of [text] from the grid's [cell] (null outside the grid): its use, and, from the
     * variant popup ([fromPopup]), the variant as [choices]' sticky choice. Returns whether that choice
     * changed, so the grid can show the new variant.
     */
    fun gridEmoji(text: String, cell: EmojiCatalog.Cell?, fromPopup: Boolean, choices: EmojiVariantChoices): Boolean {
        emoji(text)
        if (cell == null || !choices.recordCommit(cell, text, fromPopup)) return false
        prefs.saveEmojiChoices(choices)
        return true
    }

    /** Records an emoticon pick at the front of the :-) tab's recents. */
    fun emoticon(text: String) {
        if (!keep) return
        prefs.recentEmoticons = (listOf(text) + prefs.recentEmoticons.filter { it != text }).take(EMOTICONS)
    }

    companion object {
        /** Recently used emoticons kept. */
        const val EMOTICONS = 12
    }
}
