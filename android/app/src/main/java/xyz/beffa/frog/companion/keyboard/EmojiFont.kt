package xyz.beffa.frog.companion.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Spanned
import android.util.Log
import androidx.emoji2.text.DefaultEmojiCompatConfig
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
 * [EmojiData]'s worker thread ([match], ordered by [EmojiFontGate]); drawing then only looks the
 * string up in an immutable map, so [drawCentered] allocates nothing and costs one hash lookup.
 *
 * Until then, or when there is no font provider, the font fails to load or [ENABLED] is false,
 * every emoji is drawn with the system font exactly as before. Both fonts are Noto Color Emoji with
 * the same metrics (1275/1024 em advance, 950/-250 ascent/descent), so swapping the drawing font
 * moves nothing: the cells, baselines and widths are still measured on the system font.
 */
internal object EmojiFont {
    /**
     * Off switch: false draws every emoji with the system font. Off until a device capture shows the
     * downloadable font loading and drawing the melting, rolling-on-the-floor, loudly crying and
     * tongue faces as Gboard does (parity ledger C49a); the code below is ready for it.
     */
    const val ENABLED = false

    private const val TAG = "FrogEmojiFont"

    /** How long after a failed load (no network, the font not downloaded yet) the next try waits. */
    private const val RETRY_AFTER_MS = 30_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Emoji string -> its glyph in the EmojiCompat font. Replaced whole, never changed in place. */
    @Volatile private var glyphs: Map<String, TypefaceEmojiRasterizer> = emptyMap()

    private val gate = EmojiFontGate<EmojiCatalog>(RETRY_AFTER_MS)
    @Volatile private var executor: Executor? = null

    // Main thread only.
    private val listeners = ArrayList<() -> Unit>()

    /** Whether emoji are drawn with the EmojiCompat font now. */
    val active: Boolean get() = glyphs.isNotEmpty()

    private val loaded = object : EmojiCompat.InitCallback() {
        override fun onInitialized() {
            val cat = gate.onFontReady() ?: return
            executor?.execute { match(cat) }
        }

        override fun onFailed(throwable: Throwable?) {
            gate.onFailed(SystemClock.elapsedRealtime())
            Log.i(TAG, "emoji font not loaded, keeping the system emoji font for now", throwable)
        }
    }

    /**
     * Starts loading the font. Call it on the main thread whenever the keyboard comes up; it returns
     * at once, and does nothing once the font is in or while a load runs. A failed load is tried
     * again on a later call, at most every [RETRY_AFTER_MS]. [worker] matches the catalog once both
     * are in.
     */
    fun start(context: Context, worker: Executor) {
        if (!ENABLED) return
        executor = worker
        if (!gate.shouldLoad(SystemClock.elapsedRealtime())) return
        val app = context.applicationContext
        worker.execute {
            // Configuring reads the package manager (finding the font provider): kept off the UI thread.
            val compat = try {
                configured(app)
            } catch (t: Throwable) {
                Log.w(TAG, "EmojiCompat unavailable, keeping the system emoji font", t)
                null
            }
            if (compat == null) gate.onFailed(SystemClock.elapsedRealtime()) else main.post { watch(compat) }
        }
    }

    /**
     * The process's EmojiCompat. androidx.startup's EmojiCompatInitializer (pulled in by Compose)
     * usually configured it already, with the manual load strategy; otherwise it is configured here
     * the same way, so a failed load can be started again with [EmojiCompat.load]. Null without a
     * font provider.
     */
    private fun configured(app: Context): EmojiCompat? {
        if (EmojiCompat.isConfigured()) return EmojiCompat.get()
        val config = DefaultEmojiCompatConfig.create(app) ?: return null
        config.setMetadataLoadStrategy(EmojiCompat.LOAD_STRATEGY_MANUAL)
        return EmojiCompat.init(config)
    }

    private fun watch(compat: EmojiCompat) {
        val state = compat.loadState
        if (state == EmojiCompat.LOAD_STATE_DEFAULT || state == EmojiCompat.LOAD_STATE_FAILED) {
            // Manual strategy: (re)load now. The startup initializer only loads once an activity
            // resumes, which an IME may never do. A config that loads by itself throws; its result stands.
            try {
                compat.load()
            } catch (_: IllegalStateException) {
            }
        }
        // After load(), so a finished earlier failure is not reported for this attempt. EmojiCompat
        // drops its callbacks after each result, so this registers once per attempt.
        compat.registerInitCallback(loaded)
    }

    /** Called on the worker once the catalog has loaded. */
    fun onCatalog(catalog: EmojiCatalog) {
        if (!ENABLED) return
        gate.onCatalog(catalog)?.let(::match)
    }

    /** Matches every catalog emoji against the EmojiCompat font, once. Worker thread only. */
    private fun match(catalog: EmojiCatalog) {
        val compat = runCatching { EmojiCompat.get() }.getOrNull() ?: return
        if (compat.loadState != EmojiCompat.LOAD_STATE_SUCCEEDED) return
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
