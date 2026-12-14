package xyz.beffa.frog.companion.keyboard

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Geometry of the emoji panel, measured on Gboard's captures (1080 px wide, 360 dp at density 3) and
 * kept in plain Kotlin so it can be unit-tested. Horizontal positions are given in dp at Gboard's
 * 360 dp reference and scale with the screen width ([KeyboardMetrics.scale]); sizes stay in dp.
 */
object EmojiPanelLayout {

    // Height -----------------------------------------------------------------------------------------

    /**
     * Gboard's emoji panel reaches this far above the typing keyboard's top edge (372 px at 1080 px:
     * header at y 1143 against a keyboard top of 1515), so the grid shows about 5.5 rows, not 3.
     */
    const val EXTRA_HEIGHT_DP = 124f

    /** The grown panel (strip + keys + extra) never takes more than this share of the window. */
    const val MAX_WINDOW_FRACTION = 0.6f

    /**
     * Pixels the emoji panel adds on top of the strip and keys ([basePx]). It follows the key rows'
     * scale ([rowScale]: width, height preset, resize and the short-window cap), so a resized keyboard
     * keeps Gboard's proportion. Landscape and short windows get only what fits under
     * [MAX_WINDOW_FRACTION] of [windowPx] (none in landscape, where the keyboard is already capped).
     */
    fun extraHeight(density: Float, rowScale: Float, basePx: Int, windowPx: Float, landscape: Boolean): Int {
        if (landscape) return 0
        val want = (EXTRA_HEIGHT_DP * density * rowScale).roundToInt()
        if (windowPx <= 0f) return want
        // Float to Int saturates, so an unknown (huge) window leaves [want] as it is.
        val room = (windowPx * MAX_WINDOW_FRACTION).toInt() - basePx
        return want.coerceAtMost(room).coerceAtLeast(0)
    }

    // Header: ← Emoji [Search] tabs ------------------------------------------------------------------

    /**
     * The back arrow's centre: x 81, a whole pixel, as Gboard draws it (ink x 57-105 on emoji__gboard).
     * At 80.5 the arrow's arms straddled pixel edges and carried 2.4% more ink.
     */
    const val BACK_CX_DP = 81f / 3f
    /** Drawing x of the title ("Emoji" glyphs start 1.7 dp further right, at 167 px). */
    const val TITLE_X_DP = 54f
    const val PILL_LEFT_DP = 376f / 3f
    const val PILL_WIDTH_DP = 110f
    /** First category tab's centre (786.5 px); the fourth (1092.5 px) peeks past a 360 dp edge. */
    const val FIRST_TAB_CX_DP = 786.5f / 3f
    const val TAB_PITCH_DP = 34f
    /** A tab's circle (pressed or selected). */
    const val TAB_RADIUS_DP = 17f
    /** Smallest gap between a long (translated or large-font) title and the Search pill. */
    const val MIN_TITLE_GAP_DP = 12f

    /**
     * The pill's "Search" in the bundled regular face, fitted to emoji__gboard (both themes): Gboard's
     * letters are narrower and its h 2 px taller than the bundled face's at 16 sp. Drawn from
     * [HINT_X_DP] into the pill, [HINT_DROP_DP] under the font's centred baseline, [HINT_WIDTH] wide
     * (was 1.08) and the h [HINT_H_STRETCH] tall: ink (490,1189)-(637,1227) against Gboard's
     * (489,1188)-(637,1227), was (489,1190)-(639,1226); every letter within 1 px. Ink 1-2% over
     * Gboard's in both themes (was 2%). r20: r19c (inkbox.py) measured Gboard's ink at x 489-636 and
     * Frog's at 491-636, the same right edge; only the S differs, so it is widened alone ([HINT_S_WIDEN]).
     */
    const val HINT_X_DP = 112.5f / 3f
    const val HINT_DROP_DP = 1f / 3f
    /** The system Google Sans Text keeps its own place: 111 px in, on the font's centred baseline. */
    const val HINT_X_SYSTEM_DP = 37f

    /** Where "Search" starts in the pill: the fitted [HINT_X_DP] only for the bundled face. */
    fun hintXDp(bundled: Boolean): Float = if (bundled) HINT_X_DP else HINT_X_SYSTEM_DP

    /** How far "Search" sits under the font's centred baseline: [HINT_DROP_DP] only for the bundled face. */
    fun hintDropDp(bundled: Boolean): Float = if (bundled) HINT_DROP_DP else 0f
    const val HINT_WIDTH = 1.05f
    const val HINT_H_STRETCH = 1.05f
    /**
     * r20: the bundled face's S is narrower than Gboard's (r19c emoji, both themes: 491-513 against
     * 489-513, the rest of the word on Gboard's letters), so it is drawn this much wider about its
     * right ink edge. Rendered: ink 489-636 like Gboard's, S 489-513 with Gboard's ink, the centroid
     * 0.34 / 0.21 px (light / dark) right of Gboard's (was 1.4 / 1.2). A wider word (1.064 from
     * 110.5 px) matched the box too but put e to c 1-2 px left.
     */
    const val HINT_S_WIDEN = 1.07f

    class Header(
        val backCx: Float,
        val titleX: Float,
        val pillLeft: Float,
        val pillRight: Float,
        val tabsLeft: Float,
        val tabPitch: Float,
    ) {
        fun tabCenter(i: Int) = tabsLeft + tabPitch * (i + 0.5f)
        fun widthFor(tabs: Int, endPad: Float) = tabsLeft + tabPitch * tabs + endPad
    }

    /** Header positions in px for a title [titleWidth] px wide; a wider title pushes pill and tabs right. */
    fun header(density: Float, scale: Float, titleWidth: Float): Header {
        val s = density * scale
        val titleX = TITLE_X_DP * s
        val pillLeft = max(PILL_LEFT_DP * s, titleX + titleWidth + MIN_TITLE_GAP_DP * density)
        val shift = pillLeft - PILL_LEFT_DP * s
        val pitch = TAB_PITCH_DP * s
        return Header(
            backCx = BACK_CX_DP * s,
            titleX = titleX,
            pillLeft = pillLeft,
            pillRight = pillLeft + PILL_WIDTH_DP * s,
            tabsLeft = FIRST_TAB_CX_DP * s + shift - pitch / 2f,
            tabPitch = pitch,
        )
    }

