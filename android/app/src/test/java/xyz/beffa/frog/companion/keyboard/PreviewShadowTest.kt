package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The key preview bubble's shadow ([OverlayStyle.PREVIEW_SHADOW_NEAR_RADIUS_DP]) against Gboard's "g"
 * bubble (r09 preview_g, 1080 x 2412 px at 480 dpi, 3 px per dp; green channel). The bubble is
 * rendered the way KeyOverlay draws it, two circles each casting its shadow layer: the circle's
 * coverage (4 x 4 supersampled) moved down by the layer's drop, blurred with the Gaussian sigma Android
 * uses for a shadow layer's radius ([OverlayStyle.blurSigma]), laid over the background at the layer's
 * alpha, then the opaque fill over it. This model, run with the old values, gives Frog's own r09
 * bubble within 2 levels, so it stands in for the device here. The bubble sits where both keyboards
 * draw it: 162 px wide, centred at (538.5, 1723), its left edge at x 457.5, its top at y 1642.
 */
class PreviewShadowTest {

    private val x0 = 400
    private val y0 = 1_580
    private val w = 280
    private val h = 300
    private val cx = 538.5f
    private val cy = 1_723f
    private val radius = OverlayStyle.PREVIEW_DIAMETER_DP * PX_PER_DP / 2f

    /** A shadow layer: blur radius, drop (px) and alpha 0..255. */
    private class Layer(val blur: Float, val dy: Float, val alpha: Int)

    private val fitted = listOf(
        Layer(OverlayStyle.PREVIEW_SHADOW_NEAR_RADIUS_DP * PX_PER_DP, OverlayStyle.PREVIEW_SHADOW_NEAR_DY_DP * PX_PER_DP, OverlayStyle.PREVIEW_SHADOW_NEAR_ALPHA),
        Layer(OverlayStyle.PREVIEW_SHADOW_FAR_RADIUS_DP * PX_PER_DP, OverlayStyle.PREVIEW_SHADOW_FAR_DY_DP * PX_PER_DP, OverlayStyle.PREVIEW_SHADOW_FAR_ALPHA),
    )

    /** Coverage 0..1 of each pixel by the bubble moved down by [dy]. */
    private fun disc(dy: Float): FloatArray {
        val out = FloatArray(w * h)
        val r2 = radius * radius
        for (j in 0 until h) for (i in 0 until w) {
            var n = 0
            for (sy in 0 until SS) for (sx in 0 until SS) {
                val x = x0 + i + (sx + 0.5f) / SS - cx
                val y = y0 + j + (sy + 0.5f) / SS - cy - dy
                if (x * x + y * y <= r2) n++
            }
            out[j * w + i] = n / (SS * SS).toFloat()
        }
        return out
    }

    /** A separable Gaussian blur with [sigma] px (kernel to 4 sigma, normalised, nothing outside). */
    private fun blur(src: FloatArray, sigma: Float): FloatArray {
        val k = ceil(4f * sigma).toInt()
        val kernel = FloatArray(2 * k + 1) { exp(-((it - k) * (it - k)) / (2f * sigma * sigma)) }
        val sum = kernel.sum()
        for (i in kernel.indices) kernel[i] /= sum
        val tmp = FloatArray(src.size)
        for (j in 0 until h) for (i in 0 until w) {
            var v = 0f
            for (t in -k..k) {
                val x = i + t
                if (x in 0 until w) v += kernel[t + k] * src[j * w + x]
            }
            tmp[j * w + i] = v
        }
        val out = FloatArray(src.size)
        for (j in 0 until h) for (i in 0 until w) {
            var v = 0f
            for (t in -k..k) {
                val y = j + t
                if (y in 0 until h) v += kernel[t + k] * tmp[y * w + i]
            }
            out[j * w + i] = v
        }
        return out
    }

    /** The bubble with [layers] over a uniform [background] level, filled with [fill]. */
    private fun render(layers: List<Layer>, background: Int, fill: Int): FloatArray {
        val out = FloatArray(w * h) { background.toFloat() }
        val cover = disc(0f)
        for (layer in layers) {
            val shadow = blur(disc(layer.dy), OverlayStyle.blurSigma(layer.blur))
            for (p in out.indices) {
                out[p] *= 1f - shadow[p] * layer.alpha / 255f
                out[p] = out[p] * (1f - cover[p]) + fill * cover[p]
            }
        }
        return out
    }

    private fun at(img: FloatArray, x: Int, y: Int): Int = img[(y - y0) * w + (x - x0)].roundToInt()

