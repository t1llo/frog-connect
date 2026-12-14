package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Gboard's emoji panel. It takes the place of the suggestion strip and the keys and, like Gboard's,
 * reaches higher than they do ([EmojiPanelLayout.extraHeight]), so the grid shows about 5.5 rows.
 *
 * - Top: a header row that scrolls sideways: ← back, "Emoji", a Search pill, and the category tabs
 *   (recently used, then the nine Unicode groups) with the current one in a tonal circle.
 * - Middle: the emoji grid, one continuous list with a sticky upper-case label per category.
 *   Scrolling moves the tab highlight; tapping a tab jumps there. Emoji with skin tones or genders
 *   carry a small corner mark; long-press opens the variant popup above the emoji (reaching into the
 *   window's headroom band over the app, through [KeyboardFrame.addPopup]), and the choice sticks.
 * - Bottom: ABC, Search, the Emoji and :-) (emoticons and kaomoji) tabs, and delete with key repeat.
 *
 * Measurements come from Gboard on a 360 dp phone (header 44 dp, 34 dp pills, rows 45 dp with 32 dp
 * emoji, 9 columns, bar 44 dp); positions are in [EmojiPanelLayout]. Gboard's sticker, GIF and Emoji
 * Kitchen tabs are left out: they need Google's content service.
 */
@SuppressLint("ViewConstructor")
class EmojiPanel(context: Context, private val theme: KeyboardTheme, private val listener: Listener) : FrameLayout(context) {

    interface Listener {
        /** Commit [emoji] (or an emoticon) to the app's field. */
        fun onEmoji(emoji: String)
        fun onEmojiClose()
        fun onEmojiSearchStart()
        fun onDelete(repeat: Int)
        fun onDeleteRelease()
        fun onKeyFeedback()
        /** The keys' Delete feedback, for the bar's held Delete. */
        fun onKeyFeedback(kind: KeyFeedback)
        /** Whether a held Delete still has something to remove (no buzz when not, as on the keys). */
        fun canDeleteBeforeCursor(): Boolean
    }

    private enum class Mode { EMOJI, EMOTICON }

    /** One labelled block of the grid. [tab] is the header tab it belongs to (0 = recently used). */
    private class Section(
        val tab: Int,
        val title: String,
        val items: Array<String>,
        val cells: Array<EmojiCatalog.Cell?>?,
        val textScale: FloatArray?,
    )

    private val prefs = KeyboardPrefs(context)
    private val recents = EmojiRecents(prefs)
    private var mode = Mode.EMOJI
    private var sections: Array<Section> = emptyArray()
    private var catalog: EmojiCatalog? = null
    private var choices: EmojiVariantChoices = EmojiVariantChoices()
    private var skinTone = SkinTone.NONE

    private fun dp(v: Float) = theme.dp(v)

    private val metrics = Paint.FontMetrics()

    /** Baseline that centres [paint]'s text on [cy], without allocating. */
    private fun baseline(paint: Paint, cy: Float): Float {
        paint.getFontMetrics(metrics)
        return cy - (metrics.ascent + metrics.descent) / 2f
    }

    // Colours ---------------------------------------------------------------------------------------

    /** The grid sits on the lowest surface: white in light mode, near-black in dark mode, like Gboard. */
    private val gridBg: Int = when {
        !theme.dark -> theme.key
        theme.style == KeyboardThemeStyle.DYNAMIC && Build.VERSION.SDK_INT >= 34 ->
            ContextCompat.getColor(context, android.R.color.system_surface_container_lowest_dark)
        else -> ColorUtils.blendARGB(theme.background, 0xFF000000.toInt(), 0.55f)
    }
    /**
     * Section labels and the skin-tone corner marks share Material's outline tone on Gboard (#75777F /
     * #8F9099 in the captures): the wallpaper's on Dynamic Color, else the hint ink toward the grid.
     */
    private val labelColor: Int =
        if (theme.style == KeyboardThemeStyle.DYNAMIC && Build.VERSION.SDK_INT >= 31) {
            ContextCompat.getColor(context, if (theme.dark) android.R.color.system_neutral2_400 else android.R.color.system_neutral2_500)
        } else {
            ColorUtils.blendARGB(theme.hintInk, gridBg, 0.27f)
        }
    /** The corner marks: the outline tone on Dynamic Color (measured), else the lighter blend as before. */
    private val markColor =
        if (theme.style == KeyboardThemeStyle.DYNAMIC && Build.VERSION.SDK_INT >= 31) labelColor
        else ColorUtils.blendARGB(theme.hintInk, gridBg, 0.55f)
    private val iconColor = theme.hintInk
    /** A pressed or long-pressed cell: Gboard's state layer (#C6C6C8 on white, #424349 on near-black). */
    private val pressedCell = ColorUtils.blendARGB(gridBg, theme.ink, EmojiPanelLayout.PRESSED_INK)

    /**
     * The selected category tab: Gboard's primary container circle with the on-container glyph
     * (#D9E2FF / #2F4578 on the baseline palette, swapped in dark). Dynamic Color and System Auto take
     * them from the wallpaper's accent; the other themes mix them from their own accent.
     */
    private val tabSelected: Int
    private val onTabSelected: Int

    init {
        val system = theme.style == KeyboardThemeStyle.DYNAMIC || theme.style == KeyboardThemeStyle.SYSTEM
        if (system && Build.VERSION.SDK_INT >= 31) {
            val container = ContextCompat.getColor(context, android.R.color.system_accent1_100)
            val onContainer = ContextCompat.getColor(context, android.R.color.system_accent1_700)
            tabSelected = if (theme.dark) onContainer else container
            onTabSelected = if (theme.dark) container else onContainer
        } else if (theme.dark) {
            tabSelected = ColorUtils.blendARGB(theme.accent, theme.background, 0.6f)
            onTabSelected = ColorUtils.blendARGB(theme.accent, theme.ink, 0.6f)
        } else {
            tabSelected = ColorUtils.blendARGB(theme.accent, theme.background, 0.8f)
            onTabSelected = ColorUtils.blendARGB(theme.accent, theme.ink, 0.3f)
        }
    }

    // Geometry (dp, from Gboard at 360 dp) ------------------------------------------------------------

    private val headerH = round(dp(44f)).toInt()
    private val barH = round(dp(EmojiPanelLayout.BAR_HEIGHT_DP)).toInt()
    private val sectionH = dp(EmojiPanelLayout.SECTION_HEIGHT_DP)
    private val rowH = dp(EmojiPanelLayout.ROW_HEIGHT_DP)
    private val glyphPx = dp(32f)
    private val gridPadX = dp(5f)
    private val emojiDrop = dp(EmojiPanelLayout.EMOJI_DROP_DP)
    private val pressedRadius = dp(EmojiPanelLayout.PRESSED_RADIUS_DP)
    /** Reference pixels (Gboard at 1080 px) to view pixels, for [EmojiGlyphs] and [KeyGlyphs]. */
    private val glyphUnit = theme.density / 3f

    private val icons = PanelIcons()
    private val handler = Handler(Looper.getMainLooper())

    // Views -----------------------------------------------------------------------------------------

    private val header = Header()
    private val headerScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        setBackgroundColor(theme.background)
        addView(header, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }
    private val grid = Grid()
    private var jumping = false
    private val scroll = GridScroll().apply {
        setBackgroundColor(gridBg)
        isVerticalScrollBarEnabled = true
        // Gboard's thumb, 4 dp wide at the right edge and at least 8 dp long, shows on opening and while
        // the finger scrolls, then fades like any Android scroll bar ([EmojiPanelLayout.OPEN_THUMB_MS]).
        isScrollbarFadingEnabled = true
        scrollBarStyle = SCROLLBARS_INSIDE_OVERLAY
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        if (Build.VERSION.SDK_INT >= 29) {
            val thumbBar = GradientDrawable().apply {
                setColor(EmojiPanelLayout.thumbColor(theme.dark))
                setSize(
                    dp(EmojiPanelLayout.THUMB_WIDTH_DP).toInt(),
                    dp(EmojiPanelLayout.THUMB_MIN_LENGTH_DP).toInt(),
                )
            }
            // Gboard's thumb starts a pixel below the grid's top; a top-only inset keeps the
            // platform's bottom edge and width ([EmojiPanelLayout.thumbTopInsetPx]).
            verticalScrollbarThumbDrawable = android.graphics.drawable.InsetDrawable(
                thumbBar, 0, EmojiPanelLayout.thumbTopInsetPx(theme.density), 0, 0,
            )
        }
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnScrollChangeListener { _, _, y, _, _ ->
            grid.invalidate()
            sticky.invalidate()
            if (!jumping) header.selectTab(currentTab(y), follow = true)
        }
    }
    private val sticky = StickyLabel()
    private val bar = BottomBar()
    private val popup = VariantPopup()

