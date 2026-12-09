package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clipboard panel's and Mac page's scroll thumb and section labels ([ClipPanelModel]). */
class ClipPanelThumbTest {
    private val slop = 24f

    @Test fun noThumbAtRestOnOpeningOrRefresh() {
        // Gboard's clipboard (and so the Mac page) shows no thumb at rest: View's wake-ups on attach,
        // scrollTo(0, 0) and a rebuilt list are all refused.
        val gate = ClipPanelModel.ThumbGate(slop)
        assertFalse(gate.allows)
        gate.opened()
        assertFalse(gate.allows)
    }

    @Test fun aDragWakesItAndItsFlingKeepsIt() {
        val gate = ClipPanelModel.ThumbGate(slop)
        gate.touchDown(500f)
        gate.touchMove(510f)
        assertFalse("inside the touch slop", gate.allows)
        gate.touchMove(500f - slop - 1f)
        assertTrue(gate.allows)
        gate.touchUp()
        assertTrue("the fling after the drag", gate.allows)
        // The next touch (stopping the fling) or opening puts it back to rest.
        gate.touchDown(400f)
        assertFalse(gate.allows)
        gate.touchMove(300f)
        assertTrue(gate.allows)
        gate.opened()
        assertFalse(gate.allows)
    }

    @Test fun aFlingThatEndedLeavesNoThumbForALaterRefresh() {
        // Drag, lift, the fling runs out: a Mac clip arriving then (a re-render, ScrollView clamping)
        // or the keyboard's window shown again must not show the thumb at rest.
        val gate = ClipPanelModel.ThumbGate(slop)
        gate.touchDown(600f)
        gate.touchMove(400f)
        gate.touchUp()
        assertTrue("during the fling", gate.allows)
        gate.settled()
        assertFalse(gate.allows)
    }

    @Test fun settlingWhileAFingerIsDownKeepsTheThumb() {
        // A drag that pauses longer than the settle delay is still a drag.
        val gate = ClipPanelModel.ThumbGate(slop)
        gate.touchDown(600f)
        gate.touchMove(400f)
        gate.settled()
        assertTrue(gate.allows)
        gate.touchUp()
        gate.settled()
        assertFalse(gate.allows)
    }

    @Test fun aTapNeverWakesIt() {
        val gate = ClipPanelModel.ThumbGate(slop)
        gate.touchDown(700f)
        gate.touchMove(705f)
        gate.touchUp()
        assertFalse(gate.allows)
        // A move without a touch down (a stray event) changes nothing.
        gate.touchMove(100f)
        assertFalse(gate.allows)
    }

    @Test fun labelsAreGboardsMediumTightlyTrackedCaps() {
        // Gboard's RECENT: medium caps 28 px tall, 140 px of ink from x 33 (clipboard r08). The bundled
        // medium face at 12.2 sp (36.6 px) and 0.025 em matches it within a pixel; the old 12 sp regular
        // at 0.1 em had 25 % less ink.
        assertEquals(36.6f, ClipPanelModel.LABEL_SP * 3f, 0.01f)
        assertTrue(ClipPanelModel.LABEL_LETTER_SPACING < 0.05f)
        // Tracking 0.075 em less closes RECENT's 5 gaps by about 14 px, what the wider medium letters take.
        assertEquals(-13.7f, FeaturesMenuLayout.trackingDelta(6, 36.6f, ClipPanelModel.LABEL_LETTER_SPACING - 0.1f), 0.5f)
        // TIPS (77 px of ink on Gboard) is drawn wider: its three gaps about 2.7 px more, the 3 px it was short.
        assertEquals(ClipPanelModel.LABEL_LETTER_SPACING, ClipPanelModel.labelLetterSpacing("RECENT"), 0f)
        assertEquals(ClipPanelModel.LABEL_LETTER_SPACING, ClipPanelModel.labelLetterSpacing("SEND TO MAC"), 0f)
        assertEquals(
            2.7f,
            FeaturesMenuLayout.trackingDelta(4, 36.6f, ClipPanelModel.labelLetterSpacing("TIPS") - ClipPanelModel.LABEL_LETTER_SPACING),
            0.1f,
        )
        // Labels still start 30 px in, so 'R' inks from x 33 as on Gboard.
        assertEquals(30f, ClipPanelModel.LABEL_X_DP * 3f, 0.01f)
    }

    @Test fun aFreshInstallShowsRecentThenTipsLikeGboard() {
        // No local_clips.json yet: nothing is seeded, nothing pinned.
        val fresh = LocalClipHistory.decode(null)
        assertTrue(fresh.all().isEmpty())
        // The capture's three copies: RECENT and TIPS, as on Gboard, with no PINNED section.
        for ((i, text) in listOf("Meeting at 5pm in room 4", "https://example.com/docs", "Call Anna back").withIndex()) {
            fresh.record(text, timeMillis = 1_000L + i)
        }
        val records = fresh.all()
        assertEquals(
            listOf(ClipPanelModel.Section.RECENT, ClipPanelModel.Section.TIPS),
            ClipPanelModel.sections(enabled = true, pinned = records.count { it.pinned }, recent = records.count { !it.pinned }),
        )
        // RECENT's cards: the newest first, as Gboard's ("Call Anna back" top left).
        assertEquals("Call Anna back", records.first().text)
    }

    @Test fun clipTextSitsOnePixelAboveTheMeasuredBaselineInAnUnchangedCard() {
        // Gboard's clip baselines are 1 px (at 3 px per dp) above where Frog drew them; the cards keep
        // Gboard's 136 / 200 px heights, and tips keep their own baseline.
        val px = 3f
        assertEquals(82.5f, ClipPanelModel.drawnFirstBaselineDp(tip = false, fitted = true) * px, 0.001f)
        assertEquals(136, kotlin.math.round(ClipPanelModel.cardHeightDp(1, ClipPanelModel.CLIP_FIRST_BASELINE_DP) * px).toInt())
        assertEquals(200, kotlin.math.round(ClipPanelModel.cardHeightDp(2, ClipPanelModel.CLIP_FIRST_BASELINE_DP) * px).toInt())
    }

    @Test fun tipsAndTheMacPageKeepTheirBaselinesInTheBookFace() {
        // Only the clipboard panel's clips draw in the fitted tile face and sit 1 px higher; tips (both
        // pages) and the Mac page's clip and send tiles keep the book face and their earlier baselines.
        val px = 3f
        assertEquals(83.5f, ClipPanelModel.drawnFirstBaselineDp(tip = false, fitted = false) * px, 0.001f)
        assertEquals(185.5f, ClipPanelModel.drawnFirstBaselineDp(tip = true, fitted = false) * px, 0.001f)
        assertEquals(185.5f, ClipPanelModel.drawnFirstBaselineDp(tip = true, fitted = true) * px, 0.001f)
    }
}
