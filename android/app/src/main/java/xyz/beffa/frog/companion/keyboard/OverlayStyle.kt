package xyz.beffa.frog.companion.keyboard

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * How [KeyOverlay] draws the long-press panel and key previews around them, measured on Gboard
 * 15.1 (r03 captures, 1080 px wide at 480 dpi: 3 px per dp). Lengths are dp at Gboard's 360 dp
 * reference width, scaled like key glyphs ([KeyboardMetrics.glyph]). The panel's shape and pop-in
 * are [MoreKeysStyle]'s.
 */
object OverlayStyle {
    /**
     * Whether the keyboard is dimmed behind an open long-press panel: no. Gboard 15.1 leaves the keys
     * and the strip as they are (accent_e, accent_period, rec_accent_cursor in both themes); only the
     * pressed key's label fades ([PreviewTiming.labelAlpha]) and the panel casts its own shadow.
     */
    const val DIM_BEHIND = false

    /**
     * The panel's shadow in the light themes, two layers like a Material elevation shadow: a tight key
     * shadow just under the edge, nudged a little left, and a soft ambient one well below it, cast from
     * a light over the top centre of the screen ([SHADOW_LIGHT_SHIFT_X], [SHADOW_LIGHT_SHIFT_Y]): the
     * ambient layer falls away from that light, so it leans left under a panel left of the screen's
     * centre, right under one right of it, and drops further the lower the panel sits. Blur radius and
     * offset in dp, alpha 0..255 of black, fitted together over every pixel around Gboard's accent and
     * punctuation panels and its "q" and "g" bubbles, light (r11 accent_e, accent_period, preview_q,
     * preview_g, 1080 px; strip 238 in luma), with the brief's edge pixels held within 2 levels. "e"
     * panel, centred at x 271, y 1503, row 1460: Gboard 209 just left of it and 217 just right; this
     * 208 and 216 (the r12 fit before this, key layer cast straight, 207 and 213; the r11 layers 212
     * and 211); 228 just above (this 229); under it back to the strip in 33 rows (this 33, r11 37);
     * the halo (more than 6 off the strip) x 44..492 in the strip rows (this the same, r11 46..495).
     * Pixels around the "e" panel more than a level off Gboard's: r11 17184, this 5220. The dark
     * themes keep the r11 layers ([SHADOW_DARK_KEY_RADIUS_DP]).
     */
    const val SHADOW_KEY_RADIUS_DP = 2.34f
    const val SHADOW_KEY_DX_DP = -0.095f
    const val SHADOW_KEY_DY_DP = 0.51f
    const val SHADOW_KEY_ALPHA = 17
    const val SHADOW_AMBIENT_RADIUS_DP = 5.12f
    const val SHADOW_AMBIENT_ALPHA = 44

    /**
     * The panel's shadow in the dark themes: the r11 layers, cast straight down (key 1.83 dp blur,
     * 0.7 dp drop, alpha 24; ambient 5.2 dp, 5.3 dp, 39), which already sit within a level of Gboard's
     * dark panels (25 under the edge on the 30 strip). Kept so dark does not move.
     */
    const val SHADOW_DARK_KEY_RADIUS_DP = 1.83f
    const val SHADOW_DARK_KEY_DY_DP = 0.7f
    const val SHADOW_DARK_KEY_ALPHA = 24
    const val SHADOW_DARK_AMBIENT_RADIUS_DP = 5.2f
    const val SHADOW_DARK_AMBIENT_DY_DP = 5.3f
    const val SHADOW_DARK_AMBIENT_ALPHA = 39

