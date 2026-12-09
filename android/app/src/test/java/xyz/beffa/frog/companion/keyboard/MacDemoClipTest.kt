package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The debug demo's Mac clip on the Mac page ([MacDemoClip]). */
class MacDemoClipTest {

    private fun mac(text: String, at: Long) = ClipEntry(id = "m$at", text = text, timeMillis = at, fromMac = true)

    @Test
    fun demoClipComesFirstWithoutRepeatingItsText() {
        val clips = listOf(mac("Call Anna back", 3L), mac("Dinner at 8?", 2L), mac("Meeting", 1L))
        val page = MacDemoClip.merged(clips, "Dinner at 8?", now = 10L)
        assertEquals(listOf("Dinner at 8?", "Call Anna back", "Meeting"), page.map { it.text })
        assertEquals(MacDemoClip.ID, page.first().id)
        assertTrue(page.first().fromMac)
        // Still at most the clipboard's count.
        val many = (1..ClipPanelModel.MAX_CLIPS + 3).map { mac("clip $it", it.toLong()) }
        assertEquals(ClipPanelModel.MAX_CLIPS, MacDemoClip.merged(many, "Dinner at 8?", 0L).size)
    }

    @Test
    fun nothingChangesWithoutADemoClip() {
        val clips = listOf(mac("Call Anna back", 3L))
        assertSame(clips, MacDemoClip.merged(clips, null, 10L))
        assertSame(clips, MacDemoClip.merged(clips, " ", 10L))
        assertEquals(listOf("Dinner at 8?"), MacDemoClip.merged(emptyList(), "Dinner at 8?", 10L).map { it.text })
    }

    @Test
    fun theClipIsKeptWhileTheDemoLivesAndDroppedWhenItEnds() {
        // Handed out once, then kept across fields while the demo is on.
        assertEquals("Dinner at 8?", MacDemoClip.kept(null, "Dinner at 8?", live = true))
        assertEquals("Dinner at 8?", MacDemoClip.kept("Dinner at 8?", null, live = true))
        // A newer demo clip replaces it.
        assertEquals("Lunch?", MacDemoClip.kept("Dinner at 8?", "Lunch?", live = true))
        // The demo ended: gone, and not back when a later demo starts without a clip.
        assertNull(MacDemoClip.kept("Dinner at 8?", null, live = false))
        assertNull(MacDemoClip.kept(null, null, live = true))
    }
}
