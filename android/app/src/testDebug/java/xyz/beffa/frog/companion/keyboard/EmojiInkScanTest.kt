package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmojiInkScanTest {
    private val white = 0xFFFFFFFF.toInt()
    private val dark = 0xFF0D0E13.toInt()

    private fun canvas(w: Int, h: Int, bg: Int) = IntArray(w * h) { bg }

    @Test fun emptyWindowHasNoInk() {
        assertNull(EmojiInkScan.scan(canvas(8, 4, white), 8, white, 0, 8, 0, 4))
    }

    @Test fun extentsAreInclusiveAndInBitmapCoordinates() {
        val px = canvas(10, 5, white)
        px[1 * 10 + 3] = 0xFF000000.toInt()
        px[3 * 10 + 6] = 0xFF000000.toInt()
        val ink = EmojiInkScan.scan(px, 10, white, 0, 10, 0, 5)!!
        assertEquals(3, ink.left)
        assertEquals(6, ink.right)
        assertEquals(1, ink.top)
        assertEquals(3, ink.bottom)
        assertEquals(4.5, ink.centroid, 1e-9)
    }

    @Test fun faintFringeCountsTowardsTheCentroidButNotTheEdges() {
        val px = canvas(10, 1, white)
        px[2] = 0xFFF0F0F0.toInt() // 15 off white: under the threshold
        px[5] = 0xFF000000.toInt()
        val ink = EmojiInkScan.scan(px, 10, white, 0, 10, 0, 1)!!
        assertEquals(5, ink.left)
        assertEquals(5, ink.right)
        assertEquals((15 * 2 + 255 * 5) / 270.0, ink.centroid, 1e-9)
    }

    @Test fun differenceIsTheLargestChannelAgainstTheBackground() {
        val px = canvas(4, 1, dark)
        px[1] = 0xFF0D0E13.toInt() + 25 // blue 25 above the dark grid: ink
        px[2] = 0xFF0D0E13.toInt() + (24 shl 16) // red 24 above: not ink
        val ink = EmojiInkScan.scan(px, 4, dark, 0, 4, 0, 1)!!
        assertEquals(1, ink.left)
        assertEquals(1, ink.right)
    }

    @Test fun onlyTheWindowIsScanned() {
        val px = canvas(10, 3, white)
        px[0] = 0xFF000000.toInt()
        px[2 * 10 + 9] = 0xFF000000.toInt()
        px[1 * 10 + 4] = 0xFF000000.toInt()
        val ink = EmojiInkScan.scan(px, 10, white, 1, 9, 1, 2)!!
        assertEquals(4, ink.left)
        assertEquals(4, ink.right)
    }

    @Test fun codePointsSpellSurrogatesSelectorsAndJoiners() {
        assertEquals("1F600", EmojiInkScan.codePoints("😀"))
        assertEquals("1F636 200D 1F32B FE0F", EmojiInkScan.codePoints("😶‍🌫️"))
        assertEquals("", EmojiInkScan.codePoints(""))
    }

    @Test fun gridTakesTheGroupsDrawableCellsInOrder() {
        val catalog = EmojiCatalog(
            listOf(
                EmojiCatalog.Category(EmojiCatalog.Group.SMILEYS, listOf("a", "b").map { EmojiCatalog.Cell(it, emptyList()) }),
                EmojiCatalog.Category(EmojiCatalog.Group.PEOPLE, listOf("p", "q", "r", "s").map { EmojiCatalog.Cell(it, emptyList()) }),
            ),
        )
        assertEquals(listOf("p", "r"), EmojiInkScan.gridOf(catalog, EmojiCatalog.Group.PEOPLE, 2) { it != "q" })
        assertEquals(emptyList<String>(), EmojiInkScan.gridOf(catalog, EmojiCatalog.Group.FLAGS, 54) { true })
    }
}
