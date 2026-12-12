package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.max

/**
 * Drives [KeyTouchMachine] with synthetic pointer sequences on a small fake keyboard (1 px = 1 dp,
 * keys 40 x 50 with 2 px gaps) and checks what it types, in which order, and with which modifiers.
 */
class KeyTouchMachineTest {

    /** Hit area [left]..[right] reaches the board edges; the face is the key's own cell inset by 2 px. */
    private class Slot(val key: Key, val left: Float, val top: Float, val right: Float, val bottom: Float, x: Float, w: Float) {
        val faceLeft = x + 2f
        val faceTop = top + 2f
        val faceRight = x + w - 2f
        val faceBottom = bottom - 2f
        override fun toString() = key.text.ifEmpty { key.type.name }
    }

    private class Board : KeyBoard<Slot> {
        var rows: List<List<Slot>> = emptyList()
        override var shiftState = ShiftState.OFF
        override val boardWidth = 400f
        override val popupMinTop = -50f

        override fun slotAt(x: Float, y: Float): Slot? {
            val row = rows.firstOrNull { y < it.first().bottom } ?: rows.last()
            return row.firstOrNull { x < it.right } ?: row.last()
        }

        override fun keyOf(slot: Slot) = slot.key
        override fun faceDistanceSq(slot: Slot, x: Float, y: Float): Float {
            val dx = max(0f, max(slot.faceLeft - x, x - slot.faceRight))
            val dy = max(0f, max(slot.faceTop - y, y - slot.faceBottom))
            return dx * dx + dy * dy
        }
        override fun faceCenterX(slot: Slot) = (slot.faceLeft + slot.faceRight) / 2f
        override fun faceTop(slot: Slot) = slot.faceTop

        fun find(text: String): Slot = rows.flatten().first { it.toString() == text }
    }

    private val letters = listOf(
        "qwertyuiop".mapIndexed { i, c ->
            val hint = "1234567890"[i].toString()
            if (c == 'e') Key.char("e", hint = hint, more = "é è ê ë ē") else Key.char(c.toString(), hint = hint)
        },
        "asdfghjkl".map { Key.char(it.toString()) },
        listOf(Key(KeyType.SHIFT, width = 1.5f)) + "zxcvbnm".map { Key.char(it.toString()) } + Key(KeyType.DELETE, width = 1.5f),
        listOf(Key(KeyType.TO_SYMBOLS, "?123", 1.5f), Key.char(","), Key(KeyType.EMOJI), Key(KeyType.SPACE, width = 4f), Key.char(".", more = ", ? !"), Key(KeyType.ENTER, width = 1.5f)),
    )
    private val symbols = listOf(
        "1234567890".map { Key.char(it.toString()) },
        "@#\$_&-+()/".map { Key.char(it.toString()) },
        listOf(Key(KeyType.TO_MORE_SYMBOLS, "=\\<", 1.5f)) + "*\"':;!?".map { Key.char(it.toString()) } + Key(KeyType.DELETE, width = 1.5f),
        listOf(Key(KeyType.TO_LETTERS, "ABC", 1.5f), Key.char(","), Key(KeyType.TO_NUMBERS, "1234"), Key(KeyType.SPACE, width = 4f), Key.char("."), Key(KeyType.ENTER, width = 1.5f)),
    )

    /** Letters with 2+ languages: the globe takes the emoji key's place. */
    private val lettersWithGlobe = letters.dropLast(1) + listOf(
        listOf(Key(KeyType.TO_SYMBOLS, "?123", 1.5f), Key.char(","), Key(KeyType.LANGUAGE), Key(KeyType.SPACE, width = 4f), Key.char(".", more = ", ? !"), Key(KeyType.ENTER, width = 1.5f)),
    )

    private fun place(layout: List<List<Key>>): List<List<Slot>> = layout.mapIndexed { r, row ->
        val units = row.sumOf { it.width.toDouble() }.toFloat()
        var x = (10f - units) / 2f * 40f
        row.mapIndexed { i, key ->
            val w = key.width * 40f
            val left = if (i == 0) 0f else x
            val right = if (i == row.lastIndex) 400f else x + w
            val slot = Slot(key, left, r * 50f, right, r * 50f + 50f, x, w)
            x += w
            slot
        }
    }

    private val board = Board()
    private val events = ArrayList<String>()
    private val typed = StringBuilder()
    private var heldShift = false
    private var moreKeysItems: List<String> = emptyList()
    private var moreKeysPanel: MoreKeysPanel? = null
    /** What [KeyTouchMachine.isSymbolKeyHeld] said each time something was typed (the service asks then). */
    private val symbolHeldWhenTyped = ArrayList<Boolean>()
    /** Keys drawn pressed right now. */
    private val pressed = HashSet<String>()
    /** Where each key typed was aimed ([TouchOutput.commitKey] with a point): "key@x,y". */
    private val aims = ArrayList<String>()
    /** Each preview hidden: "now" or "linger". */
    private val previewHides = ArrayList<String>()
    /** The kept bubbles among them ([TouchOutput.hideKeptPreview]): "now" or "linger". */
    private val keptHides = ArrayList<String>()
    /** Every press and down bubble, in call order: "press:key:true", "downPreview:pointer:key". */
    private val pressCalls = ArrayList<String>()
    private lateinit var machine: KeyTouchMachine<Slot>
    /** Space on the symbols page returns to the letters, as the service does after a symbol. */
    private var spaceLeavesSymbols = false

    /** The overlay's bubble bookkeeping, driven as the view drives it, at the test's [clock]. */
    private val bubbles = PreviewTiming.Pool(4)
    private val bubbleKey = arrayOfNulls<String>(4)
    private var clock = 0L

    /** The keys whose bubbles are on screen at [now], sorted. */
    private fun bubblesAt(now: Long): String =
        (0 until bubbles.capacity).filter { bubbles.isVisible(it, now) }.map { bubbleKey[it]!! }.sorted().joinToString("")

    /** When each key was let go, for its pressed hold as the view draws it ([looksPressedAt]); 0 = idle at once. */
    private val letGoAt = HashMap<String, Long>()

    /** Whether [key] is drawn pressed at [now], as KeyboardView draws it ([PreviewTiming.pressAmount]). */
    private fun looksPressedAt(key: String, now: Long): Boolean {
        val type = board.find(key).key.type
        val hold = PreviewTiming.pressHoldMs(type, pad = false)
        return PreviewTiming.pressAmount(key in pressed, letGoAt[key] ?: 0L, now, previewed = type == KeyType.CHAR, holdMs = hold) > 0f
    }

    private val output = object : TouchOutput<Slot> {
        override fun press(slot: Slot, down: Boolean) {
            pressCalls += "press:$slot:$down"
            if (down) pressed += slot.toString() else if (pressed.remove(slot.toString())) letGoAt[slot.toString()] = clock
        }
        override fun letGoAtNewerDown(slot: Slot) {
            pressCalls += "letGo:$slot"
            if (pressed.remove(slot.toString())) {
                letGoAt[slot.toString()] = if (PreviewTiming.holdsAtNewerDown(slot.key.type, pad = false)) clock else 0L
            }
        }
        override fun showPreview(pointer: Int, slot: Slot) {
            events += "preview:$slot"
            bubbleKey[bubbles.show(pointer, clock, slot.toString().hashCode(), newTouch = false)] = slot.toString()
        }
        override fun downPreview(pointer: Int, slot: Slot) {
            pressCalls += "downPreview:$pointer:$slot"
            events += "preview:$slot"
            bubbleKey[bubbles.show(pointer, clock, slot.toString().hashCode(), newTouch = true)] = slot.toString()
        }
        override fun hidePreview(pointer: Int, linger: Boolean) {
            previewHides += if (linger) "linger" else "now"
            bubbles.release(pointer, clock, linger)
        }
        override fun hideKeptPreview(pointer: Int, linger: Boolean) {
            previewHides += if (linger) "linger" else "now"
            keptHides += if (linger) "linger" else "now"
            // As the overlay does: a kept bubble lingers quiet, with no frame per vsync.
            bubbles.release(pointer, clock, linger, quiet = true)
        }
        override fun dropLingeringPreviews() {
            bubbles.dropReleased()
        }
        override fun keyDownFeedback(kind: KeyFeedback) { events += "feedback:$kind" }
        override fun haptic(kind: TouchHaptic) { events += "haptic:$kind" }
        override fun commitKey(slot: Slot) = type(slot.key.text)
        override fun commitKey(slot: Slot, x: Float, y: Float) {
            aims += "$slot@$x,$y"
            commitKey(slot)
        }
        override fun commitChoice(text: String) = type(text)
        override fun delete(repeat: Int) {
            events += "delete:$repeat"
            if (typed.isNotEmpty()) typed.setLength(typed.length - 1)
        }
        override fun deleteRepeatFeedback() { events += "deleteFeedback" }
        override fun deleteSwipeStart() { events += "swipeStart" }
        override fun deleteSwipe(words: Int) { events += "swipe:$words" }
        override fun deleteSwipeEnd(commit: Boolean) { events += "swipeEnd:$commit" }
        override fun deleteRelease() { events += "deleteRelease" }
        override fun space() {
            type(" ")
            // The service: a space after a symbol returns to the letters (the view then ends the old touches).
            if (spaceLeavesSymbols && board.rows.first().first().key.text == "1") board.rows = place(letters)
        }
        override fun enter() = type("\n")
        override fun shift(state: ShiftState, held: Boolean) {
            events += "shift:$state" + if (held) ":held" else ""
            board.shiftState = state
            heldShift = held
        }
        override fun switchKey(type: KeyType) {
            events += "switch:$type"
            when (type) {
                KeyType.TO_SYMBOLS -> board.rows = place(symbols)
                KeyType.TO_LETTERS -> board.rows = place(letters)
                else -> Unit
            }
        }
        override fun symbolChordEnd() {
            events += "symbolChordEnd"
            board.rows = place(letters)
        }
        override fun spaceLongPress() { events += "spaceLongPress" }
        override fun spaceLongPressCancelled() { events += "spaceLongPressCancelled" }
        override fun trackpad(active: Boolean) { events += "trackpad:$active" }
        override fun cursor(steps: Int) { events += "cursor:$steps" }
        override fun showMoreKeys(pointer: Int, slot: Slot, items: List<String>, panel: MoreKeysPanel) {
            events += "moreKeys:${items.joinToString("")}"
            moreKeysItems = items
            moreKeysPanel = panel
        }
        override fun selectMoreKey(index: Int) { events += "select:$index" }
        override fun hideMoreKeys() { events += "hideMoreKeys" }
        override fun closeMoreKeysAfterChoice() { events += "closeMoreKeys" }

        private fun type(text: String) {
            val cased = if (board.shiftState != ShiftState.OFF && board.rows.first().first().key.text == "q") text.uppercase() else text
            symbolHeldWhenTyped += machine.isSymbolKeyHeld
            typed.append(cased)
            events += "text:$cased"
            // The service drops a one-shot Shift after one letter unless a finger holds it.
            if (!heldShift && board.shiftState == ShiftState.ON && cased.length == 1 && cased[0].isLetter()) board.shiftState = ShiftState.OFF
        }
    }

    @Before fun setUp() {
        board.rows = place(letters)
        machine = KeyTouchMachine(board, output, TouchConfig(density = 1f))
    }

    private fun center(text: String): Pair<Float, Float> {
        val s = board.find(text)
        return (s.left + s.right) / 2f to (s.top + s.bottom) / 2f
    }

    private val downAt = HashMap<Int, Pair<Float, Float>>()

    private fun down(id: Int, key: String, t: Long) {
        val p = center(key)
        downAt[id] = p
        clock = t
        machine.down(id, p.first, p.second, t)
    }

    /** Lifts the finger where it went down (the layout may have changed under it). */
    private fun lift(id: Int, t: Long) {
        val (x, y) = downAt.getValue(id)
        clock = t
        machine.up(id, x, y, t)
    }

    private fun up(id: Int, key: String, t: Long) = center(key).let { (x, y) ->
        clock = t
        machine.up(id, x, y, t)
    }
    private fun move(id: Int, x: Float, y: Float, t: Long) {
        clock = t
        machine.move(id, x, y, t)
    }
    private fun tap(key: String, t: Long, id: Int = 0) {
        down(id, key, t)
        lift(id, t + 60)
    }

    private fun shiftEvents() = events.filter { it.startsWith("shift:") }

    /** Fires every timer due by [t], as the view's handler would have. */
    private fun runTimersUntil(t: Long) {
        while (machine.nextDeadline() <= t) machine.onTimer(machine.nextDeadline())
    }

    private fun cursorTotal() = events.filter { it.startsWith("cursor:") }.sumOf { it.removePrefix("cursor:").toInt() }

    // region preview bubbles in a fast burst

