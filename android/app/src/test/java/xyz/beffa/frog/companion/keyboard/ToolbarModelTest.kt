package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarModelTest {
    private val default = ToolbarConfig.DEFAULT

    @Test fun defaultKeepsGboardsClipboardSettingsThemeOrder() {
        assertEquals(ToolbarConfig.SLOTS, default.pinned.size)
        assertEquals(
            listOf(ToolbarTool.CLIPBOARD, ToolbarTool.SETTINGS, ToolbarTool.THEME),
            default.pinned.takeLast(3),
        )
    }

    @Test fun menuTilesAreEverythingNotPinnedInMenuOrder() {
        val tiles = default.menuTiles
        assertTrue(tiles.none { it in default.pinned || it == default.round })
        // Every menu tool is a tile, in a square slot or in the round slot (the Mac).
        assertEquals(ToolbarTool.entries.count { it.inMenu }, tiles.size + default.pinned.size + 1)
        assertEquals(ToolbarTool.entries.filter { it in tiles }, tiles)
    }

    @Test fun gridFollowsGboardsOrder() {
        // Gboard: One-handed, Text editing, (Translate,) Floating, Resize, Emoji; no Undo tile.
        assertEquals(
            listOf(
                ToolbarTool.ONE_HANDED, ToolbarTool.TEXT_EDITING, ToolbarTool.FLOATING, ToolbarTool.RESIZE,
                ToolbarTool.EMOJI,
            ),
            ToolbarTool.entries.filter { it.inMenu }.take(5),
        )
        // One-handed and Text editing are pinned by default, so the grid starts with Floating.
        assertEquals(listOf(ToolbarTool.FLOATING, ToolbarTool.RESIZE, ToolbarTool.EMOJI), default.menuTiles)
    }

    @Test fun undoLeavesTheGridButAPinnedUndoStays() {
        assertFalse(ToolbarTool.UNDO.inMenu)
        assertFalse(ToolbarTool.UNDO in default.menuTiles)
        // Not in the grid, so it cannot be dragged onto the bar.
        assertSame(default, default.drop(ToolbarTool.UNDO, 0))
        // A bar saved with Undo pinned keeps it in its slot, and it still never shows in the grid.
        val saved = ToolbarConfig.decode("undo,emoji,clipboard,settings,theme")
        assertEquals(ToolbarTool.UNDO, saved.pinned[0])
        assertFalse(ToolbarTool.UNDO in saved.menuTiles)
        assertEquals("undo,emoji,clipboard,settings,theme", saved.encode())
        // It can still move along the bar...
        assertEquals(ToolbarTool.UNDO, saved.drop(ToolbarTool.UNDO, 2).pinned[2])
        // ...but a grid tile dropped on it retires it for good.
        val replaced = saved.drop(ToolbarTool.RESIZE, 0)
        assertEquals(ToolbarTool.RESIZE, replaced.pinned[0])
        assertFalse(ToolbarTool.UNDO in replaced.pinned)
        assertFalse(ToolbarTool.UNDO in replaced.menuTiles)
        // Topping up a short bar takes grid tools only.
        assertEquals(
            listOf(ToolbarTool.ONE_HANDED, ToolbarTool.TEXT_EDITING, ToolbarTool.FLOATING, ToolbarTool.RESIZE, ToolbarTool.CLIPBOARD),
            ToolbarConfig.decode("one_handed,text_editing,floating,resize").pinned,
        )
    }

    @Test fun theMacSitsInTheRoundSlotByDefault() {
        // Gboard's mic position, the round slot after the five square ones, holds the Mac.
        assertEquals(ToolbarConfig.SLOTS, ToolbarConfig.ROUND_SLOT)
        assertEquals(ToolbarTool.MAC, default.round)
        assertEquals(ToolbarTool.MAC, default.toolAt(ToolbarConfig.ROUND_SLOT))
        assertEquals(ToolbarConfig.ROUND_SLOT, default.slotOf(ToolbarTool.MAC))
        // While it is there it is not a grid tile, nor in the square slots of any saved bar.
        assertFalse(ToolbarTool.MAC in default.menuTiles)
        assertFalse(ToolbarTool.MAC in default.pinned)
        val everyBar = ToolbarTool.entries.filter { it.pinnable }.windowed(ToolbarConfig.SLOTS).map {
            ToolbarConfig.decode(it.joinToString(",") { t -> t.id })
        }
        assertTrue(everyBar.isNotEmpty())
        everyBar.forEach {
            assertFalse(ToolbarTool.MAC in it.menuTiles)
            assertFalse(ToolbarTool.MAC in it.pinned)
            assertEquals(ToolbarTool.MAC, it.round)
        }
        // It only ever takes the round slot: never a square one, so the Mac button stays where Gboard has the mic.
        for (slot in 0 until ToolbarConfig.SLOTS) assertSame(default, default.drop(ToolbarTool.MAC, slot))
        assertSame(default, default.drop(ToolbarTool.MAC, ToolbarConfig.ROUND_SLOT))
    }

    @Test fun aGridToolReplacesTheMacAndTheMacComesBack() {
        // Like Gboard's mic, the round slot takes any tool dragged onto it; the Mac waits in the grid.
        val replaced = default.drop(ToolbarTool.RESIZE, ToolbarConfig.ROUND_SLOT)
        assertEquals(ToolbarTool.RESIZE, replaced.round)
        assertEquals(default.pinned, replaced.pinned)
        assertTrue(ToolbarTool.MAC in replaced.menuTiles)
        assertFalse(ToolbarTool.RESIZE in replaced.menuTiles)
        assertEquals(ToolbarTool.entries.count { it.inMenu }, replaced.menuTiles.size + replaced.pinned.size + 1)
        // The Mac tile dropped back on the round slot restores the default exactly.
        val restored = replaced.drop(ToolbarTool.MAC, ToolbarConfig.ROUND_SLOT)
        assertEquals(default, restored)
        assertFalse(ToolbarTool.MAC in restored.menuTiles)
        assertTrue(ToolbarTool.RESIZE in restored.menuTiles)
        // From the grid the Mac still never takes a square slot.
        for (slot in 0 until ToolbarConfig.SLOTS) assertSame(replaced, replaced.drop(ToolbarTool.MAC, slot))
        // Saved and read back, both round-trip.
        val prefs = mutableMapOf<String, String?>()
        fun save(c: ToolbarConfig) { prefs["bar"] = c.encode(); prefs["round"] = c.encodeRound() }
        fun load() = ToolbarConfig.decode(prefs["bar"], prefs["round"])
        save(replaced)
        assertEquals(replaced, load())
        save(restored)
        assertEquals(default, load())
    }

    @Test fun barToolsAndTheRoundSlotSwap() {
        // A tool not the Mac in the round slot swaps with a bar tool, both ways.
        val round = default.drop(ToolbarTool.EMOJI, ToolbarConfig.ROUND_SLOT)
        val swapped = round.drop(ToolbarTool.EMOJI, 0)
        assertEquals(ToolbarTool.EMOJI, swapped.pinned[0])
        assertEquals(ToolbarTool.ONE_HANDED, swapped.round)
        assertEquals(round, swapped.drop(ToolbarTool.ONE_HANDED, 0))
        assertEquals(swapped, round.drop(ToolbarTool.ONE_HANDED, ToolbarConfig.ROUND_SLOT))
        // A bar tool dropped on the round Mac takes its place; the Mac goes back to the grid and the
        // square slot left behind gets the first free grid tool, so the bar stays full and distinct.
        val moved = default.drop(ToolbarTool.THEME, ToolbarConfig.ROUND_SLOT)
        assertEquals(ToolbarTool.THEME, moved.round)
        assertEquals(ToolbarTool.FLOATING, moved.pinned[4])
        assertEquals(default.pinned.take(4), moved.pinned.take(4))
        assertTrue(ToolbarTool.MAC in moved.menuTiles)
        assertEquals(ToolbarConfig.SLOTS, moved.pinned.distinct().size)
        assertFalse(moved.round in moved.pinned)
        // Undo, kept on a saved bar, can move into the round slot too, and out again.
        val undo = ToolbarConfig.decode("undo,emoji,clipboard,settings,theme").drop(ToolbarTool.UNDO, ToolbarConfig.ROUND_SLOT)
        assertEquals(ToolbarTool.UNDO, undo.round)
        assertEquals(ToolbarTool.UNDO, undo.drop(ToolbarTool.UNDO, 1).pinned[1])
    }

    @Test fun oldSavedBarsMigrateWithTheMacInTheRoundSlot() {
        // Every bar saved before the round slot was replaceable has no round entry: the Mac stays.
        for (saved in listOf(
            "one_handed,text_editing,clipboard,settings,theme",
            "undo,emoji,clipboard,settings,theme",
            "mac,undo,emoji,clipboard,settings",
            "languages,emoji,clipboard,settings,theme",
            "floating",
        )) {
            assertEquals(saved, ToolbarTool.MAC, ToolbarConfig.decode(saved).round)
            assertEquals(saved, ToolbarTool.MAC, ToolbarConfig.decode(saved, null).round)
        }
        assertEquals(default, ToolbarConfig.decode("one_handed,text_editing,clipboard,settings,theme", null))
        assertEquals(default, ToolbarConfig.decode(null, null))
        // A bad round entry also reads the Mac: unknown, not pinnable, or already in the bar.
        assertEquals(ToolbarTool.MAC, ToolbarConfig.decode(default.encode(), "bogus").round)
        assertEquals(ToolbarTool.MAC, ToolbarConfig.decode(default.encode(), "languages").round)
        assertEquals(ToolbarTool.MAC, ToolbarConfig.decode(default.encode(), "theme").round)
        assertEquals(ToolbarTool.MAC, ToolbarConfig.decode(default.encode(), "").round)
        // A good one is kept, and the bar is topped up around it without repeating it.
        val custom = ToolbarConfig.decode("one_handed,text_editing,clipboard", "floating")
        assertEquals(ToolbarTool.FLOATING, custom.round)
        assertFalse(ToolbarTool.FLOATING in custom.pinned)
        assertEquals(ToolbarConfig.SLOTS, custom.pinned.distinct().size)
        // The bar's own format is unchanged, so a keyboard from before reads it as it always did.
        assertEquals("one_handed,text_editing,clipboard,settings,theme", default.encode())
        assertEquals("mac", default.encodeRound())
    }

    @Test fun aTapOnTheRoundSlotRunsItsTool() {
        // The Mac opens its page (the bar's Mac button), any other tool runs, a dimmed one does nothing.
        assertEquals(ToolbarConfig.RoundTap.MAC_PAGE, ToolbarConfig.roundTap(ToolbarTool.MAC, available = true))
        assertEquals(ToolbarConfig.RoundTap.TOOL, ToolbarConfig.roundTap(ToolbarTool.CLIPBOARD, available = true))
        assertEquals(ToolbarConfig.RoundTap.NOTHING, ToolbarConfig.roundTap(ToolbarTool.EMOJI, available = ToolbarTool.EMOJI.availableIn(FieldKind.NUMBER)))
        assertEquals(ToolbarConfig.RoundTap.TOOL, ToolbarConfig.roundTap(ToolbarTool.EMOJI, available = ToolbarTool.EMOJI.availableIn(FieldKind.TEXT)))
        // The Mac works in every field, so its button never dims.
        for (f in FieldKind.entries) assertTrue(ToolbarTool.MAC.availableIn(f))
    }

    @Test fun theStripsRoundHitDispatchesToTheRoundTool() {
        // The strip's hit test gives its right end to the round slot, which then runs whatever it holds.
        val g = StripGeometry(1080f, 156f, 3f, 360f / 411f, 65.5f, 6f, wholePixelCells = true)
        val y = 65.5f
        assertEquals(StripHit.MAC, g.hit(1010f, y, StripMode.TOOLBAR, sides = true, chipLeft = 0f, chipRight = 0f))
        assertEquals(StripHit.MAC, g.hit(1010f, y, StripMode.SUGGESTIONS, sides = true, chipLeft = 0f, chipRight = 0f))
        for (config in listOf(default, default.drop(ToolbarTool.RESIZE, ToolbarConfig.ROUND_SLOT))) {
            val tap = ToolbarConfig.roundTap(config.round, config.round.availableIn(FieldKind.TEXT))
            assertEquals(if (config.round == ToolbarTool.MAC) ToolbarConfig.RoundTap.MAC_PAGE else ToolbarConfig.RoundTap.TOOL, tap)
        }
    }

    @Test fun theStripsRoundTapCallsTheRightListener() {
        // What Strip runs for a tap on its right end: the Mac page for the Mac, the tool itself for
        // anything else, nothing while the slot's tool cannot work in the field.
        val calls = mutableListOf<String>()
        val listener = java.lang.reflect.Proxy.newProxyInstance(
            Strip.Listener::class.java.classLoader,
            arrayOf(Strip.Listener::class.java),
        ) { _, method, args ->
            calls += method.name + (args?.joinToString(",", "(", ")") ?: "")
            null
        } as Strip.Listener
        dispatchRoundTap(listener, ToolbarTool.MAC, available = true)
        assertEquals(listOf("onMacButton"), calls)
        calls.clear()
        val replaced = default.drop(ToolbarTool.RESIZE, ToolbarConfig.ROUND_SLOT)
        dispatchRoundTap(listener, replaced.round, available = true)
        assertEquals(listOf("onTool(RESIZE)"), calls)
        calls.clear()
        dispatchRoundTap(listener, ToolbarTool.RESIZE, available = false)
        dispatchRoundTap(listener, ToolbarTool.MAC, available = false)
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun languagesIsNoLongerATileAndSavedBarsDropIt() {
        // Gboard's menu has no Languages tile; the globe and the space long-press switch languages.
        assertFalse(ToolbarTool.LANGUAGES.inMenu)
        assertFalse(ToolbarTool.LANGUAGES.pinnable)
        assertFalse(ToolbarTool.LANGUAGES in default.menuTiles)
        assertSame(default, default.drop(ToolbarTool.LANGUAGES, 0))
        // A bar saved with Languages pinned gets the first free default tool in that very slot, so
        // the other tools stay where the user put them.
        val saved = ToolbarConfig.decode("languages,emoji,clipboard,settings,theme")
        assertEquals(
            listOf(ToolbarTool.ONE_HANDED, ToolbarTool.EMOJI, ToolbarTool.CLIPBOARD, ToolbarTool.SETTINGS, ToolbarTool.THEME),
            saved.pinned,
        )
        assertFalse(ToolbarTool.LANGUAGES in saved.menuTiles)
        assertEquals("one_handed,emoji,clipboard,settings,theme", saved.encode())
        // In the middle too; a default tool already pinned is skipped for the next free one.
        assertEquals(
            listOf(ToolbarTool.ONE_HANDED, ToolbarTool.UNDO, ToolbarTool.TEXT_EDITING, ToolbarTool.CLIPBOARD, ToolbarTool.SETTINGS),
            ToolbarConfig.decode("one_handed,undo,languages,clipboard,settings").pinned,
        )
        // A short bar keeps the slot and is topped up after it.
        assertEquals(
            listOf(ToolbarTool.EMOJI, ToolbarTool.ONE_HANDED, ToolbarTool.TEXT_EDITING, ToolbarTool.CLIPBOARD, ToolbarTool.SETTINGS),
            ToolbarConfig.decode("emoji,languages").pinned,
        )
        // A bar made only of retired entries falls back to the default bar.
        assertEquals(default, ToolbarConfig.decode("languages,mac"))
    }

    @Test fun floatingCanBePinnedAndDropped() {
        val next = default.drop(ToolbarTool.FLOATING, 1)
        assertEquals(ToolbarTool.FLOATING, next.pinned[1])
        assertFalse(ToolbarTool.FLOATING in next.menuTiles)
        assertTrue(ToolbarTool.TEXT_EDITING in next.menuTiles)
        assertEquals(next, ToolbarConfig.decode(next.encode()))
    }

    @Test fun floatingTileIsCrossedOutWhileTheKeyboardFloats() {
        // Gboard's Floating tile shows its glyph crossed out while the keyboard floats.
        assertEquals(ToolbarIcons.Kind.FLOATING, ToolbarIcons.forTool(ToolbarTool.FLOATING))
        assertEquals(ToolbarIcons.Kind.FLOATING, ToolbarIcons.forTool(ToolbarTool.FLOATING, floatingOn = false))
        assertEquals(ToolbarIcons.Kind.FLOATING_OFF, ToolbarIcons.forTool(ToolbarTool.FLOATING, floatingOn = true))
        // No other tool changes; One-handed keeps its one glyph in the bar and the menu.
        for (tool in ToolbarTool.entries.filter { it != ToolbarTool.FLOATING }) {
            assertEquals(ToolbarIcons.forTool(tool), ToolbarIcons.forTool(tool, floatingOn = true))
        }
        assertEquals(ToolbarIcons.Kind.ONE_HANDED, ToolbarIcons.forTool(ToolbarTool.ONE_HANDED))
    }

    @Test fun savedBarsFromBeforeFloatingMigrate() {
        // The default bar as Frog saved it before Floating existed: unchanged, Floating joins the grid.
        val old = ToolbarConfig.decode("one_handed,text_editing,clipboard,settings,theme")
        assertEquals(default, old)
        assertEquals(ToolbarTool.FLOATING, old.menuTiles.first())
        // A bar saved with an old Mac entry drops it and is topped up from the default bar.
        val withMac = ToolbarConfig.decode("mac,undo,emoji,clipboard,settings")
        assertEquals(
            listOf(ToolbarTool.UNDO, ToolbarTool.EMOJI, ToolbarTool.CLIPBOARD, ToolbarTool.SETTINGS, ToolbarTool.ONE_HANDED),
            withMac.pinned,
        )
        assertFalse(ToolbarTool.MAC in withMac.menuTiles)
        // A bar with Floating in it round-trips.
        val floating = ToolbarConfig.decode("floating,text_editing,clipboard,settings,theme")
        assertEquals(ToolbarTool.FLOATING, floating.pinned[0])
        assertEquals(ToolbarTool.ONE_HANDED, floating.menuTiles.first())
    }

    @Test fun droppingAGridTileReplacesTheSlot() {
        val next = default.drop(ToolbarTool.RESIZE, 0)
        assertEquals(ToolbarTool.RESIZE, next.pinned[0])
        assertTrue(default.pinned[0] in next.menuTiles)
        assertFalse(ToolbarTool.RESIZE in next.menuTiles)
        assertEquals(ToolbarConfig.SLOTS, next.pinned.size)
    }

    @Test fun droppingABarToolOnAnotherSlotSwaps() {
        val next = default.drop(ToolbarTool.THEME, 0)
        assertEquals(ToolbarTool.THEME, next.pinned[0])
        assertEquals(default.pinned[0], next.pinned[4])
        assertEquals(default.pinned.toSet(), next.pinned.toSet())
    }

    @Test fun invalidDropsChangeNothing() {
        assertSame(default, default.drop(ToolbarTool.MAC, 1))
        assertSame(default, default.drop(ToolbarTool.RESIZE, -1))
        assertSame(default, default.drop(ToolbarTool.RESIZE, ToolbarConfig.ROUND_SLOT + 1))
        assertSame(default, default.drop(ToolbarTool.LANGUAGES, ToolbarConfig.ROUND_SLOT))
        assertFalse(default.accepts(ToolbarTool.MAC, 0))
        assertTrue(default.accepts(ToolbarTool.RESIZE, ToolbarConfig.ROUND_SLOT))
        assertSame(default, default.drop(default.pinned[2], 2))
    }

    @Test fun encodeDecodeRoundTrips() {
        val custom = default.drop(ToolbarTool.EMOJI, 1).drop(ToolbarTool.RESIZE, 3)
        assertEquals(custom, ToolbarConfig.decode(custom.encode()))
    }

    @Test fun decodeCleansUpBadInput() {
        assertEquals(default, ToolbarConfig.decode(null))
        assertEquals(default, ToolbarConfig.decode(""))
        assertEquals(default, ToolbarConfig.decode("nope,mac"))
        val partial = ToolbarConfig.decode("undo,undo,mac,emoji,bogus")
        assertEquals(listOf(ToolbarTool.UNDO, ToolbarTool.EMOJI), partial.pinned.take(2))
        assertEquals(ToolbarConfig.SLOTS, partial.pinned.size)
        assertEquals(partial.pinned.size, partial.pinned.distinct().size)
        assertFalse(ToolbarTool.MAC in partial.pinned)
    }

    @Test fun barLeavesOutToolsThatCannotWorkInTheField() {
        val withEmoji = default.drop(ToolbarTool.EMOJI, 0)
        assertTrue(ToolbarTool.EMOJI in withEmoji.visibleIn(FieldKind.TEXT))
        assertFalse(ToolbarTool.EMOJI in withEmoji.visibleIn(FieldKind.NUMBER))
        assertFalse(ToolbarTool.EMOJI in withEmoji.visibleIn(FieldKind.PASSWORD))
        assertEquals(default.pinned, default.visibleIn(FieldKind.PHONE))
    }
}
