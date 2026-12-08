package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.IBinder
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import xyz.beffa.frog.companion.R
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Frog's "Change keyboard" dialog, what holding space (or the globe) opens with two or more
 * languages, drawn as Gboard draws its own: a real dialog window over the whole screen with a 32%
 * black scrim, a 294 dp card with 28 dp corners centred between the system bars, the title, a row
 * per language and per other keyboard ([ChangeKeyboardModel]) with the current one a pill with a
 * check, and "Language settings" at the bottom right.
 *
 * It is a window attached to the keyboard's own (TYPE_APPLICATION_ATTACHED_DIALOG on the keyboard
 * window's token, as AOSP keyboards open theirs), and FLAG_ALT_FOCUSABLE_IM keeps the app as the
 * input target, so the keyboard stays up under the scrim. A tap off the card or Back closes it.
 * Every number comes from Gboard 15.1 at 3 px per dp; the bundled faces are sized so their ink
 * width and weight match Gboard's text, and a device with Google Sans draws with that instead.
 */
class ChangeKeyboardDialog(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** A row was picked; the dialog has closed. */
        fun onChangeKeyboard(target: ChangeKeyboardModel.Target)

        /** "Language settings" was tapped; the dialog has closed. */
        fun onPopupLanguageSettings()
    }

    private var dialog: Dialog? = null

    val showing: Boolean get() = dialog?.isShowing == true

    /**
     * Opens the dialog listing [rows] over the keyboard window whose token is [token]. False when the
     * system refused the window (the token went stale), so the caller can fall back.
     */
    fun show(token: IBinder, rows: List<ChangeKeyboardModel.Row>): Boolean {
        dismiss()
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val style = if (dark) {
            android.R.style.Theme_DeviceDefault_Dialog_NoActionBar
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar
        }
        val d = Dialog(context, style)
        val look = Look(d.context, dark)
        val root = Root(
            d.context,
            look,
            rows,
            onPick = { target ->
                close(d)
                listener.onChangeKeyboard(target)
            },
            onSettings = {
                close(d)
                listener.onPopupLanguageSettings()
            },
            onOutside = { d.cancel() },
        )
        d.setContentView(root)
        d.setTitle(TITLE)
        d.setCancelable(true)
        d.setCanceledOnTouchOutside(true)
        val window = d.window ?: return false
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        // Only the card casts a shadow, not the window around it.
        window.setElevation(0f)
        // The window covers the screen and the card centres itself between the system bars (Root),
        // wherever the keyboard window sits: a dialog attached to it would otherwise centre on it.
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.attributes = window.attributes.also { lp ->
            lp.token = token
            lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            lp.dimAmount = SCRIM_ALPHA
            if (Build.VERSION.SDK_INT >= 30) {
                lp.fitInsetsTypes = 0
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        d.setOnDismissListener { if (dialog === d) dialog = null }
        dialog = d
        return try {
            d.show()
            true
        } catch (e: RuntimeException) {
            // WindowManager.BadTokenException: the keyboard window went away meanwhile.
            android.util.Log.w("FrogKeyboard", "Change keyboard dialog refused", e)
            dialog = null
            false
        }
    }

    fun dismiss() {
        val d = dialog ?: return
        close(d)
    }

    private fun close(d: Dialog) {
        if (dialog === d) dialog = null
        if (d.isShowing) runCatching { d.dismiss() }
    }

    /** Gboard's colours (Material You roles), sizes and faces for this dialog. */
    private class Look(context: Context, dark: Boolean) {
        private val metrics = context.resources.displayMetrics

        fun dp(v: Float): Float = v * metrics.density

        private fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, metrics)

        val card: Int
        val ink: Int
        val pill: Int
        val onPill: Int
        val action: Int

        init {
            if (Build.VERSION.SDK_INT >= 31) {
                fun sys(id: Int) = ContextCompat.getColor(context, id)
                // Surface (light: tone 100; dark: the high container, tone 17), on-surface, primary
                // fixed and on-primary-fixed-variant (the same in both themes), and primary.
                card = when {
                    !dark -> sys(android.R.color.system_neutral1_0)
                    Build.VERSION.SDK_INT >= 34 -> sys(android.R.color.system_surface_container_high_dark)
                    else -> blend(sys(android.R.color.system_neutral1_800), sys(android.R.color.system_neutral1_900), 0.3f)
                }
                ink = sys(if (dark) android.R.color.system_neutral1_100 else android.R.color.system_neutral1_900)
                pill = sys(android.R.color.system_accent1_100)
                onPill = sys(android.R.color.system_accent1_700)
                action = sys(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600)
            } else {
                // Gboard's own colours without the system's (its default blue).
                card = if (dark) 0xFF282A2F.toInt() else 0xFFFFFFFF.toInt()
                ink = if (dark) 0xFFE2E2E9.toInt() else 0xFF1A1B20.toInt()
                pill = 0xFFD9E2FF.toInt()
                onPill = 0xFF2F4578.toInt()
                action = if (dark) 0xFFB0C6FF.toInt() else 0xFF475D92.toInt()
            }
        }

        val titleFace: Typeface
        val rowFace: Typeface
        val buttonFace: Typeface
        val titleSize: Float
        val rowTitleSize: Float
        val subtitleSize: Float
        val buttonSize: Float

        init {
            val googleSans = systemFace("google-sans")
            val googleSansText = systemFace("google-sans-text")
            if (googleSans != null && googleSansText != null) {
                // Gboard's own faces at its nominal sizes.
                titleFace = googleSans
                rowFace = googleSansText
                buttonFace = systemFace("google-sans-text-medium") ?: Typeface.create(googleSansText, Typeface.BOLD)
                titleSize = sp(24f)
                rowTitleSize = sp(16f)
                subtitleSize = sp(14f)
                buttonSize = sp(14f)
            } else {
                // Google Sans Flex instances (res/font, SIL OFL 1.1) sized so each line's ink width and
                // weight land on Gboard's: the title in Frog Strip Sans Word (wght 344), rows in Frog
                // Sans Book (325), the button in Frog Strip Sans Chip (450).
                titleFace = bundled(context, R.font.strip_word) ?: Typeface.DEFAULT
                rowFace = bundled(context, R.font.frog_sans_book) ?: Typeface.DEFAULT
                buttonFace = bundled(context, R.font.strip_chip) ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
                titleSize = sp(25.29f)
                rowTitleSize = sp(17.33f)
                subtitleSize = sp(12.87f)
                buttonSize = sp(15.08f)
            }
        }

        fun text(face: Typeface, size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = face
            textSize = size
            this.color = color
        }

        /** Gboard's pressed state: the content colour at 10%. */
        fun ripple(color: Int): ColorStateList = ColorStateList.valueOf((color and 0x00FFFFFF) or 0x1A000000)

        private fun systemFace(family: String): Typeface? =
            Typeface.create(family, Typeface.NORMAL).takeIf { it != Typeface.DEFAULT }

        private fun bundled(context: Context, res: Int): Typeface? =
            runCatching { ResourcesCompat.getFont(context, res) }.getOrNull()

        private fun blend(a: Int, b: Int, t: Float): Int {
            fun ch(shift: Int) = (((a ushr shift) and 0xFF) * (1 - t) + ((b ushr shift) and 0xFF) * t).roundToInt()
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }

    /**
     * The whole window: places the card and closes the dialog on a tap off it. The card is centred
     * between the status and navigation bars, as the system centres a dialog, its top on a whole pixel.
     */
    @SuppressLint("ViewConstructor")
    private class Root(
        context: Context,
        private val look: Look,
        rows: List<ChangeKeyboardModel.Row>,
        onPick: (ChangeKeyboardModel.Target) -> Unit,
        onSettings: () -> Unit,
        private val onOutside: () -> Unit,
    ) : ViewGroup(context) {
        private val card = Card(context, look, rows, onPick, onSettings)
        private var barTop = 0
        private var barBottom = 0
        private var outsideDown = false

        init {
            addView(card)
        }

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            requestLayout()
            return super.onApplyWindowInsets(insets)
        }

        private fun readBars() {
            val insets = rootWindowInsets
            if (insets == null) {
                barTop = 0
                barBottom = 0
                return
            }
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                barTop = bars.top
                barBottom = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                barTop = insets.stableInsetTop
                @Suppress("DEPRECATION")
                barBottom = insets.stableInsetBottom
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            readBars()
            val cardW = min(look.dp(CARD_WIDTH_DP).roundToInt(), w - 2 * look.dp(SIDE_MARGIN_DP).roundToInt())
            card.maxHeight = h - barTop - barBottom - 2 * look.dp(SIDE_MARGIN_DP).roundToInt()
            card.measure(
                MeasureSpec.makeMeasureSpec(max(cardW, 0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            val cw = card.measuredWidth
            val ch = card.measuredHeight
            val left = (w - cw) / 2
            val centre = (barTop + h - barBottom) / 2f
            val top = max(barTop, floor(centre - ch / 2f).toInt())
            card.layout(left, top, left + cw, top + ch)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            // The card takes its own touches: what lands here is off it.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> outsideDown = true
                MotionEvent.ACTION_UP -> if (outsideDown) {
                    outsideDown = false
                    onOutside()
                }
                MotionEvent.ACTION_CANCEL -> outsideDown = false
            }
            return true
        }
    }

    /** The card: the title, the rows (scrolling when they do not fit) and the button. */
    @SuppressLint("ViewConstructor")
    private class Card(
        context: Context,
        private val look: Look,
        rows: List<ChangeKeyboardModel.Row>,
        onPick: (ChangeKeyboardModel.Target) -> Unit,
        onSettings: () -> Unit,
    ) : ViewGroup(context) {
        var maxHeight = Int.MAX_VALUE

        private val title = TitleView(context, look)
        private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        private val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        private val button = ButtonView(context, look, SETTINGS).apply { setOnClickListener { onSettings() } }

        private val rowHeight = look.dp(ROW_HEIGHT_DP).roundToInt()
        private val listTop = look.dp(LIST_TOP_DP).roundToInt()
        private val footer = look.dp(BUTTON_BASELINE_DP + BOTTOM_DP).roundToInt()
        private val rowInset = look.dp(ROW_INSET_DP).roundToInt()

        init {
            background = GradientDrawable().apply {
                cornerRadius = look.dp(CARD_RADIUS_DP)
                setColor(look.card)
            }
            elevation = look.dp(CARD_ELEVATION_DP)
            for (row in rows) {
                val view = RowView(context, look, row).apply { setOnClickListener { onPick(row.target) } }
                list.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight))
            }
            addView(title)
            addView(scroll)
            addView(button)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val rowsHeight = list.childCount * rowHeight
            // Too many rows for the screen: the list scrolls, at least one row stays in view.
            val listHeight = min(rowsHeight, max(rowHeight, maxHeight - listTop - footer))
            fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
            title.measure(exactly(w), exactly(listTop))
            scroll.measure(exactly(w - 2 * rowInset), exactly(listHeight))
            button.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), exactly(look.dp(BUTTON_TOUCH_DP).roundToInt()))
            setMeasuredDimension(w, listTop + listHeight + footer)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            title.layout(0, 0, w, listTop)
            val listBottom = listTop + scroll.measuredHeight
            scroll.layout(rowInset, listTop, w - rowInset, listBottom)
            // The button's text ends 36 dp from the card's right edge (its 12 dp padding 24 dp in), its
            // baseline 42.87 dp under the list.
            val textEnd = w - look.dp(BUTTON_TEXT_END_DP)
            val baseline = listBottom + look.dp(BUTTON_BASELINE_DP)
            val right = (textEnd + button.padding).roundToInt()
            // The ripple centres on the text, whose middle sits above its baseline.
            val top = (baseline + button.centreOffset - button.measuredHeight / 2f).roundToInt()
            button.layout(right - button.measuredWidth, top, right, top + button.measuredHeight)
            button.textBaseline = baseline - top
            button.textLeft = textEnd - button.textWidth - (right - button.measuredWidth)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = true
    }

    /** "Change keyboard", centred, its baseline 50 dp under the card's top. */
    @SuppressLint("ViewConstructor")
    private class TitleView(context: Context, private val look: Look) : View(context) {
        private val paint = look.text(look.titleFace, look.titleSize, look.ink)
        private var line: CharSequence = TITLE
        private var textX = 0f

        init {
            contentDescription = TITLE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            line = TextUtils.ellipsize(TITLE, paint, w - 2 * look.dp(ROW_INSET_DP), TextUtils.TruncateAt.END)
            textX = (w - paint.measureText(line, 0, line.length)) / 2f
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawText(line, 0, line.length, textX, look.dp(TITLE_BASELINE_DP), paint)
        }
    }

    /**
     * One row: a 72 dp pill-shaped touch target (the current one filled, with a check), the title
     * and, under it, the subtitle, both from 56 dp in. A row without a subtitle centres its title.
     */
    @SuppressLint("ViewConstructor")
    private class RowView(context: Context, private val look: Look, private val row: ChangeKeyboardModel.Row) : View(context) {
        private val inkColor = if (row.current) look.onPill else look.ink
        private val titlePaint = look.text(look.rowFace, look.rowTitleSize, inkColor)
        private val subtitlePaint = look.text(look.rowFace, look.subtitleSize, inkColor)
        private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = look.dp(CHECK_STROKE_DP)
            strokeCap = Paint.Cap.BUTT
            strokeJoin = Paint.Join.MITER
            color = inkColor
        }
        private val check = Path()
        private var title: CharSequence = row.title
        private var subtitle: CharSequence = row.subtitle.orEmpty()
        private var titleBaseline = 0f
        private var subtitleBaseline = 0f

        init {
            val radius = look.dp(ROW_HEIGHT_DP / 2f)
            fun pill(fill: Int) = GradientDrawable().apply {
                cornerRadius = radius
                setColor(fill)
            }
            background = RippleDrawable(look.ripple(inkColor), if (row.current) pill(look.pill) else null, pill(Color.WHITE))
            isClickable = true
            isFocusable = true
            isSelected = row.current
            contentDescription = listOfNotNull(row.title, row.subtitle).joinToString(", ")
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val textLeft = look.dp(TEXT_LEFT_DP)
            val room = w - textLeft - look.dp(TEXT_END_DP)
            title = TextUtils.ellipsize(row.title, titlePaint, room, TextUtils.TruncateAt.END)
            subtitle = TextUtils.ellipsize(row.subtitle.orEmpty(), subtitlePaint, room, TextUtils.TruncateAt.END)
            if (row.subtitle != null) {
                titleBaseline = look.dp(ROW_TITLE_BASELINE_DP)
                subtitleBaseline = look.dp(ROW_SUBTITLE_BASELINE_DP)
            } else {
                val m = titlePaint.fontMetrics
                titleBaseline = h / 2f - (m.ascent + m.descent) / 2f
            }
            // The check: a stroked tick in a 24 dp box 16 dp in, vertically centred; its ink spans
            // 3.41-21 dp across and 5.59-19 dp down the box, as Gboard's does.
            val box = look.dp(CHECK_BOX_DP)
            val left = look.dp(CHECK_LEFT_DP)
            val top = (h - box) / 2f
            fun x(v: Float) = left + look.dp(v)
            fun y(v: Float) = top + look.dp(v)
            check.reset()
            check.moveTo(x(4.12f), y(12.7f))
            check.lineTo(x(9f), y(17.59f))
            check.lineTo(x(20.29f), y(6.29f))
        }

        override fun onDraw(canvas: Canvas) {
            if (row.current) canvas.drawPath(check, checkPaint)
            val textLeft = look.dp(TEXT_LEFT_DP)
            canvas.drawText(title, 0, title.length, textLeft, titleBaseline, titlePaint)
            if (subtitle.isNotEmpty()) canvas.drawText(subtitle, 0, subtitle.length, textLeft, subtitleBaseline, subtitlePaint)
        }
    }

    /** "Language settings": a text button, its text in the primary colour, a pill ripple 40 dp tall. */
    @SuppressLint("ViewConstructor")
    private class ButtonView(context: Context, look: Look, private val label: String) : View(context) {
        private val paint = look.text(look.buttonFace, look.buttonSize, look.action)
        val padding = look.dp(BUTTON_PAD_DP)
        val textWidth = paint.measureText(label)

        /** Where the text's middle is from its baseline (negative: above it). */
        val centreOffset = paint.fontMetrics.let { (it.ascent + it.descent) / 2f }
        var textBaseline = 0f
        var textLeft = padding

        init {
            val inset = look.dp((BUTTON_TOUCH_DP - BUTTON_HEIGHT_DP) / 2f).roundToInt()
            val mask = GradientDrawable().apply {
                cornerRadius = look.dp(BUTTON_HEIGHT_DP / 2f)
                setColor(Color.WHITE)
            }
            background = RippleDrawable(look.ripple(look.action), null, InsetDrawable(mask, 0, inset, 0, inset))
            isClickable = true
            isFocusable = true
            contentDescription = label
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension((textWidth + 2 * padding).roundToInt(), MeasureSpec.getSize(heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawText(label, textLeft, textBaseline, paint)
        }
    }

    companion object {
        const val TITLE = "Change keyboard"
        const val SETTINGS = "Language settings"

        /** Gboard's scrim: black at 32% over the app, the keyboard and the navigation bar. */
        const val SCRIM_ALPHA = 0.32f

        // Gboard 15.1 at 3 px per dp (lang_space_hold): the card is 294 x (153 + 72 per row) dp.
        private const val CARD_WIDTH_DP = 294f
        private const val CARD_RADIUS_DP = 28f
        private const val CARD_ELEVATION_DP = 6f
        /** The least room around the card on a small or landscape screen. */
        private const val SIDE_MARGIN_DP = 16f
        private const val TITLE_BASELINE_DP = 50f
        private const val LIST_TOP_DP = 77f
        private const val ROW_HEIGHT_DP = 72f
        private const val ROW_INSET_DP = 24f
        private const val CHECK_LEFT_DP = 16f
        private const val CHECK_BOX_DP = 24f
        private const val CHECK_STROKE_DP = 2f
        private const val TEXT_LEFT_DP = 56f
        private const val TEXT_END_DP = 24f
        private const val ROW_TITLE_BASELINE_DP = 33.25f
        private const val ROW_SUBTITLE_BASELINE_DP = 52.67f
        /** The button's baseline under the list, and the card's bottom under that baseline. */
        private const val BUTTON_BASELINE_DP = 42.87f
        private const val BOTTOM_DP = 33.13f
        private const val BUTTON_TEXT_END_DP = 36f
        private const val BUTTON_PAD_DP = 12f
        private const val BUTTON_HEIGHT_DP = 40f
        private const val BUTTON_TOUCH_DP = 48f
    }
}
