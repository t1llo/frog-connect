package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frog's Mac page, laid out in the clipboard panel's language ([MacPageModel], drawn by [ClipPanel]). */
class MacPageModelTest {
    private fun mac(id: String, time: Long, text: String = "clip $id") = ClipEntry(id = id, text = text, timeMillis = time, fromMac = true)
    private fun phone(id: String, time: Long) = ClipEntry(id = id, text = "phone $id", timeMillis = time)

    private fun page(
        paired: Boolean = true,
        clips: List<ClipEntry> = emptyList(),
        clip: String? = "Call Anna back",
        sendCopies: Boolean = true,
        connected: Boolean = true,
        name: String? = "My Mac",
    ) = MacPageModel.Page(paired, name, connected, sendCopies, clip, clips)

    @Test fun pairedPageHasTheClipboardsSections() {
        val p = page(clips = listOf(mac("a", 2), mac("b", 1)))
        assertEquals(
            listOf(MacPageModel.Section.SEND, MacPageModel.Section.FROM_MAC, MacPageModel.Section.TIPS),
            MacPageModel.sections(p),
        )
        // Every section has one label, like the clipboard's "RECENT", "PINNED" and "TIPS".
        assertEquals("SEND TO MAC", MacPageModel.label(MacPageModel.Section.SEND, p))
        assertEquals("FROM YOUR MAC", MacPageModel.label(MacPageModel.Section.FROM_MAC, p))
        assertEquals("TIPS", MacPageModel.label(MacPageModel.Section.TIPS, p))
        assertEquals("My Mac", MacPageModel.title(p))
    }

    @Test fun withoutMacClipsTheTipsFollowTheSendTile() {
        val p = page(name = null)
        assertEquals(listOf(MacPageModel.Section.SEND, MacPageModel.Section.TIPS), MacPageModel.sections(p))
        assertEquals("Mac", MacPageModel.title(p))
        // The tips say where Mac clips come from and what the header switch does, in its state.
        val tips = MacPageModel.tips(p)
        assertEquals(listOf(ClipPanelModel.TipIcon.TOGGLE, ClipPanelModel.TipIcon.MAC), tips.map { it.icon })
        assertEquals(MacPageModel.SENDING_TIP, tips[0].text)
        assertEquals(MacPageModel.NOT_SENDING_TIP, MacPageModel.tips(page(sendCopies = false))[0].text)
        assertEquals(MacPageModel.FROM_MAC_TIP, tips[1].text)
    }

    @Test fun theConnectionShowsOnlyWhenItNeedsAction() {
        // Connected: the green Mac button says so; the page has no status line or connection tip.
        val on = page(connected = true)
        assertTrue(!MacPageModel.showsConnection(on))
        val onLabels = MacPageModel.layout(on).filterIsInstance<MacPageModel.Block.Label>().map { it.text }
        assertEquals(listOf("SEND TO MAC", "TIPS"), onLabels)
        assertTrue(onLabels.none { it.contains("CONNECTED") })
        assertTrue(MacPageModel.tips(on).none { it.text.contains("offline") })
        // Paired but not connected: still one label per section, and the first tip names the Mac.
        val off = page(connected = false)
        assertTrue(MacPageModel.showsConnection(off))
        assertEquals(onLabels, MacPageModel.layout(off).filterIsInstance<MacPageModel.Block.Label>().map { it.text })
        val tips = MacPageModel.tips(off)
        assertEquals(listOf(ClipPanelModel.TipIcon.MAC, ClipPanelModel.TipIcon.TOGGLE, ClipPanelModel.TipIcon.MAC), tips.map { it.icon })
        assertEquals("My Mac is offline.", tips[0].text)
        assertEquals("Your Mac is offline.", MacPageModel.tips(page(connected = false, name = " ")).first().text)
        // Not paired: the pill asks for pairing.
        assertTrue(MacPageModel.showsConnection(page(paired = false)))
    }

    @Test fun sendToMacTakesTheRecentLabelsPlace() {
        // The first label is the page's only one above the send tile, at the clipboard's "RECENT" baseline.
        val blocks = MacPageModel.layout(page(connected = false))
        assertEquals(MacPageModel.Block.Label("SEND TO MAC", ClipPanelModel.LABEL_FIRST_BASELINE_DP), blocks[0])
        assertTrue(blocks[1] is MacPageModel.Block.Wide)
    }