    /**
     * The title "Emoji" as Gboard draws it, for the bundled medium face (Frog Sans Medium at 0.96 x
     * width), whose 'E' is 3 px narrower, 'm' 2 px wider and i/j dots 1.3 px lower and smaller than
     * Gboard's Google Sans Text. Measured on emoji__gboard (light and dark averaged, so the text gamma of
     * each theme cancels) at a 60 px title (20 sp at 3x), from the drawing origin ([TITLE_X_DP]) and
     * baseline, in px at that size (so everything scales with the title's text size):
     *
     * - E is four rectangles (Google Sans' E has square ends): a 6.5 px stem from x 5.12 and three 6.24 px
     *   bars reaching x 32.36 (top, bottom) and 30.49 (middle): ink x 167-194, cap top 1186.
     * - m is the font's m narrowed to [M_SCALE] and emboldened by [M_STROKE] (its stems stay Gboard's
     *   6.4 px while the letter is 43.4 px wide): ink x 202-245.
     * - "oȷı" follows at the font's advance for "Em", unchanged (o, the stems and j's tail match).
     * - The dots are circles of radius [DOT_RADIUS] centred [DOT_Y] above the baseline: top at y 1182.
     *
     * Predicted against Gboard (light/dark): every letter's ink box within 0 px, cap top 1182, ink
     * 1.001 / 0.983 of Gboard's (was 0.964).
     */
    object TitleFit {
        const val SIZE_PX = 60f
        const val STEM_LEFT = 5.12f
        const val STEM_RIGHT = 11.62f
        const val CAP_TOP = -42.95f
        const val BAR_HEIGHT = 6.24f
        const val TOP_BAR_RIGHT = 32.36f
        const val MIDDLE_BAR_TOP = -25.40f
        const val MIDDLE_BAR_RIGHT = 30.49f
        const val BOTTOM_BAR_RIGHT = 32.36f

        /** The m's drawing origin, its width relative to the title's, and the stroke that keeps its stems. */
        const val M_X = 36.90f
        const val M_SCALE = 0.9305f
        const val M_STROKE = 0.548f

        const val J_DOT_X = 131.57f
        const val I_DOT_X = 146.56f
        const val DOT_Y = -42.49f
        const val DOT_RADIUS = 4.37f

        /** The E's rectangles as left, top, right, bottom quadruples (px at [SIZE_PX], baseline at 0). */
        val E_RECTS = floatArrayOf(
            STEM_LEFT, CAP_TOP, STEM_RIGHT, 0f,
            STEM_RIGHT, CAP_TOP, TOP_BAR_RIGHT, CAP_TOP + BAR_HEIGHT,
            STEM_RIGHT, MIDDLE_BAR_TOP, MIDDLE_BAR_RIGHT, MIDDLE_BAR_TOP + BAR_HEIGHT,
            STEM_RIGHT, -BAR_HEIGHT, BOTTOM_BAR_RIGHT, 0f,
        )
    }

    /**
     * Whether a tab circle centred at [cx] with [radius] shows whole in a header scrolled to [scrollX]
     * and [width] wide. Gboard leaves the row where it is while the selected tab does.
     */
    fun tabInView(cx: Float, radius: Float, scrollX: Float, width: Float): Boolean =
        cx - radius >= scrollX && cx + radius <= scrollX + width

    // Bottom bar: ABC · search · emoji · :-) · delete --------------------------------------------------

    const val ABC_CX_DP = 74.5f / 3f
    /**
     * "ABC" in the bundled medium face, fitted to emoji__gboard (both themes): Gboard's letters are
     * narrower and heavier. At [ABC_WIDTH] and emboldened by [ABC_STROKE_EM] (of the text size) its
     * letters land within 1 px of Gboard's (A 31-60, B 64-87, C 91-119; were 29-59 and 91-121) and its
     * ink comes within 1.5% (was 3% light).
     */
    const val ABC_WIDTH = 0.97f
    const val ABC_STROKE_EM = 0.25f / 45f
    /**
     * r18: "ABC" is drawn this many reference px (3 per dp) right of its item's centre; the item, its
     * pill and its touch span stay. r17c emoji: Gboard's A 31-59, B 64-87, C 91-118 light and A 30-59,
     * B 64-87, C 91-119 dark; Frog's A 30-58, B 63-85, C 90-118 in both, so each left edge lands on
     * Gboard's light one and within 1 px of its dark one. Measured on the bundled medium face only:
     * the system Google Sans Text, Gboard's own face, keeps the item's centre ([abcDxPx]).
     */
    const val ABC_DX_PX = 1f

    /** "ABC"'s move right of its item's centre, in reference px: [ABC_DX_PX] in the bundled face, else 0. */
    fun abcDxPx(bundledFace: Boolean): Float = if (bundledFace) ABC_DX_PX else 0f
    /** Delete's centre from the right edge (1001.5 px). */
    const val DELETE_CX_FROM_RIGHT_DP = 78.5f / 3f
    /** Selected tab: Gboard's filled accent stadium, 115 x 108 px, fully rounded. */
    const val SELECTION_WIDTH_DP = 115f / 3f
    const val SELECTION_HEIGHT_DP = 36f

    /**
     * The bar's ':-)', Frog's own vector in px at 480 dpi from the item's centre (x right, y down,
     * the bar's middle), fitted to emoji__gboard r13c's coverage (both themes, x 832-896, y 2168-2234):
     * two dots, a square-ended dash, and a ')' cut from one oval by another, tapering to round ends.
     * About 672 px of full ink (Gboard 671; the 20 sp text it replaces had 588).
     */
    const val EMOTICON_DOT_X = -22.7f
    const val EMOTICON_DOT_TOP_Y = -11.25f
    const val EMOTICON_DOT_BOTTOM_Y = 12.75f
    const val EMOTICON_DOT_RADIUS = 4.7f
    const val EMOTICON_DASH_LEFT = -10.8f
    const val EMOTICON_DASH_TOP = -4.75f
    const val EMOTICON_DASH_RIGHT = 5.85f
    const val EMOTICON_DASH_BOTTOM = 2.25f
    /** The ')': inside the outer oval and outside the inner one, between rays [EMOTICON_PAREN_HALF_ANGLE] up and down. */
    const val EMOTICON_PAREN_OUTER_CX = -5.3f
    const val EMOTICON_PAREN_OUTER_RX = 32.9f
    const val EMOTICON_PAREN_OUTER_RY = 36.9f
    const val EMOTICON_PAREN_INNER_CX = -19f
    const val EMOTICON_PAREN_INNER_RX = 39.05f
    const val EMOTICON_PAREN_INNER_RY = 41.6f
    /** The rays leave from midway between the ovals' centres, this many degrees above and below level. */
    const val EMOTICON_PAREN_HALF_ANGLE = 46.2f
    /** Round ends: discs centred midway across the stroke on each ray. */
    const val EMOTICON_PAREN_END_X = 13.71f
    const val EMOTICON_PAREN_END_Y = 26.97f
    const val EMOTICON_PAREN_END_RADIUS = 2.75f
    /** Where the rays leave from: midway between the ovals' centres, on the item's middle. */
    const val EMOTICON_PAREN_APEX_X = (EMOTICON_PAREN_OUTER_CX + EMOTICON_PAREN_INNER_CX) / 2f
    /** How far along each ray the wedge reaches: well past the ink (x 28 at most). */
    const val EMOTICON_PAREN_WEDGE_REACH = 100f

