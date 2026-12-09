package xyz.beffa.frog.companion.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Where a tap lands, fed to the error model ([TapOffsets], [ErrorModel.substitution] with a tap), against the
 * key alone. A simulated thumb types the on-device eval's 40 autocorrect words and the 200 commonest English
 * words on QWERTY, each letter's tap scattered around its key's centre (Gaussian, [JITTER] key widths, the
 * same in millimetres up and down, fixed seed), the key under the tap typing its letter as the keyboard's
 * hit-testing does. Each word is then committed as Space commits it, once without the taps (today's model)
 * and once with them.
 */
class SpatialTapEvalTest {
    private val en = WordPredictor(listOf(Dictionaries.lexicon("en")), UserHistory(), KeyLayout.QWERTY)

    private class KeyBox(val letter: Char, val left: Float, val right: Float, val centre: Float, val row: Int)

    /** The letter keys of the QWERTY letters layout, x in key widths; a row's end keys take its indent too. */
    private val boxes: List<KeyBox> = run {
        val layout = Layouts.letters(FieldKind.TEXT, numberRow = false, keyLayout = KeyLayout.QWERTY)
        val out = ArrayList<KeyBox>()
        layout.rows.forEachIndexed { row, keys ->
            var x = layout.indent[row]
            val rowStart = out.size
            for (key in keys) {
                if (key.type == KeyType.CHAR && key.text.length == 1 && key.text[0].isLetter()) {
                    out.add(KeyBox(key.text[0], x, x + key.width, x + key.width / 2f, row))
                } else {
                    out.add(KeyBox(' ', x, x + key.width, x + key.width / 2f, row))
                }
                x += key.width
            }
            val first = out[rowStart]
            if (first.letter != ' ') out[rowStart] = KeyBox(first.letter, 0f, first.right, first.centre, row)
            val last = out.last()
            if (last.letter != ' ') out[out.size - 1] = KeyBox(last.letter, last.left, layout.units, last.centre, row)
        }
        out
    }
    private val keyOf: Map<Char, KeyBox> = boxes.filter { it.letter != ' ' }.associateBy { it.letter }

    /** The letter key under ([x], [y]) (key widths, from the top row's centre), or null off the letter keys. */
    private fun hit(x: Float, y: Float): KeyBox? {
        val row = Math.round(y / ErrorModel.ROW_ASPECT)
        return boxes.firstOrNull { it.row == row && x >= it.left && x < it.right && it.letter != ' ' }
    }

    /** [word] tapped with scatter: the letters the keys typed and each tap's offset from its key's centre. */
    private fun tap(word: String, rng: Random): Pair<String, TapOffsets> {
        val typed = StringBuilder()
        val dx = FloatArray(word.length)
        val dy = FloatArray(word.length)
        for ((i, c) in word.withIndex()) {
            val meant = keyOf.getValue(c)
            while (true) {
                // A thumb that lands off the letters (on Shift, the space bar, the strip) taps again.
                val x = meant.centre + (rng.nextGaussian() * JITTER).toFloat()
                val y = meant.row * ErrorModel.ROW_ASPECT + (rng.nextGaussian() * JITTER).toFloat()
                val key = hit(x, y) ?: continue
                typed.append(key.letter)
                dx[i] = x - key.centre
                dy[i] = y - key.row * ErrorModel.ROW_ASPECT
                break
            }
        }
        return typed.toString() to TapOffsets(dx, dy)
    }

    private fun committed(typed: String, taps: TapOffsets?): String =
        en.suggest(typed, TypingContext.NONE, true, taps).autoCorrection ?: typed

    private fun commonWords(): List<String> {
        val lex = Dictionaries.lexicon("en")
        val out = LinkedHashSet<String>()
        var rank = 0
        while (out.size < COMMON && rank < lex.size) {
            val w = lex.wordByRank(rank++)
            val word = lex.display(w)
            if (word.length >= 2 && word.all { it in 'a'..'z' } && !lex.isOffensive(w)) out.add(word)
        }
        return out.toList()
    }

    @Test fun tapsKnownCommitMoreWordsRight() {
        val cases = DeviceEvalReplayTest.AUTOCORRECT + commonWords().map { it to it }
        assertEquals(40 + COMMON, cases.size)
        val rng = Random(SEED)
        var keyOnly = 0
        var withTaps = 0
        var gained = 0
        var lost = 0
        val examples = ArrayList<String>()
        var typings = 0
        for ((intended, want) in cases) {
            repeat(TRIALS) {
                val (typed, taps) = tap(intended, rng)
                typings++
                val a = committed(typed, null) == want
                val b = committed(typed, taps) == want
                if (a) keyOnly++
                if (b) withTaps++
                if (b && !a) gained++
                if (a && !b) {
                    lost++
                    if (examples.size < 12) examples.add("$typed -> ${committed(typed, taps)} (want $want)")
                }
            }
        }
        println("spatial taps: key only $keyOnly/$typings, with taps $withTaps/$typings (+$gained -$lost); lost e.g. $examples")
        assertTrue("with taps $withTaps vs key only $keyOnly", withTaps > keyOnly)
    }

    /** Taps at the very centre of their keys change nothing: the on-device eval taps there and keeps 40/40. */
    @Test fun centredTapsAreTheKeyAlone() {
        for ((typed, want) in DeviceEvalReplayTest.AUTOCORRECT) {
            val centred = TapOffsets(FloatArray(typed.length), FloatArray(typed.length))
            val plain = en.suggest(typed, TypingContext.START)
            val tapped = en.suggest(typed, TypingContext.START, true, centred)
            assertEquals(typed, want, tapped.autoCorrection ?: typed)
            assertEquals(typed, plain.autoCorrection, tapped.autoCorrection)
            assertEquals(typed, plain.suggestions, tapped.suggestions)
        }
    }

    /**
     * The on-device eval's taps as the keyboard hears them: tools/keyboard_capture.py taps fixed points (its
     * KEYS, measured on Gboard), which miss Frog's key faces' centres by a few pixels (up to 6 px high on the
     * top rows). Converted as KeyboardView converts a tap ([ComposingTaps.across], [ComposingTaps.down]) on the
     * eval's 1080 x 2412 px, 480 dpi screen, the 40 words still commit as the key alone commits them, with the
     * same centre word (two near ties further along may swap), and the capture's typing scenes keep their strips.
     */
    @Test fun theDeviceEvalsTapsKeepItsAnswers() {
        val metrics = KeyboardMetrics(density = 3f, widthDp = 360f, heightDp = 804f)
        val layout = Layouts.letters(FieldKind.TEXT, numberRow = false, keyLayout = KeyLayout.QWERTY)
        val grid = KeyboardGeometry.layout(layout, 1080, metrics)
        val top = 2412f - 144f - grid.height
        val evalTap = HashMap<Char, Pair<Float, Float>>()
        "qwertyuiop".forEachIndexed { i, c -> evalTap[c] = 58f + i * 107f to 1726f }
        "asdfghjkl".forEachIndexed { i, c -> evalTap[c] = 112f + i * 107f to 1877f }
        "zxcvbnm".forEachIndexed { i, c -> evalTap[c] = 218f + i * 107f to 2033f }
        val offset = HashMap<Char, Pair<Float, Float>>()
        for ((r, keys) in layout.rows.withIndex()) {
            val boxes = grid.rows[r]
            val keyWidth = boxes[keys.size / 2].hit.let { it.right - it.left } / keys[keys.size / 2].width
            val other = grid.rows[if (r + 1 < grid.rows.size) r + 1 else r - 1][0].face
            val rowPitch = kotlin.math.abs((other.top + other.bottom) / 2f - (boxes[0].face.top + boxes[0].face.bottom) / 2f)
            for ((i, key) in keys.withIndex()) {
                val c = key.text.singleOrNull() ?: continue
                val (x, y) = evalTap[c] ?: continue
                val face = boxes[i].face
                offset[c] = ComposingTaps.across(x, (face.left + face.right) / 2f, keyWidth) to
                    ComposingTaps.down(y - top, (face.top + face.bottom) / 2f, rowPitch)
            }
        }
        assertEquals(26, offset.size)
        println("device eval taps off centre (key widths): " + offset.toSortedMap().entries.joinToString { (c, o) -> "$c %+.3f %+.3f".format(o.first, o.second) })
        fun taps(typed: String) = TapOffsets(
            FloatArray(typed.length) { offset.getValue(typed[it]).first },
            FloatArray(typed.length) { offset.getValue(typed[it]).second },
        )
        val moved = ArrayList<String>()
        for ((typed, want) in DeviceEvalReplayTest.AUTOCORRECT) {
            val plain = en.suggest(typed, TypingContext.START)
            val tapped = en.suggest(typed, TypingContext.START, true, taps(typed))
            assertEquals(typed, want, tapped.autoCorrection ?: typed)
            assertEquals(typed, plain.autoCorrection, tapped.autoCorrection)
            assertEquals(typed, plain.suggestions.first(), tapped.suggestions.first())
            if (plain.suggestions != tapped.suggestions) moved.add("$typed ${plain.suggestions} -> ${tapped.suggestions}")
        }
        // Only near ties right of the centre, which the eval does not score: wierd (were, we're), waht (want, wait).
        println("device eval taps move the side slots of: $moved")
        assertTrue("$moved", moved.size <= 2)
        // The captures' typing scenes, tapped the same way, show the very strips they show today.
        for ((before, typed) in CAPTURE_TYPING) {
            val context = TextRules.typingContext(before)
            val plain = en.suggest(typed, context)
            val tapped = en.suggest(typed, context, true, taps(typed))
            assertEquals("$before$typed", plain.suggestions, tapped.suggestions)
            assertEquals("$before$typed", plain.autoCorrection, tapped.autoCorrection)
            assertEquals("$before$typed", plain.besideEmoji, tapped.besideEmoji)
        }
    }

    /** A tap that leans onto the next key makes the slip cheap; one that leans away, dear. */
    @Test fun aTapNearTheNextKeyMakesItsLetterLikelier() {
        val m = ErrorModel(KeyLayout.QWERTY)
        val w = m.indexOf('w')
        val e = m.indexOf('e')
        val centre = m.substitution(w, e, 0f, 0f)
        assertEquals(m.substitution(w, e), centre, 0.0001f)
        assertTrue(m.substitution(w, e, 0.45f, 0f) < centre - 1f)
        assertTrue(m.substitution(w, e, -0.3f, 0f) > centre)
        // A spelling mistake (a far key) costs the same wherever the tap fell.
        val p = m.indexOf('p')
        assertEquals(m.substitution(w, p), m.substitution(w, p, 0.45f, 0.3f), 0.0001f)
        // "hwllo", its "w" tapped on the "e" side of the key: "hello".
        val near = en.suggest("hwllo", TypingContext.NONE, true, TapOffsets(floatArrayOf(0f, 0.45f, 0f, 0f, 0f), FloatArray(5)))
        assertEquals("hello", near.autoCorrection)
    }

    private companion object {
        const val JITTER = 0.35
        const val SEED = 20261209L
        const val TRIALS = 5
        const val COMMON = 200

        /** The words tools/keyboard_capture.py types in its typing scenes, with the text before them. */
        val CAPTURE_TYPING = listOf(
            "" to "th", "" to "h", "" to "he", "" to "hel", "" to "helo", "" to "hello", "i love " to "pizza",
            "hello how are you " to "teh", "hello how are you teh " to "world", "hello " to "w", "hello " to "wor",
            "how " to "ar", "see you " to "tomorr",
        )
    }
}
