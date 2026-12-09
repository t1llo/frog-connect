package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Size
import android.view.Gravity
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
 */
@SuppressLint("ViewConstructor")
class AutofillRow(context: Context, private val theme: KeyboardTheme) : HorizontalScrollView(context) {
    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        // Gboard centres the logins on the strip's row.
        gravity = Gravity.CENTER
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
        for (v in views) {
            // Keep the size the autofill service rendered the chip at (set on the inflated view): an
            // InlineContentView measured as WRAP_CONTENT fills the whole row and draws its chip in the
            // top left corner instead of the middle.
            val rendered = v.layoutParams
            val k = theme.stripControlScale
            row.addView(
                v,
                LinearLayout.LayoutParams(
                    rendered?.width?.takeIf { it > 0 } ?: ViewGroup.LayoutParams.WRAP_CONTENT,
                    rendered?.height?.takeIf { it > 0 } ?: AutofillLayout.chipHeight(theme.density, k),
                ).apply {
                    marginStart = (theme.dp(CHIP_GAP_DP / 2f) * k).toInt()
                    marginEnd = (theme.dp(CHIP_GAP_DP / 2f) * k).toInt()
                },
            )
        }
        visibility = if (views.isEmpty()) GONE else VISIBLE
        scrollTo(0, 0)
    }

    fun clear() = show(emptyList())

    companion object {
        /**
         * Where the row sits in the strip box: one chip tall, centred on the strip's content row like
         * the clip chip (Gboard's slot: y 1533 to 1628 at 1080 px), between the side buttons. One-handed
         * the row drops like the bar's round buttons ([OneHandedGeometry.barRowCenter]). One-handed and
         * floating, the chip and the side buttons shrink by [KeyboardTheme.stripControlScale], so the row
         * does too.
         */
        fun layoutParams(theme: KeyboardTheme): FrameLayout.LayoutParams {
            val k = theme.stripControlScale
            val chipH = AutofillLayout.chipHeight(theme.density, k)
            val rowCenter = OneHandedGeometry.barRowCenter(theme.stripRowCenter, theme.widthDpOverride != null)
            val side = AutofillLayout.side(theme.density, k)
            return FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, chipH).apply {
                topMargin = AutofillLayout.chipTop(rowCenter, chipH)
                marginStart = side
                marginEnd = side
            }
        }

        /**
         * What we ask autofill services for: up to six chips in Frog's style, as tall as the clip chip
         * (32 dp, 8 dp corners, key fill, regular text in ink, all scaled like it one-handed and
         * floating) and at most as wide as the row between the side buttons. [stripWidth] is the
         * strip's laid-out width (the floating card's, not the screen's); 0 when it is not laid out yet.
         */
        @RequiresApi(Build.VERSION_CODES.R)
        fun request(context: Context, theme: KeyboardTheme, stripWidth: Int = 0): InlineSuggestionsRequest {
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
            val maxWidth = AutofillLayout.maxChipWidth(width, theme.density, k)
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
        /** Space between two chips. */
        private const val CHIP_GAP_DP = 8f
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

    /** Top of a [chipHeight] chip centred on a row centre [rowCenter] px below the strip top. */
    fun chipTop(rowCenter: Float, chipHeight: Int): Int = Math.round(rowCenter - chipHeight / 2f)

    /** A chip's height in px: the clip chip's 32 dp, times the strip controls' [scale]. */
    fun chipHeight(density: Float, scale: Float): Int = (StripGeometry.CHIP_HEIGHT_DP * density * scale).roundToInt()

    /** The row's inset in px from each side of a strip whose controls are drawn at [scale]. */
    fun side(density: Float, scale: Float): Int = (SIDE_DP * density * scale).toInt()

    /**
     * Widest chip a service may draw in a strip [stripWidth] px wide: the row between the side buttons,
     * at least 48 dp and at most 320 dp (both scaled). Floating, Gboard's card is 743 of 1080 px.
     */
    fun maxChipWidth(stripWidth: Int, density: Float, scale: Float): Int {
        val row = stripWidth - 2 * side(density, scale)
        return row.coerceIn((48f * density * scale).toInt(), (320f * density * scale).toInt())
    }
}
