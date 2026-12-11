package xyz.beffa.frog.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The status line under "Android spell checker" in Settings. */
class SpellCheckerTextTest {
    @Test fun saysWhetherAndroidsSpellCheckerIsOnAndWhichOne() {
        assertEquals("Apps underline words with the spell checker chosen there.", SpellCheckerText.status(SpellCheckerState.UNKNOWN))
        assertEquals("Off. Apps underline nothing.", SpellCheckerText.status(SpellCheckerState(on = false, frogInUse = true, otherName = null)))
        assertEquals("On, with Frog spell checker.", SpellCheckerText.status(SpellCheckerState(on = true, frogInUse = true, otherName = null)))
        assertEquals("On, with Other checker.", SpellCheckerText.status(SpellCheckerState(on = true, frogInUse = false, otherName = "Other checker")))
        assertEquals("On, with another spell checker.", SpellCheckerText.status(SpellCheckerState(on = true, frogInUse = false, otherName = null)))
    }
}
