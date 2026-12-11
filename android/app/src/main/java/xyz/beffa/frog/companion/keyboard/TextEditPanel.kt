package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils

/**
 * The text-editing panel's labels, kept free of Android so the fits are unit-tested. Gboard draws them
 * in Google Sans Text; a phone with that face draws them so at [SYSTEM_SP]. Otherwise they are drawn
 * in Frog Tile Sans ([clipTileFace], the bundled face whose glyph heights and spacing are fitted to
 * Google Sans Text) at [FITTED_SP], each label with its own letter spacing and a pixel or so of
 * centring ([fit]): measured against Gboard's panel_textedit captures (r08, 1080 px at 3 px per dp),
 * every label's ink box is then within 1 px and its ink within 3 % in both themes, where the
 * regular face at 16.5 sp left them 3-7 px narrower.
 *
 * A greyed label is drawn as its ink at [disabledAlpha] rather than as the opaque grey that mixes to:
 * the same colour, but the text rasteriser picks its contrast from the paint's colour, and an opaque
 * light grey in the light theme (dark grey in the dark one) inked up to 5 % off Gboard's, whose
 * greyed labels are its ink at an alpha.
 */
object TextEditLabels {
    /** A label's letter spacing (em) and its shift right in reference px (1080 px at 360 dp). */
    class Fit(val letterSpacing: Float, val dxRef: Float)

    /** Frog Tile Sans: 51.5 px at 3 px per dp. */
    const val FITTED_SP = 51.5f / 3f
    /** Google Sans Text, as Gboard draws them. */
    const val SYSTEM_SP = 16f
    /** Frog Sans Regular, the keys' bundled face, should Frog Tile Sans fail to load: 16.5 sp for Gboard's ink. */
    const val BUNDLED_SP = 16.5f

    /** The face the labels draw in: the phone's Google Sans Text, Frog Tile Sans, or the keys' bundled face. */
    enum class Face { SYSTEM, FITTED, BUNDLED }

    /** Which [Face] the labels get, from whether the phone has Google Sans Text and whether Frog Tile Sans loaded. */
    fun face(systemFace: Boolean, tileFaceLoaded: Boolean): Face = when {
        systemFace -> Face.SYSTEM
        tileFaceLoaded -> Face.FITTED
        else -> Face.BUNDLED
    }

    /** The labels' size in sp in [face]. */
    fun sp(face: Face): Float = when (face) {
        Face.SYSTEM -> SYSTEM_SP
        Face.FITTED -> FITTED_SP
        Face.BUNDLED -> BUNDLED_SP
    }

    private val NONE = Fit(0f, 0f)
    private val SELECT = Fit(0f, -1f)
    private val SELECT_ALL = Fit(0f, 1f)
    private val COPY = Fit(-0.0175f, -1f)
    private val PASTE = Fit(-0.0175f, -1f)

    fun label(action: TextEditAction): String? = when (action) {
        TextEditAction.SELECT -> "Select"
        TextEditAction.SELECT_ALL -> "Select all"
        TextEditAction.COPY -> "Copy"
        TextEditAction.PASTE -> "Paste"
        else -> null
    }

    /** [action]'s fit in the bundled face ([fitted]); the system face needs none. */
    fun fit(action: TextEditAction, fitted: Boolean): Fit = if (!fitted) NONE else when (action) {
        TextEditAction.SELECT -> SELECT
        TextEditAction.SELECT_ALL -> SELECT_ALL
        TextEditAction.COPY -> COPY
        TextEditAction.PASTE -> PASTE
        else -> NONE
    }

    /**
     * A greyed label's alpha over its cell: 24 % of the ink, as the icons' mix (measured #CFD3D5 on
     * white, #B6BDD2 on #DCE2F9, #5D5E64 on #33343A, #6A6B74 on #44464F), on the tonal cells. On a
     * key a shade more: 25 % in the light theme, where Gboard's grey (#CFD3D5) is a shade darker than
     * 24 % (#D1D3D7), and 24.7 % (alpha 63) in the dark one, where 24 % inked 'Select' 3.1 % light
     * on a platform render against panel_textedit r08 dark (24.7 %: +0.7 %; 25 %: +2.1 %).
     */
    fun disabledAlpha(dark: Boolean, tonal: Boolean): Float = when {
        tonal -> 0.24f
        dark -> 0.247f
        else -> 0.25f
    }
}

