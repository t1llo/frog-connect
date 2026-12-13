package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import xyz.beffa.frog.companion.keyboard.glide.GlideKeyHold
import xyz.beffa.frog.companion.keyboard.glide.GlideKeyboard
import xyz.beffa.frog.companion.keyboard.glide.TrailHoldFrames
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

enum class ShiftState { OFF, ON, LOCKED }

/** What the Enter key shows; the service picks it from the editor's action. */
enum class EnterLook { NEWLINE, SEARCH, SEND, NEXT, PREVIOUS, DONE, GO }

/** An Enter key filled as an action key (emoji search's search key): its [fill] and its glyph's [ink]. */
data class ActionKeyColors(val fill: Int, val ink: Int)

/** Sound & haptic category per key, matching Gboard's differentiated feedback. */
enum class KeyFeedback { STANDARD, DELETE, SPACE, ENTER }

/**
 * The key area: draws a pixel-snapped [KeyboardLayout] matching Gboard's Material 3 visual design,
 * and feeds touches to [KeyTouchMachine], which owns typing behaviour (rollover, Shift and ?123
 * chords, long-press panels, delete repeat and swipe, the space-bar trackpad).
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val theme: KeyboardTheme, private val listener: Listener) : View(context) {

    interface Listener {
        fun onKeyFeedback(kind: KeyFeedback = KeyFeedback.STANDARD)
        fun onKeyReleaseFeedback() {}
        fun onText(text: String)
        fun onDelete(repeat: Int)
        /** A drag from Delete became a swipe, before it selects a word: the strip goes idle until the lift. */
        fun onDeleteSwipeStart() {}
        fun onDeleteSwipeUpdate(wordCount: Int)
        fun onDeleteSwipeCommit(commit: Boolean)
        fun onSpace()
        fun onEnter()
        /** Shift changed to [state]; [held] while a finger is still on Shift (letters typed meanwhile keep it on). */
        fun onShift(state: ShiftState, held: Boolean)
        fun onSwitch(type: KeyType)
        fun onSymbolChordEnd()
        fun onCursor(delta: Int)
        fun onSpaceLongPress()
        /** The space long-press turned into a cursor drag: close what [onSpaceLongPress] opened. */
        fun onSpaceLongPressCancelled() {}
        fun onDeleteRelease()
        /** Whether a held Delete still has something to remove (no repeat buzz at the start of the field). */
        fun canDeleteBeforeCursor(): Boolean = true
        /** The space bar became a cursor trackpad, and stopped being one. */
        fun onCursorDragStart() {}
        fun onCursorDragEnd() {}
        /** An action cell of a long-press panel was chosen (the comma key's emoji, one-handed and settings). */
        fun onShortcut(kind: ShortcutKind) {}
        /**
         * A long-press panel's text choice is about to be typed and its panel lingers on screen a moment
         * ([PanelClose]): the strip keeps what it shows until [onChoicesLastFrame] (or [onChoicesClosed],
         * should the panel go first), as Gboard's does.
         */
        fun onChoicesClosing() {}
        /**
         * The lingering panel is about to be drawn for the last time: called from that frame's callback,
         * before it is drawn, so a strip rebuilt here shows under the panel in that frame. Not called
         * when the panel is dropped or replaced first; [onChoicesClosed] follows either way.
         */
        fun onChoicesLastFrame() {}
        /**
         * That panel is gone (or was dropped): called from the frame callback that removes it, before the
         * frame is drawn, so a strip rebuilt here changes in the same frame as the panel goes.
         */
        fun onChoicesClosed() {}
    }

    /** Draws lingering key previews and 2-row accent popups above the keys and strip. */
    var overlay: KeyOverlay? = null

    var layout: KeyboardLayout = Layouts.letters(FieldKind.TEXT, false)
        set(value) {
            if (field == value) return
            if (!preserveTouchesOnLayoutSwap) cancelTouchesForNewLayout()
            field = value
            requestLayout()
            computeRects()
            invalidate()
        }

    var shift: ShiftState = ShiftState.OFF
        set(value) {
            if (field != value) { field = value; invalidate() }
        }

    var enterLook: EnterLook = EnterLook.NEWLINE
        set(value) {
            if (field != value) { field = value; invalidate() }
        }

    /** Enter's colours while it is an action key (emoji search); null for the theme's. */
    var actionEnter: ActionKeyColors? = null
        set(value) {
            if (field != value) { field = value; invalidate() }
        }

    var spaceLabel: String = ""
        set(value) {
            if (field != value) { field = value; spacePensValid = false; invalidate() }
        }

    /** The fitted space label's glyph pens from the key's centre ([layoutSpaceLabel]), laid out when it changes. */
    private var spacePens = FloatArray(0)
    private var spacePensValid = false
    private var spaceBaselineDy = 0f
    private val spaceMetrics = Paint.FontMetrics()

    /** Phone pad letter groups' glyph pens from the group's centre ([KeyLabels.padCaptionExtra]), per layout. */
    private val captionPens = HashMap<String, FloatArray>()
    private var penWidths = FloatArray(16)

    var locale: Locale = Locale.getDefault()
        set(value) {
            if (field != value) { field = value; computeSlotLabels(); invalidate() }
        }

    var vibrateEnabled: Boolean = false

    /** Long-press and cursor ticks, through the same path as key presses ([KeyHapticPlayer]). */
    private val haptics by lazy(LazyThreadSafetyMode.NONE) { KeyHapticPlayer(context) }

    private fun tickHaptic(constant: Int) {
        haptics.perform(this, constant, vibrateEnabled)
    }

    /**
     * A laid-out key. [label]/[upper] are the face texts precomputed for Shift off/on, [hintDx] moves
     * the corner hint so its glyph (not its advance) sits flush right. Press state lives on the slot
     * too, so touches and frames never box, hash or look up keys. [fill] is the face's painted shape
     * ([KeyBox.fill]): one-handed it has fractional edges, while labels and glyphs keep to [face].
     */
    private class Slot(val key: Key, val hit: RectF, val face: RectF, val fill: RectF, val row: Int, val col: Int, val lastCol: Boolean) {
        var label: String = ""
        var upper: String = ""
        var lowercaseLetter = false
        var upperLetter = false
        var hintDx = 0f
        var pressed = false
        /** When the key was let go, for its pressed hold ([PreviewTiming.pressHoldMs]); 0 = idle. */
        var releasedAt = 0L
    }

    private var slots: List<List<Slot>> = emptyList()
    private var preserveTouchesOnLayoutSwap = false

    /**
     * The current field's letters page. Symbol and number pages fill its height, so the keyboard never
     * jumps when switching pages, even when a page is shown before letters were ever laid out (a view
     * rebuilt on a theme change reopens on symbols). The service sets it with every config change.
     */
    var lettersLayout: KeyboardLayout? = null
        set(value) {
            if (field == value) return
            field = value
            if (layout.name != "letters") {
                requestLayout()
                computeRects()
                invalidate()
            }
        }

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    private val textBounds = Rect()

    /** Label metrics for the current layout, in view pixels; see [computeTextMetrics]. */
    private val text = KeyText()

    private val handler = Handler(Looper.getMainLooper())

    /** Glide typing over the letters; the service sets its listener and switches it on. */
    val glide = GlideInput(GlideHost())
    private var glideKeys: GlideKeyboard? = null

    init {
        isHapticFeedbackEnabled = true
    }

    /**
     * Whether this is the first input view built in its process ([FirstInputView]): then the docked
     * bottom row's ?123 is drawn at [KeyLabels.SYMBOLS_KEY_FRESH], in both themes. The service sets it
     * before the view is laid out; a change on a laid-out view refits the labels.
     */
    private var firstInputView = false

    fun setFirstInputView(first: Boolean) {
        if (firstInputView == first) return
        firstInputView = first
        if (slots.isEmpty()) return
        computeTextMetrics()
        computeSlotLabels()
        invalidate()
    }

    /** Swaps layout without cancelling active pointers (used for ?123 hold/slide chording). */
    fun setLayoutPreservingTouches(newLayout: KeyboardLayout) {
        preserveTouchesOnLayoutSwap = true
        try {
            layout = newLayout
        } finally {
            preserveTouchesOnLayoutSwap = false
        }
    }

    // region layout and drawing

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val grid = KeyboardGeometry.layout(layout, width.coerceAtLeast(1), theme.metrics, referenceWeightsFor(layout))
        setMeasuredDimension(width, grid.height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = computeRects()

    private fun referenceWeightsFor(layout: KeyboardLayout): FloatArray? =
        KeyboardGeometry.referenceWeights(layout, if (layout.name == "letters") layout else lettersLayout)

    private fun computeRects() {
        glideKeys = null
        // Letters set directly (not via the service's config) still become the reference for later pages.
        if (layout.name == "letters") lettersLayout = layout
        if (width == 0) return
        val grid = KeyboardGeometry.layout(layout, width, theme.metrics, referenceWeightsFor(layout), oneHanded = theme.widthDpOverride != null)
        slots = grid.rows.mapIndexed { r, row ->
            row.mapIndexed { i, box ->
                val f = box.face
                val h = box.hit
                val face = RectF(f.left, f.top, f.right, f.bottom)
                val fill = if (box.fill == f) face else box.fill.let { RectF(it.left, it.top, it.right, it.bottom) }
                Slot(layout.rows[r][i], RectF(h.left, h.top, h.right, h.bottom), face, fill, r, i, i == row.lastIndex)
            }
        }
        // Row 1's anti-aliased top may lie a pixel above the view: the parents leave that to this view
        // ([allowKeysToPaintAbove]), which clips itself to its own box plus that row.
        paintClip.set(0, grid.paintTop, width, height)
        clipBounds = paintClip
        computeTextMetrics()
        computeSlotLabels()
    }

    /** What [computeRects] clips the drawing to ([KeyGrid.paintTop]); the view copies it. */
    private val paintClip = Rect()

    /** The view's own background, painted over its box only: the row above is the strip's. */
    private val backgroundPaint = Paint().apply { color = theme.background }

    /** Which keyboard this view draws: its function glyphs and page labels have sizes of their own. */
    private val keyArea: KeyArea
        get() = when {
            theme.floating -> KeyArea.FLOATING
            theme.widthDpOverride != null -> KeyArea.ONE_HANDED
            else -> KeyArea.DOCKED
        }

    /** Text sizes from Gboard's measured glyph heights, converted through this font's own proportions. */
    private fun computeTextMetrics() {
        val m = theme.metrics
        val unit = m.glyph(1f / 3f) // one Gboard reference pixel
        text.glyphUnit = unit
        text.functionUnit = unit * KeyLabels.functionGlyphScale(keyArea)
        // A regular row's face (the number row on top is shorter).
        val faceH = slots.getOrNull(slots.size / 2)?.firstOrNull()?.face?.height() ?: (121f * unit)
        val regular = theme.keyLabelFace
        val medium = theme.keyLabelMediumFace
        val capR = capRatio(regular)
        val capM = capRatio(medium)
        val pad = layout.padStyle
        // Letters and symbols: 50 px caps on a 121 px face. Pad digits: 65 px caps on 131 px.
        text.letterCap = KeyLabels.letterCap(unit, faceH, pad)
        text.letterSize = text.letterCap / capR
        text.letterX = xRatio(regular) * text.letterSize
        // Corner hints are medium digits.
        text.hintCap = KeyLabels.HINT_CAP * unit
        text.hintSize = text.hintCap / capM
        // One-handed, the letters and hints shrink like the rows ([KeyLabels.charLabelScale]); the pads keep theirs.
        text.areaScale = if (pad) 1f else KeyLabels.charLabelScale(keyArea)
        text.area = keyArea
        text.charScale = KeyLabels.charScale(unit, text.letterCap, keyArea, pad)
        text.charDy = if (pad) 0f else KeyLabels.charLabelDy(keyArea) * unit
        text.vectorDigitDy = if (pad) 0f else KeyLabels.vectorDigitDy(keyArea) * unit
        text.modCap = 33f * unit
        text.modSize = text.modCap / capM
        text.subCap = 29f * unit
        text.subSize = text.subCap / capR
        text.captionCap = KeyLabels.PAD_CAPTION_CAP * unit
        text.captionSize = text.captionCap / capR
        text.spaceSize = m.glyph(13f)
        spacePensValid = false
        // Page-switch labels, the 12/34 key and the phone pad's "* #" are fitted to Gboard's ink boxes.
        computeLabelFits(medium, regular, unit)
        // The phone pad's "+": sized and placed by its own ink, whatever the face draws it like.
        ratioPaint.typeface = regular
        ratioPaint.textSize = 1000f
        ratioPaint.getTextBounds("+", 0, 1, textBounds)
        val plusH = textBounds.height().coerceAtLeast(1)
        text.plusSize = KeyLabels.PAD_PLUS_HEIGHT * unit * 1000f / plusH
        text.plusBaselineDy = KeyLabels.PAD_PLUS_DY * unit - (textBounds.top + textBounds.bottom) / 2f * text.plusSize / 1000f
        // © as small and high as the font's ®; a face whose © is already small keeps it.
        ratioPaint.getTextBounds("®", 0, 1, textBounds)
        val regTop = textBounds.top
        val regH = textBounds.height()
        ratioPaint.getTextBounds("©", 0, 1, textBounds)
        val copyH = textBounds.height().coerceAtLeast(1)
        val scale = (regH.toFloat() / copyH * KeyLabels.COPYRIGHT_GROW).coerceIn(KeyLabels.COPYRIGHT_MIN_SCALE, 1f)
        text.copyrightScale = scale
        // Baseline shift (as a fraction of the text size) that puts ©'s top where ®'s is.
        text.copyrightRise = (regTop - textBounds.top * scale) / 1000f
    }

    private val ratioPaint = Paint()

    /** Per slot ([Slot.row], [Slot.col]): a page-switch label fitted to Gboard's ink box, or null. */
    private var labelFits: Array<Array<LabelFit?>> = emptyArray()

    /** [labelFits] for [slot], without boxing (this runs per key in onDraw). */
    private fun labelFitOf(slot: Slot): LabelFit? {
        val row = labelFits.getOrNull(slot.row) ?: return null
        return if (slot.col < row.size) row[slot.col] else null
    }

    /**
     * Fits the labels Gboard draws at their own sizes ([KeyLabels.modifierBox], the 12/34 key and the
     * phone pad's "* #") from their ink bounds in [medium] / [regular] at 1000 px. Runs per layout.
     */
    private fun computeLabelFits(medium: android.graphics.Typeface, regular: android.graphics.Typeface, unit: Float) {
        val pad = layout.padStyle
        val ownModeKey = KeyLabels.ownModeKey(theme.modeKey, theme.specialKey)
        val fresh = firstInputView
        labelFits = Array(slots.size) { r ->
            Array(slots[r].size) { c ->
                val slot = slots[r][c]
                val label = slot.key.label ?: slot.key.text
                when {
                    pad && slot.key.type == KeyType.TO_MORE_SYMBOLS -> fitLabel(label, regular, KeyLabels.PAD_SYMBOLS_KEY, unit)
                    pad -> null
                    else -> KeyLabels.modifierBox(slot.key.type, label, bottomRow = r == slots.lastIndex, ownModeKey = ownModeKey, area = keyArea, fresh = fresh)
                        ?.let { fitLabel(label, medium, it.forTheme(theme.dark), unit) }
                }
            }
        }
        padSymbolsPens = null
        if (pad && theme.keyLabelsFitted) {
            for (r in slots.indices) for (c in slots[r].indices) {
                val slot = slots[r][c]
                val fit = labelFits[r][c] ?: continue
                if (slot.key.type != KeyType.TO_MORE_SYMBOLS) continue
                val label = slot.key.label ?: slot.key.text
                labelPaint.typeface = regular
                labelPaint.textSize = fit.textSize
                labelPaint.letterSpacing = fit.letterSpacing
                val pens = FloatArray(label.length)
                val spacing = measureWidths(label)
                KeyLabels.layoutPens(label, penWidths, spacing, unit, KeyLabels.PAD_SYMBOLS_DX, pens, KeyLabels::padSymbolsExtra)
                labelPaint.letterSpacing = 0f
                padSymbolsPens = pens
            }
        }
        symbolsKeyPens = null
        if (!pad && theme.keyLabelsFitted && KeyLabels.symbolsKeyPens(ownModeKey, keyArea, fresh)) {
            val r = slots.lastIndex
            for (c in slots.getOrNull(r).orEmpty().indices) {
                val slot = slots[r][c]
                val fit = labelFits[r][c] ?: continue
                val label = slot.key.label ?: slot.key.text
                if (slot.key.type != KeyType.TO_SYMBOLS || label != KeyLabels.SYMBOLS_LABEL) continue
                labelPaint.typeface = medium
                labelPaint.textSize = fit.textSize
                labelPaint.letterSpacing = fit.letterSpacing
                val pens = FloatArray(label.length)
                val spacing = measureWidths(label)
                KeyLabels.layoutPens(label, penWidths, spacing, unit, KeyLabels.SYMBOLS_KEY_PENS_DX, pens, KeyLabels::symbolsKeyExtra)
                labelPaint.letterSpacing = 0f
                symbolsKeyPens = pens
            }
        }
        glyphRuns = Array(slots.size) { r ->
            Array(slots[r].size) { c ->
                val slot = slots[r][c]
                val fit = labelFits[r][c]
                val label = slot.key.label ?: slot.key.text
                val spec = if (pad || fit == null) null else KeyLabels.modifierPens(
                    slot.key.type, label, bottomRow = r == slots.lastIndex, area = keyArea, fittedFace = theme.keyLabelsFitted, dark = theme.dark,
                )
                if (spec == null || fit == null || spec.size != label.length) null else glyphRun(label, medium, fit, spec, unit)
            }
        }
        text.numKeyTop = fitLabel(NUM_KEY_TOP, medium, KeyLabels.NUM_KEY_TOP, unit)
        text.numKeyBottom = fitLabel(NUM_KEY_BOTTOM, medium, KeyLabels.NUM_KEY_BOTTOM, unit)
    }

    /**
     * [label] fitted as [fit] laid out glyph by glyph as [spec] says: the origins from the fit's spacing
     * and [spec]'s extras, each moved so its x scale keeps its anchored ink edge (measured at 1000 px in
     * [face]), and each glyph's outline in px for this theme.
     */
    private fun glyphRun(label: String, face: android.graphics.Typeface, fit: LabelFit, spec: GlyphPens, unit: Float): GlyphRun {
        labelPaint.typeface = face
        labelPaint.textSize = fit.textSize
        labelPaint.letterSpacing = fit.letterSpacing
        val x = FloatArray(label.length)
        val spacing = measureWidths(label)
        KeyLabels.layoutPens(label, penWidths, spacing, unit, spec.dx, x, spec::extraAfter)
        labelPaint.letterSpacing = 0f
        ratioPaint.typeface = face
        ratioPaint.textSize = 1000f
        ratioPaint.letterSpacing = 0f
        val k = fit.textSize / 1000f
        val stroke = FloatArray(label.length)
        val dy = FloatArray(label.length)
        for (i in label.indices) {
            ratioPaint.getTextBounds(label, i, i + 1, textBounds)
            x[i] += spec.anchorDx(i, textBounds.left * k, textBounds.right * k)
            stroke[i] = spec.stroke[i] * unit
            dy[i] = spec.dy[i] * unit
        }
        return GlyphRun(x, dy, spec.scaleX, stroke)
    }

    /**
     * A fitted label's glyphs: origins from the label's anchor ([x], [dy], px), widths ([scaleX]) and
     * outlines ([stroke], px).
     */
    private class GlyphRun(val x: FloatArray, val dy: FloatArray, val scaleX: FloatArray, val stroke: FloatArray)

    /** Per slot: [labelFits]'s label drawn glyph by glyph ([KeyLabels.modifierPens]), or null. */
    private var glyphRuns: Array<Array<GlyphRun?>> = emptyArray()

    /** [glyphRuns] for [slot], without boxing (this runs per key in onDraw). */
    private fun glyphRunOf(slot: Slot): GlyphRun? {
        val row = glyphRuns.getOrNull(slot.row) ?: return null
        return if (slot.col < row.size) row[slot.col] else null
    }

    /** Draws [label] as [fit] sizes it and [run] lays it out, on a key centred at ([cx], [cy]). */
    private fun drawGlyphRun(canvas: Canvas, label: String, fit: LabelFit, run: GlyphRun, cx: Float, cy: Float) {
        val align = labelPaint.textAlign
        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = fit.textSize
        labelPaint.letterSpacing = 0f
        labelPaint.strokeJoin = Paint.Join.ROUND
        val x = cx + fit.dx
        val y = cy + fit.baselineDy
        for (i in label.indices) {
            val stroke = run.stroke[i]
            labelPaint.style = if (stroke > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
            labelPaint.strokeWidth = stroke
            labelPaint.textScaleX = run.scaleX[i]
            canvas.drawText(label, i, i + 1, x + run.x[i], y + run.dy[i], labelPaint)
        }
        labelPaint.textScaleX = 1f
        labelPaint.style = Paint.Style.FILL
        labelPaint.textAlign = align
    }

    private fun fitLabel(label: String, face: android.graphics.Typeface, box: LabelBox, unit: Float): LabelFit {
        ratioPaint.typeface = face
        ratioPaint.textSize = 1000f
        ratioPaint.letterSpacing = 0f
        ratioPaint.getTextBounds(label, 0, label.length, textBounds)
        val advance = ratioPaint.measureText(label)
        val glyphs = label.codePointCount(0, label.length)
        val fit = LabelFitter.fit(
            textBounds.left.toFloat(), textBounds.top.toFloat(), textBounds.right.toFloat(), textBounds.bottom.toFloat(),
            advance, 1000f, glyphs, box, unit,
        )
        // Glyphs drawn at key size come out narrower than the 1000 px outlines scaled down (hinting
        // and whole-pixel advances: "=\<" lost 2 px), so the spacing is corrected at the drawn size.
        fitPaint.typeface = face
        fitPaint.textSize = fit.textSize
        fitPaint.letterSpacing = fit.letterSpacing
        fitPaint.getTextBounds(label, 0, label.length, textBounds)
        return LabelFitter.respace(fit, textBounds.width().toFloat(), box, unit, glyphs)
    }

    /** Measures fitted labels at their drawn size, with the label paint's flags. */
    private val fitPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The phone pad's fitted "* #" glyph by glyph ([KeyLabels.padSymbolsExtra]); null off the pads or in Gboard's own face. */
    private var padSymbolsPens: FloatArray? = null

    /** The bottom row's fitted ?123 glyph by glyph ([KeyLabels.symbolsKeyExtra]); null where [KeyLabels.symbolsKeyPens] says no. */
    private var symbolsKeyPens: FloatArray? = null

    /** Draws [label] as [fit] places it on a key centred at ([cx], [cy]); [labelPaint] carries the colour. */
    private fun drawFitted(canvas: Canvas, label: String, fit: LabelFit, cx: Float, cy: Float, pens: FloatArray? = null) {
        labelPaint.textSize = fit.textSize
        labelPaint.letterSpacing = fit.letterSpacing
        if (fit.stroke > 0f) {
            labelPaint.style = Paint.Style.FILL_AND_STROKE
            labelPaint.strokeWidth = fit.stroke
            labelPaint.strokeJoin = Paint.Join.ROUND
        }
        if (pens != null && pens.size == label.length) {
            drawPens(canvas, label, pens, cx + fit.dx, cy + fit.baselineDy)
        } else {
            canvas.drawText(label, cx + fit.dx, cy + fit.baselineDy, labelPaint)
        }
        labelPaint.style = Paint.Style.FILL
        labelPaint.letterSpacing = 0f
    }

    /**
     * Per slot ([Slot.row], [Slot.col]): how far a single-glyph label is drawn right of its anchor so its
     * ink, not its advance, is centred there, as Gboard centres every key glyph (an "R" or a "k" has
     * more room right of its stem); [upperInkDx] for the Shift form. At the letter size.
     */
    private var labelInkDx: Array<FloatArray> = emptyArray()
    private var upperInkDx: Array<FloatArray> = emptyArray()

    /** [labelInkDx] or [upperInkDx] for [slot], without boxing (this runs per key in onDraw). */
    private fun inkDxOf(slot: Slot, upper: Boolean): Float {
        val row = (if (upper) upperInkDx else labelInkDx).getOrNull(slot.row) ?: return 0f
        return if (slot.col < row.size) row[slot.col] else 0f
    }

    /** How far [s] (one glyph) is drawn right of an anchor for its ink to be centred there, at 1000 px. */
    private fun inkCentreDx(s: String): Float {
        if (s.isEmpty() || s.codePointCount(0, s.length) != 1) return 0f
        ratioPaint.getTextBounds(s, 0, s.length, textBounds)
        if (textBounds.isEmpty) return 0f
        return KeyLabels.inkCentreDx(textBounds.left.toFloat(), textBounds.right.toFloat(), ratioPaint.measureText(s))
    }

    private fun capRatio(face: android.graphics.Typeface): Float = glyphRatio(face, "H", 0.711f)
    private fun xRatio(face: android.graphics.Typeface): Float = glyphRatio(face, "x", 0.528f)

    private fun glyphRatio(face: android.graphics.Typeface, s: String, fallback: Float): Float {
        ratioPaint.typeface = face
        ratioPaint.textSize = 1000f
        ratioPaint.getTextBounds(s, 0, 1, textBounds)
        val r = textBounds.height() / 1000f
        return if (r in 0.3f..0.95f) r else fallback
    }

    private fun computeSlotLabels() {
        hintPaint.typeface = theme.keyLabelMediumFace
        hintPaint.textSize = text.hintSize
        labelPaint.typeface = theme.keyLabelFace
        labelPaint.textSize = text.letterSize
        labelInkDx = Array(slots.size) { r -> FloatArray(slots[r].size) }
        upperInkDx = Array(slots.size) { r -> FloatArray(slots[r].size) }
        ratioPaint.typeface = theme.keyLabelFace
        ratioPaint.textSize = 1000f
        ratioPaint.letterSpacing = 0f
        val inkScale = text.letterSize / 1000f
        val hintScale = text.hintSize / 1000f
        // The phone pad is the pad whose digits carry letter groups ([KeyLabels.padGlyphDx]).
        val phone = layout.padStyle && layout.rows.any { r -> r.any { it.sub != null } }
        for (row in slots) for (slot in row) {
            val key = slot.key
            val base = key.label ?: key.text
            slot.label = base
            slot.upper = if (key.type == KeyType.CHAR && layout.name == "letters" && base != "ß") base.uppercase(locale) else base
            slot.lowercaseLetter = base.length == 1 && base[0].isLowerCase()
            slot.upperLetter = base.length == 1 && slot.upper.length == 1 && slot.upper[0].isUpperCase()
            if (key.type == KeyType.CHAR) {
                val fitted = theme.keyLabelsFitted
                labelInkDx[slot.row][slot.col] = inkCentreDx(slot.label) * inkScale +
                    KeyLabels.glyphShiftDx(slot.label, layout.name, layout.padStyle, fitted, phone) * text.glyphUnit
                upperInkDx[slot.row][slot.col] = inkCentreDx(slot.upper) * inkScale +
                    KeyLabels.glyphShiftDx(slot.upper, layout.name, layout.padStyle, fitted, phone) * text.glyphUnit
            }
            slot.hintDx = key.hint?.let { hint ->
                // Right-align the glyph's ink, not its advance, 6.5 reference px inside the face (less
                // Gboard's own offsets), measured at 1000 px: whole-pixel bounds at hint size were a pixel off.
                ratioPaint.typeface = theme.keyLabelMediumFace
                ratioPaint.getTextBounds(hint, 0, hint.length, textBounds)
                // Right-aligned, a narrowed hint keeps its right edge: the gap scales with it.
                val flush = (ratioPaint.measureText(hint) - textBounds.right) * hintScale * KeyLabels.hintScaleX(hint, theme.keyLabelsFitted)
                ratioPaint.typeface = theme.keyLabelFace
                flush + KeyLabels.hintDx(hint) * text.glyphUnit
            } ?: 0f
        }
        layoutCaptions()
    }

    /**
     * Lays out the phone pad's letter groups glyph by glyph ([KeyLabels.padCaptionExtra]) with the
     * caption paint [drawKey] uses. Runs per layout; the bundled face only.
     */
    private fun layoutCaptions() {
        captionPens.clear()
        if (!layout.padStyle || !theme.keyLabelsFitted) return
        labelPaint.typeface = theme.keyLabelFace
        labelPaint.textSize = text.captionSize
        labelPaint.letterSpacing = KeyLabels.PAD_CAPTION_SPACING
        for (row in slots) for (slot in row) {
            val sub = slot.key.sub ?: continue
            if (sub.isEmpty() || sub == "+" || captionPens.containsKey(sub)) continue
            val pens = FloatArray(sub.length)
            val spacing = measureWidths(sub)
            KeyLabels.layoutPens(sub, penWidths, spacing, text.glyphUnit, KeyLabels.padCaptionDx(sub), pens, KeyLabels::padCaptionExtra)
            captionPens[sub] = pens
        }
        labelPaint.letterSpacing = 0f
    }

    /**
     * [labelPaint]'s per-character advances of [s] into [penWidths], measured without letter spacing
     * and then each given the paint's spacing in px (unrounded, as Android 11+ applies it), which it
     * returns. Measuring without it keeps the platform's edge handling of spacing out of the widths.
     */
    private fun measureWidths(s: String): Float {
        if (penWidths.size < s.length) penWidths = FloatArray(s.length)
        val em = labelPaint.letterSpacing
        labelPaint.letterSpacing = 0f
        labelPaint.getTextWidths(s, 0, s.length, penWidths)
        labelPaint.letterSpacing = em
        val spacing = em * labelPaint.textSize
        for (i in s.indices) penWidths[i] += spacing
        return spacing
    }

    /** Lays out [spaceLabel] glyph by glyph ([KeyLabels.spaceLabelExtra]) with the paint [drawKey] sets up for it. */
    private fun layoutSpaceLabel() {
        val label = spaceLabel
        if (spacePens.size < label.length) spacePens = FloatArray(label.length)
        val spacing = measureWidths(label)
        KeyLabels.layoutPens(label, penWidths, spacing, text.glyphUnit, KeyLabels.SPACE_LABEL_DX, spacePens, KeyLabels::spaceLabelExtra)
        labelPaint.getFontMetrics(spaceMetrics)
        spaceBaselineDy = -(spaceMetrics.ascent + spaceMetrics.descent) / 2f
        spacePensValid = true
    }

    /**
     * Draws [s] glyph by glyph with each glyph's origin at [x] + [pens] ([KeyLabels.layoutPens]), on
     * baseline [y]; spaces are skipped. The pens already carry the letter spacing, so the paint's is
     * off while drawing.
     */
    private fun drawPens(canvas: Canvas, s: String, pens: FloatArray, x: Float, y: Float) {
        val align = labelPaint.textAlign
        val em = labelPaint.letterSpacing
        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.letterSpacing = 0f
        for (i in s.indices) {
            if (s[i] != ' ') canvas.drawText(s, i, i + 1, x + pens[i], y, labelPaint)
        }
        labelPaint.letterSpacing = em
        labelPaint.textAlign = align
    }

    /**
     * Draws a one-glyph [label] centred at [x], cut on the left where [KeyLabels.padLeftClip] says
     * (the pads' "1"). Glyph origins land on whole pixels, so the cut is placed from the rounded one.
     */
    private fun drawPadGlyph(canvas: Canvas, label: String, x: Float, y: Float, face: RectF) {
        val clip = KeyLabels.padLeftClip(label, layout.padStyle, theme.keyLabelsFitted)
        if (clip == null) {
            canvas.drawText(label, x, y, labelPaint)
            return
        }
        val origin = kotlin.math.floor(x - labelPaint.measureText(label) / 2f + 0.5f)
        canvas.save()
        canvas.clipRect(origin + clip * labelPaint.textSize, face.top, face.right, face.bottom)
        canvas.drawText(label, x, y, labelPaint)
        canvas.restore()
    }

    private fun isBottomPunctuation(slot: Slot): Boolean =
        !layout.padStyle && slot.row == slots.lastIndex && slot.key.type == KeyType.CHAR

    private fun isPill(slot: Slot): Boolean = when {
        layout.padStyle -> true
        slot.key.type == KeyType.ENTER -> true
        slot.key.type == KeyType.TO_SYMBOLS || slot.key.type == KeyType.TO_LETTERS -> slot.row == slots.lastIndex
        else -> false
    }

    /** Which of the theme's fills [slot]'s face takes. */
    private fun roleOf(slot: Slot): KeyRole =
        KeyRole.of(slot.key.type, layout.padStyle, bottomRow = slot.row == slots.lastIndex, lastColumn = slot.lastCol)

    /** Gboard hides a pressed key's face under its preview bubble and fades its label. */
    private fun hidesUnderPreview(slot: Slot): Boolean =
        overlay != null && slot.key.type == KeyType.CHAR && !layout.padStyle

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)
        val now = SystemClock.uptimeMillis()
        // A key without a preview keeps its pressed colour its hold (PreviewTiming.pressHoldMs) after
        // release: one redraw when the earliest such hold ends, not a frame per vsync until then.
        var redrawAt = Long.MAX_VALUE
        for (row in slots) {
            for (slot in row) {
                if (drawKey(canvas, slot, now)) {
                    val at = PreviewTiming.pressChangesAt(slot.releasedAt, hidesUnderPreview(slot), PreviewTiming.pressHoldMs(slot.key.type, layout.padStyle))
                    if (at in 1 until redrawAt) redrawAt = at
                }
            }
        }
        if (redrawAt != Long.MAX_VALUE) postInvalidateDelayed((redrawAt - now).coerceAtLeast(0L))
    }

    /** 1 while pressed; after release see [PreviewTiming.pressAmount] (held [PreviewTiming.pressHoldMs]); -1 when idle. */
    private fun pressAmount(slot: Slot, now: Long): Float {
        val hold = PreviewTiming.pressHoldMs(slot.key.type, layout.padStyle)
        val amount = PreviewTiming.pressAmount(slot.pressed, slot.releasedAt, now, hidesUnderPreview(slot), hold)
        if (amount < 0f) slot.releasedAt = 0L
        return amount
    }

    private fun drawKey(canvas: Canvas, slot: Slot, now: Long): Boolean {
        val key = slot.key
        val face = slot.face
        val role = roleOf(slot)
        // Every key but a letter-coloured one is a function key; Enter, ?123 / ABC and pad Delete pick their own colours below.
        val special = role != KeyRole.KEY
        val mode = role == KeyRole.MODE
        val padDelete = role == KeyRole.PAD_DELETE
        val radius = if (isPill(slot)) face.height() / 2f else theme.radius
        val press = pressAmount(slot, now)
        val action = if (key.type == KeyType.ENTER) actionEnter else null
        val restColor = when {
            action != null -> action.fill
            key.type == KeyType.ENTER -> theme.enterKey
            mode -> theme.modeKey
            padDelete -> theme.padDeleteKey
            special -> theme.specialKey
            else -> theme.key
        }
        // Every glyph is drawn at full strength, also while the space bar is a cursor trackpad (Gboard).
        val underPreview = press > 0f && hidesUnderPreview(slot)
        val labelAlpha = PreviewTiming.labelAlpha(press, underPreview)
        if (underPreview) {
            // The preview bubble shows the letter; the key underneath is just a faint label.
            keyPaint.color = restColor
            keyPaint.alpha = ((1f - press) * 255f).toInt()
            if (keyPaint.alpha > 0) canvas.drawRoundRect(slot.fill, radius, radius, keyPaint)
            keyPaint.alpha = 255
        } else {
            val pressColor = when {
                action != null -> ColorUtils.blendARGB(action.fill, action.ink, 0.16f)
                key.type == KeyType.ENTER -> theme.pressedEnterKey
                mode -> theme.pressedModeKey
                padDelete -> theme.pressedPadDeleteKey
                special -> theme.pressedSpecialKey
                else -> theme.pressedKey
            }
            keyPaint.color = if (press > 0f) ColorUtils.blendARGB(restColor, pressColor, press) else restColor
            canvas.drawRoundRect(slot.fill, radius, radius, keyPaint)
        }

        val cx = face.centerX()
        val cy = face.centerY()
        val unit = text.functionUnit
        val onSpecial = theme.onSpecialKey
        // The number and phone pads' Delete and Enter glyphs sit half a pixel off their face centre ([KeyLabels.padGlyphNudgeDy]).
        val glyphCy = if (layout.padStyle) cy + KeyLabels.padGlyphNudgeDy(key.type, layout.name) * unit else cy

        when (key.type) {
            KeyType.CHAR -> drawCharKey(canvas, slot, special, cx, cy, labelAlpha)
            KeyType.SHIFT -> {
                val glyph = when (shift) {
                    ShiftState.OFF -> KeyGlyphs.Glyph.SHIFT
                    ShiftState.ON -> KeyGlyphs.Glyph.SHIFT_ON
                    ShiftState.LOCKED -> KeyGlyphs.Glyph.SHIFT_LOCKED
                }
                KeyGlyphs.draw(canvas, glyph, cx, cy, unit, onSpecial, iconPaint)
            }
            // The path is already Gboard's: its point reaches further left than its body to the right.
            KeyType.DELETE -> KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.DELETE, cx, glyphCy, unit, if (padDelete) theme.onPadDeleteKey else onSpecial, iconPaint)
            KeyType.EMOJI -> KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.EMOJI, cx, cy - 0.5f * unit, unit, theme.ink, iconPaint)
            KeyType.LANGUAGE -> KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.GLOBE, cx, cy, text.glyphUnit, theme.ink, iconPaint)
            KeyType.TO_NUMBERS -> if (theme.keyLabelsFitted) {
                // Gboard draws this key as an icon of four digits; the bundled face's read as text.
                KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.NUMBER_KEY, cx, cy, text.glyphUnit, theme.ink, iconPaint)
            } else {
                // Gboard's medium digits, spaced apart, fitted line by line ([KeyLabels.NUM_KEY_TOP]).
                labelPaint.color = theme.ink
                labelPaint.typeface = theme.keyLabelMediumFace
                drawFitted(canvas, NUM_KEY_TOP, text.numKeyTop, cx, cy)
                drawFitted(canvas, NUM_KEY_BOTTOM, text.numKeyBottom, cx, cy)
            }
            KeyType.ENTER -> {
                val glyph = when (enterLook) {
                    EnterLook.NEWLINE -> KeyGlyphs.Glyph.ENTER
                    EnterLook.SEARCH -> KeyGlyphs.Glyph.SEARCH
                    EnterLook.SEND -> KeyGlyphs.Glyph.SEND
                    EnterLook.NEXT, EnterLook.GO, EnterLook.PREVIOUS -> KeyGlyphs.Glyph.NEXT
                    EnterLook.DONE -> KeyGlyphs.Glyph.DONE
                }
                // Previous is the Next arrow pointing back.
                val mirror = enterLook == EnterLook.PREVIOUS
                if (mirror) {
                    canvas.save()
                    canvas.scale(-1f, 1f, cx, cy)
                }
                KeyGlyphs.draw(canvas, glyph, cx, glyphCy, unit, action?.ink ?: theme.onEnterKey, iconPaint)
                if (mirror) canvas.restore()
            }
            KeyType.SPACE -> when {
                layout.padStyle -> KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.SPACE, cx, cy, unit, onSpecial, iconPaint)
                spaceLabel.isNotEmpty() && face.width() > theme.dp(90f) -> {
                    // Gboard's "EN • ES": full key ink in the key-label face. Frog Key Sans sets it 3 px
                    // narrower than Gboard's own face and its weight differs per theme ([KeyLabels]).
                    val fitted = theme.keyLabelsFitted
                    labelPaint.color = theme.ink
                    labelPaint.typeface = theme.keyLabelFace
                    labelPaint.textSize = text.spaceSize
                    labelPaint.letterSpacing = if (fitted) KeyLabels.SPACE_LABEL_SPACING else 0f
                    val stroke = if (fitted) KeyLabels.spaceLabelStroke(theme.dark) * unit else 0f
                    if (stroke > 0f) {
                        labelPaint.style = Paint.Style.FILL_AND_STROKE
                        labelPaint.strokeWidth = stroke
                        labelPaint.strokeJoin = Paint.Join.ROUND
                    }
                    if (fitted) {
                        // Glyph by glyph: Gboard's face spaces the codes and bullet differently ([KeyLabels.spaceLabelExtra]).
                        if (!spacePensValid) layoutSpaceLabel()
                        drawPens(canvas, spaceLabel, spacePens, cx, cy + spaceBaselineDy)
                    } else {
                        drawCentered(canvas, spaceLabel, cx, cy, labelPaint)
                    }
                    labelPaint.style = Paint.Style.FILL
                    labelPaint.letterSpacing = 0f
                }
            }
            else -> {
                // ?123, ABC, =\<, *# and the pad's 123: medium-weight caps centred on the key, at the size
                // and spacing of Gboard's ink where it was measured ([labelFits]).
                labelPaint.color = when {
                    mode -> theme.onModeKey
                    layout.padStyle && !special -> theme.ink
                    else -> onSpecial
                }
                // The phone pad's "* #" key uses regular symbols at near-digit size.
                labelPaint.typeface = if (layout.padStyle && key.type == KeyType.TO_MORE_SYMBOLS) theme.keyLabelFace else theme.keyLabelMediumFace
                val fit = labelFitOf(slot)
                val run = glyphRunOf(slot)
                if (key.type == KeyType.TO_MORE_SYMBOLS && slot.label == "=\\<" && theme.keyLabelsFitted) {
                    // Gboard sets "=" and "<" higher against "\" than the bundled face does: drawn as a fitted icon.
                    val glyph = KeyGlyphs.Glyph.MORE_SYMBOLS_LABEL
                    KeyGlyphs.draw(canvas, glyph, cx, cy, text.glyphUnit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(glyph, theme.dark))
                } else if (fit != null && run != null) {
                    // ABC and symbols page 2's ?123 glyph by glyph ([KeyLabels.modifierPens]).
                    drawGlyphRun(canvas, slot.label, fit, run, cx, cy)
                } else if (fit != null) {
                    val pens = when {
                        layout.padStyle && key.type == KeyType.TO_MORE_SYMBOLS -> padSymbolsPens
                        key.type == KeyType.TO_SYMBOLS && slot.row == slots.lastIndex -> symbolsKeyPens
                        else -> null
                    }
                    // The phone pad's "* #" a pixel higher than its fit ([KeyLabels.PAD_SYMBOLS_DY]).
                    val penDy = if (pens != null && pens === padSymbolsPens) KeyLabels.PAD_SYMBOLS_DY * text.glyphUnit else 0f
                    drawFitted(canvas, slot.label, fit, cx, cy + penDy, pens)
                } else {
                    labelPaint.textSize = text.modSize
                    canvas.drawText(slot.label, cx, cy + text.modCap / 2f - text.glyphUnit, labelPaint)
                }
            }
        }
        labelPaint.alpha = 255
        return press >= 0f && !slot.pressed
    }

    /**
     * Character keys sit on a shared baseline like Gboard's: lowercase letters centre their x-height on
     * the key, everything else (capitals, digits, symbols, punctuation) centres the cap height, so
     * commas, periods and underscores land where the font puts them rather than in the middle.
     */
    /**
     * A [VectorDigits] digit centred at ([x], [cy]), scaled with the label's cap height like the text it replaces.
     * [cy] already carries the one-handed lift ([KeyText.charDy]) the text digits beside it get; the vectors add
     * their own ([KeyLabels.vectorDigitDy]) to follow those digits' whole-pixel baselines.
     */
    private fun drawVectorDigit(canvas: Canvas, digit: KeyGlyphs.Glyph, x: Float, cy: Float) =
        KeyGlyphs.drawDigit(canvas, digit, x, cy + text.vectorDigitDy, text.letterCap * text.charScale, layout.padStyle, theme.dark, labelPaint.color, iconPaint)

    private fun drawCharKey(canvas: Canvas, slot: Slot, special: Boolean, cx: Float, keyCy: Float, alpha: Int) {
        val key = slot.key
        val shifted = shift != ShiftState.OFF
        val label = if (shifted) slot.upper else slot.label
        labelPaint.color = if (special) theme.onSpecialKey else theme.ink
        labelPaint.alpha = alpha
        labelPaint.typeface = theme.keyLabelFace
        // One-handed, smaller and the labels a pixel higher ([KeyLabels.charLabelScale]); docked these are 1 and 0.
        val unit = text.glyphUnit * text.areaScale
        val cy = keyCy + text.charDy + KeyLabels.charRowDy(text.area, layout.name, slot.row, slots.size, theme.keyLabelsFitted) * unit
        if (label.length > 1) {
            // Multi-character faces ("Pause", "Wait") use the small caption size.
            labelPaint.textSize = text.subSize
            canvas.drawText(label, cx, cy + text.subCap / 2f, labelPaint)
            return
        }
        if (isBottomPunctuation(slot)) {
            // Smaller one-handed, at the docked rule's height.
            val bottomCy = keyCy + KeyLabels.bottomSymbolDy(text.area) * unit
            if (key.emojiHint) drawCommaEmojiHint(canvas, cx, bottomCy, unit)
            drawBottomSymbol(canvas, label, cx, bottomCy, unit)
            return
        }
        if (label == "_" && !layout.padStyle) {
            // The key font's underscore is heavier and 4 px higher than Gboard's; on dark a little taller ([KeyLabels.underscoreScaleY]).
            canvas.save()
            canvas.scale(1f, KeyLabels.underscoreScaleY(theme.dark), cx, cy + KeyLabels.UNDERSCORE_CENTRE_DY * unit)
            KeyGlyphs.draw(
                canvas, KeyGlyphs.Glyph.UNDERSCORE, cx + KeyLabels.UNDERSCORE_DX * unit, cy, unit, labelPaint.color, iconPaint,
                KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.UNDERSCORE, theme.dark),
            )
            canvas.restore()
            return
        }
        if (layout.padStyle && label == "–") {
            // The font's dash is a pixel wider and sits higher than Gboard's.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.PAD_DASH, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.PAD_DASH, theme.dark))
            return
        }
        if (layout.padStyle && label == ",") {
            // Gboard's pad comma is a slanted wedge, not the font's curled comma.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.PAD_COMMA, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.PAD_COMMA, theme.dark))
            return
        }
        if (label == "✓") {
            // The fallback font's check is a heavy brush mark; Gboard's is a thin stroke.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.CHECK, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.CHECK, theme.dark))
            return
        }
        if (label == ";" && KeyLabels.vectorSemicolon(layout.padStyle, theme.keyLabelsFitted)) {
            // The key font's semicolon curls its tail; Gboard's is a straight wedge under a round dot.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.SEMICOLON, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.SEMICOLON, theme.dark))
            return
        }
        if (label == "π") {
            // Not in the key font; a vector keeps it Gboard's width whatever the system fallback is.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.PI, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.PI, theme.dark))
            return
        }
        if (label == "€" && !layout.padStyle && theme.keyLabelsFitted) {
            // The key font's € is a wider C with longer bars than Gboard's.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.EURO, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.EURO, theme.dark))
            return
        }
        if (label == "=" && KeyLabels.vectorEquals(layout.padStyle, theme.keyLabelsFitted)) {
            // The key font's bars are a pixel narrower and two closer together than Gboard's.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.EQUALS, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.EQUALS, theme.dark))
            return
        }
        if (label == "∆") {
            // Not in the key font either; the fallback face's is 8 px wider than Gboard's.
            KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.DELTA, cx, cy, unit, labelPaint.color, iconPaint, KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.DELTA, theme.dark))
            return
        }
        // Digits in the (shorter) number row are drawn smaller, in proportion to the row.
        val scale = (if (layout.hasNumberRow && slot.row == 0) KeyboardGeometry.NUMBER_ROW_WEIGHT else 1f) * text.charScale
        labelPaint.textSize = text.letterSize * scale
        val lower = if (shifted) !slot.upperLetter && slot.lowercaseLetter else slot.lowercaseLetter
        val baseline = when {
            lower -> cy + (text.letterX / 2f + unit) * scale
            layout.padStyle -> cy + text.letterCap / 2f * scale
            else -> cy + (text.letterCap / 2f + KeyLabels.CAP_DY * unit) * scale
        }
        val sub = key.sub
        val inkDx = inkDxOf(slot, shifted) * scale + KeyLabels.charLetterDx(label, text.area, theme.keyLabelsFitted) * unit
        if (label == "©") {
            // Small and raised like ® and ™ (the font's © is full size).
            labelPaint.textSize = text.letterSize * text.copyrightScale * scale
            canvas.drawText(label, cx, cy + KeyLabels.copyrightBaseline(text.letterCap, text.letterSize, text.copyrightRise) * scale, labelPaint)
        } else if (sub == null) {
            val digit = VectorDigits.glyphFor(label, layout.name, layout.padStyle, theme.keyLabelsFitted)
            if (digit != null) {
                drawVectorDigit(canvas, digit, cx, cy)
            } else {
                val dy = when {
                    layout.padStyle -> KeyLabels.padGlyphShiftDy(label, layout.name, theme.keyLabelsFitted) * unit
                    lower -> 0f
                    else -> KeyLabels.glyphShiftDy(label, layout.name, theme.keyLabelsFitted) * unit * scale
                }
                val clip = KeyLabels.tailClip(label, theme.keyLabelsFitted)
                val tittleDy = KeyLabels.tittleDy(label, text.area, theme.keyLabelsFitted) * unit
                if (clip != null) {
                    canvas.save()
                    canvas.clipRect(slot.face.left, slot.face.top, slot.face.right, baseline + dy + clip * unit * scale)
                }
                if (tittleDy != 0f) {
                    // The "i"'s dot lower than its stem: drawn twice, cut on a whole pixel between the two.
                    val cut = floor(baseline + dy - (text.letterX + KeyLabels.TITTLE_CUT * unit) * scale)
                    canvas.save()
                    canvas.clipRect(slot.face.left, slot.face.top, slot.face.right, cut)
                    drawPadGlyph(canvas, label, cx + inkDx, baseline + dy + tittleDy, slot.face)
                    canvas.restore()
                    canvas.save()
                    canvas.clipRect(slot.face.left, cut, slot.face.right, slot.face.bottom)
                    drawPadGlyph(canvas, label, cx + inkDx, baseline + dy, slot.face)
                    canvas.restore()
                } else {
                    drawPadGlyph(canvas, label, cx + inkDx, baseline + dy, slot.face)
                }
                if (clip != null) canvas.restore()
            }
        } else {
            // Phone pad: digit left of centre ("1" too), its letters right of it in the hint colour (the
            // larger + in the digit's colour).
            val digit = VectorDigits.glyphFor(label, layout.name, layout.padStyle, theme.keyLabelsFitted)
            if (digit != null) {
                drawVectorDigit(canvas, digit, KeyLabels.padDigitX(cx, label, unit) + KeyLabels.phoneVectorDigitDx(digit) * unit, cy)
            } else {
                drawPadGlyph(canvas, label, KeyLabels.padDigitX(cx, label, unit) + inkDx, baseline + KeyLabels.padGlyphShiftDy(label, layout.name, theme.keyLabelsFitted) * unit, slot.face)
            }
            if (sub == "+") {
                labelPaint.textSize = text.plusSize
                canvas.drawText(sub, KeyLabels.padCaptionX(cx, unit), cy + text.plusBaselineDy, labelPaint)
            } else if (sub.isNotEmpty()) {
                labelPaint.color = theme.hintInk
                labelPaint.alpha = alpha
                labelPaint.textSize = text.captionSize
                labelPaint.letterSpacing = KeyLabels.PAD_CAPTION_SPACING
                val captionY = cy + text.captionCap / 2f + KeyLabels.PAD_CAPTION_DY * unit
                val pens = captionPens[sub]
                if (pens != null) {
                    drawPens(canvas, sub, pens, KeyLabels.padCaptionX(cx, unit), captionY)
                } else {
                    canvas.drawText(sub, KeyLabels.padCaptionX(cx, unit), captionY, labelPaint)
                }
                labelPaint.letterSpacing = 0f
            }
        }
        key.hint?.let { hint ->
            hintPaint.color = theme.hintInk
            hintPaint.alpha = alpha
            // Floating, smaller about the ink's middle and its baseline ([KeyLabels.hintScale]).
            val hintScale = KeyLabels.hintScale(text.area)
            // 2, 6, 7 and 9 as Frog's fitted vectors: the bundled face's run their stems straight.
            val digit = VectorDigits.hintGlyphFor(hint, theme.keyLabelsFitted)
            if (digit != null) {
                val ax = VectorDigits.hintAnchorX(slot.face.right, unit) + KeyLabels.hintAreaDx(hint, text.area, theme.keyLabelsFitted) * unit
                val ay = VectorDigits.hintAnchorY(slot.face.top, unit) + KeyLabels.hintAreaDy(hint, text.area, theme.keyLabelsFitted) * unit
                if (hintScale != 1f) {
                    canvas.save()
                    canvas.scale(hintScale, hintScale, KeyLabels.hintPivotX(ax, unit), ay)
                }
                KeyGlyphs.draw(canvas, digit, ax, ay, unit, hintPaint.color, iconPaint, KeyLabels.hintDigitWeight(digit, theme.dark))
                if (hintScale != 1f) canvas.restore()
                return@let
            }
            hintPaint.typeface = theme.keyLabelMediumFace
            hintPaint.textSize = text.hintSize * text.areaScale
            hintPaint.textScaleX = KeyLabels.hintScaleX(hint, theme.keyLabelsFitted, text.area)
            val stroke = KeyLabels.hintStroke(hint, theme.keyLabelsFitted, text.area) * unit
            hintPaint.style = if (stroke > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
            hintPaint.strokeWidth = stroke
            val hintY = slot.face.top + (11f * text.glyphUnit + text.hintCap) * text.areaScale + KeyLabels.hintAreaDy(hint, text.area, theme.keyLabelsFitted) * unit
            val hintX = slot.face.right - 6.5f * unit + slot.hintDx * text.areaScale + KeyLabels.hintAreaDx(hint, text.area, theme.keyLabelsFitted) * unit
            if (hintScale != 1f) {
                canvas.save()
                canvas.scale(hintScale, hintScale, KeyLabels.hintPivotX(hintX, unit), hintY)
            }
            canvas.drawText(hint, hintX, hintY, hintPaint)
            if (hintScale != 1f) canvas.restore()
        }
    }

    /**
     * Gboard draws the bottom row's punctuation smaller and lower than a letter: "," and "." as their
     * own small shapes, "@ / < >" at [KeyLabels.BOTTOM_SYMBOL_SCALE]. [labelPaint] carries the colour.
     */
    private fun drawBottomSymbol(canvas: Canvas, label: String, cx: Float, cy: Float, unit: Float) {
        when (label) {
            "," -> KeyGlyphs.draw(
                canvas, KeyGlyphs.Glyph.COMMA, cx, cy + KeyLabels.bottomPunctuationDy(label, text.area, theme.keyLabelsFitted) * unit, unit, labelPaint.color, iconPaint,
                KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.COMMA, theme.dark),
            )
            "." -> KeyGlyphs.draw(
                canvas, KeyGlyphs.Glyph.PERIOD, cx + KeyLabels.bottomPunctuationDx(label, text.area, theme.keyLabelsFitted) * unit,
                cy + KeyLabels.bottomPunctuationDy(label, text.area, theme.keyLabelsFitted) * unit, unit, labelPaint.color, iconPaint,
                KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.PERIOD, theme.dark) + KeyLabels.periodWeight(text.area),
            )
            else -> {
                val s = KeyLabels.bottomSymbolScale(label) * text.charScale
                labelPaint.textSize = text.letterSize * s
                val dy = (if (label == "<" || label == ">") KeyLabels.ANGLE_BRACKET_DY else 0f) * unit +
                    KeyLabels.bottomSymbolShiftDy(label, text.area, theme.keyLabelsFitted) * unit
                val dx = (KeyLabels.BOTTOM_SYMBOL_DX + KeyLabels.bottomSymbolShiftDx(label, text.area, theme.keyLabelsFitted)) * unit
                canvas.drawText(label, cx + dx, cy + text.letterCap / 2f * s + dy, labelPaint)
            }
        }
    }

    /**
     * Gboard's small smiley above the comma while the globe has the emoji key's place ([Key.emojiHint]),
     * in the comma's ink ([labelPaint] carries its colour and fade).
     */
    private fun drawCommaEmojiHint(canvas: Canvas, cx: Float, cy: Float, unit: Float) {
        KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.EMOJI_HINT, cx, cy, unit, labelPaint.color, iconPaint)
    }

    private fun drawCentered(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        val fm = paint.fontMetrics
        canvas.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, paint)
    }

    /**
     * Shows the key's preview bubble. Gboard draws the glyph 1.167x the key label on the same
     * baseline rule, 7 reference px lower in the bubble than that rule puts it ("e" of x-height 44
     * from 14.5 px above the bubble centre), with three dots under it when the key has long-press
     * choices. A lower-case letter without choices (no dots) and with a descender is centred by its
     * ink instead ([OverlayStyle.previewBaseline]), so "g" sits as high as "h" does. Numpads show none.
     */
    private fun showPreviewFor(pointerId: Int, slot: Slot, newTouch: Boolean = false) {
        val o = overlay ?: return
        if (layout.padStyle) return
        val shifted = shift != ShiftState.OFF
        val lower = if (shifted) !slot.upperLetter && slot.lowercaseLetter else slot.lowercaseLetter
        val label = display(slot.key.text)
        val copyright = label == "©"
        val size = when {
            label.length > 1 -> text.subSize
            copyright -> text.letterSize * text.copyrightScale
            else -> text.letterSize
        } * PREVIEW_SCALE
        val baseline = when {
            label.length > 1 -> text.subCap / 2f
            // The key's small raised ©, scaled up like every preview glyph.
            copyright -> KeyLabels.copyrightBaseline(text.letterCap, text.letterSize, text.copyrightRise)
            lower -> text.letterX / 2f
            else -> text.letterCap / 2f
        } * PREVIEW_SCALE + PREVIEW_GLYPH_DY * text.glyphUnit
        val dots = slot.key.popup.isNotEmpty()
        // Measured on lower-case letters only (preview_g, rec_typing); capitals keep the shared rule,
        // and the overlay ink-centres only a glyph with a descender.
        val centreInk = !dots && lower && label.length == 1 && label[0].isLetter()
        // Sideways, every one-glyph preview is centred by its ink, like its key label (same face, the
        // label's offset scaled to the preview size); a label the key does not draw itself gets none.
        val labelInkDx = when {
            label.length != 1 -> 0f
            shifted && label == slot.upper -> inkDxOf(slot, upper = true)
            !shifted && label == slot.label -> inkDxOf(slot, upper = false)
            else -> 0f
        }
        val dx = OverlayStyle.previewGlyphDx(labelInkDx, PREVIEW_SCALE) +
            OverlayStyle.previewGlyphShiftDx(label, theme.keyLabelsFitted, keyArea) * text.glyphUnit
        val keyId = slot.row * PREVIEW_KEY_ROW_STRIDE + slot.col
        o.showPreview(pointerId, faceInOverlay(slot), label, KeyOverlay.PreviewStyle(size, baseline, dots, centreInk, dx), keyId, newTouch)
    }

    /** A character as typed now: upper case while Shift is on, preserving ß in popups cleanly. */
    fun display(text: String): String = when {
        shift == ShiftState.OFF || layout.name != "letters" -> text
        text == "ß" -> "ß"
        else -> text.uppercase(locale)
    }

    // endregion

    // region touch

    /** Long-press delay for accents and the globe; Gboard's default is 300 ms (a future setting). */
    var longPressDelayMs: Long
        get() = touchConfig.longPressMs
        set(value) {
            touchConfig.longPressMs = value.coerceIn(100L, 1_000L)
        }

    /**
     * Whether holding space may open the language card (the service answers: 2+ languages, as on Gboard).
     * Asked on every touch-down, so it always reflects the current languages and panels.
     */
    var spaceLongPressAvailable: () -> Boolean = { false }

    private val touchConfig = TouchConfig(theme.density, clock = TouchConfig.Clock { SystemClock.uptimeMillis() })

    /** Hit-testing and geometry for the touch machine, over the drawn [slots]. */
    private val board = object : KeyBoard<Slot> {
        override fun slotAt(x: Float, y: Float): Slot? = this@KeyboardView.slotAt(x, y)
        override fun keyOf(slot: Slot): Key = slot.key
        override fun faceDistanceSq(slot: Slot, x: Float, y: Float): Float {
            val f = slot.face
            val dx = max(0f, max(f.left - x, x - f.right))
            val dy = max(0f, max(f.top - y, y - f.bottom))
            return dx * dx + dy * dy
        }
        override fun faceCenterX(slot: Slot): Float = slot.face.centerX()
        override fun faceTop(slot: Slot): Float = slot.face.top
        override val boardWidth: Float get() = width.toFloat()
        // The overlay also covers the strip, so long-press panels may rise above the keys up to its top.
        override val popupMinTop: Float get() = -overlayDy()
        override val shiftState: ShiftState get() = shift
    }

    /** Turns the touch machine's decisions into listener calls, previews and haptics. */
    private val output = object : TouchOutput<Slot> {
        // A letter's down calls press and downPreview in the same event (rollover too): both invalidate
        // here, nothing is deferred, so its pressed face and its bubble are drawn in the same frame.
        override fun press(slot: Slot, down: Boolean) = this@KeyboardView.press(slot, down)
        // A held space typed by a newer key's down is drawn at rest in the frame of that key's press and
        // bubble (Gboard), not after its 8 ms hold in a later redraw.
        override fun letGoAtNewerDown(slot: Slot) = this@KeyboardView.press(slot, false, atNewerDown = true)
        override fun showPreview(pointer: Int, slot: Slot) = showPreviewFor(pointer, slot)
        override fun downPreview(pointer: Int, slot: Slot) = showPreviewFor(pointer, slot, newTouch = true)
        override fun hidePreview(pointer: Int, linger: Boolean) {
            overlay?.hidePreview(pointer, linger)
        }
        override fun dropLingeringPreviews() {
            overlay?.dropLingeringPreviews()
        }
        override fun keyDownFeedback(kind: KeyFeedback) = listener.onKeyFeedback(kind)
        override fun haptic(kind: TouchHaptic) = tickHaptic(
            if (kind == TouchHaptic.LONG_PRESS) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CLOCK_TICK,
        )
        override fun commitKey(slot: Slot) {
            listener.onText(display(slot.key.text))
            listener.onKeyReleaseFeedback()
        }
        override fun commitKey(slot: Slot, x: Float, y: Float) {
            // Where on its key the letter was aimed, for the error model: across in key widths (the row's
            // middle key's cell), down in rows (the pitch to the next row, or the one before for the last).
            val row = slots.getOrNull(slot.row)
            val mid = row?.getOrNull(row.size / 2)
            val keyWidth = if (mid != null && mid.key.width > 0f) mid.hit.width() / mid.key.width else 0f
            val other = slots.getOrNull(if (slot.row + 1 < slots.size) slot.row + 1 else slot.row - 1)?.firstOrNull()
            val rowPitch = if (other != null && row != null) abs(other.face.centerY() - row[0].face.centerY()) else 0f
            if (!x.isNaN() && !y.isNaN()) {
                ComposingTaps.tapped(
                    ComposingTaps.across(x, slot.face.centerX(), keyWidth),
                    ComposingTaps.down(y, slot.face.centerY(), rowPitch),
                )
            }
            commitKey(slot)
            ComposingTaps.tapped(Float.NaN, Float.NaN)
        }
        override fun commitChoice(text: String) = Choice.route(text, onShortcut = { listener.onShortcut(it) }) {
            listener.onText(display(it))
            listener.onKeyReleaseFeedback()
        }
        override fun delete(repeat: Int) = listener.onDelete(repeat)
        override fun deleteRepeatFeedback() {
            // Like LatinIME: no buzz when a held Delete has nothing left to remove.
            if (listener.canDeleteBeforeCursor()) listener.onKeyFeedback(KeyFeedback.DELETE)
        }
        override fun deleteSwipeStart() = listener.onDeleteSwipeStart()
        override fun deleteSwipe(words: Int) = listener.onDeleteSwipeUpdate(words)
        override fun deleteSwipeEnd(commit: Boolean) = listener.onDeleteSwipeCommit(commit)
        override fun deleteRelease() = listener.onDeleteRelease()
        override fun space() = listener.onSpace()
        override fun enter() = listener.onEnter()
        override fun shift(state: ShiftState, held: Boolean) = listener.onShift(state, held)
        override fun switchKey(type: KeyType) = listener.onSwitch(type)
        override fun symbolChordEnd() = listener.onSymbolChordEnd()
        override fun spaceLongPress() = listener.onSpaceLongPress()
        override fun spaceLongPressCancelled() = listener.onSpaceLongPressCancelled()
        override fun trackpad(active: Boolean) {
            // Gboard keeps every key label at full strength during the cursor drag (only space shows
            // pressed), so nothing is dimmed here.
            if (active) {
                listener.onCursorDragStart()
            } else {
                flushCursor()
                listener.onCursorDragEnd()
            }
        }
        override fun cursor(steps: Int) {
            // Batched per touch event: one selection update however many samples the event carried.
            pendingCursor += steps
        }
        override fun showMoreKeys(pointer: Int, slot: Slot, items: List<String>, panel: MoreKeysPanel) {
            overlay?.showChoices(panel, overlayDx(), overlayDy(), items.map(::display), pointer)
        }
        override fun selectMoreKey(index: Int) {
            overlay?.selectChoice(index)
        }
        override fun hideMoreKeys() {
            overlay?.hideChoices()
        }
        override fun closeMoreKeysAfterChoice() {
            // Before the choice's text: the strip refresh that text asks for waits for the panel's last frame.
            val lingers = overlay?.hideChoices(linger = true, onClosed = choicesClosed, onLastFrame = choicesLastFrame) == true
            if (lingers) listener.onChoicesClosing()
        }
        private val choicesLastFrame = Runnable { listener.onChoicesLastFrame() }
        private val choicesClosed = Runnable { listener.onChoicesClosed() }
    }

    private val machine = KeyTouchMachine(board, output, touchConfig)

    /** A finger holds ?123 (a chord): typing on the symbols page must not switch back meanwhile. */
    val isSymbolKeyHeld: Boolean get() = machine.isSymbolKeyHeld

    /** True while the machine runs; a layout swap requested meanwhile cancels touches only after it returns. */
    private var dispatching = false
    private var pendingReset = RESET_NONE
    private var pendingCursor = 0
    private var scheduledAt = KeyTouchMachine.NO_DEADLINE
    private val timerTick = Runnable {
        scheduledAt = KeyTouchMachine.NO_DEADLINE
        dispatching = true
        try {
            machine.onTimer(SystemClock.uptimeMillis())
        } finally {
            dispatching = false
        }
        afterDispatch()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        KeyLatencyTrace.touchStart(event)
        dispatching = true
        try {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Every sample of this gesture (all its fingers) as it comes, not batched to the next
                    // vsync: a slide, trackpad drag or glide never runs a frame behind the finger. The
                    // framework honours this on ACTION_DOWN only, for the whole gesture.
                    requestUnbufferedDispatch(event)
                    // A new gesture: any pointer still tracked lost its UP; its bubble lingers as a lifted one.
                    glide.cancel()
                    if (machine.pointerCount > 0) machine.cancelAll(lingerPreviews = true)
                    pointerDown(event, 0)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // Glide: another finger never interrupts a glide in progress (the machine never sees it).
                    if (!glide.isGliding) pointerDown(event, event.actionIndex)
                }
                MotionEvent.ACTION_MOVE -> {
                    // Replay historical samples too (should the system still batch some), so fast flicks
                    // on the trackpad and slides lose no travel.
                    val history = event.historySize
                    for (i in 0 until event.pointerCount) {
                        val id = event.getPointerId(i)
                        // Glide: once a touch glides, its moves (history included) are the glide's.
                        if (glide.move(event, i, blocked = machine.blocksGlide(id))) continue
                        for (h in 0 until history) {
                            machine.move(id, event.getHistoricalX(i, h), event.getHistoricalY(i, h), event.getHistoricalEventTime(h))
                        }
                        machine.move(id, event.getX(i), event.getY(i), event.eventTime)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val i = event.actionIndex
                    val id = event.getPointerId(i)
                    // Android 13+ marks palm and accidental touches as cancelled: they type nothing.
                    if (Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) {
                        glide.cancelPointer(id)
                        machine.cancel(id)
                    } else {
                        pointerUp(id, event.getX(i), event.getY(i), event.eventTime)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    glide.cancel()
                    machine.cancelAll()
                }
            }
        } finally {
            dispatching = false
        }
        afterDispatch()
        KeyLatencyTrace.touchEnd()
        return true
    }

    private fun pointerDown(event: MotionEvent, i: Int) {
        val id = event.getPointerId(i)
        val x = event.getX(i)
        val y = event.getY(i)
        touchConfig.spaceLongPressEnabled = spaceLongPressAvailable()
        machine.down(id, x, y, event.eventTime)
        // Glide: a letter touch may become a glide (never while a long-press panel owns the keyboard).
        val letter = !machine.blocksGlide(id) && slotAt(x, y)?.let { isGlideLetter(it.key) } == true
        // Its show waits ONSET_MIN_MS from when this touch-down is handled, not from its event time: the
        // input pipeline may hand it over some ms late.
        val handled = touchConfig.handledAt(event.eventTime)
        if (xyz.beffa.frog.companion.BuildConfig.DEBUG) Log.d("FrogGlide", "down handled +${handled - event.eventTime} ms")
        // A new touch with no glide in progress: a key an earlier glide held is that glide's no more.
        if (!glide.isGliding) dropGlideKey()
        glide.down(id, x, y, event.eventTime, letter, handledAt = handled)
    }

    private fun pointerUp(id: Int, x: Float, y: Float, time: Long) {
        KeyLatencyTrace.keyUp()
        // Glide: older fingers type before the glided word; a glide that typed its word lifts without
        // typing its key, one that typed nothing was handed back (onGlideReverted) and lifts as a key.
        if (glide.isGlidingPointer(id)) machine.flushOlderThanGlide(id, time)
        if (glide.up(id, x, y, time)) machine.glideTyped(id) else machine.up(id, x, y, time)
        KeyLatencyTrace.keyUpDone()
    }

    private fun afterDispatch() {
        flushCursor()
        val reset = pendingReset
        if (reset != RESET_NONE) {
            pendingReset = RESET_NONE
            resetTouches(keepLingeringPreviews = reset == RESET_TOUCHES)
        }
        reschedule()
    }

    private fun flushCursor() {
        val steps = pendingCursor
        if (steps == 0) return
        pendingCursor = 0
        tickHaptic(HapticFeedbackConstants.CLOCK_TICK)
        listener.onCursor(steps)
    }

    /**
     * The long-press panel a held letter will open is laid out and its layers recorded this long before
     * it is due ([KeyOverlay.prepareChoices]), so its first pop-in frame is not the one that rasterises
     * its shadows and comes late (r08: Frog's light panel showed 37 ms after Gboard's, its second frame
     * already at 0.98 of full size).
     */
    private val prepPanel = MoreKeysPanel()
    private val prepSchedule = PanelPrepSchedule(PANEL_PREP_LEAD_MS)
    private val prepTick = Runnable {
        val slot = machine.layoutUpcomingMoreKeys(prepPanel) ?: return@Runnable
        overlay?.prepareChoices(prepPanel, overlayDx(), overlayDy(), slot.key.popup.map(::display))
    }

    /** Keeps the panel preparation posted for the machine's next letter long-press, and drops a stale one. */
    private fun schedulePanelPrep() {
        val action = prepSchedule.update(machine.upcomingMoreKeysAt())
        if (action and PanelPrepSchedule.DROP != 0) {
            // The panel prepared is not the next one any more (opened, or the finger lifted or moved on).
            handler.removeCallbacks(prepTick)
            overlay?.dropPrepared()
        }
        if (action and PanelPrepSchedule.POST != 0) handler.postAtTime(prepTick, prepSchedule.prepAt)
    }

    /** Keeps exactly one timer posted, at the machine's earliest long-press or repeat deadline. */
    private fun reschedule() {
        schedulePanelPrep()
        val at = machine.nextDeadline()
        if (at == scheduledAt) return
        handler.removeCallbacks(timerTick)
        scheduledAt = at
        if (at != KeyTouchMachine.NO_DEADLINE) handler.postAtTime(timerTick, at)
    }

    private fun slotAt(x: Float, y: Float): Slot? {
        if (slots.isEmpty()) return null
        val row = slots.firstOrNull { r -> y < r.first().hit.bottom } ?: slots.last()
        return row.firstOrNull { x < it.hit.right } ?: row.last()
    }

    /** Ends every touch without typing and removes previews and popups at once (keyboard hidden or detached). */
    fun cancelAll() {
        if (dispatching) {
            pendingReset = RESET_ALL
            return
        }
        resetTouches(keepLingeringPreviews = false)
    }

    /** A new layout replaced the keys under the fingers: end the touches, but let released previews fade out. */
    private fun cancelTouchesForNewLayout() {
        if (dispatching) {
            if (pendingReset == RESET_NONE) pendingReset = RESET_TOUCHES
            return
        }
        resetTouches(keepLingeringPreviews = true)
    }

    private fun resetTouches(keepLingeringPreviews: Boolean) {
        glide.cancel()
        dispatching = true
        try {
            machine.cancelAll()
        } finally {
            dispatching = false
        }
        // The machine is empty now, so a layout swap it triggered while cancelling has nothing left to cancel.
        pendingReset = RESET_NONE
        pendingCursor = 0
        for (row in slots) for (slot in row) {
            slot.pressed = false
            slot.releasedAt = 0L
        }
        if (keepLingeringPreviews) overlay?.hideChoices() else overlay?.clearAll()
        handler.removeCallbacks(timerTick)
        scheduledAt = KeyTouchMachine.NO_DEADLINE
        handler.removeCallbacks(prepTick)
        prepSchedule.reset()
        overlay?.dropPrepared()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        cancelAll()
        super.onDetachedFromWindow()
    }

    /**
     * [slot] pressed or let go; let go at a newer key's down ([atNewerDown]) it may be idle at once, with
     * no [PreviewTiming.pressHoldMs] ([PreviewTiming.letGoAt]).
     */
    private fun press(slot: Slot, down: Boolean, atNewerDown: Boolean = false) {
        if (down) {
            slot.releasedAt = 0L
            slot.pressed = true
        } else if (slot.pressed) {
            slot.pressed = false
            slot.releasedAt = PreviewTiming.letGoAt(SystemClock.uptimeMillis(), slot.key.type, layout.padStyle, atNewerDown)
        }
        // Runs in the next frame's animation phase, before that frame's traversal, which also draws the
        // overlay's invalidate() for a bubble shown in the same event: press and bubble land together.
        postInvalidateOnAnimation()
    }

    // region glide

    /** Glides start only on letters of the letters layout (never on Shift, ?123, space, delete, or , .). */
    private fun isGlideLetter(key: Key): Boolean =
        key.type == KeyType.CHAR && layout.name == "letters" && key.text.length == 1 && key.text[0].isLetter()

    private fun buildGlideKeyboard(): GlideKeyboard? {
        if (layout.name != "letters") return null
        val builder = GlideKeyboard.Builder()
        var pitch = 0f
        // Row pitch: from one letter row's key centres to the next's (the decoder counts rows in it).
        var rowPitch = 0f
        var firstRowY = Float.NaN
        var rowHeight = 0f
        for (row in slots) {
            var prev: Slot? = null
            for (slot in row) {
                if (!isGlideLetter(slot.key)) {
                    prev = null
                    continue
                }
                builder.add(slot.key.text[0], slot.face.centerX(), slot.face.centerY())
                if (prev != null && pitch == 0f) pitch = slot.face.centerX() - prev.face.centerX()
                if (rowHeight == 0f) rowHeight = slot.hit.height()
                val y = slot.face.centerY()
                if (firstRowY.isNaN()) firstRowY = y else if (rowPitch == 0f && y > firstRowY) rowPitch = y - firstRowY
                prev = slot
            }
        }
        return builder.build(pitch, if (rowPitch > 0f) rowPitch else rowHeight)
    }

    /** [GlideInput.onTimer] at the time it asked for (a live update the finger's stop left waiting). */
    private val glideTick = Runnable {
        dispatching = true
        try {
            glide.onTimer(SystemClock.uptimeMillis())
        } finally {
            dispatching = false
        }
        afterDispatch()
    }

    /**
     * The trail's ribbon first drew the glide, in the overlay's draw: a key still held lets go before the
     * overlay draws the bubbles ([glideKeyHold]: only when this draw came past the hold's end before
     * [glideKeyLetGo] and [glideTrailHoldEnd] ran, which let it go otherwise), and its first live word shows
     * from the next frame.
     */
    private val glideTrailFirstFrame = Runnable {
        letGoGlideKey()
        glide.onTrailFirstFrame()
    }

    /**
     * Draws the overlay in the frame being started: the one at the end of a new stroke's hold, the ribbon's
     * first (it always draws the new stroke, [GlideKeyHold]). The glide's key let go of its press and
     * preview in the frame before ([glideKeyLetGo]); one still held ([glideKeyHold]: that frame came late)
     * lets go here.
     */
    private val glideTrailHoldEnd = Runnable {
        letGoGlideKey()
        overlay?.invalidate()
    }

    /**
     * Runs as the frame before the ribbon's first starts ([GlideKeyHold.letGoDelay], posted by
     * [glideTrailFrameAt]; on a display over 60 Hz, a 60 Hz frame's worth of frames before it): the glide's
     * key lets go of its press and preview, so that frame shows neither bubble nor ribbon (r24: one blank
     * frame, as Gboard's). Only the show it was posted for ([GlideKeyHold.arm]): one left posted by a glide
     * that ended before it ran lets no later glide's key go.
     */
    private val glideKeyLetGo = Runnable { letGoGlideKey(glideKeyHold.letGoArmed()) }

    /** The glide key's press and preview, kept from the glide's show to the frame before its ribbon's first. */
    private val glideKeyHold = GlideKeyHold()

    /** Nothing held any more ([GlideKeyHold.drop]), and no let-go left posted for it. */
    private fun dropGlideKey() {
        glideKeyHold.drop()
        overlay?.removeCallbacks(glideKeyLetGo)
    }

    /** The display's frame interval (ms) as the glide on screen showed ([GlideHost.onGlideShown]), for [glideKeyLetGo]. */
    private var glideFrameMs = GlideKeyHold.DEFAULT_FRAME_MS

    /**
     * The glide key [glideKeyHold] keeps lets go now, while its glide still shows: in the hold-end frame's
     * callback the keys are redrawn in that frame (press asks for the next frame's), in the overlay's draw
     * the bubble is gone from it.
     */
    private fun letGoGlideKey(id: Int = glideKeyHold.letGo()) {
        if (id == GlideKeyHold.NONE || !glide.isGlidingPointer(id) || !glide.isShown) return
        machine.glideShown(id)
        invalidate()
    }

    /**
     * The trail asks for the frame at the end of a new stroke's hold ([GlideTrail.frameRequest]): it draws
     * none until then. Runs as a frame starts at [time] or later, so that frame's draw shows the ribbon.
     * Asked inside the frame of recognition's draw; a key still held lets go one frame before that frame
     * ([glideKeyLetGo]), or now, before the overlay draws the bubbles, when this frame is that one.
     */
    private val glideTrailFrameAt = GlideTrail.FrameRequest { time ->
        val o = overlay ?: return@FrameRequest
        val now = SystemClock.uptimeMillis()
        o.removeCallbacks(glideTrailHoldEnd)
        o.postOnAnimationDelayed(glideTrailHoldEnd, TrailHoldFrames.delay(time, now))
        o.removeCallbacks(glideKeyLetGo)
        if (glideKeyHold.held == GlideKeyHold.NONE) return@FrameRequest
        val vsync = o.drawingTime
        val letGo = GlideKeyHold.letGoDelay(time, if (vsync > 0L) vsync else now, now, glideFrameMs)
        if (letGo == GlideKeyHold.NOW) {
            letGoGlideKey()
        } else {
            o.postOnAnimationDelayed(glideKeyLetGo, letGo)
            glideKeyHold.arm()
        }
    }

    private inner class GlideHost : GlideInput.Host {
        override fun glideKeyboard(): GlideKeyboard? = glideKeys ?: buildGlideKeyboard()?.also { glideKeys = it }

        override fun onGlideStarted(pointerId: Int) {
            // The machine's rollover, chord releases and long-press no longer type the key under the
            // glide; its press and preview stay until the glide shows (at once, once out of its key).
            machine.glideStarted(pointerId)
        }

        override fun onGlideFollow(pointerId: Int, x: Float, y: Float) {
            // Only before the show: a shown glide's held key stays where it is.
            if (glideKeyHold.held != pointerId) machine.glideFollow(pointerId, x, y)
        }

        override fun onGlideShown(pointerId: Int) {
            // The key lets go silently: Gboard gives no haptic, sound or preview once the trail shows. Its
            // press and preview stay through the frame of recognition and the trail's hold, which show none
            // of the new trail (GlideTrail.start), and go (no linger) one frame before the ribbon's first
            // (r24, [glideKeyLetGo]: a frame of the display's refresh interval, read here once per glide), or
            // in it when that frame came late (the hold-end callback); nothing shows them again during the
            // glide. With no ribbon to wait for they go now.
            glideFrameMs = GlideKeyHold.frameMs(display?.refreshRate ?: 0f)
            if (glideKeyHold.shown(pointerId, ribbonFollows = glide.showTrail && overlay != null)) machine.glideShown(pointerId)
        }

        override fun scheduleGlideTimer(time: Long) {
            val h = handler ?: return
            h.removeCallbacks(glideTick)
            if (time != GlideInput.NO_TIMER) h.postAtTime(glideTick, time)
        }

        override fun onGlideReverted(pointerId: Int, x: Float, y: Float, retarget: Boolean) {
            // A key press again: a key still held keeps its press and preview.
            dropGlideKey()
            machine.glideReverted(pointerId, if (retarget) slotAt(x, y)?.takeIf { isGlideLetter(it.key) } else null)
        }

        override fun glideTrail(offset: FloatArray): GlideTrail? {
            val o = overlay ?: return null
            offset[0] = overlayDx()
            offset[1] = overlayDy()
            o.glideTrail.onFirstFrame = glideTrailFirstFrame
            o.glideTrail.frameRequest = glideTrailFrameAt
            return o.glideTrail
        }

        override fun invalidateTrail() {
            val o = overlay ?: return
            // A move while a new stroke is held shows nothing: the frame at the hold's end is asked for.
            if (!o.glideTrail.moveAsksFrame(SystemClock.uptimeMillis())) return
            o.postInvalidateOnAnimation()
        }

        override val shift: ShiftState get() = this@KeyboardView.shift
    }

    // endregion

    private val loc = IntArray(2)
    private val overlayLoc = IntArray(2)
    private val overlayRect = RectF()

    private fun overlayDx(): Float {
        val o = overlay ?: return 0f
        getLocationInWindow(loc)
        o.getLocationInWindow(overlayLoc)
        return (loc[0] - overlayLoc[0]).toFloat()
    }

    private fun overlayDy(): Float {
        val o = overlay ?: return 0f
        getLocationInWindow(loc)
        o.getLocationInWindow(overlayLoc)
        return (loc[1] - overlayLoc[1]).toFloat()
    }

    /** [slot]'s face in overlay coordinates, in a reused rect (the overlay copies what it keeps). */
    private fun faceInOverlay(slot: Slot): RectF {
        overlayRect.set(slot.face)
        val o = overlay ?: return overlayRect
        getLocationInWindow(loc)
        o.getLocationInWindow(overlayLoc)
        overlayRect.offset((loc[0] - overlayLoc[0]).toFloat(), (loc[1] - overlayLoc[1]).toFloat())
        return overlayRect
    }

    // endregion

    private companion object {
        const val PREVIEW_SCALE = 1.167f
        /** How much lower than the key's baseline rule Gboard sets a preview glyph, in reference px. */
        const val PREVIEW_GLYPH_DY = 7f
        /** Bubble identity per key: row * stride + column. */
        const val PREVIEW_KEY_ROW_STRIDE = 1_000
        const val NUM_KEY_TOP = "12"
        const val NUM_KEY_BOTTOM = "34"
        /** How long before a letter's long-press its panel is prepared ([schedulePanelPrep]): three 60 Hz frames. */
        const val PANEL_PREP_LEAD_MS = 50L
        const val RESET_NONE = 0
        const val RESET_TOUCHES = 1
        const val RESET_ALL = 2
    }
}