    /**
     * How far a light-cast layer (the panel's ambient one, the bubble's wide one) falls from its shape,
     * px per px of the shape centre's distance from a light at the screen's top centre: sideways
     * ([SHADOW_LIGHT_SHIFT_X], from the centre line) and down ([SHADOW_LIGHT_SHIFT_Y], from the top).
     * Fitted one place at a time with the old blurs (r11, 1080 x 2412 px), Gboard's ambient layer
     * moved 2.4 px left and 13.2 down under the "e" panel (271, 1503), 3.8 left and 13.8 down under
     * the "q" bubble (81, 1572), straight 15.1 down under the "g" bubble (538.5, 1723) and 1.7 right,
     * 17.2 down under the punctuation panel (604, 1975): close to one line through the screen's top
     * centre on each axis. This is how Android's own elevation shadows move (the framework's light
     * sits over the display's top centre), so the same rule holds in landscape and for the floating
     * keyboard. Fitted jointly with the blurs and alphas; ratios, so they hold at any density.
     */
    const val SHADOW_LIGHT_SHIFT_X = 0.0091f
    const val SHADOW_LIGHT_SHIFT_Y = 0.0080f

    /**
     * One shadow layer: blur radius and fixed offset in dp (scaled like glyphs, [KeyboardMetrics.glyph]),
     * alpha 0..255 of black, and how far it falls away from the light over the screen's top centre in
     * px per px ([lightShiftX], [lightShiftY]; 0 for a layer cast straight).
     */
    class ShadowLayer(
        val radiusDp: Float,
        val dxDp: Float,
        val dyDp: Float,
        val alpha: Int,
        val lightShiftX: Float = 0f,
        val lightShiftY: Float = 0f,
    ) {
        /** The blur radius in px. */
        fun radius(m: KeyboardMetrics): Float = m.glyph(radiusDp)

        /** The sideways offset in px for a shape centred [centreX] px across a screen [screenWidth] px wide. */
        fun dx(m: KeyboardMetrics, centreX: Float, screenWidth: Float): Float =
            m.glyph(dxDp) + lightShiftX * (centreX - screenWidth / 2f)

        /** The drop in px for a shape centred [centreY] px below the screen's top. */
        fun dy(m: KeyboardMetrics, centreY: Float): Float = m.glyph(dyDp) + lightShiftY * centreY

        /** How far this layer reaches beyond a shape centred at ([centreX], [centreY]) on any side, px ([shadowExtent]). */
        fun extent(m: KeyboardMetrics, centreX: Float, centreY: Float, screenWidth: Float): Float =
            shadowExtent(radius(m), dx(m, centreX, screenWidth), dy(m, centreY))
    }

    private val PANEL_KEY_LIGHT = ShadowLayer(SHADOW_KEY_RADIUS_DP, SHADOW_KEY_DX_DP, SHADOW_KEY_DY_DP, SHADOW_KEY_ALPHA)
    private val PANEL_AMBIENT_LIGHT =
        ShadowLayer(SHADOW_AMBIENT_RADIUS_DP, 0f, 0f, SHADOW_AMBIENT_ALPHA, SHADOW_LIGHT_SHIFT_X, SHADOW_LIGHT_SHIFT_Y)
    private val PANEL_KEY_DARK = ShadowLayer(SHADOW_DARK_KEY_RADIUS_DP, 0f, SHADOW_DARK_KEY_DY_DP, SHADOW_DARK_KEY_ALPHA)
    private val PANEL_AMBIENT_DARK =
        ShadowLayer(SHADOW_DARK_AMBIENT_RADIUS_DP, 0f, SHADOW_DARK_AMBIENT_DY_DP, SHADOW_DARK_AMBIENT_ALPHA)

    /** The panel's tight key shadow layer, by theme. */
    fun panelKeyShadow(dark: Boolean): ShadowLayer = if (dark) PANEL_KEY_DARK else PANEL_KEY_LIGHT

    /** The panel's soft ambient shadow layer, by theme. */
    fun panelAmbientShadow(dark: Boolean): ShadowLayer = if (dark) PANEL_AMBIENT_DARK else PANEL_AMBIENT_LIGHT

    /**
     * How far a shadow layer of blur [radius] moved by ([dx], [dy]) (all px) can reach beyond its
     * shape on any side: the whole move plus three blur sigmas.
     */
    fun shadowExtent(radius: Float, dx: Float, dy: Float): Float = abs(dx) + abs(dy) + 3f * blurSigma(radius)

