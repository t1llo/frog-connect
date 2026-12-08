package xyz.beffa.frog.companion.keyboard

/**
 * The rows of Frog's "Change keyboard" dialog, what holding space (or the globe) opens with two or
 * more languages, listed as Gboard lists its own:
 *
 * 1. Frog's languages in Frog's order, each titled by its language and subtitled by its key layout
 *    ("English (US) / QWERTY", "Español (EE.UU.) / QWERTY (Ñ)"); the current one is the pill.
 * 2. Then every enabled subtype of each other enabled keyboard, titled by the subtype and subtitled by
 *    that keyboard ("English (US) / Gboard"); a keyboard without subtypes is one row, its name.
 *
 * Pure Kotlin: the service reads the system's keyboards into [OtherIme]s and acts on [Target]s.
 */
object ChangeKeyboardModel {

    /** One row: [subtitle] is null for a keyboard listed by its name alone. */
    data class Row(val title: String, val subtitle: String?, val current: Boolean, val target: Target)

    /** What picking a row does. */
    sealed interface Target {
        /** Makes [language] Frog's primary language, typed on [layout]; [subtypeId] is its system subtype ([LanguageSubtypes]). */
        data class Language(val language: SuggestionLanguage, val layout: KeyLayout, val subtypeId: Int) : Target

        /**
         * Switches to another keyboard ([imeId], InputMethodInfo.getId) on its subtype [subtypeId] (its
         * hash code), or on its own choice when null.
         */
        data class OtherKeyboard(val imeId: String, val subtypeId: Int?) : Target
    }

    /** Another enabled keyboard: its id, its name, and its enabled subtypes in the system's order. */
    data class OtherIme(val id: String, val label: String, val subtypes: List<OtherSubtype>)

    /**
     * One of its subtypes: [name] is InputMethodSubtype.getDisplayName, [id] its hash code. Auxiliary
     * ones (voice input) are not keyboards to switch to, as in the system's own picker.
     */
    data class OtherSubtype(val name: String, val id: Int, val auxiliary: Boolean = false)

    /**
     * The dialog's rows: Frog's [languages] (each on [layoutFor], named for [country] as [LanguageSubtypes]
     * does) with [current] as the pill, then the [others] except Frog itself ([selfId]).
     */
    fun rows(
        languages: List<SuggestionLanguage>,
        layoutFor: (SuggestionLanguage) -> KeyLayout,
        current: SuggestionLanguage,
        country: String,
        others: List<OtherIme>,
        selfId: String,
    ): List<Row> {
        val own = languages.distinct().map { language ->
            val spec = LanguageSubtypes.specFor(language, layoutFor(language), country)
            Row(spec.displayName, spec.layout.label, language == current, Target.Language(language, spec.layout, spec.id))
        }
        val rest = others.filter { it.id != selfId }.flatMap { ime ->
            val label = ime.label.trim().ifEmpty { ime.id }
            val keyboards = ime.subtypes.filterNot { it.auxiliary }
            when {
                // Only voice input or the like: not a keyboard (the system's picker leaves it out too).
                ime.subtypes.isNotEmpty() && keyboards.isEmpty() -> emptyList()
                keyboards.isEmpty() -> listOf(Row(label, null, false, Target.OtherKeyboard(ime.id, null)))
                else -> keyboards.map { subtype ->
                    val name = subtype.name.trim()
                    if (name.isEmpty()) {
                        Row(label, null, false, Target.OtherKeyboard(ime.id, subtype.id))
                    } else {
                        Row(name, label, false, Target.OtherKeyboard(ime.id, subtype.id))
                    }
                }
            }
        }
        return own + rest
    }

    /**
     * The languages after [target] was picked: it leads, the others keep their order. Null when it
     * already leads (nothing to change but the dialog).
     */
    fun languagesAfter(languages: List<SuggestionLanguage>, target: Target.Language): List<SuggestionLanguage>? =
        LanguageSubtypes.languagesAfterPick(languages, target.language)
}