/** Key-area text sizes in view pixels; caps are the measured cap heights the sizes produce. */
private class KeyText {
    var glyphUnit = 1f
    /** [glyphUnit] for the function keys' vector glyphs (Shift, Delete, emoji, Enter, the pads' space; the globe keeps [glyphUnit]). */
    var functionUnit = 1f
    var letterSize = 0f
    var letterCap = 0f
    var letterX = 0f
    var hintSize = 0f
    var hintCap = 0f
    /** Character keys' vector glyphs and corner hints against [glyphUnit] ([KeyLabels.charLabelScale]; 1 docked). */
    var areaScale = 1f
    /** Character keys' text glyphs against [letterSize] (one-handed, [areaScale] of the unclamped 50 px caps; 1 docked). */
    var charScale = 1f
    /** Character keys' labels moved down by this (px; [KeyLabels.charLabelDy]); the corner hints stay. */
    var charDy = 0f
    /** The symbols page's vector digits moved down by this on top of [charDy] (px; [KeyLabels.vectorDigitDy]). */
    var vectorDigitDy = 0f
    var area = KeyArea.DOCKED
    var modSize = 0f
    var modCap = 0f
    var subSize = 0f
    var subCap = 0f
    var captionSize = 0f
    var captionCap = 0f
    var plusSize = 0f
    var plusBaselineDy = 0f
    var copyrightScale = 1f
    /** Baseline shift of © as a fraction of the letter size (negative = up). */
    var copyrightRise = 0f
    var spaceSize = 0f
    /** The 12/34 key's lines ([KeyLabels.NUM_KEY_TOP], [KeyLabels.NUM_KEY_BOTTOM]). */
    var numKeyTop = LabelFit(0f, 0f, 0f, 0f)
    var numKeyBottom = LabelFit(0f, 0f, 0f, 0f)
}

