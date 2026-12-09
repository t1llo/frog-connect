package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The long-press panel against Gboard measured on a 1080 px wide, 480 dpi screen (3 px per dp):
 * accent_e and accent_period captures.
 */
class MoreKeysPanelTest {
    private val metrics = MoreKeysMetrics.forDensity(3f)
    private val panel = MoreKeysPanel()

    /** Items ordered left to right within row [row] (0 = bottom). */
    private fun row(items: List<String>, row: Int): String =
        items.indices
            .filter { it / panel.columns == row }
            .sortedBy { panel.cellLeft(it) }
            .joinToString(" ") { items[it] }

    @Test fun letterEMatchesGboard() {
        // e's face is centred at x = 271 with its top at y = 1672.
        val items = "3 é è ê ë ē".split(' ')
        panel.layout(items.size, keyCenterX = 271f, keyTop = 1672f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(3, panel.columns)
        assertEquals(2, panel.rows)
        assertEquals("è 3 é", row(items, 0))
        assertEquals("ē ê ë", row(items, 1))
        // The digit sits right above the finger; cells are 40 dp (120 px).
        assertEquals(271f, panel.cellCenterX(0), 0.01f)
        assertEquals(120f, panel.cellWidth, 0.01f)
        // Panel edges: x 61..481, bottom 17.5 px above the key (r02: Frog ended 2 px above Gboard at 19.5),
        // on whole pixels.
        assertEquals(61f, panel.left, 0.01f)
        assertEquals(481f, panel.right, 0.01f)
        assertEquals(1654f, panel.bottom, 0.01f)
        assertEquals(1354f, panel.top, 0.01f)
    }

    @Test fun panelEdgesSitOnWholePixelsLikeGboards() {
        // r06 accent_e: Gboard's "e" panel fills columns 61..480 and rows 1353..1652 exactly; Frog's,
        // laid out from the key's fractional centre and top, started 0.35 px right and ended 0.7 px low.
        panel.layout(6, keyCenterX = 271.35f, keyTop = 1671.2f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(61f, panel.left, 0f)
        assertEquals(481f, panel.right, 0f)
        assertEquals(1353f, panel.top, 0f)
        assertEquals(1653f, panel.bottom, 0f)
        // The cells move with it, the default still over the finger to within a pixel.
        assertEquals(271f, panel.cellCenterX(0), 0f)
        assertEquals(1653f - 30f - 60f, panel.cellCenterY(0), 0f)
    }

    @Test fun periodMatchesGboard() {
        val items = ", ? ! # ) ( / ; ' @ : - \" + % &".split(' ')
        assertEquals(16, items.size)
        panel.layout(items.size, keyCenterX = 859f, keyTop = 2125f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(8, panel.columns)
        assertEquals(2, panel.rows)
        assertEquals("; / ( ) # ! , ?", row(items, 0))
        assertEquals("& % + \" - : ' @", row(items, 1))
        // Comma is the default, centred over the period key; 34 dp (102 px) cells; panel from x 166.
        assertEquals(859f, panel.cellCenterX(0), 0.01f)
        assertEquals(102f, panel.cellWidth, 0.01f)
        assertEquals(166f, panel.left, 0.01f)
        assertEquals(961f, panel.cellCenterX(1), 0.01f)
    }

    @Test fun leftEdgeKeyGrowsRight() {
        // "a" at the left edge: the default stays above the finger and everything else goes right.
        val items = "à á â ä æ ã å ā".split(' ')
        panel.layout(items.size, keyCenterX = 113f, keyTop = 1822f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(4, panel.columns)
        assertEquals(113f, panel.cellCenterX(0), 0.01f)
        for (i in 1 until items.size) assertEquals(true, panel.cellLeft(i) >= panel.cellLeft(0) - 0.01f)
    }

    @Test fun rightEdgeKeyStaysOnScreen() {
        val items = "9 ò ó ô ö õ ø œ ō".split(' ')
        panel.layout(items.size, keyCenterX = 1020f, keyTop = 1672f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(5, panel.columns)
        assertEquals(true, panel.right <= 1080f)
        assertEquals(true, panel.left >= 0f)
        // The default is the rightmost cell of the bottom row.
        for (i in 1 until panel.columns) assertEquals(true, panel.cellLeft(i) < panel.cellLeft(0))
    }

    @Test fun singleItemSitsAboveTheKeyClampedToTheEdge() {
        panel.layout(1, keyCenterX = 300f, keyTop = 1672f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(1, panel.columns)
        assertEquals(300f, panel.cellCenterX(0), 0.01f)
        // q at the very left: the panel stays on screen.
        panel.layout(1, keyCenterX = 59f, keyTop = 1672f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        assertEquals(0f, panel.left, 0.01f)
        assertEquals(90f, panel.cellCenterX(0), 0.01f)
    }

    @Test fun panelIsPushedDownBelowTheOverlayTop() {
        panel.layout(6, keyCenterX = 271f, keyTop = 100f, boardWidth = 1080f, minTop = -50f, metrics = metrics)
        assertEquals(-50f, panel.top, 0.01f)
        assertEquals(250f, panel.bottom, 0.01f)
    }

    @Test fun trackingStartsOnTheDefaultAndFollowsTheFinger() {
        val items = "3 é è ê ë ē".split(' ')
        panel.layout(items.size, keyCenterX = 271f, keyTop = 1672f, boardWidth = 1080f, minTop = -10_000f, metrics = metrics)
        val fingerY = 1732f
        panel.beginTracking(260f, fingerY)
        assertEquals(0, panel.track(262f, fingerY + 3f))
        // Within the 4 dp hysteresis of the selected cell: still the default.
        assertEquals(0, panel.track(271f + 60f + 10f, fingerY))
        assertEquals(1, panel.track(271f + 60f + 13f, fingerY))
        assertEquals(2, panel.track(271f - 120f, fingerY))
        // Still below the panel: the bottom row, however far up the finger moved from the key.
        assertEquals(2, panel.track(271f - 120f, fingerY - 75f))
        // On the top row's cells: the top row (é's row starts 4 dp of hysteresis above the border).
        val border = panel.cellTop(2)
        assertEquals(2, panel.track(271f - 120f, border - 11f))
        assertEquals(5, panel.track(271f - 120f, border - 13f))
        // Far below the panel: nothing.
        assertEquals(-1, panel.track(271f, fingerY + 300f))
    }

    // region absolute tracking with Frog's real key geometry

    /** A 1080 px wide screen: the 480 dpi capture (3 px per dp, 360 dp) or a 2.625 density phone (411 dp). */
    private class Screen(val density: Float, widthDp: Float, heightDp: Float) {
        val letters = Layouts.letters(FieldKind.TEXT, numberRow = false)
        val grid = KeyboardGeometry.layout(letters, 1080, KeyboardMetrics(density, widthDp, heightDp))
        val metrics = MoreKeysMetrics.forDensity(density)
    }

    private val capture = Screen(3f, 360f, 804f)
    private val phone = Screen(2.625f, 411f, 914f)
    /** The key area's top on the capture (KeyboardGeometryTest: first key row at y = 1671). */
    private val keysTop = 1671f

    /** Long-presses [text] in [row] with the finger on its face centre; returns the items and the finger. */
    private fun openOn(row: Int, text: String, screen: Screen = capture): Pair<List<String>, Pair<Float, Float>> {
        val col = screen.letters.rows[row].indexOfFirst { it.text == text }
        val face = screen.grid.rows[row][col].face
        val items = screen.letters.rows[row][col].popup
        panel.layout(items.size, face.centerX, keysTop + face.top, 1080f, minTop = -10_000f, metrics = screen.metrics)
        val finger = face.centerX to keysTop + face.centerY
        panel.beginTracking(finger.first, finger.second)
        return items to finger
    }

    /** The rec_accent_cursor slide: e held at the capture script's (272, 1726), moved to (x+100, y-150). */
    @Test fun slidingOntoTheVisibleBottomRowCellSelectsIt() {
        val (items, _) = openOn(0, "e")
        assertEquals("è 3 é", row(items, 0))
        assertEquals("ē ê ë", row(items, 1))
        val x = 272f
        val y = 1726f
        assertEquals("é", items[panel.track(x + 100f, y - 150f)])
        // Lifting there types it: the selection stays put without further moves.
        assertEquals("é", items[panel.selected])
    }

    @Test fun absoluteTrackingFromTheEKey() {
        for (screen in listOf(capture, phone)) {
            fun slideTo(dx: Float, dy: Float): String {
                val (items, finger) = openOn(0, "e", screen)
                val i = panel.track(finger.first + dx, finger.second + dy)
                return if (i < 0) "-" else items[i]
            }
            val at = "density ${screen.density}"
            assertEquals(at, "é", slideTo(100f, -150f))
            assertEquals(at, "3", slideTo(0f, -150f))
            assertEquals(at, "ë", slideTo(100f, -290f))
            // Below the panel (still on the keys): the bottom row, by x.
            assertEquals(at, "è", slideTo(-100f, 30f))
            assertEquals(at, "3", slideTo(0f, 0f))
            // Above the panel: the top row.
            assertEquals(at, "ê", slideTo(0f, -420f))
            // Far away: nothing.
            assertEquals(at, "-", slideTo(0f, 400f))
            assertEquals(at, "-", slideTo(500f, -150f))
            assertEquals(at, "-", slideTo(0f, -800f))
        }
    }

    @Test fun slidingAroundThePeriodPanelSelectsEachVisibleCell() {
        for (screen in listOf(capture, phone)) {
            val (items, finger) = openOn(3, ".", screen)
            assertEquals(true, panel.columns > MoreKeysPanel.MAX_AUTO_COLUMNS)
            assertEquals(0, panel.track(finger.first, finger.second))
            // Visit every cell centre in a zig-zag (bottom row left to right, then the top row back).
            val order = (0 until panel.count).sortedWith(
                compareBy({ it / panel.columns }, { if (it / panel.columns == 0) panel.cellLeft(it) else -panel.cellLeft(it) }),
            )
            for (i in order) {
                assertEquals("cell ${items[i]}", i, panel.track(panel.cellCenterX(i), panel.cellCenterY(i)))
            }
            // And straight from the key to each cell, in one jump.
            for (i in 0 until panel.count) {
                openOn(3, ".", screen)
                assertEquals("jump to ${items[i]}", i, panel.track(panel.cellCenterX(i), panel.cellCenterY(i)))
            }
        }
    }

    @Test fun slidingToEveryAccentCellSelectsIt() {
        for (screen in listOf(capture, phone)) {
            for ((row, keys) in listOf(0 to "euio", 1 to "as", 2 to "cn")) {
                for (c in keys) {
                    val (items, _) = openOn(row, c.toString(), screen)
                    for (i in items.indices) {
                        assertEquals("$c: ${items[i]}", i, panel.track(panel.cellCenterX(i), panel.cellCenterY(i)))
                    }
                }
            }
        }
    }

    @Test fun panelPushedOverTheKeyStillTracksAbsolutely() {
        // A panel that cannot rise above the overlay sits over the key: the finger is already on a row.
        val items = "3 é è ê ë ē".split(' ')
        panel.layout(items.size, keyCenterX = 271f, keyTop = 100f, boardWidth = 1080f, minTop = -50f, metrics = metrics)
        panel.beginTracking(271f, 160f)
        assertEquals(0, panel.track(271f, 160f))
        assertEquals(3, panel.track(271f, panel.cellCenterY(3)))
        assertEquals(1, panel.track(panel.cellCenterX(1), panel.cellCenterY(1)))
    }

    // endregion

    // region pop-in clock

    /** Drives the pop-in clock through frames drawn at [frames] (ms), as the overlay does; the clock per frame. */
    private fun clock(frames: LongArray, frameMs: Long = 17L): LongArray {
        var elapsed = 0L
        var last = MoreKeysStyle.POP_IN_NOT_DRAWN
        return LongArray(frames.size) { i ->
            elapsed = MoreKeysStyle.popInElapsed(elapsed, last, frames[i], frameMs)
            last = frames[i]
            elapsed
        }
    }

    /** The first frame (index into [frames]) at which the panel is full size. */
    private fun fullAt(frames: LongArray, frameMs: Long = 17L): Int =
        clock(frames, frameMs).indexOfFirst { MoreKeysStyle.popInScale(it) >= 1f }

    @Test fun onlyThePopInsFirstStepIsHeldToAFrame() {
        // Frames on time: the frame clock (vsyncs 16 and 17 ms apart at 60 Hz).
        assertEquals(listOf(0L, 17L, 33L, 50L, 67L), clock(longArrayOf(1_000, 1_017, 1_033, 1_050, 1_067)).toList())
        // The first frame presented late (r08: Frog's light panel, recording the layers in it): the
        // next frame comes two vsyncs on but shows the next step, not one already at 0.98.
        val late = clock(longArrayOf(1_000, 1_033, 1_050, 1_067, 1_083, 1_100))
        assertEquals(listOf(0L, 17L, 34L, 51L, 67L, 84L), late.toList())
        near(0.543f, MoreKeysStyle.popInScale(late[1]), 0.01f, "second frame")
        // A frame drawn twice in one vsync does not move it; a clock read before the last frame never runs it back.
        assertEquals(listOf(0L, 17L, 17L, 17L), clock(longArrayOf(1_000, 1_017, 1_017, 1_010)).toList())
        // A first step of no time (drawn twice in its first vsync) leaves the cap for the next real step.
        assertEquals(listOf(0L, 0L, 17L, 34L), clock(longArrayOf(1_000, 1_000, 1_033, 1_050)).toList())
        // At 120 Hz the first step is at most 9 ms; the later ones are real time.
        val fast = clock(longArrayOf(1_000, 1_025, 1_033, 1_042), frameMs = MoreKeysStyle.frameIntervalMs(120f))
        assertEquals(listOf(0L, 9L, 17L, 26L), fast.toList())
    }

    /**
     * A frame that stalls after the first step (r09 pop, Frog light: 1.124 mid, 1.173 the same mid, 49 ms
     * on) advances the clock by the 49 ms that passed, as Gboard's dark panel jumps to the real-time size
     * after its own repeated frame, instead of resuming where it stalled (Frog then took 154 ms to full).
     */
    @Test fun aStallAfterTheFirstStepAdvancesByTheTimeThatPassed() {
        val c = clock(longArrayOf(1_000, 1_017, 1_066))
        assertEquals(listOf(0L, 17L, 66L), c.toList())
        assertEquals(49L, c[2] - c[1])
        assertEquals(1f, MoreKeysStyle.popInScale(c[2]), 0f)
        // The same 49 ms as the first step is still held to one frame (the costly first frame).
        assertEquals(listOf(0L, 17L), clock(longArrayOf(1_000, 1_049)).toList())
    }

    /**
     * At 60 Hz with one 49 ms stall anywhere after the first step, the panel is full in the frame where
     * real time since its first frame passes [MoreKeysStyle.POP_IN_MS] plus what the first step's cap
     * held back, never more than one frame later.
     */
    @Test fun aStalledPopInIsFullOnRealTime() {
        for (stallAfter in 1..4) for (firstStep in listOf(17L, 33L, 50L)) {
            val frames = ArrayList<Long>()
            var t = 1_000L
            frames += t
            t += firstStep
            frames += t
            for (i in 2 until 12) {
                t += if (i == stallAfter + 1) 49L else 17L
                frames += t
            }
            val f = frames.toLongArray()
            val full = fullAt(f)
            val heldBack = firstStep - 17L
            val due = f.indexOfFirst { it - f[0] >= MoreKeysStyle.POP_IN_MS + heldBack }
            assertEquals("stall after step $stallAfter, first step $firstStep", due, full)
            // Never more than a frame after real time reached the pop-in's length.
            assertTrue(f[full] - f[0] - (MoreKeysStyle.POP_IN_MS + heldBack) < 49L)
        }
    }

    /**
     * With frames on time the panel is full in the fourth frame after its first, 67 ms at 60 Hz: in
     * step with Gboard's, full 73 (light) and 77 ms (dark) after its first frame on r08, within a frame;
     * the frames are the same as before only the first step was capped.
     */
    @Test fun thePopInIsFullWithinAFrameOfGboards() {
        val frames = LongArray(8) { it * 50L / 3L }
        val c = clock(frames)
        assertEquals(listOf(0L, 16L, 33L, 50L, 66L, 83L, 100L, 116L), c.toList())
        val full = c.indexOfFirst { MoreKeysStyle.popInScale(it) >= 1f }
        assertEquals(4, full)
        for (gboard in listOf(73L, 77L)) assertTrue("$gboard", kotlin.math.abs(frames[full] - gboard) <= 17L)
        // r09 Gboard light went from its first frame to full in 84 ms: Frog without a stall within 100.
        assertTrue(frames[full] <= 100L)
    }

    /**
     * A display that reports 120 Hz while the window is drawn at 60 (a frame-rate override, power
     * saving): only the first step is held to the reported 9 ms; from the second on the clock runs on
     * real time, so the pop-in is full at most one window frame after real time plus that held-back 8 ms.
     */
    @Test fun aWindowSlowerThanTheReportedRateRunsOnRealTime() {
        val frames = LongArray(10) { 1_000L + it * 50L / 3L }
        val c = clock(frames, frameMs = MoreKeysStyle.frameIntervalMs(120f))
        assertEquals(listOf(0L, 9L, 26L, 43L, 59L, 76L), c.take(6))
        for (i in 1 until c.size) assertTrue("behind real time at $i", (frames[i] - frames[0]) - c[i] <= 9L)
        assertEquals(5, c.indexOfFirst { MoreKeysStyle.popInScale(it) >= 1f })
        // A late frame after the first step jumps to real time.
        val late = clock(longArrayOf(1_000, 1_017, 1_034, 1_068, 1_085), frameMs = 9L)
        assertEquals(listOf(0L, 9L, 26L, 60L, 77L), late.toList())
    }

    @Test fun frameIntervalRoundsUp() {
        assertEquals(17L, MoreKeysStyle.frameIntervalMs(60f))
        assertEquals(17L, MoreKeysStyle.frameIntervalMs(59.94f))
        assertEquals(12L, MoreKeysStyle.frameIntervalMs(90f))
        assertEquals(9L, MoreKeysStyle.frameIntervalMs(120f))
        // A display that reports nothing usable counts as 60 Hz.
        assertEquals(17L, MoreKeysStyle.frameIntervalMs(0f))
        assertEquals(17L, MoreKeysStyle.frameIntervalMs(Float.NaN))
    }

    // endregion

    // region period panel glyphs

    /**
     * Gboard's period panel (r08 accent_period, both themes): the bundled font sets its marks about a
     * pixel high, so each is moved onto Gboard's ink (each glyph's box within a pixel, its ink within
     * 3% after); the ones it draws a pixel short are bars of Gboard's size.
     */
    @Test fun periodPanelGlyphsSitOnGboards() {
        for (g in listOf("&", "%", "#", "!")) assertEquals(g, 1f, MoreKeysStyle.wideGlyphDy(g), 0f)
        // r10: "/" a pixel higher and "?" a pixel lower than r08's fit (rendered: exactly a pixel each, nothing else moves).
        assertEquals(0f, MoreKeysStyle.wideGlyphDy("/"), 0f)
        assertEquals(1.25f, MoreKeysStyle.wideGlyphDy("?"), 0f)
        assertEquals(1.75f, MoreKeysStyle.wideGlyphDy("@"), 0f)
        assertEquals(1.5f, MoreKeysStyle.wideGlyphDy("("), 0f)
        assertEquals(1.5f, MoreKeysStyle.wideGlyphDy(")"), 0f)
        assertEquals(-0.75f, MoreKeysStyle.wideGlyphDx("("), 0f)
        assertEquals(1.25f, MoreKeysStyle.wideGlyphDx(")"), 0f)
        // Never moved by more than two pixels, and only marks of the period panel.
        for (g in listOf("&", "%", "+", ":", "@", ";", "/", "(", ")", "#", "!", "?")) {
            assertTrue(g, kotlin.math.abs(MoreKeysStyle.wideGlyphDx(g)) <= 1.5f && MoreKeysStyle.wideGlyphDy(g) in 0f..2f)
        }
        for (g in listOf("a", "é", "3", ",")) {
            assertEquals(0f, MoreKeysStyle.wideGlyphDx(g), 0f)
            assertEquals(0f, MoreKeysStyle.wideGlyphDy(g), 0f)
            assertNull(MoreKeysStyle.wideBars(g))
        }
    }

    @Test fun periodPanelBarsAreGboards() {
        fun w(b: FloatArray, i: Int = 0) = b[i + 2] - b[i]
        fun h(b: FloatArray, i: Int = 0) = b[i + 3] - b[i + 1]
        val dash = MoreKeysStyle.wideBars("-")!!
        assertEquals(18f, w(dash), 0.01f)
        assertEquals(3.8f, h(dash), 0.01f)
        // Its centre 2.35 px below the cell's.
        assertEquals(2.35f, (dash[1] + dash[3]) / 2f, 0.01f)
        val tick = MoreKeysStyle.wideBars("'")!!
        assertEquals(4.2f, w(tick), 0.01f)
        assertEquals(12.4f, h(tick), 0.01f)
        val quote = MoreKeysStyle.wideBars("\"")!!
        assertEquals(8, quote.size)
        for (i in listOf(0, 4)) {
            assertEquals(4.2f, w(quote, i), 0.01f)
            assertEquals(12.4f, h(quote, i), 0.01f)
        }
        // Gboard's quote ticks are 10.4 px apart (the font's 9.6), level with its apostrophe.
        assertEquals(10.4f, (quote[4] + quote[6]) / 2f - (quote[0] + quote[2]) / 2f, 0.01f)
        assertEquals(tick[1], quote[1], 0f)
        // The dark theme's bars are a little heavier, as Gboard's (18.2 x 4.2 and 4.5 x 12.7 px).
        // Checked in dark against r08 accent_period__gboard__dark.png on a render of the panel (its
        // ink scaled by the two images' glyph contrast, 175 against the render's 157; on the glyphs
        // this branch did not reweigh it agrees with r08's own Frog capture within 0.2%): every box
        // within 1 px, and ink & 1.000, % 1.001, + 1.015, " 0.987, - 0.983, : 1.007, ' 0.993,
        // @ 1.003, ; 0.975, / 1.019, ( 0.997, ) 0.999, # 1.011, ! 0.991, , 0.975, ? 0.994.
        assertTrue(MoreKeysStyle.WIDE_BAR_DARK_GROW in 0.2f..0.4f)
    }

    /** The wide panel's ";" is the symbols page's wedge at the panel's size: Gboard's is 11 x 38 px of ink. */
    @Test fun periodPanelSemicolonIsTheFittedWedge() {
        assertEquals(0.8225f, MoreKeysStyle.WIDE_SEMICOLON_SCALE, 0.0001f)
        // The wedge spans -5.75..7.1 x -12.75..32.4 reference px at key size.
        assertEquals(10.6f, 12.85f * MoreKeysStyle.WIDE_SEMICOLON_SCALE, 0.1f)
        assertEquals(37.1f, 45.15f * MoreKeysStyle.WIDE_SEMICOLON_SCALE, 0.1f)
    }

    private fun near(expected: Float, actual: Float, tolerance: Float, what: String) =
        assertTrue("$what: $actual, expected $expected", kotlin.math.abs(expected - actual) <= tolerance)

    // endregion
}
