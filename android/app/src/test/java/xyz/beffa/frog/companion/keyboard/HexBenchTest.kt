package xyz.beffa.frog.companion.keyboard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Hex's held-out typing benchmark (test resources hexbench/, see its NOTICE.txt) replayed through the real
 * [WordPredictor] and bundled dictionaries. Opt-in, as it takes about a minute:
 *
 *     ./gradlew :app:testDebugUnitTest --tests '*HexBenchTest' -Phexbench          (all six languages)
 *     ./gradlew :app:testDebugUnitTest --tests '*HexBenchTest' -Phexbench=en,de
 *
 * For each language, 2,000 Tatoeba sentences:
 * - **Noisy taps:** the keys a simulated sloppy typist hit, one word at a time, each committed with Space as
 *   the keyboard commits it (its autocorrection, else as typed), after the words already committed. Word error
 *   rate = word edits from the reference / reference words, before ("raw") and after the keyboard.
 * - **Clean:** the reference typed exactly; the share of its words Space changes ("clean-changed").
 * - **Critical cases:** hex's named sentences, typed exactly, compared whole.
 *
 * Case and the sentence's punctuation are ignored, as in Hex's gate; the keyboard learns nothing during the
 * run. Prints one line per language and writes them, with every sentence the keyboard got wrong and every
 * correct word it changed, to build/hexbench/.
 *
 * Fails when a critical case outside [KNOWN_CRITICAL_FAILURES] fails, or when English clean-changed rises
 * above [MAX_CLEAN_CHANGED]: the gate short-word correction was shipped against. Hex's own thresholds.json
 * (70% fewer errors, at most 0.5% clean-changed in every language) is not Frog's gate yet.
 */
class HexBenchTest {
    private class Score(val lang: String) {
        var words = 0
        var rawEdits = 0
        var edits = 0
        var exact = 0
        var sentences = 0
        var cleanWords = 0
        var cleanChanged = 0
        var critical = 0
        var criticalTotal = 0
        val failedCritical = ArrayList<String>()

        override fun toString() = "%-2s  WER %5.2f%% (raw %5.2f%%, %4.1f%% fewer errors)  clean-changed %4d/%d (%.2f%%)  exact %d/%d  critical %d/%d%s".format(
            Locale.ROOT, lang, 100.0 * edits / words, 100.0 * rawEdits / words, 100.0 * (rawEdits - edits) / rawEdits,
            cleanChanged, cleanWords, 100.0 * cleanChanged / cleanWords, exact, sentences, critical, criticalTotal,
            if (failedCritical.isEmpty()) "" else "  failed: " + failedCritical.joinToString("; "),
        )
    }