    /**
     * The ')' wedge's corners as x, y pairs: the apex, then the upper ray's end, then the lower's.
     * [EmojiGlyphs] builds its Path's wedge from these, and [inEmoticonParen] tests against them.
     */
    fun emoticonParenWedge(): FloatArray {
        val a = Math.toRadians(EMOTICON_PAREN_HALF_ANGLE.toDouble())
        val dx = (EMOTICON_PAREN_WEDGE_REACH * Math.cos(a)).toFloat()
        val dy = (EMOTICON_PAREN_WEDGE_REACH * Math.sin(a)).toFloat()
        return floatArrayOf(EMOTICON_PAREN_APEX_X, 0f, EMOTICON_PAREN_APEX_X + dx, -dy, EMOTICON_PAREN_APEX_X + dx, dy)
    }

    /**
     * Whether ([x], [y]), in px from the item's centre, is ink of the ')': the region [EmojiGlyphs]
     * builds with Path ops (outer oval less inner oval, intersected with [emoticonParenWedge], plus
     * the two round ends), so its geometry can be checked on the JVM.
     */
    fun inEmoticonParen(x: Float, y: Float): Boolean {
        fun inOval(cx: Float, rx: Float, ry: Float): Boolean {
            val u = (x - cx) / rx
            val v = y / ry
            return u * u + v * v <= 1f
        }
        val w = emoticonParenWedge()
        // Inside the triangle when on the same side of all three edges.
        fun side(i: Int, j: Int) = (w[j] - w[i]) * (y - w[i + 1]) - (w[j + 1] - w[i + 1]) * (x - w[i])
        val s0 = side(0, 2)
        val s1 = side(2, 4)
        val s2 = side(4, 0)
        val inWedge = (s0 >= 0f && s1 >= 0f && s2 >= 0f) || (s0 <= 0f && s1 <= 0f && s2 <= 0f)
        val body = inWedge &&
            inOval(EMOTICON_PAREN_OUTER_CX, EMOTICON_PAREN_OUTER_RX, EMOTICON_PAREN_OUTER_RY) &&
            !inOval(EMOTICON_PAREN_INNER_CX, EMOTICON_PAREN_INNER_RX, EMOTICON_PAREN_INNER_RY)
        val ex = x - EMOTICON_PAREN_END_X
        val ey = Math.abs(y) - EMOTICON_PAREN_END_Y
        return body || ex * ex + ey * ey <= EMOTICON_PAREN_END_RADIUS * EMOTICON_PAREN_END_RADIUS
    }

    const val BAR_ABC = 0
    const val BAR_SEARCH = 1
    const val BAR_EMOJI = 2
    const val BAR_EMOTICON = 3
    const val BAR_DELETE = 4
    const val BAR_ITEMS = 5

    /**
     * Centres of the bar's five items: ABC and delete where Gboard puts its first and last, the
     * three in between evenly spaced, so the bar reads balanced without Gboard's sticker and GIF tabs.
     */
    fun barCenters(width: Float, density: Float, scale: Float): FloatArray {
        val s = density * scale
        val first = ABC_CX_DP * s
        val last = width - DELETE_CX_FROM_RIGHT_DP * s
        val step = (last - first) / (BAR_ITEMS - 1)
        return FloatArray(BAR_ITEMS) { first + it * step }
    }

    /** Index of the bar item under [x]: each item owns the span up to halfway to its neighbours. */
    fun barItemAt(x: Float, centers: FloatArray): Int {
        for (i in 0 until centers.size - 1) if (x < (centers[i] + centers[i + 1]) / 2f) return i
        return centers.size - 1
    }

    // Grid ---------------------------------------------------------------------------------------------

    /** Header 44 dp, then the grid, then the bar: 134 px at 1080, so the grid ends at y 2133 like Gboard's. */
    const val BAR_HEIGHT_DP = 134f / 3f
    /** A section's label band: 77 px, so labels and rows land where Gboard's do (rows 45 dp below it). */
    const val SECTION_HEIGHT_DP = 77f / 3f
    /**
     * Gboard's rows are a whole 135 px apart at density 3, not 135.67: on emoji__gboard the plain faces'
     * ink tops sit at y 1373, 1508, 1643, 1778, 1913 and 2048 (21 px under each row's top). The odd row
     * that looks 1-4 px off (rolling on the floor, the tongue faces, melting face, hearts) is that
     * glyph centred by its own bounds, not the row (see [EmojiFont.drawInCell]).
     */
    const val ROW_HEIGHT_DP = 45f
    /**
     * Section label: cap tops 25 px below the section top. "SMILEYS AND EMOTIONS" spans x 37-529
     * (493 px) on Gboard; at 0.102 em of tracking Frog's ran 38-540 (503 px). 20 letters put 19
     * tracking steps between the first and last glyph, so 10 px less is 10 / 19 / 36 px = 0.0146 em
     * less; the start moves left by 1 px, half of it from the smaller half-step before the first glyph.
     */
    const val LABEL_X_DP = 36.17f / 3f
    const val LABEL_BASELINE_DP = 17.17f
    /**
     * Was 0.0874 em; r18 took 0.0004 em (0.26 px over the line) off with [LABEL_WORD_SPACING_EM].
     * r20 kept it: r19c ends the line at 530 against Gboard's 529 (centroid x 285.95 against 284.77),
     * but 0.0855 em, which ends at 529 with the centroid 0.44 px right, put N, E and M of the middle
     * words 3 px left (left-edge errors max 3, sum 25 against r18's 2 and 18) and raised the caption
     * band's pixel difference to Gboard's capture from 864 to 1079 (light; 940 to 1148 dark). No
     * tracking, word spacing and start (0.0805-0.0860 em, 0.625-2.4 px, 35.6-36.8 px) ending at 529
     * kept every edge within 2 px or the difference under 989: the 1 px and the centroid are the
     * bundled face's letter widths (the last S 19 px against Gboard's 20, M and O 2 px wider).
     */
    const val LABEL_TRACKING_EM = 0.0870f
    /** The tracking the system Google Sans Text keeps: the pre-r18 value, as r18 measured only the bundled face. */
    const val SYSTEM_LABEL_TRACKING_EM = 0.0874f
    /**
     * r18 (C42): extra room at each space of a section label, 0.625 px at 36 px (Paint.wordSpacing).
     * Gboard's word gaps are wider than the bundled face's: on r17c emoji (both themes) "SMILEYS AND
     * EMOTIONS" has its glyphs' left edges at S37 M65 I99 L113 E136 Y159 S184 | A221 N252 D281 | E324
     * M348 O382 T411 I438 O450 N483 S510 (ending at 529) on Gboard and S37 M63 I99 L113 E136 Y158
     * S183 | A219 N249 D279 | E320 M345 O380 T411 I437 O449 N483 S511 on Frog (errors 0 -2 0 0 0 -1
     * -1 | -2 -3 -2 | -4 -3 -2 0 -1 -1 0 +1: max 4, sum 23). The letters' advances are the face's.
     * The brief's 0.75 px a space with the tracking unchanged rendered (Robolectric, sdk 35, the
     * device's pixels exactly at r17c) to a last S at 513, 3 px off: a sweep of word against letter
     * spacing finds max 2 only on a thin diagonal, whose middle at 0.625 px is 0.0004 em less
     * tracking. Rendered, both themes: S37 M63 I99 L113 E136 Y158 S183 | A219 N250 D280 | E322 M346
     * O381 T412 I438 O450 N484 S512, ending at 530 (errors 0 -2 0 0 0 -1 -1 | -2 -2 -1 | -2 -2 -1 +1
     * 0 0 +1 +2: max 2, sum 18). Every r17c measurement is of the bundled medium face; the system
     * Google Sans Text, the face Gboard itself draws with, keeps its own word gaps ([labelWordSpacingEm]).
     */
    const val LABEL_WORD_SPACING_EM = 0.625f / 36f