/**
 * Key previews and long-press panels drawn above the keyboard and strip. Previews pop in, stay fully
 * opaque for [PreviewTiming.LINGER_MS] (48 ms) after their own key-up and then go in a single frame,
 * but never beside a newer touch's bubble ([PreviewTiming.Pool]): a new key's bubble removes the
 * released ones in the frame it first draws, and a key lifted while a newer one is held goes at once.
 * On r18c, both keyboards driven by the same uinput timeline, Gboard showed no frame of rec_typing with
 * two bubbles (Frog's earlier stacking showed 15 and 12) and in rec_rollover two only while two keys
 * were held, one recorded frame at a time, never three; the newest is drawn on top. While a
 * long-press panel is open nothing behind it is dimmed
 * ([OverlayStyle.DIM_BEHIND]); the panel itself is Gboard's: the key colour, a soft two-layer shadow,
 * rounded ends and a round selection in the Enter key's colours, popping in from the pressed key's
 * top centre ([MoreKeysStyle]) and, once a choice is typed, staying for two more frames over the
 * unchanged strip, then gone in the frame the strip shows its new words ([PanelClose],
 * [ChoiceCloseGate]); a panel left without typing closes at once.
 */
@SuppressLint("ViewConstructor")
class KeyOverlay(context: Context, private val theme: KeyboardTheme) : View(context) {
    /**
     * How a key preview draws its glyph: text size, baseline below the bubble centre and more-keys
     * dots; with [centreInk] a glyph with a descender gets a baseline that centres its own ink instead
     * ([OverlayStyle.previewBaseline]). [dx] moves it right of the bubble centre so its ink is centred
     * there ([OverlayStyle.previewGlyphDx]).
     */
    class PreviewStyle(val textSize: Float, val baseline: Float, val dots: Boolean, val centreInk: Boolean = false, val dx: Float = 0f)