/**
 * The text-editing panel's greyed icons: [DISABLED] of the grey ink mixed over the cell. Light, on the
 * Material themes' white key, Gboard's are a blue grey, #D9DCDD on panel_textedit r09 (every icon),
 * where the tonal ink's mix gave #DBDCDF and the icons inked 3-6 % light; other themes keep the mix.
 * Fixed, not taken from the wallpaper palette, on Dynamic Color too: the capture's palette is a blue of
 * hue about 227° (secondary container #DCE2F9), yet Gboard's greys on its white keys resolve to a hue
 * of about 195° whatever the share (icons #37474C at 19 %, labels #374850 at 24 %), Material's fixed
 * blue grey 800 (#37474F), so no tone of that palette gives them. Unverified with another wallpaper.
 */
object TextEditIconTint {
    const val DISABLED = 0.19f
    /** 19 % of it over white is Gboard's #D9DCDD. */
    const val LIGHT_KEY_GREY = 0xFF37474C.toInt()

    fun keyDisabled(key: Int, greyBase: Int, materialLight: Boolean): Int =
        KeyboardPalettes.mix(key, if (materialLight) LIGHT_KEY_GREY else greyBase, DISABLED)
}

/**
 * The text-editing arrows, kept free of Android so their fit is unit-tested: right-angled chevrons, a
 * [STROKE] px stroke with butt ends and a mitred apex, in reference px (1080 px wide) around their
 * cell's centre. Fitted to Gboard's coverage on panel_textedit r09 (both themes): arms 19.85 px, the
 * apexes 8.6 px above and below the centre of Up and Down and 1.6 px left of it, Left's 10.2 px left
 * of its centre and Right's 9.25 px right of its own, as Gboard's sit.
 */
object TextEditArrows {
    const val STROKE = 7.5f
    private const val ARM = 19.85f
    private const val LEFT_APEX = -10.2f
    private const val RIGHT_APEX = 9.25f
    private const val UP_DOWN_APEX_X = -1.6f
    private const val UP_DOWN_APEX_Y = 8.6f

    /** [action]'s centreline: one arm's end, the apex, the other arm's end (x, y pairs). */
    fun points(action: TextEditAction): FloatArray = when (action) {
        TextEditAction.LEFT -> chevron(LEFT_APEX, 0f, -1f, 0f)
        TextEditAction.RIGHT -> chevron(RIGHT_APEX, 0f, 1f, 0f)
        TextEditAction.UP -> chevron(UP_DOWN_APEX_X, -UP_DOWN_APEX_Y, 0f, -1f)
        TextEditAction.DOWN -> chevron(UP_DOWN_APEX_X, UP_DOWN_APEX_Y, 0f, 1f)
        else -> throw IllegalArgumentException("not an arrow: $action")
    }

    /** Pointing along ([dx], [dy]): the arms go back from the apex and out to both sides. */
    private fun chevron(ax: Float, ay: Float, dx: Float, dy: Float): FloatArray {
        val bx = -dx * ARM
        val by = -dy * ARM
        val sx = dy * ARM
        val sy = dx * ARM
        return floatArrayOf(ax + bx + sx, ay + by + sy, ax, ay, ax + bx - sx, ay + by - sy)
    }
}

/**
 * Gboard's Text editing panel, in the keys' place ([TextEditLayout]): tall Left and Right cells around
 * Up, Select and Down, Select all / Copy / Paste down the right, Home, End and Delete along the
 * bottom. Arrows and Delete repeat while held. Controls the field can't use are greyed out and
 * ignore taps, as on Gboard ([TextEditState.enabledMask]): the service reports the field with
 * [setField], the panel watches the clipboard for Paste itself while it is shown.
 *
 * Gboard's grid starts [TextEditLayout.LIFT_DP] above the key area, in the bar's empty bottom band.
 * While shown, the panel is that much taller than [fixedHeight] and pulls its container up by as
 * much, so the grid sits there and taps on its top edge still reach the panel; hidden, the
 * container goes back. The keyboard's height does not change.
 */
@SuppressLint("ViewConstructor")
class TextEditPanel(context: Context, private val theme: KeyboardTheme, private val listener: Listener) : View(context) {

    interface Listener {
        fun onTextEdit(action: TextEditAction)
    }

    /** The key area's height; the panel adds its lift on top. */
    var fixedHeight = 0
        set(value) { if (field != value) { field = value; requestLayout() } }

    /** Whether Select is on (the arrows extend the selection). */
    var selecting = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val metrics = theme.metrics
    private val lift = Math.round(TextEditLayout.liftPx(metrics))
    private val radius = TextEditLayout.radiusPx(metrics)
    /** Reference px (3 per dp at 360 dp) to px, for the glyphs. */
    private val unit = metrics.glyph(1f / 3f)

