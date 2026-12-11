package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** [CuratedEmojiWords] is the Kotlin copy of `CURATED_EMOJI` in tools/build_dictionaries.py: they never drift. */
class CuratedEmojiWordsTest {
    /** The keys of each language in the script's `CURATED_EMOJI`, read from its source. */
    private fun scriptKeys(): Map<String, Set<String>> {
        val script = listOf("../tools/build_dictionaries.py", "tools/build_dictionaries.py", "android/tools/build_dictionaries.py")
            .map(::File).firstOrNull { it.exists() } ?: error("build_dictionaries.py not found from ${File(".").absolutePath}")
        val source = script.readText()
        val start = source.indexOf("\nCURATED_EMOJI = {\n")
        assertTrue("CURATED_EMOJI not found", start >= 0)
        val end = source.indexOf("\n}\n", start)
        val body = source.substring(start, end)
        val language = Regex("""^ {4}'([a-z]{2})': \{$""")
        val entry = Regex("""'([^']+)':\s*'""")
        val keys = LinkedHashMap<String, MutableSet<String>>()
        var current: MutableSet<String>? = null
        for (line in body.lines()) {
            val lang = language.find(line)
            if (lang != null) {
                current = keys.getOrPut(lang.groupValues[1]) { LinkedHashSet() }
                continue
            }
            val set = current ?: continue
            for (m in entry.findAll(line)) set.add(m.groupValues[1])
        }
        return keys
    }

    @Test fun matchesTheScriptsCuratedEmoji() {
        val script = scriptKeys()
        assertEquals(setOf("en", "de", "fr", "es", "it", "pt", "nl"), script.keys)
        assertTrue(script.getValue("en").containsAll(listOf("hello", "lol", "frog")))
        assertEquals(script, CuratedEmojiWords.byLanguage)
    }

    @Test fun looksUpByLanguage() {
        assertTrue(CuratedEmojiWords.contains("en", "hello"))
        assertTrue(CuratedEmojiWords.contains("de", "tschüss"))
        assertFalse(CuratedEmojiWords.contains("de", "hello"))
        assertFalse(CuratedEmojiWords.contains("en", "yo"))
        assertFalse(CuratedEmojiWords.contains("xx", "hello"))
    }
}
