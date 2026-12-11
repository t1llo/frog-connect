package xyz.beffa.frog.companion.keyboard

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import xyz.beffa.frog.companion.CompanionApp
import xyz.beffa.frog.companion.clipboard.ContentReader

/** The keyboard's switches, shared by the keyboard and the app's Settings screen. */
class KeyboardPrefs internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("keyboard", Context.MODE_PRIVATE))

    var sendCopies: Boolean
        get() = prefs.getBoolean("send_copies", true)
        set(v) = prefs.edit().putBoolean("send_copies", v).apply()
    /**
     * Settings > Auto-correction, for every language: the master switch, kept under its old key. Each
     * language has its own switch as well ([autocorrectFor]); words are corrected only where both are on
     * ([correctsIn]).
     */
    var autocorrect: Boolean
        get() = prefs.getBoolean("autocorrect", true)
        set(v) = prefs.edit().putBoolean("autocorrect", v).apply()

    /**
     * [language]'s own auto-correction switch: what the person picked for it, else its default
     * ([SuggestionLanguage.autocorrectByDefault]: on, but off for Schweizerdeutsch). Versions before
     * it had the master switch only, so nothing needs moving: every language they knew corrects by default.
     */
    fun autocorrectFor(language: SuggestionLanguage): Boolean =
        prefs.getBoolean(autocorrectKey(language), language.autocorrectByDefault)

    /** Sets [language]'s own switch; its default is stored as no choice, so it keeps following it. */
    fun setAutocorrectFor(language: SuggestionLanguage, on: Boolean) {
        val edit = prefs.edit()
        if (on == language.autocorrectByDefault) edit.remove(autocorrectKey(language)) else edit.putBoolean(autocorrectKey(language), on)
        edit.apply()
    }

    /** Whether Space, punctuation and Enter may correct a word while [language] is the primary one: both switches on. */
    fun correctsIn(language: SuggestionLanguage): Boolean = autocorrect && autocorrectFor(language)

    private fun autocorrectKey(language: SuggestionLanguage) = "autocorrect_${language.id}"
    var autoCapitalize: Boolean
        get() = prefs.getBoolean("auto_capitalize", false)
        set(v) = prefs.edit().putBoolean("auto_capitalize", v).apply()
    var doubleSpacePeriod: Boolean
        get() = prefs.getBoolean("double_space_period", true)
        set(v) = prefs.edit().putBoolean("double_space_period", v).apply()
    var numberRow: Boolean
        get() = prefs.getBoolean("number_row", false)
        set(v) = prefs.edit().putBoolean("number_row", v).apply()
    var vibrate: Boolean
        get() = prefs.getBoolean("vibrate", false)
        set(v) = prefs.edit().putBoolean("vibrate", v).apply()
    var sound: Boolean
        get() = prefs.getBoolean("sound", false)
        set(v) = prefs.edit().putBoolean("sound", v).apply()
    /** Glide typing: trace words without lifting the finger. On by default, like Gboard. */
    var glideTyping: Boolean
        get() = prefs.getBoolean("glide_typing", true)
        set(v) = prefs.edit().putBoolean("glide_typing", v).apply()
    var glideTrail: Boolean
        get() = prefs.getBoolean("glide_trail", true)
        set(v) = prefs.edit().putBoolean("glide_trail", v).apply()

    /** Most recent first (legacy). */
    var recentEmoji: List<String>
        get() = prefs.getString("recent_emoji", null)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        set(v) = prefs.edit().putString("recent_emoji", v.joinToString(" ")).apply()

    /** Emoji usage: recently used order and use counts. */
    var emojiUsageRaw: String?
        get() = prefs.getString("emoji_usage", null)
        set(v) = prefs.edit().putString("emoji_usage", v).apply()

    fun loadEmojiUsage(): EmojiUsage = EmojiUsage.decode(emojiUsageRaw, recentEmoji)

    fun recordEmoji(emoji: String): EmojiUsage {
        val usage = loadEmojiUsage()
        usage.record(emoji)
        emojiUsageRaw = usage.encode()
        return usage
    }

    /** Skin tone or gender last picked per emoji (long-press popup), sticky like Gboard. */
    fun loadEmojiChoices(): EmojiVariantChoices = EmojiVariantChoices.decode(prefs.getString("emoji_variants", null))

    fun saveEmojiChoices(choices: EmojiVariantChoices) = prefs.edit().putString("emoji_variants", choices.encode()).apply()

    /** Default skin tone for emoji without a sticky choice: 0 = default yellow, 1..5 = light..dark. */
    var emojiSkinTone: Int
        get() = prefs.getInt("emoji_skin_tone", SkinTone.NONE).coerceIn(SkinTone.NONE, SkinTone.COUNT)
        set(v) = prefs.edit().putInt("emoji_skin_tone", v.coerceIn(SkinTone.NONE, SkinTone.COUNT)).apply()

    /** Recently used emoticons (:-) tab), newest first. */
    var recentEmoticons: List<String>
        get() = prefs.getString("recent_emoticons", null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        set(v) = prefs.edit().putString("recent_emoticons", v.joinToString("\n")).apply()

    /** The person's words, word pairs, removed suggestions and kept words ([UserHistory]'s storage format). */
    var learnedWords: String?
        get() = prefs.getString("learned_words", null)
        set(v) = prefs.edit().putString("learned_words", v).apply()
    var learnedPairs: String?
        get() = prefs.getString("learned_pairs", null)
        set(v) = prefs.edit().putString("learned_pairs", v).apply()
    var blockedWords: String?
        get() = prefs.getString("blocked_words", null)
        set(v) = prefs.edit().putString("blocked_words", v).apply()
    var keptWords: String?
        get() = prefs.getString("kept_words", null)
        set(v) = prefs.edit().putString("kept_words", v).apply()

    /**
     * The system subtype ([LanguageSubtypes.Spec.id]) Frog last made current, or null: a different one
     * current when the keyboard starts was picked from another keyboard's switcher meanwhile.
     */
    var lastSubtypeId: Int?
        get() = if (prefs.contains("last_subtype_id")) prefs.getInt("last_subtype_id", 0) else null
        set(v) = prefs.edit().apply { if (v == null) remove("last_subtype_id") else putInt("last_subtype_id", v) }.apply()

    /** The key layout in use: the primary language's ([layoutFor]), as Gboard switches both together. */
    val keyLayout: KeyLayout get() = layoutFor(suggestionLanguages.first())

    /** [language]'s key layout: the one picked for it, else its locale's default ([KeyLayout.defaultFor]). */
    fun layoutFor(language: SuggestionLanguage): KeyLayout {
        migrateGlobalLayout()
        return prefs.getString(layoutKey(language), null)?.let(KeyLayout::byId) ?: KeyLayout.defaultFor(language.locale)
    }

    /**
     * [keyLayout] as it is once the one-time migration ([migrateGlobalLayout]) has run, without writing
     * it: for readers on other threads (the spell checker), which must not race the keyboard's own writes.
     */
    val keyLayoutReadOnly: KeyLayout
        get() {
            val primary = suggestionLanguages.first()
            prefs.getString(layoutKey(primary), null)?.let(KeyLayout::byId)?.let { return it }
            return legacyLayout() ?: KeyLayout.defaultFor(primary.locale)
        }

    /** Picks [language]'s key layout; its locale's default is stored as no choice, so it keeps following it. */
    fun setLayoutFor(language: SuggestionLanguage, layout: KeyLayout) {
        migrateGlobalLayout()
        val edit = prefs.edit()
        if (layout == KeyLayout.defaultFor(language.locale)) edit.remove(layoutKey(language)) else edit.putString(layoutKey(language), layout.id)
        edit.apply()
    }

    /**
     * Older versions kept one key layout for every language ("key_layout", before it "active_language"):
     * a layout picked there that differs from the then-primary language's default becomes that
     * language's own choice, once; the global keys are then dropped.
     */
    private fun migrateGlobalLayout() {
        if (prefs.getString(KEY_GLOBAL_LAYOUT, null) == null && prefs.getString(KEY_LEGACY_LANGUAGE, null) == null) return
        val old = legacyLayout()
        val primary = suggestionLanguages.first()
        val edit = prefs.edit().remove(KEY_GLOBAL_LAYOUT).remove(KEY_LEGACY_LANGUAGE)
        if (old != null && old != KeyLayout.defaultFor(primary.locale) && !prefs.contains(layoutKey(primary))) {
            edit.putString(layoutKey(primary), old.id)
        }
        edit.apply()
    }

    /** The one layout older versions kept for every language, if one is still saved and known. */
    private fun legacyLayout(): KeyLayout? {
        val saved = prefs.getString(KEY_GLOBAL_LAYOUT, null)
        val legacy = prefs.getString(KEY_LEGACY_LANGUAGE, null)
        return saved?.let(KeyLayout::byId) ?: when (legacy) {
            "de_umlaut" -> KeyLayout.QWERTZ_UMLAUT
            "de", "de_ch" -> KeyLayout.QWERTZ
            "fr" -> KeyLayout.AZERTY
            "es" -> KeyLayout.QWERTY_ES
            "en", "it", "pt", "nl" -> KeyLayout.QWERTY
            else -> null
        }
    }

    private fun layoutKey(language: SuggestionLanguage) = "key_layout_${language.id}"

    /** Active word-suggestion languages in priority order (first wins ties); never empty. */
    var suggestionLanguages: List<SuggestionLanguage>
        get() {
            val raw = prefs.getString("suggestion_languages", null)
            if (raw != null) {
                val parsed = raw.split(',').mapNotNull(SuggestionLanguage::byId).distinct()
                if (parsed.isNotEmpty()) return parsed
            }
            // Migrate from older "languages" pref if present.
            val legacy = prefs.getString("languages", null)
            if (legacy != null) {
                val mapped = legacy.split(',').mapNotNull { id ->
                    when (id) {
                        "de_umlaut", "de_ch" -> SuggestionLanguage.DE
                        else -> SuggestionLanguage.byId(id)
                    }
                }.distinct()
                if (mapped.isNotEmpty()) return mapped
            }
            return SuggestionLanguage.defaultsFor()
        }
        set(v) {
            val clean = v.distinct().ifEmpty { listOf(SuggestionLanguage.EN) }
            prefs.edit().putString("suggestion_languages", clean.joinToString(",") { it.id }).apply()
        }

    /** The Theme page's card, by [KeyboardThemeStyle.id]. */
    var themeStyle: KeyboardThemeStyle
        get() = KeyboardThemeStyle.byId(prefs.getString(KEY_THEME_STYLE, null))
        set(v) = prefs.edit().putString(KEY_THEME_STYLE, v.id).apply()

    /** Settings > Layout > Keyboard height. */
    var heightPreset: KeyboardHeight
        get() = KeyboardHeight.byId(prefs.getString(KEY_HEIGHT_PRESET, null))
        set(v) = prefs.edit().putString(KEY_HEIGHT_PRESET, v.id).apply()

    /** Settings > Layout > Bottom spacing. */
    var bottomLift: KeyboardLift
        get() = KeyboardLift.byId(prefs.getString(KEY_BOTTOM_LIFT, null))
        set(v) = prefs.edit().putString(KEY_BOTTOM_LIFT, v.id).apply()

    companion object {
        const val KEY_THEME_STYLE = "theme_style"
        const val KEY_HEIGHT_PRESET = "height_preset"
        const val KEY_BOTTOM_LIFT = "bottom_lift"
        /** The one key layout older versions kept for every language, and the pref before it. */
        private const val KEY_GLOBAL_LAYOUT = "key_layout"
        private const val KEY_LEGACY_LANGUAGE = "active_language"
    }
}

