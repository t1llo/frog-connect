package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeConsumesInputTest {
    private val told = ArrayList<Boolean>()
    private val holder = ImeConsumesInput { told.add(it) }

    @Test fun searchHidesTheCursorAndLeavingItGivesItBack() {
        holder.start()
        assertTrue(holder.consuming)
        holder.end()
        assertFalse(holder.consuming)
        assertEquals(listOf(true, false), told)
    }

    @Test fun hidingTheKeyboardMidSearchGivesTheCursorBack() {
        holder.start()
        holder.finish()
        assertFalse(holder.consuming)
        // The search then ends when the keyboard shows again: the editor is not told twice.
        holder.end()
        assertEquals(listOf(true, false), told)
    }

    @Test fun nothingIsToldOutsideSearch() {
        holder.end()
        holder.finish()
        assertTrue(told.isEmpty())
    }

    @Test fun aSecondStartIsNotToldAgain() {
        holder.start()
        holder.start()
        holder.end()
        assertEquals(listOf(true, false), told)
    }
}
