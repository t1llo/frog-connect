package xyz.beffa.frog.companion.keyboard

import kotlin.math.max

/**
 * One row of keys for [KeyTouchMachine] timing and feedback tests: each key [UNIT] px per width unit,
 * 50 px tall, its face inset 2 px; the slot is the key's index. 1 px = 1 dp.
 */
internal class RowKeys(val keys: List<Key>) : KeyBoard<Int> {
    private val left = FloatArray(keys.size)
    private val right = FloatArray(keys.size)

    init {
        var x = 0f
        for (i in keys.indices) {
            left[i] = x
            x += keys[i].width * UNIT
            right[i] = x
        }
    }

    override var shiftState = ShiftState.OFF
    override val boardWidth: Float get() = right.last()
    override val popupMinTop = -100f

    override fun slotAt(x: Float, y: Float): Int {
        for (i in keys.indices) if (x < right[i]) return i
        return keys.lastIndex
    }

    override fun keyOf(slot: Int): Key = keys[slot]

    override fun faceDistanceSq(slot: Int, x: Float, y: Float): Float {
        val dx = max(0f, max(left[slot] + 2f - x, x - (right[slot] - 2f)))
        val dy = max(0f, max(2f - y, y - (HEIGHT - 2f)))
        return dx * dx + dy * dy
    }

    override fun faceCenterX(slot: Int): Float = (left[slot] + right[slot]) / 2f
    override fun faceTop(slot: Int): Float = 2f

    /** The centre of the first key of [type] (for CHAR: the one typing [text]). */
    fun x(type: KeyType, text: String = ""): Float =
        faceCenterX(keys.indexOfFirst { it.type == type && (type != KeyType.CHAR || it.text == text) })

    companion object {
        const val UNIT = 40f
        const val HEIGHT = 50f
        const val Y = HEIGHT / 2f

        /** a, e (with accents), Shift, Delete, ?123, emoji, a wide space bar and Enter. */
        fun standard() = RowKeys(
            listOf(
                Key.char("a"),
                Key.char("e", more = "é è ê"),
                Key(KeyType.SHIFT, width = 1.5f),
                Key(KeyType.DELETE, width = 1.5f),
                Key(KeyType.TO_SYMBOLS, "?123", 1.5f),
                Key(KeyType.EMOJI),
                Key(KeyType.SPACE, width = 8f),
                Key(KeyType.ENTER, width = 1.5f),
            ),
        )
    }
}

/** Counts what [KeyTouchMachine] asks of the keyboard, in order, as short strings. */
internal open class RecordingOutput : TouchOutput<Int> {
    val events = ArrayList<String>()

    fun count(event: String): Int = events.count { it == event }
    fun countStarting(prefix: String): Int = events.count { it.startsWith(prefix) }

    override fun press(slot: Int, down: Boolean) = Unit
    override fun letGoAtNewerDown(slot: Int) = press(slot, false)
    override fun showPreview(pointer: Int, slot: Int) = Unit
    override fun hidePreview(pointer: Int, linger: Boolean) = Unit
    override fun keyDownFeedback(kind: KeyFeedback) { events += "feedback:$kind" }
    override fun haptic(kind: TouchHaptic) { events += "haptic:$kind" }
    override fun commitKey(slot: Int) { events += "commit" }
    override fun commitChoice(text: String) { events += "choice:$text" }
    override fun delete(repeat: Int) { events += "delete:$repeat" }
    override fun deleteRepeatFeedback() { events += "deleteFeedback" }
    override fun deleteSwipe(words: Int) { events += "swipe:$words" }
    override fun deleteSwipeEnd(commit: Boolean) { events += "swipeEnd:$commit" }
    override fun deleteRelease() { events += "deleteRelease" }
    override fun space() { events += "space" }
    override fun enter() { events += "enter" }
    override fun shift(state: ShiftState, held: Boolean) { events += "shift:$state" }
    override fun switchKey(type: KeyType) { events += "switch:$type" }
    override fun symbolChordEnd() { events += "symbolChordEnd" }
    override fun spaceLongPress() { events += "spaceLongPress" }
    override fun spaceLongPressCancelled() { events += "spaceLongPressCancelled" }
    override fun trackpad(active: Boolean) { events += "trackpad:$active" }
    override fun cursor(steps: Int) { events += "cursor:$steps" }
    override fun showMoreKeys(pointer: Int, slot: Int, items: List<String>, panel: MoreKeysPanel) { events += "moreKeys" }
    override fun selectMoreKey(index: Int) { events += "select:$index" }
    override fun hideMoreKeys() { events += "hideMoreKeys" }
}
