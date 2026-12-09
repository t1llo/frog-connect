package xyz.beffa.frog.companion.keyboard

/**
 * Every feature the top bar and the expanded features menu (the ⊞ button) can offer. Frog lists
 * only what it can really do: no sticker, GIF or voice slots that would sit greyed out. The entry
 * order is the menu grid's order, Gboard's own: One-handed, Text editing, Floating, Resize, Emoji.
 *
 * [pinnable] tools can be dragged into the top bar; [inMenu] tools get a tile in the menu grid.
 * [roundOnly] tools go only in the round slot at the bar's right end, where Gboard has its mic:
 * [MAC] sits there by default and, like Gboard's mic, can be replaced by any tool, after which it
 * waits in the grid to be dragged back; it never takes a square slot, so the Mac button stays only
 * where Gboard has the mic. [LANGUAGES] is neither pinnable nor in the menu: Gboard's menu has no
 * Languages tile, switching lives on the globe key and the space bar's long-press, and the language
 * settings in Frog's Settings. It stays a tool so it can still be dispatched; a saved bar that
 * pinned Languages gets another tool in that slot on [ToolbarConfig.decode].
 * [UNDO] is pinnable but not in the menu: Gboard's menu has no Undo tile, so it stays only on a bar
 * that pinned it before, until something else is dropped on its slot.
 */
