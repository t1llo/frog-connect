package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gboard's menu, measured at 1080 px and 480 dpi (3 px per dp) with the keyboard top at y = 1515. */
class FeaturesMenuLayoutTest {
    private val density = 3f
    private val keyboardTop = 1515f

    @Test fun topRowSitsOnTheStripsContentRow() {
        // Gboard's pinned tiles fill y 1533-1628 at x = 539: centred at 1580.5, the strip row's centre.
        val stripRowCenter = KeyboardGeometry.STRIP_ROW_CENTER_DP * density
        val cy = FeaturesMenuLayout.rowCenterY(stripRowCenter)
        assertEquals(stripRowCenter, cy, 0f)
        val tileH = FeaturesMenuLayout.TOP_TILE_HEIGHT_DP * density
        assertEquals(1533f, keyboardTop + cy - tileH / 2f, 0.5f)
        assertEquals(1628f, keyboardTop + cy + tileH / 2f - 1f, 0.5f)
    }

    @Test fun labelsAndHintAreGboardsSize() {
        // Cap heights at 3 px per dp, for a face whose caps are 0.716 em (Google Sans): Gboard's tile
        // labels have 23.5 px caps and its hint 25.7 px.
        val cap = 0.716f
        assertEquals(23.5f, FeaturesMenuLayout.LABEL_SP * density * cap, 0.5f)
        assertEquals(25.7f, FeaturesMenuLayout.HINT_SP * density * cap, 0.5f)
        assertEquals(30f, FeaturesMenuLayout.TIP_SP * density * cap, 0.5f)
        // Both are clearly smaller than the 12.5 and 13.5 sp they replaced.
        assertTrue(FeaturesMenuLayout.LABEL_SP / 12.5f < 0.9f)
        assertTrue(FeaturesMenuLayout.HINT_SP / 13.5f < 0.9f)
        // The hint's caps centre on Gboard's y = 1697.8, below the 52 dp bar.
        val capCentre = keyboardTop + KeyboardGeometry.STRIP_DP * density + FeaturesMenuLayout.HINT_CAP_CENTER_DP * density
        assertEquals(1697.8f, capCentre, 0.5f)
    }

    @Test fun hintTrackingClosesTheCaptionToGboardsWidth() {
        // At 12 sp (36 px) with no tracking the bundled face set "Hold and drag to customize" from
        // x 303 to 778 (476 px of ink), Gboard from 311 to 770 (460 px), with the same ink mass.
        val text = "Hold and drag to customize"
        val size = FeaturesMenuLayout.HINT_SP * density
        val width = 476f + FeaturesMenuLayout.trackingDelta(text.length, size, FeaturesMenuLayout.HINT_LETTER_SPACING)
        assertEquals(460f, width, 1f)
        // Centred on the menu, both edges move in by half of that, onto Gboard's within 1 px.
        val left = 303f + (476f - width) / 2f
        assertEquals(311f, left, 1f)
    }

    @Test fun tipShowsOnTheFirstOpenOnlyAndDuringDrags() {
        // The first open shows it; the service then remembers it was seen (Gboard's second open,
        // menu dark, has no tip), whether or not the bar was customised.
        var seen = false
        fun open(): Boolean = FeaturesMenuLayout.showTip(seenBefore = seen, dragging = false).also { seen = true }
        assertTrue(open())
        assertFalse(open())
        assertFalse(open())
        // Every drag brings it back to name the slot under the finger.
        assertTrue(FeaturesMenuLayout.showTip(seenBefore = true, dragging = true))
        assertTrue(FeaturesMenuLayout.showTip(seenBefore = false, dragging = true))
    }

    @Test fun tipOpenMarksItSeenAndARebuildKeepsIt() {
        // First open ever: the tip shows and is stored as seen.
        var stored = false
        var thisOpen = false
        fun open(reopen: Boolean): Boolean {
            val t = FeaturesMenuLayout.tipOnOpen(stored, reopen, thisOpen)
            stored = t.shown
            thisOpen = t.enabled
            return t.enabled
        }
        assertTrue(open(reopen = false))
        assertTrue(stored)
        // The keyboard is rebuilt under that same open (resize, theme change): the tip stays.
        assertTrue(open(reopen = true))
        assertTrue(open(reopen = true))
        // The next real open has none, and a rebuild under it does not bring it back.
        assertFalse(open(reopen = false))
        assertFalse(open(reopen = true))
        assertFalse(open(reopen = false))
    }

