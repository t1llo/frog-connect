package xyz.beffa.frog.companion.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * How the keyboard draws an emoji glyph, in two parts.
 *
 * Placement ([registerSize], [measure], [drawInCell]): Gboard centres each emoji in its cell by the
 * glyph's own bounds, not by the font's line metrics. Noto Color Emoji gives every glyph a clip box;
 * most faces share 😀's, but the tongue faces, rolling on the floor laughing and loudly crying reach
 * lower, the melting face, party face and smiling face with hearts reach higher, and animals and
 * objects such as the tiger, leopard, paw prints and person in bed are much flatter. Drawn on one
 * shared baseline those sat 1-21 px off Gboard's in the panel, the search results and the skin-tone
 * popup (emoji__gboard, emoji_search__gboard, skin_tone__gboard; the artwork itself is the same).
 * [measure] reads every catalog emoji's bounds at each cell text size once on a background thread of
 * its own ([placer]), right after the catalog loads, so [EmojiData]'s worker (search index builds)
 * does not wait on it; drawing then costs a hash lookup. The offsets are whole pixels, rounded as
 * Gboard rounds them ([cellDrop]). They are measured with the system font, so they only move glyphs
 * the system font draws.
 *
 * Artwork ([start], [ENABLED]): the newest Noto Color Emoji from the phone's font provider (Google
 * Play services) through androidx.emoji2's default config, so nothing is bundled. EmojiCompat loads
 * it on its own background thread. Once it has loaded and the emoji catalog is in, every catalog
 * emoji is matched once on [EmojiData]'s worker thread ([match], ordered by [EmojiFontGate]);
 * drawing then only looks the string up in an immutable map, so [drawCentered] allocates nothing.
 * Until then, or when there is no font provider, the font fails to load or [ENABLED] is false,
 * every emoji is drawn with the system font. Both fonts are Noto Color Emoji with the same metrics
 * (1275/1024 em advance, 950/-250 ascent/descent), so swapping the drawing font moves no cell.
 */
internal object EmojiFont {
    /**
     * Off switch for the downloaded artwork: false draws every emoji with the system font (parity
     * ledger C49a). Off because Gboard 15.1 draws the system font's artwork: on the Android 16 test
     * phone its grid, search and popup cells match the system font once placed by their bounds (all
     * but the person climbing), while the downloaded font (loaded in about 0.5 s, 3796 of 3796 emoji
     * matched in about 0.2 s on the worker) draws a newer melting face, loudly crying face and many
     * people than Gboard does.
     *
     * Placement ([drawInCell]) is measured on the system font only: a glyph drawn from the downloaded
     * font is drawn on the shared baseline, unmoved. Measure its bounds in that font before relying on
     * it being centred as Gboard centres it.
     */
    const val ENABLED = false

    private const val TAG = "FrogEmojiFont"

    /** How long after a failed load (no network, the font not downloaded yet) the next try waits. */
    private const val RETRY_AFTER_MS = 30_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The emoji every other emoji is placed against (the cells were fitted to it). */
    private const val REFERENCE = "\uD83D\uDE00"

    /** How the emoji of one text size are placed: whole pixels down from the shared baseline. */
    private class Placement(val size: Float, val drops: Map<String, Int>)

    /** One [Placement] per registered text size. Replaced whole, never changed in place. */
    @Volatile private var placements: Array<Placement> = emptyArray()

    /** The text sizes cells draw emoji at, and which of them still need placing. */
    private val book = EmojiPlacementBook<EmojiCatalog>()