    /** What a bubble shows; its timing lives in [pool] at the same index. */
    private class PreviewEntry {
        val rect = RectF()
        var label = ""
        var style: PreviewStyle? = null
        /** The glyph's baseline below the bubble centre, resolved once when the bubble is shown. */
        var baseline = 0f
    }

    /**
     * Top of the keyboard in this view (the overlay also covers [KeyboardFrame]'s headroom band over
     * the app) and the floating card's corner radius. [KeyboardFrame] still reports both; nothing uses
     * them since the overlay no longer dims anything behind a long-press panel ([OverlayStyle.DIM_BEHIND]).
     */
    var scrimTop = 0f
    var scrimRadius = 0f

    /** A small pool of bubbles, held and lingering; nothing is allocated per key. */
    private val pool = PreviewTiming.Pool(MAX_PREVIEWS)
    private val previews = Array(MAX_PREVIEWS) { PreviewEntry() }
    /** Visible bubbles, oldest first, filled per frame by [PreviewTiming.Pool.drawOrder]. */
    private val previewOrder = IntArray(MAX_PREVIEWS)
    private var choicesPanel: MoreKeysPanel? = null
    /**
     * The selection inks for this theme: Gboard's exact roles on its own colour scheme, a legible
     * fallback where another palette's Enter ink would vanish on its panel ([OverlayStyle.choiceInks]).
     */
    private val choiceInks = OverlayStyle.choiceInks(
        panel = theme.key,
        ink = theme.ink,
        circle = theme.enterKey,
        circleInk = theme.onEnterKey,
        gboardScheme = theme.style == KeyboardThemeStyle.DYNAMIC || theme.style == KeyboardThemeStyle.CLEAN,
    )
    /**
     * The panel's pop-in step per drawn frame ([MoreKeysStyle.PopInClock]): no panel in frames before
     * [MoreKeysStyle.PANEL_SHOW_LAG_MS] after it opened (the long-pressed key's bubble still drawn), then
     * the first step in the first frame at or after it, with that bubble gone, each later frame at most
     * the next, at rest from the fourth ([PanelReveal]).
     */
    private val reveal = PanelReveal()
    /** Tells the lingering panel's hook at the start of its last frame, before it is drawn ([LingerClose.runLastFrame]). */
    private val lastFrame: Choreographer.FrameCallback = Choreographer.FrameCallback { panelClose.runLastFrame(panelUp = choicesPanel != null) }
    /** Removes the lingering panel at the start of the frame it is gone in ([finishClose]). */
    private val closeFrame: Choreographer.FrameCallback = Choreographer.FrameCallback { finishClose() }
    /**
     * A typed choice closed the panel: it is drawn in the next two frames, the strip under it unchanged
     * in the first; [lastFrame] lets the strip change before the second is drawn, and [closeFrame]
     * removes the panel before the third ([LingerClose]).
     */
    private val panelClose: LingerClose = LingerClose(object : LingerClose.Frames {
        override fun post(last: Boolean) = Choreographer.getInstance().postFrameCallback(if (last) lastFrame else closeFrame)
        override fun remove(last: Boolean) = Choreographer.getInstance().removeFrameCallback(if (last) lastFrame else closeFrame)
    })
    private var choicesDx = 0f
    private var choicesDy = 0f
    private var choices: List<String> = emptyList()
    /** Per choice: the comma panel's shortcut it stands for, or null for text (resolved once per panel). */
    private var choiceKinds: Array<ShortcutKind?> = emptyArray()
    private var selected = 0

