package xyz.beffa.frog.companion.keyboard

import java.text.Normalizer
import kotlin.math.sqrt

/**
 * How likely each typing slip is, as a cost in nats (-ln P), for the active key layout: hitting a key
 * next to the intended one is cheap, a far key is not; leaving out an accent, an apostrophe or one
 * letter of a double letter is cheaper still. Built from the key centres of [Layouts.letters], so
 * QWERTZ, AZERTY and the others each get their own neighbours.
 *
 * Chars are mapped to small indices ([indexOf]) so the edit-distance search reads costs from flat tables.
 */
class ErrorModel(keyLayout: KeyLayout, extraChars: Iterable<Char> = emptyList()) {
    private val chars: CharArray
    private val index = IntArray(TABLE_SIZE)
    private val subCost: FloatArray
    private val neighbour: BooleanArray
    private val digraphFirst: IntArray
    private val digraphSecond: IntArray
    private val digraphCost: FloatArray
    /** Each char's key centre, x in key widths and y in rows; NaN for a char with no key of its own. */
    private val keyX: FloatArray
    private val keyY: FloatArray
    /** [substitution] of two different letters is a slip onto another key ([substitution] with a tap). */
    private val motor: BooleanArray
    val size: Int

    init {
        val positions = HashMap<Char, FloatArray>()
        val layout = Layouts.letters(FieldKind.TEXT, numberRow = false, keyLayout = keyLayout)
        layout.rows.forEachIndexed { row, keys ->
            var x = layout.indent[row]
            for (key in keys) {
                if (key.type == KeyType.CHAR && key.text.length == 1 && key.text[0].isLetter()) {
                    positions[key.text[0]] = floatArrayOf(x + key.width / 2f, row.toFloat())
                }
                x += key.width
            }
        }
        val all = LinkedHashSet<Char>()
        ('a'..'z').forEach(all::add)
        all.addAll(positions.keys)
        all.add('\'')
        all.add('-')
        for (c in extraChars) all.add(c)
        chars = CharArray(all.size + 1)
        var n = 1
        for (c in all) {
            if (c.code < TABLE_SIZE && index[c.code] == 0) {
                index[c.code] = n
                chars[n++] = c
            }
        }
        size = n
        subCost = FloatArray(n * n)
        neighbour = BooleanArray(n * n)
        digraphFirst = IntArray(n)
        digraphSecond = IntArray(n)
        digraphCost = FloatArray(n)
        val base = CharArray(n) { if (it == 0) '\u0000' else baseOf(chars[it]) }
        fun position(i: Int): FloatArray? = positions[chars[i]] ?: positions[base[i]]
        keyX = FloatArray(n) { i -> if (i == 0) Float.NaN else position(i)?.get(0) ?: Float.NaN }
        keyY = FloatArray(n) { i -> if (i == 0) Float.NaN else position(i)?.get(1) ?: Float.NaN }
        motor = BooleanArray(n * n)
        for (t in 0 until n) {
            for (d in 0 until n) {
                val cost = when {
                    t == d && t != 0 -> 0f
                    t == 0 || d == 0 -> FAR
                    base[t] == base[d] -> if (chars[t] == base[t]) ACCENT_DROPPED else ACCENT_SWAPPED
                    else -> {
                        val a = position(t)
                        val b = position(d)
                        if (a == null || b == null) {
                            FAR
                        } else {
                            val dx = a[0] - b[0]
                            val dy = a[1] - b[1]
                            val dist = sqrt(dx * dx + dy * dy)
                            neighbour[t * n + d] = dist < NEIGHBOUR_DISTANCE
                            val spatial = (NEAR + (dist - 1f).coerceAtLeast(0f) * NEAR_SLOPE).coerceAtMost(FAR)
                            val cost = if (base[t] in VOWELS && base[d] in VOWELS) minOf(spatial, VOWEL_SWAP) else spatial
                            // A slip onto a key closer than [FAR]'s spelling mistakes: where the tap fell matters.
                            motor[t * n + d] = spatial < cost + MOTOR_MARGIN && spatial < FAR
                            cost
                        }
                    }
                }
                subCost[t * n + d] = cost
            }
        }
        for (d in 1 until n) {
            val pair = DIGRAPHS[chars[d]] ?: continue
            val first = indexOf(pair[0])
            val second = indexOf(pair[1])
            if (first != 0 && second != 0) {
                digraphFirst[d] = first
                digraphSecond[d] = second
                digraphCost[d] = DIGRAPH
            }
        }
    }

    /** The model index of [c] (lower-case), or 0 for a char the model does not know. */
    fun indexOf(c: Char): Int = if (c.code < TABLE_SIZE) index[c.code] else 0

    fun charAt(i: Int): Char = chars[i]

    /** Typing [typed] where [intended] was meant. */
    fun substitution(typed: Int, intended: Int): Float = subCost[typed * size + intended]

