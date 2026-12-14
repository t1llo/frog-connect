package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.inline.InlineContentView
import android.widget.inline.InlinePresentationSpec
import android.window.SurfaceSyncGroup
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import xyz.beffa.frog.companion.R
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
 *
 * The chips are surfaces the service's process draws, made only some frames after their views are laid
 * out in a visible window, and drawn by that process some frames later still. So a response's logins are
 * laid out off the strip first ([stage]) and come on in one frame once their surfaces exist and their
 * next frames are drawn on them, still off the window ([reveal], [awaitFrames], [AutofillReveal]): the
 * row has two pages, the front one (the logins on the strip) and the back one (the next logins, off the
 * window), and swaps them.
 * Logins kept off the strip while a panel is open ([onStrip]) stay laid out the same way, off the window.
 */
@SuppressLint("ViewConstructor")
class AutofillRow(
    context: Context,
    private val theme: KeyboardTheme,
    passwordField: Boolean = false,
) : HorizontalScrollView(context) {
    /** The logins on the strip, or kept off it while [onStrip] is false. */
    private var front = Page(context)

    /** The next response's logins, laid out off the window until [reveal] ([stage]). */
    private var back = Page(context)

    /** How far a page or the row off the strip moves: past the end of any window the keyboard is in. */
    private val off = 2f * context.resources.displayMetrics.widthPixels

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

    /**
     * Whether the front page's logins are on the strip: false while a panel or emoji search covers it.
     * Off the strip the row stays laid out, past the window's end, so the logins' surfaces live on and
     * the logins come back in one frame, never as an empty slot.
     */
    var onStrip = false
        set(value) {
            if (field == value) return
            field = value
            place()
        }

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = OVER_SCROLL_NEVER
        val pages = Pages(context)
        pages.addView(front, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pages.addView(back, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(pages, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        place()
    }

    /** Whether logins show on the strip. */
    val showing get() = onStrip && front.logins > 0

    /**
     * Lays [views] out on the back page, off the window, after the [lead] chip they will show with
     * ([StripModeRules.autofillLead] as if they showed), in order, pinned ones (a service's own button,
     * such as "open vault") last. [onSurfaceMade] hears, by index, of each view's surface being made; a
     * view without one counts as made at once.
     */
    fun stage(views: List<View>, lead: Strip.Chip?, strip: Strip?, onSurfaceMade: (Int) -> Unit) {
        val page = back
        page.removeAllViews()
        page.logins = views.size
        if (lead != null && strip != null) {
            val cell = page.leadFor(strip)
            cell.chip = lead
            page.addView(cell, leadParams())
        }
        for (v in views) {
            // Keep the size the autofill service rendered the chip at (set on the inflated view): an
            // InlineContentView measured as WRAP_CONTENT fills the whole row and draws its chip in the
            // top left corner instead of the middle.
            val rendered = v.layoutParams
            page.addView(
                v,
                LinearLayout.LayoutParams(
                    rendered?.width?.takeIf { it > 0 } ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    rendered?.height?.takeIf { it > 0 } ?: AutofillLayout.chipHeight(theme.density, theme.stripControlScale),
                ),
            )
        }
        spaceOut(page)
        place()
        views.forEachIndexed { i, v -> watchSurface(v, i, onSurfaceMade) }
    }

    /**
     * The staged logins ([stage]) take the front page's place, in this frame, and the ones shown before
     * go. Returns how many logins the front page now has.
     */
    fun reveal(): Int {
        val old = front
        front = back
        back = old
        empty(back)
        scrollTo(0, 0)
        place()
        requestLayout()
        return front.logins
    }

    /**
     * The staged logins' contents ([stage]), the autofill service's process draws, for [awaitFrames]: null
     * where the keyboard can't reach them (before Android 16) or none is staged; empty while one is still
     * on its way to its login (handed over the moment the login is put in the window).
     */
    fun stagedContents(): List<SurfaceControlViewHost.SurfacePackage>? {
        if (Build.VERSION.SDK_INT < 36) return null
        val contents = ArrayList<SurfaceControlViewHost.SurfacePackage>()
        for (i in 0 until back.childCount) {
            val login = back.getChildAt(i) as? InlineContentView ?: continue
            contents += contentOf(login) ?: return emptyList()
        }
        return contents.takeIf { it.isNotEmpty() }
    }

    /** How many logins are staged off the window ([stage]), waiting for their [reveal]. */
    val stagedLogins: Int get() = back.logins

    /** How many logins the front page has: on the strip, or kept off it while [onStrip] is false. */
    val shownLogins: Int get() = front.logins

    /**
     * Takes the [staged] page's logins ([stage]) or the front page's out of this row, in order, for a
     * rebuilt input view's row to [stage] again ([AutofillCarry]); the lead chip stays. Out of the window
     * their surfaces go; in the new row's window they are made anew.
     */
    fun takeLogins(staged: Boolean): List<View> {
        val page = if (staged) back else front
        val cell = page.lead
        val views = ArrayList<View>(page.logins)
        for (i in 0 until page.childCount) {
            val v = page.getChildAt(i)
            if (v !== cell) views += v
        }
        empty(page)
        place()
        return views
    }

    /** Takes every login away: the ones shown or kept off the strip, and any staged. */
    fun clear() {
        empty(front)
        empty(back)
        scrollTo(0, 0)
        place()
    }

    /**
     * Leads the front page with [chip], the strip's chip while the logins show
     * ([StripModeRules.autofillLead]), drawn by [strip] as in its CHIP mode; null takes it away. A tap
     * pastes as the strip's chip does.
     */
    fun setLeadingChip(chip: Strip.Chip?, strip: Strip) {
        val page = front
        var cell = page.lead
        if (chip == null) {
            if (cell?.parent != null) {
                page.removeView(cell)
                spaceOut(page)
                scrollTo(0, 0)
            }
            cell?.chip = null
            return
        }
        cell = page.leadFor(strip)
        cell.chip = chip
        if (cell.parent == null) {
            page.addView(cell, 0, leadParams())
            spaceOut(page)
            scrollTo(0, 0)
        }
    }

    /**
     * Where the pages and the row sit: the front page in place and the back one past the window's end;
     * the whole row there too while no login is on the strip, so it draws nothing, takes no touch and
     * hides from accessibility, yet the surfaces in it live on. Gone with no logins at all.
     */
    private fun place() {
        val shown = showing
        visibility = if (front.logins > 0 || back.logins > 0) VISIBLE else GONE
        translationX = if (shown) 0f else off
        importantForAccessibility = if (shown) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        front.translationX = 0f
        front.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        back.translationX = off
        back.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** Takes [page]'s logins away (their surfaces go with the frame that draws it so); its lead chip stays. */
    private fun empty(page: Page) {
        page.logins = 0
        val cell = page.lead
        for (i in page.childCount - 1 downTo 0) {
            if (page.getChildAt(i) !== cell) page.removeViewAt(i)
        }
        spaceOut(page)
    }

    /** Tells [onSurfaceMade] of [view]'s surface being made (an InlineContentView's), or at once for any other view. */
    private fun watchSurface(view: View, index: Int, onSurfaceMade: (Int) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && view is InlineContentView) {
            view.setSurfaceControlCallback(
                object : InlineContentView.SurfaceControlCallback {
                    override fun onCreated(surfaceControl: SurfaceControl) = onSurfaceMade(index)

                    override fun onDestroyed(surfaceControl: SurfaceControl) = Unit
                },
            )
        } else {
            onSurfaceMade(index)
        }
    }

    /** [login]'s content: the package its surface (a SurfaceView, its child) shows, once handed over. */
    @RequiresApi(36)
    private fun contentOf(login: InlineContentView): SurfaceControlViewHost.SurfacePackage? {
        for (i in 0 until login.childCount) {
            val surface = login.getChildAt(i) as? SurfaceView ?: continue
            return surface.childSurfacePackage
        }
        return null
    }

    private fun leadParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        AutofillLayout.chipHeight(theme.density, theme.stripControlScale),
    )

    /** [CHIP_GAP_DP] (scaled like the chips) between every two cells, none outside them. */
    private fun spaceOut(page: Page) {
        val gap = (theme.dp(CHIP_GAP_DP) * theme.stripControlScale).toInt()
        for (i in 0 until page.childCount) {
            val lp = page.getChildAt(i).layoutParams as? LinearLayout.LayoutParams ?: continue
            lp.leftMargin = if (i == 0) 0 else gap
            lp.rightMargin = 0
        }
        page.requestLayout()
    }

    /** Puts each page's group where [AutofillLayout.rowStart] says: centred on the strip, else from the row's start. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val lp = layoutParams as? MarginLayoutParams
        val side = lp?.leftMargin ?: 0
        val strip = measuredWidth + side + (lp?.rightMargin ?: 0)
        val frontMoved = centre(front, strip, side)
        val backMoved = centre(back, strip, side)
        if (frontMoved || backMoved) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Sets [page]'s start padding to its group's [AutofillLayout.rowStart]; true when it changed. */
    private fun centre(page: Page, strip: Int, side: Int): Boolean {
        var content = 0
        for (i in 0 until page.childCount) {
            val c = page.getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as? MarginLayoutParams
            content += c.measuredWidth + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
        }
        val start = (AutofillLayout.rowStart(strip, content, side) - side).coerceAtLeast(0)
        if (page.paddingLeft == start) return false
        page.setPadding(start, 0, 0, 0)
        return true
    }

    /** One set of cells: the lead chip, then the logins, centred across by its start padding ([onMeasure]). */
    private inner class Page(context: Context) : LinearLayout(context) {
        /** The logins on this page (its cells but the lead chip). */
        var logins = 0

        /** The cell that draws the strip's chip before the logins ([setLeadingChip]); made on first use. */
        var lead: LeadChip? = null
            private set

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        /** This page's lead cell for [strip], made anew for another strip (out of the page). */
        fun leadFor(strip: Strip): LeadChip {
            lead?.let { if (it.strip === strip) return it }
            lead?.let { if (it.parent != null) removeView(it) }
            return LeadChip(context, theme, strip).also { lead = it }
        }
    }

    /**
     * The scroll view's one child: both pages at its start, each measured as the row's one row used to be,
     * itself as big as the front page (the one that scrolls).
     */
    private inner class Pages(context: Context) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            back.measure(widthMeasureSpec, heightMeasureSpec)
            front.measure(widthMeasureSpec, heightMeasureSpec)
            setMeasuredDimension(front.measuredWidth, front.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            front.layout(0, 0, front.measuredWidth, front.measuredHeight)
            back.layout(0, 0, back.measuredWidth, back.measuredHeight)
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
         * The chip look a [request] for [theme] asks for: what the password manager draws its chips in, so
         * logins moved to a rebuilt view keep it ([AutofillCarry.lookUnchanged]).
         */
        fun chipLook(theme: KeyboardTheme): AutofillLayout.ChipStyle =
            AutofillLayout.chipStyle(theme.density, theme.stripControlScale, theme.key, theme.ink, theme.muted)

        /**
         * What we ask autofill services for: up to six chips in Frog's style, as tall as the clip chip
         * (32 dp, 8 dp corners, key fill, regular text in ink, its insets ([AutofillLayout.CHIP_START_DP]),
         * all scaled like it one-handed and floating) and at most as wide as the row between the side buttons (or, in a [passwordField],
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
            val d = theme.density
            // The numbers are pure ([AutofillLayout.chipStyle], [AutofillLayout.requestSize]): JVM-tested for
            // every theme, the dark ones included (R24-06).
            val look = chipLook(theme)
            // The shape is white; the tint makes it the key colour of whatever theme is on.
            fun background() = Icon.createWithResource(context, R.drawable.keyboard_chip).setTint(look.tint)
            val chip = ViewStyle.Builder()
                .setBackground(background())
                .setPadding(look.padStart, 0, look.padEnd, 0)
                .build()
            val style = InlineSuggestionUi.newStyleBuilder()
                .setSingleIconChipStyle(
                    ViewStyle.Builder()
                        .setBackground(background())
                        .setPadding(0, 0, 0, 0)
                        .build(),
                )
                .setChipStyle(chip)
                .setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, look.iconEnd, 0).build())
                .setTitleStyle(
                    TextViewStyle.Builder().setTextColor(look.titleColor).setTextSize(look.titleSize)
                        .setTypeface(chipFamily, Typeface.NORMAL).build(),
                )
                .setSubtitleStyle(
                    TextViewStyle.Builder().setLayoutMargin(look.subtitleStart, 0, 0, 0)
                        .setTextColor(look.subtitleColor).setTextSize(look.subtitleSize).setTypeface(chipFamily, Typeface.NORMAL).build(),
                )
                .build()
            val styles = UiVersions.newStylesBuilder().addStyle(style).build()
            // Not laid out yet: the screen, or the floating card's default share of it.
            val width = AutofillLayout.requestWidth(stripWidth, context.resources.displayMetrics.widthPixels, theme.floating)
            val size = AutofillLayout.requestSize(width, d, k, passwordField, leadPx)
            val spec = InlinePresentationSpec.Builder(Size(size.minWidth, size.height), Size(size.maxWidth, size.height))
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

        /**
         * Has the autofill service's process draw the next frame of each of [contents] ([stagedContents])
         * and calls [then] on [handler]'s thread once SurfaceFlinger committed those frames to the logins'
         * surfaces, still off the window, so the reveal on the keyboard's next frame shows them drawn. Only
         * the logins join the sync, never the keyboard's window: its frames (the slide-in, key previews,
         * typed text) never wait for that process, nor are its RenderThread animations paused for it.
         * Asking waits for that process (up to a second each), so it is done on a worker thread. A content
         * that can't be synced is left out; with none, [then] comes at once.
         */
        @RequiresApi(36)
        fun awaitFrames(contents: List<SurfaceControlViewHost.SurfacePackage>, handler: Handler, then: () -> Unit) {
            framesWorker.execute {
                val group = SurfaceSyncGroup("FrogAutofill")
                for (content in contents) runCatching { group.add(content, null) }
                // With no parent, the group applies the logins' frames itself, with this transaction merged
                // in: its listener hears once SurfaceFlinger committed them.
                val done = SurfaceControl.Transaction()
                done.addTransactionCommittedListener({ task -> handler.post(task) }) { then() }
                group.addTransaction(done)
                group.markSyncReady()
            }
        }

        /** One thread, made when asked and gone once idle: asking for frames is rare and short. */
        private val framesWorker: Executor by lazy {
            ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
                Thread(task, "FrogAutofillFrames").apply { isDaemon = true }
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
                keyHaptic(HapticFeedbackConstants.KEYBOARD_TAP, theme.vibrateEnabled)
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

    /**
     * The field a login request is sized for: the one input is starting in ([started], its EditorInfo's
     * input type), else the one the strip was last set up for ([shown]). The framework asks for the
     * request as input starts, before onStartInputView sets the strip up, so [shown] can still be the
     * field before: a text field's side insets would narrow a password field's login (C53).
     */
    fun requestField(started: Int?, shown: StripModeRules.FieldInfo): StripModeRules.FieldInfo =
        started?.let { StripModeRules.FieldInfo(it) } ?: shown

    /**
     * What a login request is sized for ([requestSizing]): the row's insets ([passwordField], [side]) and
     * whether the chip leading the logins is the masked one ([masked]), whose face width the request
     * leaves room for ([maxChipWidth]'s leadPx).
     */
    data class RequestSizing(val passwordField: Boolean, val masked: Boolean)

    /** [requestSizing] for a request whose field cannot be told: a password field's, the widest login. */
    val PASSWORD_REQUEST = RequestSizing(passwordField = true, masked = true)

    /**
     * What to size a login request for. [known]: the field the request is for is the one input is
     * starting in or has just started in ([AutofillRequestField.Timing.known]: the request runs inside
     * that field's start, or is the started field's own, shortly after), so [started] (its input type)
     * is sized as [requestField] says; masked as in the strip ([shownMasked]) when that is still the
     * field [shown], else when [started] is a password field.
     *
     * Otherwise ([AutofillRequestField.Timing.STALE]) the request ran under a start it may not be for:
     * the framework runs it at once when the new field has the started one's autofill view id (the
     * playground relaunched, as android.R.id.edit again, or the next field of one WebView or Compose
     * host), and a second or late request under one start cannot be told either. It is sized for a
     * password field ([PASSWORD_REQUEST]: the 4 dp insets, the masked chip leading), where the demo login
     * keeps its 544 px from x 70 (r19c). In a text field such a login can be wider than its row, which
     * then scrolls (AutofillRow is a HorizontalScrollView). C53: r20c's login was sized for the text
     * field before (391 px, 'demo@fro...').
     */
    fun requestSizing(
        known: Boolean,
        started: Int?,
        shown: StripModeRules.FieldInfo,
        shownMasked: Boolean = shown.password,
    ): RequestSizing {
        if (!known) return PASSWORD_REQUEST
        val f = requestField(started, shown)
        return RequestSizing(f.password, if (f == shown) shownMasked else f.password)
    }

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

    /**
     * A login chip's padding before its key icon, before [px]'s scale. With the icon's and the title's
     * own insets this gives the clip chip's insets beside it (extras_autofill, 3 px per dp: 21 px from
     * the chip's edge to the icon's ink, 26 px from the icon to the text, 40 px from the text to the
     * edge), where 12 dp each side and a 6 dp icon margin gave 41, 38 and 49 (r18c, both themes).
     * Sized for a chip that leads with an icon, as password managers' logins do: a title-only chip's
     * text sits off centre (28 px before, 39 after at 3 px per dp; parity ledger C53). The style is
     * one for every chip, and the title's start margin cannot take the icon's 2 dp (androidx's
     * renderer resolves the title's XML start margin over a margin set in the style).
     */
    const val CHIP_START_DP = 16f / 3f

    /** A login chip's padding after its text ([CHIP_START_DP]). */
    const val CHIP_END_DP = 9f

    /** The gap after a login chip's key icon ([CHIP_START_DP]). */
    const val ICON_END_DP = 2f

    /**
     * The numbers of the inline style a login request asks for ([AutofillRow.request]): the chip's fill
     * ([tint], the theme's key colour on the white chip shape), its insets ([CHIP_START_DP], [CHIP_END_DP],
     * [ICON_END_DP]), the title in [titleColor] (the theme's ink) at [TITLE_SP] and the subtitle in the
     * theme's muted colour at 12 sp, 6 dp after the title, all times the strip controls' scale.
     */
    data class ChipStyle(
        val tint: Int,
        val padStart: Int,
        val padEnd: Int,
        val iconEnd: Int,
        val titleColor: Int,
        val titleSize: Float,
        val subtitleColor: Int,
        val subtitleSize: Float,
        val subtitleStart: Int,
    )

    /** [ChipStyle] for a theme of [key], [ink] and [muted] colours at [density] and the strip controls' [scale]. */
    fun chipStyle(density: Float, scale: Float, key: Int, ink: Int, muted: Int): ChipStyle = ChipStyle(
        tint = key,
        padStart = px(CHIP_START_DP, density, scale),
        padEnd = px(CHIP_END_DP, density, scale),
        iconEnd = px(ICON_END_DP, density, scale),
        titleColor = ink,
        titleSize = TITLE_SP * scale,
        subtitleColor = muted,
        subtitleSize = SUBTITLE_SP * scale,
        subtitleStart = (SUBTITLE_START_DP * density * scale).toInt(),
    )

    /** The subtitle's text size, before the strip controls' scale. */
    const val SUBTITLE_SP = 12f

    /** The subtitle's gap after the title, before the strip controls' scale. */
    const val SUBTITLE_START_DP = 6f

    /** The size range a login request asks for: [minWidth] to [maxWidth] px wide, [height] px tall. */
    data class RequestSize(val minWidth: Int, val maxWidth: Int, val height: Int)

    /** [RequestSize] in a strip [stripWidth] px wide ([requestWidth]), as [maxChipWidth] and [chipHeight] say. */
    fun requestSize(stripWidth: Int, density: Float, scale: Float, passwordField: Boolean = false, leadPx: Int = 0): RequestSize =
        RequestSize(
            minWidth = (MIN_CHIP_DP * density * scale).toInt(),
            maxWidth = maxChipWidth(stripWidth, density, scale, passwordField, leadPx),
            height = chipHeight(density, scale),
        )

    /** The narrowest login a request allows, before the strip controls' scale. */
    const val MIN_CHIP_DP = 48f

    /**
     * The strip width a request is sized for: the strip's laid-out [stripWidth], or before it is laid out
     * (0), the screen's [screenWidth], or the floating card's default share of it when [floating].
     */
    fun requestWidth(stripWidth: Int, screenWidth: Int, floating: Boolean): Int = when {
        stripWidth > 0 -> stripWidth
        floating -> (screenWidth * FloatingGeometry.WIDTH_FRACTION).roundToInt()
        else -> screenWidth
    }

    /** [dp] in whole px at [density], times the strip controls' [scale] (one-handed, floating). */
    fun px(dp: Float, density: Float, scale: Float): Int = (dp * density * scale).roundToInt()
}