    /** Panel glyph size and cap height, measured once per panel from the key face. */
    private var choiceTextSize = 0f
    private var choiceCap = 0f

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fm = Paint.FontMetrics()
    private val bounds = Rect()
    private val panelRect = RectF()
    private val cellRect = RectF()

    /**
     * This view's top-left corner on the screen and the display's full width, px: the shadows' light
     * sits over the display's top centre ([OverlayStyle.SHADOW_LIGHT_SHIFT_X]). The corner is read
     * when a bubble or a panel is shown ([updateLight]), so the floating keyboard's shadows follow it
     * too; the width when attached and on a configuration or size change ([readScreenWidth]).
     */
    private val onScreen = IntArray(2)
    private val realSize = android.graphics.Point()
    private var screenLeft = 0f
    private var screenTop = 0f
    private var screenWidth = 0f

    /** The overlay's shadow layers for this theme ([OverlayStyle.panelKeyShadow]); dark keeps the r11 ones. */
    private val panelKeyShadow = OverlayStyle.panelKeyShadow(theme.dark)
    private val panelAmbientShadow = OverlayStyle.panelAmbientShadow(theme.dark)
    private val previewNearShadow = OverlayStyle.previewNearShadow(theme.dark)
    private val previewFarShadow = OverlayStyle.previewFarShadow(theme.dark)

