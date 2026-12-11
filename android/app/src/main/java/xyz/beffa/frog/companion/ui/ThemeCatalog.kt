package xyz.beffa.frog.companion.ui

import xyz.beffa.frog.companion.keyboard.KeyboardPalettes
import xyz.beffa.frog.companion.keyboard.KeyboardThemeStyle
import xyz.beffa.frog.companion.keyboard.MyTheme

/**
 * What the Theme page shows: the cards in order, the colours of each card's thumbnail, and the card
 * geometry. Plain Kotlin, so the order, the stored ids and every colour are unit-tested.
 *
 * A card stores its [KeyboardThemeStyle.id] in `KeyboardPrefs.themeStyle`; the keyboard picks the new
 * theme up on its next start ([xyz.beffa.frog.companion.keyboard.FrogKeyboardService] compares its
 * appearance key).
 */
object ThemeCatalog {
    enum class Section(val title: String) { MINE("My themes"), DEFAULT("Default"), COLORS("Colors") }

    /**
     * A thumbnail's colours: the keyboard background, a key, the enter key and the space bar ([bar],
     * the key colour unless the card says otherwise).
     */
    data class Swatch(val background: Int, val key: Int, val enter: Int, val bar: Int = key)

    data class Card(
        val style: KeyboardThemeStyle,
        val section: Section,
        /** Shown under Default cards; Colors and My themes cards have none, like Gboard's. */
        val label: String?,
        val light: Swatch,
        val dark: Swatch,
    ) {
        /** The value stored in the theme preference. */
        val id: String get() = style.id

        /** System Auto's thumbnail is split down the middle: light on the left, dark on the right. */
        val split: Boolean get() = style == KeyboardThemeStyle.SYSTEM

        /**
         * The thumbnail on a light or dark page; themes with one look ignore [darkPage], and a [split]
         * card's left half is [light] on both pages (its right half is [dark]).
         */
        fun swatch(darkPage: Boolean): Swatch = if (!split && (style.fixedDark ?: darkPage)) dark else light
    }

    /** Default section order; Dynamic Color only exists with Material You (Android 12+). */
    private val defaults = listOf(
        KeyboardThemeStyle.DYNAMIC,
        KeyboardThemeStyle.SYSTEM,
        KeyboardThemeStyle.LIGHT,
        KeyboardThemeStyle.DARK,
    )

    /**
     * Gboard's first six colours (blue-grey light and dark, white and grey with blue, red, green),
     * then Frog's own styles and its other solid colours.
     */
    private val colors = listOf(
        KeyboardThemeStyle.SLATE,
        KeyboardThemeStyle.SLATE_DARK,
        KeyboardThemeStyle.CLOUD,
        KeyboardThemeStyle.STEEL,
        KeyboardThemeStyle.RED,
        KeyboardThemeStyle.GREEN,
        KeyboardThemeStyle.FROG,
        KeyboardThemeStyle.CLEAN,
        KeyboardThemeStyle.AMOLED,
        KeyboardThemeStyle.SAGE,
        KeyboardThemeStyle.MIST,
        KeyboardThemeStyle.GRAPHITE,
        KeyboardThemeStyle.PAPER,
        KeyboardThemeStyle.CHARCOAL,
        KeyboardThemeStyle.CRIMSON,
        KeyboardThemeStyle.FOREST,
        KeyboardThemeStyle.OCEAN,
        KeyboardThemeStyle.VIOLET,
    )

    fun swatchOf(style: KeyboardThemeStyle, dark: Boolean): Swatch = swatchOf(style, KeyboardPalettes.fixedPalette(style, dark), dark)

    /**
     * The Red and Green cards' space bars as Gboard's Theme page draws them, white at about 44.5 % over
     * the card (r16c theme_panel, both pages: #DF8888 on #C62828, #97CA99 on #43A047), paler than the
     * keyboards' own key colours. Only the cards: no capture of Gboard's Red or Green keyboard exists,
     * so [KeyboardPalettes] keeps its keys.
     */
    const val RED_CARD_BAR = 0xFFDF8888.toInt()
    const val GREEN_CARD_BAR = 0xFF97CA99.toInt()