    @Test fun anUpAndTheNextDownInOneFrameHandTheScreenToTheNewBubble() {
        // r07c rec_typing "world": "o" lifted and "r" went down in one 13 ms frame, both under pointer
        // id 0 (Android reuses it for every tap). "r" gets a bubble of its own and, as Gboard shows on
        // r18c, a released bubble never stays beside a newer one: "o" goes as "r" shows.
        val linger = PreviewTiming.LINGER_MS
        down(0, "w", 0)
        up(0, "w", 50)
        assertEquals("w", bubblesAt(50 + linger - 1))
        down(0, "o", 70)
        assertEquals("o", bubblesAt(70))
        up(0, "o", 110)
        down(0, "r", 110)
        assertEquals("r", bubblesAt(110))
        assertEquals("r", bubblesAt(110 + linger))
        up(0, "r", 150)
        assertEquals("wor", typed.toString())
        assertEquals("r", bubblesAt(150 + linger - 1))
        assertEquals("", bubblesAt(150 + linger))
    }

    @Test fun aDownWhoseLiftWasLostGetsItsOwnBubble() {
        // The "o" lift never arrives: the next down under the same pointer id drops the "o" touch
        // without typing it; its bubble counts as lifted and goes as the new one shows, and "r" keeps
        // a bubble of its own that its own lift releases.
        val linger = PreviewTiming.LINGER_MS
        down(0, "o", 0)
        down(0, "r", 40)
        assertEquals("r", bubblesAt(40))
        up(0, "r", 200)
        assertEquals("r", typed.toString())
        assertEquals("r", bubblesAt(200 + linger - 1))
        assertEquals("", bubblesAt(200 + linger))
        // The same through a new gesture (ACTION_DOWN while the machine still tracks a finger).
        down(0, "o", 400)
        clock = 440
        machine.cancelAll(lingerPreviews = true)
        assertEquals("o", bubblesAt(440))
        down(0, "r", 440)
        assertEquals("r", bubblesAt(440))
        assertEquals("r", bubblesAt(440 + linger))
    }

    @Test fun aRolledOverKeysBubbleStaysUntilItsOwnLiftThenGoesAtOnce() {
        // r20c rec_rollover: Gboard commits the older key and lets go of its press at the newer key's
        // down, but keeps its bubble beside the newer one until the older finger lifts; with the newer
        // finger still down it goes at once then. The newer key's bubble shows at its down, with its
        // press (r21c). The newest lingers after its own lift.
        val linger = PreviewTiming.LINGER_MS
        down(0, "o", 0)
        assertEquals("o", bubblesAt(0))
        down(1, "r", 30)
        assertEquals("o", typed.toString())
        assertFalse("o" in pressed)
        assertTrue("r" in pressed)
        assertEquals(emptyList<String>(), previewHides)
        assertEquals("or", bubblesAt(30))
        assertEquals("or", bubblesAt(59))
        up(0, "o", 60)
        // The older finger's own lift types nothing more; its bubble goes at once beside the held r.
        assertEquals("o", typed.toString())
        assertEquals(listOf("now"), previewHides)
        assertEquals("r", bubblesAt(60))
        up(1, "r", 90)
        assertEquals("or", typed.toString())
        assertEquals(listOf("now", "linger"), previewHides)
        assertEquals("r", bubblesAt(90 + linger - 1))
        assertEquals("", bubblesAt(90 + linger))
    }

    @Test fun aKeptBubbleNeverOutlastsANewerOneWhoseFingerLiftedFirst() {
        // The newer finger lifting first: the older one was already typed at its down and keeps its
        // bubble. Lifted while the newer one's bubble still lingers, it goes at once, so it never stays
        // alone on screen after the newer letter's (Gboard never shows an older bubble after a newer one).
        val linger = PreviewTiming.LINGER_MS
        down(0, "a", 1_000)
        down(1, "b", 1_030)
        assertEquals("a", typed.toString())
        assertEquals("ab", bubblesAt(1_030))
        up(1, "b", 1_060)
        assertEquals("ab", typed.toString())
        assertEquals(listOf("linger"), previewHides)
        assertEquals("ab", bubblesAt(1_060))
        up(0, "a", 1_080)
        assertEquals(listOf("linger", "now"), previewHides)
        assertEquals("b", bubblesAt(1_080))
        assertEquals("b", bubblesAt(1_060 + linger - 1))
        assertEquals("", bubblesAt(1_060 + linger))
        assertEquals("ab", typed.toString())
    }

    @Test fun aKeptBubbleLiftedAfterTheNewerOneHasGoneLingersAsALiftedOne() {
        // The newer finger lifted first and its bubble is gone by the older finger's lift: nothing newer
        // is up, so the kept bubble lingers as a lifted key's does.
        val linger = PreviewTiming.LINGER_MS
        down(0, "a", 1_000)
        down(1, "b", 1_030)
        up(1, "b", 1_060)
        up(0, "a", 1_060 + linger)
        assertEquals(listOf("linger", "linger"), previewHides)
        assertEquals("a", bubblesAt(1_060 + 2 * linger - 1))
        assertEquals("", bubblesAt(1_060 + 2 * linger))
    }