    /** Row 1720 left of the bubble, x 440..457 (457 is the edge pixel). */
    private fun left(img: FloatArray) = IntArray(18) { at(img, 440 + it, 1_720) }
    /** Row 1720 right of the bubble, x 619..635 (619 is the edge pixel). */
    private fun right(img: FloatArray) = IntArray(17) { at(img, 619 + it, 1_720) }
    /** Column 537 above the bubble, y 1630..1641. */
    private fun above(img: FloatArray) = IntArray(12) { at(img, 537, 1_630 + it) }

    /** [rendered] within [tolerance] levels of the [captured] pixels, one by one. */
    private fun assertProfile(what: String, captured: IntArray, rendered: IntArray, tolerance: Int) {
        val ok = captured.indices.all { kotlin.math.abs(captured[it] - rendered[it]) <= tolerance }
        assertTrue("$what: captured ${captured.toList()}, rendered ${rendered.toList()} (±$tolerance)", ok)
    }

    @Test fun theLightBubbleShadowMatchesGboardsWithinTwoLevels() {
        // Beside the bubble the shadow falls on white keys; above it on the 237 key area.
        val onKeys = render(fitted, background = 255, fill = 255)
        val onArea = render(fitted, background = 237, fill = 255)
        assertProfile("left", intArrayOf(254, 254, 254, 253, 253, 252, 252, 251, 251, 250, 249, 248, 247, 245, 242, 238, 235, 243), left(onKeys), 2)
        assertProfile("right", intArrayOf(243, 235, 238, 242, 245, 247, 248, 249, 250, 251, 251, 252, 252, 253, 253, 254, 254), right(onKeys), 2)
        assertProfile("above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 236, 234, 233, 231, 228), above(onArea), 2)
    }

    @Test fun theDarkBubbleShadowMatchesGboardsWithinOneLevel() {
        // Dark: keys and bubble 52, the key area 31; the same alphas.
        val onKeys = render(fitted, background = 52, fill = 52)
        val onArea = render(fitted, background = 31, fill = 52)
        assertProfile("left", intArrayOf(52, 52, 52, 52, 52, 51, 51, 51, 51, 51, 51, 51, 50, 50, 49, 49, 48, 49), left(onKeys), 1)
        assertProfile("right", intArrayOf(49, 48, 49, 49, 50, 50, 51, 51, 51, 51, 51, 51, 51, 52, 52, 52, 52), right(onKeys), 1)
        assertProfile("above", intArrayOf(31, 31, 31, 31, 31, 31, 31, 31, 31, 31, 30, 30), above(onArea), 1)
    }

    @Test fun theModelReproducesFrogsOldBubble() {
        // The old layers (0.7 dp / 1.2 dp / 20 and 4 / 5 / 31) against Frog's own r09 preview_g, light:
        // nothing above the bubble (the model's faint tail rounds to 236 at the edge), 242 two px beside it.
        val old = listOf(Layer(0.7f * PX_PER_DP, 1.2f * PX_PER_DP, 20), Layer(4f * PX_PER_DP, 5f * PX_PER_DP, 31))
        val onKeys = render(old, background = 255, fill = 255)
        val onArea = render(old, background = 237, fill = 255)
        assertProfile("old left", intArrayOf(255, 255, 255, 255, 254, 254, 254, 253, 253, 252, 252, 251, 250, 249, 248, 245, 242, 247), left(onKeys), 2)
        assertProfile("old above", IntArray(12) { 237 }, above(onArea), 1)
        assertProfile("old right", intArrayOf(247, 242, 245, 248, 249, 250, 251, 252, 252, 253, 253, 254, 254, 254, 255, 255, 255), right(onKeys), 2)
    }

    @Test fun theModelReproducesFrogsOldDarkBubble() {
        // The same old layers against Frog's r09 preview_g, dark (keys and bubble 52, key area 31).
        val old = listOf(Layer(0.7f * PX_PER_DP, 1.2f * PX_PER_DP, 20), Layer(4f * PX_PER_DP, 5f * PX_PER_DP, 31))
        val onKeys = render(old, background = 52, fill = 52)
        val onArea = render(old, background = 31, fill = 52)
        assertProfile("old dark left", intArrayOf(52, 52, 52, 52, 52, 52, 52, 52, 52, 51, 51, 51, 51, 51, 51, 50, 49, 50), left(onKeys), 1)
        assertProfile("old dark right", intArrayOf(50, 49, 50, 51, 51, 51, 51, 51, 51, 52, 52, 52, 52, 52, 52, 52, 52), right(onKeys), 1)
        assertProfile("old dark above", IntArray(12) { 31 }, above(onArea), 1)
    }

    private companion object {
        const val PX_PER_DP = 3f
        const val SS = 4
    }
}