    /**
     * The room, px, the panel's pop-in layers keep on every side of a panel centred at ([centreX],
     * [centreY]) on a screen [screenWidth] px wide, so neither of its shadow layers is clipped: the
     * farther-reaching layer's [ShadowLayer.extent], rounded up.
     */
    fun popInMargin(m: KeyboardMetrics, dark: Boolean, centreX: Float, centreY: Float, screenWidth: Float): Int =
        ceil(
            max(
                panelAmbientShadow(dark).extent(m, centreX, centreY, screenWidth),
                panelKeyShadow(dark).extent(m, centreX, centreY, screenWidth),
            ),
        ).toInt()

    /** The Gaussian sigma Android blurs a shadow layer of [radius] with (Skia's radius-to-sigma rule). */
    fun blurSigma(radius: Float): Float = if (radius > 0f) 0.57735f * radius + 0.5f else 0f

    /**
     * Panel glyphs sit this much higher than their cap-centred baseline (Gboard's accent glyphs end
     * 2 px and its punctuation 1 px above where the cap-centred rule puts them).
     */
    const val CHOICE_GLYPH_DY_DP = -0.5f

    /**
     * After a text choice is typed the panel stays for this many frames, the first frame after the lift
     * and the one after it, and is gone in the third. The strip keeps what it showed in the first
     * ([ChoiceCloseGate]) and shows the typed text's words in the second, under the panel: its gate
     * opens in that frame's callbacks, before it is drawn ([PanelClose.takeLastFrame]); the panel's
     * removal runs in the third frame's callbacks. Gboard 15.1 (rec_accent_cursor, releasing on "é"),
     * 15 of 20 runs r07c to r15c (both themes): one frame of the panel over the old strip (the clip
     * chip), one of the panel over the new words, then the words alone; r15c light 2.262, 2.296 and
     * 2.329 s. The other five (r09 light and dark, r10 dark, r12 light, r15c dark) skip the middle
     * frame, which is what r09 measured and Frog showed r09 to r15 (old strip under the panel in both
     * frames, words in the third); before that Frog (r06, r07) rebuilt the strip under the panel in the
     * lift's own frame and so showed the words under it for two. Words not in hand by the second frame
     * keep the old strip until they come (the strip's own hold). A shortcut choice (emoji, one-handed,
     * settings) and a panel left without a choice close at once. The key under it is back at full
     * strength at once. Nothing types or hit-tests meanwhile.
     */
    const val CLOSE_LINGER_FRAMES = 2

    /** No panel is closing. */
    const val NOT_CLOSING = -1

    /**
     * The glyph colour of panel cell [i] while [selected] is the selection, from [ink] (the panel ink)
     * and the theme's resolved [inks]. Gboard's roles of [KeyboardTheme]: the selection circle is the
     * Enter key's fill ([KeyboardTheme.enterKey], #B0C6FF in both themes) and the default cell draws its
     * glyph in the Enter key's ink ([KeyboardTheme.onEnterKey], #001945), on the circle and still once
     * the finger moves on; every other cell, the newly selected one included, uses the panel ink
     * ([KeyboardTheme.ink]). So after sliding from "3" to "é" the "3" stays visible in navy on the light
     * panel, and "é" is drawn in the panel ink on the circle. With nothing selected all cells use [ink].
     */
    fun cellInk(i: Int, selected: Int, ink: Int, inks: ChoiceInks): Int = when {
        !MoreKeysStyle.usesAccentInk(i, selected) -> if (i == selected) inks.selected else ink
        i == selected -> inks.onCircle
        else -> inks.leftBehind
    }

    /**
     * Below this WCAG contrast a panel glyph falls back to the other ink ([choiceInks]). 3:1 is WCAG's
     * floor for large text, which the enlarged panel glyphs are.
     */
    const val MIN_CHOICE_CONTRAST = 3f

    /**
     * A theme's selection inks: [onCircle] for the default cell on the circle, [leftBehind] for it once
     * another cell is selected (enlarged, without the circle, on the panel) and [selected] for any other
     * selected cell (on the circle).
     */
    class ChoiceInks(val onCircle: Int, val leftBehind: Int, val selected: Int)

