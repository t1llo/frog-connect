package xyz.beffa.frog.companion.keyboard

/**
 * Whether the keyboard has told the editor that it takes the typing for itself, so the editor hides
 * its cursor (InputConnection.setImeConsumesInput, Android 12 and later). Emoji search does, as
 * Gboard's does: its own search field has the input, and the host app's cursor under the dimmed app
 * would otherwise keep blinking (emoji_search r13c-r20c, both themes). The search's own typing never
 * goes through the editor, so it is unaffected.
 *
 * [tell] passes the flag to the editor (false when there is none, or the platform is too old) and is
 * only called when the state changes: [start] when search starts, [end] when it ends, and [finish]
 * when the keyboard goes away mid-search, so the editor gets its cursor back either way. Main thread.
 */
internal class ImeConsumesInput(private val tell: (Boolean) -> Unit) {
    /** Whether the editor was told the keyboard consumes its input, and not told otherwise since. */
    var consuming = false
        private set

    /** Search starts: the editor hides its cursor. Nothing when it already was told. */
    fun start() {
        if (consuming) return
        consuming = true
        tell(true)
    }

    /** Search ends: the editor shows its cursor again, if it was told to hide it. */
    fun end() {
        if (!consuming) return
        consuming = false
        tell(false)
    }

    /** The keyboard hides (the field may stay or go): as [end], while the editor is still connected. */
    fun finish() = end()
}
