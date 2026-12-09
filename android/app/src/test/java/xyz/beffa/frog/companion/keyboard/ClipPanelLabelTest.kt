package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The clipboard's section labels against Gboard's r11 capture (3 px per dp): RECENT and TIPS ink one
 * pixel higher and TIPS one pixel further left, drawn only, so the label rows keep their height.
 */
class ClipPanelLabelTest {
    private fun px(dp: Float) = dp * 3f

    @Test fun tipsStartsAPixelLeftOfTheOtherLabels() {
        assertEquals(29f, px(ClipPanelModel.labelX("TIPS")), 1e-4f)
        assertEquals(30f, px(ClipPanelModel.labelX("RECENT")), 1e-4f)
        assertEquals(30f, px(ClipPanelModel.labelX("PINNED")), 1e-4f)
        assertEquals(30f, px(ClipPanelModel.labelX("SEND TO MAC")), 1e-4f)
    }

    @Test fun labelsInkAPixelAboveTheirBaseline() {
        assertEquals(-1f, px(ClipPanelModel.LABEL_INK_DY_DP), 1e-4f)
    }

    @Test fun labelRowsKeepTheirMeasuredHeight() {
        // LabelView measures baselineFromTop: the cards under a label must not move.
        assertEquals(29f, px(ClipPanelModel.LABEL_FIRST_BASELINE_DP), 1e-4f)
        assertEquals(65f, px(ClipPanelModel.LABEL_NEXT_BASELINE_DP), 1e-4f)
        assertEquals(27f, px(ClipPanelModel.LABEL_TO_CARDS_DP), 1e-4f)
        assertEquals(30f, px(ClipPanelModel.LABEL_X_DP), 1e-4f)
    }
}