    /**
     * Resolves [ChoiceInks] for a theme whose panel fill is [panel], panel ink [ink], selection circle
     * [circle] and circle ink [circleInk] (its Enter key's, which every palette keeps legible on it).
     * With [gboardScheme] (Clean and Dynamic Color: Gboard's own colour roles) Gboard's pairing is kept
     * exactly, also where Gboard's own dark panel leaves the navy "3" and the light "é" on the circle
     * faint (r03 rec_accent_cursor dark). Other palettes keep those roles only where they stay
     * legible, so a white Enter ink never goes white-on-white on a white panel (Default, Paper, Mist,
     * Cloud, My themes with a dark accent): the default cell left behind takes [circleInk] only when it
     * reads on [panel], and a selected cell keeps [ink] only when it reads on [circle]; otherwise each
     * takes whichever of the two inks reads better there.
     */
    fun choiceInks(panel: Int, ink: Int, circle: Int, circleInk: Int, gboardScheme: Boolean): ChoiceInks {
        if (gboardScheme) return ChoiceInks(onCircle = circleInk, leftBehind = circleInk, selected = ink)
        val leftBehind = if (contrast(circleInk, panel) >= MIN_CHOICE_CONTRAST) circleInk else legibleOn(panel, ink, circleInk)
        val selected = if (contrast(ink, circle) >= MIN_CHOICE_CONTRAST) ink else legibleOn(circle, circleInk, ink)
        return ChoiceInks(onCircle = circleInk, leftBehind = leftBehind, selected = selected)
    }

    /** Of [a] and [b], the one that reads better on [bg] ([a] on a tie). */
    private fun legibleOn(bg: Int, a: Int, b: Int): Int = if (contrast(a, bg) >= contrast(b, bg)) a else b

    /** WCAG 2 contrast ratio (1..21) of two opaque colours. */
    fun contrast(a: Int, b: Int): Float {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return ((maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)).toFloat()
    }