    /**
     * r21c rec_rollover: Gboard draws the newer key's bubble in the frame that first shows it pressed,
     * beside the older finger's kept bubble too. The machine hands the view both in the same call (the
     * view invalidates both there, so they are drawn in one frame) and asks for no timer to show it.
     */
    @Test fun aRolloverLettersBubbleShowsInTheSameEventAsItsPress() {
        val script = listOf(
            Triple(0, "a", 0L) to true, Triple(1, "s", 70L) to true, Triple(0, "a", 100L) to false,
            Triple(0, "d", 140L) to true, Triple(1, "s", 170L) to false, Triple(0, "d", 240L) to false,
        )
        for ((event, isDown) in script) {
            val (id, key, t) = event
            pressCalls.clear()
            if (isDown) {
                down(id, key, t)
                // The older key still held let go, then its press and its own new bubble, all from this one down.
                val older = when (t) {
                    70L -> listOf("letGo:a")
                    140L -> listOf("letGo:s")
                    else -> emptyList()
                }
                assertEquals("$key at $t", older + listOf("press:$key:true", "downPreview:$id:$key"), pressCalls)
            } else {
                up(id, key, t)
                assertTrue("$key's lift shows no bubble", pressCalls.none { it.startsWith("downPreview") })
            }
            // Middle-row letters have no long-press: nothing is left for a timer to do.
            assertEquals("after $key at $t", KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
            when (t) {
                70L -> assertEquals("as", bubblesAt(t))
                100L -> assertEquals("s", bubblesAt(t))
                140L -> assertEquals("ds", bubblesAt(t))
                170L -> assertEquals("d", bubblesAt(t))
            }
        }
        assertEquals("asd", typed.toString())
        assertEquals(3, events.count { it.startsWith("preview:") })
    }

    @Test fun theOlderBubbleGoesAtOnceAtItsLiftBesideANewerLettersBubble() {
        // Gboard r21c: an older key's bubble ends a median +16 / +12 ms after its lift (light / dark), the
        // newer letter's bubble still up: within the frame its lift is drawn in.
        down(0, "a", 0)
        down(1, "s", 70)
        assertEquals("as", bubblesAt(70))
        up(0, "a", 100)
        assertEquals(listOf("now"), previewHides)
        assertEquals("s", bubblesAt(100))
        up(1, "s", 170)
        assertEquals(listOf("now", "linger"), previewHides)
        assertEquals("as", typed.toString())
    }

    /**
     * A newer finger sliding to a neighbour moves its own bubble, beside the kept one; the older
     * finger's lift then removes only its own.
     */
    @Test fun aNewerFingerSlidingBesideAKeptBubbleMovesOnlyItsOwn() {
        down(0, "j", 3_000)
        down(1, "k", 3_030)
        assertEquals("jk", bubblesAt(3_030))
        val (x, y) = center("l")
        move(1, x, y, 3_035)
        assertEquals("jl", bubblesAt(3_035))
        up(0, "j", 3_100)
        assertEquals("l", bubblesAt(3_100))
        up(1, "l", 3_150)
        assertEquals("jl", typed.toString())
        assertEquals(listOf("preview:j", "preview:k", "preview:l"), events.filter { it.startsWith("preview:") })
    }

    /**
     * Gboard r21c rec_rollover: a word's last letter, rolled into a held space, keeps its bubble a median
     * +68 / +60 ms after the space's down (light / dark), past its own lift 30 ms after it. A space,
     * Delete or Enter has no bubble of its own, so the letter's lingers after its lift as a lifted one's.
     */
    @Test fun aWordsLastLetterLingersAtItsLiftWhileSpaceIsHeld() {
        val linger = PreviewTiming.LINGER_MS
        for ((i, key) in listOf("SPACE", "DELETE", "ENTER").withIndex()) {
            val t0 = i * 1_000L
            previewHides.clear()
            typed.clear()
            down(0, "k", t0)
            down(1, key, t0 + 70)
            assertEquals(key, emptyList<String>(), previewHides)
            assertEquals(key, "k", bubblesAt(t0 + 70))
            up(0, "k", t0 + 100)
            // Typed at the space's down, or (Delete and Enter leave older fingers live) at its own lift.
            assertEquals(key, "k", typed.toString())
            assertEquals(key, listOf("linger"), previewHides)
            assertEquals(key, "k", bubblesAt(t0 + 100 + linger - 1))
            assertEquals(key, "", bubblesAt(t0 + 100 + linger))
            lift(1, t0 + 170)
        }
    }

    /** A, B and C each held 100 ms, 40 ms apart: never three bubbles on screen at any ms. */
    @Test fun neverThreeBubblesWithThreeOverlappingLetters() {
        val downs = mapOf(0L to (0 to "a"), 40L to (1 to "s"), 80L to (2 to "d"))
        val ups = mapOf(100L to (0 to "a"), 140L to (1 to "s"), 180L to (2 to "d"))
        var most = 0
        for (t in 0L..300L) {
            ups[t]?.let { (id, key) -> up(id, key, t) }
            downs[t]?.let { (id, key) -> down(id, key, t) }
            val shown = bubblesAt(t).length
            assertTrue("$t ms: ${bubblesAt(t)}", shown <= 2)
            most = maxOf(most, shown)
        }
        assertEquals(2, most)
        assertEquals("asd", typed.toString())
        // The kept bubble of a goes at d's down (one kept at a time), s's at its lift beside d's.
        assertEquals(listOf("now", "now", "linger"), previewHides)
    }

    @Test fun aNewerFingersGestureRemovesTheKeptBubble() {
        // A glide showing its trail on the newer finger: the older letter's kept bubble goes at once.
        down(0, "a", 0)
        down(1, "s", 30)
        clock = 42
        assertEquals("as", bubblesAt(42))
        machine.glideStarted(1)
        machine.glideShown(1)
        assertEquals(listOf("now", "now"), previewHides)
        assertEquals("", bubblesAt(42))
        up(0, "a", 60)
        assertEquals(listOf("now", "now"), previewHides)
        machine.cancelAll()

        // A held space turning into the cursor trackpad while the older letter is still down.
        previewHides.clear()
        down(0, "e", 1_000)
        down(1, "SPACE", 1_030)
        assertEquals("e", bubblesAt(1_030))
        val (x, y) = center("SPACE")
        move(1, x + 30f, y, 1_230)
        assertTrue(events.contains("trackpad:true"))
        assertEquals(listOf("now"), previewHides)
        assertEquals("", bubblesAt(1_230))
        machine.cancelAll()

        // The language card opening on a held space.
        machine.config.spaceLongPressEnabled = true
        previewHides.clear()
        down(0, "e", 2_000)
        down(1, "SPACE", 2_030)
        clock = 2_600
        runTimersUntil(clock)
        assertTrue(events.contains("spaceLongPress"))
        assertEquals(listOf("now"), previewHides)
        assertEquals("", bubblesAt(2_600))
    }

    @Test fun aLastLetterLingeringBesideItsSpaceGoesWhenTheSpaceBecomesTheTrackpadOrTheCard() {
        // e rolled into a held space lingers at its lift; the space turning into the trackpad within
        // that linger removes it at once, as it removes a kept one.
        down(0, "e", 1_000)
        down(1, "SPACE", 1_030)
        up(0, "e", 1_225)
        assertEquals(listOf("linger"), previewHides)
        assertEquals("e", bubblesAt(1_235))
        val (x, y) = center("SPACE")
        move(1, x + 30f, y, 1_235)
        assertTrue(events.contains("trackpad:true"))
        assertEquals("", bubblesAt(1_235))
        machine.cancelAll()

        // The same with the language card opening on the held space.
        machine.config.spaceLongPressEnabled = true
        previewHides.clear()
        events.clear()
        down(0, "e", 2_000)
        down(1, "SPACE", 2_030)
        up(0, "e", 2_510)
        assertEquals(listOf("linger"), previewHides)
        assertEquals("e", bubblesAt(2_530))
        clock = 2_530
        runTimersUntil(clock)
        assertTrue(events.contains("spaceLongPress"))
        assertEquals("", bubblesAt(2_530))
    }

    @Test fun threeOverlappingLettersNeverKeepTwoOlderBubbles() {
        // t, h and e all down at once: e's down types h, whose bubble it keeps; t's kept one goes at once,
        // so the screen shows two bubbles, never three.
        down(0, "t", 0)
        down(1, "h", 20)
        assertEquals("ht", bubblesAt(20))
        down(2, "e", 40)
        assertEquals("th", typed.toString())
        assertEquals(listOf("now"), previewHides)
        assertEquals("eh", bubblesAt(40))
        // t's lift has nothing left to hide; h's goes at once beside the held e.
        up(0, "t", 70)
        assertEquals(listOf("now"), previewHides)
        up(1, "h", 90)
        assertEquals(listOf("now", "now"), previewHides)
        assertEquals("e", bubblesAt(90))
        up(2, "e", 110)
        assertEquals("the", typed.toString())
        assertEquals("e", bubblesAt(110))
    }

    @Test fun everyWayAFingerEndsRemovesItsKeptBubble() {
        // A cancelled pointer (palm): at once.
        down(0, "a", 0)
        down(1, "s", 30)
        clock = 42
        machine.cancel(0)
        assertEquals(listOf("now"), previewHides)
        assertEquals("s", bubblesAt(42))
        machine.cancelAll()
        assertEquals("", bubblesAt(42))

        // Every pointer cancelled (layout replaced, keyboard hidden): at once.
        previewHides.clear()
        down(0, "a", 1_000)
        down(1, "s", 1_030)
        machine.cancelAll()
        assertEquals(listOf("now", "now"), previewHides)
        assertEquals("", bubblesAt(1_030))
        assertEquals(0, machine.pointerCount)

        // A new gesture while fingers were tracked (their lifts lost): released as lifted ones, oldest
        // first, so the kept one goes beside the newer bubble still held then, which lingers.
        previewHides.clear()
        down(0, "a", 2_000)
        down(1, "s", 2_030)
        clock = 2_045
        machine.cancelAll(lingerPreviews = true)
        assertEquals(listOf("linger", "linger"), previewHides)
        assertEquals("s", bubblesAt(2_045))
        assertEquals("", bubblesAt(2_045 + PreviewTiming.LINGER_MS))

        // A down under the kept finger's id (its lift lost): lingers as a lifted one, and goes as the
        // new key's bubble shows.
        previewHides.clear()
        down(0, "a", 3_000)
        down(1, "s", 3_030)
        down(0, "d", 3_050)
        assertEquals("as", typed.toString().takeLast(2))
        assertEquals(listOf("linger"), previewHides)
        assertEquals("ds", bubblesAt(3_050))
        clock = 3_062
        assertEquals("ds", bubblesAt(3_062))
        machine.cancelAll()
        assertEquals(0, machine.pointerCount)
        assertEquals("", bubblesAt(3_062))
    }

    @Test fun aLongPressPanelOpeningOnTheNewerFingerRemovesTheKeptBubble() {
        down(0, "a", 0)
        down(1, "e", 30)
        assertEquals("ae", bubblesAt(30))
        // Both held: e's long-press fires at 330 and the panel opens with no bubble beside it.
        clock = 330
        runTimersUntil(330)
        assertTrue(machine.isMoreKeysOpen)
        assertEquals(listOf("now", "now"), previewHides)
        assertEquals("", bubblesAt(330))
        up(0, "a", 400)
        assertEquals(listOf("now", "now"), previewHides)
        up(1, "e", 500)
        assertEquals(2, typed.length)
        assertEquals('a', typed[0])
    }

    @Test fun aModifierDownStillLetsAnOlderLetterLingerAsALiftedOne() {
        down(0, "a", 0)
        down(1, "SHIFT", 20)
        assertEquals("a", typed.toString())
        assertEquals(listOf("linger"), previewHides)
        up(0, "a", 50)
        assertEquals(listOf("linger"), previewHides)
        up(1, "SHIFT", 80)
        // A kept bubble goes at once as the modifier goes down; the letter its down types lingers.
        previewHides.clear()
        down(0, "c", 1_000)
        down(1, "d", 1_030)
        down(2, "SHIFT", 1_050)
        // The first Shift tap left a one-shot capital for c.
        assertEquals("aCd", typed.toString())
        assertEquals(listOf("now", "linger"), previewHides)
        assertEquals("d", bubblesAt(1_050))
        up(0, "c", 1_060)
        up(1, "d", 1_080)
        assertEquals(listOf("now", "linger"), previewHides)
        up(2, "SHIFT", 1_100)
    }

    @Test fun aFollowBeforeAGlideShowsMovesTheFingersOwnBubble() {
        // The glide branch's pre-glide follow (glideFollow, glideReverted) moves the finger's bubble
        // through showPreview: crossing two letters leaves exactly one bubble, never a lingering trail.
        down(0, "o", 0)
        clock = 20
        output.showPreview(0, board.find("i"))
        clock = 40
        output.showPreview(0, board.find("u"))
        assertEquals("u", bubblesAt(40))
        assertEquals("u", bubblesAt(40 + PreviewTiming.LINGER_MS))
        // The glide's onset then removes that one bubble at once.
        output.hidePreview(0, linger = false)
        assertEquals("", bubblesAt(41))
    }

    @Test fun aSlideStillMovesTheBubble() {
        down(0, "o", 0)
        val (ix, iy) = center("i")
        move(0, ix, iy, 30)
        assertEquals("i", bubblesAt(30))
        up(0, "i", 60)
        assertEquals("i", typed.toString())
        assertEquals("i", bubblesAt(60 + PreviewTiming.LINGER_MS - 1))
    }

    // endregion

    // region rollover

    @Test fun singleTapsTypeOnRelease() {
        down(0, "h", 0)
        assertEquals("", typed.toString())
        up(0, "h", 60)
        tap("i", 200)
        assertEquals("hi", typed.toString())
    }

    /**
     * The error model hears where the finger went down on the key it typed, not where it drifted to before
     * lifting; a key it slid onto (a slide, a glide that typed nothing) was never aimed at.
     */
    @Test fun aTypedKeyHandsOnWhereTheFingerWentDown() {
        val (hx, hy) = center("h")
        clock = 0
        machine.down(0, hx + 7f, hy - 5f, 0)
        move(0, hx + 12f, hy - 2f, 30)
        machine.up(0, hx + 12f, hy - 2f, 60)
        val (ix, iy) = center("i")
        down(0, "o", 200)
        move(0, ix, iy, 230)
        up(0, "i", 260)
        down(0, "q", 400)
        machine.glideStarted(0)
        machine.glideReverted(0, board.find("w"))
        up(0, "w", 460)
        assertEquals("hiw", typed.toString())
        assertEquals(listOf("h@${hx + 7f},${hy - 5f}", "i@NaN,NaN", "w@NaN,NaN"), aims)
    }

    /** In a rollover each finger's key is aimed where that finger went down, also the one typed early. */
    @Test fun rolloverHandsOnEachFingersOwnDownPoint() {
        val (cx, cy) = center("c")
        val (dx, dy) = center("d")
        clock = 0
        machine.down(0, cx - 4f, cy + 3f, 0)
        machine.down(1, dx + 6f, dy, 30)
        machine.up(1, dx + 9f, dy, 80)
        machine.up(0, cx, cy, 120)
        assertEquals("cd", typed.toString())
        assertEquals(listOf("c@${cx - 4f},${cy + 3f}", "d@${dx + 6f},$dy"), aims)
    }

    @Test fun twoThumbInterleavingKeepsExactOrder() {
        // a down, b down, b up, a up: the older finger is typed first, as the newer one goes down.
        down(0, "a", 0)
        down(1, "b", 30)
        up(1, "b", 80)
        assertEquals("ab", typed.toString())
        up(0, "a", 120)
        assertEquals("ab", typed.toString())

        // Plain rollover: a down, b down, a up, b up.
        typed.clear()
        down(0, "c", 200)
        down(1, "d", 230)
        up(0, "c", 260)
        up(1, "d", 300)
        assertEquals("cd", typed.toString())
    }

    @Test fun threeFingersKeepOrder() {
        down(0, "t", 0)
        down(1, "h", 20)
        down(2, "e", 40)
        up(2, "e", 70)
        up(0, "t", 80)
        up(1, "h", 90)
        assertEquals("the", typed.toString())
    }

    @Test fun anOlderFingerIsTypedWhenANewerKeyGoesDown() {
        down(0, "a", 0)
        assertTrue("a" in pressed)
        down(1, "k", 20)
        // Gboard (r18c, r19c rec_rollover): the older key is committed and let go at the newer one's down.
        assertEquals("a", typed.toString())
        assertFalse("a" in pressed)
        assertTrue("k" in pressed)
        // Typed already, the older finger no longer slides: rolling onto s changes nothing.
        val (sx, sy) = center("s")
        move(0, sx, sy, 40)
        assertFalse("s" in pressed)
        up(1, "k", 70)
        assertEquals("ak", typed.toString())
        up(0, "s", 90)
        assertEquals("ak", typed.toString())
    }

    @Test fun aFingerTypedByANewerDownDoesNothingMoreOnItsLift() {
        // Two fingers on the same key: each keeps a bubble of its own (the newer one's never takes the
        // older one's kept bubble over). The older one's lift must not let go of the newer one's press,
        // nor type or buzz again: it only removes its own kept bubble, the newer one's stays.
        down(0, "l", 0)
        down(1, "l", 30)
        assertEquals("l", typed.toString())
        assertTrue("l" in pressed)
        assertEquals("ll", bubblesAt(30))
        val eventsBefore = events.toList()
        up(0, "l", 60)
        assertTrue("l" in pressed)
        assertEquals(eventsBefore, events)
        assertEquals(listOf("now"), previewHides)
        assertEquals("l", bubblesAt(60))
        assertEquals("l", typed.toString())
        up(1, "l", 90)
        assertEquals("ll", typed.toString())
        assertFalse("l" in pressed)
        assertEquals("l", bubblesAt(90 + PreviewTiming.LINGER_MS - 1))
        assertEquals("", bubblesAt(90 + PreviewTiming.LINGER_MS))
    }

    @Test fun aHeldSpaceIsTypedAndLetGoAtTheNextLettersDown() {
        // r19c rec_rollover: Gboard's held space shows pressed in two frames and is let go at q's
        // down, though it is held 50 ms more.
        typed.append("the")
        down(0, "SPACE", 0)
        assertTrue("SPACE" in pressed)
        down(1, "q", 70)
        assertEquals("the ", typed.toString())
        assertFalse("SPACE" in pressed)
        assertTrue("q" in pressed)
        // Typed before q's bubble shows, so the space lands before the letter.
        assertTrue(events.indexOf("text: ") < events.lastIndexOf("preview:q"))
        up(0, "SPACE", 100)
        assertEquals("the ", typed.toString())
        up(1, "q", 170)
        assertEquals("the q", typed.toString())
    }

    @Test fun aWordsLastLetterIsTypedAtSpacesDownAndItsBubbleLingersAfterItsLift() {
        // r20c rec_rollover: e is typed and let go as space goes down, its bubble kept until e lifts
        // 30 ms later; the space has no bubble, so e's then lingers as a lifted one's (Gboard r21c: e's
        // ended +104 / +79 ms after the space's down, light / dark).
        down(0, "e", 0)
        down(1, "SPACE", 70)
        assertEquals("e", typed.toString())
        assertEquals(emptyList<String>(), previewHides)
        assertEquals("e", bubblesAt(70))
        assertFalse("e" in pressed)
        // e's long-press (due at 300) is gone with it.
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
        up(0, "e", 100)
        assertEquals(listOf("linger"), previewHides)
        assertEquals("e", bubblesAt(100))
        assertEquals("", bubblesAt(100 + PreviewTiming.LINGER_MS))
        runTimersUntil(1_000)
        assertFalse(machine.isMoreKeysOpen)
        up(1, "SPACE", 170)
        assertEquals("e ", typed.toString())
    }

    /**
     * A letter rolled into Space, with no newer key before Space lifts: Space is typed and let go at its
     * own up and keeps its [PreviewTiming.SPACE_PRESS_HOLD_MS] there, as a tapped space does; the letter,
     * typed at Space's down, keeps its bubble to its own lift and then lingers [PreviewTiming.LINGER_MS].
     */
    @Test fun aLetterRolledIntoSpaceEndsAtItsOwnLiftAndSpaceAtItsOwnUpPlusItsHold() {
        val hold = PreviewTiming.SPACE_PRESS_HOLD_MS
        val linger = PreviewTiming.LINGER_MS
        typed.append("th")
        down(0, "e", 1_000)
        down(1, "SPACE", 1_070)
        assertEquals("the", typed.toString())
        assertTrue(looksPressedAt("SPACE", 1_070))
        assertFalse(looksPressedAt("e", 1_070))
        assertEquals("e", bubblesAt(1_070))
        up(0, "e", 1_100)
        assertEquals(listOf("linger"), previewHides)
        // A kept bubble: it lingers without a frame per vsync, and the overlay draws once when it goes.
        assertEquals(listOf("linger"), keptHides)
        val e = (0 until bubbles.capacity).single { bubbles.isVisible(it, 1_100) }
        for (t in 1_100L until 1_100L + linger) assertFalse("$t ms", bubbles.isAnimating(e, t))
        assertEquals(1_100 + linger, bubbles.quietUntil(e))
        assertEquals("e", bubblesAt(1_100 + linger - 1))
        assertEquals("", bubblesAt(1_100 + linger))
        // Space, still held all along, is typed at its own up and holds its pressed look 8 ms more.
        assertTrue(looksPressedAt("SPACE", 1_169))
        up(1, "SPACE", 1_170)
        assertEquals("the ", typed.toString())
        assertTrue(pressCalls.contains("press:SPACE:false"))
        assertFalse(pressCalls.contains("letGo:SPACE"))
        for (t in 1_170L until 1_170L + hold) assertTrue("$t ms", looksPressedAt("SPACE", t))
        assertFalse(looksPressedAt("SPACE", 1_170 + hold))
    }

    /**
     * rec_rollover (a key every 70 ms, each held 100 ms): e rolled into Space, then q goes down while
     * Space is still held. Gboard draws Space at rest in the frame that first shows q pressed with its
     * bubble (r21c and r22c, 12 of 12 such taps), 30 ms before Space lifts. So q's down lets Space go
     * with no hold, in the same call as q's press and bubble, and Space's own up changes nothing; e's
     * bubble lingers from its own lift until q's bubble replaces it.
     */
    @Test fun aSpaceTypedByTheNextLettersDownIsAtRestInThatLettersFrame() {
        typed.append("th")
        down(0, "e", 1_000)
        down(1, "SPACE", 1_070)
        up(0, "e", 1_100)
        assertEquals(listOf("linger"), previewHides)
        pressCalls.clear()
        down(0, "q", 1_140)
        assertEquals("the ", typed.toString())
        // Space let go first (typed before q's bubble shows), then q's press and bubble: one event, one frame.
        assertEquals(listOf("letGo:SPACE", "press:q:true", "downPreview:0:q"), pressCalls)
        assertFalse(looksPressedAt("SPACE", 1_140))
        assertTrue(looksPressedAt("q", 1_140))
        // e's bubble, lingering since its lift 40 ms ago (under its 48), goes as q's shows.
        assertEquals("q", bubblesAt(1_140))
        pressCalls.clear()
        up(1, "SPACE", 1_170)
        assertEquals(emptyList<String>(), pressCalls)
        assertFalse(looksPressedAt("SPACE", 1_170))
        up(0, "q", 1_240)
        assertEquals("the q", typed.toString())
        // q, lifted with nothing newer down, lingers as a tapped key does: with a frame per vsync, as before.
        assertEquals(listOf("linger"), keptHides)
        assertEquals(listOf("linger", "linger"), previewHides)
        val q = (0 until bubbles.capacity).single { bubbles.isVisible(it, 1_240) }
        assertTrue(bubbles.isAnimating(q, 1_240 + PreviewTiming.LINGER_MS - 1))
        assertEquals(0L, bubbles.quietUntil(q))
    }

    @Test fun aSpaceWhoseLanguageLongPressIsArmedIsSimplyTyped() {
        machine.config.spaceLongPressEnabled = true
        down(0, "SPACE", 0)
        down(1, "a", 100)
        assertEquals(" ", typed.toString())
        runTimersUntil(1_000)
        assertFalse(events.contains("spaceLongPress"))
        up(1, "a", 1_000)
        up(0, "SPACE", 1_100)
        assertEquals(" a", typed.toString())
    }

    @Test fun aTrackpadDragIsNotTypedByANewLetter() {
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x + 30f, y, 200)
        assertTrue(events.contains("trackpad:true"))
        down(1, "a", 240)
        assertEquals("", typed.toString())
        assertTrue("SPACE" in pressed)
        move(0, x + 60f, y, 280)
        assertEquals(4, cursorTotal())
        up(1, "a", 300)
        assertEquals("a", typed.toString())
        machine.up(0, x + 60f, y, 350)
        assertEquals("a", typed.toString())
        assertEquals("trackpad:false", events.last { it.startsWith("trackpad") })
    }