    @Test fun tipCountsAsSeenForBarsCustomisedBeforeTheFlag() {
        assertTrue(FeaturesMenuLayout.tipSeen(stored = null, customized = true))
        assertFalse(FeaturesMenuLayout.tipSeen(stored = null, customized = false))
        // Once stored, the flag wins either way.
        assertTrue(FeaturesMenuLayout.tipSeen(stored = true, customized = false))
        assertFalse(FeaturesMenuLayout.tipSeen(stored = false, customized = true))
    }

    @Test fun gridHasNoLanguagesTile() {
        // Gboard's grid: Floating, Resize, Emoji after the two pinned tools; no Languages, no Undo.
        val tiles = FeaturesMenuLayout.gridTools(ToolbarConfig.DEFAULT)
        assertFalse(ToolbarTool.LANGUAGES in tiles)
        assertFalse(ToolbarTool.MAC in tiles)
        assertFalse(ToolbarTool.UNDO in tiles)
        assertEquals(listOf(ToolbarTool.FLOATING, ToolbarTool.RESIZE, ToolbarTool.EMOJI), tiles)
    }

    @Test fun tipStaysInsideTheMenuAndPointsAtItsSlot() {
        val width = 1080f
        val margin = FeaturesMenuLayout.TIP_MARGIN_DP * density
        val body = 488f // Gboard's tip, x 585-1072
        // The tip names the round slot at the right end, as Gboard's names its mic (x 960-1061).
        val leftAnchor = FeaturesMenuLayout.LEFT_ANCHOR_DP * density
        val rightAnchor = width - FeaturesMenuLayout.RIGHT_ANCHOR_INSET_DP * density
        val anchorX = FeaturesMenuLayout.slotCenterX(FeaturesMenuLayout.tipSlot(dragging = false, hoverSlot = -1), leftAnchor, rightAnchor)
        assertEquals(1010.5f, anchorX, 0.5f)
        assertEquals(rightAnchor, anchorX, 0.01f)
        // Over it the body is pushed in from the right edge, to Gboard's x 585-1072, with the
        // pointer still under the body.
        val left = FeaturesMenuLayout.tipLeft(anchorX = anchorX, bodyWidth = body, width = width, margin = margin)
        assertEquals(585f, left, 1.5f)
        assertTrue(anchorX in left..(left + body))
        // In the middle it is centred on the slot.
        assertEquals(540f - body / 2f, FeaturesMenuLayout.tipLeft(540f, body, width, margin), 0f)
        // At the far left it is kept off the edge.
        assertEquals(margin, FeaturesMenuLayout.tipLeft(20f, body, width, margin), 0f)
        // A menu narrower than the tip pins it to the left margin.
        assertEquals(margin, FeaturesMenuLayout.tipLeft(100f, body, 300f, margin), 0f)
        // Its text, tracked out from the r06 capture's 368 px to Gboard's 388 px (within 2 px).
        val text = FeaturesMenuLayout.TIP_TEXT
        val tracked = 368f + FeaturesMenuLayout.trackingDelta(text.length, FeaturesMenuLayout.TIP_SP * density, FeaturesMenuLayout.TIP_LETTER_SPACING)
        assertEquals(388f, tracked, 2f)
        // Gboard's body is 38 dp tall and ends 8 dp above the keyboard (y 1377-1490).
        assertEquals(114f, FeaturesMenuLayout.TIP_HEIGHT_DP * density, 0.5f)
        assertEquals(keyboardTop - 1491f, FeaturesMenuLayout.TIP_GAP_DP * density, 1f)
    }

