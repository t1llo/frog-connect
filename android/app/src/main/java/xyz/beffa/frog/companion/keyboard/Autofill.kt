package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.inline.InlineContentView
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import xyz.beffa.frog.companion.R
import kotlin.math.roundToInt

/**
 * Password managers (Bitwarden, 1Password, Google Password Manager…) in the strip, as on Gboard. On
 * Android 11+ the autofill service hands its suggestions to the keyboard, which shows them as chips
 * above the keys; tapping one fills the login. The chips are drawn by the autofill service in our
 * style, so the keyboard never sees the passwords.
 *
 * The row leads with the strip's chip when one is on offer ([setLeadingChip]): Gboard's masked clip chip
 * stays in a password field whose logins Frog shows, drawn by the strip's own renderer
 * ([Strip.drawChipFace]), so it is the CHIP mode's face; the logins follow [CHIP_GAP_DP] after it. The
 * group is centred on the strip and, when it overflows, starts at the row's start and scrolls
 * ([AutofillLayout.rowStart]).
 */
@SuppressLint("ViewConstructor")
class AutofillRow(
    context: Context,
    private val theme: KeyboardTheme,
    passwordField: Boolean = false,
) : HorizontalScrollView(context) {
    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        // Centred across by its start padding ([onMeasure]), so an overflowing group starts at the start.
        gravity = Gravity.CENTER_VERTICAL
    }

    /** The cell that draws the strip's chip before the logins ([setLeadingChip]); made on first use. */
    private var lead: LeadChip? = null

    /**
     * A text password field: the strip has no side buttons there, so the row reaches
     * [AutofillLayout.PASSWORD_SIDE_DP] from its edges instead of [AutofillLayout.SIDE_DP].
     */
    var passwordField: Boolean = passwordField
        set(value) {
            if (field == value) return
            field = value
            val lp = layoutParams as? MarginLayoutParams ?: return
            val side = AutofillLayout.side(theme.density, theme.stripControlScale, value)
            lp.marginStart = side
            lp.marginEnd = side
            layoutParams = lp
        }

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = OVER_SCROLL_NEVER
        addView(row, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        visibility = GONE
    }

    val showing get() = visibility == VISIBLE

    /** Shows [views] in order, pinned ones (a service's own button, such as "open vault") last. */
    fun show(views: List<View>) {
        row.removeAllViews()
        lead?.let { if (it.chip != null) row.addView(it, leadParams()) }
        for (v in views) {
            // Keep the size the autofill service rendered the chip at (set on the inflated view): an
            // InlineContentView measured as WRAP_CONTENT fills the whole row and draws its chip in the
            // top left corner instead of the middle.
            val rendered = v.layoutParams
            row.addView(
                v,
                LinearLayout.LayoutParams(
                    rendered?.width?.takeIf { it > 0 } ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    rendered?.height?.takeIf { it > 0 } ?: AutofillLayout.chipHeight(theme.density, theme.stripControlScale),
                ),
            )
        }
        spaceOut()
        visibility = if (views.isEmpty()) GONE else VISIBLE
        scrollTo(0, 0)
    }

    fun clear() = show(emptyList())

    /**
     * Leads the row with [chip], the strip's chip while the logins show ([StripModeRules.autofillLead]),
     * drawn by [strip] as in its CHIP mode; null takes it away. A tap pastes as the strip's chip does.
     */
    fun setLeadingChip(chip: Strip.Chip?, strip: Strip) {
        var cell = lead
        if (chip == null) {
            if (cell?.parent != null) {
                row.removeView(cell)
                spaceOut()
                scrollTo(0, 0)
            }
            cell?.chip = null
            return
        }
        if (cell == null || cell.strip !== strip) {
            if (cell?.parent != null) row.removeView(cell)
            cell = LeadChip(context, theme, strip)
            lead = cell
        }
        cell.chip = chip
        if (cell.parent == null) {
            row.addView(cell, 0, leadParams())
            spaceOut()
            scrollTo(0, 0)
        }
    }

    private fun leadParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        AutofillLayout.chipHeight(theme.density, theme.stripControlScale),
    )

    /** [CHIP_GAP_DP] (scaled like the chips) between every two cells, none outside them. */
    private fun spaceOut() {
        val gap = (theme.dp(CHIP_GAP_DP) * theme.stripControlScale).toInt()
        for (i in 0 until row.childCount) {
            val lp = row.getChildAt(i).layoutParams as? LinearLayout.LayoutParams ?: continue
            lp.leftMargin = if (i == 0) 0 else gap
            lp.rightMargin = 0
        }
        row.requestLayout()
    }

    /** Puts the group where [AutofillLayout.rowStart] says: centred on the strip, else from the row's start. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        var content = 0
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as? MarginLayoutParams
            content += c.measuredWidth + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
        }
        val lp = layoutParams as? MarginLayoutParams
        val side = lp?.leftMargin ?: 0
        val strip = measuredWidth + side + (lp?.rightMargin ?: 0)
        val start = (AutofillLayout.rowStart(strip, content, side) - side).coerceAtLeast(0)
        if (row.paddingLeft != start) {
            row.setPadding(start, 0, 0, 0)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    companion object {
        /**
         * Where the row sits in the strip box: one chip tall, centred on the strip's content row like
         * the clip chip (Gboard's slot: y 1533 to 1628 at 1080 px), between the side buttons, or
         * [AutofillLayout.PASSWORD_SIDE_DP] from the edges in a [passwordField], which has none. One-handed
         * the row drops like the bar's round buttons ([OneHandedGeometry.barRowCenter]). One-handed and
         * floating, the chip and the side buttons shrink by [KeyboardTheme.stripControlScale], so the row
         * does too.
         */
        fun layoutParams(theme: KeyboardTheme, passwordField: Boolean = false): FrameLayout.LayoutParams {
            val k = theme.stripControlScale
            val chipH = AutofillLayout.chipHeight(theme.density, k)
            val rowCenter = OneHandedGeometry.barRowCenter(theme.stripRowCenter, theme.widthDpOverride != null)
            val side = AutofillLayout.side(theme.density, k, passwordField)
            return FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, chipH).apply {
                topMargin = AutofillLayout.chipTop(rowCenter, chipH)
                marginStart = side
                marginEnd = side
            }
        }

        /**
         * What we ask autofill services for: up to six chips in Frog's style, as tall as the clip chip
         * (32 dp, 8 dp corners, key fill, regular text in ink, all scaled like it one-handed and
         * floating) and at most as wide as the row between the side buttons (or, in a [passwordField],
         * between its narrow insets), less the [leadPx] wide chip the row leads with ([setLeadingChip]) and
         * its gap, so the first login fits beside it. [stripWidth] is the strip's laid-out width (the floating
         * card's, not the screen's); 0 when it is not laid out yet.
         */
        @RequiresApi(Build.VERSION_CODES.R)
        fun request(
            context: Context,
            theme: KeyboardTheme,
            stripWidth: Int = 0,
            passwordField: Boolean = false,
            leadPx: Int = 0,
        ): InlineSuggestionsRequest {
            val k = theme.stripControlScale
            val pad = (theme.dp(12f) * k).toInt()
            // The shape is white; the tint makes it the key colour of whatever theme is on.
            fun background() = Icon.createWithResource(context, R.drawable.keyboard_chip).setTint(theme.key)
            val chip = ViewStyle.Builder()
                .setBackground(background())
                .setPadding(pad, 0, pad, 0)
                .build()
            val style = InlineSuggestionUi.newStyleBuilder()
                .setSingleIconChipStyle(
                    ViewStyle.Builder()
                        .setBackground(background())
                        .setPadding(0, 0, 0, 0)
                        .build(),
                )
                .setChipStyle(chip)
                .setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, (theme.dp(6f) * k).toInt(), 0).build())
                .setTitleStyle(
                    TextViewStyle.Builder().setTextColor(theme.ink).setTextSize(AutofillLayout.TITLE_SP * k)
                        .setTypeface(chipFamily, Typeface.NORMAL).build(),
                )
                .setSubtitleStyle(
                    TextViewStyle.Builder().setLayoutMargin((theme.dp(6f) * k).toInt(), 0, 0, 0)
                        .setTextColor(theme.muted).setTextSize(12f * k).setTypeface(chipFamily, Typeface.NORMAL).build(),
                )
                .build()
            val styles = UiVersions.newStylesBuilder().addStyle(style).build()
            val height = AutofillLayout.chipHeight(theme.density, k)
            val width = if (stripWidth > 0) {
                stripWidth
            } else {
                // Not laid out yet: the screen, or the floating card's default share of it.
                val screen = context.resources.displayMetrics.widthPixels
                if (theme.floating) (screen * FloatingGeometry.WIDTH_FRACTION).roundToInt() else screen
            }
            val maxWidth = AutofillLayout.maxChipWidth(width, theme.density, k, passwordField, leadPx)
            val spec = InlinePresentationSpec.Builder(Size((theme.dp(48f) * k).toInt(), height), Size(maxWidth, height))
                .setStyle(styles)
                .build()
            return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(MAX).build()
        }

        /** Inflates every suggestion, then calls [done] on the main thread with the views in strip order. */
        @RequiresApi(Build.VERSION_CODES.R)
        fun inflate(context: Context, suggestions: List<InlineSuggestion>, done: (List<View>) -> Unit) {
            if (suggestions.isEmpty()) {
                done(emptyList())
                return
            }
            val ordered = suggestions.sortedBy { it.info.isPinned }
            val views = arrayOfNulls<InlineContentView>(ordered.size)
            var left = ordered.size
            ordered.forEachIndexed { i, s ->
                val size = Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                runCatching {
                    s.inflate(context, size, context.mainExecutor) { view ->
                        views[i] = view
                        if (--left == 0) done(views.filterNotNull())
                    }
                }.onFailure {
                    if (--left == 0) done(views.filterNotNull())
                }
            }
        }

        private const val MAX = 6

        /** [AutofillLayout.chipFamily] for this phone. */
        private val chipFamily: String by lazy {
            AutofillLayout.chipFamily(Typeface.create(AutofillLayout.CLIP_CHIP_FAMILY, Typeface.NORMAL) != Typeface.DEFAULT)
        }
        /** Space between two chips, and between the leading chip and the first login. */
        const val CHIP_GAP_DP = 8f
    }
}