    /** WCAG 2 relative luminance of an opaque sRGB colour. */
    fun relativeLuminance(color: Int): Double {
        fun lin(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * lin((color shr 16) and 0xFF) + 0.7152 * lin((color shr 8) and 0xFF) + 0.0722 * lin(color and 0xFF)
    }

    /**
     * The key preview bubble, fitted to Gboard's "q" (edge) and "g" (centre) bubbles (preview_q,
     * preview_g, r04, both themes): a [PREVIEW_DIAMETER_DP] circle centred [PREVIEW_RISE_DP] above
     * its key's centre (159.4 px at 1080 px wide: Gboard's top edge sat 0.8 px and its bottom edge
     * 0.3 px lower than Frog's at 160 px), moved sideways only to stay on screen ([previewCentreX]).
     * Its glyph is centred by its ink, as Gboard centres every key glyph ([previewGlyphDx]), with three
     * [PREVIEW_DOT_STEP_DP]-spaced dots [PREVIEW_DOT_DY_DP] below the centre when the key has
     * long-press choices.
     */
    const val PREVIEW_DIAMETER_DP = 54f
    const val PREVIEW_RISE_DP = 159.4f / 3f
    const val PREVIEW_DOT_STEP_DP = 11.5f / 3f
    const val PREVIEW_DOT_DY_DP = 59.25f / 3f

    /**
     * The bubble's shadow in the light themes, two layers (blur radius and drop in dp, alpha 0..255 of
     * black, scaled with the bubble's own alpha) like the panel's ([SHADOW_KEY_RADIUS_DP], which keeps
     * its own values): a tight one that also shows above the bubble and a wide one further down, cast
     * from the same light as the panel's ambient layer ([SHADOW_LIGHT_SHIFT_X]: under the "q" bubble at
     * the screen's left edge it falls 4.2 px left, under the "g" bubble at the centre straight down).
     * Fitted over every pixel around r11 preview_q and preview_g, light (1080 px), as Frog's own r11
     * capture times the change: "q", on the 238 strip right of the bubble (luma), Gboard 222, 224, 228,
     * 230, 232, 234, back to the strip 15 px out; this 221, 225, 228, 231, 232, 234, back by 13 (the
     * r11 layers 217, 221, 224, 227, 229, 231, back by 17); "g" beside it on a white key 235 one px out
     * and 245 at 4 (this 234, 244), above it on the 237 key area 228, 231, 233 (this 228, 231, 234).
     * Pixels around the "q" bubble more than a level off Gboard's: r11 4987, this 663. The dark themes
     * keep the r11 layers ([PREVIEW_SHADOW_DARK_NEAR_RADIUS_DP]).
     */
    const val PREVIEW_SHADOW_NEAR_RADIUS_DP = 1.34f
    const val PREVIEW_SHADOW_NEAR_DY_DP = 0.11f
    const val PREVIEW_SHADOW_NEAR_ALPHA = 23
    const val PREVIEW_SHADOW_FAR_RADIUS_DP = 4.97f
    const val PREVIEW_SHADOW_FAR_ALPHA = 43

    /**
     * The bubble's shadow in the dark themes: the r11 layers, cast straight down (1.4 dp blur, 0.17 dp
     * drop, alpha 21; 4.6 dp, 4.9 dp, 40), within a level of Gboard's dark bubbles (key 52, area 31).
     */
    const val PREVIEW_SHADOW_DARK_NEAR_RADIUS_DP = 1.4f
    const val PREVIEW_SHADOW_DARK_NEAR_DY_DP = 0.5f / 3f
    const val PREVIEW_SHADOW_DARK_NEAR_ALPHA = 21
    const val PREVIEW_SHADOW_DARK_FAR_RADIUS_DP = 4.6f
    const val PREVIEW_SHADOW_DARK_FAR_DY_DP = 4.9f
    const val PREVIEW_SHADOW_DARK_FAR_ALPHA = 40

    private val PREVIEW_NEAR_LIGHT =
        ShadowLayer(PREVIEW_SHADOW_NEAR_RADIUS_DP, 0f, PREVIEW_SHADOW_NEAR_DY_DP, PREVIEW_SHADOW_NEAR_ALPHA)
    private val PREVIEW_FAR_LIGHT =
        ShadowLayer(PREVIEW_SHADOW_FAR_RADIUS_DP, 0f, 0f, PREVIEW_SHADOW_FAR_ALPHA, SHADOW_LIGHT_SHIFT_X, SHADOW_LIGHT_SHIFT_Y)
    private val PREVIEW_NEAR_DARK =
        ShadowLayer(PREVIEW_SHADOW_DARK_NEAR_RADIUS_DP, 0f, PREVIEW_SHADOW_DARK_NEAR_DY_DP, PREVIEW_SHADOW_DARK_NEAR_ALPHA)
    private val PREVIEW_FAR_DARK =
        ShadowLayer(PREVIEW_SHADOW_DARK_FAR_RADIUS_DP, 0f, PREVIEW_SHADOW_DARK_FAR_DY_DP, PREVIEW_SHADOW_DARK_FAR_ALPHA)

    /** The bubble's tight shadow layer, by theme. */
    fun previewNearShadow(dark: Boolean): ShadowLayer = if (dark) PREVIEW_NEAR_DARK else PREVIEW_NEAR_LIGHT

    /** The bubble's wide shadow layer, by theme. */
    fun previewFarShadow(dark: Boolean): ShadowLayer = if (dark) PREVIEW_FAR_DARK else PREVIEW_FAR_LIGHT

    /** The bubble's centre x for a key centred at [keyCenterX] in an overlay [width] wide: over the key, kept on screen. */
    fun previewCentreX(keyCenterX: Float, diameter: Float, width: Float): Float =
        keyCenterX.coerceIn(diameter / 2f, maxOf(diameter / 2f, width - diameter / 2f))

    /**
     * How far right of the bubble centre a one-glyph preview is drawn (centre-aligned) so its ink, not
     * its advance, is centred there: the key label's own ink offset [labelInkDx] (at the key's text
     * size) times the preview's [scale] of that size. Gboard's "r" sits 2.35 px left and its "q" 0.8 px
     * right of an advance-centred Frog glyph (rec_typing, preview_q, r04); this moves them 2.1 and 1.1.
     */
    fun previewGlyphDx(labelInkDx: Float, scale: Float): Float = labelInkDx * scale

    /**
     * Whole reference pixels a preview glyph is drawn right of [previewGlyphDx], in the bundled face
     * on the docked keyboard (where it was measured); the key's own label stays. r10 preview_g and
     * preview_q, both themes: the bubble's "g" a pixel right (its ink 38-39% closer to Gboard's), its
     * "q" a pixel left (61%).
     */
    fun previewGlyphShiftDx(label: String, fittedFace: Boolean, area: KeyArea): Float = when {
        !fittedFace || area != KeyArea.DOCKED -> 0f
        label == "g" -> 1f
        label == "q" -> -1f
        else -> 0f
    }

    /**
     * Preview glyphs of lower-case letters with a descender and no long-press choices (no dots row: "g"
     * and "j" on QWERTY) are centred by their ink, this far below the bubble centre, so "g" fills the
     * band "h" does (Gboard preview_g, r03: both 62 px tall at rows 1689..1753 in a bubble centred at
     * 1722.5) instead of dropping 16 px under the shared baseline. Every other letter keeps the shared
     * baseline ("h" already matches Gboard on it); x-height letters are not ink-centred, as no capture
     * shows Gboard lifting them.
     */
    const val PREVIEW_INK_DY_DP = -0.5f

    /**
     * Ink reaching this fraction of the text size below the baseline is a descender (x-height letters
     * overshoot it by a pixel or two at most).
     */
    const val DESCENDER_MIN = 0.1f

    /**
     * Baseline below the bubble centre that puts a glyph whose ink spans [inkTop]..[inkBottom] (font
     * bounds relative to its baseline, top negative) with its middle [dy] below the bubble centre.
     */
    fun inkCentredBaseline(inkTop: Float, inkBottom: Float, dy: Float): Float = dy - (inkTop + inkBottom) / 2f

    /**
     * The baseline of a preview glyph that may be ink-centred: [baseline] (the shared rule), unless its
     * ink reaches below the baseline by [DESCENDER_MIN] of [textSize], then [inkCentredBaseline].
     */
    fun previewBaseline(baseline: Float, inkTop: Float, inkBottom: Float, textSize: Float, dy: Float): Float =
        if (inkBottom >= DESCENDER_MIN * textSize) inkCentredBaseline(inkTop, inkBottom, dy) else baseline
}

/**
 * The close of a long-press panel whose text choice was typed, counted in drawn frames instead of
 * time ([OverlayStyle.CLOSE_LINGER_FRAMES]): [choiceTyped] on the lift, then [frame] once per frame
 * the overlay draws, which says whether the panel is in that frame, and [takeLastFrame] after it, which
 * says once that the next frame is the panel's last. Allocation-free.
 */
class PanelClose {
    /** Frames the closing panel is still drawn in, or [OverlayStyle.NOT_CLOSING]. */
    var framesLeft = OverlayStyle.NOT_CLOSING
        private set