    @Test fun slotsFollowTheBarsPitch() {
        // The strip's 7 positions between the back circle and the Mac button: slots 1-5 in between.
        val leftAnchor = 68.5f
        val rightAnchor = 1010.5f
        val pitch = (rightAnchor - leftAnchor) / 6f
        for (i in 0 until ToolbarConfig.SLOTS) {
            assertEquals(leftAnchor + pitch * (i + 1), FeaturesMenuLayout.slotCenterX(i, leftAnchor, rightAnchor), 0.01f)
        }
    }

    @Test fun tipNamesTheHoveredSlotWhileDragging() {
        val round = ToolbarConfig.ROUND_SLOT
        assertEquals(round, FeaturesMenuLayout.tipSlot(dragging = false, hoverSlot = -1))
        assertEquals(round, FeaturesMenuLayout.tipSlot(dragging = false, hoverSlot = 1))
        assertEquals(1, FeaturesMenuLayout.tipSlot(dragging = true, hoverSlot = 1))
        assertEquals(round, FeaturesMenuLayout.tipSlot(dragging = true, hoverSlot = -1))
        assertEquals(round, FeaturesMenuLayout.tipSlot(dragging = true, hoverSlot = round))
        assertEquals(round, FeaturesMenuLayout.tipSlot(dragging = true, hoverSlot = round + 1))
    }

    @Test fun tipRingsTheRoundSlotLikeGboardsMic() {
        // menu__gboard__light: the mic disc spans x 960-1061, y 1530-1631 (centre (1010.5, 1580.5),
        // radius 51); its ring is a light band from x 960 to 965 inside the disc (to radius 45) and a
        // fainter one from 945 to 959 outside it (to radius 66), the same either side and vertically
        // (y 1515-1529 above, 1632-1646 below). menu__gboard__dark (no tip) has the same disc,
        // x 960-1061 and y 1530-1631.
        val slot = FeaturesMenuLayout.tipSlot(dragging = false, hoverSlot = -1)
        assertEquals(ToolbarConfig.ROUND_SLOT, slot)
        val width = 1080f
        val cx = FeaturesMenuLayout.slotCenterX(slot, FeaturesMenuLayout.LEFT_ANCHOR_DP * density, width - FeaturesMenuLayout.RIGHT_ANCHOR_INSET_DP * density)
        val cy = keyboardTop + FeaturesMenuLayout.rowCenterY(KeyboardGeometry.STRIP_ROW_CENTER_DP * density)
        val r = FeaturesMenuLayout.ROUND_RADIUS_DP * density
        // The disc, within 2 px of Gboard's in both themes.
        assertEquals(960f, cx - r, 2f)
        assertEquals(1061f, cx + r - 1f, 2f)
        assertEquals(1530f, cy - r, 2f)
        assertEquals(1631f, cy + r - 1f, 2f)
        // The ring's inner edge (radius 45: x 966 and 1055) and outer edge (radius 66: x 945 and 1076).
        val inner = FeaturesMenuLayout.glowInnerRadius(r, density)
        val outer = FeaturesMenuLayout.glowOuterRadius(r, density)
        assertEquals(966f, cx - inner, 2f)
        assertEquals(1055f, cx + inner - 1f, 2f)
        assertEquals(945f, cx - outer, 2f)
        assertEquals(1076f, cx + outer - 1f, 2f)
        assertEquals(1646f, cy + outer - 1f, 2f)
        assertEquals(1536f, cy - inner, 2f)
        // The stroke the menu draws (centre line and width) covers exactly that band.
        val ring = FeaturesMenuLayout.glowStrokeRadius(r, density)
        val stroke = FeaturesMenuLayout.glowStrokeWidth(r, density)
        assertEquals(inner, ring - stroke / 2f, 0.001f)
        assertEquals(outer, ring + stroke / 2f, 0.001f)
        assertEquals(945f, cx - ring - stroke / 2f, 2f)
        assertEquals(966f, cx - ring + stroke / 2f, 2f)
        // The ring stays on screen at the right edge, like Gboard's (its outer band ends at x 1076).
        assertTrue(cx + outer <= width)
    }