    private val actions = TextEditAction.entries
    private val rects = Array(actions.size) { RectF() }
    private var hasText = false
    private var hasSelection = false
    private var canPaste = false
    private var enabled = TextEditState.enabledMask(hasText = false, hasSelection = false, canPaste = false)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelFace = clipTileFace(context, theme, fitted = true)
    private val labelFaceKind = TextEditLabels.face(
        systemFace = Typeface.create("google-sans-text", Typeface.NORMAL) != Typeface.DEFAULT,
        tileFaceLoaded = labelFace != theme.keyFace,
    )
    /** Whether the labels draw in Frog Tile Sans, with [TextEditLabels.fit]'s per-label fits. */
    private val fittedLabels = labelFaceKind == TextEditLabels.Face.FITTED
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = labelFace
        textSize = theme.sp(TextEditLabels.sp(labelFaceKind)) * metrics.labelScale
    }
    private val baselineDy = textPaint.fontMetrics.let { -(it.ascent + it.descent) / 2f }

    private val colors = Colors(theme)

    private val handler = Handler(Looper.getMainLooper())
    private var pressed = -1
    private var pointerId = -1

    private val repeat = object : Runnable {
        override fun run() {
            val i = pressed
            if (i < 0 || !isEnabled(i)) return
            listener.onTextEdit(actions[i])
            handler.postDelayed(this, REPEAT_MS)
        }
    }

    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { readClipboard() }
    private var watchingClipboard = false

    /** What the field allows right now; called on open and whenever the selection moves. */
    fun setField(hasText: Boolean, hasSelection: Boolean) {
        this.hasText = hasText
        this.hasSelection = hasSelection
        updateEnabled()
    }

    private fun updateEnabled() {
        val mask = TextEditState.enabledMask(hasText, hasSelection, canPaste)
        if (mask == enabled) return
        enabled = mask
        // A control that just went grey stops repeating.
        if (pressed >= 0 && !isEnabled(pressed)) {
            handler.removeCallbacks(repeat)
            pressed = -1
        }
        invalidate()
    }

    private fun isEnabled(i: Int) = TextEditState.isEnabled(enabled, actions[i])

    /** Paste is live with text on the clipboard; the description is read, never the clip itself. */
    private fun readClipboard() {
        canPaste = runCatching { clipboard?.primaryClipDescription?.hasMimeType("text/*") == true }.getOrDefault(false)
        updateEnabled()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val keys = if (fixedHeight > 0) fixedHeight else theme.rowHeight.toInt() * 4
        setMeasuredDimension(w, keys + lift)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cells = TextEditLayout.cells(w.toFloat(), (h - lift).toFloat(), metrics)
        for (i in actions.indices) {
            val c = cells[i]
            rects[i].set(c.left, c.top, c.right, c.bottom)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(theme.background)
        for (i in actions.indices) {
            val a = actions[i]
            val r = rects[i]
            val tonal = TextEditLayout.isTonal(a)
            val live = isEnabled(i)
            val on = a == TextEditAction.SELECT && selecting && live
            paint.color = when {
                on -> if (pressed == i) colors.selectedPressed else colors.selected
                pressed == i -> if (tonal) colors.tonalPressed else colors.keyPressed
                tonal -> colors.tonal
                else -> theme.key
            }
            canvas.drawRoundRect(r, radius, radius, paint)
            val ink = when {
                on -> colors.onSelected
                !live -> if (tonal) colors.tonalDisabledLabel else colors.keyDisabledLabel
                tonal -> colors.onTonal
                else -> theme.ink
            }
            val cx = r.centerX()
            val cy = r.centerY()
            when (val label = TextEditLabels.label(a)) {
                null -> {
                    // Icons are thinner than text, so Gboard's grey reads lighter on them.
                    val iconInk = if (live || on) ink else if (tonal) colors.tonalDisabledIcon else colors.keyDisabledIcon
                    Glyphs.draw(canvas, a, cx, cy, unit, iconInk, paint, strokePaint)
                }
                else -> {
                    val fit = TextEditLabels.fit(a, fittedLabels)
                    textPaint.color = ink
                    textPaint.letterSpacing = fit.letterSpacing
                    canvas.drawText(label, cx + fit.dxRef * unit, cy + baselineDy, textPaint)
                }
            }
        }
    }

    /** The cell under ([x], [y]), or the nearest one within a gap's width (taps in the gaps count). */
    private fun cellAt(x: Float, y: Float): Int {
        val slop = TextEditLayout.GAP_DP * metrics.density * metrics.scale
        var best = -1
        var bestD = slop * slop
        for (i in rects.indices) {
            val r = rects[i]
            val dx = if (x < r.left) r.left - x else if (x > r.right) x - r.right else 0f
            val dy = if (y < r.top) r.top - y else if (y > r.bottom) y - r.bottom else 0f
            val d = dx * dx + dy * dy
            if (d <= bestD) {
                best = i
                bestD = d
                if (d == 0f) break
            }
        }
        return best
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val i = cellAt(event.x, event.y)
                // Grey controls do nothing, not even the tap feedback.
                if (i < 0 || !isEnabled(i)) return true
                pointerId = event.getPointerId(0)
                pressed = i
                keyHaptic(HapticFeedbackConstants.KEYBOARD_TAP, theme.vibrateEnabled)
                if (actions[i].repeats) {
                    listener.onTextEdit(actions[i])
                    handler.postDelayed(repeat, REPEAT_START_MS)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val i = pressed
                if (i < 0) return true
                val p = event.findPointerIndex(pointerId)
                if (p < 0) return true
                if (cellAt(event.getX(p), event.getY(p)) != i) {
                    handler.removeCallbacks(repeat)
                    pressed = -1
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val i = pressed
                handler.removeCallbacks(repeat)
                pressed = -1
                if (i >= 0 && isEnabled(i) && !actions[i].repeats) listener.onTextEdit(actions[i])
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeat)
                pressed = -1
                invalidate()
            }
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncShown()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(repeat)
        stopWatchingClipboard()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            handler.removeCallbacks(repeat)
            pressed = -1
        }
        if (changedView === this) syncShown()
    }

    /** Shown: lift the container and watch the clipboard. Hidden: put both back. */
    private fun syncShown() {
        val shown = visibility == VISIBLE && isAttachedToWindow
        val container = (parent as? View)?.layoutParams as? ViewGroup.MarginLayoutParams
        val margin = if (shown) -lift else 0
        if (container != null && container.topMargin != margin) {
            container.topMargin = margin
            (parent as View).requestLayout()
        }
        if (shown && !watchingClipboard) {
            watchingClipboard = true
            clipboard?.addPrimaryClipChangedListener(clipListener)
            readClipboard()
        } else if (!shown) {
            stopWatchingClipboard()
        }
    }

    private fun stopWatchingClipboard() {
        if (!watchingClipboard) return
        watchingClipboard = false
        clipboard?.removePrimaryClipChangedListener(clipListener)
    }

    /**
     * Gboard's tones: column 4 and Delete use the secondary container in light, the neutral-variant
     * container (#44464F on the baseline palette) in dark for the Material You palettes. A grey
     * control is its colour over the cell: 24 % for labels (an alpha, [TextEditLabels.disabledAlpha]),
     * 19 % for the thinner icons, mixed in (measured: #CFD3D5 / #D9DCDD on white, #B6BDD2 / #BEC4DA on #DCE2F9, #5D5E64 / #54555B on
     * #33343A, #6A6B74 on #44464F).
     */
    private class Colors(theme: KeyboardTheme) {
        private val materialDark = theme.dark &&
            (theme.style == KeyboardThemeStyle.DYNAMIC || theme.style == KeyboardThemeStyle.CLEAN)
        val tonal = if (materialDark) theme.separator else theme.specialKey
        val onTonal = if (materialDark) theme.ink else theme.onSpecialKey
        // The panels' pressed tonal, not the keyboard's pressed function key (no panel evidence for that).
        val tonalPressed = if (materialDark) KeyboardPalettes.mix(tonal, theme.ink, 0.14f) else theme.pressedPanelTonal
        val keyPressed = theme.pressedKey
        val selected = theme.panelTonal
        val onSelected = theme.onPanelTonal
        val selectedPressed = theme.pressedPanelTonal
        private val greyBase = if (theme.dark) theme.ink else theme.onSpecialKey
        private val materialLight = !theme.dark &&
            (theme.style == KeyboardThemeStyle.DYNAMIC || theme.style == KeyboardThemeStyle.CLEAN)
        val keyDisabledIcon = TextEditIconTint.keyDisabled(theme.key, greyBase, materialLight)
        val tonalDisabledIcon = KeyboardPalettes.mix(tonal, greyBase, TextEditIconTint.DISABLED)
        /** Greyed labels: the same grey as an alpha over the cell ([TextEditLabels.disabledAlpha]). */
        val keyDisabledLabel = ColorUtils.setAlphaComponent(greyBase, alpha(TextEditLabels.disabledAlpha(theme.dark, tonal = false)))
        val tonalDisabledLabel = ColorUtils.setAlphaComponent(greyBase, alpha(TextEditLabels.disabledAlpha(theme.dark, tonal = true)))

        private fun alpha(f: Float) = Math.round(f * 255f)
    }

    /**
     * Frog's own glyphs, sized to Gboard's ink boxes at 1080 px: arrows 28 x 45 with a 7.5 px stroke,
     * Home and End 40 x 39, Delete 75 x 60 (sitting 3 px low, as Gboard's does). Built once in
     * reference px around the cell centre; drawing only scales the canvas. The arrows' geometry is
     * [TextEditArrows].
     */
    private object Glyphs {
        private const val EDGE_STROKE = 6.5f
        private const val EDGE_ARM = 16.8f
        private const val DELETE_STROKE = 6.3f

        private val left = arrow(TextEditAction.LEFT)
        private val right = arrow(TextEditAction.RIGHT)
        private val up = arrow(TextEditAction.UP)
        private val down = arrow(TextEditAction.DOWN)
        private val homeArrow = Path().apply { chevron(this, 1.8f, 0f, -1f, 0f, EDGE_ARM) }
        private val endArrow = Path().apply { chevron(this, -1.8f, 0f, 1f, 0f, EDGE_ARM) }
        private val homeBar = RectF(-19.5f, -19.5f, -13f, 19.5f)
        private val endBar = RectF(13f, -19.5f, 19.5f, 19.5f)
        private val deleteOutline = Path().apply {
            val top = -23.35f
            val bottom = 29.9f
            val right = 33.15f
            val r = 4.5f
            moveTo(-35.3f, 3.3f)
            lineTo(-18.1f, top)
            lineTo(right - r, top)
            quadTo(right, top, right, top + r)
            lineTo(right, bottom - r)
            quadTo(right, bottom, right - r, bottom)
            lineTo(-18.1f, bottom)
            close()
        }
        private val deleteCross = Path().apply {
            val cx = 3.4f
            val cy = 3.3f
            val a = 10.65f
            moveTo(cx - a, cy - a); lineTo(cx + a, cy + a)
            moveTo(cx + a, cy - a); lineTo(cx - a, cy + a)
        }

        private fun arrow(action: TextEditAction) = Path().apply {
            val p = TextEditArrows.points(action)
            moveTo(p[0], p[1])
            lineTo(p[2], p[3])
            lineTo(p[4], p[5])
        }

        /**
         * A right-angled chevron pointing along ([dx], [dy]) with its centreline apex at ([ax], [ay])
         * and arms [arm] long on each axis.
         */
        private fun chevron(p: Path, ax: Float, ay: Float, dx: Float, dy: Float, arm: Float) {
            // Arms go back from the apex (against the direction) and out to both sides.
            val bx = -dx * arm
            val by = -dy * arm
            val sx = dy * arm
            val sy = dx * arm
            p.moveTo(ax + bx + sx, ay + by + sy)
            p.lineTo(ax, ay)
            p.lineTo(ax + bx - sx, ay + by - sy)
        }

        fun draw(canvas: Canvas, action: TextEditAction, cx: Float, cy: Float, unit: Float, color: Int, fill: Paint, stroke: Paint) {
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(unit, unit)
            fill.color = color
            stroke.color = color
            stroke.strokeCap = Paint.Cap.BUTT
            stroke.strokeJoin = Paint.Join.MITER
            when (action) {
                TextEditAction.LEFT -> drawStroke(canvas, left, TextEditArrows.STROKE, stroke)
                TextEditAction.RIGHT -> drawStroke(canvas, right, TextEditArrows.STROKE, stroke)
                TextEditAction.UP -> drawStroke(canvas, up, TextEditArrows.STROKE, stroke)
                TextEditAction.DOWN -> drawStroke(canvas, down, TextEditArrows.STROKE, stroke)
                TextEditAction.HOME -> {
                    canvas.drawRect(homeBar, fill)
                    drawStroke(canvas, homeArrow, EDGE_STROKE, stroke)
                }
                TextEditAction.END -> {
                    canvas.drawRect(endBar, fill)
                    drawStroke(canvas, endArrow, EDGE_STROKE, stroke)
                }
                TextEditAction.BACKSPACE -> {
                    stroke.strokeJoin = Paint.Join.ROUND
                    drawStroke(canvas, deleteOutline, DELETE_STROKE, stroke)
                    stroke.strokeCap = Paint.Cap.ROUND
                    drawStroke(canvas, deleteCross, DELETE_STROKE, stroke)
                }
                else -> Unit
            }
            canvas.restore()
        }

        private fun drawStroke(canvas: Canvas, path: Path, width: Float, paint: Paint) {
            paint.strokeWidth = width
            canvas.drawPath(path, paint)
        }
    }

    private companion object {
        const val REPEAT_START_MS = 400L
        const val REPEAT_MS = 50L
    }
}