    /**
     * The pop-in's layers ([recordPopIn]): the shadows and the body, each rendered once into its own
     * cached layer that the pop-in frames only scale and fade. Drawn under [popBounds] (panel plus the
     * shadow's reach); [popLayers] says whether they are recorded for the current panel and selection.
     */
    private val popShadow = RenderNode("FrogPanelShadow").apply { setUseCompositingLayer(true, null) }
    private val popBody = RenderNode("FrogPanelBody").apply { setUseCompositingLayer(true, null) }
    private val popNodes = arrayOf(popShadow, popBody)
    private val popBounds = Rect()
    private val popLayers = PopInLayers()
    private val popRecorded get() = popLayers.isRecorded

    /**
     * The layers recorded ahead for the panel a held key is about to open ([prepareChoices]), drawn
     * invisibly in every frame until it opens so the RenderThread has them rasterised: the pop-in's
     * first frame then only composites them. [prepared] says which panel they show.
     */
    private val prepared = PreparedPanel()

    /**
     * Debuggable builds log each pop-in's frames once it ends: each frame's time after the first (a
     * dropped vsync shows as a gap of two frames), the pop-in step it drew ([reveal]) and its
     * UI-thread cost (recording the frame, not the RenderThread's rasterising and compositing: for
     * that, `adb shell dumpsys gfxinfo <pkg> framestats`).
     */
    private val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val popTraceElapsed = LongArray(POP_TRACE_FRAMES)
    private val popTraceStep = IntArray(POP_TRACE_FRAMES)
    private var popTraceFirst = 0L
    private val popTraceCostNs = LongArray(POP_TRACE_FRAMES)
    private var popTraceCount = 0
    private var popTraceLogged = 0
    private val popTraceLog = Runnable {
        val n = popTraceLogged.coerceAtMost(POP_TRACE_FRAMES)
        val line = StringBuilder("Panel pop-in frames (ms after the first / pop-in step / UI-thread record ms):")
        for (i in 0 until n) {
            line.append(' ').append(popTraceElapsed[i]).append('/').append(popTraceStep[i]).append('/')
                .append(String.format(Locale.ROOT, "%.2f", popTraceCostNs[i] / 1e6))
        }
        Log.d("FrogKeyboard", line.toString())
    }
    /** The glide trail, drawn under previews and popups. */
    val glideTrail = GlideTrail(theme)

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onTouchEvent(event: MotionEvent?) = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    /**
     * Shows Gboard's key preview: a 54 dp circle in the key colour, centred 53.1 dp above the key and
     * free to rise above the keyboard's top edge, shifted sideways only to stay on screen
     * ([OverlayStyle.PREVIEW_RISE_DP]). A key down ([newTouch]) removes the bubbles of keys already
     * let go, in the frame this one first draws; [keyId] (any stable number per key) lets a key pressed
     * again while its bubble lingers take that bubble back. A key down never moves an earlier touch's
     * bubble still held under the same pointer id; a slide (the default) moves the finger's own bubble.
     */
    fun showPreview(
        pointerId: Int,
        key: RectF,
        label: String,
        style: PreviewStyle? = null,
        keyId: Int = PreviewTiming.Pool.NO_KEY,
        newTouch: Boolean = false,
    ) {
        val now = SystemClock.uptimeMillis()
        val m = theme.metrics
        updateLight()
        val d = m.glyph(OverlayStyle.PREVIEW_DIAMETER_DP)
        val cx = OverlayStyle.previewCentreX(key.centerX(), d, width.toFloat())
        val cy = key.centerY() - m.glyph(OverlayStyle.PREVIEW_RISE_DP)
        val e = previews[pool.show(pointerId, now, keyId, newTouch)]
        e.rect.set(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f)
        e.label = label
        e.style = style
        e.baseline = style?.baseline ?: 0f
        if (style != null && style.centreInk) {
            text.typeface = theme.keyLabelFace
            text.textSize = style.textSize
            text.getTextBounds(label, 0, label.length, bounds)
            e.baseline = OverlayStyle.previewBaseline(
                style.baseline, bounds.top.toFloat(), bounds.bottom.toFloat(), style.textSize, m.glyph(OverlayStyle.PREVIEW_INK_DY_DP),
            )
        }
        // Typing on drops a panel still lingering after its choice was typed.
        if (panelClose.isClosing) dropChoices()
        invalidate()
    }