    /** The section label's tracking: [LABEL_TRACKING_EM] in the bundled face, [SYSTEM_LABEL_TRACKING_EM] in the system one. */
    fun labelTrackingEm(bundledFace: Boolean): Float = if (bundledFace) LABEL_TRACKING_EM else SYSTEM_LABEL_TRACKING_EM

    /** The section label's extra room per space, in em: [LABEL_WORD_SPACING_EM] in the bundled face, else none. */
    fun labelWordSpacingEm(bundledFace: Boolean): Float = if (bundledFace) LABEL_WORD_SPACING_EM else 0f
    /** Emoji sit 1 px lower than their row's centre by font metrics, as Gboard's do (21 px under a 135 px row's top). */
    const val EMOJI_DROP_DP = 1f / 3f

    /**
     * How much larger than its layout size ([emojiTextSize]) the grid, the search results and the
     * skin-tone popup draw an emoji's raster ([glyphDrawSize]), to Gboard's. The layout size is
     * fitted so 😀's getTextBounds is 32 dp tall: 89.72 px at 3 px per dp (EmojiMetricsDump, sdk 36),
     * while Gboard draws its emoji at 30 dp, 90 px, so r20c measured every glyph's radius (second
     * moment of the ink) 0.9967 of Gboard's over 55 grid glyphs, 0.9971 in the 'cat' search results
     * and 0.9970 in the skin-tone popup, light and dark alike (89.72 / 90 = 0.9969), with a 1 px
     * outline ring round each glyph in the diff. 1 / 0.9968 = 1.0032. Only the raster grows, about
     * the glyph's pen origin: that same 0.32 % moves its ink centre 55.9 px x 0.0032 = 0.18 px right
     * and 0.10 px up, which is r20c's dx -0.17 px and dy +0.07 px, so no separate x offset is needed
     * (one could not draw anyway: glyphs land on whole-pixel origins). Registering placements
     * ([EmojiFont.registerSize]), the baseline and the pen stay at the layout size: the system font
     * lays text out at its whole-pixel size, so 89.72 x 1.0032 = 90.007 would make the advance 112 px
     * instead of 111, move the pen of every other grid column 1 px left and take the search's second
     * row 1 px down. Only the bounds the drops and clip boxes come from are taken at the raster's size
     * ([placementSize]), as Gboard takes them. The strip's emoji suggestion has a size of its own and
     * does not use it.
     */
    const val GLYPH_SIZE_FACTOR = 1.0032f

    /**
     * The text size [EmojiFont] reads a glyph's bounds at for its drop ([cellDrop]) and its clip box
     * ([EmojiFont.cellClipHalfWidth]) when it is laid out at [layoutSize]: the raster's,
     * [glyphDrawSize], 90.007 px at density 3, which the system font measures at its whole 90 px,
     * Gboard's 30 dp. r22: Gboard centres and clips the glyphs it draws at 90 px by their bounds at
     * 90 px. At the layout size's whole 89 px three edges were a pixel off Gboard's (r20c and r21c,
     * both themes): the crying cat (search 'cat', bounds -76..14 at 89 px, -76..15 at 90 px) sat 1 px
     * low, the deaf person's cut right edge ended at x 117 instead of 118 and the person raising
     * hand's cut left edge started at x 144 instead of 143 (skin_tone). Taken at 90 px all three land
     * on Gboard's pixel and no other glyph of the 124 those captures show moves: across the catalog
     * 85 of 3677 glyphs change their drop by a pixel, in tabs no capture covers yet.
     */
    fun placementSize(layoutSize: Float): Float = glyphDrawSize(layoutSize)

    /**
     * How many whole pixels down a glyph whose bounds at [placementSize] run from [top] to [bottom]
     * (relative to its baseline) is drawn so it is centred as Gboard centres it, relative to 😀's
     * [refTop] to [refBottom] at that size: each glyph's centre is its top plus half its height,
     * rounded up. 0 for empty bounds. Of the four ways to read the bounds (89 or 90 px, half the
     * height rounded down or up), only 90 px rounded up puts all 124 glyphs of the emoji, 'cat'
     * search and skin_tone captures on Gboard's pixel: 89 px rounded down (the rule before r22) left
     * the crying cat 1 px low, 90 px rounded down moves 31 of them and 89 px rounded up 43.
     */
    fun cellDrop(refTop: Int, refBottom: Int, top: Int, bottom: Int): Int =
        if (bottom <= top || refBottom <= refTop) 0
        else (refTop + (refBottom - refTop + 1) / 2) - (top + (bottom - top + 1) / 2)

    /**
     * The text size at which the system emoji font lays out an emoji [glyphPx] tall, given the
     * height [boundsAt100] (px) of 😀's getTextBounds at text size 100. A height outside 60-160 px
     * (no emoji font, a failed measure) falls back to Noto Color Emoji's 1.17 em. The raster is drawn
     * at [glyphDrawSize] of it.
     */
    fun emojiTextSize(glyphPx: Float, boundsAt100: Int): Float =
        if (boundsAt100 in 60..160) glyphPx * 100f / boundsAt100 else glyphPx / 1.17f

    /** The text size an emoji laid out at [layoutSize] ([emojiTextSize]) is rasterised at: Gboard's ([GLYPH_SIZE_FACTOR]). */
    fun glyphDrawSize(layoutSize: Float): Float = layoutSize * GLYPH_SIZE_FACTOR

    /**
     * The pen x of an emoji centred on [cx] whose advance at its layout size is [advance]
     * (measureText): where Paint.Align.CENTER puts it, so drawing it left-aligned there at
     * [glyphDrawSize] keeps it on the same whole pixel.
     */
    fun glyphPenX(cx: Float, advance: Float): Float = cx - advance / 2f

    /** Top of row [row] of a section whose label band starts at [sectionTop] (px). */
    fun rowTop(sectionTop: Float, row: Int, density: Float): Float =
        sectionTop + (SECTION_HEIGHT_DP + row * ROW_HEIGHT_DP) * density

    /**
     * The corner mark of an emoji with skin tones or genders: a right triangle with 12.5 px legs at
     * density 3, its right edge 56.4 px right of the cell's centre and its bottom 66.25 px under the
     * row's centre (1.25 px above the row's bottom), in Material's outline tone. Measured on
     * skin_tone__gboard: edges at x 129.75 / 246.75 / 362.75 for the first three columns and y 1485.75
     * for the row from 1352, in both themes.
     */
    const val MARK_SIZE_DP = 12.5f / 3f
    const val MARK_RIGHT_DP = 56.42f / 3f
    const val MARK_BOTTOM_DP = 66.25f / 3f