    @Test fun tipHangsBelowTheRowWhenTheCardIsAtTheScreenTop() {
        val h = FeaturesMenuLayout.TIP_HEIGHT_DP * density
        val gap = FeaturesMenuLayout.TIP_GAP_DP * density
        // Docked, the window's 96 dp headroom always holds it above the keyboard.
        assertFalse(FeaturesMenuLayout.tipBelow(KeyboardGeometry.OVERLAY_HEADROOM_DP * density, h, gap))
        // A floating card with exactly enough room keeps it above.
        assertFalse(FeaturesMenuLayout.tipBelow(h + gap, h, gap))
        // Dragged to the top of the screen, there is no room: it goes below, still on screen.
        assertTrue(FeaturesMenuLayout.tipBelow(h + gap - 1f, h, gap))
        assertTrue(FeaturesMenuLayout.tipBelow(0f, h, gap))
    }

    @Test fun dockedGridKeepsGboardsMeasurements() {
        // Docked and one-handed the grid is as measured: Gboard's Floating tile (4th) centred at x 918,
        // its first row's cards 47.3 dp tall from 30 dp under the 52 dp bar (centre y 1830).
        assertEquals(1f, FeaturesMenuLayout.gridScale(floating = false), 0f)
        assertEquals(1f, FeaturesMenuLayout.rowScale(floating = false, controlScale = 1f), 0f)
        assertEquals(1f, FeaturesMenuLayout.rowScale(floating = false, controlScale = OneHandedGeometry.STRIP_CONTROL_SCALE), 0f)
        val grid = FeaturesMenuLayout.grid(1080f, density, 1f)
        assertEquals(917.5f, grid.centerX(3), 1f)
        assertEquals(1080f - FeaturesMenuLayout.GRID_PAD_RIGHT_DP * density, grid.left(3) + grid.cardWidth, 0.01f)
        // The stretched docked card is the 75 dp the floating grid keeps.
        assertEquals(FeaturesMenuLayout.GRID_CARD_WIDTH_DP * density, grid.cardWidth, 0.5f)
        val firstRowCentre = keyboardTop + KeyboardGeometry.STRIP_DP * density + grid.top + grid.rowTop(0) + grid.cardHeight / 2f
        assertEquals(1830f, firstRowCentre, 2.5f)
        // The second row starts one 72.7 dp pitch down, back at the left column.
        assertEquals(grid.left(0), grid.left(4), 0f)
        assertEquals(72.7f * density, grid.rowTop(4), 0.01f)
    }

    /** The default floating card: 743 px flush right, 13 px insets, a 717 px menu from x 350. */
    private val floatingUnit = FloatingGeometry.unit(density, 360f)
    private val floatingCardWidth = (FloatingGeometry.WIDTH_FRACTION * 1080f).toInt()
    private val floatingMenuWidth = FloatingGeometry.contentWidth(floatingCardWidth, floatingUnit).toFloat()
    private val floatingMenuLeft = 1080f - floatingCardWidth + FloatingGeometry.inset(floatingUnit)