    /** The last [frame] left the panel exactly one more frame and [takeLastFrame] has not said so yet. */
    private var lastFrameDue = false

    val isClosing: Boolean get() = framesLeft != OverlayStyle.NOT_CLOSING

    /** The panel's text choice was just typed: it stays for [OverlayStyle.CLOSE_LINGER_FRAMES] more frames. */
    fun choiceTyped() {
        if (isClosing) return
        framesLeft = OverlayStyle.CLOSE_LINGER_FRAMES
        lastFrameDue = false
    }

    /**
     * A frame is being drawn: true when the panel is in it. A closing panel is drawn in its remaining
     * frames and false is returned once they are used up (the panel is then gone and [isClosing] ends).
     */
    fun frame(): Boolean {
        if (!isClosing) return true
        if (framesLeft == 0) {
            framesLeft = OverlayStyle.NOT_CLOSING
            lastFrameDue = false
            return false
        }
        framesLeft--
        // Only a frame that leaves one of two or more: a single linger frame is the lift's own, which
        // must not change the strip, so it has none before it.
        lastFrameDue = framesLeft == 1
        return true
    }

    /**
     * True exactly once per close, right after the [frame] that left the panel one more frame: the next
     * frame is its last, and whatever is told in that frame's callbacks (before it is drawn) shows under
     * the panel in it. Never after the last frame itself, with [OverlayStyle.CLOSE_LINGER_FRAMES] 1, or
     * after [reset].
     */
    fun takeLastFrame(): Boolean {
        if (!lastFrameDue) return false
        lastFrameDue = false
        return true
    }