    /** The mark's right edge for a cell centred at [cx], and its bottom for a row centred at [cy] (px). */
    fun markRight(cx: Float, density: Float) = cx + MARK_RIGHT_DP * density
    fun markBottom(cy: Float, density: Float) = cy + MARK_BOTTOM_DP * density

    // Skin tone and gender popup ---------------------------------------------------------------------------

    /**
     * Gboard's popup over a long-pressed emoji: 14 dp of padding round cells the size of a grid cell (116 x
     * 135 px), 2 dp from the screen edges, its bottom on the cell's top. At 1080 px a cell in the top row
     * gives (6, 863)-(786, 1352): 489 px tall, rising 280 px above the panel into the 288 px headroom band.
     */
    const val POPUP_PAD_DP = 14f
    const val POPUP_MARGIN_DP = 2f
    const val POPUP_RADIUS_DP = 36f
    /** The pressed cell (in the grid and the popup): a rounded rect the size of the cell. */
    const val PRESSED_RADIUS_DP = 11.5f

    /**
     * The grid's pressed tile's left and right edges for a cell from [cellLeft] to [cellRight] (px):
     * whole pixels, cut down as a view's bounds are, and drawn without antialiasing. r21c skin_tone
     * (both themes): Gboard's held column-0 tile fills x 15-130 and y 1352-1486 with hard edges, its
     * top-right arc ending at x 116, 120, 124, 126 and 129 on rows y 1358, 1362, 1366, 1370 and 1376;
     * Frog's antialiased tile on the cell's own 15-131.67 px showed a partial pixel at x 131 and one
     * more along the arcs (x 121 at y 1362: tone 203 where Gboard has its background, 249). Sampled
     * at pixel centres, the [PRESSED_RADIUS_DP] tile with its right edge at 131 matches Gboard's four
     * corners but for 20 single arc pixels, at 131.67 it misses 62. The rows are whole pixels already
     * (135 px). Only column 0 was measured; the other columns are taken to cut their edges the same way.
     * The edges come from the column index, [padX] + [col] x [cellW], not from a cell centre plus or
     * minus half a cell: that sum carries float error (column 0's left is 14.999996 at 1080 px), and
     * cutting it down would start the tile a pixel early. [EDGE_SNAP] absorbs that error.
     */
    fun pressedTileLeft(padX: Float, cellW: Float, col: Int): Float = floor(padX + col * cellW + EDGE_SNAP)
    fun pressedTileRight(padX: Float, cellW: Float, col: Int): Float = pressedTileLeft(padX, cellW, col + 1)
    /** Float error a whole-pixel cell edge may carry ([pressedTileLeft]); far below a pixel's fraction that matters. */
    private const val EDGE_SNAP = 0.01f
    /** The pressed cell's tone: Gboard's state layer, a quarter of the ink over the surface. */
    const val PRESSED_INK = 0.25f
    /**
     * The popup's emoji are drawn this far right of their cells' centres. Gboard's 🙇 forms sit on the
     * centres (ink centres x 106, 222, ... 686 on skin_tone__gboard, every row, both themes); the
     * bundled glyphs centred by their advance landed 1 px right (107, 223, ... 687). The cells, their
     * 116 px pitch and the popup's size stay as they are.
     */
    const val POPUP_GLYPH_DX_DP = -1f / 3f

    /** Popup cells are a whole number of pixels wide: 116 px at 1080 for the grid's 116.7 px cells. */
    fun popupCellWidth(gridCellW: Float): Float = floor(gridCellW)