    @Test fun theSendCardSpansBothColumns() {
        // One card across both columns, not a lone grid tile beside an empty column.
        val blocks = MacPageModel.layout(page())
        assertEquals(MacPageModel.Block.Wide(MacPageModel.Tile.Send("Call Anna back", MacPageModel.Tap.Send)), blocks[1])
        assertTrue(blocks.filterIsInstance<MacPageModel.Block.Grid>().none { g -> g.tiles.any { it is MacPageModel.Tile.Send } })
        // At 1080 px and 3 px per dp (20 px margins, a 28 px gutter): x 20-1060, where the two tip
        // columns below span 20-526 and 554-1060.
        val w = 1080
        val margin = 20f
        val gutter = 28f
        assertEquals(20, ClipPanelModel.cardLeft(w, margin, gutter, column = 0, wide = true))
        assertEquals(1040, ClipPanelModel.cardWidth(w, margin, gutter, wide = true))
        assertEquals(20, ClipPanelModel.cardLeft(w, margin, gutter, column = 0, wide = false))
        assertEquals(506, ClipPanelModel.cardWidth(w, margin, gutter, wide = false))
        assertEquals(554, ClipPanelModel.cardLeft(w, margin, gutter, column = 1, wide = false))
        // Its icon is a 24 dp (72 px) box, and the text keeps clear of it.
        assertEquals(72f, MacPageModel.SEND_ICON_DP * 3f, 0f)
        assertTrue(MacPageModel.SEND_TEXT_END_DP >= MacPageModel.SEND_ICON_INSET_DP + MacPageModel.SEND_ICON_DP)
    }

    @Test fun unpairedPageIsThePillAndOneTip() {
        val p = page(paired = false, clips = listOf(mac("a", 1)), name = "Old Mac")
        assertEquals(listOf(MacPageModel.Section.PAIR, MacPageModel.Section.TIPS), MacPageModel.sections(p))
        assertNull(MacPageModel.label(MacPageModel.Section.PAIR, p))
        val tips = MacPageModel.tips(p)
        assertEquals(1, tips.size)
        assertEquals(ClipPanelModel.TipIcon.PAIR, tips[0].icon)
        assertEquals("Mac", MacPageModel.title(p))
        // Laid out: the pill first (no label over it), then the TIPS label and its one tip card.
        assertEquals(
            listOf(
                MacPageModel.Block.PairPill,
                MacPageModel.Block.Label("TIPS", ClipPanelModel.LABEL_NEXT_BASELINE_DP),
                MacPageModel.Block.Grid(listOf(MacPageModel.Tile.TipCard(tips[0]))),
            ),
            MacPageModel.layout(p),
        )
    }

    @Test fun pairedLayoutIsLabelsAndClipboardGrids() {
        val clips = listOf(mac("a", 3), mac("b", 2), mac("c", 1))
        val p = page(clips = clips)
        val blocks = MacPageModel.layout(p)
        val first = ClipPanelModel.LABEL_FIRST_BASELINE_DP
        val next = ClipPanelModel.LABEL_NEXT_BASELINE_DP
        assertEquals(
            listOf(
                MacPageModel.Block.Label("SEND TO MAC", first),
                MacPageModel.Block.Wide(MacPageModel.Tile.Send("Call Anna back", MacPageModel.Tap.Send)),
                MacPageModel.Block.Label("FROM YOUR MAC", next),
                MacPageModel.Block.Grid(clips.map { MacPageModel.Tile.Clip(it) }),
                MacPageModel.Block.Label("TIPS", next),
                MacPageModel.Block.Grid(MacPageModel.tips(p).map { MacPageModel.Tile.TipCard(it) }),
            ),
            blocks,
        )
        // No pill on a paired page; the send card spans both columns, every other tile sits in the clipboard's two.
        assertTrue(blocks.none { it == MacPageModel.Block.PairPill })
        val fromMac = blocks[3] as MacPageModel.Block.Grid
        val h = ClipPanelModel.cardHeightDp(1, ClipPanelModel.CLIP_FIRST_BASELINE_DP).toInt()
        val n = fromMac.tiles.size
        val columns = IntArray(n)
        val tops = IntArray(n)
        ClipPanelModel.place(IntArray(n) { h }, n, 8, columns, tops)
        assertEquals(listOf(0, 1, 0), columns.toList())
        // Nothing to send: the send tile says so and has no tap.
        val empty = MacPageModel.layout(page(clip = null))
        assertEquals(MacPageModel.Block.Wide(MacPageModel.Tile.Send(MacPageModel.NO_CLIP_TEXT, null)), empty[1])
        // Without Mac clips there is no FROM YOUR MAC label or grid.
        assertTrue(empty.none { it is MacPageModel.Block.Label && it.text == "FROM YOUR MAC" })
    }