    /** The panel went (closed at once, replaced, or the keyboard was reset). */
    fun reset() {
        framesLeft = OverlayStyle.NOT_CLOSING
        lastFrameDue = false
    }
}

/**
 * [KeyOverlay]'s side of a typed choice's close: the [PanelClose] frame count, the listener hooks passed
 * with the linger, and the two frame callbacks they run in, posted through [Frames] (Choreographer in the
 * overlay, a fake frame clock in tests, so the tests drive this very bookkeeping). In order: [choiceTyped]
 * on the lift; [drawn] in every draw with the panel up, which after the lift's frame posts the last
 * frame's callback ([runLastFrame]: onLastFrame, before the panel's last frame is drawn) and after that
 * frame the close's ([closeFrameRan]: the overlay drops the panel); [done] whenever the panel goes,
 * however (removed, dropped, replaced, reset), which removes what is still posted, forgets onLastFrame
 * and runs onClosed once. Allocation-free.
 */
class LingerClose(private val frames: Frames) {
    /** Posts (or removes) the callback of the next frame that calls [runLastFrame] ([last]) or [closeFrameRan]. */
    interface Frames {
        fun post(last: Boolean)
        fun remove(last: Boolean)
    }

    val panel = PanelClose()
    private var onClosed: Runnable? = null
    private var onLastFrame: Runnable? = null
    private var closePosted = false
    private var lastPosted = false

    val isClosing: Boolean get() = panel.isClosing

    /**
     * The panel's text choice is being typed: it lingers ([PanelClose]), [onLastFrame] runs before its last
     * frame is drawn, [onClosed] once it goes. False (nothing kept) when it was already closing.
     */
    fun choiceTyped(onClosed: Runnable?, onLastFrame: Runnable?): Boolean {
        if (panel.isClosing) return false
        panel.choiceTyped()
        this.onClosed = onClosed
        this.onLastFrame = onLastFrame
        return true
    }

    /**
     * The overlay draws with the panel up: a closing panel uses up a lingering frame (one drawn again after
     * its last, outside the frame clock, is left to the close's callback). True when it needs the next frame.
     */
    fun drawn(): Boolean {
        if (panel.framesLeft != 0) panel.frame()
        if (panel.takeLastFrame() && onLastFrame != null && !lastPosted) {
            lastPosted = true
            frames.post(last = true)
        }
        if (!panel.isClosing) return false
        if (panel.framesLeft != 0) return true
        if (!closePosted) {
            closePosted = true
            frames.post(last = false)
        }
        return false
    }

    /** The panel's last frame, before it is drawn: onLastFrame runs once, if the panel is still up and closing. */
    fun runLastFrame(panelUp: Boolean) {
        lastPosted = false
        val last = onLastFrame ?: return
        onLastFrame = null
        if (panelUp && panel.isClosing) last.run()
    }

    /** The close's frame, before it is drawn: true when the panel goes now (the overlay drops it, then [done]). */
    fun closeFrameRan(panelUp: Boolean): Boolean {
        closePosted = false
        return panelUp && panel.framesLeft == 0
    }

    /** The panel went, however: pending callbacks are removed, onLastFrame is forgotten unrun, onClosed runs once. */
    fun done() {
        panel.reset()
        if (closePosted) {
            closePosted = false
            frames.remove(last = false)
        }
        if (lastPosted) {
            lastPosted = false
            frames.remove(last = true)
        }
        onLastFrame = null
        val closed = onClosed ?: return
        onClosed = null
        closed.run()
    }
}