    var fixedHeight = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    init {
        setBackgroundColor(theme.background)
        addView(headerScroll, LayoutParams(LayoutParams.MATCH_PARENT, headerH, Gravity.TOP))
        addView(
            scroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                topMargin = headerH
                bottomMargin = barH
            },
        )
        addView(sticky, LayoutParams(LayoutParams.MATCH_PARENT, round(sectionH).toInt(), Gravity.TOP).apply { topMargin = headerH })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, barH, Gravity.BOTTOM))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            if (fixedHeight > 0) MeasureSpec.makeMeasureSpec(fixedHeight, MeasureSpec.EXACTLY) else heightMeasureSpec,
        )
    }

    /**
     * The popup rises above the panel like Gboard's, so the root frame hosts it over everything (added
     * on the first long-press, from the long-press timer rather than inside a layout or touch dispatch).
     */
    private fun hostPopup() {
        if (popup.parent != null) return
        var p = parent
        while (p != null && p !is KeyboardFrame) p = p.parent
        val frame = p as? KeyboardFrame
        if (frame != null) {
            frame.addPopup(popup)
        } else {
            addView(popup, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    /** Redraws with the newer emoji artwork once [EmojiFont] has it. */
    private val fontArrived: () -> Unit = {
        grid.invalidate()
        popup.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        EmojiFont.addListener(fontArrived)
    }

    override fun onDetachedFromWindow() {
        EmojiFont.removeListener(fontArrived)
        handler.removeCallbacksAndMessages(null)
        popup.dismiss()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) popup.dismiss()
    }

    /**
     * Whether picks go into Recently used: false in incognito and password fields
     * ([EmojiUsage.keepsRecents]). A variant picked from the popup still becomes the emoji's choice.
     */
    var keepRecents: Boolean
        get() = recents.keep
        set(v) { recents.keep = v }

    /** Shows the emoji tab from the top: recently used first (when there are any), else smileys. */
    fun open() {
        mode = Mode.EMOJI
        popup.dismiss()
        val cat = EmojiData.catalogOrNull()
        if (cat == null) {
            EmojiData.prepare(context) {
                if (isAttachedToWindow && EmojiData.catalogOrNull() != null && mode == Mode.EMOJI) rebuild()
            }
        }
        rebuild()
        scroll.showThumbOnOpen()
        // Warm up the search index while the panel is open, so Search answers from the first letter.
        EmojiData.prepare(context, prefs.suggestionLanguages)
    }

    private fun rebuild() {
        popup.dismiss()
        catalog = EmojiData.catalogOrNull()
        choices = prefs.loadEmojiChoices()
        catalog?.let { if (choices.migrate(it)) prefs.saveEmojiChoices(choices) }
        skinTone = prefs.emojiSkinTone
        sections = if (mode == Mode.EMOJI) emojiSections() else emoticonSections()
        grid.rebuild()
        header.requestLayout()
        header.invalidate()
        bar.invalidate()
        sticky.invalidate()
        // Open on Recently used when it has anything, else on Smileys.
        val open = EmojiPanelLayout.opening(
            IntArray(sections.size) { sections[it].tab },
            IntArray(sections.size) { sections[it].items.size },
        )
        jumpTo(if (open.section >= 0) grid.topOf(open.section) else 0)
        headerScroll.scrollTo(0, 0)
        header.selectTab(open.tab, follow = false)
    }

    private fun emojiSections(): Array<Section> {
        val cat = catalog ?: return emptyArray()
        val out = ArrayList<Section>(10)
        val columns = grid.columnsFor(width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
        val recent = prefs.loadEmojiUsage().recent(columns * RECENT_ROWS)
            .mapNotNull { e -> cat.cellOf(e)?.let { e to it } }
        if (recent.isNotEmpty()) {
            out.add(
                Section(
                    0,
                    "RECENTLY USED",
                    Array(recent.size) { recent[it].first },
                    Array(recent.size) { recent[it].second },
                    null,
                ),
            )
        }
        for (c in cat.categories) {
            val cells = c.cells
            out.add(
                Section(
                    c.group.ordinal + 1,
                    c.group.label,
                    Array(cells.size) { choices.display(cells[it], skinTone) },
                    Array(cells.size) { cells[it] },
                    null,
                ),
            )
        }
        return out.toTypedArray()
    }

    private fun emoticonSections(): Array<Section> {
        val out = ArrayList<Section>()
        val recent = prefs.recentEmoticons
        if (recent.isNotEmpty()) out.add(Section(0, "RECENTLY USED", recent.toTypedArray(), null, FloatArray(recent.size)))
        EmoticonData.sections.forEachIndexed { i, s ->
            out.add(Section(i + 1, s.title, s.items.toTypedArray(), null, FloatArray(s.items.size)))
        }
        return out.toTypedArray()
    }

    private fun currentTab(scrollY: Int): Int {
        if (sections.isEmpty()) return 0
        val max = grid.height - scroll.height
        if (max > 0 && scrollY >= max - 1) return sections.last().tab
        return sections[grid.sectionAt(scrollY)].tab
    }

    private fun jumpToTab(tab: Int) {
        val si = sections.indexOfFirst { it.tab == tab }
        jumpTo(if (si >= 0) grid.topOf(si) else 0)
        // Recently used with nothing in it lands on the first section, so highlight that one.
        header.selectTab(if (si >= 0) tab else sections.firstOrNull()?.tab ?: tab, follow = true)
    }

    /** Jumps without animation (Gboard does not animate tab jumps) and stops any fling in progress. */
    private fun jumpTo(y: Int) {
        jumping = true
        // A jump does not wake the scroll thumb (Gboard's is gone from the People tab after its jump).
        scroll.thumb.jumpStarted()
        scroll.scrollTo(0, y)
        // A zero-velocity fling from the new position replaces a running fling, so it cannot pull back.
        // Its first computeScroll wakes the thumb too, so the gate stays quiet until that has run.
        scroll.fling(0)
        scroll.thumb.jumpEnded()
        jumping = false
    }

    /**
     * The grid's scroll view. Its thumb wakes only when the panel opens ([showThumbOnOpen], held for
     * [EmojiPanelLayout.OPEN_THUMB_MS]) and when the finger scrolls, never for a jump
     * ([EmojiPanelLayout.ThumbGate]).
     */
    @SuppressLint("ViewConstructor")
    private inner class GridScroll : ScrollView(context) {
        val thumb = EmojiPanelLayout.ThumbGate()

        fun showThumbOnOpen() {
            super.awakenScrollBars(thumb.opened(AnimationUtils.currentAnimationTimeMillis()), true)
        }

        override fun awakenScrollBars(startDelay: Int, invalidate: Boolean): Boolean {
            val delay = thumb.delayFor(startDelay, AnimationUtils.currentAnimationTimeMillis())
            return delay >= 0 && super.awakenScrollBars(delay, invalidate)
        }

        override fun computeScroll() {
            super.computeScroll()
            thumb.scrollComputed()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) thumb.touched()
            return super.onInterceptTouchEvent(ev)
        }
    }

    private fun setMode(m: Mode) {
        if (mode == m) return
        mode = m
        rebuild()
    }

    /**
     * Inserts [text]. Only a pick from the variant popup ([fromPopup]) becomes the emoji's sticky
     * choice: a plain tap inserts what the grid shows, which must keep following the default tone.
     */
    private fun commit(text: String, cell: EmojiCatalog.Cell?, fromPopup: Boolean = false) {
        if (mode == Mode.EMOTICON) {
            recents.emoticon(text)
        } else if (recents.gridEmoji(text, cell, fromPopup, choices) && cell != null) {
            updateCellDisplay(cell, text)
        }
        listener.onEmoji(text)
    }

    /** After a variant pick, the grid shows that variant from now on (recently used stays as it was). */
    private fun updateCellDisplay(cell: EmojiCatalog.Cell, shown: String) {
        for (s in sections) {
            if (s.tab == 0) continue
            val cells = s.cells ?: continue
            for (i in cells.indices) if (cells[i] === cell) s.items[i] = shown
        }
        grid.invalidate()
    }

    private fun haptic(kind: Int) {
        keyHaptic(kind, theme.vibrateEnabled)
    }

    // Header: ← Emoji [Search] tabs ------------------------------------------------------------------

    @SuppressLint("ViewConstructor")
    private inner class Header : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = theme.keyMediumFace
            textSize = theme.sp(20f)
            textScaleX = EmojiGlyphs.mediumWidth(EmojiGlyphs.TITLE_WIDTH)
            color = theme.ink
        }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = theme.keyFace
            textSize = theme.sp(16f)
            textScaleX = EmojiGlyphs.regularWidth(EmojiGlyphs.SEARCH_HINT_WIDTH)
            color = theme.hintInk
        }
        /** The bundled face's h is drawn taller ([EmojiPanelLayout.HINT_H_STRETCH]); this is where it starts. */
        private val fitHint = EmojiGlyphs.bundledRegular
        private val hintHeadX = hintPaint.measureText(HINT_HEAD)
        /**
         * The bundled face's S is drawn wider ([EmojiPanelLayout.HINT_S_WIDEN]) about its right ink edge;
         * "earc" stays. getTextBounds already applies the paint's textScaleX.
         */
        private val hintSRight = Rect().also { hintPaint.getTextBounds(HINT_HEAD, 0, 1, it) }.right.toFloat()
        private val hintSAdvance = hintPaint.getRunAdvance(HINT_HEAD, 0, HINT_HEAD.length, 0, HINT_HEAD.length, false, 1)
        private val hintDx = dp(EmojiPanelLayout.hintXDp(fitHint))
        private val hintDrop = dp(EmojiPanelLayout.hintDropDp(fitHint))
        /** "Emoji" fitted to Gboard's letters ([EmojiPanelLayout.TitleFit]) when the bundled face draws it. */
        private val fitTitle = EmojiGlyphs.bundledMedium
        private val fitUnit = titlePaint.textSize / EmojiPanelLayout.TitleFit.SIZE_PX
        private val titleE = Path().apply {
            val r = EmojiPanelLayout.TitleFit.E_RECTS
            for (i in r.indices step 4) addRect(r[i], r[i + 1], r[i + 2], r[i + 3], Path.Direction.CW)
        }
        private val titleM = Paint(titlePaint).apply {
            textScaleX = titlePaint.textScaleX * EmojiPanelLayout.TitleFit.M_SCALE
            style = Paint.Style.FILL_AND_STROKE
            strokeJoin = Paint.Join.ROUND
            strokeWidth = EmojiPanelLayout.TitleFit.M_STROKE * fitUnit
        }
        /** Where "oȷı" starts: the font's advance for "Em", as in the plain title. */
        private val titleRestX = titlePaint.measureText("Em")
        private val pill = RectF()
        private val pillH = dp(34f)
        private var geo = EmojiPanelLayout.header(theme.density, theme.metrics.scale, 0f)
        private val backCx get() = geo.backCx
        private val tabsLeft get() = geo.tabsLeft
        private val tabPitch get() = geo.tabPitch
        private var selected = 0
        private var pressed = NONE
        private var downX = 0f
        private val slop = ViewConfiguration.get(context).scaledTouchSlop

        private val tabCount get() = if (mode == Mode.EMOJI) TABS else 0
        private val title get() = if (mode == Mode.EMOJI) "Emoji" else "Emoticons"

        fun tabCenter(i: Int) = geo.tabCenter(i)

        fun selectTab(tab: Int, follow: Boolean) {
            if (selected == tab) return
            selected = tab
            invalidate()
            if (!follow || tabCount == 0) return
            // Like Gboard, the row only moves when the selected tab's circle would not be wholly in
            // view: People, third tab, stays where it is with the search pill still showing.
            val cx = tabCenter(tab)
            if (!EmojiPanelLayout.tabInView(cx, dp(EmojiPanelLayout.TAB_RADIUS_DP), headerScroll.scrollX.toFloat(), headerScroll.width.toFloat())) {
                headerScroll.smoothScrollTo((cx - headerScroll.width / 2f).toInt().coerceAtLeast(0), 0)
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val titleW = titlePaint.measureText(title)
            geo = EmojiPanelLayout.header(theme.density, theme.metrics.scale, titleW)
            // Gboard's positions: the fourth tab peeks past the right edge, hinting that the row scrolls.
            val w = if (mode == Mode.EMOJI) {
                pill.set(geo.pillLeft, 0f, geo.pillRight, 0f)
                geo.widthFor(TABS, dp(10f))
            } else {
                geo.titleX + titleW + dp(16f)
            }
            setMeasuredDimension(max(w.toInt(), MeasureSpec.getSize(widthMeasureSpec)), MeasureSpec.getSize(heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            val cy = height / 2f
            // Back
            paint.color = if (pressed == BACK) theme.pressedKey else theme.key
            canvas.drawCircle(backCx, cy, pillH / 2f, paint)
            EmojiGlyphs.drawBack(canvas, backCx, cy, glyphUnit, theme.ink, iconPaint)
            // Title
            val titleBase = baseline(titlePaint, cy)
            if (fitTitle && mode == Mode.EMOJI) drawFittedTitle(canvas, geo.titleX, titleBase)
            else canvas.drawText(title, geo.titleX, titleBase, titlePaint)
            if (mode != Mode.EMOJI) return
            // Search pill
            pill.top = cy - pillH / 2f
            pill.bottom = cy + pillH / 2f
            paint.color = if (pressed == SEARCH) theme.pressedKey else theme.key
            canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, paint)
            // Magnifier 52 px centred 50 px into the pill and "Search" as Gboard draws them.
            EmojiGlyphs.drawMagnifier(canvas, pill.left + dp(50f / 3f), cy - glyphUnit, glyphUnit, theme.hintInk, iconPaint)
            val hintX = pill.left + hintDx
            val hintBase = baseline(hintPaint, cy) + hintDrop
            if (fitHint) {
                val widened = canvas.save()
                canvas.scale(EmojiPanelLayout.HINT_S_WIDEN, 1f, hintX + hintSRight, hintBase)
                canvas.drawText(HINT_HEAD, 0, 1, hintX, hintBase, hintPaint)
                canvas.restoreToCount(widened)
                canvas.drawText(HINT_HEAD, 1, HINT_HEAD.length, hintX + hintSAdvance, hintBase, hintPaint)
                val saved = canvas.save()
                canvas.scale(1f, EmojiPanelLayout.HINT_H_STRETCH, 0f, hintBase)
                canvas.drawText(HINT_TAIL, hintX + hintHeadX, hintBase, hintPaint)
                canvas.restoreToCount(saved)
            } else {
                canvas.drawText("Search", hintX, hintBase, hintPaint)
            }
            // Tabs
            val r = dp(EmojiPanelLayout.TAB_RADIUS_DP)
            for (i in 0 until TABS) {
                val cx = tabCenter(i)
                val bg = when {
                    i == selected -> tabSelected
                    i == pressed -> theme.pressedKey
                    else -> theme.background
                }
                if (bg != theme.background) {
                    paint.color = bg
                    canvas.drawCircle(cx, cy, r, paint)
                }
                val fg = if (i == selected) onTabSelected else iconColor
                icons.drawTab(canvas, i, cx, cy, dp(18f), fg, bg)
            }
        }

        /** "Emoji" letter by letter, see [EmojiPanelLayout.TitleFit]. */
        private fun drawFittedTitle(canvas: Canvas, x: Float, base: Float) {
            val u = fitUnit
            canvas.drawText(TITLE_M, x + EmojiPanelLayout.TitleFit.M_X * u, base, titleM)
            canvas.drawText(TITLE_REST, x + titleRestX, base, titlePaint)
            canvas.save()
            canvas.translate(x, base)
            canvas.scale(u, u)
            canvas.drawPath(titleE, titlePaint)
            canvas.drawCircle(EmojiPanelLayout.TitleFit.J_DOT_X, EmojiPanelLayout.TitleFit.DOT_Y, EmojiPanelLayout.TitleFit.DOT_RADIUS, titlePaint)
            canvas.drawCircle(EmojiPanelLayout.TitleFit.I_DOT_X, EmojiPanelLayout.TitleFit.DOT_Y, EmojiPanelLayout.TitleFit.DOT_RADIUS, titlePaint)
            canvas.restore()
        }

        private fun targetAt(x: Float): Int = when {
            x < backCx + pillH / 2f + dp(6f) -> BACK
            mode == Mode.EMOJI && x >= pill.left - dp(4f) && x <= pill.right + dp(4f) -> SEARCH
            mode == Mode.EMOJI && x >= tabsLeft && x < tabsLeft + tabPitch * TABS -> ((x - tabsLeft) / tabPitch).toInt()
            else -> NONE
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    pressed = targetAt(event.x)
                    if (pressed != NONE) listener.onKeyFeedback()
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> if (pressed != NONE && abs(event.x - downX) > slop) {
                    pressed = NONE
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val target = pressed
                    pressed = NONE
                    invalidate()
                    when {
                        target == NONE || targetAt(event.x) != target -> Unit
                        target == BACK -> listener.onEmojiClose()
                        target == SEARCH -> listener.onEmojiSearchStart()
                        else -> jumpToTab(target)
                    }
                }
                MotionEvent.ACTION_CANCEL -> { pressed = NONE; invalidate() }
            }
            return true
        }
    }

    // Grid ------------------------------------------------------------------------------------------

    @SuppressLint("ViewConstructor")
    private inner class Grid : View(context) {
        private var columns = 9
        private var cellW = 0f
        private var tops = IntArray(0)
        private var total = 0
        private val clip = Rect()
        private val mark = Path()

        private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = emojiTextSize(glyphPx)
            EmojiFont.registerSize(textSize)
        }
        private val emoticonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = theme.keyFace
            color = theme.ink
            textSize = theme.sp(16f)
        }
        private val labelPaint = labelPaint()
        /** Hard-edged, as Gboard's pressed tile ([EmojiPanelLayout.pressedTileRight]). */
        private val pressPaint = Paint().apply { color = pressedCell }
        private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = markColor }
        private val markSize = dp(EmojiPanelLayout.MARK_SIZE_DP)

        private var pressedSection = -1
        private var pressedIndex = -1
        /** The long-pressed cell, which stays highlighted while its popup is open, as on Gboard. */
        private var heldSection = -1
        private var heldIndex = -1
        private var downX = 0f
        private var downY = 0f
        private var longPressed = false
        /** This view's offset in the popup's coordinates, taken when the popup opens. */
        private var popupDx = 0f
        private var popupDy = 0f
        private val gridLoc = IntArray(2)
        private val hostLoc = IntArray(2)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val longPress = Runnable { onLongPress() }

        init {
            // Corner mark for emoji with variants: a small right triangle, drawn translated per cell.
            val m = markSize
            mark.moveTo(m, 0f)
            mark.lineTo(m, m)
            mark.lineTo(0f, m)
            mark.close()
        }

        fun columnsFor(w: Int): Int = if (mode == Mode.EMOTICON) 3 else if (w < dp(310f)) 8 else 9

        fun rebuild() {
            layoutSections(if (width > 0) width else resources.displayMetrics.widthPixels)
            requestLayout()
            invalidate()
        }

        private fun layoutSections(w: Int) {
            columns = columnsFor(w)
            cellW = (w - gridPadX * 2f) / columns
            tops = IntArray(sections.size)
            var y = 0f
            sections.forEachIndexed { i, sec ->
                tops[i] = round(y).toInt()
                y += sectionH + rowsOf(sec) * rowH
            }
            total = round(y + dp(8f)).toInt()
            // Emoticons wider than their cell are drawn smaller.
            if (mode == Mode.EMOTICON) {
                val room = cellW - dp(10f)
                for (sec in sections) {
                    val scale = sec.textScale ?: continue
                    for (i in sec.items.indices) {
                        val tw = emoticonPaint.measureText(sec.items[i])
                        scale[i] = if (tw > room) room / tw else 1f
                    }
                }
            }
        }

        private fun rowsOf(sec: Section) = (sec.items.size + columns - 1) / columns

        fun sectionAt(scrollY: Int): Int {
            var s = 0
            for (i in tops.indices) if (tops[i] <= scrollY + 1) s = i else break
            return s
        }

        fun topOf(section: Int): Int = tops.getOrElse(section) { 0 }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            layoutSections(w)
            setMeasuredDimension(w, total)
        }

        private fun cellCenterX(col: Int) = gridPadX + (col + 0.5f) * cellW

        override fun onDraw(canvas: Canvas) {
            // Draw only what the scroll view shows: the display list is re-recorded on every scroll
            // step (see the scroll listener), so each frame records a few dozen glyphs, not thousands.
            val visTop = scroll.scrollY - rowH.toInt()
            clip.set(0, visTop, width, visTop + scroll.height + 2 * rowH.toInt())
            val emojiDy = baseline(emojiPaint, 0f) + emojiDrop
            val held = popup.isShowing
            for (si in sections.indices) {
                val sec = sections[si]
                val top = tops[si].toFloat()
                val rows = rowsOf(sec)
                val bottom = top + sectionH + rows * rowH
                if (bottom < clip.top || top > clip.bottom) continue
                if (top + sectionH >= clip.top) drawLabel(canvas, labelPaint, sec.title, top)
                if (rows == 0) continue
                val firstRow = ((clip.top - top - sectionH) / rowH).toInt().coerceAtLeast(0)
                val lastRow = ((clip.bottom - top - sectionH) / rowH).toInt().coerceAtMost(rows - 1)
                for (row in firstRow..lastRow) {
                    val cy = EmojiPanelLayout.rowTop(top, row, theme.density) + rowH / 2f
                    val start = row * columns
                    val end = min(sec.items.size, start + columns)
                    for (i in start until end) {
                        val cx = cellCenterX(i - start)
                        if ((si == pressedSection && i == pressedIndex) || (held && si == heldSection && i == heldIndex)) {
                            canvas.drawRoundRect(
                                EmojiPanelLayout.pressedTileLeft(gridPadX, cellW, i - start), cy - rowH / 2f,
                                EmojiPanelLayout.pressedTileRight(gridPadX, cellW, i - start), cy + rowH / 2f,
                                pressedRadius, pressedRadius, pressPaint,
                            )
                        }
                        val scale = sec.textScale
                        if (scale != null) {
                            val base = emoticonPaint.textSize
                            emoticonPaint.textSize = base * scale[i]
                            canvas.drawText(sec.items[i], cx, baseline(emoticonPaint, cy), emoticonPaint)
                            emoticonPaint.textSize = base
                        } else {
                            EmojiFont.drawInCell(canvas, sec.items[i], cx, cy + emojiDy, emojiPaint)
                            if (sec.cells?.get(i)?.hasVariants == true) {
                                canvas.save()
                                canvas.translate(
                                    EmojiPanelLayout.markRight(cx, theme.density) - markSize,
                                    EmojiPanelLayout.markBottom(cy, theme.density) - markSize,
                                )
                                canvas.drawPath(mark, markPaint)
                                canvas.restore()
                            }
                        }
                    }
                }
            }
        }

        private fun hit(x: Float, y: Float): Boolean {
            pressedSection = -1
            pressedIndex = -1
            if (sections.isEmpty()) return false
            val si = sectionAt(y.toInt())
            val inSec = y - tops[si] - sectionH
            if (inSec < 0f) return false
            val col = ((x - gridPadX) / cellW).toInt().coerceIn(0, columns - 1)
            val i = (inSec / rowH).toInt() * columns + col
            if (i !in sections[si].items.indices) return false
            pressedSection = si
            pressedIndex = i
            return true
        }

        private fun pressedCell(): EmojiCatalog.Cell? = sections.getOrNull(pressedSection)?.cells?.getOrNull(pressedIndex)

        private fun onLongPress() {
            val cell = pressedCell() ?: return
            if (!cell.hasVariants) return
            hostPopup()
            val host = popup.parent as? View ?: return
            longPressed = true
            parent?.requestDisallowInterceptTouchEvent(true)
            // The popup fills its host from (0, 0): its coordinates are the host's.
            getLocationInWindow(gridLoc)
            host.getLocationInWindow(hostLoc)
            popupDx = (gridLoc[0] - hostLoc[0]).toFloat()
            popupDy = (gridLoc[1] - hostLoc[1]).toFloat()
            val row = pressedIndex / columns
            val cx = cellCenterX(pressedIndex % columns)
            val rowTop = tops[pressedSection] + sectionH + row * rowH
            heldSection = pressedSection
            heldIndex = pressedIndex
            popup.show(
                cell, cellW,
                cx + popupDx, rowTop + popupDy,
                downX + popupDx, downY + popupDy,
                host.width.toFloat(), host.height.toFloat(),
            )
            haptic(HapticFeedbackConstants.LONG_PRESS)
        }

        fun onPopupDismissed() {
            heldSection = -1
            heldIndex = -1
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    longPressed = false
                    if (popup.isShowing) popup.dismiss()
                    if (hit(event.x, event.y)) {
                        listener.onKeyFeedback()
                        if (mode == Mode.EMOJI) handler.postDelayed(longPress, LONG_PRESS_MS)
                    }
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (longPressed) {
                        popup.track(event.x + popupDx, event.y + popupDy)
                    } else if (pressedSection >= 0 && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) {
                        handler.removeCallbacks(longPress)
                        pressedSection = -1
                        pressedIndex = -1
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (longPressed) {
                        popup.release(event.x + popupDx, event.y + popupDy)
                    } else if (pressedSection >= 0) {
                        val sec = sections[pressedSection]
                        commit(sec.items[pressedIndex], sec.cells?.getOrNull(pressedIndex))
                    }
                    pressedSection = -1
                    pressedIndex = -1
                    longPressed = false
                    invalidate()
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    if (longPressed) popup.dismiss()
                    pressedSection = -1
                    pressedIndex = -1
                    longPressed = false
                    invalidate()
                }
            }
            return true
        }
    }

    private fun labelPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = theme.keyMediumFace
        textSize = theme.sp(12f)
        // Gboard tracks its labels out: 1.5 px between the capitals at 36 px.
        letterSpacing = EmojiPanelLayout.labelTrackingEm(EmojiGlyphs.bundledMedium)
        // And, in the bundled face, its word gaps wider than the face's: 0.625 px more per space at 36 px.
        wordSpacing = textSize * EmojiPanelLayout.labelWordSpacingEm(EmojiGlyphs.bundledMedium)
        color = labelColor
    }

    /** Section label, its cap tops 25 px below the section top and its glyphs from x 38, like Gboard's. */
    private fun drawLabel(canvas: Canvas, paint: Paint, title: String, top: Float) {
        canvas.drawText(title, dp(EmojiPanelLayout.LABEL_X_DP), top + dp(EmojiPanelLayout.LABEL_BASELINE_DP), paint)
    }

    /** The current section's label, pinned to the top of the grid and pushed up by the next one. */
    @SuppressLint("ViewConstructor")
    private inner class StickyLabel : View(context) {
        private val paint = labelPaint()
        private val bg = Paint().apply { color = gridBg }

        override fun onTouchEvent(event: MotionEvent?) = false

        override fun onDraw(canvas: Canvas) {
            if (sections.isEmpty()) return
            val y = scroll.scrollY
            if (y <= 0) return
            val si = grid.sectionAt(y)
            val nextTop = if (si + 1 < sections.size) grid.topOf(si + 1) - y else Int.MAX_VALUE
            val shift = min(0f, nextTop - sectionH)
            if (shift <= -sectionH) return
            canvas.save()
            canvas.translate(0f, shift)
            // Leave the scroll view's thumb at the right edge uncovered.
            canvas.drawRect(0f, 0f, (width - scroll.verticalScrollbarWidth).toFloat(), sectionH, bg)
            drawLabel(canvas, paint, sections[si].title, 0f)
            canvas.restore()
        }
    }

    // Variant popup -----------------------------------------------------------------------------------

    /**
     * Skin tone and gender choices over a long-pressed emoji, like Gboard's: a rounded card in the
     * keyboard's background tone with a soft shadow, cells the size of the grid's, above the emoji
     * (reaching into the headroom band over the app) and centred on it. Nothing is preselected. Slide
     * onto one and lift to pick it, or lift without sliding and tap one; a tap anywhere else closes it.
     * The wrestlers and bunny-ear dancers put their three forms in the top row: the tone grid below
     * follows the form the finger is on, and a tap on another form only brings up its tones.
     *
     * It is laid over the whole [KeyboardFrame] ([KeyboardFrame.addPopup]) and draws in the frame's
     * coordinates; it stays GONE while closed and measures to nothing unless given an exact size.
     */
    @SuppressLint("ViewConstructor")
    private inner class VariantPopup : View(context), KeyboardFrame.Popup {
        var isShowing = false
            private set
        private var cell: EmojiCatalog.Cell? = null
        private var items: Array<String> = emptyArray()
        private var rects: Array<RectF> = emptyArray()
        private var hover = -1
        /** The cell's toneless forms in the top row, over one form's tones ([VariantLayout.formCount]). */
        private var formCount = 0
        /** Which of those forms the grid shows. */
        private var form = 0
        /** Whether the finger went down on the form already shown (a tap on it picks it). */
        private var downOnShownForm = false
        private var box: EmojiPanelLayout.PopupBox? = null
        private var boxCols = 1
        private val gesture = VariantPopupGesture(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
        private val card = RectF()
        private val pad = dp(EmojiPanelLayout.POPUP_PAD_DP)
        private val margin = dp(EmojiPanelLayout.POPUP_MARGIN_DP)
        private val radius = dp(EmojiPanelLayout.POPUP_RADIUS_DP)
        /** The slack round the card that still counts as on it, for a finger sliding off an edge cell. */
        private val slack = dp(14f)
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.background
            setShadowLayer(dp(2.2f), 0f, dp(1.7f), 0x33000000)
        }
        private val hoverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.blendARGB(theme.background, theme.ink, EmojiPanelLayout.PRESSED_INK)
        }
        /** Gboard's popup glyphs are the grid's size: 🙇 is 94 x 99 px at 1080 px on skin_tone__gboard. */
        private val fullTextSize = emojiTextSize(glyphPx)
        private val glyphDx = dp(EmojiPanelLayout.POPUP_GLYPH_DX_DP)
        private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = fullTextSize
            EmojiFont.registerSize(textSize)
        }
        private var downInside = -1

        init {
            visibility = GONE
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Nothing unless told exactly: a wrap-content parent must not grow to fit it.
            fun size(spec: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(spec) else 0
            setMeasuredDimension(size(widthMeasureSpec), size(heightMeasureSpec))
        }

        override fun touchBounds(out: Rect): Boolean {
            if (!isShowing) return false
            out.set(
                floor(card.left - slack).toInt(), floor(card.top - slack).toInt(),
                ceil(card.right + slack).toInt(), ceil(card.bottom + slack).toInt(),
            )
            return true
        }

        /**
         * Opens for the emoji whose cell, [gridCellW] wide, is centred at [anchorCx] with its top at
         * [anchorTop], for the finger at ([fingerX], [fingerY]) that long-pressed it. Coordinates are
         * this view's, which fills a host [hostW] x [hostH].
         */
        fun show(
            cell: EmojiCatalog.Cell,
            gridCellW: Float,
            anchorCx: Float,
            anchorTop: Float,
            fingerX: Float,
            fingerY: Float,
            hostW: Float,
            hostH: Float,
        ) {
            this.cell = cell
            val shape = VariantLayout.shape(cell.variants)
            val box = EmojiPanelLayout.variantPopup(
                anchorCx = anchorCx,
                anchorTop = anchorTop,
                rows = shape.rows,
                cols = shape.cols,
                cellW = EmojiPanelLayout.popupCellWidth(gridCellW),
                cellH = rowH,
                pad = pad,
                margin = margin,
                width = hostW,
                minTop = margin,
                maxBottom = hostH,
            )
            card.set(box.left, box.top, box.right, box.bottom)
            emojiPaint.textSize = fullTextSize * box.scale
            this.box = box
            boxCols = shape.cols
            formCount = VariantLayout.formCount(cell.variants)
            showForm(0)
            // Gboard marks nothing, not even the variant the grid shows.
            hover = -1
            gesture.start(fingerX, fingerY)
            isShowing = true
            visibility = VISIBLE
            invalidate()
        }

        /** Lays out the cells for form [index] (only a [formCount] cell has more than one). */
        private fun showForm(index: Int) {
            val c = cell ?: return
            val b = box ?: return
            form = index
            val rows = VariantLayout.rows(c.variants, index)
            val list = ArrayList<String>()
            val rectList = ArrayList<RectF>()
            rows.forEachIndexed { r, row ->
                val cy = b.cellCenterY(r)
                row.forEachIndexed { col, v ->
                    list.add(v)
                    val cx = b.cellCenterX(col, row.size, boxCols)
                    rectList.add(RectF(cx - b.cellW / 2f, cy - b.cellH / 2f, cx + b.cellW / 2f, cy + b.cellH / 2f))
                }
            }
            items = list.toTypedArray()
            rects = rectList.toTypedArray()
        }

        /** The finger is on cell [i] (-1: none); a form in the top row brings up its tones below. */
        private fun hoverOn(i: Int) {
            if (i in 0 until formCount && i != form) showForm(i)
            hover = i
            invalidate()
        }

        fun dismiss() {
            if (!isShowing) return
            isShowing = false
            cell = null
            box = null
            formCount = 0
            form = 0
            hover = -1
            visibility = GONE
            grid.onPopupDismissed()
        }

        private fun indexAt(x: Float, y: Float): Int {
            if (x < card.left - slack || x > card.right + slack || y < card.top - slack || y > card.bottom + slack) return -1
            var best = -1
            var bestD = Float.MAX_VALUE
            for (i in rects.indices) {
                val r = rects[i]
                val dx = x - r.centerX()
                val dy = y - r.centerY()
                val d = dx * dx + dy * dy
                if (d < bestD) { bestD = d; best = i }
            }
            return best
        }

        /** Finger still down from the long-press. */
        fun track(x: Float, y: Float) {
            if (!gesture.move(x, y)) return
            val i = indexAt(x, y)
            if (i != hover) hoverOn(i)
        }

        /** Finger lifted from the long-press: pick what it is on, or stay open for a tap. */
        fun release(x: Float, y: Float) {
            val i = indexAt(x, y)
            when (gesture.release(x, y, i)) {
                VariantPopupGesture.Release.PICK -> pick(i)
                VariantPopupGesture.Release.DISMISS -> dismiss()
                VariantPopupGesture.Release.STAY_OPEN -> { hover = -1; invalidate() }
            }
        }

        private fun pick(i: Int) {
            val c = cell
            val v = items.getOrNull(i)
            dismiss()
            if (c != null && v != null) {
                listener.onKeyFeedback()
                commit(v, c, fromPopup = true)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isShowing) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downInside = if (card.contains(event.x, event.y)) indexAt(event.x, event.y) else -1
                    if (downInside < 0) {
                        // A tap outside only closes the popup, like Gboard.
                        dismiss()
                        return true
                    }
                    downOnShownForm = downInside == form
                    hoverOn(downInside)
                }
                MotionEvent.ACTION_MOVE -> {
                    val i = indexAt(event.x, event.y)
                    if (i != hover) hoverOn(i)
                }
                MotionEvent.ACTION_UP -> {
                    val i = indexAt(event.x, event.y)
                    // A tap on another form only brings up its tones; a tap on the one shown picks it.
                    val formTap = i in 0 until formCount && !(i == downInside && downOnShownForm)
                    if (i >= 0 && !formTap) pick(i) else { hover = -1; invalidate() }
                }
                MotionEvent.ACTION_CANCEL -> { hover = -1; invalidate() }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            if (!isShowing) return
            canvas.drawRoundRect(card, radius, radius, cardPaint)
            val dy = baseline(emojiPaint, 0f) + emojiDrop
            for (i in items.indices) {
                val r = rects[i]
                if (i == hover) canvas.drawRoundRect(r, pressedRadius, pressedRadius, hoverPaint)
                EmojiFont.drawInCell(canvas, items[i], r.centerX() + glyphDx, r.centerY() + dy, emojiPaint, nudge = false)
            }
        }
    }

    // Bottom bar: ABC · search · Emoji · :-) · delete -------------------------------------------------

    /**
     * ABC and delete sit where Gboard puts its first and last items; search, Emoji and :-) are evenly
     * spaced between them ([EmojiPanelLayout.barCenters]), since Gboard's sticker and GIF tabs need
     * Google's content service. The selected tab is a filled accent stadium, the glyph in onAccent.
     */
    @SuppressLint("ViewConstructor")
    private inner class BottomBar : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        /** "ABC"'s fitted move right of its item's centre (bundled face only). */
        private val abcDx = EmojiPanelLayout.abcDxPx(EmojiGlyphs.bundledMedium) * glyphUnit
        private val abcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = theme.keyMediumFace
            textSize = theme.sp(15f)
            color = iconColor
            // The bundled medium face narrowed and emboldened to Gboard's letters ([EmojiPanelLayout.ABC_WIDTH]).
            textScaleX = EmojiGlyphs.mediumWidth(EmojiPanelLayout.ABC_WIDTH)
            if (EmojiGlyphs.bundledMedium) {
                style = Paint.Style.FILL_AND_STROKE
                strokeJoin = Paint.Join.ROUND
                strokeWidth = textSize * EmojiPanelLayout.ABC_STROKE_EM
            }
        }
        private val pill = RectF()
        private var centers = FloatArray(EmojiPanelLayout.BAR_ITEMS)
        private val selW = dp(EmojiPanelLayout.SELECTION_WIDTH_DP)
        private val selH = dp(EmojiPanelLayout.SELECTION_HEIGHT_DP)
        private var pressed = NONE
        /** Delete's press, timed as the keys' Delete ([DeleteHold]): a tap on release, a hold from 400 ms. */
        private val deleteHold = DeleteHold()
        private val repeat = object : Runnable {
            override fun run() {
                val r = deleteHold.fire(android.os.SystemClock.uptimeMillis())
                if (r == DeleteHold.NO_DELETE) return
                handler.postAtTime(this, deleteHold.nextAt)
                // Every other repeat, as the keys' held Delete (KeyboardView.deleteRepeatFeedback).
                if (DeleteHold.feedback(r) && listener.canDeleteBeforeCursor()) listener.onKeyFeedback(KeyFeedback.DELETE)
                listener.onDelete(r)
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            centers = EmojiPanelLayout.barCenters(w.toFloat(), theme.density, theme.metrics.scale)
        }

        private fun targetAt(x: Float): Int = EmojiPanelLayout.barItemAt(x, centers)

        private fun isSelected(item: Int) =
            (item == EmojiPanelLayout.BAR_EMOJI && mode == Mode.EMOJI) || (item == EmojiPanelLayout.BAR_EMOTICON && mode == Mode.EMOTICON)

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(theme.background)
            val cy = height / 2f
            for (item in 0 until EmojiPanelLayout.BAR_ITEMS) {
                val cx = centers[item]
                val selected = isSelected(item)
                if (selected || pressed == item) {
                    pill.set(cx - selW / 2f, cy - selH / 2f, cx + selW / 2f, cy + selH / 2f)
                    paint.color = if (selected) theme.accent else theme.pressedKey
                    canvas.drawRoundRect(pill, selH / 2f, selH / 2f, paint)
                }
                val fg = if (selected) theme.onAccent else iconColor
                when (item) {
                    EmojiPanelLayout.BAR_ABC ->
                        canvas.drawText("ABC", cx + abcDx, baseline(abcPaint, cy), abcPaint)
                    // Gboard's search glyph: 60 x 59 px of ink, 1 px under the bar's middle.
                    EmojiPanelLayout.BAR_SEARCH -> EmojiGlyphs.drawBarSearch(canvas, cx, cy + glyphUnit, glyphUnit, fg, iconPaint)
                    EmojiPanelLayout.BAR_EMOJI -> icons.drawSmileyOutline(canvas, cx, cy, dp(25.5f), fg)
                    EmojiPanelLayout.BAR_EMOTICON -> EmojiGlyphs.drawBarEmoticon(canvas, cx, cy, glyphUnit, fg, iconPaint)
                    // The keys' delete glyph, its optical centre 2.5 px right of the item's, as Gboard draws it.
                    else -> KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.DELETE, cx + 2.5f * glyphUnit, cy, glyphUnit, fg, iconPaint)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = targetAt(event.x)
                    listener.onKeyFeedback()
                    if (pressed == EmojiPanelLayout.BAR_DELETE) {
                        // Counted from when the down is handled, as the keys' first repeat is.
                        deleteHold.down(maxOf(android.os.SystemClock.uptimeMillis(), event.eventTime))
                        handler.postAtTime(repeat, deleteHold.nextAt)
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeat)
                    val target = pressed
                    pressed = NONE
                    invalidate()
                    if (target == EmojiPanelLayout.BAR_DELETE) {
                        // A tap deletes now, on its release wherever it lifts (as the keys' Delete);
                        // after a hold nothing more.
                        val r = if (event.actionMasked == MotionEvent.ACTION_UP) {
                            deleteHold.up()
                        } else {
                            deleteHold.cancel()
                            DeleteHold.NO_DELETE
                        }
                        if (r != DeleteHold.NO_DELETE) listener.onDelete(r)
                        listener.onDeleteRelease()
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP && targetAt(event.x) == target) {
                        when (target) {
                            EmojiPanelLayout.BAR_ABC -> listener.onEmojiClose()
                            EmojiPanelLayout.BAR_SEARCH -> listener.onEmojiSearchStart()
                            EmojiPanelLayout.BAR_EMOJI -> setMode(Mode.EMOJI)
                            EmojiPanelLayout.BAR_EMOTICON -> setMode(Mode.EMOTICON)
                        }
                    }
                }
            }
            return true
        }
    }

    /** Filled category glyphs and the bar's smiley, drawn from our own shapes on a 24-unit grid. */
    private class PanelIcons {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()
        private val oval = RectF()

        private fun begin(canvas: Canvas, cx: Float, cy: Float, size: Float) {
            canvas.save()
            canvas.translate(cx - size / 2f, cy - size / 2f)
            canvas.scale(size / 24f, size / 24f)
        }

        fun drawSmileyOutline(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
            begin(canvas, cx, cy, size)
            stroke.color = color
            stroke.strokeWidth = 1.9f
            canvas.drawCircle(12f, 12f, 9.6f, stroke)
            fill.color = color
            oval.set(7.9f, 7.7f, 10.3f, 10.9f); canvas.drawOval(oval, fill)
            oval.set(13.7f, 7.7f, 16.1f, 10.9f); canvas.drawOval(oval, fill)
            path.reset()
            path.moveTo(7.3f, 13.4f)
            path.lineTo(16.7f, 13.4f)
            oval.set(7.3f, 9.1f, 16.7f, 17.9f)
            path.arcTo(oval, 0f, 180f, false)
            path.close()
            canvas.drawPath(path, fill)
            canvas.restore()
        }

        /** Tab icons: 0 recent, 1 smileys, 2 people, 3 animals (a monkey face), 4 food, 5 travel, 6 activities, 7 objects, 8 symbols, 9 flags. */
        fun drawTab(canvas: Canvas, tab: Int, cx: Float, cy: Float, size: Float, color: Int, cut: Int) {
            begin(canvas, cx, cy, size)
            fill.color = color
            stroke.color = color
            stroke.strokeWidth = 2.2f
            when (tab) {
                0 -> { // clock
                    canvas.drawCircle(12f, 12f, 10f, fill)
                    stroke.color = cut
                    stroke.strokeWidth = 2f
                    path.reset()
                    path.moveTo(12f, 6.6f); path.lineTo(12f, 12.4f); path.lineTo(15.6f, 14.6f)
                    canvas.drawPath(path, stroke)
                }
                1 -> { // smiley
                    canvas.drawCircle(12f, 12f, 10f, fill)
                    fill.color = cut
                    oval.set(7.9f, 7.4f, 10.4f, 10.8f); canvas.drawOval(oval, fill)
                    oval.set(13.6f, 7.4f, 16.1f, 10.8f); canvas.drawOval(oval, fill)
                    path.reset()
                    path.moveTo(7.2f, 13.3f); path.lineTo(16.8f, 13.3f)
                    oval.set(7.2f, 9.1f, 16.8f, 17.9f)
                    path.arcTo(oval, 0f, 180f, false)
                    path.close()
                    canvas.drawPath(path, fill)
                }
                2 -> { // person waving: upright, one arm raised in a hook, the other angled down
                    canvas.drawCircle(12.22f, 4f, 2.01f, fill)
                    // Torso to the hips, then two legs with a gap between them.
                    canvas.drawRect(9.27f, 7.02f, 15.18f, 16f, fill)
                    canvas.drawRect(9.27f, 15.9f, 11.18f, 21.99f, fill)
                    canvas.drawRect(13.27f, 15.9f, 15.18f, 21.99f, fill)
                    // Arms: square-cut where they end, rounded where they meet the shoulders.
                    stroke.strokeCap = Paint.Cap.BUTT
                    stroke.strokeWidth = 2f
                    path.reset()
                    path.moveTo(5.16f, 1.98f); path.quadTo(5.79f, 7.78f, 11.74f, 8.07f)
                    canvas.drawPath(path, stroke)
                    canvas.drawCircle(11.74f, 8.07f, 1f, fill)
                    canvas.drawLine(14.67f, 8.09f, 19.91f, 13.25f, stroke)
                    canvas.drawCircle(14.67f, 8.09f, 1f, fill)
                    stroke.strokeCap = Paint.Cap.ROUND
                }
                3 -> { // monkey face: round ears at the sides, a crown and a wide lower face
                    // Fitted so the slice that peeks past a 360 dp edge (from x 1070 at 1080 px, the left
                    // ear and cheek) lands where Gboard's animal tab does.
                    canvas.drawCircle(5.26f, 13.34f, 3.03f, fill)
                    canvas.drawCircle(18.74f, 13.34f, 3.03f, fill)
                    fill.color = cut
                    canvas.drawCircle(5.56f, 13.34f, 1.16f, fill)
                    canvas.drawCircle(18.44f, 13.34f, 1.16f, fill)
                    fill.color = color
                    canvas.drawCircle(12f, 9.6f, 5.5f, fill)
                    oval.set(3.76f, 13.32f, 20.24f, 21.52f); canvas.drawOval(oval, fill)
                    fill.color = cut
                    oval.set(8.45f, 10.95f, 10.55f, 13.45f); canvas.drawOval(oval, fill)
                    oval.set(13.45f, 10.95f, 15.55f, 13.45f); canvas.drawOval(oval, fill)
                    oval.set(10.7f, 15.9f, 13.3f, 17.7f); canvas.drawOval(oval, fill)
                }
                4 -> { // cup on a saucer
                    path.reset()
                    path.moveTo(4f, 6f); path.lineTo(16f, 6f); path.lineTo(16f, 13f)
                    path.cubicTo(16f, 15.8f, 13.8f, 18f, 11f, 18f); path.lineTo(9f, 18f)
                    path.cubicTo(6.2f, 18f, 4f, 15.8f, 4f, 13f)
                    path.close()
                    canvas.drawPath(path, fill)
                    stroke.strokeWidth = 2f
                    oval.set(14.4f, 7.6f, 20.4f, 13.6f)
                    canvas.drawArc(oval, -90f, 180f, false, stroke)
                    canvas.drawLine(3.4f, 20.6f, 18.6f, 20.6f, stroke)
                }
                5 -> { // car
                    path.reset()
                    path.moveTo(6.4f, 5f); path.lineTo(17.6f, 5f); path.lineTo(20f, 11.4f); path.lineTo(20f, 19f)
                    path.lineTo(17.4f, 19f); path.lineTo(17.4f, 17.4f); path.lineTo(6.6f, 17.4f); path.lineTo(6.6f, 19f)
                    path.lineTo(4f, 19f); path.lineTo(4f, 11.4f)
                    path.close()
                    canvas.drawPath(path, fill)
                    fill.color = cut
                    path.reset()
                    path.moveTo(7.6f, 7f); path.lineTo(16.4f, 7f); path.lineTo(17.8f, 10.8f); path.lineTo(6.2f, 10.8f)
                    path.close()
                    canvas.drawPath(path, fill)
                    canvas.drawCircle(7.6f, 14.1f, 1.5f, fill)
                    canvas.drawCircle(16.4f, 14.1f, 1.5f, fill)
                }
                6 -> { // ball
                    canvas.drawCircle(12f, 12f, 10f, fill)
                    stroke.color = cut
                    stroke.strokeWidth = 1.5f
                    canvas.drawLine(2f, 12f, 22f, 12f, stroke)
                    canvas.drawLine(12f, 2f, 12f, 22f, stroke)
                    oval.set(-3.2f, 4.2f, 8.6f, 19.8f); canvas.drawArc(oval, -60f, 120f, false, stroke)
                    oval.set(15.4f, 4.2f, 27.2f, 19.8f); canvas.drawArc(oval, 120f, 120f, false, stroke)
                }
                7 -> { // light bulb
                    path.reset()
                    path.moveTo(12f, 2.4f)
                    path.cubicTo(7.8f, 2.4f, 5f, 5.6f, 5f, 9.4f)
                    path.cubicTo(5f, 12f, 6.4f, 13.8f, 8.4f, 15.2f)
                    path.lineTo(8.4f, 17.4f); path.lineTo(15.6f, 17.4f); path.lineTo(15.6f, 15.2f)
                    path.cubicTo(17.6f, 13.8f, 19f, 12f, 19f, 9.4f)
                    path.cubicTo(19f, 5.6f, 16.2f, 2.4f, 12f, 2.4f)
                    path.close()
                    canvas.drawPath(path, fill)
                    oval.set(9f, 19f, 15f, 21.8f)
                    canvas.drawRoundRect(oval, 1.2f, 1.2f, fill)
                }
                8 -> { // heart
                    path.reset()
                    path.moveTo(12f, 21f)
                    path.cubicTo(5.8f, 15.8f, 2f, 12.4f, 2f, 8.2f)
                    path.cubicTo(2f, 5.2f, 4.4f, 3f, 7.2f, 3f)
                    path.cubicTo(9.2f, 3f, 11f, 4.1f, 12f, 5.8f)
                    path.cubicTo(13f, 4.1f, 14.8f, 3f, 16.8f, 3f)
                    path.cubicTo(19.6f, 3f, 22f, 5.2f, 22f, 8.2f)
                    path.cubicTo(22f, 12.4f, 18.2f, 15.8f, 12f, 21f)
                    path.close()
                    canvas.drawPath(path, fill)
                }
                else -> { // flag
                    stroke.strokeWidth = 2.4f
                    canvas.drawLine(5.4f, 3f, 5.4f, 21.4f, stroke)
                    path.reset()
                    path.moveTo(6.4f, 3.4f)
                    path.cubicTo(9.6f, 2.2f, 12.4f, 5.6f, 15.6f, 4.6f)
                    path.cubicTo(17f, 4.2f, 18.2f, 3.6f, 19.6f, 3.4f)
                    path.lineTo(19.6f, 13.2f)
                    path.cubicTo(18.2f, 13.4f, 17f, 14f, 15.6f, 14.4f)
                    path.cubicTo(12.4f, 15.4f, 9.6f, 12f, 6.4f, 13.2f)
                    path.close()
                    canvas.drawPath(path, fill)
                }
            }
            canvas.restore()
        }
    }

    private companion object {
        const val TITLE_M = "m"
        /** o, dotless j and dotless i: their dots are drawn as Gboard's ([EmojiPanelLayout.TitleFit]). */
        const val TITLE_REST = "o\u0237\u0131"
        /** The pill's "Search" as drawn with the bundled face: the h on its own, taller. */
        const val HINT_HEAD = "Searc"
        const val HINT_TAIL = "h"
        const val TABS = 10
        const val NONE = -1
        const val BACK = -2
        const val SEARCH = -3
        const val RECENT_ROWS = 3
        const val LONG_PRESS_MS = 300L
    }
}