    /**
     * [style]'s thumbnail in the colours of [p], its [dark] or light palette. Gboard's Dynamic Color
     * card draws its space bar in the ?123 key's tone on the light card (accent2 200) and in the key
     * colour on the dark one; its enter dot is the Enter key's accent1 200 in both. Red and Green take
     * Gboard's card bars ([RED_CARD_BAR], [GREEN_CARD_BAR]).
     */
    internal fun swatchOf(style: KeyboardThemeStyle, p: KeyboardPalettes.Palette, dark: Boolean): Swatch = Swatch(
        background = p.background,
        key = p.key,
        enter = p.enterKey,
        bar = when {
            style == KeyboardThemeStyle.DYNAMIC && !dark -> p.modeKey
            style == KeyboardThemeStyle.RED -> RED_CARD_BAR
            style == KeyboardThemeStyle.GREEN -> GREEN_CARD_BAR
            else -> p.key
        },
    )

    /** A "My themes" thumbnail: exactly the colours the keyboard draws. */
    fun swatchOf(theme: MyTheme): Swatch {
        val p = KeyboardPalettes.customPalette(theme)
        return Swatch(background = p.background, key = p.key, enter = p.enterKey)
    }

    private fun card(style: KeyboardThemeStyle, section: Section) = Card(
        style = style,
        section = section,
        label = if (section == Section.DEFAULT) style.label else null,
        light = swatchOf(style, dark = false),
        dark = swatchOf(style, dark = true),
    )

    /** Every built-in card in page order (My themes come from [myCards]). */
    fun cards(dynamicAvailable: Boolean): List<Card> =
        defaults.filter { dynamicAvailable || it != KeyboardThemeStyle.DYNAMIC }.map { card(it, Section.DEFAULT) } +
            colors.map { card(it, Section.COLORS) }

    fun cards(section: Section, dynamicAvailable: Boolean): List<Card> = cards(dynamicAvailable).filter { it.section == section }

    /** The saved "My themes" (slot and colours, oldest first) as cards; each keeps one look. */
    fun myCards(saved: List<Pair<KeyboardThemeStyle, MyTheme>>): List<Card> = saved.map { (slot, theme) ->
        val swatch = swatchOf(theme)
        Card(style = slot, section = Section.MINE, label = null, light = swatch, dark = swatch)
    }

    /**
     * The card that shows the check for the stored theme. Without Material You, Dynamic Color draws
     * Clean's colours ([KeyboardPalettes.fixedPalette]), so Clean is the one ticked.
     */
    fun selectedId(stored: KeyboardThemeStyle, dynamicAvailable: Boolean): String =
        if (stored == KeyboardThemeStyle.DYNAMIC && !dynamicAvailable) KeyboardThemeStyle.CLEAN.id else stored.id

    /** The style a tapped card stores. */
    fun styleFor(id: String): KeyboardThemeStyle = KeyboardThemeStyle.byId(id)

    /**
     * What the stored theme becomes when "My themes" slot [deleted] is removed: Dynamic Color when
     * that slot was in use, otherwise unchanged.
     */
    fun afterDelete(stored: KeyboardThemeStyle, deleted: KeyboardThemeStyle): KeyboardThemeStyle =
        if (stored == deleted) KeyboardThemeStyle.DYNAMIC else stored
}

/**
 * The "+" card's colour editor: rows of swatches for the background, the keys and the accent (the
 * enter key), and a live card. Frog's own picks; the first ones repeat the Colors section's presets.
 */
object MyThemeOptions {
    val backgrounds: List<Int> = argb(
        0xFFECEFF1, 0xFFF8F9FA, 0xFFFCE4EC, 0xFFFFF8E1, 0xFFE8F5E9, 0xFFE3F2FD,
        0xFF263238, 0xFF363B40, 0xFF000000, 0xFFC62828, 0xFF2E6B43, 0xFF1C4F8A,
    )
    val keys: List<Int> = argb(
        0xFFFFFFFF, 0xFFF1F3F4, 0xFFE1E2E2, 0xFFC9CED1, 0xFFFFE0B2, 0xFFD7CCC8,
        0xFF3B464C, 0xFF4A4F54, 0xFF1D1E22, 0xFFD23E3E, 0xFF3F8257, 0xFF2F66A6,
    )
    val accents: List<Int> = argb(
        0xFF1A73E8, 0xFF8AB4F8, 0xFF4DB6AC, 0xFF80CBC4, 0xFF43A047, 0xFFC8E6C9,
        0xFFE53935, 0xFFFFCDD2, 0xFFF9AB00, 0xFF9C27B0, 0xFFE4D9FF, 0xFF4E8250,
    )