    /**
     * Typing [typed] where [intended] was meant, the tap having landed ([dx], [dy]) from the centre of
     * [typed]'s key, [dx] in key widths and [dy] in rows of [ROW_ASPECT] key widths ([ComposingTaps.down]),
     * whatever the keys' real shape: [substitution], made cheaper as the tap leans toward
     * [intended]'s key and dearer as it leans away. Under a Gaussian touch model (deviation [TAP_SIGMA] key
     * widths, rows [ROW_ASPECT] key widths apart), the log-likelihood ratio of the tap for the two keys is
     * the cost at the centre minus a term linear in the tap's offset along the line between the keys, so a
     * tap at the centre costs exactly [substitution]. Only slips onto a nearby key move; a spelling mistake
     * (a far key, [VOWEL_SWAP]) costs what it costs wherever the tap fell. Never below [TAP_FLOOR].
     */
    fun substitution(typed: Int, intended: Int, dx: Float, dy: Float): Float {
        val cost = subCost[typed * size + intended]
        if (!motor[typed * size + intended]) return cost
        val ax = keyX[intended] - keyX[typed]
        val ay = (keyY[intended] - keyY[typed]) * ROW_ASPECT
        val lean = (dx * ax + dy * ay) / (TAP_SIGMA * TAP_SIGMA)
        return (cost - lean).coerceIn(TAP_FLOOR, FAR)
    }

    /** True when the two keys touch, so one finger can easily hit both. */
    fun isNeighbour(a: Int, b: Int): Boolean = neighbour[a * size + b]

    /** Leaving out [intended] whose previous letter in the word is [previous] (0 at the start). */
    fun omission(intended: Int, previous: Int): Float {
        val c = chars[intended]
        return when {
            c == '\'' -> APOSTROPHE_DROPPED
            c == '-' -> HYPHEN_DROPPED
            intended == previous -> DOUBLE_DROPPED
            else -> OMISSION
        }
    }

    /** Typing the extra char at [at] of [typed] (model indices, [length] of them). */
    fun insertion(typed: IntArray, length: Int, at: Int): Float {
        val c = typed[at]
        val cost = when {
            at > 0 && typed[at - 1] == c -> DOUBLE_TYPED
            chars[c] == '\'' || chars[c] == '-' -> PUNCTUATION_TYPED
            at > 0 && isNeighbour(c, typed[at - 1]) -> NEIGHBOUR_TYPED
            at + 1 < length && isNeighbour(c, typed[at + 1]) -> NEIGHBOUR_TYPED
            else -> INSERTION
        }
        return if (at == 0) cost + FIRST_LETTER else cost
    }

    /** For a letter typed as two ("ü" as "ue", "ß" as "ss"): the first and second typed letter, or 0. */
    fun digraphFirst(intended: Int): Int = digraphFirst[intended]
    fun digraphSecond(intended: Int): Int = digraphSecond[intended]
    fun digraph(intended: Int): Float = digraphCost[intended]

    companion object {
        private const val TABLE_SIZE = 0x250

        /** Extra cost of any slip on the first letter: people rarely get it wrong. */
        const val FIRST_LETTER = 0.8f
        const val NEAR = 2.7f
        private const val NEAR_SLOPE = 2.2f
        const val FAR = 4.5f
        const val VOWEL_SWAP = 3.9f
        const val ACCENT_DROPPED = 0.5f
        const val ACCENT_SWAPPED = 1.5f
        const val APOSTROPHE_DROPPED = 0.3f
        const val HYPHEN_DROPPED = 1.0f
        const val DOUBLE_DROPPED = 1.0f
        const val OMISSION = 3.3f
        const val DOUBLE_TYPED = 1.5f
        const val PUNCTUATION_TYPED = 1.5f
        const val NEIGHBOUR_TYPED = 2.6f
        const val INSERTION = 3.3f
        /** Two neighbouring letters swapped ("thier", "teh"): the commonest slip, cheaper than any substitution. */
        const val TRANSPOSITION = 1.6f
        const val DIGRAPH = 0.5f

        /** Standard deviation of a tap around the key meant, in key widths ([substitution] with a tap). */
        const val TAP_SIGMA = 0.5f
        /**
         * A row's pitch over a key's in the model's key geometry: a row is this many key widths below the one
         * above. The keyboard scales a tap's offset down to it from the rows' real pitch ([ComposingTaps.down]),
         * so landscape's short rows and one-handed narrow keys lean as portrait's do.
         */
        const val ROW_ASPECT = 1.4f
        /** The least a slip onto another key costs, however close to it the tap fell. */
        const val TAP_FLOOR = 0.3f
        /** How close a nearby key's cost may come to the spelling-mistake cost and still count as a slip of the finger. */
        private const val MOTOR_MARGIN = 0.01f
        private const val NEIGHBOUR_DISTANCE = 1.2f
        private val VOWELS = setOf('a', 'e', 'i', 'o', 'u', 'y')
        private val DIGRAPHS = mapOf(
            'ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe",
        )

        /** The plain letter under an accented one: "é" -> "e", "ß" -> "s". */
        fun baseOf(c: Char): Char = when (c) {
            'ß' -> 's'
            'æ' -> 'a'
            'œ', 'ø' -> 'o'
            'ł' -> 'l'
            'đ' -> 'd'
            'ı' -> 'i'
            else -> if (c.code < 0x80) c else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0]
        }
    }
}
