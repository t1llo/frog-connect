package xyz.beffa.frog.companion.keyboard

/**
 * The words whose emoji Frog chose by hand for each language: the keys of `CURATED_EMOJI` in
 * `android/tools/build_dictionaries.py` ("hello" -> 👋 🤗, "pizza" -> 🍕), copied here because the shipped
 * dictionaries do not mark them. CuratedEmojiWordsTest reads the script and fails when the two differ, so
 * a word added there must be added here too.
 *
 * They are the chat words, moods and everyday things people send an emoji for, which is when Gboard shows
 * one while the word is typed ("hello" -> 🤗) although CLDR does not tie it to the word itself
 * ([Lexicon.emojiFor] strict has none for "hello"); see [StripEmoji.forTypedWord].
 */
object CuratedEmojiWords {
    /** Whether [key] (lower case, as [UserHistory.keyOf] gives it) is a curated word of [language]. */
    fun contains(language: String, key: String): Boolean = BY_LANGUAGE[language]?.contains(key) == true

    /** The curated words of each language (for tests). */
    val byLanguage: Map<String, Set<String>> get() = BY_LANGUAGE

    private fun set(words: String): Set<String> = words.trim().split(Regex("\\s+")).toHashSet()

    private val BY_LANGUAGE: Map<String, Set<String>> = mapOf(
        "en" to set(
            """hello hi hey bye love lol haha hahaha lmao thanks thank happy sad sorry ok okay yes no party birthday
               cool kiss night morning sleep tired angry wow omg pizza coffee beer wine cake fire cat dog sun rain snow
               heart congrats congratulations good great please miss hug hugs music money home car christmas frog""",
        ),
        "de" to set(
            """hallo hi hey tschüss liebe danke traurig sorry ok okay ja nein party geburtstag cool kuss nacht morgen
               kaffee bier wein kuchen pizza katze hund sonne regen schnee herz glückwunsch lol haha frosch weihnachten""",
        ),
        "fr" to set(
            """bonjour salut coucou amour merci triste désolé oui non fête anniversaire bisous nuit café bière vin
               gâteau pizza chat chien soleil cœur mdr haha grenouille noël""",
        ),
        "es" to set(
            """hola adiós amor gracias triste perdón sí no fiesta cumpleaños besos beso noche café cerveza vino pastel
               pizza gato perro sol corazón jaja jajaja rana navidad""",
        ),
        "it" to set(
            """ciao amore grazie triste scusa sì no festa compleanno bacio baci notte caffè birra vino torta pizza gatto
               cane sole cuore haha rana natale""",
        ),
        "pt" to set(
            """olá oi tchau amor obrigado obrigada triste desculpa sim não festa aniversário beijo beijos noite café
               cerveja vinho bolo pizza gato cachorro sol coração kkk kkkk sapo natal""",
        ),
        "nl" to set(
            """hallo hoi doei liefde bedankt dank verdrietig sorry ja nee feest verjaardag kus nacht koffie bier wijn
               taart pizza kat hond zon hart haha kikker kerst""",
        ),
    )
}