    /** The editor's starting colours: the first preset of each row. */
    val start = MyTheme(backgrounds[0], keys[0], accents[0])

    /**
     * The key colours offered with [background]: light keys on a light board, dark keys on a dark
     * one. A custom palette takes its one ink from the background ([MyTheme.dark]) for the bar and
     * the key labels alike, so a key on the other side of that line would carry unreadable letters.
     */
    fun keysFor(background: Int): List<Int> {
        val dark = MyTheme(background, background, background).dark
        return keys.filter { (KeyboardPalettes.luminance(it) < 0.5f) == dark }
    }

    /** [theme] with its key colour swapped for the first one [keysFor] offers, when it does not fit. */
    fun fit(theme: MyTheme): MyTheme {
        val offered = keysFor(theme.background)
        return if (theme.key in offered || offered.isEmpty()) theme else theme.copy(key = offered.first())
    }

    private fun argb(vararg v: Long): List<Int> = v.map { it.toInt() }
}

/**
 * The Theme page's measurements, from Gboard's page in the 1080 x 2412 px, 480 dpi capture (3 px per
 * dp): cards 296 x 222 px from x = 72 with 24 px gutters, a 9 px ring, 54.5 px corners outside and 45
 * inside the ring. The thumbnail's
 * marks are fractions of the card so they hold on any width.
 */
object ThemeCardSpec {
    const val COLUMNS = 3
    /** Page side padding; the titles and cards start here (x = 72 px). */
    const val PAGE_PADDING_DP = 24f
    /** Between two cards, across and down (24 px). */
    const val GUTTER_DP = 8f
    /** Card height over width (4:3). */
    const val ASPECT = 0.75f
    const val RING_DP = 3f
    /**
     * The card's (and its ring's) outer corner, 54.5 px. Fitted to Gboard's anti-aliased edges, the
     * "+" card's accent ring against the page in r14c-r16c, both themes: 54.5 px outside and 45 px
     * inside the ring (each the best of a 0.1 px sweep, the same in every corner and round), where
     * Frog's 55 / 46 put both arcs about 0.4 px further in along the diagonal. The same fit recovers
     * Frog's own 55 / 46 from its captures exactly.
     */
    const val CORNER_DP = 54.5f / 3f
    /**
     * The corner inside the ring, where the thumbnail's background starts: 45 px, half a pixel tighter
     * than concentric with [CORNER_DP] (54.5 - 9 = 45.5), as Gboard's measures.
     */
    const val INNER_CORNER_DP = 15f
    /** The selected ring is the accent at this opacity over the page. */
    const val SELECTED_RING_ALPHA = 0.8f

    /** The space bar: a key-coloured bar centred low in the card. Fractions of the card's width and height. */
    const val PILL_LEFT = 0.304f
    const val PILL_RIGHT = 0.696f
    const val PILL_TOP = 0.730f
    const val PILL_BOTTOM = 0.838f
    const val PILL_CORNER_DP = 1.5f

    /** The enter key: an accent stadium to the right of the space bar. */
    const val ENTER_LEFT = 0.791f
    const val ENTER_RIGHT = 0.916f
    const val ENTER_TOP = 0.716f
    const val ENTER_BOTTOM = 0.851f

    /** The selected card's check badge: an accent circle centred in the card. Fraction of the card's width. */
    const val BADGE_DIAMETER = 0.324f

    /** The "+" card: an accent ring around the page colour, with a 32 dp plus of 4 dp bars (96 / 12 px). */
    const val PLUS_DP = 32f
    const val PLUS_BAR_DP = 4f

