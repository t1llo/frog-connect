package xyz.beffa.frog.companion.keyboard

/**
 * Frog Keyboard's languages as Android input-method subtypes, so other keyboards' switchers (Gboard's
 * "Change keyboard" dialog lists them as "English (US) / Frog Keyboard"), the system's picker and its
 * settings know them, and the system's current subtype follows Frog's primary language. Frog's own
 * dialog ([ChangeKeyboardModel]) titles its rows the same way: "English (US) / QWERTY",
 * "Español (EE.UU.) / QWERTY (Ñ)".
 *
 * res/xml/method.xml declares one subtype per (locale, layout) pair in [all], each with the stable
 * [Spec.id] as its android:subtypeId (so also its hash code). Frog's prefs stay the source of truth:
 * [enabled] works out which subtypes they turn on, and the service mirrors that into the system.
 * Pure Kotlin, so the mapping is unit-tested against the XML.
 */
object LanguageSubtypes {
    /**
     * One declared subtype: [language]'s dictionary typed on [layout], shown as [locale]
     * (imeSubtypeLocale, "es_US"). [id] is its android:subtypeId and hash code.
     */
    data class Spec(val language: SuggestionLanguage, val locale: String, val layout: KeyLayout, val id: Int) {
        /** android:languageTag ("es-US"). */
        val languageTag: String get() = locale.replace('_', '-')

        /** android:imeSubtypeExtraValue, LatinIME's convention. */
        val extraValue: String get() = "$LAYOUT_SET${layout.id},AsciiCapable"

        /** Its label, the language by its own name ("Español (EE.UU.)"); [layout]'s label is its layout label. */
        val displayName: String get() = displayName(locale)
    }

    /**
     * The locales Frog declares, with a stable code each (part of [Spec.id]; never renumber one) and the
     * name the subtype's label (res/values/strings.xml) gives it.
     */
    private class DeclaredLocale(val language: SuggestionLanguage, val locale: String, val code: Int, val displayName: String)

    private val locales = listOf(
        DeclaredLocale(SuggestionLanguage.EN, "en_US", 1, "English (US)"),
        DeclaredLocale(SuggestionLanguage.ES, "es_US", 2, "Español (EE.UU.)"),
        DeclaredLocale(SuggestionLanguage.ES, "es_ES", 3, "Español (España)"),
        DeclaredLocale(SuggestionLanguage.DE, "de_DE", 4, "Deutsch (Deutschland)"),
        DeclaredLocale(SuggestionLanguage.FR, "fr_FR", 5, "Français (France)"),
        DeclaredLocale(SuggestionLanguage.IT, "it_IT", 6, "Italiano (Italia)"),
        DeclaredLocale(SuggestionLanguage.PT, "pt_BR", 7, "Português (Brasil)"),
        DeclaredLocale(SuggestionLanguage.NL, "nl_NL", 8, "Nederlands (Nederland)"),
        // Schweizerdeutsch: Swiss German as written in Switzerland. Its own name, not "Deutsch (Schweiz)",
        // which is Switzerland's standard German.
        DeclaredLocale(SuggestionLanguage.GSW, "de_CH", 9, "Schweizerdeutsch"),
    )

    /** The name a "Change keyboard" dialog gives [locale] ("es_US" is "Español (EE.UU.)"), as its subtype's label does. */
    fun displayName(locale: String): String = locales.first { it.locale == locale }.displayName

    /** A stable code per layout (part of [Spec.id]; never renumber one). */
    private fun layoutCode(layout: KeyLayout): Int = when (layout) {
        KeyLayout.QWERTY -> 1
        KeyLayout.QWERTZ -> 2
        KeyLayout.QWERTZ_UMLAUT -> 3
        KeyLayout.AZERTY -> 4
        KeyLayout.QWERTY_ES -> 5
    }

    /** "FR" in the high bytes keeps Frog's ids clear of 0, which Android reads as "no id". */
    private const val ID_BASE = 0x46520000

    private const val LAYOUT_SET = "KeyboardLayoutSet="

    /** Every declared subtype, locale by locale and, within one, each layout in [KeyLayout] order (method.xml's order). */
    val all: List<Spec> = locales.flatMap { l ->
        KeyLayout.entries.map { layout -> Spec(l.language, l.locale, layout, ID_BASE or (l.code shl 8) or layoutCode(layout)) }
    }

    private val byId: Map<Int, Spec> = all.associateBy { it.id }

    /** The subtype with this android:subtypeId (an InputMethodSubtype's hash code), or null (Frog's plain subtype, another IME's). */
    fun byId(id: Int): Spec? = byId[id]

    /**
     * The subtype a system subtype stands for, from its locale ("es_US" or the tag "es-US") and extra
     * value when its id is not one of Frog's (a subtype built elsewhere), or null.
     */
    fun find(locale: String?, extraValue: String?): Spec? {
        val layoutId = extraValue?.split(',')?.firstOrNull { it.startsWith(LAYOUT_SET) }?.removePrefix(LAYOUT_SET) ?: return null
        val layout = KeyLayout.byId(layoutId) ?: return null
        val name = locale?.replace('-', '_') ?: return null
        return all.firstOrNull { it.locale.equals(name, ignoreCase = true) && it.layout == layout }
    }

