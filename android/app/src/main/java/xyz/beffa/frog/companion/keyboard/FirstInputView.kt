package xyz.beffa.frog.companion.keyboard

/**
 * Whether an input view is the first one built in this process. Gboard 15.1 (measured on an emulator,
 * light and dark alike) draws the bottom row's ?123 at an older, smaller size
 * ([KeyLabels.SYMBOLS_KEY_FRESH]) on the first keyboard view its process builds, and at its 15.1 size
 * ([KeyLabels.SYMBOLS_KEY]) on every view built after it in the same process: after switching to another
 * keyboard and back, one-handed or floating mode on or off, a dark-mode switch (also one made while
 * another keyboard was current), or a switch of language (globe key or language list; Gboard builds
 * another keyboard view there, Frog keeps its view and only drops the first-view label). New fields of any type, the clipboard, emoji, features, text-editing,
 * theme and resize panels, and time leave the first view's label as it is; only a new process (a force
 * stop) draws the small label again. The service asks [onBuilt] once per input view it creates.
 */
object FirstInputView {
    private val builds = BuildCounter()

    /** Counts one input view built; true only for the first in this process. */
    fun onBuilt(): Boolean = builds.next()

    /** The pure core: [next] is true on its first call only. */
    internal class BuildCounter {
        private var built = 0

        @Synchronized
        fun next(): Boolean = built++ == 0
    }
}