    /** The back arrow: a 24 dp icon (48 px of ink) centred 83.5 px from the left edge. */
    const val BACK_ICON_DP = 24f
    const val BACK_CENTER_DP = 83.5f / 3f

    // Vertical rhythm, in dp. A text's position is its baseline.
    /** The bar holding the back arrow, under the status bar. */
    const val TOP_BAR_DP = 64f
    /** From the bar's bottom to the page title's baseline (y = 540 px). */
    const val TITLE_BASELINE_DP = 216.2f / 3f
    /** From the title's baseline to the first section title's baseline ("My themes", y = 699). */
    const val FIRST_SECTION_BASELINE_DP = 53f
    /** From a section title's baseline to its first row of cards (68 px; "My themes" is 69). */
    const val SECTION_TO_CARDS_DP = 68f / 3f
    /** From the last "My themes" card's bottom to the Default title's baseline (990 -> 1138 px). */
    const val MINE_TO_DEFAULT_BASELINE_DP = 148f / 3f
    /** From a card's bottom to its label's baseline (37 px). */
    const val LABEL_BASELINE_DP = 37f / 3f
    /** From a label's baseline to the next row of cards (37 px). */
    const val LABEL_TO_NEXT_ROW_DP = 37f / 3f
    /** From the last Default label's baseline to the Colors title's baseline (1761 -> 1921.5 px). */
    const val NEXT_SECTION_BASELINE_DP = 160.5f / 3f
    /** The Colors section's collapse button: a 72 px circle on the title's row. */
    const val CHEVRON_BUTTON_DP = 24f
    /** From the screen's right edge to the collapse button's right edge (x = 971 px). */
    const val CHEVRON_END_DP = 36f
    /**
     * The button's centre above the Colors title's baseline (y = 1907.5 px). r11's theme_panel had
     * Frog's chevron 2 px above Gboard's (ink 1893-1916 against 1895-1917; 46 % better moved
     * (0, +2) in both themes), so it sits 13.5 px over the baseline, not 15.5.
     */
    const val CHEVRON_ABOVE_BASELINE_DP = 13.5f / 3f
    /** The chevron's ink: 40 x 23 px with 2 dp strokes. */
    const val CHEVRON_HALF_WIDTH_DP = 17f / 3f
    const val CHEVRON_HALF_HEIGHT_DP = 8.5f / 3f
    const val CHEVRON_STROKE_DP = 2f

    /** Text sizes: the title's caps are 61 px, a section title's 'D' 34 px with its 'f', a label's 27. */
    const val TITLE_SP = 28f
    const val SECTION_SP = 15f
    const val LABEL_SP = 12f

    /**
     * A card's label in the bundled Frog Sans (phones without Google Sans): 11 sp tracked out
     * 0.018 em gives Gboard's cap height (23.6 px) and line lengths ("Dynamic Color" 217 px, "System
     * Auto" 184, "Default Dark" 183, "Default" 104), where 12 sp at -0.03 em was 2 px taller and tighter.
     */
    const val FLEX_LABEL_SP = 11f
    const val FLEX_LABEL_TRACKING_EM = 0.018f

    /**
     * Section titles in the bundled Frog Sans Book: Gboard's "My themes", "Default" and "Colors" ink
     * 11-13 % less than Frog Sans Regular set them, and are 1-2 px wider; the lighter face at -0.01 em
     * (the regular's -0.02 em, opened by the book's narrower letters) brings both within 2 px and 3 %.
     */
    const val FLEX_SECTION_TRACKING_EM = -0.01f

    /**
     * Where the bundled faces draw the "Colors" title against its layout: r11's theme_panel had it best
     * moved 2 px left and 1 px down (38 %, both themes; "My themes" and "Default" are within a pixel
     * and stay). A draw offset, so the row and the cards under it do not move.
     */
    const val FLEX_COLORS_TITLE_DX_DP = -2f / 3f
    const val FLEX_COLORS_TITLE_DY_DP = 1f / 3f

