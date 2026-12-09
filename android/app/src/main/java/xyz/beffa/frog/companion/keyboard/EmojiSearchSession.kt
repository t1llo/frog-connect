package xyz.beffa.frog.companion.keyboard

/**
 * Emoji search's state in the service, kept out of Android so its transitions are tested on the JVM:
 * whether a search runs, the Enter look the host field had before it (restored when it ends), and
 * which keys the keyboard shows meanwhile.
 *
 * Gboard's search field is a plain text field of its own: while searching, every letters page is
 * [Layouts.emojiSearch] (no emoji key, no globe) built for [FieldKind.TEXT], whatever the host field
 * is, and the symbol pages carry no globe either. Every path that rebuilds the letters (ABC from the
 * symbols, a return after a symbol, a language or layout change) asks this class, so the emoji key
 * never comes back mid-search.
 */
class EmojiSearchSession {
    var active = false
        private set
    private var savedEnter = EnterLook.NEWLINE

    /** Starts a search over keys showing [enter]; returns the Enter look to show while it runs. */
    fun start(enter: EnterLook): EnterLook {
        // A second start (the panel's search tapped again) keeps the host field's look, not SEARCH.
        if (!active) savedEnter = enter
        active = true
        return EnterLook.SEARCH
    }

    /** Ends the search: the host field's Enter look to restore, or null when none was running. */
    fun end(): EnterLook? {
        if (!active) return null
        active = false
        return savedEnter
    }

    /** The field the keys are built for: the host's, or a plain text field while searching. */
    fun keysField(host: FieldKind): FieldKind = if (active) FieldKind.TEXT else host

    /** The letters page for the host [field]; the search keyboard while searching. */
    fun letters(
        field: FieldKind,
        numberRow: Boolean,
        keyLayout: KeyLayout,
        languages: List<SuggestionLanguage>,
        showLanguageKey: Boolean,
    ): KeyboardLayout = if (active) {
        Layouts.emojiSearch(Layouts.letters(FieldKind.TEXT, numberRow, keyLayout, languages, showLanguageKey = false))
    } else {
        Layouts.letters(field, numberRow, keyLayout, languages, showLanguageKey)
    }

    fun symbols(field: FieldKind, showLanguageKey: Boolean): KeyboardLayout =
        Layouts.symbols(keysField(field), showLanguageKey && !active)

    fun moreSymbols(field: FieldKind, showLanguageKey: Boolean): KeyboardLayout =
        Layouts.moreSymbols(keysField(field), showLanguageKey && !active)
}

/**
 * Docked emoji search dims the status bar too, as Gboard's scrim does: while it shows, the IME window
 * lays out under the status bar ([fitTypes] without the status bars' type) and, on a phone whose only
 * display cutout is at the top (where the keyboard never goes), into that cutout as well. The service
 * applies these to the window and puts back what [begin] saved when the search ends ([end]). The
 * keyboard stays anchored at the window's bottom, so it and the insets the app sees do not move.
 * A floating keyboard keeps its window as it is. Plain Kotlin, so its rules are tested on the JVM.
 */
class SearchWindowCover(private val statusBarsType: Int, private val cutoutAlways: Int) {
    var covering = false
        private set
    var savedFitTypes = 0
        private set
    var savedCutoutMode = 0
        private set
    var savedStatusBarColor = 0
        private set

    /** Saves the window's own settings the first time the search covers it; a repeat keeps them. */
    fun begin(fitTypes: Int, cutoutMode: Int, statusBarColor: Int) {
        if (covering) return
        covering = true
        savedFitTypes = fitTypes
        savedCutoutMode = cutoutMode
        savedStatusBarColor = statusBarColor
    }

    /** The fit types while covering: the window's own without the status bars. */
    fun fitTypes(): Int = savedFitTypes and statusBarsType.inv()

    /**
     * The cutout mode while covering, from the display cutout's safe insets: into the cutout when it
     * reaches no edge but the top, else the window's own (a side or bottom cutout would sit over keys).
     */
    fun cutoutMode(safeLeft: Int, safeRight: Int, safeBottom: Int): Int =
        if (safeLeft == 0 && safeRight == 0 && safeBottom == 0) cutoutAlways else savedCutoutMode

    /** Stops covering; false when it was not, so there is nothing to put back. */
    fun end(): Boolean {
        if (!covering) return false
        covering = false
        return true
    }

    companion object {
        /** Only a docked search in a window that is not fullscreen covers the status bar. */
        fun wanted(searching: Boolean, floating: Boolean, fullscreen: Boolean): Boolean =
            searching && !floating && !fullscreen
    }
}
