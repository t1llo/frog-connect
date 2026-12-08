package xyz.beffa.frog.companion.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.text.Spanned
import android.util.Log
import androidx.emoji2.text.EmojiCompat
import androidx.emoji2.text.EmojiSpan
import androidx.emoji2.text.TypefaceEmojiRasterizer
import java.util.concurrent.Executor

/**
 * Draws emoji with the newest Noto Color Emoji the phone can get, as Gboard does, instead of the
 * system emoji font, which on most phones is a release or two behind (melting face, rolling on the
 * floor laughing, loudly crying and the tongue faces are drawn differently).
 *
 * The font comes from androidx.emoji2's default config: a downloadable font from the phone's font
 * provider (Google Play services), so nothing is bundled. EmojiCompat loads it on its own background
 * thread. Once it has loaded and the emoji catalog is in, every catalog emoji is matched once on
 * [EmojiData]'s worker thread ([warm]); drawing then only looks the string up in an immutable map,
 * so [draw] allocates nothing and costs one hash lookup per emoji.
 *
 * Until then, or when there is no font provider, the font fails to load or [ENABLED] is false,
 * every emoji is drawn with the system font exactly as before. Both fonts are Noto Color Emoji with
 * the same metrics (1275/1024 em advance, 950/-250 ascent/descent), so swapping the drawing font
 * moves nothing: the cells, baselines and widths are still measured on the system font.
 */
internal object EmojiFont {
    /** Off switch: false draws every emoji with the system font. */
    const val ENABLED = true

    private const val TAG = "FrogEmojiFont"

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Emoji string -> its glyph in the EmojiCompat font. Replaced whole, never changed in place. */
    @Volatile private var glyphs: Map<String, TypefaceEmojiRasterizer> = emptyMap()

    // Main thread only.
    private var started = false
    private var executor: Executor? = null
    private val listeners = ArrayList<() -> Unit>()

    /** Set on the main thread when EmojiCompat has loaded its font. */
    @Volatile private var fontReady = false
    @Volatile private var warmed = false

    /** Whether emoji are drawn with the EmojiCompat font now. */
    val active: Boolean get() = glyphs.isNotEmpty()

    /**
     * Starts loading the font (once per process). Call it on the main thread when the keyboard comes
     * up; it returns at once. [worker] matches the catalog once both are in.
     */
    fun start(context: Context, worker: Executor) {
        if (!ENABLED || started) return
        started = true
        executor = worker
        val app = context.applicationContext
        worker.execute {
            // Configuring reads the package manager (finding the font provider): kept off the UI thread.
            val compat = try {
                // androidx.startup's EmojiCompatInitializer (pulled in by Compose) usually configured it
                // already, but it only loads once an activity resumes, which an IME may never do.
                if (EmojiCompat.isConfigured()) EmojiCompat.get() else EmojiCompat.init(app)
            } catch (t: Throwable) {
                Log.w(TAG, "EmojiCompat unavailable, keeping the system emoji font", t)
                null
            } ?: return@execute
            main.post { watch(compat) }
        }
    }

    private fun watch(compat: EmojiCompat) {
        compat.registerInitCallback(object : EmojiCompat.InitCallback() {
            override fun onInitialized() {
                fontReady = true
                val cat = EmojiData.catalogOrNull() ?: return
                executor?.execute { warm(cat) }
            }

            override fun onFailed(throwable: Throwable?) {
                Log.i(TAG, "emoji font not loaded, keeping the system emoji font", throwable)
            }
        })
        if (compat.loadState == EmojiCompat.LOAD_STATE_DEFAULT) {
            // The startup initializer's manual strategy: load now. A config that loads by itself throws.
            try {
                compat.load()
            } catch (_: IllegalStateException) {
            }
        }
    }

    /** Called on the worker once the catalog has loaded. */
    fun onCatalog(catalog: EmojiCatalog) {
        if (fontReady) warm(catalog)
    }

    /** Matches every catalog emoji against the EmojiCompat font. Worker thread only. */
    private fun warm(catalog: EmojiCatalog) {
        if (warmed) return
        val compat = runCatching { EmojiCompat.get() }.getOrNull() ?: return
        if (compat.loadState != EmojiCompat.LOAD_STATE_SUCCEEDED) return
        warmed = true
        val all = catalog.allEmoji()
        val out = HashMap<String, TypefaceEmojiRasterizer>(all.size * 4 / 3 + 1)
        for (e in all) {
            val glyph = try {
                wholeGlyph(compat.process(e, 0, e.length, Int.MAX_VALUE, EmojiCompat.REPLACE_STRATEGY_ALL), e.length)
            } catch (_: RuntimeException) {
                null
            }
            if (glyph != null) out[e] = glyph
        }
        main.post {
            glyphs = out
            listeners.toList().forEach { it() }
        }
    }

    /** The one glyph that draws all of [processed] (a single emoji span over [length] chars), else null. */
    private fun wholeGlyph(processed: CharSequence?, length: Int): TypefaceEmojiRasterizer? {
        if (processed !is Spanned) return null
        val spans = processed.getSpans(0, length, EmojiSpan::class.java)
        if (spans.size != 1) return null
        val span = spans[0]
        return if (coversWhole(processed.getSpanStart(span), processed.getSpanEnd(span), length)) span.typefaceRasterizer else null
    }

    /** Whether a span from [start] to [end] covers all of a string [length] chars long. */
    fun coversWhole(start: Int, end: Int, length: Int): Boolean = length > 0 && start == 0 && end == length

    /** Runs [listener] on the main thread when the font becomes active (to redraw). Main thread. */
    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Draws [emoji] centred on [cx] with its baseline at [baseline], at [paint]'s size: from the
     * EmojiCompat font when it has the glyph, else with [paint] as it is. [paint]'s alignment is
     * restored afterwards.
     */
    fun drawCentered(canvas: Canvas, emoji: String, cx: Float, baseline: Float, paint: Paint) {
        val align = paint.textAlign
        paint.textAlign = Paint.Align.CENTER
        val glyph = glyphs[emoji]
        if (glyph != null) glyph.draw(canvas, cx, baseline, paint) else canvas.drawText(emoji, cx, baseline, paint)
        paint.textAlign = align
    }
}