    /** Where the popup goes and how big its cells are; [scale] < 1 when it had to shrink to fit. */
    class PopupBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val cellW: Float,
        val cellH: Float,
        val pad: Float,
        val scale: Float,
    ) {
        /** Centre of cell ([row], [col]) for a row of [rowSize] cells in a popup [cols] wide (short rows are centred). */
        fun cellCenterX(col: Int, rowSize: Int, cols: Int) = left + pad + (cols - rowSize) * cellW / 2f + (col + 0.5f) * cellW
        fun cellCenterY(row: Int) = top + pad + (row + 0.5f) * cellH
    }

    /**
     * The popup for a cell centred at [anchorCx] whose top is [anchorTop]: [rows] x [cols] cells of
     * [cellW] x [cellH] with [pad] round them, above the cell and centred on it, kept [margin] inside
     * [width] and within [minTop]..[maxBottom] (the window). Nothing is preselected, so it covers the
     * cell only when there is no room above it; one too big for the window shrinks.
     */
    fun variantPopup(
        anchorCx: Float,
        anchorTop: Float,
        rows: Int,
        cols: Int,
        cellW: Float,
        cellH: Float,
        pad: Float,
        margin: Float,
        width: Float,
        minTop: Float,
        maxBottom: Float,
    ): PopupBox {
        val r = rows.coerceAtLeast(1)
        val c = cols.coerceAtLeast(1)
        val fitW = (width - 2f * margin - 2f * pad) / (c * cellW)
        val fitH = (maxBottom - minTop - 2f * pad) / (r * cellH)
        val scale = minOf(1f, fitW, fitH).coerceAtLeast(0.1f)
        val cw = cellW * scale
        val ch = cellH * scale
        val w = c * cw + 2f * pad
        val h = r * ch + 2f * pad
        val left = (anchorCx - w / 2f).coerceIn(margin, max(margin, width - margin - w))
        val top = (anchorTop - h).coerceIn(minTop, max(minTop, maxBottom - h))
        return PopupBox(left, top, left + w, top + h, cw, ch, pad, scale)
    }

    // Scroll thumb ------------------------------------------------------------------------------------

    /**
     * Gboard's thumb is on screen 1.2 s after the panel opens (emoji__gboard, every round) but gone
     * from skin_tone__gboard, taken 2 s after a tab jump: it shows on opening, then fades like any
     * Android scroll bar. Frog holds it this long after opening, then lets the platform fade it.
     * Tab jumps do not wake it; a scroll by the finger does, with the platform's own delay.
     */
    const val OPEN_THUMB_MS = 1700L

    /** The thumb's width at the grid's right edge (x 1068-1079 on both keyboards' r23c captures). */
    const val THUMB_WIDTH_DP = 4f

    /**
     * Its shortest length. The platform's ScrollBarDrawable floors the length at twice the width
     * anyway; this is the drawable's intrinsic height, kept equal to that floor.
     */
    const val THUMB_MIN_LENGTH_DP = 8f

    /** Thumb colours measured on Gboard's r23c emoji captures: 149,149,149 light, 104,105,107 dark. */
    const val THUMB_LIGHT = 0xFF959595.toInt()
    const val THUMB_DARK = 0xFF68696B.toInt()

    fun thumbColor(dark: Boolean): Int = if (dark) THUMB_DARK else THUMB_LIGHT

    /**
     * Rows the thumb leaves empty at the top of the bounds the scroll bar gives it. On the r23c
     * captures both grids start at y 1275 and both thumbs end at y 1301, but Gboard's thumb starts
     * at y 1276, one pixel below the grid's top, where the platform's thumb (no inset) started at
     * 1275. One device pixel at 480 dpi, so a third of the density, never less than a pixel.
     * Only the top moves: the bottom, the width and the colours stay.
     */
    fun thumbTopInsetPx(density: Float): Int = max(1, (density / 3f).roundToInt())

    /**
     * The rows the thumb paints, [top] inclusive to [bottom] exclusive, for the bounds
     * [boundsTop]..[boundsBottom] (exclusive) that the scroll bar gives it at [density]: the
     * inset trims the top, the bottom edge is the platform's.
     */
    fun thumbPaintedRows(boundsTop: Int, boundsBottom: Int, density: Float): IntRange {
        val top = minOf(boundsTop + thumbTopInsetPx(density), boundsBottom)
        return top until boundsBottom
    }

    /** How long to keep the thumb up when the platform asks for [requested] ms, [sinceOpen] ms after opening. */
    fun thumbDelay(requested: Int, sinceOpen: Long): Int {
        val hold = OPEN_THUMB_MS - sinceOpen
        return if (sinceOpen >= 0 && hold > requested) hold.toInt() else requested
    }

    /**
     * Decides which of the grid scroll view's thumb wake-ups to honour. A tab jump wakes the thumb
     * twice: `scrollTo` does at once, and the zero-velocity fling that stops a running one does on the
     * next frame, when `ScrollView.computeScroll` sees the scroller still running. So a jump stays
     * quiet from [jumpStarted] until the first [scrollComputed] after [jumpEnded] (or a touch, which
     * aborts that fling before it is computed). Opening ([opened]) always shows the thumb and holds it
     * for [OPEN_THUMB_MS]; any other wake-up (the finger) gets the platform's delay.
     */
    class ThumbGate {
        private var openedAt = -1L
        private var quiet = false
        private var settling = false

        /** The panel opened at [now]: show the thumb (even mid-jump) for this many ms. */
        fun opened(now: Long): Int {
            openedAt = now
            return OPEN_THUMB_MS.toInt()
        }

        fun jumpStarted() {
            quiet = true
            settling = false
        }

        /** The jump's own calls are done; its fling still wakes the thumb on the next computeScroll. */
        fun jumpEnded() {
            if (quiet) settling = true
        }

        /** After `ScrollView.computeScroll`: the jump's fling has been computed and has finished. */
        fun scrollComputed() {
            if (settling) {
                settling = false
                quiet = false
            }
        }

        /** A finger went down on the grid: it aborts any pending fling, so stop swallowing wake-ups. */
        fun touched() {
            settling = false
            quiet = false
        }

        /** The delay to show the thumb for a platform wake-up asking [requested] ms, or -1 to ignore it. */
        fun delayFor(requested: Int, now: Long): Int =
            if (quiet) -1 else thumbDelay(requested, if (openedAt < 0) -1L else now - openedAt)
    }

    // Opening tab --------------------------------------------------------------------------------------

    const val TAB_RECENT = 0
    const val TAB_SMILEYS = 1

    /** Where the panel opens: the header [tab] to highlight and the grid [section] to scroll to (-1: none). */
    class Opening(val tab: Int, val section: Int)

    /**
     * Gboard opens on Recently used when there is something in it, else on the first category
     * (Smileys). [sectionTabs] and [sectionSizes] describe the grid's sections in order; a section
     * with nothing in it is never opened on. An empty grid (catalog still loading) highlights Smileys.
     */
    fun opening(sectionTabs: IntArray, sectionSizes: IntArray): Opening {
        val n = minOf(sectionTabs.size, sectionSizes.size)
        for (i in 0 until n) if (sectionTabs[i] == TAB_RECENT && sectionSizes[i] > 0) return Opening(TAB_RECENT, i)
        for (i in 0 until n) if (sectionTabs[i] != TAB_RECENT && sectionSizes[i] > 0) return Opening(sectionTabs[i], i)
        return Opening(TAB_SMILEYS, -1)
    }
}

/**
 * Gboard's emoji search, measured on its captures (1080 px wide, density 3, the window from y 912):
 * above the letters and the suggestion strip, a header (← in a 34 dp circle and "Search emoji") and a
 * card 8 dp in from the sides holding two rows of results that scroll sideways, a divider and the
 * search field. Everything is in dp from the top of the search area, which ends at the keyboard's top.
 */
object EmojiSearchLayout {
    /** Header 54 dp + card 143 dp + 4 dp to the keyboard (y 912 to 1515 at 1080 px). */
    const val HEIGHT_DP = 201f
    const val HEADER_DP = 54f
    const val BACK_CX_DP = 25f
    const val BACK_RADIUS_DP = 17f
    /** "Search emoji": its S from x 158, its baseline 101.5 px below the top. */
    const val TITLE_X_DP = 52f
    /**
     * The bundled medium face sets the title's words differently from Gboard's (r11 emoji_search, both
     * themes: ink 158-518 against 158-515), so it is drawn as "Search" [TITLE_SEARCH_DX_DP] right of
     * [TITLE_X_DP], then "emoji" glyph by glyph ([TITLE_EMOJI], [TITLE_EMOJI_DX_PX]). Letter spacing
     * or a narrower scale would spread the error over every letter. The system face keeps Gboard's
     * own spacing and draws one run.
     */
    const val TITLE_SEARCH_DX_DP = 1f / 3f
    /** The title's first word, its S drawn on its own ([TITLE_S_WIDEN]) in the bundled face. */
    const val TITLE_SEARCH = "Search"
    /**
     * r20: the bundled medium face's S is narrower and lighter than Gboard's (r19c emoji_search, both
     * themes: 159-189 against 158-189, ink 502 against 523), which alone held the title's centroid about
     * 0.7 px right. It is drawn this much wider about its right ink edge and stroked [TITLE_S_STROKE_PX]
     * (reference px). Rendered: S 158-189 with ink 521 against 523, the title 158-514 against 158-515,
     * every left edge within 1 px, the centroid 0.20 / 0.19 px (light / dark) left of Gboard's to
     * y 1011 (was 1.36 / 1.28 right). [TITLE_SEARCH_DX_DP] 0 instead reached 158 but left e and a 2 px
     * off and the centroid 0.8 px right.
     */
    const val TITLE_S_WIDEN = 1.045f
    const val TITLE_S_STROKE_PX = 0.15f
    /** The title's second word, drawn glyph by glyph in the bundled face. */
    const val TITLE_EMOJI = "emoji"
    /**
     * r18: each glyph of [TITLE_EMOJI] moved this many reference px (3 per dp) from its place in a
     * plain run after "Search " (C26a). r17c emoji_search (both themes) has Gboard's left ink edges
     * at e369 m405 o455 j492 i507 (its h ends at 347: a 21 px word gap, "emoji" 147 px wide) and
     * Frog's, the word drawn whole 2 px left of the run, at e366 m403 o456 j494 i510 (a 17 px gap,
     * 152 px wide). Frog's m is wider than Gboard's (a letterform), so no single letter spacing fits
     * (-1.2 px a glyph leaves o, j and i 1-2 px off); each glyph takes its own move and lands on
     * Gboard's edge. "Search" stays (S159 e194 a229 r265 c286 h321, h ending at 348: a 20 px gap).
     */
    val TITLE_EMOJI_DX_PX = floatArrayOf(1f, 0f, -3f, -4f, -5f)
    /** Gboard's caps 969-1014 and x-height from 980 on emoji_search__gboard; at 101.5 px Frog's sat 1-2 px low. */
    const val TITLE_BASELINE_DP = 100.5f / 3f
    /** The system Google Sans Text Medium keeps its baseline at 101.5 px. */
    const val TITLE_BASELINE_SYSTEM_DP = 101.5f / 3f