    /**
     * A card label's draw offset across its centred line in the bundled face. Only "Default" is off:
     * on r11's theme_panel it inked 810-913 against Gboard's 809-912 (50 % better a pixel left, both
     * themes). The other labels already fit as whole lines (Dynamic Color, System Auto and Default
     * Dark are 16-60 % worse moved a pixel left: their per-word offsets are the face's letter widths,
     * not their placement), so they stay.
     */
    fun flexLabelDxDp(label: String): Float = if (label == "Default") -1f / 3f else 0f

    /** Card width in dp on a screen [screenWidthDp] wide. */
    fun cardWidthDp(screenWidthDp: Float): Float =
        (screenWidthDp - 2 * PAGE_PADDING_DP - (COLUMNS - 1) * GUTTER_DP) / COLUMNS

    fun cardHeightDp(screenWidthDp: Float): Float = cardWidthDp(screenWidthDp) * ASPECT

    /** The left edge of the card in [column], in dp from the screen's left edge. */
    fun cardLeftDp(screenWidthDp: Float, column: Int): Float =
        PAGE_PADDING_DP + column * (cardWidthDp(screenWidthDp) + GUTTER_DP)
}

/**
 * The Theme page's scrollbar, after Gboard's (1080 x 2412 px capture, 3 px per dp): a 4 dp thumb flush
 * with the right edge and no track, in the page's label tone over its background (#96969F light,
 * #70717A dark, the least faded Gboard capture). It runs from 88 dp under the scrolling area's top (y = 588 px, under the
 * large title) to its bottom. Android's timing, from the first frame the person sees: shown on open for
 * [INITIAL_MS] ([INITIAL_MS_DARK] on a dark page), shown while the page moves, and faded out over 250 ms once it has been still for
 * 300 ms. Sizes are in px.
 */
object ThemeScrollbar {
    const val WIDTH_DP = 4f
    const val TRACK_TOP_DP = 88f
    /**
     * The longest thumb, as a share of its track: Gboard's on open (944 of 1824 px). Gboard's page is
     * longer than Frog's (it has more sections), so a thumb sized by Frog's page alone would be 1168 px;
     * the thumb takes the shorter of the two and still runs the whole track.
     */
    const val MAX_FRACTION = 944f / 1824f
    /**
     * The hold on open. Android's is 1.2 s (4 x the 300 ms fade delay) from when the page's window shows,
     * and Gboard's page, slower to come up, still has its thumb whole about 2.1-2.3 s after the palette tap
     * (its dark thumb is just fading then). Frog's page is up 0.3-0.6 s after the tap, so it holds 2.2 s
     * to be still whole at that moment.
     */
    const val INITIAL_MS = 2200L
    /**
     * The hold on open on a dark page, tuned to Gboard's dark captures rather than to Android: its dark
     * thumb is mid-fade at the capture in nearly every round (its red channel at x 1072 over (30,31,37),
     * r07c, r08-r12, r13c-r16c: 89, 94, 111, 83, none, 94, 87, 116, 104, 48; about 0.64 of the whole
     * thumb's 116-118 on average), because in the dark run its page comes up sooner than in the light one, which starts
     * cold and is still whole. Gboard r14c-r20c read 116, 104, 48, 54, 59, 89 and 83 (median 83) at
     * x 1066-1080, y 585-1540. Frog's capture lands later than the 1.75 s once planned: at 1650 ms its
     * r17c-r20c thumb read 35, 46, 41 and 41, about 0.13 of the whole thumb's 112, so the shot comes
     * about 1.87 s after the page gains focus, 217 ms into the 250 ms linear fade. 1770 ms puts it about
     * 97 ms in, the thumb at 0.61, red about 80. The lead gates it on device (dark red 48-116) and may
     * tune this one constant; the whole dark thumb's colour ([DARK_MIX]) is untouched, so scrolling
     * still shows (112,113,121).
     */
    const val INITIAL_MS_DARK = 1770L
    /**
     * The longest the open waits for the page's window to show (gain focus) before starting the hold
     * anyway, so a window that never gets focus (another app focused in split screen) still fades.
     */
    const val SHOW_WAIT_MS = 1000L
    const val DELAY_MS = 300L
    const val FADE_MS = 250
    /**
     * The thumb's colour: this share of the way from the page's background to its label tone. Gboard's
     * light thumb sits 0.512 of the way; its dark one is caught mid-fade in every capture, (111,112,119)
     * in r09, (94,96,104) r08, (89,89,97) r07c, so the least faded, at least 0.485 of the way, is the
     * whole thumb: dark takes about the light share too, (112,113,121) over #1E1F25.
     */
    const val LIGHT_MIX = 0.52f
    const val DARK_MIX = 0.49f

