package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The long-press panel prepared ahead: when the view prepares it, and when the overlay reuses its layers. */
class PanelPrepTest {
    private val none = KeyTouchMachine.NO_DEADLINE
    private val metrics = MoreKeysMetrics.forDensity(3f)
    private val items = "3 é è ê ë ē".split(' ')

    private fun panel(keyCenterX: Float = 271f): MoreKeysPanel = MoreKeysPanel().apply {
        layout(items.size, keyCenterX = keyCenterX, keyTop = 300f, boardWidth = 1080f, minTop = -50f, metrics = metrics)
    }

    @Test fun theScheduleFollowsTheNextLetterLongPress() {
        val s = PanelPrepSchedule(leadMs = 50L)
        // A letter held: post the preparation 50 ms before its long-press.
        assertEquals(PanelPrepSchedule.POST, s.update(300L))
        assertEquals(250L, s.prepAt)
        // The same deadline (a move within the key, another finger's event): nothing posted again.
        assertEquals(PanelPrepSchedule.KEEP, s.update(300L))
        // Lifted (or the panel opened): unpost and drop what was prepared.
        assertEquals(PanelPrepSchedule.DROP, s.update(none))
        assertEquals(PanelPrepSchedule.KEEP, s.update(none))
        // Held again, then slid onto another letter: the old preparation goes, the new one is posted.
        assertEquals(PanelPrepSchedule.POST, s.update(700L))
        assertEquals(PanelPrepSchedule.DROP or PanelPrepSchedule.POST, s.update(1_108L))
        assertEquals(1_058L, s.prepAt)
        // Touches reset: the view drops everything itself, and a later hold posts afresh.
        s.reset()
        assertEquals(none, s.dueAt)
        assertEquals(PanelPrepSchedule.KEEP, s.update(none))
        assertEquals(PanelPrepSchedule.POST, s.update(2_000L))
    }

    @Test fun theOpeningPanelReusesOnlyItsOwnLayers() {
        val p = PreparedPanel()
        assertFalse(p.isHeld)
        // Not prepared: the panel records its own.
        assertFalse(p.open(panel(), 0f, 0f, items, recorded = false))

        p.hold(panel(), 0f, 12f, items)
        assertTrue(p.isHeld)
        assertEquals(panel().pivotX, p.pivotX, 0f)
        assertEquals(panel().pivotY + 12f, p.pivotY, 0f)
        assertTrue(p.open(panel(), 0f, 12f, items, recorded = true))
        // The open panel owns the layers now: nothing is held, a second open reuses nothing.
        assertFalse(p.isHeld)
        assertFalse(p.open(panel(), 0f, 12f, items, recorded = true))

        // Another key, offset, selection or set of choices than the one prepared: recorded again.
        p.hold(panel(), 0f, 12f, items)
        assertFalse(p.open(panel(keyCenterX = 379f), 0f, 12f, items, recorded = true))
        p.hold(panel(), 0f, 12f, items)
        assertFalse(p.open(panel(), 0f, 0f, items, recorded = true))
        p.hold(panel(), 0f, 12f, items)
        val moved = panel().apply { beginTracking(cellCenterX(0), cellCenterY(0)); track(cellCenterX(2), cellCenterY(2)) }
        assertEquals(2, moved.selected)
        assertFalse(p.open(moved, 0f, 12f, items, recorded = true))
        p.hold(panel(), 0f, 12f, items)
        assertFalse(p.open(panel(), 0f, 12f, items.map { it.uppercase() }, recorded = true))
        // Its layers already released (the overlay cleared): nothing to reuse.
        p.hold(panel(), 0f, 12f, items)
        assertFalse(p.open(panel(), 0f, 12f, items, recorded = false))
        assertFalse(p.isHeld)
    }

    @Test fun releasingSaysWhetherAnythingWasHeld() {
        val p = PreparedPanel()
        assertFalse(p.release())
        p.hold(panel(), 0f, 0f, items)
        assertTrue(p.release())
        assertFalse(p.isHeld)
        assertFalse(p.release())
    }

    @Test fun aSelectionMidPopInRecordsTheBodyAloneAgain() {
        val l = PopInLayers()
        // Nothing recorded yet: the first pop-in frame records both layers.
        assertEquals(PopInLayers.ALL, l.needed())
        l.selectionChanged()
        assertEquals(PopInLayers.ALL, l.needed())
        l.recorded()
        assertTrue(l.isRecorded)
        assertEquals(PopInLayers.NONE, l.needed())
        // The finger picks another accent mid pop-in: only the body shows the selection, the shadows stay.
        l.selectionChanged()
        assertEquals(PopInLayers.BODY, l.needed())
        assertTrue(l.isRecorded)
        l.bodyRecorded()
        assertEquals(PopInLayers.NONE, l.needed())
        // Freed at rest or when the panel goes: the next panel records both again, stale body or not.
        l.selectionChanged()
        l.released()
        assertFalse(l.isRecorded)
        assertEquals(PopInLayers.ALL, l.needed())
        l.recorded()
        assertEquals(PopInLayers.NONE, l.needed())
    }
}