    @Test fun replay() {
        val asked = System.getProperty("frog.hexbench")
        assumeTrue("opt-in: run with -Phexbench", asked != null)
        val langs = asked!!.split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "all" && it != "true" }
            .ifEmpty { LAYOUTS.keys.toList() }
        val critical = Json.parseToJsonElement(resource("critical-cases.json").readBytes().decodeToString()).jsonObject
        val out = File("build/hexbench").apply { mkdirs() }
        val lines = ArrayList<String>()
        val regressions = ArrayList<String>()
        for (lang in langs) {
            val layout = LAYOUTS[lang] ?: error("no layout for $lang")
            val p = WordPredictor(listOf(Dictionaries.lexicon(lang)), UserHistory(), layout)
            val score = Score(lang)
            val wrong = StringBuilder("reference\thit\tkeyboard\n")
            val changed = StringBuilder("reference\tword\tkeyboard\n")
            for (row in rows(lang)) {
                val reference = norm(row.reference)
                val typed = type(p, row.hit.split(' '))
                val e = edits(norm(typed), reference)
                score.sentences++
                score.words += reference.size
                score.rawEdits += edits(norm(row.hit), reference)
                score.edits += e
                if (e == 0) score.exact++ else wrong.append(row.reference).append('\t').append(row.hit.trimEnd()).append('\t').append(typed).append('\n')
                var context = TypingContext.START
                for (word in row.reference.split(' ').filter { it.isNotEmpty() }) {
                    val committed = commit(p, word, context)
                    score.cleanWords++
                    if (!same(committed, word)) {
                        score.cleanChanged++
                        changed.append(row.reference).append('\t').append(word).append('\t').append(committed).append('\n')
                    }
                    context = context.then(committed)
                }
            }
            critical[lang]?.jsonArray?.forEach { case ->
                val (name, input, want) = case.jsonArray.map { it.jsonPrimitive.content }
                val got = type(p, input.split(' '))
                score.criticalTotal++
                if (same(got, want)) {
                    score.critical++
                } else {
                    score.failedCritical.add("$name: '$input' -> '$got' (want '$want')")
                    if ("$lang: $name" !in KNOWN_CRITICAL_FAILURES) regressions.add("$lang critical case $name: '$input' -> '$got'")
                }
            }
            MAX_CLEAN_CHANGED[lang]?.let { max ->
                if (score.cleanChanged > max * score.cleanWords) regressions.add("$lang clean-changed ${score.cleanChanged}/${score.cleanWords}")
            }
            File(out, "$lang-noisy-wrong.tsv").writeText(wrong.toString())
            File(out, "$lang-clean-changed.tsv").writeText(changed.toString())
            lines.add(score.toString())
            println(score)
        }
        File(out, "result.txt").writeText(lines.joinToString("\n", postfix = "\n"))
        assertTrue(regressions.joinToString("; "), regressions.isEmpty())
    }

    private class Row(val reference: String, val hit: String)

    private fun resource(name: String) =
        javaClass.getResourceAsStream("/hexbench/$name") ?: error("missing test resource hexbench/$name")

    private fun rows(lang: String): List<Row> = GZIPInputStream(resource("$lang.tsv.gz")).bufferedReader().useLines { lines ->
        lines.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            Row(reference = cols[2], hit = cols[3])
        }.toList()
    }

    /** What Space commits for [word] after [context]. */
    private fun commit(p: WordPredictor, word: String, context: TypingContext): String =
        p.suggest(word, context).autoCorrection ?: word

    /** Types [words] into a fresh field, each finished with Space; the text it leaves. */
    private fun type(p: WordPredictor, words: List<String>): String {
        var context = TypingContext.START
        val out = ArrayList<String>()
        for (word in words) {
            if (word.isEmpty()) continue
            val committed = commit(p, word, context)
            out.add(committed)
            context = context.then(committed)
        }
        return out.joinToString(" ")
    }

    private fun same(a: String, b: String) = norm(a) == norm(b)

    private fun norm(s: String): List<String> = s.lowercase(Locale.ROOT).replace('’', '\'').split(' ')
        .map { it.trim('.', ',', '!', '?', ';', ':', '"') }.filter { it.isNotEmpty() }

    /** Word-level edit distance. */
    private fun edits(a: List<String>, b: List<String>): Int {
        val d = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            var diagonal = d[0]
            d[0] = i
            for (j in 1..b.size) {
                val up = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, diagonal + if (a[i - 1] == b[j - 1]) 0 else 1)
                diagonal = up
            }
        }
        return d[b.size]
    }

    private companion object {
        /** Critical cases Frog has failed since the benchmark came in (r6); any other failing is a regression. */
        val KNOWN_CRITICAL_FAILURES = setOf(
            "de: restore transposed dank", // "dnak" -> "danke": dank and danke are one slip apart, danke likelier
            "pt: restore você está", // "esta" is a word ("this"), so its accent is not restored
            "pt: restore é", // "e" is a word ("and")
        )

        /** The most clean words Space may change (share of words), per language: the r6 gate. */
        val MAX_CLEAN_CHANGED = mapOf("en" to 0.0019)

        /** The layout each language's taps were made on (Hex: Spanish with ñ, German with ä ö ü, French AZERTY). */
        val LAYOUTS = linkedMapOf(
            "en" to KeyLayout.QWERTY,
            "es" to KeyLayout.QWERTY_ES,
            "de" to KeyLayout.QWERTZ_UMLAUT,
            "fr" to KeyLayout.AZERTY,
            "it" to KeyLayout.QWERTY,
            "pt" to KeyLayout.QWERTY,
        )
    }
}
