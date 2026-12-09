package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The key preview bubble's shadow ([OverlayStyle.PREVIEW_SHADOW_NEAR_RADIUS_DP]) against Gboard's "g"
 * bubble (r09 preview_g) and "q" bubble (r11 preview_q), 1080 x 2412 px at 480 dpi, 3 px per dp; green
 * channel. The bubble is rendered the way KeyOverlay draws it, two circles each casting its shadow
 * layer: the circle's coverage (4 x 4 supersampled) moved by the layer's offset (the wide layer's from
 * the light over the screen's top centre, [OverlayStyle.shadowLightDx]), blurred with the Gaussian sigma
 * Android uses for a shadow layer's radius ([OverlayStyle.blurSigma]), laid over the background at
 * the layer's alpha, then the opaque fill over it. This model, run with the old values, gives Frog's
 * own r09 and r11 bubbles within 2 levels, so it stands in for the device here. The bubbles sit where
 * both keyboards draw them: 162 px wide, "g" centred at (538.5, 1723), its left edge at x 457.5, its
 * top at y 1642; "q" centred at (81, 1572), at the screen's left edge.
 */
class PreviewShadowTest {

    /** A bubble centred at ([cx], [cy]) rendered over the window from ([x0], [y0]), [w] x [h] px. */
    private class Bubble(val cx: Float, val cy: Float, val x0: Int, val y0: Int, val w: Int, val h: Int)

    private val g = Bubble(538.5f, 1_723f, x0 = 400, y0 = 1_580, w = 280, h = 300)
    private val q = Bubble(81f, 1_572f, x0 = 0, y0 = 1_430, w = 240, h = 290)
    private val radius = OverlayStyle.PREVIEW_DIAMETER_DP * PX_PER_DP / 2f

    /** A shadow layer: blur radius, offset (px) and alpha 0..255. */
    private class Layer(val blur: Float, val dy: Float, val alpha: Int, val dx: Float = 0f)

    /** Frog's layers for a bubble at [b] on the 1080 px screen. */
    private fun fitted(b: Bubble) = listOf(
        Layer(OverlayStyle.PREVIEW_SHADOW_NEAR_RADIUS_DP * PX_PER_DP, OverlayStyle.PREVIEW_SHADOW_NEAR_DY_DP * PX_PER_DP, OverlayStyle.PREVIEW_SHADOW_NEAR_ALPHA),
        Layer(
            OverlayStyle.PREVIEW_SHADOW_FAR_RADIUS_DP * PX_PER_DP, OverlayStyle.shadowLightDy(b.cy), OverlayStyle.PREVIEW_SHADOW_FAR_ALPHA,
            dx = OverlayStyle.shadowLightDx(b.cx, SCREEN_WIDTH),
        ),
    )

    /** Coverage 0..1 of each pixel of [b]'s window by the bubble moved by ([dx], [dy]). */
    private fun disc(b: Bubble, dx: Float, dy: Float): FloatArray {
        val w = b.w
        val h = b.h
        val out = FloatArray(w * h)
        val r2 = radius * radius
        for (j in 0 until h) for (i in 0 until w) {
            var n = 0
            for (sy in 0 until SS) for (sx in 0 until SS) {
                val x = b.x0 + i + (sx + 0.5f) / SS - b.cx - dx
                val y = b.y0 + j + (sy + 0.5f) / SS - b.cy - dy
                if (x * x + y * y <= r2) n++
            }
            out[j * w + i] = n / (SS * SS).toFloat()
        }
        return out
    }

    /** A separable Gaussian blur with [sigma] px (kernel to 4 sigma, normalised, nothing outside). */
    private fun blur(b: Bubble, src: FloatArray, sigma: Float): FloatArray {
        val w = b.w
        val h = b.h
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

    /** Bubble [b] with [layers] over a uniform [background] level, filled with [fill]. */
    private fun render(b: Bubble, layers: List<Layer>, background: Int, fill: Int): FloatArray {
        val out = FloatArray(b.w * b.h) { background.toFloat() }
        val cover = disc(b, 0f, 0f)
        for (layer in layers) {
            val shadow = blur(b, disc(b, layer.dx, layer.dy), OverlayStyle.blurSigma(layer.blur))
            for (p in out.indices) {
                out[p] *= 1f - shadow[p] * layer.alpha / 255f
                out[p] = out[p] * (1f - cover[p]) + fill * cover[p]
            }
        }
        return out
    }

    private fun at(b: Bubble, img: FloatArray, x: Int, y: Int): Int = img[(y - b.y0) * b.w + (x - b.x0)].roundToInt()

    /** Row 1720 left of the "g" bubble, x 440..457 (457 is the edge pixel). */
    private fun left(img: FloatArray) = IntArray(18) { at(g, img, 440 + it, 1_720) }
    /** Row 1720 right of the "g" bubble, x 619..635 (619 is the edge pixel). */
    private fun right(img: FloatArray) = IntArray(17) { at(g, img, 619 + it, 1_720) }
    /** Column 537 above the "g" bubble, y 1630..1641. */
    private fun above(img: FloatArray) = IntArray(12) { at(g, img, 537, 1_630 + it) }
    /** Row 1572 right of the "q" bubble, x 162..176 (its right edge is at 162). */
    private fun qRight(img: FloatArray) = IntArray(15) { at(q, img, 162 + it, 1_572) }
    /** Column 81 above the "q" bubble, y 1478..1490 (its top is at 1491). */
    private fun qAbove(img: FloatArray) = IntArray(13) { at(q, img, 81, 1_478 + it) }

    /** [rendered] within [tolerance] levels of the [captured] pixels, one by one. */
    private fun assertProfile(what: String, captured: IntArray, rendered: IntArray, tolerance: Int) {
        val ok = captured.indices.all { kotlin.math.abs(captured[it] - rendered[it]) <= tolerance }
        assertTrue("$what: captured ${captured.toList()}, rendered ${rendered.toList()} (±$tolerance)", ok)
    }

    @Test fun theLightBubbleShadowMatchesGboardsWithinTwoLevels() {
        // Beside the bubble the shadow falls on white keys; above it on the 237 key area.
        val onKeys = render(g, fitted(g), background = 255, fill = 255)
        val onArea = render(g, fitted(g), background = 237, fill = 255)
        assertProfile("left", intArrayOf(254, 254, 254, 253, 253, 252, 252, 251, 251, 250, 249, 248, 247, 245, 242, 238, 235, 243), left(onKeys), 2)
        assertProfile("right", intArrayOf(243, 235, 238, 242, 245, 247, 248, 249, 250, 251, 251, 252, 252, 253, 253, 254, 254), right(onKeys), 2)
        assertProfile("above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 236, 234, 233, 231, 228), above(onArea), 2)
    }

    @Test fun theDarkBubbleShadowMatchesGboardsWithinOneLevel() {
        // Dark: keys and bubble 52, the key area 31; the same alphas.
        val onKeys = render(g, fitted(g), background = 52, fill = 52)
        val onArea = render(g, fitted(g), background = 31, fill = 52)
        assertProfile("left", intArrayOf(52, 52, 52, 52, 52, 51, 51, 51, 51, 51, 51, 51, 50, 50, 49, 49, 48, 49), left(onKeys), 1)
        assertProfile("right", intArrayOf(49, 48, 49, 49, 50, 50, 51, 51, 51, 51, 51, 51, 51, 52, 52, 52, 52), right(onKeys), 1)
        assertProfile("above", intArrayOf(31, 31, 31, 31, 31, 31, 31, 31, 31, 31, 30, 30), above(onArea), 1)
    }

    @Test fun theModelReproducesFrogsOldBubble() {
        // The old layers (0.7 dp / 1.2 dp / 20 and 4 / 5 / 31) against Frog's own r09 preview_g, light:
        // nothing above the bubble (the model's faint tail rounds to 236 at the edge), 242 two px beside it.
        val old = listOf(Layer(0.7f * PX_PER_DP, 1.2f * PX_PER_DP, 20), Layer(4f * PX_PER_DP, 5f * PX_PER_DP, 31))
        val onKeys = render(g, old, background = 255, fill = 255)
        val onArea = render(g, old, background = 237, fill = 255)
        assertProfile("old left", intArrayOf(255, 255, 255, 255, 254, 254, 254, 253, 253, 252, 252, 251, 250, 249, 248, 245, 242, 247), left(onKeys), 2)
        assertProfile("old above", IntArray(12) { 237 }, above(onArea), 1)
        assertProfile("old right", intArrayOf(247, 242, 245, 248, 249, 250, 251, 252, 252, 253, 253, 254, 254, 254, 255, 255, 255), right(onKeys), 2)
    }

    @Test fun theModelReproducesFrogsOldDarkBubble() {
        // The same old layers against Frog's r09 preview_g, dark (keys and bubble 52, key area 31).
        val old = listOf(Layer(0.7f * PX_PER_DP, 1.2f * PX_PER_DP, 20), Layer(4f * PX_PER_DP, 5f * PX_PER_DP, 31))
        val onKeys = render(g, old, background = 52, fill = 52)
        val onArea = render(g, old, background = 31, fill = 52)
        assertProfile("old dark left", intArrayOf(52, 52, 52, 52, 52, 52, 52, 52, 52, 51, 51, 51, 51, 51, 51, 50, 49, 50), left(onKeys), 1)
        assertProfile("old dark right", intArrayOf(50, 49, 50, 51, 51, 51, 51, 51, 51, 52, 52, 52, 52, 52, 52, 52, 52), right(onKeys), 1)
        assertProfile("old dark above", IntArray(12) { 31 }, above(onArea), 1)
    }

    @Test fun theQBubblesShadowLeansLeftLikeGboards() {
        // r11 preview_q, light: the "q" bubble at the screen's left edge on the 237 strip. Gboard's shadow
        // falls away from the screen's centre, lighter right of the bubble and darker above it than
        // Frog's straight-down one was (216, 220, 223, 226, 228 right of it).
        val onStrip = render(q, fitted(q), background = 237, fill = 255)
        assertProfile("q right", intArrayOf(221, 223, 227, 229, 231, 233, 233, 234, 234, 235, 235, 236, 236, 236, 237), qRight(onStrip), 2)
        assertProfile("q above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 237, 235, 234, 232, 230, 228), qAbove(onStrip), 2)
        // Dark (bubble 52 on the 31 strip): within a level.
        val dark = render(q, fitted(q), background = 31, fill = 52)
        assertProfile("q dark right", intArrayOf(29, 29, 30, 30, 30, 30, 31, 31, 31, 31, 31, 31, 31, 31, 31), qRight(dark), 1)
        assertProfile("q dark above", intArrayOf(31, 31, 31, 31, 31, 31, 31, 31, 31, 31, 30, 30, 30), qAbove(dark), 1)
    }

    @Test fun theModelReproducesFrogsOldQBubble() {
        // The r11 layers (1.4 dp / 0.17 dp / 21 and 4.6 / 4.9 / 40, straight down) against Frog's own r11 "q".
        val old = listOf(Layer(1.4f * PX_PER_DP, 0.5f, 21), Layer(4.6f * PX_PER_DP, 4.9f * PX_PER_DP, 40))
        val onStrip = render(q, old, background = 237, fill = 255)
        assertProfile("old q right", intArrayOf(216, 220, 223, 226, 228, 230, 231, 232, 233, 234, 235, 235, 236, 236, 236), qRight(onStrip), 2)
        assertProfile("old q above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 237, 236, 236, 235, 232, 230), qAbove(onStrip), 2)
    }

    @Test fun theWideLayerUsesThePanelsLightAndTheExtentCoversIt() {
        // The same light as the panel's ambient layer ([OverlayStyle.SHADOW_LIGHT_SHIFT]): none sideways
        // under a centred bubble, 3.6 px left under the "q" bubble at the screen's left edge.
        val far = fitted(q)[1]
        assertTrue("q dx ${far.dx}", far.dx in -3.8f..-3.4f)
        assertTrue("g dx", kotlin.math.abs(fitted(g)[1].dx) < 0.05f)
        // The bubble's shadow fits in what the panel's layers are given room for, wherever it is.
        for (b in listOf(g, q)) for (layer in fitted(b)) {
            val extent = OverlayStyle.shadowExtent(layer.blur, layer.dx, layer.dy)
            assertTrue(extent >= kotlin.math.abs(layer.dx) + layer.dy + 3f * OverlayStyle.blurSigma(layer.blur))
        }
    }

    private companion object {
        const val PX_PER_DP = 3f
        const val SS = 4
        const val SCREEN_WIDTH = 1_080f
    }
}