    fun hidePreview(pointerId: Int, linger: Boolean = true) {
        // The long-pressed key's bubble stays until the frame that first draws its panel.
        if (reveal.keepsBubble(pointerId, linger)) return
        if (pool.release(pointerId, SystemClock.uptimeMillis(), linger) >= 0) invalidate()
    }

    /** Lingering bubbles go at once (the trackpad or the language card took over); held ones stay. */
    fun dropLingeringPreviews() {
        if (pool.dropReleased()) invalidate()
    }

    /**
     * Shows [panel] (laid out in keyboard coordinates, offset by [dx], [dy] into this view) with the
     * default selected, opened by [pointerId]'s long-press. It is first drawn in the first frame at
     * least [MoreKeysStyle.PANEL_SHOW_LAG_MS] from now; until then that pointer's bubble stays.
     */
    fun showChoices(panel: MoreKeysPanel, dx: Float, dy: Float, items: List<String>, pointerId: Int) {
        // The layers recorded ahead for this very panel are its pop-in's: its first frame only composites them.
        val ready = prepared.open(panel, dx, dy, items, popRecorded)
        if (!ready && popRecorded) releasePopIn()
        choicesPanel = panel
        setChoices(panel, dx, dy, items)
        // A panel replaced before its reveal lets its bubble go first.
        reveal.show(SystemClock.uptimeMillis(), pointerId, pool)
        popTraceCount = 0
        // A panel still lingering is replaced: its close is done.
        panelClose.done()
        invalidate()
    }

    /**
     * Records the pop-in's layers for [panel], which a held key will open in a moment (its long-press
     * is about [KeyboardView.PANEL_PREP_LEAD_MS] away), and draws them invisibly from the next frame on,
     * so the RenderThread rasterises the shadows before the panel is due. Nothing changes on screen:
     * they are drawn at [PREP_ALPHA], at the pop-in's first-frame size.
     */
    fun prepareChoices(panel: MoreKeysPanel, dx: Float, dy: Float, items: List<String>) {
        if (choicesPanel != null) return
        if (popRecorded) releasePopIn()
        setChoices(panel, dx, dy, items)
        panelRect.set(panel.left + dx, panel.top + dy, panel.right + dx, panel.bottom + dy)
        recordPopIn(panel)
        prepared.hold(panel, dx, dy, items)
        invalidate()
    }

    /** Forgets the layers [prepareChoices] recorded: the held key's panel will not open (or not that one). */
    fun dropPrepared() {
        if (!prepared.release()) return
        if (choicesPanel == null && popRecorded) releasePopIn()
        invalidate()
    }

    private fun setChoices(panel: MoreKeysPanel, dx: Float, dy: Float, items: List<String>) {
        updateLight()
        choicesDx = dx
        choicesDy = dy
        choices = items
        choiceKinds = Array(items.size) { Choice.shortcutOf(items[it]) }
        selected = panel.selected
        measureChoiceText()
    }

    /** Gboard's panel letters: 47 px caps at 1080 px, a little under the key's own 50. */
    private fun measureChoiceText() {
        text.typeface = theme.keyLabelFace
        text.textSize = 1000f
        text.getTextBounds("H", 0, 1, bounds)
        val ratio = (bounds.height() / 1000f).let { if (it in 0.3f..0.95f) it else 0.711f }
        choiceCap = theme.metrics.glyph(MoreKeysStyle.GLYPH_CAP_DP)
        choiceTextSize = choiceCap / ratio
    }

    /** [i] is -1 when nothing is selected. */
    fun selectChoice(i: Int) {
        if (i != selected) {
            selected = i
            // A selection made during the pop-in shows in its body layer too: that one is recorded again
            // (the shadows' layer stays, so no pop-in frame re-blurs them).
            popLayers.selectionChanged()
            invalidate()
        }
    }

    /**
     * Closes the panel: at once, or with [linger] (its choice is being typed) after the next two
     * frames, still drawn as it was meanwhile, and removed by a frame callback at the start of the
     * third ([LingerClose], [finishClose]), which then runs [onClosed]. [onLastFrame] runs at the start of
     * the second, before it is drawn ([LingerClose.runLastFrame]): a strip rebuilt there shows under the panel in that
     * frame. True when this call started such a linger ([onClosed] then runs once, also when the panel is
     * dropped or replaced first; [onLastFrame] then never does).
     */
    fun hideChoices(linger: Boolean = false, onClosed: Runnable? = null, onLastFrame: Runnable? = null): Boolean {
        if (choicesPanel == null) return false
        // A panel never drawn yet (lifted within its show lag) has no frames to linger in: it goes at once.
        if (linger && reveal.canLingerOnClose) {
            if (!panelClose.choiceTyped(onClosed, onLastFrame)) return false
            invalidate()
            return true
        }
        dropChoices()
        invalidate()
        return false
    }

    /** Forgets the panel; callers outside onDraw invalidate. */
    private fun dropChoices() {
        // A bubble kept for the panel's first frame goes with it.
        reveal.close(pool, SystemClock.uptimeMillis())
        choicesPanel = null
        if (popRecorded) releasePopIn()
        choices = emptyList()
        choiceKinds = emptyArray()
        panelClose.done()
    }

    /**
     * The frame the lingering panel is gone in, before it is drawn: the panel is dropped and its
     * onClosed runs ([LingerClose.done]), so anything it invalidates (the strip) is drawn in this same frame.
     */
    private fun finishClose() {
        if (!panelClose.closeFrameRan(panelUp = choicesPanel != null)) return
        dropChoices()
        invalidate()
    }

    fun clearAll() {
        pool.clear()
        glideTrail.clear()
        hideChoices()
        dropPrepared()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        // The pop-in steps on the frame clock (this frame's vsync time, as view animations do): one
        // step per drawn frame, however late its draw starts ([MoreKeysStyle.PopInClock]).
        val frameTime = drawingTime.takeIf { it > 0L } ?: now
        val panel = choicesPanel
        // Taken before the bubbles are drawn: the panel's first frame drops the long-pressed key's bubble.
        val step = if (panel != null) reveal.frame(frameTime, pool, now) else MoreKeysStyle.POP_IN_STEPS
        val trailAt = StripTrace.stamp()
        var needsNextFrame = glideTrail.draw(canvas, now)
        StripTrace.trailDraw(trailAt, glideTrail.drawnPieces, glideTrail.layerArea)
        // Oldest first, so the newest bubble is drawn on top. A lingering bubble keeps frames coming
        // (isAnimating) until the frame in which it is gone.
        val count = pool.drawOrder(now, previewOrder)
        for (k in 0 until count) {
            val i = previewOrder[k]
            if (pool.isAnimating(i, now)) needsNextFrame = true
            drawPreview(canvas, previews[i], (pool.alpha(i, now) * 255f).toInt().coerceIn(0, 255), pool.scale(i, now))
        }
        bg.alpha = 255
        text.alpha = 255

        if (panel == null && prepared.isHeld && popRecorded && canvas.isHardwareAccelerated) {
            // Keeps the prepared layers in the tree (and so rasterised) until the panel opens.
            drawPopNodes(canvas, prepared.pivotX, prepared.pivotY, MoreKeysStyle.POP_IN_FROM_SCALE, PREP_ALPHA)
        }
        if (panel != null) {
            // A closing panel uses up its lingering frames; one drawn again after its last (a draw outside
            // the frame clock, before its close's frame callback ran) is drawn as it was and left to that
            // callback, never dropped here, where the strip could not change with it and its listener
            // would rebuild the strip inside this draw.
            // After the lift's frame, the next frame's callbacks let the strip change before the panel's
            // last frame is drawn, so the typed text's words show under it for one frame ([lastFrame]);
            // after its last, they remove it before anything is drawn, so the strip's refresh lands in the
            // same frame ([finishClose]). A closing panel asks for each frame until then.
            if (panelClose.drawn()) needsNextFrame = true
            if (drawChoices(canvas, panel, frameTime, step)) needsNextFrame = true
        }
        if (needsNextFrame) postInvalidateOnAnimation()
    }