/**
 * Keeps the keyboard's [UserHistory] in [KeyboardPrefs]; called on the suggestion thread. The history it
 * loads is the live one [LearnedWords] answers from.
 */
class PrefsHistoryStore(private val prefs: KeyboardPrefs) : SuggestionEngine.HistoryStore {
    override fun load(): UserHistory =
        UserHistory.decode(prefs.learnedWords, prefs.learnedPairs, prefs.blockedWords, kept = prefs.keptWords)
            .also(LearnedWords::attach)

    override fun save(history: UserHistory) {
        prefs.learnedWords = history.encodeWords()
        prefs.learnedPairs = history.encodePairs()
        prefs.blockedWords = history.encodeBlocked()
        prefs.keptWords = history.encodeKept()
    }
}

/** Whether Frog Keyboard is turned on and chosen, and the system screens that change it. */
object FrogKeyboard {
    private fun id(context: Context) = ComponentName(context, FrogKeyboardService::class.java)

    fun isEnabled(context: Context): Boolean {
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return false
        return imm.enabledInputMethodList.any { it.component == id(context) }
    }

    /** True when Frog Keyboard is the keyboard in use: then it alone reads and sends every copy. */
    fun isSelected(context: Context): Boolean {
        val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return false
        return ComponentName.unflattenFromString(current) == id(context)
    }