    @Test fun aGlidingFingerIsNotTypedByANewLetter() {
        down(0, "h", 0)
        machine.glideStarted(0)
        down(1, "k", 100)
        assertEquals("", typed.toString())
        assertFalse(machine.blocksGlide(0))
        up(1, "k", 150)
        assertEquals("k", typed.toString())
        machine.glideTyped(0)
        assertEquals("k", typed.toString())
        assertEquals(0, machine.pointerCount)
    }

    @Test fun aLongPressPanelOwnerIsUnaffectedByANewFinger() {
        down(0, "e", 0)
        runTimersUntil(300)
        assertTrue(machine.isMoreKeysOpen)
        down(1, "k", 350)
        assertTrue(machine.isMoreKeysOpen)
        assertEquals("", typed.toString())
        lift(1, 400)
        assertEquals("", typed.toString())
        lift(0, 500)
        // The panel's choice, and nothing for the other finger.
        assertEquals(1, typed.length)
        assertTrue(typed[0] in "3éèêëē")
        assertFalse(machine.isMoreKeysOpen)
    }

    @Test fun shiftAndSymbolChordsAreUnaffectedByANewLetter() {
        // Shift held: the older letter is typed at the newer one's down, both capitals; Shift stays held.
        down(0, "SHIFT", 0)
        down(1, "a", 40)
        down(2, "b", 80)
        assertEquals("A", typed.toString())
        assertEquals(listOf("shift:ON:held"), shiftEvents())
        up(1, "a", 100)
        up(2, "b", 120)
        up(0, "SHIFT", 200)
        assertEquals("AB", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)

        // Slid from Shift onto z: that finger ends its chord on its own lift, after a newer letter's.
        typed.clear()
        down(0, "SHIFT", 1_000)
        val (zx, zy) = center("z")
        move(0, zx, zy, 1_040)
        down(1, "k", 1_060)
        assertEquals("", typed.toString())
        up(1, "k", 1_100)
        assertEquals("Zk", typed.toString())
        machine.up(0, zx, zy, 1_120)
        assertEquals("Zk", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)

        // ?123 held: symbols roll over among themselves and the chord stays until ?123 lifts.
        typed.clear()
        down(0, "?123", 2_000)
        down(1, "1", 2_040)
        down(2, "2", 2_080)
        assertEquals("1", typed.toString())
        assertTrue(machine.isSymbolKeyHeld)
        assertFalse(events.contains("symbolChordEnd"))
        lift(1, 2_100)
        lift(2, 2_120)
        assertEquals("12", typed.toString())
        lift(0, 2_200)
        assertEquals(1, events.count { it == "symbolChordEnd" })
    }

    @Test fun aLetterTypedEarlyFirstLetsAnOlderEnterAct() {
        // Enter stays live when b goes down; c's down types b, but Enter went down first and acts first.
        down(0, "ENTER", 0)
        down(1, "b", 40)
        down(2, "c", 80)
        assertEquals("\nb", typed.toString())
        up(0, "ENTER", 100)
        up(1, "b", 110)
        up(2, "c", 150)
        assertEquals("\nbc", typed.toString())
    }

    @Test fun aLetterTypedEarlyFirstEndsAnOlderShiftSlide() {
        // Shift slid onto z, then k and l: l's down types k, and z (older, slid from Shift) before it,
        // so only z is a capital.
        down(0, "SHIFT", 0)
        val (zx, zy) = center("z")
        move(0, zx, zy, 40)
        down(1, "k", 60)
        down(2, "l", 100)
        assertEquals("Zk", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)
        up(1, "k", 120)
        machine.up(0, zx, zy, 130)
        up(2, "l", 160)
        assertEquals("Zkl", typed.toString())
    }

    @Test fun aKeyAnOlderSpaceReplacedNeitherShowsNorClicks() {
        // "5", then space held and a rolled-over letter: the space returns to the letters at the letter's
        // down, so the key under the new finger is gone. The view ends that touch; it never shows pressed.
        spaceLeavesSymbols = true
        board.rows = place(symbols)
        tap("5", 0)
        down(0, "SPACE", 100)
        val (x, y) = center("4")
        val feedbackBefore = events.count { it.startsWith("feedback:") }
        clock = 170
        machine.down(1, x, y, 170)
        assertEquals("5 ", typed.toString())
        assertEquals(feedbackBefore, events.count { it.startsWith("feedback:") })
        assertTrue(pressed.isEmpty())
        assertEquals("", bubblesAt(170))
        machine.up(1, x, y, 220)
        lift(0, 230)
        assertEquals("5 ", typed.toString())
        assertEquals(0, machine.pointerCount)
    }