/**
 * The strip's chip at the head of a password manager's row ([AutofillRow.setLeadingChip]): [strip] draws
 * its face ([Strip.drawChipFace]) on the rows CHIP mode puts it on, whatever this cell's place in the
 * row, and a tap is a tap on the strip's chip ([Strip.tapChipFace]).
 */
@SuppressLint("ViewConstructor")
private class LeadChip(context: Context, private val theme: KeyboardTheme, val strip: Strip) : View(context) {
    var chip: Strip.Chip? = null
        set(value) {
            if (field == value) return
            field = value
            contentDescription = when {
                value == null -> null
                value.kind == Strip.ChipKind.UNDO -> "Undo"
                value.masked -> "Paste hidden clipboard text"
                else -> "Paste from clipboard"
            }
            requestLayout()
            invalidate()
        }

    /** The finger is on the face: drawn pressed, as the strip's chip is. */
    private var down = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** The strip's width changed (its first layout, a resize): the face's width follows it. */
    private val remeasure = Runnable { requestLayout() }

    init {
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        strip.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) post(remeasure)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val c = chip
        val w = if (c == null) 0 else strip.chipFaceWidth(c).toInt()
        setMeasuredDimension(w, getDefaultSize(suggestedMinimumHeight, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val c = chip ?: return
        strip.drawChipFace(canvas, c, 0f, faceCenterY(), down)
    }

    /**
     * The centre line of the face in this cell: CHIP mode's ([Strip.chipFaceCenterY]) less how far below
     * the strip's top this cell sits, so the face lands on the same whole-pixel rows.
     */
    private fun faceCenterY(): Float {
        val common = strip.parent ?: return height / 2f
        var dy = 0
        var v: View = this
        while (true) {
            dy += v.top
            val p = v.parent
            if (p === common) break
            v = p as? View ?: return height / 2f
        }
        return strip.chipFaceCenterY - (dy - strip.top)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (chip == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = true
                if (theme.vibrateEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            MotionEvent.ACTION_MOVE -> {
                val slop = theme.dp(6f)
                if (event.x < -slop || event.x > width + slop || event.y < -slop || event.y > height + slop) down = false
            }
            MotionEvent.ACTION_UP -> {
                val tapped = down
                down = false
                if (tapped) performClick()
            }
            MotionEvent.ACTION_CANCEL -> down = false
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        strip.tapChipFace()
        return true
    }
}

/** The password-manager row's placement and text style, pure so they are tested on the JVM. */
object AutofillLayout {
    /** The chip text's size: the clip chip's ([StripGeometry.CHIP_TEXT_SP], Gboard's 14.9 sp). */
    const val TITLE_SP = StripGeometry.CHIP_TEXT_SP

    /** The clip chip's face as a system family: Google Sans Text, on Pixels. */
    const val CLIP_CHIP_FAMILY = "google-sans-text"
    const val SYSTEM_SANS = "sans-serif"

    /**
     * The font family the autofill service draws the chip text in: the clip chip's face when the phone
     * has it as a system font ([CLIP_CHIP_FAMILY]), else the system sans. The service draws the chip in
     * its own process and resolves the family there, so Frog's bundled faces (Frog Strip Sans, the clip
     * chip's face elsewhere) cannot reach it, and a family name is all the style can carry (no font
     * file, no variation settings). Without Google Sans Text, as on the Play emulator, whose
     * fonts.xml has only Roboto, Roboto Flex, Noto, Source Sans Pro and the like, the chip text stays in
     * Roboto: a won't-fix (docs/gboard-parity.md, R9-22).
     */
    fun chipFamily(systemHasClipChipFace: Boolean): String = if (systemHasClipChipFace) CLIP_CHIP_FAMILY else SYSTEM_SANS

    /** The row's inset from each side of the strip, clear of its side buttons, before [scale]. */
    const val SIDE_DP = 46f

    /**
     * The row's inset in a text password field, which has no side buttons
     * ([StripModeRules.showsSideButtons]), before [scale]: the leading chip and a login fit side by side.
     */
    const val PASSWORD_SIDE_DP = 4f

    /** The row's inset in dp before scaling: [PASSWORD_SIDE_DP] in a [passwordField], else [SIDE_DP]. */
    fun side(passwordField: Boolean): Float = if (passwordField) PASSWORD_SIDE_DP else SIDE_DP

    /** Top of a [chipHeight] chip centred on a row centre [rowCenter] px below the strip top. */
    fun chipTop(rowCenter: Float, chipHeight: Int): Int = Math.round(rowCenter - chipHeight / 2f)

    /** A chip's height in px: the clip chip's 32 dp, times the strip controls' [scale]. */
    fun chipHeight(density: Float, scale: Float): Int = (StripGeometry.CHIP_HEIGHT_DP * density * scale).roundToInt()

    /** The row's inset in px from each side of a strip whose controls are drawn at [scale] ([side]). */
    fun side(density: Float, scale: Float, passwordField: Boolean = false): Int = (side(passwordField) * density * scale).toInt()

    /**
     * Widest chip a service may draw in a strip [stripWidth] px wide: the row between its insets
     * ([side]), less a leading chip [leadPx] wide and its [AutofillRow.CHIP_GAP_DP] when the row leads
     * with one (so the first login fits beside it: an email field's 389 px clip chip leaves 391 of 804
     * px), at least 48 dp and at most 320 dp (both scaled). Floating, Gboard's card is 743 of 1080 px.
     */
    fun maxChipWidth(stripWidth: Int, density: Float, scale: Float, passwordField: Boolean = false, leadPx: Int = 0): Int {
        val lead = if (leadPx > 0) leadPx + gap(density, scale) else 0
        val row = stripWidth - 2 * side(density, scale, passwordField) - lead
        return row.coerceIn((48f * density * scale).toInt(), (320f * density * scale).toInt())
    }

    /** The gap in px between two cells of the row ([AutofillRow.CHIP_GAP_DP]) at [scale]. */
    fun gap(density: Float, scale: Float): Int = (AutofillRow.CHIP_GAP_DP * density * scale).toInt()

    /**
     * Where the row's first cell starts across a strip [viewportPx] wide, for cells [cellWidthsPx] wide
     * with [gapPx] between each two: the group centred on the strip, or, when that would put it closer to
     * the edge than the row's inset [sidePx], at the inset (it then scrolls from there). extras_autofill:
     * the 372 px masked clip chip, 24 px, then the 584 px login: from x 50 of 1080.
     */
    fun rowStart(viewportPx: Int, cellWidthsPx: IntArray, gapPx: Int, sidePx: Int): Int {
        var total = 0
        for (w in cellWidthsPx) total += w
        if (cellWidthsPx.size > 1) total += gapPx * (cellWidthsPx.size - 1)
        return rowStart(viewportPx, total, sidePx)
    }

    /** [rowStart] for a group [contentPx] wide, its gaps included. */
    fun rowStart(viewportPx: Int, contentPx: Int, sidePx: Int): Int = maxOf(sidePx, (viewportPx - contentPx) / 2)
}