    private fun drawPreview(canvas: Canvas, e: PreviewEntry, alpha: Int, scale: Float) {
        val r = e.rect
        val m = theme.metrics
        val saved = canvas.save()
        canvas.scale(scale, scale, r.centerX(), r.bottom)
        bg.color = theme.key
        bg.alpha = alpha
        // Gboard's bubble casts two soft shadows: a tight one all round and a wider one further down,
        // falling away from the light over the screen's top centre ([OverlayStyle.PREVIEW_SHADOW_NEAR_RADIUS_DP]).
        setShadow(previewNearShadow, r.centerX(), r.centerY(), (previewNearShadow.alpha * alpha) / 255)
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, bg)
        setShadow(previewFarShadow, r.centerX(), r.centerY(), (previewFarShadow.alpha * alpha) / 255)
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, bg)
        bg.clearShadowLayer()
        text.color = theme.ink
        text.alpha = alpha
        text.typeface = theme.keyLabelFace
        val style = e.style
        if (style != null) {
            text.textSize = style.textSize
            canvas.drawText(e.label, r.centerX() + style.dx, r.centerY() + e.baseline, text)
            if (style.dots) {
                // Three dots under the glyph: this key has long-press choices.
                bg.color = theme.ink
                bg.alpha = alpha
                val dotR = m.glyph(1f)
                val step = m.glyph(OverlayStyle.PREVIEW_DOT_STEP_DP)
                val dy = r.centerY() + m.glyph(OverlayStyle.PREVIEW_DOT_DY_DP)
                for (k in -1..1) canvas.drawCircle(r.centerX() + k * step, dy, dotR, bg)
            }
        } else {
            text.textSize = m.glyph(if (e.label.length > 1) 20f else 28f)
            text.getFontMetrics(fm)
            canvas.drawText(e.label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, text)
        }
        canvas.restoreToCount(saved)
    }

    /**
     * Draws the panel at frame time [now] in pop-in [step]; true while it is still to show or popping
     * in. Before its reveal ([MoreKeysStyle.POP_IN_HIDDEN]) only its layers are drawn, invisibly, as the
     * prepared ones are, so the reveal frame rasterises nothing new. At rest it is drawn
     * straight onto [canvas]: two shadow layers, each under the opaque fill, then the cells. During
     * the pop-in a hardware canvas composites two layers recorded once ([recordPopIn]), the shadows and
     * the body, scaled and faded as render properties, so no frame re-blurs a shadow or allocates an
     * offscreen layer; a software canvas falls back to drawing it all scaled ([drawPopInDirect]).
     */
    private fun drawChoices(canvas: Canvas, panel: MoreKeysPanel, now: Long, step: Int): Boolean {
        // Nothing behind the panel is dimmed (Gboard): only the panel and its shadow are drawn.
        val dx = choicesDx
        val dy = choicesDy
        panelRect.set(panel.left + dx, panel.top + dy, panel.right + dx, panel.bottom + dy)
        if (step == MoreKeysStyle.POP_IN_HIDDEN) {
            // Not shown yet: its layers stay in the tree, invisible, and a frame is asked for until it shows.
            if (canvas.isHardwareAccelerated) drawPopInLayers(canvas, panel, MoreKeysStyle.POP_IN_HIDDEN)
            return true
        }
        // Gboard's pop-in: 43%, 64% and 96% of its size, translucent, in its first three drawn frames,
        // about the pressed key's top centre, then full. Only the drawing grows; the cells are
        // hit-tested at full size at once.
        if (step < MoreKeysStyle.POP_IN_STEPS) {
            val started = if (debuggable) System.nanoTime() else 0L
            if (canvas.isHardwareAccelerated) drawPopInLayers(canvas, panel, step) else drawPopInDirect(canvas, panel, step)
            if (debuggable) tracePopIn(now, step, System.nanoTime() - started)
            return true
        }
        if (popRecorded) releasePopIn()
        if (debuggable && popTraceCount > 0) {
            popTraceLogged = popTraceCount
            popTraceCount = 0
            post(popTraceLog)
        }
        val saved = canvas.save()
        bg.color = theme.key
        drawPanelShadows(canvas, panel.cornerRadius, fillAlpha = FILL_AS_IS, shadowAlpha = 1f)
        drawCells(canvas, panel)
        canvas.restoreToCount(saved)
        return false
    }

    /**
     * One pop-in frame from the recorded layers: only their scale about the pressed key's top centre
     * and their alpha change from frame to frame. The shadows fade with the panel but show through its
     * translucent fill, as under Gboard's fading panel, so they are a layer of their own under the body.
     */
    private fun drawPopInLayers(canvas: Canvas, panel: MoreKeysPanel, step: Int) {
        when (popLayers.needed()) {
            PopInLayers.ALL -> recordPopIn(panel)
            PopInLayers.BODY -> recordPopBody(panel)
        }
        // Before the reveal: at the first step's size, at the prepared layers' invisible alpha.
        val alpha = if (step == MoreKeysStyle.POP_IN_HIDDEN) PREP_ALPHA else MoreKeysStyle.popInAlpha(step)
        drawPopNodes(canvas, panel.pivotX + choicesDx, panel.pivotY + choicesDy, MoreKeysStyle.popInScale(step), alpha)
    }

    /** The recorded layers scaled by [s] about ([pivotX], [pivotY]) (view coordinates) at [alpha]. */
    private fun drawPopNodes(canvas: Canvas, pivotX: Float, pivotY: Float, s: Float, alpha: Float) {
        val px = pivotX - popBounds.left
        val py = pivotY - popBounds.top
        for (node in popNodes) {
            node.setPivotX(px)
            node.setPivotY(py)
            node.setScaleX(s)
            node.setScaleY(s)
            node.setAlpha(alpha)
            canvas.drawRenderNode(node)
        }
    }

    /**
     * Records the pop-in's two layers at full size and opacity, the shadows alone (cast by a
     * near-transparent fill, as the direct path draws them) and the opaque body with its cells, each
     * composited from its own cached layer. A selection changed mid pop-in records the body alone again
     * ([recordPopBody]).
     */
    private fun recordPopIn(panel: MoreKeysPanel) {
        val margin = OverlayStyle.popInMargin(
            theme.metrics, theme.dark, screenLeft + panelRect.centerX(), screenTop + panelRect.centerY(), screenWidth,
        ) + POP_LAYER_SLACK_PX
        popBounds.set(
            floor(panelRect.left).toInt() - margin, floor(panelRect.top).toInt() - margin,
            ceil(panelRect.right).toInt() + margin, ceil(panelRect.bottom).toInt() + margin,
        )
        val w = popBounds.width()
        val h = popBounds.height()
        val radius = panel.cornerRadius
        popShadow.setPosition(popBounds)
        val c = popShadow.beginRecording(w, h)
        c.translate(-popBounds.left.toFloat(), -popBounds.top.toFloat())
        bg.color = theme.key
        drawPanelShadows(c, radius, fillAlpha = 1, shadowAlpha = 1f)
        popShadow.endRecording()
        popBody.setPosition(popBounds)
        recordPopBody(panel)
        popLayers.recorded()
    }

    /** Records the pop-in's body layer (the opaque fill and its cells) under [popBounds]. */
    private fun recordPopBody(panel: MoreKeysPanel) {
        val radius = panel.cornerRadius
        val c = popBody.beginRecording(popBounds.width(), popBounds.height())
        c.translate(-popBounds.left.toFloat(), -popBounds.top.toFloat())
        bg.color = theme.key
        c.drawRoundRect(panelRect, radius, radius, bg)
        drawCells(c, panel)
        popBody.endRecording()
        popLayers.bodyRecorded()
    }

    /** Notes one pop-in frame for the debug log (allocation-free). */
    private fun tracePopIn(now: Long, step: Int, costNs: Long) {
        val i = popTraceCount
        if (i >= POP_TRACE_FRAMES) return
        if (i == 0) popTraceFirst = now
        popTraceElapsed[i] = now - popTraceFirst
        popTraceStep[i] = step
        popTraceCostNs[i] = costNs
        popTraceCount = i + 1
    }

    /** Frees the pop-in layers once the panel is at rest or gone; the next panel records its own. */
    private fun releasePopIn() {
        popShadow.discardDisplayList()
        popBody.discardDisplayList()
        popLayers.released()
    }

    /** The pop-in on a software canvas: everything scaled, the fill and cells in one translucent layer. */
    private fun drawPopInDirect(canvas: Canvas, panel: MoreKeysPanel, step: Int) {
        val s = MoreKeysStyle.popInScale(step)
        val alpha = MoreKeysStyle.popInAlpha(step)
        val radius = panel.cornerRadius
        val saved = canvas.save()
        canvas.scale(s, s, panel.pivotX + choicesDx, panel.pivotY + choicesDy)
        bg.color = theme.key
        drawPanelShadows(canvas, radius, fillAlpha = 1, shadowAlpha = alpha)
        bg.alpha = 255
        canvas.saveLayerAlpha(panelRect, (alpha * 255f).toInt().coerceIn(0, 255))
        canvas.drawRoundRect(panelRect, radius, radius, bg)
        drawCells(canvas, panel)
        canvas.restoreToCount(saved)
    }

    /**
     * The panel's two shadow layers, each cast by the fill at [fillAlpha] ([FILL_AS_IS] at rest: the
     * key colour's own; 1 casts a shadow alone, which keeps its own colour's alpha), at [shadowAlpha]
     * of their strength.
     */
    private fun drawPanelShadows(canvas: Canvas, radius: Float, fillAlpha: Int, shadowAlpha: Float) {
        val full = shadowAlpha >= 1f
        if (fillAlpha != FILL_AS_IS) bg.alpha = fillAlpha
        val ambient = if (full) panelAmbientShadow.alpha else (panelAmbientShadow.alpha * shadowAlpha).toInt().coerceAtLeast(1)
        setShadow(panelAmbientShadow, panelRect.centerX(), panelRect.centerY(), ambient)
        canvas.drawRoundRect(panelRect, radius, radius, bg)
        val key = if (full) panelKeyShadow.alpha else (panelKeyShadow.alpha * shadowAlpha).toInt().coerceAtLeast(1)
        setShadow(panelKeyShadow, panelRect.centerX(), panelRect.centerY(), key)
        canvas.drawRoundRect(panelRect, radius, radius, bg)
        bg.clearShadowLayer()
        if (fillAlpha != FILL_AS_IS) bg.alpha = 255
    }

    /** Reads where this view is on the screen, for the shadows' light ([screenLeft]). */
    private fun updateLight() {
        getLocationOnScreen(onScreen)
        screenLeft = onScreen[0].toFloat()
        screenTop = onScreen[1].toFloat()
        if (screenWidth <= 0f) readScreenWidth()
    }

    /**
     * The display's full width, px, where the framework puts its own shadows' light (the display's
     * real size, not this window's or the app's bounds, which are narrower in multi-window or beside a
     * landscape navigation bar).
     */
    private fun readScreenWidth() {
        val wm = context.getSystemService(WindowManager::class.java)
        screenWidth = when {
            wm == null -> resources.displayMetrics.widthPixels.toFloat()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> wm.maximumWindowMetrics.bounds.width().toFloat()
            else -> {
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealSize(realSize)
                realSize.x.toFloat()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        readScreenWidth()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        readScreenWidth()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        readScreenWidth()
    }

    /** Sets [bg]'s shadow to [layer] at [alpha] for a shape centred at ([x], [y]) in this view. */
    private fun setShadow(layer: OverlayStyle.ShadowLayer, x: Float, y: Float, alpha: Int) {
        val m = theme.metrics
        bg.setShadowLayer(layer.radius(m), layer.dx(m, screenLeft + x, screenWidth), layer.dy(m, screenTop + y), alpha shl 24)
    }

    /** The cells' selection circle and glyphs, at full size in this view's coordinates. */
    private fun drawCells(canvas: Canvas, panel: MoreKeysPanel) {
        val m = theme.metrics
        val dx = choicesDx
        val dy = choicesDy
        text.typeface = theme.keyLabelFace
        val unit = m.glyph(1f / 3f)
        val glyphDy = m.glyph(OverlayStyle.CHOICE_GLYPH_DY_DP)
        val wide = panel.columns > MoreKeysPanel.MAX_AUTO_COLUMNS
        val panelScale = MoreKeysStyle.glyphScale(wide)
        val count = min(min(choices.size, choiceKinds.size), panel.count)
        val sel = selected
        for (i in 0 until count) {
            cellRect.set(panel.cellLeft(i) + dx, panel.cellTop(i) + dy, panel.cellRight(i) + dx, panel.cellBottom(i) + dy)
            val cx = cellRect.centerX()
            val cy = cellRect.centerY()
            if (i == sel) {
                bg.color = theme.enterKey
                canvas.drawCircle(cx, cy, MoreKeysStyle.highlightDiameter(cellRect.width(), cellRect.height()) / 2f, bg)
            }
            // Gboard's look: the default cell keeps its selected look (enlarged, in the Enter key's
            // ink) without its circle once the finger moves on; the newly selected cell is enlarged
            // in the panel ink on the circle ([OverlayStyle.cellInk], legible in every palette).
            val enlarged = MoreKeysStyle.isEnlarged(i, sel)
            val color = OverlayStyle.cellInk(i, sel, theme.ink, choiceInks)
            val kind = choiceKinds[i]
            if (kind != null) {
                val glyph = when (kind) {
                    ShortcutKind.EMOJI -> KeyGlyphs.Glyph.EMOJI
                    ShortcutKind.ONE_HANDED -> KeyGlyphs.Glyph.ONE_HANDED
                    ShortcutKind.SETTINGS -> KeyGlyphs.Glyph.GEAR
                }
                KeyGlyphs.draw(canvas, glyph, cx, cy, unit, color, iconPaint)
                continue
            }
            val s = choices[i]
            val scale = panelScale * (if (s.length > 2) MoreKeysStyle.TEXT_CHOICE_SCALE else 1f) *
                (if (enlarged) MoreKeysStyle.SELECTED_GLYPH_SCALE else 1f)
            if (enlarged && s == ",") {
                // Enlarged, Gboard's comma is the slanted stroke of its comma key, not the font's round one.
                val u = unit * COMMA_CHOICE_SCALE * scale / MoreKeysStyle.SELECTED_GLYPH_SCALE
                KeyGlyphs.draw(canvas, KeyGlyphs.Glyph.COMMA, cx + COMMA_CHOICE_DX * u, cy + COMMA_CHOICE_DY * u, u, color, iconPaint)
                continue
            }
            var dx = 0f
            var dy = 0f
            if (wide && theme.keyLabelsFitted) {
                // Gboard's period panel, mark by mark ([MoreKeysStyle.wideBars], [MoreKeysStyle.wideGlyphDx]).
                val k = unit * scale / panelScale
                val bars = MoreKeysStyle.wideBars(s)
                if (bars != null) {
                    drawBars(canvas, bars, cx, cy, k, color)
                    continue
                }
                dx = MoreKeysStyle.wideGlyphDx(s) * k
                dy = MoreKeysStyle.wideGlyphDy(s) * k
                if (s == ";") {
                    KeyGlyphs.draw(
                        canvas, KeyGlyphs.Glyph.SEMICOLON, cx + dx, cy + dy, k * MoreKeysStyle.WIDE_SEMICOLON_SCALE, color, iconPaint,
                        KeyLabels.textGlyphWeight(KeyGlyphs.Glyph.SEMICOLON, theme.dark),
                    )
                    continue
                }
            }
            text.color = color
            text.textSize = choiceTextSize * scale
            canvas.drawText(s, cx + dx, cy + choiceCap * scale / 2f + glyphDy + dy, text)
        }
    }

    /** [bars] (left, top, right, bottom per bar, reference px times [k] from ([cx], [cy])), grown in the dark theme. */
    private fun drawBars(canvas: Canvas, bars: FloatArray, cx: Float, cy: Float, k: Float, color: Int) {
        val grow = if (theme.dark) MoreKeysStyle.WIDE_BAR_DARK_GROW / 2f else 0f
        iconPaint.style = Paint.Style.FILL
        iconPaint.color = color
        var i = 0
        while (i + 3 < bars.size) {
            canvas.drawRect(
                cx + (bars[i] - grow) * k, cy + (bars[i + 1] - grow) * k,
                cx + (bars[i + 2] + grow) * k, cy + (bars[i + 3] + grow) * k, iconPaint,
            )
            i += 4
        }
    }

    private companion object {
        /** Gboard showed at most four bubbles at once; past that the oldest released one goes. */
        const val MAX_PREVIEWS = 4
        /** [drawPanelShadows] leaves the fill's alpha as the key colour has it. */
        const val FILL_AS_IS = -1
        /**
         * The prepared layers' opacity while they wait for their panel ([prepareChoices]): above 0, so
         * no renderer skips them, and far below a visible step (half a level on the strongest contrast).
         */
        const val PREP_ALPHA = 1f / 512f
        /** Extra room around the shadow's reach in the pop-in layers, for rounding and the blur's tail. */
        const val POP_LAYER_SLACK_PX = 2
        /** Pop-in frames traced in debuggable builds (a 120 Hz pop-in has eight). */
        const val POP_TRACE_FRAMES = 16
        /**
         * The enlarged comma: [KeyGlyphs.Glyph.COMMA] at this size against the key's (Gboard's selected
         * comma in the period panel is 13 x 18 px of ink, its top 14 px below the cell centre), and its
         * offset in its own units.
         */
        const val COMMA_CHOICE_SCALE = 1.535f
        const val COMMA_CHOICE_DX = 0.4f
        const val COMMA_CHOICE_DY = -5f
    }
}