    @Test fun floatingGridLandsOnGboardsFloatingTile() {
        // Gboard's floating menu (grid disc at ~(405, 1520), so the card's top at 1446): its Floating
        // tile, 4th, at about (945, 1683). Its docked grid shrunk to 0.6 and centred in the card puts
        // column 4's centre at x 939 and the first row's centre 237.6 px under the card top (y 1683.6).
        val scale = FeaturesMenuLayout.gridScale(floating = true)
        assertEquals(0.6f, scale, 1e-6f)
        assertEquals(717f, floatingMenuWidth, 1f)
        assertEquals(350f, floatingMenuLeft, 1f)
        val grid = FeaturesMenuLayout.grid(floatingMenuWidth, density, scale, centred = true)
        val cardTop = 1520f - FloatingGeometry.BAR_ROW_CENTER_REF * floatingUnit
        assertEquals(1446f, cardTop, 1f)
        val bar = FloatingGeometry.BAR_HEIGHT_REF * floatingUnit
        val firstRowCentre = cardTop + bar + grid.top + grid.rowTop(0) + grid.cardHeight / 2f
        assertEquals(1683f, firstRowCentre, 2f)
        assertEquals(945f, floatingMenuLeft + grid.centerX(3), 7f)
        assertEquals(939f, floatingMenuLeft + grid.centerX(3), 1f)
        // The docked grid's every measure at 0.6: 135 x 85 px cards, 18.6 px apart, centred.
        val docked = FeaturesMenuLayout.grid(1080f, density, 1f)
        assertEquals(docked.cardWidth * scale, grid.cardWidth, 0.5f)
        assertEquals(docked.gap * scale, grid.gap, 0.01f)
        assertEquals(docked.cardHeight * scale, grid.cardHeight, 0.01f)
        assertEquals(docked.rowPitch * scale, grid.rowPitch, 0.01f)
        assertEquals(docked.top * scale, grid.top, 0.01f)
        assertEquals(floatingMenuWidth - (grid.left(3) + grid.cardWidth), grid.left(0), 0.01f)
        // Frog's tile order differs (One-handed and Text editing are pinned to its bar, no Translate):
        // its Floating tile is the 1st, column 1's centre at x 478, which Gboard gives its Translate tile.
        assertEquals(478f, floatingMenuLeft + grid.centerX(0), 1f)
    }

    @Test fun floatingGridFitsTheNarrowestCard() {
        // The narrowest card (0.6 of the screen): the 75 dp cards still fit, centred, nothing outside.
        val card = (FloatingState.MIN_WIDTH * 1080f).toInt()
        val width = FloatingGeometry.contentWidth(card, floatingUnit).toFloat()
        val grid = FeaturesMenuLayout.grid(width, density, FeaturesMenuLayout.FLOATING_GRID_SCALE, centred = true)
        assertTrue(grid.left(0) >= 0f)
        assertTrue(grid.left(3) + grid.cardWidth <= width + 0.01f)
        // Too narrow for the 75 dp cards, they shrink to fit the pads instead.
        val tiny = FeaturesMenuLayout.grid(400f, density, FeaturesMenuLayout.FLOATING_GRID_SCALE, centred = true)
        assertTrue(tiny.cardWidth < FeaturesMenuLayout.GRID_CARD_WIDTH_DP * density * FeaturesMenuLayout.FLOATING_GRID_SCALE)
        assertTrue(tiny.left(3) + tiny.cardWidth <= 400f + 0.01f)
    }

    @Test fun floatingBarRowFollowsTheCardsBar() {
        assertEquals(FloatingGeometry.BAR_CONTROL_SCALE, FeaturesMenuLayout.rowScale(floating = true, controlScale = FloatingGeometry.BAR_CONTROL_SCALE), 1e-6f)
    }

    @Test fun theGridOffersTheMacOnlyOnceItIsReplaced() {
        assertFalse(ToolbarTool.MAC in FeaturesMenuLayout.gridTools(ToolbarConfig.DEFAULT))
        // Rearranging the square slots never brings the Mac into the grid.
        for (tool in ToolbarTool.entries.filter { it.pinnable }) {
            for (slot in 0 until ToolbarConfig.SLOTS) {
                assertFalse(ToolbarTool.MAC in FeaturesMenuLayout.gridTools(ToolbarConfig.DEFAULT.drop(tool, slot)))
            }
        }
        assertEquals(ToolbarTool.FLOATING, FeaturesMenuLayout.gridTools(ToolbarConfig.DEFAULT).first())
        // Replacing the round slot puts it in the grid, to be dragged back; once back, it leaves the grid.
        for (tool in ToolbarConfig.DEFAULT.menuTiles) {
            val replaced = ToolbarConfig.DEFAULT.drop(tool, ToolbarConfig.ROUND_SLOT)
            assertTrue(ToolbarTool.MAC in FeaturesMenuLayout.gridTools(replaced))
            assertFalse(tool in FeaturesMenuLayout.gridTools(replaced))
            assertFalse(ToolbarTool.MAC in FeaturesMenuLayout.gridTools(replaced.drop(ToolbarTool.MAC, ToolbarConfig.ROUND_SLOT)))
        }
    }
}