    fun openEnableSettings(context: Context) {
        runCatching { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun showPicker(context: Context) {
        context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }
}

/**
 * Sends every copy on this phone to the Mac. Android 10+ lets only the focused app and the keyboard in
 * use read the clipboard, so this works while Frog Keyboard is the chosen keyboard, in every app, with no
 * accessibility service and no flashing window.
 *
 * Clips an app marks sensitive (passwords from a password manager) stay on the phone, except short
 * numeric one-time codes, which are what you'd want on the Mac.
 *
 * Each copy is handled once: Android 12 and later tell listeners about a text copy twice, when it is set
 * and again once the system has classified its text (links, confidence scores), with the very same clip.
 */
class ClipSync(private val context: Context, private val onCopy: (Copy) -> Unit) {
    /**
     * A copy: its [text] (null when not readable or kept from the keyboard), whether it is an [image],
     * whether it was [sent] to the Mac, and the clipboard's [stamp] for it (ClipDescription.getTimestamp,
     * [ClipChipState.ClipKey.UNKNOWN] when it has none), read from the same clip as the text.
     */
    data class Copy(val text: String?, val image: Boolean, val sent: Boolean, val stamp: Long = ClipChipState.ClipKey.UNKNOWN)

    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val prefs = KeyboardPrefs(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { changed() }
    /** The clip handled last, as its stamp and first item's hash ([isRepeat]). */
    private var last: ClipChipState.ClipKey? = null

    fun start() = clipboard?.addPrimaryClipChangedListener(listener)

    fun stop() = clipboard?.removePrimaryClipChangedListener(listener)

    private fun changed() {
        val clip = runCatching { clipboard?.primaryClip }.getOrNull() ?: return
        val stamp = clip.description?.timestamp?.takeIf { it > 0L } ?: ClipChipState.ClipKey.UNKNOWN
        val item = if (clip.itemCount > 0) clip.getItemAt(0) else null
        val key = ClipChipState.ClipKey(stamp, (item?.text?.toString() ?: item?.uri?.toString())?.hashCode() ?: 0)
        if (isRepeat(last, key)) return
        last = key
        val label = clip.description?.label?.toString()
        // Frog itself just put this clip from the Mac on the clipboard.
        if (label == FROM_MAC_LABEL || label == FROM_MAC_IMAGE_LABEL) return
        val sensitive = clip.description?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        val snapshot = runCatching { ContentReader.primaryClip(context) }.getOrNull() ?: return
        val text = (snapshot as? ContentReader.ClipSnapshot.Text)?.text
        if (sensitive && (text == null || !ClipRules.isOneTimeCode(text))) {
            onCopy(Copy(null, image = false, sent = false, stamp = stamp))
            return
        }
        val controller = CompanionApp.controller(context)
        val send = prefs.sendCopies && controller.status.value.paired
        onCopy(Copy(text, image = snapshot is ContentReader.ClipSnapshot.Image, sent = send, stamp = stamp))
        if (!send) return
        scope.launch {
            runCatching { controller.send(ContentReader.fromSnapshot(context, snapshot), automatic = true) }
        }
    }

    companion object {
        /**
         * Whether the clip [now] (its stamp and first item's hash) is the one handled [last], told again
         * (Android 12+ tells a text copy twice). A clip without a stamp is always new.
         */
        fun isRepeat(last: ClipChipState.ClipKey?, now: ClipChipState.ClipKey): Boolean =
            last != null && now.copiedAt != ClipChipState.ClipKey.UNKNOWN && last == now

        /** ClipDescription.EXTRA_IS_SENSITIVE, which password managers also set before Android 13. */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
        const val FROM_MAC_LABEL = "From Mac"
        const val FROM_MAC_IMAGE_LABEL = "Image from Mac"
    }
}

object ClipRules {
    private val code = Regex("^\\d{3,4}[ -]?\\d{2,4}$")

    /** "123456", "123 456", "1234-5678": a verification code, fine to send even when marked sensitive. */
    fun isOneTimeCode(text: String): Boolean = code.matches(text.trim())
}
