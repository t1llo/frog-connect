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
import kotlin.math.floor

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
 * Gboard rounds them ([EmojiPanelLayout.cellDrop], from bounds at the raster's size). They are
 * measured with the system font, so they only move glyphs the system font draws. Some glyphs also sit one pixel further left in Gboard than their bounds
 * put them; [EmojiNudge] lists them, as measured data rather than a rule. Gboard also cuts a few
 * glyphs to a box as wide as their bounds, centred on the cell ([cellClipHalfWidth]); [EmojiClip]
 * lists the ones measured, again as data, and [place] records that box for them.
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
     * phone its grid, search and popup cells match the system font once placed by their bounds and
     * clipped where Gboard clips them ([EmojiClip], the person climbing included), while the downloaded font (loaded in about 0.5 s, 3796 of 3796 emoji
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

    /**
     * How the emoji of one text size are placed: whole pixels down from the shared baseline, and the
     * half-width of the clip ([cellClipHalfWidth]) of the [EmojiClip] members whose bounds are off
     * their advance's centre.
     */
    private class Placement(val size: Float, val drops: Map<String, Int>, val clips: Map<String, Float>)

    /** One [Placement] per registered text size. Replaced whole, never changed in place. */
    @Volatile private var placements: Array<Placement> = emptyArray()

    /**
     * The emoji [drawInCell] draws [EmojiNudge.PX] further left ([EmojiNudge.members]). Set once from
     * the catalog in [measure], off the main thread; replaced whole, never changed in place.
     */
    @Volatile private var nudged: Set<String> = emptySet()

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
        nudged = EmojiNudge.members(catalog)
        for (size in book.onCatalog(catalog)) placeLater(catalog, size)
    }

    private fun placeLater(catalog: EmojiCatalog, size: Float) {
        placer.execute {
            install(place(catalog, size, SystemClock.elapsedRealtime()))
            main.post { listeners.toList().forEach { it() } }
        }
    }

    /**
     * Sets how emoji drawn at [size] are placed: [drops] in whole pixels, [clips] as clip half-widths
     * in pixels ([cellClipHalfWidth]), replacing an earlier placement of that size. [placer]'s thread
     * (and JVM tests, which cannot measure glyphs) only; the draws read the volatile snapshot.
     */
    internal fun install(size: Float, drops: Map<String, Int>, clips: Map<String, Float>) {
        install(Placement(size, drops, clips))
    }

    private fun install(placement: Placement) {
        placements = placements.filter { it.size != placement.size }.toTypedArray() + placement
    }

    /** Drops every placement ([install]): JVM tests, so one test's placement never reaches another. */
    internal fun clearPlacements() {
        placements = emptyArray()
    }

    private fun place(catalog: EmojiCatalog, size: Float, t0: Long): Placement {
        // Bounds and advances at the raster's size, where Gboard takes them (EmojiPanelLayout.placementSize).
        val paint = Paint().apply { textSize = EmojiPanelLayout.placementSize(size) }
        val r = Rect()
        paint.getTextBounds(REFERENCE, 0, REFERENCE.length, r)
        val refTop = r.top
        val refBottom = r.bottom
        val all = catalog.allEmoji()
        val out = HashMap<String, Int>()
        val clips = HashMap<String, Float>()
        val clipped = EmojiClip.members(catalog)
        if (refBottom > refTop) {
            for (e in all) {
                r.setEmpty()
                val clip = e in clipped
                val advance = try {
                    paint.getTextBounds(e, 0, e.length, r)
                    if (clip) paint.measureText(e) else 0f
                } catch (_: RuntimeException) {
                    continue
                }
                val drop = EmojiPanelLayout.cellDrop(refTop, refBottom, r.top, r.bottom)
                if (drop != 0) out[e] = drop
                if (!clip) continue
                val half = cellClipHalfWidth(advance, r.left, r.right)
                if (half > 0f) clips[e] = half
            }
        }
        Log.i(
            TAG,
            "placed ${out.size} of ${all.size} emoji at ${size}px off the shared centre, ${clips.size} clipped, " +
                "in ${SystemClock.elapsedRealtime() - t0} ms",
        )
        return Placement(size, out, clips)
    }

    /**
     * Half the width of the box Gboard clips an [EmojiClip] member to in a cell, or 0 when that box
     * cuts nothing worth a clip. Gboard clips such a glyph to a box as wide as its bounds ([left] to
     * [right], whole pixels from getTextBounds, relative to the glyph's origin) but centred on the cell, where the
     * glyph's advance ([advance], measureText) is centred, so a glyph whose bounds sit off its
     * advance's centre loses that much on one side: the person climbing's rock 13 px on the left,
     * the merperson's tail 7 px on the right (skin_tone__gboard r17c and r18c, both themes, whose cut
     * edges this puts on Gboard's pixel for all five clipped cells there, and on no other cell). 0
     * when the bounds are within a pixel of the centre ([CLIP_MIN_OFF_PX]), so the clip never trims a
     * centred glyph's antialiased edge.
     */
    fun cellClipHalfWidth(advance: Float, left: Int, right: Int): Float {
        if (right <= left || advance <= 0f) return 0f
        val off = abs((left + right) / 2f - advance / 2f)
        return if (off < CLIP_MIN_OFF_PX) 0f else (right - left) / 2f
    }

    /** How far off its advance's centre a glyph's bounds must sit for [drawInCell] to clip it. */
    const val CLIP_MIN_OFF_PX = 1f

    /**
     * How many whole pixels down a glyph whose bounds run from [top] to [bottom] (relative to its
     * baseline, at the drawing size) is drawn so it is centred as Gboard centres it, relative to the
     * reference glyph's [refTop] to [refBottom]: Gboard puts a glyph's top at half the spare height,
     * rounded down, so the centre is its top plus half its height, rounded down. 0 for empty bounds.
     * The rule before r22, at the layout size; nothing draws by it now. Kept because EmojiFontTest
     * pins the layout-size measurements with it. Since r22 [place] (and the debug EmojiMetricsDump)
     * take bounds at the raster's size and round by [EmojiPanelLayout.cellDrop].
     */
    fun cellDrop(refTop: Int, refBottom: Int, top: Int, bottom: Int): Int =
        if (bottom <= top || refBottom <= refTop) 0 else (refTop + (refBottom - refTop) / 2) - (top + (bottom - top) / 2)

    /**
     * Draws [emoji] in a grid, search or popup cell as Gboard does: centred on [cx], and moved from
     * [baseline] (where [REFERENCE] sits) so its bounds are centred as [REFERENCE]'s. A text size no
     * view registered (a popup shrunk to fit) scales the nearest registered size's placement. With
     * [nudge] (the grid and search results), an [EmojiNudge] member is drawn [EmojiNudge.PX] left of
     * [cx], as Gboard draws it. The skin-tone popup passes false: it already draws every glyph
     * [EmojiPanelLayout.POPUP_GLYPH_DX_DP] left of its cells' centres, which puts its People forms on
     * Gboard's pixel (r14c and r16c, both themes), so the nudge would put them a second pixel left. A
     * glyph from the downloaded font is moved neither way: the drops and the nudge were both measured
     * on the system font's artwork (and [ENABLED] is false, so that branch does not run today).
     * An [EmojiClip] member with a clip ([cellClipHalfWidth]) is clipped to that half-width either side of [cx],
     * the cell's centre before the nudge (as Gboard's box is), with whole-pixel edges (Gboard's cut
     * edges are sharp). Allocation-free: one hash lookup each for the nudge, the drop and the clip.
     * [paint]'s size is the layout size: the pen is taken at it and placements are looked up by it
     * (measured at its raster size, [EmojiPanelLayout.placementSize]), and a system-font glyph's
     * raster is drawn at [EmojiPanelLayout.glyphDrawSize] of it ([drawRaster]).
     * The strip draws with [drawCentered], unmoved, unclipped and unscaled.
     */
    fun drawInCell(canvas: Canvas, emoji: String, cx: Float, baseline: Float, paint: Paint, nudge: Boolean = true) {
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
        val x = if (nudge && emoji in nudged) cx - EmojiNudge.PX else cx
        val half = best?.clips?.get(emoji)
        if (best == null || half == null) {
            drawRaster(canvas, emoji, x, baseline + dy, paint)
            return
        }
        val hw = if (best.size == size) half else half * size / best.size
        val y = baseline + dy
        val saved = canvas.save()
        canvas.clipRect(floor(cx - hw + 0.5f), y - 2f * size, floor(cx + hw + 0.5f), y + size)
        drawRaster(canvas, emoji, x, y, paint)
        canvas.restoreToCount(saved)
    }

    /**
     * Draws [emoji] with the system font with its pen where a centred draw at [paint]'s size puts it
     * for [cx] ([EmojiPanelLayout.glyphPenX], measureText at that size, so the same whole pixel), but
     * its raster at [EmojiPanelLayout.glyphDrawSize] of that size, Gboard's, grown about the pen
     * origin. [paint]'s size and alignment are restored afterwards. Allocation-free. Also used by the
     * debug EmojiMetricsDump, so it renders as the panel does.
     */
    fun drawRaster(canvas: Canvas, emoji: String, cx: Float, baseline: Float, paint: Paint) {
        val size = paint.textSize
        val align = paint.textAlign
        val x = EmojiPanelLayout.glyphPenX(cx, paint.measureText(emoji))
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = EmojiPanelLayout.glyphDrawSize(size)
        canvas.drawText(emoji, x, baseline, paint)
        paint.textSize = size
        paint.textAlign = align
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

/**
 * The emoji Gboard 15.1 visibly cuts in its grid: the person climbing (its rock cut at x = 153 in
 * skin_tone, where Frog drew it from 140), the person raising hand, the deaf person, the person
 * running and the merperson. Each is clipped to a box as wide as its bounds about the cell centre
 * ([EmojiFont.cellClipHalfWidth]), which puts all five cut edges on Gboard's pixel (skin_tone r17c
 * and r18c, light and dark).
 *
 * This is measured data, not a rule (parity ledger C49a). The same box applied to every glyph
 * would cut about 200 others of the system font (the speakers, cup with straw, pushing hands and
 * more), mostly in tabs no Gboard capture covers yet (Objects, Food, Animals, Activities), so they
 * stay whole until a capture shows Gboard cutting them. Each listed cell brings its tone and gender
 * forms (the popup draws them), but only those whose bounds the device measures off centre are
 * clipped ([EmojiFont.CLIP_MIN_OFF_PX]). Add to the list from new captures only.
 */
internal object EmojiClip {
    /** The measured cells, as the catalog spells them. */
    val CELLS: List<String> = listOf(
        "🧗", // 🧗 person climbing
        "🙋", // 🙋 person raising hand
        "🧏", // 🧏 deaf person
        "🏃", // 🏃 person running
        "🧜", // 🧜 merperson
    )

    /** [CELLS] in [catalog], each with all its variants. Off the main thread; about a hundred strings. */
    fun members(catalog: EmojiCatalog): Set<String> {
        val out = HashSet<String>()
        for (e in CELLS) {
            val cell = catalog.cellOf(e) ?: continue
            out.add(cell.emoji)
            out.addAll(cell.variants)
        }
        return out
    }
}

/**
 * The emoji Gboard 15.1 draws one whole pixel further left in its grid and search results than
 * Frog's centring on the system Noto Color Emoji puts them ([EmojiFont.drawInCell]). The skin-tone
 * popup does not use the set: its own [EmojiPanelLayout.POPUP_GLYPH_DX_DP] already matches it.
 *
 * This is measured data, not a rule (parity ledger C49c). On the captures of the Android 16 test
 * phone (r14c and r16c, light and dark, before and after its emoji font update), every grid cell of
 * the People and Body tab is best matched 1 px left (dx +1, dy 0 in all 54 visible cells; the popup
 * over it is dx 0), the Smileys tab only for 🥳, 🙂‍↕️ and 🫡 (51 of 54 cells match as they are),
 * and the 'cat' search results only for 🧶, 🐱, 😹, 😻 and 🐛 (the other 11 match). 🧶 (Activities),
 * 🐱 and 🐛 (Animals) were measured in search results only; that their grid tabs need the same pixel
 * is inferred, as no capture covers those tabs yet. Round 15
 * looked for a placement formula that explains it (bounds centring, floor or ceil of measureText,
 * paint flags, clip boxes) and found none: 😹 and 😻 share their clip box and ink width with cat
 * faces that sit on Gboard's pixel. Most likely Gboard's own build of the font differs per glyph.
 * Measure again (cells.py on new captures) before adding to or trusting it on another font.
 */
internal object EmojiNudge {
    /** How far left a member is drawn, in pixels. */
    const val PX = 1f

    /** The measured members outside the People group, as the catalog spells them. */
    val EXTRA: List<String> = listOf(
        "\uD83E\uDD73", // 🥳 partying face (Smileys)
        "\uD83D\uDE42\u200D\u2195\uFE0F", // 🙂‍↕️ head shaking vertically (Smileys)
        "\uD83E\uDEE1", // 🫡 saluting face (Smileys)
        "\uD83E\uDDF6", // 🧶 yarn ('cat' results)
        "\uD83D\uDC31", // 🐱 cat face ('cat' results)
        "\uD83D\uDE39", // 😹 cat with tears of joy ('cat' results)
        "\uD83D\uDE3B", // 😻 smiling cat with heart-eyes ('cat' results)
        "\uD83D\uDC1B", // 🐛 bug ('cat' results)
    )

    /**
     * Every emoji of [catalog]'s People group (each cell and all its variants, the toned and gendered
     * forms the popup draws) plus [EXTRA]. Built once per catalog off the main thread; a few thousand
     * strings.
     */
    fun members(catalog: EmojiCatalog): Set<String> {
        val out = HashSet<String>(4096)
        for (cat in catalog.categories) {
            if (cat.group != EmojiCatalog.Group.PEOPLE) continue
            for (cell in cat.cells) {
                out.add(cell.emoji)
                out.addAll(cell.variants)
            }
        }
        out.addAll(EXTRA)
        return out
    }
}
