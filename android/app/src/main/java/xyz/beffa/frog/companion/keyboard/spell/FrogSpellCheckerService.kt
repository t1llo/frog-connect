package xyz.beffa.frog.companion.keyboard.spell

import android.os.Process
import android.service.textservice.SpellCheckerService
import android.util.Log
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * "Frog spell checker", which Android can use as the system spell checker: chosen on Android's spell checker
 * page, which Settings' Spell checker row opens; res/xml/spellchecker.xml lists its languages. It underlines
 * what the keyboard's own dictionaries do not know, and never Schweizerdeutsch, the person's own words or
 * anything when its switch is off ([FrogSpellChecker], [SpellRules]); its corrections are the keyboard's.
 *
 * It runs in the app's one process, beside the keyboard, so it reads the keyboard's settings and saved
 * words directly and shares its dictionaries ([SharedLexicons]). Android binds it while apps hold spell
 * checker sessions and lets it go when they close them; the dictionaries go with it ([onDestroy]).
 */
class FrogSpellCheckerService : SpellCheckerService() {
    private lateinit var checker: FrogSpellChecker
    private lateinit var models: SpellModels
    private lateinit var loader: ExecutorService

    override fun onCreate() {
        super.onCreate()
        val prefs = SpellPrefs(this)
        val saved = SavedKnownWords(prefs.keyboard)
        // Once the keyboard keeps its learned words in LearnedWords: KnownWords { LearnedWords.knows(this, it) }.
        val known: KnownWords = saved
        loader = Executors.newSingleThreadExecutor { task ->
            Thread({
                // Reading a dictionary must not take time from the keyboard's frames.
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                task.run()
            }, "frog-spell").apply { isDaemon = true }
        }
        models = SpellModels(
            open = { language -> SharedLexicons.open(this, language) },
            keyLayout = { prefs.keyLayout },
            history = saved::history,
            loader = loader,
        )
        checker = FrogSpellChecker(prefs::settings, known, models)
    }

    override fun createSession(): Session = FrogSpellSession(checker)

    override fun onDestroy() {
        models.release()
        loader.shutdownNow()
        super.onDestroy()
    }
}

/**
 * One app's spell checker session. Android 12+ asks for whole sentences
 * ([onGetSentenceSuggestionsMultiple]), older versions and some apps for words ([onGetSuggestionsMultiple],
 * [onGetSuggestions]). Every answer carries the cookie and sequence of the text it answers, as the asking
 * TextView matches them; a failure answers "spelled right" rather than reaching the app.
 */
internal class FrogSpellSession(private val checker: FrogSpellChecker) : SpellCheckerService.Session() {
    /** "ss" for "ß" ([SpellRules.swissSpelling]), from the session's language and the phone's. */
    @Volatile private var swissSpelling = false

    override fun onCreate() {
        guard(Unit) {
            swissSpelling = SpellRules.swissSpelling(locale, Locale.getDefault())
            checker.prepare()
        }
    }

    override fun onGetSuggestions(textInfo: TextInfo?, suggestionsLimit: Int): SuggestionsInfo {
        if (textInfo == null) return info(FrogSpellChecker.Verdict.RIGHT, 0, 0)
        val verdict = guard(FrogSpellChecker.Verdict.RIGHT) {
            checker.checkWord(textInfo.text.orEmpty(), limit(suggestionsLimit), swissSpelling)
        }
        return info(verdict, textInfo.cookie, textInfo.sequence)
    }

    override fun onGetSuggestionsMultiple(
        textInfos: Array<out TextInfo>?,
        suggestionsLimit: Int,
        sequentialWords: Boolean,
    ): Array<SuggestionsInfo> {
        val infos = textInfos ?: return emptyArray()
        return Array(infos.size) { onGetSuggestions(infos[it], suggestionsLimit) }
    }

    override fun onGetSentenceSuggestionsMultiple(
        textInfos: Array<out TextInfo>?,
        suggestionsLimit: Int,
    ): Array<SentenceSuggestionsInfo> {
        val infos = textInfos ?: return emptyArray()
        return Array(infos.size) { sentence(infos[it], limit(suggestionsLimit)) }
    }

    /**
     * Each word of [textInfo]'s text with its verdict, at its offset and length in the text. A text with no
     * word to check gets one "spelled right" answer for all of it, so the app still hears back.
     */
    private fun sentence(textInfo: TextInfo?, limit: Int): SentenceSuggestionsInfo {
        val text = textInfo?.text.orEmpty()
        val cookie = textInfo?.cookie ?: 0
        val sequence = textInfo?.sequence ?: 0
        val checked = guard(emptyList()) { checker.checkSentence(text, limit, swissSpelling) }
        if (checked.isEmpty()) {
            val all = info(FrogSpellChecker.Verdict.RIGHT, cookie, sequence)
            return SentenceSuggestionsInfo(arrayOf(all), intArrayOf(0), intArrayOf(text.length))
        }
        return SentenceSuggestionsInfo(
            Array(checked.size) { info(checked[it].verdict, cookie, sequence) },
            IntArray(checked.size) { checked[it].start },
            IntArray(checked.size) { checked[it].length },
        )
    }

    private fun info(verdict: FrogSpellChecker.Verdict, cookie: Int, sequence: Int): SuggestionsInfo {
        val attributes = if (verdict.misspelled) {
            SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
        } else {
            SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
        }
        return SuggestionsInfo(attributes, verdict.suggestions.toTypedArray(), cookie, sequence)
    }

    private fun limit(asked: Int): Int = asked.coerceIn(0, FrogSpellChecker.MAX_SUGGESTIONS)

    /** [block], or [fallback] when it fails: a spell checker must never crash the process it shares with the keyboard. */
    private inline fun <T> guard(fallback: T, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        Log.w(TAG, "spell check failed", t)
        fallback
    }

    private companion object {
        const val TAG = "FrogSpell"
    }
}
