package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The shipped emoji assets stop at Emoji 16.0, like Gboard 15.1's picker (tools/gen_emoji.py,
 * PICKER_MAX_VERSION): nothing from Emoji 17.0 or 18.0 in the grid, the popups, search or the strip.
 */
class EmojiPickerCapTest {
    private val dir = File("src/main/assets/emoji")
    private val catalog get() = ShippedEmoji.catalog

    /** Cells emoji-test 18.0 has above the cap, which the picker used to show where the font drew them. */
    private val removedCells = listOf(
        // Emoji 17.0
        "🫪", // distorted face U+1FAEA
        "🫯", // fight cloud U+1FAEF
        "🧑‍🩰", // ballet dancer U+1F9D1 U+200D U+1FA70
        "🫈", // hairy creature U+1FAC8
        "🛘", // landslide U+1F6D8
        "🫍", // orca U+1FACD
        "🪊", // trombone U+1FA8A
        "🪎", // treasure chest U+1FA8E
        // Emoji 18.0
        "🫫", // U+1FAEB
        "🫹", // U+1FAF9
        "🫺", // U+1FAFA
        "🪋", // U+1FA8B
        "🫌", // U+1FACC
        "🫝", // U+1FADD
        "🛙", // U+1F6D9
        "🪌", // U+1FA8C
        "🪍", // U+1FA8D
    )

    /** Code points new in Emoji 17.0 or 18.0: any sequence holding one is above the cap. */
    private val newCodePoints = setOf(
        0x1FAEA, 0x1FAEF, 0x1FAC8, 0x1F6D8, 0x1FACD, 0x1FA8A, 0x1FA8E,
        0x1FAEB, 0x1FAF9, 0x1FAFA, 0x1FA8B, 0x1FACC, 0x1FADD, 0x1F6D9, 0x1FA8C, 0x1FA8D,
    )

    /** Emoji 17.0 sequences of older code points: toned wrestlers and bunny ears, the ballet dancer. */
    private fun isNewSequence(e: String): Boolean {
        val cps = e.codePoints().toArray()
        val toned = cps.any { it in 0x1F3FB..0x1F3FF }
        return (toned && (cps.first() == 0x1F93C || cps.first() == 0x1F46F)) ||
            (cps.contains(0x200D) && cps.last() == 0x1FA70) ||
            (toned && 0x1F430 in cps && cps.count { it == 0x200D } == 2) // person, rabbit, person
    }

    private fun aboveCap(e: String) = e.codePoints().anyMatch { it in newCodePoints } || isNewSequence(e)

    @Test fun theCatalogHoldsNothingAboveEmoji16() {
        for (e in removedCells) assertNull(e, catalog.cellOf(e))
        val above = catalog.allEmoji().filter(::aboveCap)
        assertTrue(above.joinToString(" "), above.isEmpty())
        // The newest it keeps: the eight Emoji 16.0 cells, with Gboard 15.1.
        val kept = listOf(
            "🫩", // face with bags under eyes U+1FAE9
            "🫆", // fingerprint U+1FAC6
            "🪾", // leafless tree U+1FABE
            "🫜", // root vegetable U+1FADC
            "🫟", // splatter U+1FADF
            "🪉", // harp U+1FA89
            "🪏", // shovel U+1FA8F
            "🇨🇶", // flag: Sark U+1F1E8 U+1F1F6
        )
        for (e in kept) {
            assertEquals(e, catalog.cellOf(e)?.emoji)
        }
    }

    @Test fun searchAliasesAndRelatedPicksHoldNothingAboveEmoji16() {
        val files = dir.listFiles { f -> f.name.endsWith(".txt") && f.name != "NOTICE.txt" }!!.sortedBy { it.name }
        assertEquals(
            listOf("aliases.txt", "emoji.txt", "kw_de.txt", "kw_en.txt", "kw_es.txt", "kw_fr.txt", "kw_it.txt",
                "kw_nl.txt", "kw_pt.txt", "related.txt"),
            files.map { it.name },
        )
        for (file in files) {
            file.readLines().forEachIndexed { i, line ->
                if (line.isEmpty() || line.isCommentLine() || line.startsWith('@')) return@forEachIndexed
                val cols = line.split('\t')
                val emoji = when (file.name) {
                    "emoji.txt" -> line.split(' ')
                    "related.txt" -> cols.drop(1).flatMap { it.split(' ') }.filter { it.isNotEmpty() }
                    else -> cols.take(1)
                }
                for (e in emoji) assertTrue("${file.name}:${i + 1} $e", !aboveCap(e))
            }
        }
        // Search has no line for them either, and still knows the Emoji 16.0 ones.
        val kw = File(dir, "kw_en.txt").readLines().map { it.substringBefore('\t') }.toSet()
        for (e in removedCells) assertTrue(e, e !in kw)
        assertTrue("🫩" in kw) // face with bags under eyes
    }

    @Test fun theStripSkipsDictionaryEmojiAboveTheCap() {
        val order = StripEmoji.orderOf(catalog)
        val trombone = "🪊"
        val trumpet = "🎺"
        val orca = "🫍"
        assertEquals(-1, order.indexOf(trombone))
        // A removed emoji next to an allowed one: the allowed one, whatever the list's order.
        assertEquals(trumpet, StripEmoji.pick(listOf(trombone, trumpet), emptyList(), order) { true })
        assertEquals(trumpet, StripEmoji.pick(listOf(trumpet, trombone), emptyList(), order) { true })
        // Only removed ones: nothing, even where the font could draw them.
        assertNull(StripEmoji.pick(listOf(trombone, orca), emptyList(), order) { true })
        // The dictionary still names the trombone for "trombone"; the strip does not show it.
        val listed = Dictionaries.lexicon("en").emojiFor("trombone")
        assertTrue(listed.toString(), trombone in listed)
        val picked = ShippedEmoji.pick("trombone", listed)
        assertNotEquals(trombone, picked)
        // Whatever it shows instead is in the catalog.
        if (picked != null) assertTrue(picked, order.indexOf(picked) >= 0)
    }
}