    @Test fun theLaidOutMacTileTapPastesAndTheSendTileSends() {
        val clip = mac("a", 1, text = "from the Mac")
        val blocks = MacPageModel.layout(page(clips = listOf(clip)))
        val tiles = blocks.filterIsInstance<MacPageModel.Block.Grid>().flatMap { it.tiles } +
            blocks.filterIsInstance<MacPageModel.Block.Wide>().map { it.tile }
        val listener = RecordingListener()
        MacPageModel.dispatch(tiles.filterIsInstance<MacPageModel.Tile.Clip>().single().tap, listener)
        assertSame(clip, listener.pasted)
        assertEquals(0, listener.sends)
        MacPageModel.dispatch(tiles.filterIsInstance<MacPageModel.Tile.Send>().single().tap!!, listener)
        assertEquals(1, listener.sends)
    }

    @Test fun theSendPreviewIsReadAgainOnlyWhenTheClipboardChanges() {
        val cache = MacPageModel.PreviewCache()
        var reads = 0
        fun read(text: String?): () -> String? = { reads++; text }
        // Copy A, open the page: read once; refreshes with the same clip do not read it again.
        assertEquals("A", cache.get(100L, read("A")))
        assertEquals("A", cache.get(100L, read("ignored")))
        assertEquals(1, reads)
        // Copy B while the page is open: the next refresh shows (and so sends) B.
        assertEquals("B", cache.get(200L, read("B")))
        assertEquals(2, reads)
        // The clipboard cleared: nothing to send, then a new copy is read.
        assertNull(cache.get(null, read("never")))
        assertEquals(2, reads)
        assertEquals("C", cache.get(200L, read("C")))
        // A clip without a timestamp is read every time.
        assertEquals("D", cache.get(0L, read("D")))
        assertEquals("E", cache.get(0L, read("E")))
        assertEquals(5, reads)
    }

    @Test fun fromYourMacListsOnlyTheMacsClipsNewestFirstAtTheClipboardsCap() {
        val entries = listOf(phone("p1", 50), mac("old", 10), mac("new", 30), phone("p2", 40), mac("mid", 20))
        assertEquals(listOf("new", "mid", "old"), MacPageModel.macClips(entries).map { it.id })
        val many = (1..60).map { mac("m$it", it.toLong()) }
        val shown = MacPageModel.macClips(many)
        assertEquals(ClipPanelModel.MAX_CLIPS, shown.size)
        assertEquals("m60", shown.first().id)
    }

    @Test fun tilesFillTheClipboardsTwoColumns() {
        // The page's tiles use the clipboard's staggered grid: each goes to the shorter column.
        val h = ClipPanelModel.cardHeightDp(1, ClipPanelModel.CLIP_FIRST_BASELINE_DP).toInt()
        val heights = intArrayOf(h, h, h, h, h)
        val columns = IntArray(5)
        val tops = IntArray(5)
        val gap = 8
        val total = ClipPanelModel.place(heights, 5, gap, columns, tops)
        assertEquals(listOf(0, 1, 0, 1, 0), columns.toList())
        assertEquals(listOf(0, 0, h + gap, h + gap, 2 * (h + gap)), tops.toList())
        assertEquals(3 * h + 2 * gap, total)
    }

    @Test fun aFromYourMacTileTapPastes() {
        val clip = mac("a", 1, text = "from the Mac")
        val listener = RecordingListener()
        MacPageModel.dispatch(MacPageModel.clipTap(clip), listener)
        assertSame(clip, listener.pasted)
        assertEquals(0, listener.sends)
        assertEquals(0, listener.opens)
    }

    @Test fun theSendTileSendsAndIsOffWithNothingToSend() {
        val listener = RecordingListener()
        val tap = MacPageModel.sendTap(page(clip = "Call Anna back"))
        assertEquals(MacPageModel.Tap.Send, tap)
        MacPageModel.dispatch(tap!!, listener)
        assertEquals(1, listener.sends)
        assertNull(listener.pasted)
        // Nothing on the clipboard: the tile is drawn disabled and does nothing.
        assertNull(MacPageModel.sendTap(page(clip = null)))
        // The pill opens Frog, where pairing happens.
        MacPageModel.dispatch(MacPageModel.Tap.Pair, listener)
        assertEquals(1, listener.opens)
    }