    /**
     * Where [place] runs: one background thread of its own that ends when idle, so a search index
     * build queued on [EmojiData]'s worker right after the catalog load does not wait for it.
     */
    private val placer by lazy {
        ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
            Thread(r, "frog-emoji-place").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }.apply { allowCoreThreadTimeOut(true) }
    }

    /** Emoji string -> its glyph in the EmojiCompat font. Replaced whole, never changed in place. */
    @Volatile private var glyphs: Map<String, TypefaceEmojiRasterizer> = emptyMap()

    private val gate = EmojiFontGate<EmojiCatalog>(RETRY_AFTER_MS)
    @Volatile private var executor: Executor? = null
    @Volatile private var loadStartedAt = 0L

    // Main thread only.
    private val listeners = ArrayList<() -> Unit>()

    /** Whether emoji are drawn with the EmojiCompat font now. */
    val active: Boolean get() = glyphs.isNotEmpty()

    private val loaded = object : EmojiCompat.InitCallback() {
        override fun onInitialized() {
            Log.i(TAG, "emoji font loaded in ${SystemClock.elapsedRealtime() - loadStartedAt} ms")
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
        executor = worker
        if (!ENABLED) return
        if (!gate.shouldLoad(SystemClock.elapsedRealtime())) return
        loadStartedAt = SystemClock.elapsedRealtime()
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
        val t0 = SystemClock.elapsedRealtime()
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
        Log.i(TAG, "matched ${out.size} of ${all.size} catalog emoji in ${SystemClock.elapsedRealtime() - t0} ms")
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
     * Places emoji drawn at text size [size] ([drawInCell]). Call it on the main thread when a view
     * sets up its paint. A size registered after [measure] is measured on its own; either way each
     * size is measured once ([EmojiPlacementBook]) and the listeners redraw once it is placed.
     */
    fun registerSize(size: Float) {
        val catalog = book.register(size) ?: return
        placeLater(catalog, size)
    }

    /**
     * Measures every emoji of [catalog] at each registered text size, then has the listeners redraw.
     * Call it once the catalog has loaded; it returns at once. One getTextBounds per emoji and size
     * (about 60-190 ms per size on the test phone) on [placer], one task per size, done long before
     * a finger can reach the emoji key after the keyboard first comes up.
     */
    fun measure(catalog: EmojiCatalog) {
        for (size in book.onCatalog(catalog)) placeLater(catalog, size)
    }

    private fun placeLater(catalog: EmojiCatalog, size: Float) {
        placer.execute {
            val placement = place(catalog, size, SystemClock.elapsedRealtime())
            // Only [placer]'s one thread writes it; the draws read the volatile snapshot.
            placements += placement
            main.post { listeners.toList().forEach { it() } }
        }
    }

    private fun place(catalog: EmojiCatalog, size: Float, t0: Long): Placement {
        val paint = Paint().apply { textSize = size }
        val r = Rect()
        paint.getTextBounds(REFERENCE, 0, REFERENCE.length, r)
        val refTop = r.top
        val refBottom = r.bottom
        val all = catalog.allEmoji()
        val out = HashMap<String, Int>()
        if (refBottom > refTop) {
            for (e in all) {
                r.setEmpty()
                try {
                    paint.getTextBounds(e, 0, e.length, r)
                } catch (_: RuntimeException) {
                    continue
                }
                val drop = cellDrop(refTop, refBottom, r.top, r.bottom)
                if (drop != 0) out[e] = drop
            }
        }
        Log.i(TAG, "placed ${out.size} of ${all.size} emoji at ${size}px off the shared centre in ${SystemClock.elapsedRealtime() - t0} ms")
        return Placement(size, out)
    }

    /**
     * How many whole pixels down a glyph whose bounds run from [top] to [bottom] (relative to its
     * baseline, at the drawing size) is drawn so it is centred as Gboard centres it, relative to the
     * reference glyph's [refTop] to [refBottom]: Gboard puts a glyph's top at half the spare height,
     * rounded down, so the centre is its top plus half its height, rounded down. 0 for empty bounds.
     */
    fun cellDrop(refTop: Int, refBottom: Int, top: Int, bottom: Int): Int =
        if (bottom <= top || refBottom <= refTop) 0 else (refTop + (refBottom - refTop) / 2) - (top + (bottom - top) / 2)

    /**
     * Draws [emoji] in a grid, search or popup cell as Gboard does: centred on [cx], and moved from
     * [baseline] (where [REFERENCE] sits) so its bounds are centred as [REFERENCE]'s. A text size no
     * view registered (a popup shrunk to fit) scales the nearest registered size's placement. A glyph
     * from the downloaded font is not moved: the placement was measured on the system font's bounds.
     * Allocation-free.
     */
    fun drawInCell(canvas: Canvas, emoji: String, cx: Float, baseline: Float, paint: Paint) {
        if (glyphs.containsKey(emoji)) {
            drawCentered(canvas, emoji, cx, baseline, paint)
            return
        }
        val size = paint.textSize
        var best: Placement? = null
        for (p in placements) {
            if (best == null || abs(p.size - size) < abs(best.size - size)) best = p
        }
        val drop = best?.drops?.get(emoji)
        val dy = if (best == null || drop == null) 0f else if (best.size == size) drop.toFloat() else drop * size / best.size
        drawCentered(canvas, emoji, cx, baseline + dy, paint)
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