    /** The title's baseline: the fitted [TITLE_BASELINE_DP] only when the bundled medium face draws it. */
    fun titleBaselineDp(bundled: Boolean): Float = if (bundled) TITLE_BASELINE_DP else TITLE_BASELINE_SYSTEM_DP

    const val CARD_MARGIN_DP = 8f
    const val CARD_TOP_DP = HEADER_DP
    const val CARD_RADIUS_DP = 16f
    const val RESULT_ROWS = 2
    const val RESULT_ROW_DP = 53f
    /**
     * Result columns: 137 px apart from the card's left edge (7.5 of them show, hinting at the scroll).
     * Measured on both captures: ink centres at x 92.5, 229, 366.5, 503, 640.5, 776 and 914.5, so
     * (914.5 - 92.5) / 6 = 137.0, not 137.5.
     */
    const val RESULT_PITCH_DP = 137f / 3f
    /**
     * Result rows are not on the 159 px grid of [RESULT_ROW_DP] that the card leaves them. The first
     * row's centre is 80.25 px below the card's top (the yarn ball half a pixel under a 159 px grid's
     * 79.5), and the next rows follow [RESULT_ROW_STEP_DP] apart: Gboard's second-row cat faces are
     * inked at 1267-1357 on both captures, 1 px under 160.5 px rows' 1268-1358 and 2 px over 159 px
     * rows' 1265-1355. Centres at 80.25 and 239.75 px fit both rows within half a pixel. r20: r19c
     * has both keyboards' second-row tops at 1267 and every cell's ink centroid 0.05-0.13 px under
     * Gboard's in both rows, so the step stays.
     */
    const val RESULT_ROW1_CENTER_DP = 80.25f / 3f
    /** Distance between result row centres; see [RESULT_ROW1_CENTER_DP]. */
    const val RESULT_ROW_STEP_DP = 159.5f / 3f
    /**
     * Gboard centres the column its strip's end edge cuts on that edge, so exactly half of it peeks
     * out: at 360 dp the eighth column's crying cat and caterpillar start 4-5 px right of a plain
     * 137 px step (x 1006 and 1013 against 1001 and 1009), while the first seven keep the step. The
     * columns from the cut one on move right by that gap, which never exceeds this.
     */
    const val MAX_PEEK_GAP_DP = 2f
    const val RESULTS_DP = RESULT_ROWS * RESULT_ROW_DP
    const val DIVIDER_DP = 1f
    const val FIELD_DP = 36f
    const val CARD_HEIGHT_DP = RESULTS_DP + DIVIDER_DP + FIELD_DP

    /** Field row, from the card's left edge: the magnifier's centre, the query's text origin; the clear button from the right. */
    const val MAGNIFIER_CX_DP = 62f / 3f
    const val QUERY_X_DP = 40f
    /** The query's baseline below the field's centre: Gboard's 'cat' ink ends on y 1465, 1 px above 17 px. */
    const val QUERY_BASELINE_DP = 16f / 3f
    /** The system Google Sans Text keeps its baseline 17 px under the field's centre. */
    const val QUERY_BASELINE_SYSTEM_DP = 17f / 3f

    /** The query's baseline: the fitted [QUERY_BASELINE_DP] only when the bundled regular face draws it. */
    fun queryBaselineDp(bundled: Boolean): Float = if (bundled) QUERY_BASELINE_DP else QUERY_BASELINE_SYSTEM_DP
    /**
     * The query in the bundled regular face is this much wider: Gboard's 'cat' is c 146-169, a 172-193,
     * t from 195 on emoji_search__gboard, the bundled face's 146-167, 170-190, 193 at 16 sp. At 1.03 it
     * lands within 1 px per letter (146-168, 171-192, 196; mean error over the word 22.8 -> 10.7).
     */
    const val QUERY_WIDTH = 1.03f
    /**
     * With the bundled face [QUERY_WIDTH] wide, the caret steps back this far into the text's end:
     * Gboard's face starts its letters further from the text origin, so its caret (at the end of its
     * advance) covers the t's crossbar, at x 210 for 'cat' in both themes.
     */
    const val CARET_TUCK_DP = 2f / 3f
    const val CARET_WIDTH_DP = 2f

    /**
     * The caret's left edge for a query whose text starts at [textX] and advances [advance] px: where
     * the text ends, less [tuck], on a whole pixel. Gboard's 'cat' starts at x 145 and its caret covers
     * x 210-215 (both themes). An empty query has its caret on [textX].
     */
    fun caretX(textX: Float, advance: Float, tuck: Float = 0f): Float =
        if (advance <= 0f) floor(textX) else floor(textX + advance - tuck)
    const val CARET_HEIGHT_DP = 70f / 3f
    const val CLEAR_CX_FROM_RIGHT_DP = 19f
    const val CLEAR_RADIUS_DP = 23f / 3f

    /** Room between the card and the keyboard's top. */
    const val BOTTOM_GAP_DP = HEIGHT_DP - HEADER_DP - CARD_HEIGHT_DP

    /**
     * The docked scrim over the app (43% black): the window's whole width from its top edge down to
     * the search's top, as left, top, right, bottom in [out]. While the search shows the window lies
     * under the status bar ([SearchWindowCover]), so its top is the screen's and the bar dims too
     * (emoji_search__gboard: (540,60) is (137,136,140) light, (15,15,19) dark, as the app bar below).
     */
    fun dockedScrim(width: Int, searchTop: Int, out: FloatArray) {
        out[0] = 0f
        out[1] = 0f
        out[2] = width.toFloat()
        out[3] = searchTop.coerceAtLeast(0).toFloat()
    }

    /**
     * Docked, the room the search gets: from the status bar's bottom ([statusBottom], in the window;
     * 0 when the window stops below the bar) down to the keyboard's top at [panelTop]. The scrim
     * still covers the bar ([dockedScrim]); the search itself never goes under it, where the status
     * bar's window would take the back arrow's taps and hide the title.
     */
    fun dockedRoom(panelTop: Int, statusBottom: Int): Int =
        (panelTop - statusBottom.coerceAtLeast(0)).coerceAtLeast(0)

    /** Docked, the search's top: on the keyboard's top edge, but never above the status bar's bottom. */
    fun dockedTop(panelTop: Int, searchHeight: Int, statusBottom: Int): Int =
        (panelTop - searchHeight).coerceAtLeast(statusBottom.coerceIn(0, panelTop.coerceAtLeast(0)))

