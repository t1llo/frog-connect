package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.ChangeKeyboardModel.OtherIme
import xyz.beffa.frog.companion.keyboard.ChangeKeyboardModel.OtherSubtype
import xyz.beffa.frog.companion.keyboard.ChangeKeyboardModel.Target

/** The rows of Frog's "Change keyboard" dialog: order, titles, the current one, and what each pick does. */
class ChangeKeyboardModelTest {

    private val en = SuggestionLanguage.EN
    private val es = SuggestionLanguage.ES
    private val self = "com.tillo.frogcompanion/xyz.beffa.frog.companion.keyboard.FrogKeyboardService"
    private val gboard = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"

    private fun layouts(prefs: KeyboardPrefs = KeyboardPrefs(MemoryPrefs())): (SuggestionLanguage) -> KeyLayout = prefs::layoutFor

    private fun rows(
        languages: List<SuggestionLanguage>,
        current: SuggestionLanguage = languages.first(),
        others: List<OtherIme> = emptyList(),
        country: String = "US",
        layoutFor: (SuggestionLanguage) -> KeyLayout = layouts(),
    ) = ChangeKeyboardModel.rows(languages, layoutFor, current, country, others, self)

    @Test fun frogsLanguagesComeFirstInFrogsOrderEachWithItsLayout() {
        val gb = OtherIme(gboard, "Gboard", listOf(OtherSubtype("English (US)", 0x1234)))
        val list = rows(listOf(en, es), others = listOf(gb))
        assertEquals(
            listOf("English (US)" to "QWERTY", "Español (EE.UU.)" to "QWERTY (Ñ)", "English (US)" to "Gboard"),
            list.map { it.title to it.subtitle },
        )
        assertEquals(listOf(true, false, false), list.map { it.current })

        // Spanish primary: it leads and is the current one; outside the US it is Spain's Spanish.
        val swapped = rows(listOf(es, en), country = "ES")
        assertEquals(listOf("Español (España)", "English (US)"), swapped.map { it.title })
        assertEquals(listOf(true, false), swapped.map { it.current })
    }

    @Test fun theCurrentRowIsTheOneGivenEvenWhenItIsNotFirst() {
        val list = rows(listOf(en, es, SuggestionLanguage.DE), current = es)
        assertEquals(listOf(false, true, false), list.map { it.current })
        assertEquals(1, list.count { it.current })
        assertEquals("Deutsch (Deutschland)" to "QWERTZ", list[2].title to list[2].subtitle)
    }

    @Test fun aLanguagesOwnLayoutIsItsSubtitle() {
        val prefs = KeyboardPrefs(MemoryPrefs())
        prefs.setLayoutFor(es, KeyLayout.QWERTY)
        prefs.setLayoutFor(SuggestionLanguage.FR, KeyLayout.AZERTY)
        val list = rows(listOf(es, SuggestionLanguage.FR, en, es), layoutFor = layouts(prefs))
        assertEquals(
            listOf("Español (EE.UU.)" to "QWERTY", "Français (France)" to "AZERTY", "English (US)" to "QWERTY"),
            list.map { it.title to it.subtitle },
        )
    }

    @Test fun aFrogPickCarriesItsSubtype() {
        val list = rows(listOf(en, es))
        assertEquals(Target.Language(en, KeyLayout.QWERTY, 1179779329), list[0].target)
        assertEquals(Target.Language(es, KeyLayout.QWERTY_ES, 1179779589), list[1].target)
        for (row in list) {
            val target = row.target as Target.Language
            val spec = LanguageSubtypes.byId(target.subtypeId)!!
            assertEquals(target.language, spec.language)
            assertEquals(target.layout, spec.layout)
            assertEquals(row.title, spec.displayName)
        }
        // Spain's Spanish on QWERTY (Ñ) outside the US.
        assertEquals(1179779845, (rows(listOf(es), country = "ES")[0].target as Target.Language).subtypeId)
    }

    @Test fun aFrogPickLeadsTheLanguages() {
        val languages = listOf(en, SuggestionLanguage.DE, es)
        val list = rows(languages)
        assertEquals(listOf(es, en, SuggestionLanguage.DE), ChangeKeyboardModel.languagesAfter(languages, list[2].target as Target.Language))
        // The current one already leads: nothing to change.
        assertNull(ChangeKeyboardModel.languagesAfter(languages, list[0].target as Target.Language))
    }

    @Test fun otherKeyboardsListEachSubtypeWithTheirIds() {
        val gb = OtherIme(
            gboard,
            "Gboard",
            listOf(OtherSubtype("English (US)", 11), OtherSubtype("Español (EE.UU.)", 22), OtherSubtype("Voice", 33, auxiliary = true)),
        )
        val plain = OtherIme("org.example/.Ime", "Example Keyboard", emptyList())
        val voiceOnly = OtherIme("com.example.voice/.Voice", "Voice typing", listOf(OtherSubtype("English", 44, auxiliary = true)))
        val unnamed = OtherIme("org.other/.Ime", "  ", listOf(OtherSubtype(" ", 55)))
        val list = rows(listOf(en, es), others = listOf(gb, voiceOnly, plain, unnamed)).drop(2)
        assertEquals(
            listOf("English (US)" to "Gboard", "Español (EE.UU.)" to "Gboard", "Example Keyboard" to null, "org.other/.Ime" to null),
            list.map { it.title to it.subtitle },
        )
        assertEquals(
            listOf(
                Target.OtherKeyboard(gboard, 11),
                Target.OtherKeyboard(gboard, 22),
                Target.OtherKeyboard("org.example/.Ime", null),
                Target.OtherKeyboard("org.other/.Ime", 55),
            ),
            list.map { it.target },
        )
        assertTrue(list.none { it.current })
    }

    @Test fun frogItselfIsNeverListedAsAnotherKeyboard() {
        val frog = OtherIme(self, "Frog Keyboard", listOf(OtherSubtype("English (US)", 1179779329)))
        val gb = OtherIme(gboard, "Gboard", listOf(OtherSubtype("English (US)", 7)))
        val list = rows(listOf(en, es), others = listOf(frog, gb))
        assertEquals(3, list.size)
        assertEquals(Target.OtherKeyboard(gboard, 7), list.last().target)
    }
}