    @Test fun aNewDeleteLeavesAnOlderLetterToItsOwnRule() {
        // Delete is not a letter or space: the older letter stays live until a lift or Delete's first act.
        typed.append("ab")
        down(0, "c", 0)
        down(1, "DELETE", 40)
        assertEquals("ab", typed.toString())
        assertTrue("c" in pressed)
        up(1, "DELETE", 100)
        assertEquals(listOf("text:c", "delete:0"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        up(0, "c", 150)
        assertEquals("ab", typed.toString())
    }

    @Test fun rolloverDoesNotOpenTheOlderFingersPopup() {
        down(0, "e", 0)
        down(1, "r", 100)
        // e's long-press (due at 300) was cancelled by the second finger; r's is due at 400.
        machine.onTimer(350)
        assertFalse(machine.isMoreKeysOpen)
        up(1, "r", 380)
        up(0, "e", 390)
        assertEquals("er", typed.toString())
    }

    @Test fun modifierDownTypesOlderFingersFirst() {
        down(0, "a", 0)
        down(1, "SHIFT", 20)
        // a was typed in lower case before Shift went on.
        assertEquals("a", typed.toString())
        assertEquals("shift:ON:held", shiftEvents().single())
        up(1, "SHIFT", 80)
        up(0, "a", 90)
        tap("b", 150)
        assertEquals("aB", typed.toString())
    }

    @Test fun spaceHeldWhileTheNextLetterLandsIsTypedFirst() {
        down(0, "SPACE", 0)
        down(1, "w", 30)
        up(1, "w", 80)
        up(0, "SPACE", 100)
        assertEquals(" w", typed.toString())
    }

    @Test fun cancelledPointerTypesNothing() {
        down(0, "a", 0)
        machine.cancel(0)
        tap("b", 100)
        assertEquals("b", typed.toString())
    }

    @Test fun enterTappedWhileALetterIsHeldTypesTheLetterFirst() {
        down(0, "k", 0)
        tap("ENTER", 30, id = 1)
        assertEquals("k\n", typed.toString())
        up(0, "k", 120)
        assertEquals("k\n", typed.toString())
    }

    @Test fun reusedPointerIdWithoutAnUpDropsTheStaleLetter() {
        down(0, "a", 0)
        // The system lost a's UP and reuses id 0: a types nothing, b types normally.
        down(0, "b", 100)
        assertEquals(1, machine.pointerCount)
        up(0, "b", 160)
        assertEquals("b", typed.toString())
    }

    @Test fun anEleventhFingerIsIgnored() {
        val keys = "qwertyuiop"
        for (i in keys.indices) down(i, keys[i].toString(), i * 10L)
        assertEquals(KeyTouchMachine.MAX_POINTERS, machine.pointerCount)
        down(10, "a", 200)
        assertEquals(KeyTouchMachine.MAX_POINTERS, machine.pointerCount)
        for (i in keys.indices) lift(i, 300L + i)
        machine.up(10, 0f, 75f, 400)
        assertEquals(keys, typed.toString())
    }

    @Test fun aModifierLandingLeavesASpaceDragAlone() {
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x + 30f, y, 200)
        assertTrue(events.contains("trackpad:true"))
        down(1, "SHIFT", 240)
        // The trackpad finger is in a gesture: it is not typed (no space) and keeps moving the cursor.
        assertEquals("", typed.toString())
        move(0, x + 60f, y, 280)
        // 17 dp to the first character, 12.6 dp per further one: 60 dp is four.
        assertEquals(4, cursorTotal())
        lift(1, 300)
        machine.up(0, x + 60f, y, 350)
        assertEquals("", typed.toString())
        assertEquals("trackpad:false", events.last { it.startsWith("trackpad") })
    }

    @Test fun cancelAllTypesNothing() {
        down(0, "a", 0)
        down(1, "ENTER", 10)
        machine.cancelAll()
        up(0, "a", 50)
        up(1, "ENTER", 60)
        assertEquals("", typed.toString())
        assertEquals(0, machine.pointerCount)
        // b's down typed a (rollover); the cancel takes back only b, still a plain press.
        down(0, "a", 100)
        down(1, "b", 110)
        assertEquals("a", typed.toString())
        machine.cancelAll()
        up(0, "a", 150)
        up(1, "b", 160)
        assertEquals("a", typed.toString())
        assertEquals(0, machine.pointerCount)
    }

    // endregion

    // region sliding

    @Test fun slidingNeedsEightDpPastTheKeyFace() {
        down(0, "a", 0)
        val a = board.find("a")
        // 7 px past a's face edge (already inside s's hit area): still a.
        move(0, a.faceRight + 7f, 75f, 20)
        up(0, "a", 60)
        assertEquals("a", typed.toString())

        typed.clear()
        down(0, "a", 100)
        move(0, a.faceRight + 9f, 75f, 120)
        machine.up(0, a.faceRight + 9f, 75f, 160)
        assertEquals("s", typed.toString())
    }

    @Test fun slidingRestartsTheLongPressTimer() {
        down(0, "w", 0)
        val (ex, ey) = center("e")
        move(0, ex, ey, 250)
        machine.onTimer(320)
        assertFalse(machine.isMoreKeysOpen)
        machine.onTimer(550)
        assertTrue(machine.isMoreKeysOpen)
    }

    // endregion

    // region shift

    @Test fun shiftTapGivesOneCapital() {
        tap("SHIFT", 0)
        assertEquals(listOf("shift:ON:held", "shift:ON"), shiftEvents())
        tap("h", 500)
        tap("i", 700)
        assertEquals("Hi", typed.toString())
    }

    @Test fun shiftTapWhileOnTurnsItOffOnRelease() {
        board.shiftState = ShiftState.ON
        down(0, "SHIFT", 0)
        assertEquals(ShiftState.ON, board.shiftState)
        up(0, "SHIFT", 80)
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    @Test fun doubleTapWithinThreeHundredMsOfReleaseLocksCaps() {
        tap("SHIFT", 0) // released at 60
        down(0, "SHIFT", 60 + 290)
        assertEquals(ShiftState.LOCKED, board.shiftState)
        up(0, "SHIFT", 420)
        assertEquals(ShiftState.LOCKED, board.shiftState)
        tap("a", 600)
        tap("b", 700)
        assertEquals("AB", typed.toString())
        // One more tap unlocks.
        tap("SHIFT", 1500)
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    @Test fun doubleTapOutOfCapsLockStaysOff() {
        board.shiftState = ShiftState.LOCKED
        tap("SHIFT", 0) // unlocks, released at 60
        assertEquals(ShiftState.OFF, board.shiftState)
        down(0, "SHIFT", 60 + 200)
        assertEquals(ShiftState.OFF, board.shiftState)
        up(0, "SHIFT", 330)
        assertEquals(ShiftState.OFF, board.shiftState)
        tap("a", 500)
        assertEquals("a", typed.toString())
        // The ignored tap does not start a new double tap either; a later tap shifts as usual.
        tap("SHIFT", 600)
        assertEquals(ShiftState.ON, board.shiftState)
    }

    @Test fun slowTapAfterUnlockingShifts() {
        board.shiftState = ShiftState.LOCKED
        tap("SHIFT", 0) // unlocks, released at 60
        down(0, "SHIFT", 60 + 301)
        assertEquals(ShiftState.ON, board.shiftState)
        up(0, "SHIFT", 440)
        assertEquals(ShiftState.ON, board.shiftState)
    }

    @Test fun doubleTapFromOnLocksCaps() {
        board.shiftState = ShiftState.ON
        tap("SHIFT", 0) // ON -> OFF, released at 60
        assertEquals(ShiftState.OFF, board.shiftState)
        down(0, "SHIFT", 60 + 100)
        assertEquals(ShiftState.LOCKED, board.shiftState)
        up(0, "SHIFT", 220)
        assertEquals(ShiftState.LOCKED, board.shiftState)
    }

    @Test fun reusedPointerIdDoesNotUndoASettledShift() {
        // Shift is flushed (released) by a modifier landing, then its id comes back without an UP.
        tap("SHIFT", 0)
        assertEquals(ShiftState.ON, board.shiftState)
        down(0, "SHIFT", 1_000)
        down(1, "?123", 1_050) // flushes the Shift finger: ON -> OFF
        val settled = board.shiftState
        lift(1, 1_100)
        board.rows = place(letters)
        down(0, "a", 1_200) // id 0 reused while the machine still tracks the released Shift
        assertEquals(settled, board.shiftState)
        assertEquals(1, shiftEvents().count { it == "shift:$settled" })
    }

    @Test fun slowSecondTapDoesNotLock() {
        tap("SHIFT", 0) // released at 60
        down(0, "SHIFT", 60 + 301)
        up(0, "SHIFT", 440)
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    @Test fun letterBetweenShiftTapsPreventsLock() {
        tap("SHIFT", 0)
        tap("a", 100)
        down(0, "SHIFT", 200)
        assertEquals(ShiftState.ON, board.shiftState)
    }

    @Test fun shiftChordThenTapDoesNotLock() {
        down(0, "SHIFT", 0)
        down(1, "a", 50)
        up(1, "a", 100)
        up(0, "SHIFT", 150)
        assertEquals(ShiftState.OFF, board.shiftState)
        down(0, "SHIFT", 250)
        assertEquals(ShiftState.ON, board.shiftState)
    }

    @Test fun shiftHeldAsChordTypesCapitalsThenReleases() {
        down(0, "SHIFT", 0)
        tap("a", 50, id = 1)
        tap("b", 150, id = 1)
        up(0, "SHIFT", 300)
        tap("c", 400)
        assertEquals("ABc", typed.toString())
        assertEquals(listOf("shift:ON:held", "shift:OFF"), shiftEvents())
    }

    @Test fun releasingShiftWhileTheLetterIsStillDownStillCapitalises() {
        down(0, "SHIFT", 0)
        down(1, "a", 50)
        up(0, "SHIFT", 90)
        up(1, "a", 120)
        assertEquals("A", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    @Test fun slideFromShiftOntoALetterTypesOneCapital() {
        down(0, "SHIFT", 0)
        val (zx, zy) = center("z")
        move(0, zx, zy, 40)
        machine.up(0, zx, zy, 80)
        tap("a", 200)
        assertEquals("Za", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    @Test fun shiftHeldWithRolledOverLettersCapitalisesBoth() {
        down(0, "SHIFT", 0)
        down(1, "a", 40)
        down(2, "b", 60)
        up(1, "a", 90)
        up(2, "b", 110)
        up(0, "SHIFT", 200)
        assertEquals("AB", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    @Test fun cancelledShiftPressRestoresTheStateBefore() {
        down(0, "SHIFT", 0)
        assertEquals(ShiftState.ON, board.shiftState)
        machine.cancelAll()
        assertEquals(ShiftState.OFF, board.shiftState)
        // Nor does it start a double tap.
        down(0, "SHIFT", 100)
        assertEquals(ShiftState.ON, board.shiftState)
    }

    @Test fun cancelledShiftChordKeepsWhatWasTyped() {
        down(0, "SHIFT", 0)
        tap("a", 40, id = 1)
        machine.cancel(0)
        assertEquals("A", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)
        tap("b", 200)
        assertEquals("Ab", typed.toString())
    }

    @Test fun capsLockSurvivesAChord() {
        board.shiftState = ShiftState.LOCKED
        down(0, "SHIFT", 0)
        tap("a", 40, id = 1)
        up(0, "SHIFT", 120)
        assertEquals(ShiftState.LOCKED, board.shiftState)
    }

    // endregion

    // region ?123

    @Test fun symbolKeyTapStaysInSymbols() {
        tap("?123", 0)
        assertEquals("@", board.rows[1].first().toString())
        assertFalse(events.contains("symbolChordEnd"))
    }

    @Test fun symbolChordTypesASymbolAndReturnsToLetters() {
        down(0, "?123", 0)
        tap("!", 60, id = 1)
        lift(0, 200)
        assertEquals("!", typed.toString())
        assertTrue(events.contains("symbolChordEnd"))
        assertEquals("q", board.rows[0].first().toString())
    }

    @Test fun slideFromSymbolKeyOntoASymbolAndBack() {
        down(0, "?123", 0)
        val (x, y) = center("(")
        move(0, x, y, 50)
        machine.up(0, x, y, 120)
        assertEquals("(", typed.toString())
        assertTrue(events.contains("symbolChordEnd"))
        assertEquals("q", board.rows[0].first().toString())
    }

    @Test fun symbolKeyHeldOnlyWhileAFingerIsOnIt() {
        assertFalse(machine.isSymbolKeyHeld)
        down(0, "?123", 0)
        assertTrue(machine.isSymbolKeyHeld)
        // Typing with the other thumb keeps it held (the service must not switch back meanwhile).
        tap("!", 60, id = 1)
        assertEquals(listOf(true), symbolHeldWhenTyped)
        lift(0, 200)
        assertFalse(machine.isSymbolKeyHeld)

        // Rollover: ?123 lifted before the symbol finger, which is typed first, still as a chord.
        down(0, "?123", 1_000)
        down(1, "@", 1_040)
        lift(0, 1_080)
        assertEquals(listOf(true, true), symbolHeldWhenTyped)
        assertEquals("!@", typed.toString())
        lift(1, 1_100)
        assertEquals("!@", typed.toString())

        // Slid onto a symbol: by the time that symbol is typed, ?123 no longer counts as held.
        down(0, "?123", 2_000)
        val (x, y) = center("(")
        move(0, x, y, 2_050)
        assertFalse(machine.isSymbolKeyHeld)
        machine.up(0, x, y, 2_100)
        assertEquals("!@(", typed.toString())
        assertEquals(listOf(true, true, false), symbolHeldWhenTyped)
    }

    @Test fun spaceDuringASymbolChordTypesAndTheChordStillEnds() {
        down(0, "?123", 0)
        tap("1", 50, id = 1)
        tap("SPACE", 120, id = 1)
        assertEquals("1 ", typed.toString())
        assertFalse(events.contains("symbolChordEnd"))
        lift(0, 300)
        assertEquals(1, events.count { it == "symbolChordEnd" })
    }

    @Test fun cancellingASymbolChordReturnsToLetters() {
        down(0, "?123", 0)
        tap("!", 50, id = 1)
        machine.cancelAll()
        assertEquals(1, events.count { it == "symbolChordEnd" })
        assertEquals("q", board.rows[0].first().toString())
        // A plain ?123 press that is cancelled typed nothing, so it stays on the symbols.
        events.clear()
        down(0, "?123", 500)
        machine.cancel(0)
        assertFalse(events.contains("symbolChordEnd"))
    }

    @Test fun symbolsPageKeysSwitchOnTouchDownAndTypeNothing() {
        tap("?123", 0)
        down(0, "=\\<", 100)
        assertTrue(events.contains("switch:TO_MORE_SYMBOLS"))
        lift(0, 160)
        down(0, "1234", 300)
        assertTrue(events.contains("switch:TO_NUMBERS"))
        lift(0, 360)
        assertEquals("", typed.toString())
        assertFalse(events.contains("symbolChordEnd"))
    }

    @Test fun symbolKeyDownTypesAnOlderLetterFirst() {
        down(0, "a", 0)
        down(1, "?123", 30)
        assertEquals("a", typed.toString())
        assertEquals("switch:TO_SYMBOLS", events.last())
        lift(1, 80)
        lift(0, 100)
        assertEquals("a", typed.toString())
        assertFalse(events.contains("symbolChordEnd"))
    }

    @Test fun abcSwitchesOnTouchDown() {
        tap("?123", 0)
        down(0, "ABC", 200)
        assertTrue(events.contains("switch:TO_LETTERS"))
        lift(0, 260)
        assertEquals("", typed.toString())
    }

    // endregion

    // region long press

    @Test fun longPressNeedsThreeHundredMs() {
        down(0, "e", 1_000)
        machine.onTimer(1_299)
        assertFalse(machine.isMoreKeysOpen)
        assertEquals(1_300L, machine.nextDeadline())
        machine.onTimer(1_300)
        assertTrue(machine.isMoreKeysOpen)
        assertEquals("3éèêëē", events.first { it.startsWith("moreKeys:") }.removePrefix("moreKeys:"))
        assertTrue(events.contains("haptic:LONG_PRESS"))
    }

    @Test fun longPressDelayIsConfigurable() {
        machine.config.longPressMs = 500L
        down(0, "e", 0)
        machine.onTimer(400)
        assertFalse(machine.isMoreKeysOpen)
        machine.onTimer(500)
        assertTrue(machine.isMoreKeysOpen)
    }

    /**
     * LatinIME (and Gboard) arm the long-press as they handle the touch-down, as Delete's first repeat
     * is ([TouchConfig.handledAt]): a down handled 12 ms after its event opens its panel 300 ms after
     * that, in step with the key bubble drawn as it is handled.
     */
    @Test fun letterLongPressIsArmedWhenTheDownIsHandled() {
        var now = 1_012L
        machine = KeyTouchMachine(board, output, TouchConfig(density = 1f, clock = TouchConfig.Clock { now }))
        down(0, "e", 1_000)
        assertEquals(1_312L, machine.nextDeadline())
        now = 1_311L
        machine.onTimer(now)
        assertFalse(machine.isMoreKeysOpen)
        now = 1_312L
        machine.onTimer(now)
        assertTrue(machine.isMoreKeysOpen)
    }

    @Test fun slidingOntoAnotherLetterArmsItsLongPressWhenHandled() {
        var now = 0L
        machine = KeyTouchMachine(board, output, TouchConfig(density = 1f, clock = TouchConfig.Clock { now }))
        down(0, "w", 0)
        val (x, y) = center("e")
        now = 108L
        move(0, x, y, 100)
        assertEquals(408L, machine.nextDeadline())
    }

    @Test fun globeAndSpaceLongPressesAreArmedWhenHandled() {
        board.rows = place(lettersWithGlobe)
        var now = 2_005L
        machine = KeyTouchMachine(board, output, TouchConfig(density = 1f, clock = TouchConfig.Clock { now }))
        down(0, "LANGUAGE", 2_000)
        assertEquals(2_005L + TouchConfig.LONG_PRESS_MS, machine.nextDeadline())
        lift(0, 2_050)
        machine.config.spaceLongPressEnabled = true
        now = 3_009L
        down(1, "SPACE", 3_000)
        assertEquals(3_009L + machine.config.spaceLongPressMs, machine.nextDeadline())
    }

    @Test fun aHandlingClockBehindTheEventArmsFromTheEvent() {
        machine = KeyTouchMachine(board, output, TouchConfig(density = 1f, clock = TouchConfig.Clock { 990L }))
        down(0, "e", 1_000)
        assertEquals(1_300L, machine.nextDeadline())
    }

    /** The view prepares the panel's drawing ahead of its long-press: laid out exactly as it opens. */
    @Test fun theUpcomingPanelIsLaidOutAsItWillOpen() {
        down(0, "e", 0)
        assertEquals(300L, machine.upcomingMoreKeysAt())
        val ahead = MoreKeysPanel()
        assertEquals("e", machine.layoutUpcomingMoreKeys(ahead).toString())
        machine.onTimer(300)
        val shown = moreKeysPanel!!
        assertEquals(shown.count, ahead.count)
        for ((a, b) in listOf(ahead.left to shown.left, ahead.top to shown.top, ahead.right to shown.right, ahead.bottom to shown.bottom, ahead.pivotX to shown.pivotX, ahead.pivotY to shown.pivotY)) {
            assertEquals(b, a, 0f)
        }
        for (i in 0 until shown.count) {
            assertEquals(shown.cellLeft(i), ahead.cellLeft(i), 0f)
            assertEquals(shown.cellTop(i), ahead.cellTop(i), 0f)
        }
        assertEquals(shown.selected, ahead.selected)
        // Open now: nothing is still to come.
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.upcomingMoreKeysAt())
        assertEquals(null, machine.layoutUpcomingMoreKeys(ahead))
    }

    /**
     * The view's preparation ([PanelPrepSchedule], [PreparedPanel]) driven by the machine as
     * KeyboardView drives it: prepared 50 ms before the long-press, dropped on a lift, reused by the
     * panel that opens, and dropped and posted again when the finger slides onto another letter.
     */
    @Test fun thePanelPreparedAheadFollowsTheHeldKey() {
        val schedule = PanelPrepSchedule(leadMs = 50L)
        val prepared = PreparedPanel()
        val ahead = MoreKeysPanel()
        var recorded = false
        var records = 0
        fun prep() {
            val slot = machine.layoutUpcomingMoreKeys(ahead) ?: return
            recorded = true
            records++
            prepared.hold(ahead, 0f, 0f, board.keyOf(slot).popup)
        }
        fun reschedule(): Int {
            val action = schedule.update(machine.upcomingMoreKeysAt())
            if (action and PanelPrepSchedule.DROP != 0 && prepared.release()) recorded = false
            return action
        }

        // Held until 50 ms before the deadline: prepared. Lifted: dropped, its layers released.
        down(0, "e", 0)
        assertEquals(PanelPrepSchedule.POST, reschedule())
        assertEquals(250L, schedule.prepAt)
        prep()
        assertTrue(prepared.isHeld)
        lift(0, 280)
        assertEquals(PanelPrepSchedule.DROP, reschedule())
        assertFalse(prepared.isHeld)
        assertFalse(recorded)

        // Held again until it fires: the opening panel reuses the layers, nothing is recorded again.
        down(1, "e", 1_000)
        assertEquals(PanelPrepSchedule.POST, reschedule())
        prep()
        machine.onTimer(1_300)
        assertTrue(machine.isMoreKeysOpen)
        assertTrue(prepared.open(moreKeysPanel!!, 0f, 0f, moreKeysItems, recorded))
        assertEquals(2, records)
        // Opened: no letter long-press is still to come, and the drop that follows finds nothing held.
        assertEquals(PanelPrepSchedule.DROP, reschedule())
        assertTrue(recorded)
        lift(1, 1_400)
        reschedule()

        // Slid onto another letter before the deadline: dropped, and posted again for the new key.
        down(2, "w", 2_000)
        reschedule()
        prep()
        val (x, y) = center("e")
        move(2, x, y, 2_100)
        assertEquals(PanelPrepSchedule.DROP or PanelPrepSchedule.POST, reschedule())
        assertFalse(prepared.isHeld)
        assertEquals(2_350L, schedule.prepAt)
    }

    @Test fun onlyAHeldLetterWithChoicesHasAnUpcomingPanel() {
        val ahead = MoreKeysPanel()
        down(0, "a", 0)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.upcomingMoreKeysAt())
        lift(0, 50)
        down(1, "e", 100)
        lift(1, 160)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.upcomingMoreKeysAt())
        assertEquals(null, machine.layoutUpcomingMoreKeys(ahead))
        // Delete's repeat is a deadline too, but opens no panel.
        down(2, "DELETE", 200)
        assertTrue(machine.nextDeadline() != KeyTouchMachine.NO_DEADLINE)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.upcomingMoreKeysAt())
        lift(2, 250)
    }

    @Test fun releasingWithoutMovingTypesTheDefault() {
        down(0, "e", 0)
        machine.onTimer(300)
        up(0, "e", 600)
        assertEquals("3", typed.toString())
        assertTrue(events.contains("closeMoreKeys"))
    }

    @Test fun slidingSelectsAccentsAroundTheDigit() {
        down(0, "e", 0)
        machine.onTimer(300)
        val (ex, ey) = center("e")
        // Bottom row is è 3 é: one cell (40 px) left selects è.
        move(0, ex - 40f, ey, 350)
        machine.up(0, ex - 40f, ey, 400)
        assertEquals("è", typed.toString())
    }

    @Test fun slidingUpSelectsTheTopRow() {
        down(0, "e", 0)
        machine.onTimer(300)
        val (ex, ey) = center("e")
        move(0, ex, ey - 40f, 350)
        machine.up(0, ex, ey - 40f, 400)
        assertEquals("ê", typed.toString())
    }

    @Test fun slidingFarAwayCancelsTheChoice() {
        down(0, "e", 0)
        machine.onTimer(300)
        val (ex, ey) = center("e")
        move(0, ex + 300f, ey + 120f, 350)
        assertTrue(events.contains("select:-1"))
        machine.up(0, ex + 300f, ey + 120f, 400)
        assertEquals("", typed.toString())
    }

    @Test fun otherFingersAreIgnoredWhileThePopupIsOpen() {
        down(0, "e", 0)
        machine.onTimer(300)
        tap("k", 350, id = 1)
        up(0, "e", 500)
        assertEquals("3", typed.toString())
    }

    @Test fun aChoiceIsTypedInTheSameEventThatClosesThePanel() {
        down(0, "e", 0)
        machine.onTimer(300)
        val (ex, ey) = center("e")
        machine.move(0, ex + 40f, ey, 350)
        events.clear()
        machine.up(0, ex + 40f, ey, 400)
        // One up event: the panel's close starts, then the text is typed (the panel may linger on screen,
        // the strip under it held until it goes, as Gboard's does, but owns no touch any more); nothing
        // is left for a later frame.
        assertEquals(listOf("closeMoreKeys", "text:é"), events.filter { it.startsWith("text:") || it.endsWith("MoreKeys") })
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
        assertFalse(machine.isMoreKeysOpen)
    }

    @Test fun popupChoiceFollowsShift() {
        board.shiftState = ShiftState.ON
        down(0, "e", 0)
        machine.onTimer(300)
        val (ex, ey) = center("e")
        machine.up(0, ex + 40f, ey, 400)
        assertEquals("É", typed.toString())
    }

    // endregion

    // region delete

    private fun deletes() = events.filter { it.startsWith("delete:") }

    @Test fun touchDownDeletesNothingAndATapDeletesOnRelease() {
        typed.append("abc")
        down(0, "DELETE", 0)
        assertEquals("abc", typed.toString())
        assertEquals(emptyList<String>(), deletes())
        assertTrue("DELETE" in pressed)
        up(0, "DELETE", 80)
        // Exactly one delete, on the release, then the release itself.
        assertEquals("ab", typed.toString())
        assertEquals(listOf("delete:0", "deleteRelease"), events.filter { it.startsWith("delete") })
        assertFalse("DELETE" in pressed)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
    }

    @Test fun aHeldDeleteFollowsGboardsTimeline() {
        // rec_delete_hold (Gboard 15.1): nothing for 400 ms, then one character every 51.55 ms on average
        // (LatinIME's 50 plus the lag Gboard's chain showed, RepeatSchedule), the key at its rest colour from
        // the first repeat on, never a whole word, nothing more on release.
        down(0, "DELETE", 0)
        runTimersUntil(399)
        assertEquals(emptyList<String>(), deletes())
        assertTrue("DELETE" in pressed)
        assertEquals(400L, machine.nextDeadline())
        machine.onTimer(400)
        assertEquals(listOf("delete:1"), deletes())
        assertFalse("DELETE" in pressed)
        var t = 400L
        for (repeat in 2..70) {
            t = TouchConfig.repeatDueAt(400L, repeat - 1)
            assertEquals(t, machine.nextDeadline())
            machine.onTimer(t)
            assertEquals("delete:$repeat", deletes().last())
            assertFalse(TouchRules.deletesWord(repeat))
        }
        // Still single characters at 4 s: 70 of them, as Gboard's 4.0 s hold (r20c); the 71st is due at 4009.
        assertEquals(3_957L, t)
        assertEquals(70, deletes().size)
        assertEquals(4_009L, machine.nextDeadline())
        assertFalse("DELETE" in pressed)
        up(0, "DELETE", 4_000)
        assertEquals(70, deletes().size)
        assertFalse(events.contains("delete:0"))
        assertEquals(1, events.count { it == "deleteRelease" })
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
    }

    @Test fun releasingDeleteMidRepeatStopsIt() {
        down(0, "DELETE", 0)
        runTimersUntil(503)
        assertEquals(listOf("delete:1", "delete:2", "delete:3"), deletes())
        up(0, "DELETE", 520)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
        machine.onTimer(2_000)
        assertEquals("delete:3", deletes().last())
        assertEquals(1, events.count { it == "deleteRelease" })
    }

    @Test fun aReleaseJustBeforeTheFirstRepeatIsATap() {
        down(0, "DELETE", 0)
        machine.onTimer(399)
        up(0, "DELETE", 399)
        machine.onTimer(400)
        assertEquals(listOf("delete:0"), deletes())
    }

    @Test fun deleteRepeatTimingIsLatinImes() {
        // Gboard's held Delete repeats at LatinIME's 400/50 ms, each repeat about 1.55 ms behind as Gboard's ran.
        assertEquals(400L, TouchConfig.REPEAT_START_MS)
        assertEquals(50L, TouchConfig.REPEAT_INTERVAL_MS)
        assertEquals(5_155L, TouchConfig.REPEAT_PERIOD_CENTI_MS)
        down(0, "DELETE", 1_000)
        assertEquals(1_400L, machine.nextDeadline())
        machine.onTimer(1_400)
        assertEquals(1_452L, machine.nextDeadline())
        machine.onTimer(1_452)
        assertEquals(1_503L, machine.nextDeadline())
    }

    @Test fun deleteRepeatFeedbackIsThinned() {
        down(0, "DELETE", 0)
        machine.onTimer(400)
        machine.onTimer(452)
        machine.onTimer(503)
        machine.onTimer(555)
        assertEquals(4, deletes().size)
        assertEquals(2, events.count { it == "deleteFeedback" })
        // The touch-down's own feedback is the only one before the first repeat.
        assertEquals(1, events.count { it == "feedback:DELETE" })
    }

    @Test fun aCancelledDeleteTapDeletesNothing() {
        typed.append("ab")
        down(0, "DELETE", 0)
        machine.cancel(0)
        assertEquals("ab", typed.toString())
        assertEquals(emptyList<String>(), deletes())
        assertTrue(events.contains("deleteRelease"))
    }

    // Delete swipes at 1 px per dp: a swipe from 18 dp, the strip idle from 27, the first word at 55,
    // one more per 35 (TouchConfig).

    @Test fun swipeLeftFromDeleteSelectsWordsAndDeletesNothingUntilItEnds() {
        down(0, "DELETE", 0)
        val (x, y) = center("DELETE")
        move(0, x - 10f, y, 20)
        assertFalse(events.any { it.startsWith("swipe") })
        // A swipe from 18 dp on; the strip goes idle from 27 dp, before any word is selected.
        move(0, x - 20f, y, 30)
        assertFalse(events.any { it.startsWith("swipe") })
        move(0, x - 27f, y, 40)
        assertEquals(listOf("swipeStart"), events.filter { it.startsWith("swipe") })
        move(0, x - 54f, y, 50)
        assertFalse(events.any { it.startsWith("swipe:") })
        move(0, x - 60f, y, 60)
        assertEquals("swipe:1", events.last { it.startsWith("swipe:") })
        move(0, x - 95f, y, 80)
        assertEquals("swipe:2", events.last { it.startsWith("swipe:") })
        assertEquals(1, events.count { it == "swipeStart" })
        // The repeat never starts once swiping.
        machine.onTimer(1_000)
        machine.up(0, x - 95f, y, 1_100)
        assertTrue(events.contains("swipeEnd:true"))
        assertFalse(events.contains("deleteRelease"))
        // Nothing was deleted on the way: the swipe's commit takes the words.
        assertEquals(emptyList<String>(), deletes())
    }

    @Test fun swipingBackToZeroCancels() {
        down(0, "DELETE", 0)
        val (x, y) = center("DELETE")
        move(0, x - 60f, y, 40)
        move(0, x - 5f, y, 80)
        assertEquals("swipe:0", events.last { it.startsWith("swipe:") })
        machine.up(0, x - 5f, y, 120)
        assertTrue(events.contains("swipeEnd:false"))
        assertEquals(emptyList<String>(), deletes())
    }

    @Test fun eachSwipeWordTicksOnce() {
        down(0, "DELETE", 0)
        val (x, y) = center("DELETE")
        move(0, x - 60f, y, 20) // 1 word
        move(0, x - 62f, y, 30) // jitter: still 1
        move(0, x - 95f, y, 40) // 2 words
        move(0, x - 88f, y, 50) // back, within the hysteresis: still 2
        move(0, x - 60f, y, 60) // back to 1
        assertEquals(listOf("swipe:1", "swipe:2", "swipe:1"), events.filter { it.startsWith("swipe:") })
        assertEquals(3, events.count { it == "haptic:TICK" })
    }

    @Test fun swipingRightFromDeleteIsStillATap() {
        down(0, "DELETE", 0)
        val (x, y) = center("DELETE")
        move(0, x + 40f, y, 30)
        assertFalse(events.any { it.startsWith("swipe") })
        machine.up(0, x + 40f, y, 80)
        assertEquals(listOf("delete:0", "deleteRelease"), events.filter { it.startsWith("delete") })
    }

    @Test fun cancelledSwipeDoesNotCommit() {
        down(0, "DELETE", 0)
        val (x, y) = center("DELETE")
        move(0, x - 95f, y, 40)
        machine.cancel(0)
        assertEquals("swipeEnd:false", events.last())
        assertEquals(emptyList<String>(), deletes())
    }

    @Test fun aLetterLandingDuringASwipeKeepsTheSwipe() {
        down(0, "DELETE", 0)
        val (x, y) = center("DELETE")
        move(0, x - 95f, y, 40)
        tap("a", 60, id = 1)
        assertFalse(events.contains("deleteRelease"))
        machine.up(0, x - 95f, y, 200)
        assertEquals("swipeEnd:true", events.last())
        assertEquals(emptyList<String>(), deletes())
    }

    @Test fun noSwipeOnceTheRepeatStarted() {
        down(0, "DELETE", 0)
        machine.onTimer(400)
        val (x, y) = center("DELETE")
        move(0, x - 60f, y, 420)
        assertFalse(events.any { it.startsWith("swipe") })
        up(0, "DELETE", 500)
    }

    @Test fun aLetterHeldUnderDeleteTypesOnItsOwnRelease() {
        // Delete rolls over like a letter: the older letter is not typed as Delete lands.
        typed.append("ab")
        down(0, "c", 0)
        down(1, "DELETE", 40)
        assertEquals(emptyList<String>(), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        assertEquals("ab", typed.toString())
        up(0, "c", 80)
        assertEquals(listOf("text:c"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        up(1, "DELETE", 120)
        assertEquals(listOf("text:c", "delete:0"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        assertEquals("ab", typed.toString())
    }

    @Test fun deleteTappedWhileALetterIsHeldTypesTheLetterFirst() {
        typed.append("ab")
        down(0, "c", 0)
        down(1, "DELETE", 40)
        up(1, "DELETE", 100)
        assertEquals(listOf("text:c", "delete:0"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        up(0, "c", 150)
        assertEquals(1, events.count { it == "text:c" })
        assertEquals("ab", typed.toString())
    }

    @Test fun aLetterStillHeldWhenDeleteRepeatsTypesJustBeforeTheFirstDelete() {
        typed.append("ab")
        down(0, "c", 0)
        down(1, "DELETE", 40)
        // The letter's own long-press is settled by the newer key, as in letter rollover.
        machine.onTimer(400)
        assertEquals(emptyList<String>(), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        assertFalse(events.any { it.startsWith("moreKeys") })
        machine.onTimer(440)
        assertEquals(listOf("text:c", "delete:1"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        up(0, "c", 460)
        up(1, "DELETE", 470)
        assertEquals(1, events.count { it == "text:c" })
        assertEquals(listOf("delete:1"), deletes())
    }

    @Test fun aLetterStillHeldWhenADeleteSwipeStartsTypesBeforeTheSwipe() {
        down(0, "c", 0)
        down(1, "DELETE", 40)
        assertFalse(events.any { it.startsWith("text:") })
        val (x, y) = center("DELETE")
        move(1, x - 60f, y, 80)
        val firstSwipe = events.indexOfFirst { it.startsWith("swipe") }
        assertTrue(firstSwipe > 0)
        assertTrue(events.indexOf("text:c") in 0 until firstSwipe)
        up(0, "c", 100)
        assertEquals(1, events.count { it == "text:c" })
        machine.up(1, x - 60f, y, 140)
        assertEquals(emptyList<String>(), deletes())
    }

    @Test fun aLetterLandingOnAPendingDeleteTapDeletesFirst() {
        // Rollover: Delete down, "a" down 100 ms later (before the repeat): the delete goes first.
        typed.append("xy")
        down(0, "DELETE", 0)
        down(1, "a", 100)
        assertEquals(listOf("delete:0"), deletes())
        assertFalse("DELETE" in pressed)
        machine.onTimer(400)
        up(0, "DELETE", 150)
        up(1, "a", 200)
        assertEquals(listOf("delete:0", "text:a"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        assertEquals("xa", typed.toString())
        assertEquals(1, events.count { it == "deleteRelease" })
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
    }

    @Test fun aLetterLandingStopsTheDeleteRepeat() {
        down(0, "DELETE", 0)
        runTimersUntil(452)
        down(1, "a", 460)
        machine.onTimer(500)
        // Already repeating: it just stops, with no extra delete for the press.
        assertEquals(listOf("delete:1", "delete:2"), deletes())
        up(1, "a", 520)
        up(0, "DELETE", 560)
        assertEquals(listOf("delete:1", "delete:2", "text:a"), events.filter { it.startsWith("text:") || it.startsWith("delete:") })
        assertEquals(1, events.count { it == "deleteRelease" })
    }

    @Test fun aModifierLandingOnAPendingDeleteTapDeletesFirst() {
        typed.append("ab")
        down(0, "DELETE", 0)
        down(1, "SHIFT", 100)
        assertEquals(listOf("delete:0", "shift:ON:held"), events.filter { it.startsWith("delete:") || it.startsWith("shift:") })
        up(0, "DELETE", 150)
        up(1, "SHIFT", 200)
        assertEquals(listOf("delete:0"), deletes())
        assertEquals("a", typed.toString())
    }

    @Test fun deleteKeepsAHeldShiftChordLive() {
        down(0, "SHIFT", 0)
        down(1, "DELETE", 40)
        assertEquals(ShiftState.ON, board.shiftState)
        up(1, "DELETE", 80)
        tap("a", 100, id = 1)
        up(0, "SHIFT", 200)
        assertEquals("A", typed.toString())
        assertEquals(ShiftState.OFF, board.shiftState)
    }

    // endregion

    // region space

    @Test fun spaceTypesOnRelease() {
        down(0, "SPACE", 0)
        assertEquals("", typed.toString())
        up(0, "SPACE", 70)
        assertEquals(" ", typed.toString())
    }

    @Test fun spaceDragMovesTheCursor() {
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x + 16f, y, 200)
        assertFalse(events.contains("trackpad:true"))
        move(0, x + 18f, y, 210)
        assertTrue(events.contains("trackpad:true"))
        assertEquals("cursor:1", events.last { it.startsWith("cursor:") })
        // 17 + 2 x 12.6 dp: the third character.
        move(0, x + 45f, y, 240)
        assertEquals("cursor:2", events.last { it.startsWith("cursor:") })
        // Back within 17 dp of where it went down: the cursor is back where it began.
        move(0, x - 10f, y, 270)
        assertEquals("cursor:-3", events.last { it.startsWith("cursor:") })
        // The finger may leave the space bar; the long-press never fires while dragging.
        move(0, x - 10f, 10f, 300)
        machine.onTimer(800)
        assertFalse(events.contains("spaceLongPress"))
        machine.up(0, x - 10f, 10f, 900)
        assertEquals("", typed.toString())
        assertEquals("trackpad:false", events.last { it.startsWith("trackpad") })
    }

    @Test fun verticalDriftOnSpaceIsNotATrackpad() {
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x + 18f, y - 20f, 200)
        assertFalse(events.contains("trackpad:true"))
        machine.up(0, x + 18f, y - 20f, 260)
        assertEquals(" ", typed.toString())
    }

    @Test fun aQuickFlickOnSpaceTypesASpaceHoweverFarItDrifts() {
        // Gboard (Hex's measurements): no cursor drag before 180 ms, whatever the travel.
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x + 8f, y, 40)
        move(0, x + 20f, y, 90)
        move(0, x + 45f, y, 150)
        assertFalse(events.contains("trackpad:true"))
        machine.up(0, x + 50f, y, 170)
        assertEquals(" ", typed.toString())
        assertFalse(events.any { it.startsWith("cursor:") || it.startsWith("trackpad") })
    }

    @Test fun aQuickFlickThatEndsPastTheBarsEndStillTypesASpace() {
        // From near the bar's right edge onto '.' and 40 dp beyond the face, lifted at 150 ms.
        val bar = board.find("SPACE")
        val y = (bar.faceTop + bar.faceBottom) / 2f
        machine.down(0, bar.faceRight - 4f, y, 0)
        move(0, bar.faceRight + 20f, y, 60)
        move(0, bar.faceRight + 40f, y, 120)
        machine.up(0, bar.faceRight + 40f, y, 150)
        assertEquals(" ", typed.toString())
        assertFalse(events.any { it.startsWith("cursor:") || it.startsWith("trackpad") })
    }

    @Test fun aFingerThatLeavesTheBarUpwardsTypesNoSpace() {
        val bar = board.find("SPACE")
        val (x, _) = center("SPACE")
        down(0, "SPACE", 0)
        move(0, x, bar.faceTop - 40f, 80)
        machine.up(0, x, bar.faceTop - 40f, 150)
        assertEquals("", typed.toString())
    }

    @Test fun aFlickLiftedAfter180msWithoutAnotherMoveStillTypesASpace() {
        // The lift itself never starts a drag: only a move does.
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x - 20f, y, 60)
        machine.up(0, x - 20f, y, 220)
        assertEquals(" ", typed.toString())
        assertFalse(events.contains("trackpad:true"))
    }

    @Test fun theSameSlideAfter180msMovesTheCursor() {
        down(0, "SPACE", 0)
        val (x, y) = center("SPACE")
        move(0, x + 20f, y, 150)
        assertFalse(events.contains("trackpad:true"))
        // Still 20 dp out at 180 ms: now it is a drag, and the first character moves at once.
        move(0, x + 20f, y, 180)
        assertEquals(listOf("trackpad:true", "cursor:1"), events.takeLast(2))
        machine.up(0, x + 20f, y, 230)
        assertEquals("", typed.toString())
        assertEquals("trackpad:false", events.last())
    }

    @Test fun spaceLongPressIsOffByDefault() {
        // One language: Gboard's held space does nothing.
        assertFalse(TouchConfig(density = 1f).spaceLongPressEnabled)
        down(0, "SPACE", 0)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
    }

    // The rec_accent_cursor scene at 480 dpi (3 px per dp): space held 0.3 s, then 7 moves of -40 px
    // 80 ms apart. Gboard moved the cursor; the language card must never take the drag over.

    private fun useCaptureDensity(languages: Int) {
        machine = KeyTouchMachine(board, output, TouchConfig(density = 3f))
        machine.config.spaceLongPressEnabled = languages > 1
    }

    /** Holds space from 0 until [holdMs], then drags it left like the recording; timers run all along. */
    private fun holdThenDragSpaceLeft(holdMs: Long) {
        val (x, y) = center("SPACE")
        machine.down(0, x, y, 0)
        runTimersUntil(holdMs)
        var t = holdMs
        for (k in 1..7) {
            t += 80
            runTimersUntil(t)
            move(0, x - 40f * k, y, t)
        }
        machine.up(0, x - 280f, y, t + 10)
    }

    @Test fun oneLanguageHoldThenDragMovesTheCursor() {
        useCaptureDensity(languages = 1)
        holdThenDragSpaceLeft(holdMs = 300)
        // 280 px: the first character at 17 dp (51 px), then one per 12.6 dp (37.8 px).
        assertEquals(-7, cursorTotal())
        assertTrue(events.contains("trackpad:true"))
        assertEquals("trackpad:false", events.last { it.startsWith("trackpad") })
        assertFalse(events.contains("spaceLongPress"))
        assertFalse(events.contains("haptic:LONG_PRESS"))
        assertEquals("", typed.toString())
    }

    @Test fun oneLanguageLongStillHoldDoesNothingAndTypesASpace() {
        useCaptureDensity(languages = 1)
        down(0, "SPACE", 0)
        runTimersUntil(1_200)
        assertFalse(events.contains("spaceLongPress"))
        assertFalse(events.any { it.startsWith("haptic:") })
        up(0, "SPACE", 1_200)
        assertEquals(" ", typed.toString())
    }

    @Test fun twoLanguagesHoldThenDragMovesTheCursorWithoutTheCard() {
        useCaptureDensity(languages = 2)
        holdThenDragSpaceLeft(holdMs = 300)
        assertEquals(-7, cursorTotal())
        assertFalse(events.contains("spaceLongPress"))
        assertFalse(events.contains("spaceLongPressCancelled"))
        assertEquals("", typed.toString())
    }

    @Test fun twoLanguagesLongPressFiresOnceAndASidewaysDragStillMovesTheCursor() {
        useCaptureDensity(languages = 2)
        down(0, "SPACE", 0)
        runTimersUntil(499)
        assertFalse(events.contains("spaceLongPress"))
        runTimersUntil(600)
        assertEquals(1, events.count { it == "spaceLongPress" })
        assertEquals(1, events.count { it == "haptic:LONG_PRESS" })
        val (x, y) = center("SPACE")
        // Small moves after it fired keep the card.
        move(0, x - 40f, y + 5f, 650)
        assertFalse(events.contains("spaceLongPressCancelled"))
        // Past trackpadStart (17 dp = 51 px) sideways: the card closes and the cursor follows.
        move(0, x - 55f, y, 700)
        assertEquals(listOf("spaceLongPressCancelled", "trackpad:true", "cursor:-1"), events.takeLast(3))
        move(0, x - 140f, y, 780)
        assertEquals(-3, cursorTotal())
        machine.up(0, x - 140f, y, 800)
        assertEquals("trackpad:false", events.last())
        assertEquals(1, events.count { it == "spaceLongPress" })
        assertEquals("", typed.toString())
    }

    @Test fun twoLanguagesLongPressThenLiftTypesNothing() {
        useCaptureDensity(languages = 2)
        down(0, "SPACE", 0)
        runTimersUntil(500)
        assertTrue(events.contains("spaceLongPress"))
        lift(0, 900)
        assertEquals("", typed.toString())
        assertFalse(events.contains("spaceLongPressCancelled"))
    }

    @Test fun spaceLongPressSettingIsReadWhenSpaceGoesDown() {
        // KeyboardView refreshes the setting on every touch-down (emoji search or a language toggled
        // since): a space pressed while it is off neither buzzes nor swallows its space, and turning it
        // on mid-hold changes nothing for the finger already down.
        useCaptureDensity(languages = 2)
        machine.config.spaceLongPressEnabled = false
        down(0, "SPACE", 0)
        machine.config.spaceLongPressEnabled = true
        runTimersUntil(1_200)
        assertFalse(events.contains("spaceLongPress"))
        assertFalse(events.any { it.startsWith("haptic:") })
        up(0, "SPACE", 1_200)
        assertEquals(" ", typed.toString())

        // The next press sees it on; turning it off mid-hold does not disarm that press either.
        down(0, "SPACE", 2_000)
        machine.config.spaceLongPressEnabled = false
        runTimersUntil(2_500)
        assertEquals(1, events.count { it == "spaceLongPress" })
        lift(0, 2_600)
        assertEquals(" ", typed.toString())
    }

    @Test fun movingPastTouchSlopCancelsTheSpaceLongPress() {
        useCaptureDensity(languages = 2)
        val (x, y) = center("SPACE")
        // Jitter inside the 8 dp (24 px) slop keeps it armed.
        down(0, "SPACE", 0)
        move(0, x + 10f, y - 10f, 100)
        runTimersUntil(500)
        assertEquals(1, events.count { it == "spaceLongPress" })
        lift(0, 600)

        // An upward drift past the slop (not a trackpad drag) cancels it; lifting still types a space.
        events.clear()
        down(0, "SPACE", 1_000)
        move(0, x, y - 30f, 1_100)
        assertEquals(KeyTouchMachine.NO_DEADLINE, machine.nextDeadline())
        runTimersUntil(2_000)
        assertFalse(events.contains("spaceLongPress"))
        machine.up(0, x, y - 30f, 2_000)
        assertEquals(" ", typed.toString())
    }

    @Test fun spaceLongPressUsesItsOwnDelayAndTheGlobeKeepsTheKeyDelay() {
        board.rows = place(lettersWithGlobe)
        machine.config.spaceLongPressEnabled = true
        assertEquals(500L, machine.config.spaceLongPressMs)
        down(0, "SPACE", 0)
        assertEquals(500L, machine.nextDeadline())
        lift(0, 100)
        down(0, "LANGUAGE", 200)
        assertEquals(500L, machine.nextDeadline())
        runTimersUntil(500)
        assertEquals(1, events.count { it == "spaceLongPress" })
        lift(0, 700)
        assertFalse(events.contains("switch:LANGUAGE"))
    }

    @Test fun everyLongPressGivesExactlyOneHaptic() {
        board.rows = place(lettersWithGlobe)
        machine.config.spaceLongPressEnabled = true
        fun longPress(key: String, at: Long): List<String> {
            events.clear()
            down(0, key, at)
            runTimersUntil(at + 1_000)
            lift(0, at + 1_100)
            return events.filter { it.startsWith("haptic:") }
        }
        assertEquals(listOf("haptic:LONG_PRESS"), longPress("e", 0))
        assertEquals(listOf("haptic:LONG_PRESS"), longPress("SPACE", 5_000))
        assertEquals(listOf("haptic:LONG_PRESS"), longPress("LANGUAGE", 10_000))
        // The down feedback is separate (key sound / press haptic), once per key.
        assertEquals(1, events.count { it.startsWith("feedback:") })
    }

    @Test fun globeTapSwitchesLanguageOnRelease() {
        board.rows = place(lettersWithGlobe)
        down(0, "LANGUAGE", 0)
        assertFalse(events.contains("switch:LANGUAGE"))
        lift(0, 80)
        assertEquals(1, events.count { it == "switch:LANGUAGE" })
    }

    @Test fun slidingOffEnterCancelsIt() {
        down(0, "ENTER", 0)
        val (x, _) = center("ENTER")
        machine.up(0, x, 60f, 80)
        assertEquals("", typed.toString())
        tap("ENTER", 200)
        assertEquals("\n", typed.toString())
    }

    // endregion

    // region glide typing

    @Test fun releasingAHeldShiftNeverTypesTheGlideStartKey() {
        down(0, "SHIFT", 0)
        down(1, "h", 100)
        machine.glideStarted(1)
        assertTrue(machine.blocksGlide(5))
        up(0, "SHIFT", 300)
        assertEquals("", typed.toString())
        machine.flushOlderThanGlide(1, 500)
        machine.glideTyped(1)
        assertEquals("", typed.toString())
        assertEquals(0, machine.pointerCount)
    }

    @Test fun aLetterLiftedDuringAGlideTypesOnlyItself() {
        down(0, "a", 0)
        down(1, "h", 40)
        machine.glideStarted(1)
        up(0, "a", 200)
        assertEquals("a", typed.toString())
        machine.flushOlderThanGlide(1, 400)
        machine.glideTyped(1)
        assertEquals("a", typed.toString())
    }

    @Test fun anOlderLetterIsTypedBeforeTheGlidedWord() {
        down(0, "a", 0)
        down(1, "h", 40)
        machine.glideStarted(1)
        machine.flushOlderThanGlide(1, 400)
        assertEquals("a", typed.toString())
        machine.glideTyped(1)
        lift(0, 500)
        assertEquals("a", typed.toString())
    }

    @Test fun deleteDuringAGlideLeavesTheGlideAlone() {
        down(0, "h", 0)
        machine.glideStarted(0)
        down(1, "DELETE", 100)
        assertEquals(emptyList<String>(), events.filter { it.startsWith("delete:") || it.startsWith("text:") })
        lift(1, 160)
        assertEquals(listOf("delete:0"), events.filter { it.startsWith("delete:") || it.startsWith("text:") })
        machine.glideTyped(0)
        assertEquals("", typed.toString())
    }

    @Test fun aRevertedGlideTypesTheLetterUnderTheFinger() {
        down(0, "h", 0)
        machine.glideStarted(0)
        machine.move(0, 0f, 0f, 50) // ignored while gliding
        machine.glideReverted(0, board.find("j"))
        up(0, "j", 200)
        assertEquals("j", typed.toString())
    }

    /**
     * Gboard's rec_glide: the touch-down's key preview, the next key's as the finger crosses it, then
     * the trail. A glide shows only at its onset; until then its press and preview follow the finger
     * as a slide's do, and no long-press comes.
     */
    @Test fun aGlidesPreviewFollowsTheFingerUntilItShows() {
        down(0, "h", 0)
        machine.glideStarted(0)
        assertEquals(setOf("h"), pressed)
        assertTrue(previewHides.isEmpty())
        // Inside h (hysteresis): no change. On g: g's press and preview.
        val (hx, hy) = center("h")
        machine.glideFollow(0, hx - 12f, hy)
        assertEquals(setOf("h"), pressed)
        val (gx, gy) = center("g")
        machine.glideFollow(0, gx, gy)
        assertEquals(setOf("g"), pressed)
        assertEquals("preview:g", events.last())
        // No long-press for the glide, however long it is held.
        machine.onTimer(2_000)
        assertFalse(events.any { it.startsWith("moreKeys") || it.startsWith("haptic") })
        // The onset: press and preview go at once, and following stops.
        machine.glideShown(0)
        assertTrue(pressed.isEmpty())
        assertEquals(listOf("now"), previewHides)
        val (fx, fy) = center("f")
        machine.glideFollow(0, fx, fy)
        assertTrue(pressed.isEmpty())
        assertEquals("preview:g", events.last())
        machine.glideTyped(0)
        assertEquals(listOf("now"), previewHides)
        assertEquals("", typed.toString())
    }

    /** A glide lifted before its onset types its word: its key lets go without lingering. */
    @Test fun aGlideTypedBeforeItShowsLetsGoOfItsKey() {
        down(0, "q", 0)
        machine.glideStarted(0)
        val (tx, ty) = center("t")
        machine.glideFollow(0, tx, ty)
        machine.glideTyped(0)
        assertTrue(pressed.isEmpty())
        assertEquals(listOf("now"), previewHides)
        assertEquals("", typed.toString())
        assertEquals(0, machine.pointerCount)
    }

    /** A short slide that found no word before it showed: a slide to the key under the finger. */
    @Test fun aGlideRevertedBeforeItShowsIsASlide() {
        down(0, "q", 0)
        machine.glideStarted(0)
        machine.glideReverted(0, board.find("w"))
        assertEquals(setOf("w"), pressed)
        assertEquals("preview:w", events.last())
        up(0, "w", 90)
        assertEquals("w", typed.toString())
        assertTrue(pressed.isEmpty())
    }

    @Test fun aLongPressedKeyBlocksGlide() {
        down(0, "e", 0)
        assertFalse(machine.blocksGlide(0))
        machine.onTimer(300)
        assertTrue(machine.blocksGlide(0))
    }

    // endregion

    @Test fun downFeedbackPerKeyType() {
        tap("a", 0)
        tap("SPACE", 100)
        tap("DELETE", 200)
        tap("ENTER", 300)
        assertEquals(
            listOf("feedback:STANDARD", "feedback:SPACE", "feedback:DELETE", "feedback:ENTER"),
            events.filter { it.startsWith("feedback:") },
        )
    }

    @Test fun liftingOffThePanelClosesItAtOnceWithoutTyping() {
        down(0, "e", 0)
        machine.onTimer(300)
        val (ex, ey) = center("e")
        move(0, ex + 300f, ey + 120f, 350)
        events.clear()
        machine.up(0, ex + 300f, ey + 120f, 400)
        // Nothing typed, so nothing lingers: the panel goes in this event.
        assertEquals(listOf("hideMoreKeys"), events.filter { it.startsWith("text:") || it.endsWith("MoreKeys") })
    }

    @Test fun aTypedTextChoiceLetsThePanelLingerButAShortcutClosesItAtOnce() {
        // Text: typed in the lift's own event, then the panel may stay on screen a moment (Gboard).
        down(0, "e", 0)
        machine.onTimer(300)
        events.clear()
        up(0, "e", 400)
        // The close comes first, so the strip refresh the text asks for waits for the panel to go.
        assertEquals(listOf("closeMoreKeys", "text:3"), events.filter { it.startsWith("text:") || it.endsWith("MoreKeys") })
        // A shortcut (the comma's settings) can switch or resize the keyboard, so its panel goes at once.
        val settings = Choice.shortcut(ShortcutKind.SETTINGS)
        board.rows = place(
            letters.dropLast(1) + listOf(
                listOf(
                    Key(KeyType.TO_SYMBOLS, "?123", 1.5f), Key.char(",", more = "$settings ${Choice.shortcut(ShortcutKind.EMOJI)}"),
                    Key(KeyType.EMOJI), Key(KeyType.SPACE, width = 4f), Key.char("."), Key(KeyType.ENTER, width = 1.5f),
                ),
            ),
        )
        down(0, ",", 1_000)
        machine.onTimer(1_300)
        events.clear()
        up(0, ",", 1_400)
        assertEquals(listOf("text:$settings", "hideMoreKeys"), events.filter { it.startsWith("text:") || it.endsWith("MoreKeys") })
        assertFalse(machine.isMoreKeysOpen)
    }

    @Test fun aTypedChoiceLeavesNoPanelOwningTouches() {
        down(0, "e", 0)
        machine.onTimer(300)
        up(0, "e", 400)
        // The next tap types normally even while the closed panel may still be drawn.
        events.clear()
        tap("k", 410)
        assertEquals("3k", typed.toString())
        assertFalse(machine.isMoreKeysOpen)
    }
}
