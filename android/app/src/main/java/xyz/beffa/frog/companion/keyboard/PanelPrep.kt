package xyz.beffa.frog.companion.keyboard

/**
 * Which long-press panel the overlay holds pop-in layers recorded ahead for ([KeyOverlay.prepareChoices]):
 * its geometry, offsets into the overlay, selection and items. The panel that opens reuses them only if
 * it is this very one; any other records its own.
 */
class PreparedPanel {
    /** Layers are held for a panel about to open. */
    var isHeld = false
        private set
    private val geometry = FloatArray(FIELDS)
    private var items: List<String> = emptyList()

    /** The held panel's pivot in overlay coordinates, where its invisible first-frame copy is drawn. */
    val pivotX: Float get() = geometry[PIVOT_X] + geometry[DX]
    val pivotY: Float get() = geometry[PIVOT_Y] + geometry[DY]

    /** Notes that layers were recorded for [panel], offset by [dx], [dy], showing [items]. */
    fun hold(panel: MoreKeysPanel, dx: Float, dy: Float, items: List<String>) {
        geometry[LEFT] = panel.left
        geometry[TOP] = panel.top
        geometry[RIGHT] = panel.right
        geometry[BOTTOM] = panel.bottom
        geometry[PIVOT_X] = panel.pivotX
        geometry[PIVOT_Y] = panel.pivotY
        geometry[DX] = dx
        geometry[DY] = dy
        geometry[SELECTED] = panel.selected.toFloat()
        this.items = items
        isHeld = true
    }

    /**
     * A panel opens: true when the layers held ([recorded] still) are its own, so its first frame only
     * composites them. Nothing is held afterwards either way: the open panel owns the layers now.
     */
    fun open(panel: MoreKeysPanel, dx: Float, dy: Float, items: List<String>, recorded: Boolean): Boolean {
        val mine = isHeld && recorded && matches(panel, dx, dy, items)
        release()
        return mine
    }

    /** Forgets the held panel; true when one was held (its layers are now stale). */
    fun release(): Boolean {
        if (!isHeld) return false
        isHeld = false
        items = emptyList()
        return true
    }

    private fun matches(panel: MoreKeysPanel, dx: Float, dy: Float, items: List<String>): Boolean =
        geometry[LEFT] == panel.left && geometry[TOP] == panel.top && geometry[RIGHT] == panel.right &&
            geometry[BOTTOM] == panel.bottom && geometry[PIVOT_X] == panel.pivotX && geometry[PIVOT_Y] == panel.pivotY &&
            geometry[DX] == dx && geometry[DY] == dy && geometry[SELECTED] == panel.selected.toFloat() && this.items == items

    private companion object {
        const val LEFT = 0
        const val TOP = 1
        const val RIGHT = 2
        const val BOTTOM = 3
        const val PIVOT_X = 4
        const val PIVOT_Y = 5
        const val DX = 6
        const val DY = 7
        const val SELECTED = 8
        const val FIELDS = 9
    }
}

/**
 * When the view prepares the next letter long-press's panel ([KeyTouchMachine.upcomingMoreKeysAt]):
 * [leadMs] before it is due, posted once per deadline, and dropped when the deadline goes or changes
 * (the panel opened, the finger lifted or slid onto another key, or the touches were reset).
 */
class PanelPrepSchedule(private val leadMs: Long) {
    /** The long-press the posted preparation is for, [KeyTouchMachine.NO_DEADLINE] when none. */
    var dueAt = KeyTouchMachine.NO_DEADLINE
        private set

    /** When the preparation for [dueAt] runs. */
    val prepAt: Long get() = dueAt - leadMs

    /**
     * The machine's next letter long-press is now at [at]: what the view does, [KEEP] when it is the
     * same one, else [DROP] (unpost, and drop any layers prepared for the old one) and/or [POST] (post
     * the preparation at [prepAt]).
     */
    fun update(at: Long): Int {
        if (at == dueAt) return KEEP
        val action = (if (dueAt != KeyTouchMachine.NO_DEADLINE) DROP else KEEP) or
            (if (at != KeyTouchMachine.NO_DEADLINE) POST else KEEP)
        dueAt = at
        return action
    }

    /** Forgets the deadline (touches reset); the view unposts and drops whatever was prepared. */
    fun reset() {
        dueAt = KeyTouchMachine.NO_DEADLINE
    }

    companion object {
        const val KEEP = 0
        const val DROP = 1
        const val POST = 2
    }
}

/**
 * What the pop-in's two cached layers need before a frame draws them ([KeyOverlay.recordPopIn]): the
 * shadows depend only on the panel's shape, the body also on its selection. A selection made during
 * the pop-in therefore re-records the body alone, so the RenderThread never re-blurs the shadows
 * mid pop-in (a costly frame there can show the same stage twice on screen).
 */
class PopInLayers {
    /** Both layers are recorded for the current panel. */
    var isRecorded = false
        private set
    private var bodyStale = false

    /** Both layers were just recorded. */
    fun recorded() {
        isRecorded = true
        bodyStale = false
    }

    /** The body alone was just recorded again. */
    fun bodyRecorded() {
        bodyStale = false
    }

    /** The selection changed: the body shows the old one (the shadows are still right). */
    fun selectionChanged() {
        if (isRecorded) bodyStale = true
    }

    /** The layers were freed. */
    fun released() {
        isRecorded = false
        bodyStale = false
    }

    /** What a pop-in frame must record before drawing the layers: [NONE], [BODY] or [ALL]. */
    fun needed(): Int = when {
        !isRecorded -> ALL
        bodyStale -> BODY
        else -> NONE
    }

    companion object {
        const val NONE = 0
        const val BODY = 1
        const val ALL = 2
    }
}
