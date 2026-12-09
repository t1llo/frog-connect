package xyz.beffa.frog.companion.keyboard

import kotlin.math.abs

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
     * The panel's shadow, two layers like a Material elevation shadow: a tight key shadow just under
     * the edge and a soft ambient one well below it, cast from a light over the top centre of the
     * screen ([shadowLightDx], [shadowLightDy]): the ambient layer falls away from that light, so it
     * leans left under a panel left of the screen's centre, right under one right of it, and drops
     * further the lower the panel sits; the key layer does not move with it. Blur radius and drop in
     * dp, alpha 0..255 of black, fitted together over every pixel around Gboard's accent and
     * punctuation panels and its "q" and "g" bubbles in both themes (r11 accent_e, accent_period,
     * preview_q, preview_g, 1080 px; light strip 237 in green). "e" panel, centred at x 271, y 1503:
     * 208 just left of it and 216 just right (its ambient layer 2.1 px left), 227 just above, 192 right
     * under it, 218 at +12 px, 226 at +17, back by +33. The old fixed layers (1.83 / 0.7 / 24 and
     * 5.2 / 5.3 / 39, no sideways shift) read 211 and 210 beside it, 230 above and 214, 221 below, and
     * left 17184 pixels around the "e" panel more than a level off Gboard's (now about 5200).
     */
    const val SHADOW_KEY_RADIUS_DP = 1.56f
    const val SHADOW_KEY_DY_DP = 0.26f
    const val SHADOW_KEY_DX_DP = 0f
    const val SHADOW_KEY_ALPHA = 20
    const val SHADOW_AMBIENT_RADIUS_DP = 4.97f
    const val SHADOW_AMBIENT_ALPHA = 46

    /**
     * How far a shadow that moves with the light ([SHADOW_AMBIENT_RADIUS_DP], [PREVIEW_SHADOW_FAR_RADIUS_DP])
     * falls from its shape, as a fraction of the shape's distance from the light: 0.0079 px per px.
     * The light sits at the top centre of the screen. Fitted on Gboard's panels and bubbles at four
     * places (r11): fitted one place at a time with the old blurs, the ambient layer's best drop and
     * sideways shift were 13.2, 13.8, 15.1 and 17.2 px down for centres at y 1503, 1572, 1723 and
     * 1975, and 2.4 px left, 3.8 px left, none and 1.7 px right for centres at x 271, 81, 538 and 604
     * on the 1080 px screen (the wide punctuation panel's least sure): close to one line through the
     * screen's top centre for both. Fitted jointly with the blurs and alphas, the slope is this (the
     * drops come out about 1.4 px shorter, the wider blur making up the rest). A ratio, so it holds
     * at any density.
     */
    const val SHADOW_LIGHT_SHIFT = 0.0079f

    /** The light-cast layer's sideways shift in px for a shape centred [centreX] px across a screen [screenWidth] px wide. */
    fun shadowLightDx(centreX: Float, screenWidth: Float): Float = SHADOW_LIGHT_SHIFT * (centreX - screenWidth / 2f)

    /** The light-cast layer's drop in px for a shape centred [centreY] px below the screen's top. */
    fun shadowLightDy(centreY: Float): Float = SHADOW_LIGHT_SHIFT * centreY

    /**
     * How far a shadow layer of blur [radius] moved by ([dx], [dy]) (all px) can reach beyond its
     * shape on any side: the whole move plus three blur sigmas. Layers around the panel are recorded
     * with this much room on every side, so none is clipped.
     */
    fun shadowExtent(radius: Float, dx: Float, dy: Float): Float = abs(dx) + abs(dy) + 3f * blurSigma(radius)

    /** The Gaussian sigma Android blurs a shadow layer of [radius] with (Skia's radius-to-sigma rule). */
    fun blurSigma(radius: Float): Float = if (radius > 0f) 0.57735f * radius + 0.5f else 0f

    /**
     * Panel glyphs sit this much higher than their cap-centred baseline (Gboard's accent glyphs end
     * 2 px and its punctuation 1 px above where the cap-centred rule puts them).
     */
    const val CHOICE_GLYPH_DY_DP = -0.5f

    /**
     * After a text choice is typed the panel stays for this many frames, the first frame after the lift
     * and the one after it, and is gone in the third. The strip keeps what it showed meanwhile
     * ([ChoiceCloseGate]) and shows the typed text's words in that third frame, the panel's removal and
     * the strip's rebuild running as callbacks of the same frame. Gboard 15.1 (r09 rec_accent_cursor,
     * releasing on "é"): light, the commit at 2.303 s and the frame after it show the panel over the old
     * strip (the clip chip), and at 2.359 s the panel is gone and the new words show; dark the same,
     * 2.276 and 2.297 s. (r06 had suggested the strip changes under the panel; Frog doing so in r09 showed
     * the new words under the panel for two frames.) A shortcut choice (emoji, one-handed, settings) and
     * a panel left without a choice close at once. The key under it is back at full strength at once.
     * Nothing types or hit-tests meanwhile.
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
     * The bubble's shadow, two layers (blur radius and drop in dp, alpha 0..255 of black, scaled with
     * the bubble's own alpha) like the panel's ([SHADOW_KEY_RADIUS_DP], which keeps its own values):
     * a tight one that also shows above the bubble and a wide one further down, cast from the same
     * light as the panel's ambient layer ([shadowLightDx], [shadowLightDy]: under the "q" bubble at the
     * screen's left edge it falls 3.6 px left, under the "g" bubble at the centre straight down).
     * Fitted with the panel's over r11 preview_q and preview_g, both themes (1080 px), the tight
     * layer then eased to 19 so the "g" bubble's sides stay within 2 levels: "q", light, on the 237
     * strip right of the bubble 221, 223, 227, 229, 231 for the first five px (the fixed layers before
     * read 216, 220, 223, 226, 228), 228, 230, 232 for the three px above it; "g" (r09) beside it on a
     * white key 235 two px out, 245 at 5, 250 at 9, above it on the 237 key area 228, 231, 233; dark
     * (key 52, area 31) within a level.
     */
    const val PREVIEW_SHADOW_NEAR_RADIUS_DP = 1.3f
    const val PREVIEW_SHADOW_NEAR_DY_DP = 0.07f
    const val PREVIEW_SHADOW_NEAR_ALPHA = 19
    const val PREVIEW_SHADOW_FAR_RADIUS_DP = 4.9f
    const val PREVIEW_SHADOW_FAR_ALPHA = 44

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
 * the overlay draws, which says whether the panel is in that frame. Allocation-free.
 */
class PanelClose {
    /** Frames the closing panel is still drawn in, or [OverlayStyle.NOT_CLOSING]. */
    var framesLeft = OverlayStyle.NOT_CLOSING
        private set

    val isClosing: Boolean get() = framesLeft != OverlayStyle.NOT_CLOSING

    /** The panel's text choice was just typed: it stays for [OverlayStyle.CLOSE_LINGER_FRAMES] more frames. */
    fun choiceTyped() {
        if (!isClosing) framesLeft = OverlayStyle.CLOSE_LINGER_FRAMES
    }

    /**
     * A frame is being drawn: true when the panel is in it. A closing panel is drawn in its remaining
     * frames and false is returned once they are used up (the panel is then gone and [isClosing] ends).
     */
    fun frame(): Boolean {
        if (!isClosing) return true
        if (framesLeft == 0) {
            framesLeft = OverlayStyle.NOT_CLOSING
            return false
        }
        framesLeft--
        return true
    }

    /** The panel went (closed at once, replaced, or the keyboard was reset). */
    fun reset() {
        framesLeft = OverlayStyle.NOT_CLOSING
    }
}