    private class RecordingListener : QuickPanel.Listener {
        var pasted: ClipEntry? = null
        var sends = 0
        var opens = 0
        override fun onPickKeyLayout(layout: KeyLayout) = Unit
        override fun onToggleSuggestionLanguage(language: SuggestionLanguage) = Unit
        override fun onSwitchSystemKeyboard() = Unit
        override fun onCloseQuickPanel() = Unit
        override fun onSendClipboardToMac() { sends++ }
        override fun onOpenFrog() { opens++ }
        override fun onPickClip(entry: ClipEntry) { pasted = entry }
    }

    // The tips' fold, in px at 3 px per dp: the panel's list is 570 px tall at the default height and
    // a tip's text starts 140 px under its card's top.
    private fun gap(cardsTop: Int, vararg cards: Pair<Int, Int>, viewport: Int = 570) = MacPageModel.tipsGap(
        viewport, cardsTop,
        cards.map { it.first }.toIntArray(), cards.map { it.second }.toIntArray(), cards.size,
        textTop = 140, margin = 36, fold = 114,
    )

    @Test fun shortTipsFitWholeUnderTheSendTile() {
        // Under a one-line send tile the cards start 284 px down; one-line tips (238 px) end 48 px
        // (16 dp) above the edge, so nothing moves.
        assertEquals(0, gap(284, 0 to 238, 0 to 238))
        // Every tip on a connected Mac's page is short enough for one line in a card (about 22 characters).
        for (tip in MacPageModel.tips(page()) + MacPageModel.tips(page(sendCopies = false))) {
            assertTrue(tip.text, tip.text.length <= 22)
        }
    }

    @Test fun tipsThatWouldBeSlicedGoUnderTheFold() {
        // Two-line tips miss the 12 dp margin, so the edge moves to just under their icons (114 px under
        // the cards' top), as Gboard's tips sit at its fold.
        assertEquals(570 - 114 - 284, gap(284, 0 to 238, 0 to 302))
        // A two-line send tile (cards 348 px down) cuts even one-line tips.
        assertEquals(570 - 114 - 348, gap(348, 0 to 238, 0 to 238))
        // Pushed down, no card is sliced any more.
        val pushed = 284 + gap(284, 0 to 238, 0 to 302)
        assertEquals(0, gap(pushed, 0 to 238, 0 to 302))
    }

    @Test fun aCardWhoseTextIsWhollyBelowTheEdgeIsNotSliced() {
        // A third tip starting 262 px into the grid shows only its top below the first row: fine.
        assertEquals(0, gap(284, 0 to 238, 0 to 238, 262 to 238))
        // Cards already starting at the fold need no space; an empty or unmeasured list neither.
        assertEquals(0, gap(500, 0 to 302))
        assertEquals(0, gap(284, viewport = 0))
        assertEquals(0, gap(284))
    }

    @Test fun aLowerCardThatWouldBeSlicedMovesOnlyItselfToTheFold() {
        // A taller list (number row on, a taller Resize setting): the first row fits with room to spare,
        // the third card (262 px into the grid) would be cut through its text. Only it goes to the fold:
        // the space puts the edge 114 px under its own top, not under the first row's.
        val gap = gap(284, 0 to 238, 0 to 238, 262 to 238, viewport = 735)
        assertEquals(735 - 114 - (284 + 262), gap)
        // The first row is still whole with its margin; the third card's text is under the edge.
        assertTrue(284 + gap + 238 <= 735 - 36)
        assertTrue(284 + gap + 262 + 140 >= 735)
        // And nothing is cut any more with that space.
        assertEquals(0, gap(284 + gap, 0 to 238, 0 to 238, 262 to 238, viewport = 735))
        // Taller still, the third card fits with its margin too: nothing moves.
        assertEquals(0, gap(284, 0 to 238, 0 to 238, 262 to 238, viewport = 820))
    }

    @Test fun aPushThatBringsAHigherCardToTheEdgeTakesThatCardsFold() {
        // A tall first-row card (four lines, 430 px) ends just inside the margin; the third card, 262 px
        // into the grid under the short one, would be cut. Pushing to the third card's fold would bring
        // the tall card to the edge mid-text, so the space is the tall card's fold instead.
        val gap = gap(284, 0 to 430, 0 to 238, 262 to 238, viewport = 750)
        assertEquals(750 - 114 - 284, gap)
        assertEquals(0, gap(284 + gap, 0 to 430, 0 to 238, 262 to 238, viewport = 750))
    }

    @Test fun thePairTipFitsUnderThePill() {
        // Unpaired: the pill ends 131 px down, the tip card starts 223 px down; two lines (302 px) end
        // 45 px above the edge.
        assertEquals(0, gap(223, 0 to 302))
        assertTrue(MacPageModel.PAIR_TIP.length <= 44)
    }
}