enum class ToolbarTool(
    val id: String,
    val label: String,
    val pinnable: Boolean = true,
    val inMenu: Boolean = true,
    val roundOnly: Boolean = false,
) {
    ONE_HANDED("one_handed", "One-handed"),
    TEXT_EDITING("text_editing", "Text editing"),
    FLOATING("floating", "Floating"),
    RESIZE("resize", "Resize"),
    EMOJI("emoji", "Emoji"),
    UNDO("undo", "Undo", inMenu = false),
    LANGUAGES("languages", "Languages", pinnable = false, inMenu = false),
    MAC("mac", "Mac", roundOnly = true),
    CLIPBOARD("clipboard", "Clipboard"),
    SETTINGS("settings", "Settings"),
    THEME("theme", "Theme");

    /** False where the tool has nothing to do, so the bar leaves it out instead of greying it. */
    fun availableIn(field: FieldKind): Boolean = when (this) {
        EMOJI -> field == FieldKind.TEXT || field == FieldKind.EMAIL || field == FieldKind.URL
        else -> true
    }

    companion object {
        fun byId(id: String): ToolbarTool? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The tools pinned to the top bar, in order, as Gboard's "hold and drag to customise" menu edits
 * them: [SLOTS] square slots ([pinned], always exactly that many distinct tools) and the round slot
 * at the right end ([round], Gboard's mic position, [ToolbarTool.MAC] by default). Everything else is
 * a tile in the menu grid. Slot indices run 0 until [SLOTS] for the square slots and [ROUND_SLOT]
 * for the round one.
 */
class ToolbarConfig private constructor(val pinned: List<ToolbarTool>, val round: ToolbarTool = ToolbarTool.MAC) {

    /** The menu grid: every menu tool in neither the bar nor the round slot, in the menu's fixed order. */
    val menuTiles: List<ToolbarTool> get() = ToolbarTool.entries.filter { it.inMenu && it !in pinned && it != round }

    /** What the idle bar shows for [field]: pinned tools that work there, in pinned order. */
    fun visibleIn(field: FieldKind): List<ToolbarTool> = pinned.filter { it.availableIn(field) }

    /** The tool in [slot] (a square slot or [ROUND_SLOT]), or null for a bad slot. */
    fun toolAt(slot: Int): ToolbarTool? = if (slot == ROUND_SLOT) round else pinned.getOrNull(slot)

    /** The slot [tool] sits in, [ROUND_SLOT] for the round one, or -1 when it is not in the bar. */
    fun slotOf(tool: ToolbarTool): Int = if (tool == round) ROUND_SLOT else pinned.indexOf(tool)

    /** Whether dropping [tool] on [slot] changes anything, so the menu highlights the slot under a drag. */
    fun accepts(tool: ToolbarTool, slot: Int): Boolean = drop(tool, slot) !== this

    /**
     * Drops [tool] on [slot] (a square slot or [ROUND_SLOT]). A tool from the grid replaces the
     * slot's tool, which goes back to the grid (unless it has no tile there); a tool already in the
     * bar swaps places. The Mac only takes the round slot: a bar tool dropped on the round Mac takes
     * its place, the Mac goes back to the grid, and the square slot left behind gets the first free
     * default (then any) grid tool, as [decode] fills a retired tool's slot. Non-pinnable tools,
     * tools in neither the bar nor the grid, the Mac on a square slot and bad slots are ignored.
     */
    fun drop(tool: ToolbarTool, slot: Int): ToolbarConfig {
        if (!tool.pinnable || slot !in 0..ROUND_SLOT) return this
        if (tool.roundOnly && slot != ROUND_SLOT) return this
        val from = slotOf(tool)
        if (from < 0 && !tool.inMenu) return this
        if (from == slot) return this
        val all = arrayOfNulls<ToolbarTool>(SLOTS + 1)
        for (i in 0 until SLOTS) all[i] = pinned[i]
        all[ROUND_SLOT] = round
        val displaced = all[slot]
        all[slot] = tool
        if (from >= 0) all[from] = displaced?.takeUnless { it.roundOnly && from != ROUND_SLOT }
        if (all.any { it == null }) {
            val spare = spareTools(all.filterNotNull()).iterator()
            for (i in all.indices) if (all[i] == null) all[i] = spare.nextOrNull() ?: return this
        }
        return ToolbarConfig(List(SLOTS) { all[it]!! }, all[ROUND_SLOT]!!)
    }

    /** The square slots, as saved: their tool ids in order. */
    fun encode(): String = pinned.joinToString(",") { it.id }

    /** The round slot, as saved apart from the bar so a keyboard from before it reads the bar unchanged. */
    fun encodeRound(): String = round.id

    override fun equals(other: Any?) = other is ToolbarConfig && other.pinned == pinned && other.round == round
    override fun hashCode() = pinned.hashCode() * 31 + round.hashCode()
    override fun toString() = "ToolbarConfig(${encode()}; ${encodeRound()})"

    /** What a tap on the round slot does: the Mac's own page toggle, another tool's action, or nothing. */
    enum class RoundTap { MAC_PAGE, TOOL, NOTHING }

    companion object {
        const val SLOTS = 5

        /** The round slot's index, after the square ones: Gboard's mic position. */
        const val ROUND_SLOT = SLOTS

        /**
         * Gboard's bar is grid, sticker, GIF, clipboard, settings, theme, mic. Frog keeps clipboard,
         * settings and theme in Gboard's places, fills the two expressive slots with Gboard's own
         * first menu tiles, One-handed and Text editing, and puts the Mac in the mic's round slot.
         */
        val DEFAULT = ToolbarConfig(
            listOf(
                ToolbarTool.ONE_HANDED,
                ToolbarTool.TEXT_EDITING,
                ToolbarTool.CLIPBOARD,
                ToolbarTool.SETTINGS,
                ToolbarTool.THEME,
            ),
            ToolbarTool.MAC,
        )

        /**
         * A tap on the round slot holding [tool]: the Mac opens (or closes) its page, any other tool
         * runs, and a tool that cannot work in the field ([available] false) does nothing, drawn dimmed
         * as Gboard dims its mic where voice typing is off.
         */
        fun roundTap(tool: ToolbarTool, available: Boolean): RoundTap = when {
            !available -> RoundTap.NOTHING
            tool == ToolbarTool.MAC -> RoundTap.MAC_PAGE
            else -> RoundTap.TOOL
        }

        /**
         * Reads a saved bar and round slot. A pinned Languages tool (retired from the menu) is replaced
         * in its own slot by the first default, then any, pinnable tool not already pinned, so the user's
         * other tools keep their places. A "mac" in the bar (from before the round slot existed), unknown
         * and duplicate ids are dropped, and the bar is topped up. Only the bar is saved and the grid is
         * derived from it, so a tool added later (Floating) appears in the grid of every saved bar, and
         * one retired from the grid (Undo) leaves it while a bar that pinned it keeps it. Topping up only
         * uses grid tools.
         *
         * [roundRaw] is the round slot's saved tool. Keyboards from before it was replaceable saved
         * none, so they read the Mac there; so does an unknown, non-pinnable or already pinned id.
         */
        fun decode(raw: String?, roundRaw: String? = null): ToolbarConfig {
            // null marks a retired tool's slot, filled below.
            val slots = ArrayList<ToolbarTool?>(SLOTS)
            if (!raw.isNullOrBlank()) {
                for (part in raw.split(',')) {
                    if (slots.size >= SLOTS) break
                    val tool = ToolbarTool.byId(part.trim()) ?: continue
                    when {
                        tool == ToolbarTool.LANGUAGES -> slots.add(null)
                        tool.pinnable && !tool.roundOnly && tool !in slots -> slots.add(tool)
                    }
                }
            }
            val bar: List<ToolbarTool?> = if (slots.none { it != null }) DEFAULT.pinned else slots
            val saved = roundRaw?.let { ToolbarTool.byId(it.trim()) }
            val round = if (saved != null && saved.pinnable && saved !in bar) saved else ToolbarTool.MAC
            if (bar === DEFAULT.pinned && round == DEFAULT.round) return DEFAULT
            val spare = spareTools(bar.filterNotNull() + round).iterator()
            val filled = bar.mapNotNull { it ?: spare.nextOrNull() }.toMutableList()
            while (filled.size < SLOTS) filled.add(spare.nextOrNull() ?: break)
            return ToolbarConfig(filled, round)
        }

        /** Grid tools free to fill a square slot, default ones first, none of [taken]. */
        private fun spareTools(taken: Collection<ToolbarTool>): List<ToolbarTool> =
            (DEFAULT.pinned + ToolbarTool.entries)
                .filter { it.pinnable && it.inMenu && !it.roundOnly && it !in taken }
                .distinct()

        private fun <T> Iterator<T>.nextOrNull(): T? = if (hasNext()) next() else null
    }
}