    /**
     * The locale [language] shows as: Spanish is "Español (EE.UU.)" on a phone set to the United States
     * ([country]) and "Español (España)" elsewhere, as Gboard names it; its dictionary is "es" either way.
     */
    fun localeOf(language: SuggestionLanguage, country: String): String = when (language) {
        SuggestionLanguage.ES -> if (country.equals("US", ignoreCase = true)) "es_US" else "es_ES"
        else -> locales.first { it.language == language }.locale
    }

    /** The subtype for [language] typed on [layout]. */
    fun specFor(language: SuggestionLanguage, layout: KeyLayout, country: String): Spec {
        val locale = localeOf(language, country)
        return all.first { it.locale == locale && it.layout == layout }
    }

    /** The subtypes Frog's [languages] turn on, each with its own layout ([layoutFor]), primary first. */
    fun enabled(languages: List<SuggestionLanguage>, layoutFor: (SuggestionLanguage) -> KeyLayout, country: String): List<Spec> =
        languages.distinct().map { specFor(it, layoutFor(it), country) }

    /**
     * The languages after [picked] was chosen in the system dialog: it first, the others in their order;
     * null when it already is the primary language (nothing to do).
     */
    fun languagesAfterPick(languages: List<SuggestionLanguage>, picked: SuggestionLanguage): List<SuggestionLanguage>? =
        if (languages.firstOrNull() == picked) null else listOf(picked) + (languages - picked)

    /**
     * When a keyboard starts: the subtype a person picked while Frog was not running (in another
     * keyboard's switcher, which lists Frog's subtypes too), which Frog then follows as Gboard does.
     * That is the system's [current] one when it is one of Frog's [enabled] subtypes and not the one
     * Frog itself last made current ([lastOwn]). Null when Frog's prefs win: nothing current, another
     * keyboard's subtype, Frog's own last switch, or no record of one (prefs written while Frog was
     * stopped, which then lead); also when Frog's last one is no longer enabled (Settings changed the
     * languages or layouts), as the system may then have moved off it on its own.
     */
    fun pickedWhileAway(current: Int?, lastOwn: Int?, enabled: Collection<Int>): Spec? {
        if (current == null || lastOwn == null || current == lastOwn || current !in enabled || lastOwn !in enabled) return null
        return byId(current)
    }
}

/**
 * Keeps the system's current subtype in step with Frog's languages without mistaking Frog's own
 * switches for a pick. Every subtype change reaches the keyboard (onCurrentInputMethodSubtypeChanged),
 * the ones Frog asked for itself too, a moment later and possibly after a newer request: those echoes,
 * and anything the system does on its own while Frog is updating it (it may move off a subtype Frog
 * just turned off), are not a person's pick. Times are in milliseconds of one monotonic clock.
 */
class SubtypeSwitches(private val quietMs: Long = QUIET_MS) {
    /** The subtype the system has current, as far as Frog knows; null until known. */
    var current: Int? = null
        private set

    private var enabled: Set<Int>? = null

    /** Frog's requests not yet echoed: subtype id and when it was asked for. */
    private val pending = ArrayDeque<Pending>()

    private class Pending(val id: Int, val at: Long)
    private var quietUntil = Long.MIN_VALUE

    /** Records [ids] as the enabled set; true when it differs from the set last given to the system. */
    fun enable(ids: List<Int>, now: Long): Boolean {
        val set = ids.toSet()
        if (set == enabled) return false
        enabled = set
        quietUntil = now + quietMs
        return true
    }

    /** What the system says is current now (a fresh query), when Frog may have lost track. */
    fun actual(id: Int?) {
        current = id
    }

    /** Whether the system must be switched to [id]; if so, it is recorded as Frog's own request. */
    fun switchTo(id: Int, now: Long): Boolean {
        if (current == id) return false
        current = id
        if (pending.size == MAX_PENDING) pending.removeFirst()
        pending.addLast(Pending(id, now))
        quietUntil = now + quietMs
        return true
    }

    /** The system made [id] current: true when a person picked it (follow it), false for Frog's own doing. */
    fun onChanged(id: Int, now: Long): Boolean {
        current = id
        // An echo that never came (the system was on that subtype already, or the keyboard was
        // unbound meanwhile) must not swallow a later pick of the same subtype.
        dropOlderThan(now - ECHO_MS)
        val i = pending.indexOfFirst { it.id == id }
        if (i >= 0) {
            // Frog's request (and any older one the system skipped) has arrived.
            repeat(i + 1) { pending.removeFirst() }
            return false
        }
        return now >= quietUntil
    }

    /**
     * The system dialog is opening: from now on a change is the person's pick. Only a request from
     * the last moment (the switch made just before it opens) may still echo.
     */
    fun pickerOpening(now: Long) {
        quietUntil = Long.MIN_VALUE
        dropOlderThan(now - quietMs)
    }

    private fun dropOlderThan(time: Long) {
        while (pending.isNotEmpty() && pending.first().at < time) pending.removeFirst()
    }

    /** Forgets what the system was told (a new service instance tells it again). */
    fun reset() {
        current = null
        enabled = null
        pending.clear()
        quietUntil = Long.MIN_VALUE
    }

    companion object {
        /** How long after Frog updates the system its own changes keep arriving. */
        const val QUIET_MS = 500L
        /** How long Frog's own request may still echo; older ones were lost. */
        const val ECHO_MS = 2_000L
        private const val MAX_PENDING = 8
    }
}
