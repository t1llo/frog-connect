package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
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
 * the light over the screen's top centre, [OverlayStyle.ShadowLayer.dx]), blurred with the Gaussian sigma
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

    private val ref = KeyboardMetrics(density = PX_PER_DP, widthDp = 360f, heightDp = 804f)

    /** Frog's layers for a bubble at [b] on the 1080 px screen, in the light or the [dark] themes. */
    private fun fitted(b: Bubble, dark: Boolean = false) =
        listOf(OverlayStyle.previewNearShadow(dark), OverlayStyle.previewFarShadow(dark)).map {
            Layer(it.radius(ref), it.dy(ref, b.cy), it.alpha, dx = it.dx(ref, b.cx, SCREEN_WIDTH))
        }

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

    /**
     * Frog's r11 pixels [frog] at ([xs], [ys]) of [b]'s window times the model's change there from [r11]
     * to [img]: the model's own bias right at the bubble's edge cancels, as in the fit.
     */
    private fun predicted(b: Bubble, frog: IntArray, img: FloatArray, r11: FloatArray, xs: (Int) -> Int, ys: (Int) -> Int) =
        IntArray(frog.size) {
            val p = (ys(it) - b.y0) * b.w + xs(it) - b.x0
            (frog[it] * img[p] / r11[p]).roundToInt()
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
        // Beside the bubble the shadow falls on white keys; above it on the 237 key area. Right at the
        // bubble's edge on white the model runs about 2 levels darker than the device (it renders Frog's
        // r11 layers 234 where the r11 capture has 236), so the prediction is Frog's own r11 "g" times
        // the model's change from the r11 layers to these, as the layers were fitted.
        val now = fitted(g)
        val onKeys = render(g, now, background = 255, fill = 255)
        val onArea = render(g, now, background = 237, fill = 255)
        val r11Keys = render(g, R11_LIGHT, background = 255, fill = 255)
        val r11Area = render(g, R11_LIGHT, background = 237, fill = 255)
        assertProfile(
            "left", intArrayOf(254, 254, 254, 253, 253, 252, 252, 251, 251, 250, 249, 248, 247, 245, 242, 238, 235, 243),
            predicted(g, FROG_R11_G_LEFT, onKeys, r11Keys, { 440 + it }, { 1_720 }), 2,
        )
        assertProfile(
            "right", intArrayOf(243, 235, 238, 242, 245, 247, 248, 249, 250, 251, 251, 252, 252, 253, 253, 254, 254),
            predicted(g, FROG_R11_G_RIGHT, onKeys, r11Keys, { 619 + it }, { 1_720 }), 2,
        )
        assertProfile(
            "above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 236, 234, 233, 231, 228),
            predicted(g, FROG_R11_G_ABOVE, onArea, r11Area, { 537 }, { 1_630 + it }), 2,
        )
    }

    @Test fun theModelReproducesFrogsR11BubbleWithinItsEdgeBias() {
        // The r11 layers against Frog's own r11 "g", light: within 2 levels everywhere, the model darker.
        val onKeys = render(g, R11_LIGHT, background = 255, fill = 255)
        val onArea = render(g, R11_LIGHT, background = 237, fill = 255)
        assertProfile("r11 left", FROG_R11_G_LEFT, left(onKeys), 2)
        assertProfile("r11 right", FROG_R11_G_RIGHT, right(onKeys), 2)
        assertProfile("r11 above", FROG_R11_G_ABOVE, above(onArea), 2)
    }

    @Test fun theDarkBubbleShadowMatchesGboardsWithinOneLevel() {
        // Dark: keys and bubble 52, the key area 31; the r11 layers, kept.
        val onKeys = render(g, fitted(g, dark = true), background = 52, fill = 52)
        val onArea = render(g, fitted(g, dark = true), background = 31, fill = 52)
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
        // Predicted as Frog's own r11 "q" times the model's change, as for "g".
        val onStrip = render(q, fitted(q), background = 237, fill = 255)
        val r11Strip = render(q, R11_LIGHT, background = 237, fill = 255)
        val right = predicted(q, FROG_R11_Q_RIGHT, onStrip, r11Strip, { 162 + it }, { 1_572 })
        assertProfile("q right", intArrayOf(221, 223, 227, 229, 231, 233, 233, 234, 234, 235, 235, 236, 236, 236, 237), right.copyOf(15), 2)
        assertProfile(
            "q above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 237, 235, 234, 232, 230, 228),
            predicted(q, FROG_R11_Q_ABOVE, onStrip, r11Strip, { 81 }, { 1_478 + it }), 2,
        )
        // Back to the strip 14 px out, as Gboard's (Frog's r11 16): within a px or two.
        val back = right.indexOfFirst { it >= 237 }
        assertTrue("back to the strip $back px out (${right.toList()})", back in 12..16)
        // Dark (bubble 52 on the 31 strip): the r11 layers, within a level of Gboard's.
        val dark = render(q, fitted(q, dark = true), background = 31, fill = 52)
        assertProfile("q dark right", intArrayOf(29, 29, 30, 30, 30, 30, 31, 31, 31, 31, 31, 31, 31, 31, 31), qRight(dark), 1)
        assertProfile("q dark above", intArrayOf(31, 31, 31, 31, 31, 31, 31, 31, 31, 31, 30, 30, 30), qAbove(dark), 1)
    }

    @Test fun theModelReproducesFrogsOldQBubble() {
        // The r11 layers (1.4 dp / 0.17 dp / 21 and 4.6 / 4.9 / 40, straight down) against Frog's own r11 "q".
        val onStrip = render(q, R11_LIGHT, background = 237, fill = 255)
        assertProfile("old q right", intArrayOf(216, 220, 223, 226, 228, 230, 231, 232, 233, 234, 235, 235, 236, 236, 236), qRight(onStrip), 2)
        assertProfile("old q above", intArrayOf(237, 237, 237, 237, 237, 237, 237, 237, 236, 236, 235, 232, 230), qAbove(onStrip), 2)
    }

    @Test fun theWideLayerUsesThePanelsLightAndTheExtentCoversIt() {
        // The same light as the panel's ambient layer ([OverlayStyle.SHADOW_LIGHT_SHIFT_X]): none sideways
        // under a centred bubble, 4.2 px left under the "q" bubble at the screen's left edge. Dark keeps
        // the r11 layers, straight down wherever the bubble is.
        val far = fitted(q)[1]
        assertTrue("q dx ${far.dx}", far.dx in -4.4f..-4.0f)
        assertTrue("g dx", kotlin.math.abs(fitted(g)[1].dx) < 0.05f)
        val panel = OverlayStyle.panelAmbientShadow(dark = false)
        assertEquals(panel.dx(ref, q.cx, SCREEN_WIDTH), far.dx, 1e-4f)
        assertEquals(panel.dy(ref, q.cy), far.dy, 1e-4f)
        for (layer in fitted(q, dark = true)) assertEquals(0f, layer.dx, 0f)
        // Past its extent the rendered shadow is gone (under half a level on the strip), beside and below.
        for (dark in listOf(false, true)) {
            val layers = fitted(q, dark)
            val img = render(q, layers, background = 237, fill = 255)
            val reach = layers.maxOf { OverlayStyle.shadowExtent(it.blur, it.dx, it.dy) }
            val x = 162 + ceil(reach).toInt()
            val y = 1_653 + ceil(reach).toInt()
            assertTrue("dark=$dark reach $reach", x < q.x0 + q.w && y < q.y0 + q.h)
            assertTrue("dark=$dark right at +$reach: ${at(q, img, x, 1_572)}", img[(1_572 - q.y0) * q.w + x - q.x0] > 236.5f)
            assertTrue("dark=$dark below at +$reach: ${at(q, img, 81, y)}", img[(y - q.y0) * q.w + 81 - q.x0] > 236.5f)
        }
    }

    private companion object {
        /** Frog's r11 light layers (1.4 dp / 0.17 dp / 21 and 4.6 / 4.9 / 40, straight down), kept for dark. */
        val R11_LIGHT = listOf(Layer(1.4f * 3f, 0.5f, 21), Layer(4.6f * 3f, 4.9f * 3f, 40))

        /** Frog's r11 preview_g, light, green: row 1720 x 440..457 and 619..635, column 537 y 1630..1641. */
        val FROG_R11_G_LEFT = intArrayOf(255, 255, 254, 254, 254, 253, 253, 252, 252, 251, 250, 249, 247, 246, 243, 240, 236, 244)
        val FROG_R11_G_RIGHT = intArrayOf(244, 236, 240, 243, 246, 247, 249, 250, 251, 252, 252, 253, 253, 254, 254, 254, 255)
        val FROG_R11_G_ABOVE = intArrayOf(237, 237, 237, 237, 237, 237, 237, 236, 236, 235, 232, 230)

        /** Frog's r11 preview_q, light, green: row 1572 x 162..191 and column 81 y 1478..1490. */
        val FROG_R11_Q_RIGHT = intArrayOf(
            216, 220, 223, 226, 228, 230, 231, 232, 233, 234, 235, 235, 236, 236, 236, 236, 237, 237, 237, 237, 237, 237, 237, 237, 237, 237, 237, 237, 237, 237,
        )
        val FROG_R11_Q_ABOVE = intArrayOf(237, 237, 237, 237, 237, 237, 237, 237, 236, 236, 235, 232, 230)

        const val PX_PER_DP = 3f
        const val SS = 4
        const val SCREEN_WIDTH = 1_080f
    }
}