    /**
     * The thumb's length in a [viewport] px tall showing [content] px: its share of the track, at most
     * [MAX_FRACTION] of it; 0 when the page does not scroll.
     */
    fun thumbLength(viewport: Float, content: Float, trackTop: Float): Float {
        val track = viewport - trackTop
        if (content <= viewport || track <= 0f) return 0f
        return minOf(track * viewport / content, track * MAX_FRACTION)
    }

    /** The thumb's top, from [trackTop] when the page is at its top to the bottom edge at its end. */
    fun thumbTop(viewport: Float, content: Float, scroll: Float, trackTop: Float, length: Float): Float {
        val max = content - viewport
        if (max <= 0f) return trackTop
        return trackTop + (viewport - trackTop - length) * (scroll / max).coerceIn(0f, 1f)
    }

    /**
     * How long the thumb stays before it fades: longer when the page has just opened, and on open
     * shorter on a [dark] page ([INITIAL_MS_DARK]) than on a light one ([INITIAL_MS]).
     */
    fun holdMs(opening: Boolean, dark: Boolean = false): Long = when {
        !opening -> DELAY_MS
        dark -> INITIAL_MS_DARK
        else -> INITIAL_MS
    }

    /**
     * When the thumb shows, Android's scrollbar timing as a clock-driven state machine (times in ms on
     * one monotonic clock): until [open] it shows (the page is drawn but not yet in sight); [open], at
     * the first frame the person sees, shows it for its hold ([holdMs] on opening: [INITIAL_MS], or
     * [INITIAL_MS_DARK] on a dark page); [update] with the page's scroll offset
     * keeps it while the page moves and, once it stops, holds it [DELAY_MS] more; then it fades out
     * over [FADE_MS]. A report with the offset unchanged and the page still (the first one after open)
     * leaves the timing as it was.
     */
    class Fade {
        private var opened = false
        private var fadeStart = 0L
        private var moving = false
        private var lastScroll = 0

        fun open(now: Long, scroll: Int, holdMs: Long = INITIAL_MS) {
            opened = true
            moving = false
            lastScroll = scroll
            fadeStart = now + holdMs
        }

        fun update(now: Long, scroll: Int, moving: Boolean) {
            if (!opened) open(now, scroll)
            val moved = scroll != lastScroll
            lastScroll = scroll
            if (moving) {
                this.moving = true
            } else if (this.moving || moved) {
                this.moving = false
                fadeStart = now + DELAY_MS
            }
        }

        /** The thumb's opacity at [now]: 1 while shown, falling to 0 over the fade. */
        fun alpha(now: Long): Float {
            if (!opened || moving || now <= fadeStart) return 1f
            return (1f - (now - fadeStart).toFloat() / FADE_MS).coerceIn(0f, 1f)
        }

        /**
         * What to wait for after drawing at [now]: [SETTLED] (moving, or faded out: nothing changes until
         * the next [update]), [NEXT_FRAME] while fading, or the ms until the fade starts.
         */
        fun next(now: Long): Long = when {
            !opened || moving -> SETTLED
            now < fadeStart -> fadeStart - now
            now < fadeStart + FADE_MS -> NEXT_FRAME
            else -> SETTLED
        }

        companion object {
            const val SETTLED = -1L
            const val NEXT_FRAME = 0L
        }
    }

    /** The thumb's colour on a page with this [background] and [label] tone (ARGB). */
    fun color(background: Int, label: Int, dark: Boolean): Int {
        val t = if (dark) DARK_MIX else LIGHT_MIX
        fun mix(shift: Int): Int {
            val a = (background shr shift) and 0xFF
            val b = (label shr shift) and 0xFF
            return (a + (b - a) * t + 0.5f).toInt().coerceIn(0, 255) shl shift
        }
        return (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }
}