/**
 * The emoji panel's and emoji search's own glyphs, drawn as Frog's vector paths fitted to the ink
 * of Gboard's at 1080 px (reference pixels, 3 units = 1 dp, as in [KeyGlyphs]), each centred on its
 * ink. Paths are built once, so drawing allocates nothing.
 */
internal object EmojiGlyphs {
    /**
     * Gboard sets its labels in the device's Google Sans Text; where that is missing, the bundled
     * Google Sans Flex is stretched by these factors to the same widths ("Emoji", "Search emoji",
     * the pill's "Search").
     */
    const val TITLE_WIDTH = 0.96f
    const val SEARCH_TITLE_WIDTH = 0.98f
    const val SEARCH_HINT_WIDTH = EmojiPanelLayout.HINT_WIDTH

    private val systemRegular by lazy { Typeface.create("google-sans-text", Typeface.NORMAL) != Typeface.DEFAULT }
    private val systemMedium by lazy { Typeface.create("google-sans-text-medium", Typeface.NORMAL) != Typeface.DEFAULT }

    /** [bundled] when labels fall back to the bundled regular face, else 1. */
    fun regularWidth(bundled: Float) = if (systemRegular) 1f else bundled

    /** [bundled] when labels fall back to the bundled medium face, else 1. */
    fun mediumWidth(bundled: Float) = if (systemMedium) 1f else bundled