    /** Without the header, the card's top below the search area's top. */
    const val COMPACT_TOP_DP = 4f

    /**
     * How much of the search fits above the keyboard: all of it, the card alone (the back arrow then
     * takes the magnifier's place in the field), or the card with one row of results. A landscape
     * phone or a floating keyboard high on the screen has less room than the 201 dp of [FULL].
     */
    enum class Fit(val header: Boolean, val rows: Int) {
        FULL(true, RESULT_ROWS),
        CARD(false, RESULT_ROWS),
        ROW(false, 1),
    }

    fun heightDp(fit: Fit): Float =
        if (fit.header) HEIGHT_DP else COMPACT_TOP_DP + cardHeightDp(fit.rows) + BOTTOM_GAP_DP

    /** The fullest search that fits in [roomPx] above the keyboard; [Fit.ROW] when nothing does. */
    fun fit(roomPx: Int, density: Float): Fit =
        Fit.entries.firstOrNull { Math.round(heightDp(it) * density) <= roomPx } ?: Fit.ROW

    fun resultsDp(rows: Int) = rows * RESULT_ROW_DP
    fun cardHeightDp(rows: Int) = resultsDp(rows) + DIVIDER_DP + FIELD_DP

    fun cardLeft(density: Float) = CARD_MARGIN_DP * density
    fun cardRight(width: Float, density: Float) = width - CARD_MARGIN_DP * density
    fun cardTop(density: Float, fit: Fit = Fit.FULL) = (if (fit.header) CARD_TOP_DP else COMPACT_TOP_DP) * density
    fun cardBottom(density: Float, fit: Fit = Fit.FULL) = cardTop(density, fit) + cardHeightDp(fit.rows) * density
    fun dividerTop(density: Float, fit: Fit = Fit.FULL) = cardTop(density, fit) + resultsDp(fit.rows) * density
    fun fieldCenterY(density: Float, fit: Fit = Fit.FULL) =
        cardTop(density, fit) + (resultsDp(fit.rows) + DIVIDER_DP + FIELD_DP / 2f) * density

    /** Results fill columns top to bottom, like a sideways grid of [rows]: result [index] is in this column... */
    fun resultColumn(index: Int, rows: Int = RESULT_ROWS) = index / rows

    /** ...and this row. */
    fun resultRow(index: Int, rows: Int = RESULT_ROWS) = index % rows

    fun columns(count: Int, rows: Int = RESULT_ROWS) = (count + rows - 1) / rows

    /**
     * The strip's columns for a strip [stripWidth] px wide: [RESULT_PITCH_DP] apart, and from the
     * column the strip's end edge cuts ([peekColumn]) on, [peekGap] px further right so that column is
     * centred on the edge ([MAX_PEEK_GAP_DP] at most). A strip not measured yet (0) has no gap.
     */
    class Columns(density: Float, stripWidth: Int) {
        val pitch = RESULT_PITCH_DP * density
        val peekColumn: Int
        val peekGap: Float

        init {
            val shown = if (stripWidth > 0) stripWidth / pitch else 0f
            val cut = kotlin.math.floor(shown).toInt()
            val gap = (shown - cut - 0.5f) * pitch
            peekColumn = if (stripWidth > 0 && gap > 0f) cut else Int.MAX_VALUE
            peekGap = if (peekColumn == Int.MAX_VALUE) 0f else minOf(gap, MAX_PEEK_GAP_DP * density)
        }

        /** Left edge of column [col]. */
        fun left(col: Int) = col * pitch + if (col >= peekColumn) peekGap else 0f
        fun centerX(col: Int) = left(col) + pitch / 2f

        /** Width of [count] columns. */
        fun width(count: Int) = if (count <= 0) 0f else left(count - 1) + pitch

        /** The column under [x] (the gap belongs to the column before it), or -1 left of the strip. */
        fun columnAt(x: Float): Int {
            if (x < 0f) return -1
            val plain = (x / pitch).toInt()
            if (plain < peekColumn) return plain
            return maxOf(peekColumn - 1, ((x - peekGap) / pitch).toInt())
        }

        companion object {
            /** No peek gap: every column [RESULT_PITCH_DP] apart. */
            fun plain(density: Float) = Columns(density, 0)
        }
    }

    /** Centre of result [index] in the results strip (x from the card's left edge, y from the card's top). */
    fun resultCenterX(index: Int, density: Float, rows: Int = RESULT_ROWS, columns: Columns = Columns.plain(density)) =
        columns.centerX(resultColumn(index, rows))
    fun resultCenterY(index: Int, density: Float, rows: Int = RESULT_ROWS) =
        (RESULT_ROW1_CENTER_DP + resultRow(index, rows) * RESULT_ROW_STEP_DP) * density

    /**
     * Where row [row]'s band starts, in dp from the strip's top: the first at 0, the next ones halfway
     * between two row centres (160 px at density 3), and [rows] at the results' end ([resultsDp]), so
     * the bands are contiguous and the last never runs past the strip into the divider.
     */
    private fun rowEdgeDp(row: Int, rows: Int): Float = when {
        row <= 0 -> 0f
        row >= rows -> resultsDp(rows)
        else -> RESULT_ROW1_CENTER_DP + (row - 0.5f) * RESULT_ROW_STEP_DP
    }

    /**
     * Top and bottom of result [index]'s row band: the rows [resultAt] hit-tests, so a pressed highlight
     * covers exactly what a tap there picks. At density 3 the bands are 0-160 and 160-318 px.
     */
    fun resultTop(index: Int, density: Float, rows: Int = RESULT_ROWS) =
        rowEdgeDp(resultRow(index, rows), rows) * density
    fun resultBottom(index: Int, density: Float, rows: Int = RESULT_ROWS) =
        rowEdgeDp(resultRow(index, rows) + 1, rows) * density

    /** Width of the scrolling strip for [count] results. */
    fun contentWidth(count: Int, density: Float, rows: Int = RESULT_ROWS, columns: Columns = Columns.plain(density)) =
        columns.width(columns(count, rows))

    /** Result columns a strip [stripWidth] px wide shows, a partly shown one included (8 at 360 dp). */
    fun visibleColumns(stripWidth: Int, density: Float): Int =
        max(1, kotlin.math.ceil(stripWidth / (RESULT_PITCH_DP * density) - 0.01f).toInt())

    /** The result under ([x], [y]) in the strip's coordinates, or -1. */
    fun resultAt(x: Float, y: Float, count: Int, density: Float, rows: Int = RESULT_ROWS, columns: Columns = Columns.plain(density)): Int {
        if (x < 0f || y < 0f || y >= resultsDp(rows) * density) return -1
        val col = columns.columnAt(x)
        // Compared in px against the same products [resultTop] gives, so a band edge belongs to one row.
        var row = 0
        while (row < rows - 1 && y >= rowEdgeDp(row + 1, rows) * density) row++
        val i = col * rows + row
        return if (i < count) i else -1
    }
}