    /** Whether titles fall back to the bundled medium face (and so take [EmojiPanelLayout.TitleFit]). */
    val bundledMedium: Boolean get() = !systemMedium

    /** Whether labels fall back to the bundled regular face (fitted letters: the pill's h, the query's width). */
    val bundledRegular: Boolean get() = !systemRegular

    private const val STROKE = 6f

    /** ←: a 2 dp shaft and two arms meeting in a mitred point, 48 px of ink. */
    private val back = Path().apply {
        moveTo(2.1f, -21.9f)
        lineTo(-20f, 0f)
        lineTo(2.1f, 21.9f)
        moveTo(-20f, 0f)
        lineTo(24f, 0f)
    }

    private const val MAGNIFIER_STROKE = 6.05f

    /**
     * A magnifier with 52 px of ink: a ring and a handle cut square at 45 degrees. Round 7: the ring
     * 16.4 px and the stroke [MAGNIFIER_STROKE], fitted to emoji_search__gboard's field glyph (squared
     * error 18.6 -> 10.6); the header pill's magnifier was 1.4-2.7% light the same way.
     */
    private val magnifier = Path().apply {
        addCircle(-6.75f, -6.75f, 16.4f, Path.Direction.CW)
        moveTo(4.7f, 4.7f)
        lineTo(24f, 24f)
    }

    /**
     * The bottom bar's search: a square outline whose top-right corner gives way to a small
     * magnifier, with a gap round the magnifier (60 x 59 px of ink). Filled.
     */
    private val barSearch = Path().apply {
        val outline = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.BUTT
        }
        val ringX = 10.2f
        val ringY = -15.7f
        val square = Path().apply { addRoundRect(RectF(-26.5f, -20f, 20.5f, 27f), 1.5f, 1.5f, Path.Direction.CW) }
        outline.getFillPath(square, this)
        // The gap: 6 px round the ring and along the handle.
        val halo = Path().apply { addCircle(ringX, ringY, 19.2f, Path.Direction.CW) }
        val band = Path()
        outline.strokeWidth = 17.6f
        outline.getFillPath(Path().apply { moveTo(ringX, ringY); lineTo(ringX + 30f, ringY + 30f) }, band)
        halo.op(band, Path.Op.UNION)
        op(halo, Path.Op.DIFFERENCE)
        // The magnifier itself.
        outline.strokeWidth = STROKE
        val ring = Path()
        outline.getFillPath(Path().apply { addCircle(ringX, ringY, 10.3f, Path.Direction.CW) }, ring)
        val handle = Path()
        outline.getFillPath(Path().apply { moveTo(ringX + 7.3f, ringY + 7.3f); lineTo(27.7f, 1.8f) }, handle)
        op(ring, Path.Op.UNION)
        op(handle, Path.Op.UNION)
    }

    /**
     * ✕ for the clear button: arms 4.72 px wide reaching 9.75 px out each way, on a 22.4 px disc.
     * Fitted to emoji_search__gboard (both themes): the ✕ was 7.5% light and the disc 0.6 px wide;
     * at 4.5 px the arms still carried 5% less ink than Gboard's (193 vs 203 light, 148 vs 156 dark).
     */
    private val cross = Path().apply {
        moveTo(-9.75f, -9.75f); lineTo(9.75f, 9.75f)
        moveTo(9.75f, -9.75f); lineTo(-9.75f, 9.75f)
    }
    private const val CLEAR_RADIUS = 22.4f
    private const val CROSS_STROKE = 4.72f

    /** The bar's ')': the outer oval less the inner one, between the two rays, with round ends. */
    private val emoticonParen = Path().apply {
        addOval(
            RectF(
                EmojiPanelLayout.EMOTICON_PAREN_OUTER_CX - EmojiPanelLayout.EMOTICON_PAREN_OUTER_RX, -EmojiPanelLayout.EMOTICON_PAREN_OUTER_RY,
                EmojiPanelLayout.EMOTICON_PAREN_OUTER_CX + EmojiPanelLayout.EMOTICON_PAREN_OUTER_RX, EmojiPanelLayout.EMOTICON_PAREN_OUTER_RY,
            ),
            Path.Direction.CW,
        )
        val inner = Path().apply {
            addOval(
                RectF(
                    EmojiPanelLayout.EMOTICON_PAREN_INNER_CX - EmojiPanelLayout.EMOTICON_PAREN_INNER_RX, -EmojiPanelLayout.EMOTICON_PAREN_INNER_RY,
                    EmojiPanelLayout.EMOTICON_PAREN_INNER_CX + EmojiPanelLayout.EMOTICON_PAREN_INNER_RX, EmojiPanelLayout.EMOTICON_PAREN_INNER_RY,
                ),
                Path.Direction.CW,
            )
        }
        op(inner, Path.Op.DIFFERENCE)
        // The wedge between the rays, reaching well past the ink.
        val w = EmojiPanelLayout.emoticonParenWedge()
        val wedge = Path().apply {
            moveTo(w[0], w[1])
            lineTo(w[2], w[3])
            lineTo(w[4], w[5])
            close()
        }
        op(wedge, Path.Op.INTERSECT)
        val ends = Path().apply {
            addCircle(EmojiPanelLayout.EMOTICON_PAREN_END_X, -EmojiPanelLayout.EMOTICON_PAREN_END_Y, EmojiPanelLayout.EMOTICON_PAREN_END_RADIUS, Path.Direction.CW)
            addCircle(EmojiPanelLayout.EMOTICON_PAREN_END_X, EmojiPanelLayout.EMOTICON_PAREN_END_Y, EmojiPanelLayout.EMOTICON_PAREN_END_RADIUS, Path.Direction.CW)
        }
        op(ends, Path.Op.UNION)
    }

    private fun begin(canvas: Canvas, cx: Float, cy: Float, unit: Float, color: Int, paint: Paint) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(unit, unit)
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = STROKE
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER
    }

    private fun end(canvas: Canvas, paint: Paint) {
        canvas.restore()
        paint.style = Paint.Style.FILL
    }

    fun drawBack(canvas: Canvas, cx: Float, cy: Float, unit: Float, color: Int, paint: Paint) {
        begin(canvas, cx, cy, unit, color, paint)
        canvas.drawPath(back, paint)
        end(canvas, paint)
    }

    fun drawMagnifier(canvas: Canvas, cx: Float, cy: Float, unit: Float, color: Int, paint: Paint) {
        begin(canvas, cx, cy, unit, color, paint)
        paint.strokeWidth = MAGNIFIER_STROKE
        canvas.drawPath(magnifier, paint)
        end(canvas, paint)
    }

    fun drawBarSearch(canvas: Canvas, cx: Float, cy: Float, unit: Float, color: Int, paint: Paint) {
        begin(canvas, cx, cy, unit, color, paint)
        paint.style = Paint.Style.FILL
        canvas.drawPath(barSearch, paint)
        end(canvas, paint)
    }

    /**
     * The bottom bar's ':-)' tab, Frog's own drawing of Gboard's (56 x 60 px of ink centred on the
     * item): two dots, a square-ended dash and a tapering ')' ([EmojiPanelLayout] EMOTICON_*).
     */
    fun drawBarEmoticon(canvas: Canvas, cx: Float, cy: Float, unit: Float, color: Int, paint: Paint) {
        begin(canvas, cx, cy, unit, color, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(EmojiPanelLayout.EMOTICON_DOT_X, EmojiPanelLayout.EMOTICON_DOT_TOP_Y, EmojiPanelLayout.EMOTICON_DOT_RADIUS, paint)
        canvas.drawCircle(EmojiPanelLayout.EMOTICON_DOT_X, EmojiPanelLayout.EMOTICON_DOT_BOTTOM_Y, EmojiPanelLayout.EMOTICON_DOT_RADIUS, paint)
        canvas.drawRect(
            EmojiPanelLayout.EMOTICON_DASH_LEFT, EmojiPanelLayout.EMOTICON_DASH_TOP,
            EmojiPanelLayout.EMOTICON_DASH_RIGHT, EmojiPanelLayout.EMOTICON_DASH_BOTTOM, paint,
        )
        canvas.drawPath(emoticonParen, paint)
        end(canvas, paint)
    }

    /** The search field's clear button: a 45 px disc in [color] with a ✕ cut out in [cut]. */
    fun drawClear(canvas: Canvas, cx: Float, cy: Float, unit: Float, color: Int, cut: Int, paint: Paint) {
        begin(canvas, cx, cy, unit, color, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(0f, 0f, CLEAR_RADIUS, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = CROSS_STROKE
        paint.color = cut
        canvas.drawPath(cross, paint)
        end(canvas, paint)
    }
}

/**
 * The height of 😀's getTextBounds at text size 100 in the system emoji font, measured once per
 * process (a view built later reuses it).
 */
private val emojiBoundsAt100: Int by lazy {
    val r = Rect()
    Paint().apply { textSize = 100f }.getTextBounds("😀", 0, 2, r)
    r.height()
}

/**
 * Text size at which the system emoji font lays out an emoji [glyph] px tall
 * ([EmojiPanelLayout.emojiTextSize]): the panel's grid and skin-tone popup and the search results.
 * Their paints keep it (measuring, placements, baseline); [EmojiFont.drawInCell] rasterises the
 * glyph at [EmojiPanelLayout.glyphDrawSize] of it.
 */
internal fun emojiTextSize(glyph: Float): Float = EmojiPanelLayout.emojiTextSize(glyph, emojiBoundsAt100)
