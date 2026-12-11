package xyz.beffa.frog.companion.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import xyz.beffa.frog.companion.R
import xyz.beffa.frog.companion.keyboard.FrogKeyboard
import xyz.beffa.frog.companion.keyboard.FrogKeyboardService
import xyz.beffa.frog.companion.keyboard.KeyLayout
import xyz.beffa.frog.companion.keyboard.KeyboardHeight
import xyz.beffa.frog.companion.keyboard.KeyboardLift
import xyz.beffa.frog.companion.keyboard.KeyboardPrefs
import xyz.beffa.frog.companion.keyboard.LanguageSubtypes
import xyz.beffa.frog.companion.keyboard.SkinTone
import xyz.beffa.frog.companion.keyboard.SuggestionLanguage

/** Whether Frog Keyboard is turned on in Android's keyboard list, and whether it is the one in use. */
data class KeyboardState(val enabled: Boolean, val selected: Boolean)

/** Follows the keyboard settings live, so the card updates the moment you pick Frog Keyboard. */
@Composable
fun rememberKeyboardState(): KeyboardState {
    val context = LocalContext.current
    if (LocalInspectionMode.current) return KeyboardState(enabled = false, selected = false)
    fun read() = KeyboardState(
        enabled = runCatching { FrogKeyboard.isEnabled(context) }.getOrDefault(false),
        selected = runCatching { FrogKeyboard.isSelected(context) }.getOrDefault(false),
    )
    var state by remember { mutableStateOf(read()) }
    LifecycleResumeEffect(Unit) {
        state = read()
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { state = read() }
        }
        val resolver = context.contentResolver
        resolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, observer)
        resolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return state
}

/** Turns Frog Keyboard on, or picks it, whichever step is next. */
fun keyboardNextStep(context: android.content.Context, state: KeyboardState) {
    if (!state.enabled) FrogKeyboard.openEnableSettings(context) else FrogKeyboard.showPicker(context)
}

@Composable
fun KeyboardCard(
    state: KeyboardState,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val frog = frogColors
    FrogCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SymbolTile(R.drawable.ic_bolt, size = 32.dp, tint = if (state.selected) frog.good else frog.ink)
            Spacer(Modifier.width(12.dp))
            Text("Frog Keyboard", style = FrogType.section, color = frog.ink, modifier = Modifier.weight(1f))
            if (state.selected) FrogBadge("In use", tone = frog.good)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            if (state.selected) {
                "Everything you copy goes to your Mac on its own, in every app. Clips from your Mac wait above the keys."
            } else {
                "Type with Frog Keyboard and everything you copy goes to your Mac on its own, in every app. " +
                    "Clips from your Mac wait above the keys, one tap to paste."
            },
            style = FrogType.small,
            color = frog.muted,
        )
        if (!state.selected) {
            Spacer(Modifier.height(4.dp))
            FrogButton(
                if (!state.enabled) "Turn on Frog Keyboard" else "Switch to Frog Keyboard",
                onNext,
                kind = FrogButtonKind.Primary,
                fill = true,
            )
            if (!state.enabled) {
                Text(
                    "Switch on Frog Keyboard in the list, then come back for the second step.",
                    style = FrogType.caption,
                    color = frog.muted,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/**
 * The "Language settings" button of the system's "Change keyboard" dialog (android:languageSettingsActivity
 * in res/xml/method.xml): an alias of [MainActivity], which then opens Settings with the keyboard's
 * languages ready to edit.
 */
object LanguageSettingsLink {
    const val ALIAS = "xyz.beffa.frog.companion.ui.LanguageSettings"

    fun opens(intent: Intent?): Boolean = intent?.component?.className == ALIAS
}

/**
 * Tells the system which of Frog Keyboard's languages are on, for its "Change keyboard" dialog
 * (Android 14+). The keyboard does the same whenever it shows, and also makes the primary language
 * the current one there; this keeps the dialog right in between.
 */
private fun syncSystemLanguages(context: Context, prefs: KeyboardPrefs) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
    val imm = context.getSystemService(InputMethodManager::class.java) ?: return
    val ids = LanguageSubtypes.enabled(prefs.suggestionLanguages, prefs::layoutFor, java.util.Locale.getDefault().country).map { it.id }
    val imeId = ComponentName(context, FrogKeyboardService::class.java).flattenToShortString()
    runCatching { imm.setExplicitlyEnabledInputMethodSubtypes(imeId, ids.toIntArray()) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** "English · QWERTY, Español · QWERTY (Ñ)": each language with its own key layout, the primary one first. */
private fun languagesCaption(languages: List<SuggestionLanguage>, layoutFor: (SuggestionLanguage) -> KeyLayout): String =
    languages.joinToString(", ") { "${it.label} · ${layoutFor(it).label}" }

/**
 * The caption of [language]'s own auto-correction switch, whose state is [on], under the master switch
 * [master] (Settings > Auto-correction); null when the switch says it all.
 */
internal fun autocorrectCaption(language: SuggestionLanguage, on: Boolean, master: Boolean): String? = when {
    !master -> "Auto-correction is off for every language."
    language.ownWordsFirst && !on -> "Space keeps what you type. Your own words come first."
    language.ownWordsFirst -> "Fixes slips in words you have typed before, never into German."
    !on -> "Space keeps what you type."
    else -> null
}

/** The Keyboard section of Settings: languages (each with its key layout), theme, and switches. */
@Composable
fun KeyboardSection(state: KeyboardState, onOpenTheme: () -> Unit = {}, onNext: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { KeyboardPrefs(context) }
    var sendCopies by remember { mutableStateOf(prefs.sendCopies) }
    var autocorrect by remember { mutableStateOf(prefs.autocorrect) }
    // Each language's own auto-correction switch, read again whenever one is flipped.
    var autocorrects by remember { mutableStateOf(SuggestionLanguage.entries.associateWith(prefs::autocorrectFor)) }
    var autoCapitalize by remember { mutableStateOf(prefs.autoCapitalize) }
    var doubleSpace by remember { mutableStateOf(prefs.doubleSpacePeriod) }
    var vibrate by remember { mutableStateOf(prefs.vibrate) }
    var sound by remember { mutableStateOf(prefs.sound) }
    var glideTyping by remember { mutableStateOf(prefs.glideTyping) }
    var glideTrail by remember { mutableStateOf(prefs.glideTrail) }
    var skinTone by remember { mutableStateOf(prefs.emojiSkinTone) }
    var suggestionLanguages by remember { mutableStateOf(prefs.suggestionLanguages) }
    // Each language's key layout, read again whenever one is picked.
    var layouts by remember { mutableStateOf(SuggestionLanguage.entries.associateWith(prefs::layoutFor)) }
    val themeStyle = remember { prefs.themeStyle }
    // Opened from the system dialog's "Language settings": the languages, ready to edit, in view.
    val fromLanguageSettings = remember { LanguageSettingsLink.opens(context.findActivity()?.intent) }
    var editingLanguages by remember { mutableStateOf(fromLanguageSettings) }
    var editingLayoutOf by remember { mutableStateOf<SuggestionLanguage?>(null) }
    val languagesRow = remember { BringIntoViewRequester() }
    if (fromLanguageSettings) LaunchedEffect(Unit) { languagesRow.bringIntoView() }
    val frog = frogColors

    FrogSection("Frog Keyboard", footer = "You can also switch layout, languages and theme right from the keyboard toolbar.") {
        row {
            FrogRow(
                "Frog Keyboard",
                caption = when {
                    state.selected -> "In use. Every copy goes to your Mac."
                    state.enabled -> "On, but another keyboard is in use."
                    else -> "Off"
                },
            ) {
                if (state.selected) {
                    FrogBadge("In use", tone = frog.good)
                } else {
                    FrogButton(if (state.enabled) "Switch" else "Turn on", onNext, size = FrogButtonSize.Compact)
                }
            }
        }
        row {
            FrogRow(
                "Languages",
                modifier = Modifier.bringIntoViewRequester(languagesRow),
                caption = languagesCaption(suggestionLanguages) { layouts.getValue(it) },
            ) {
                FrogButton(if (editingLanguages) "Done" else "Edit", {
                    editingLanguages = !editingLanguages
                    editingLayoutOf = null
                }, size = FrogButtonSize.Compact)
            }
        }
        if (editingLanguages) {
            for (lang in SuggestionLanguage.entries) {
                val enabled = lang in suggestionLanguages
                val layout = layouts.getValue(lang)
                row {
                    FrogSwitchRow(
                        lang.label,
                        checked = enabled,
                        caption = if (enabled) layout.label else null,
                        onToggle = {
                            val next = if (enabled) {
                                if (suggestionLanguages.size <= 1) suggestionLanguages else suggestionLanguages - lang
                            } else {
                                suggestionLanguages + lang
                            }
                            suggestionLanguages = next
                            prefs.suggestionLanguages = next
                            if (lang !in next && editingLayoutOf == lang) editingLayoutOf = null
                            syncSystemLanguages(context, prefs)
                        },
                    )
                }
                if (enabled) {
                    val corrects = autocorrects.getValue(lang)
                    row {
                        FrogSwitchRow(
                            "${lang.label} auto-correction",
                            checked = corrects,
                            caption = autocorrectCaption(lang, corrects, autocorrect),
                            onToggle = {
                                prefs.setAutocorrectFor(lang, !corrects)
                                autocorrects = SuggestionLanguage.entries.associateWith(prefs::autocorrectFor)
                            },
                        )
                    }
                    row {
                        FrogRow("${lang.label} key layout", caption = layout.caption) {
                            FrogButton(
                                if (editingLayoutOf == lang) "Done" else "Change",
                                { editingLayoutOf = if (editingLayoutOf == lang) null else lang },
                                size = FrogButtonSize.Compact,
                            )
                        }
                    }
                }
                if (enabled && editingLayoutOf == lang) {
                    for (choice in KeyLayout.entries) {
                        row {
                            FrogRow(choice.label, caption = choice.caption) {
                                if (choice == layout) {
                                    FrogBadge("Active", tone = frog.good)
                                } else {
                                    FrogButton("Use", {
                                        prefs.setLayoutFor(lang, choice)
                                        layouts = SuggestionLanguage.entries.associateWith(prefs::layoutFor)
                                        syncSystemLanguages(context, prefs)
                                    }, size = FrogButtonSize.Compact)
                                }
                            }
                        }
                    }
                }
            }
        }
        row {
            FrogRow("Theme", caption = themeStyle.label) {
                FrogButton("Change", onOpenTheme, size = FrogButtonSize.Compact)
            }
        }
        row {
            FrogSwitchRow(
                "Send copies to your Mac",
                checked = sendCopies,
                onToggle = { sendCopies = !sendCopies; prefs.sendCopies = sendCopies },
                caption = "Passwords marked private stay here; one-time codes still go.",
            )
        }
        row { FrogSwitchRow("Auto-correction", autocorrect, { autocorrect = !autocorrect; prefs.autocorrect = autocorrect }) }
        spellCheckerRows()
        row { FrogSwitchRow("Capitalize sentences", autoCapitalize, { autoCapitalize = !autoCapitalize; prefs.autoCapitalize = autoCapitalize }) }
        row { FrogSwitchRow("Double space for a period", doubleSpace, { doubleSpace = !doubleSpace; prefs.doubleSpacePeriod = doubleSpace }) }
        row {
            FrogSwitchRow(
                "Glide typing",
                glideTyping,
                { glideTyping = !glideTyping; prefs.glideTyping = glideTyping },
                caption = "Slide through the letters of a word without lifting your finger.",
            )
        }
        if (glideTyping) row { FrogSwitchRow("Show glide trail", glideTrail, { glideTrail = !glideTrail; prefs.glideTrail = glideTrail }) }
        row {
            FrogRow(
                "Emoji skin tone",
                caption = "${SkinTone.sample(skinTone)}  ${SKIN_TONE_LABELS[skinTone]}. Hold an emoji to pick one just for it.",
            ) {
                FrogButton("Next", {
                    skinTone = (skinTone + 1) % (SkinTone.COUNT + 1)
                    prefs.emojiSkinTone = skinTone
                }, size = FrogButtonSize.Compact)
            }
        }
        row { FrogSwitchRow("Vibrate on keypress", vibrate, { vibrate = !vibrate; prefs.vibrate = vibrate }) }
        row { FrogSwitchRow("Sound on keypress", sound, { sound = !sound; prefs.sound = sound }) }
    }
}

/**
 * Settings' Layout group: the keyboard's height, the number row and the space below the keys. The
 * keyboard reads the same [KeyboardPrefs] keys on its next start; resizing in place stays the
 * keyboard's Resize tool, as on Gboard.
 */
@Composable
fun KeyboardLayoutSection() {
    val context = LocalContext.current
    val prefs = remember { KeyboardPrefs(context) }
    var heightPreset by remember { mutableStateOf(prefs.heightPreset) }
    var numberRow by remember { mutableStateOf(prefs.numberRow) }
    var bottomLift by remember { mutableStateOf(prefs.bottomLift) }

    FrogSection("Layout") {
        row {
            Column(Modifier.padding(bottom = 8.dp)) {
                FrogRow("Keyboard height", caption = "How tall the key rows are")
                FrogSegments(
                    values = KeyboardHeight.entries,
                    selected = heightPreset,
                    title = { it.label },
                    onSelect = { heightPreset = it; prefs.heightPreset = it },
                )
            }
        }
        row { FrogSwitchRow("Number row", numberRow, { numberRow = !numberRow; prefs.numberRow = numberRow }) }
        row {
            Column(Modifier.padding(bottom = 8.dp)) {
                FrogRow("Bottom spacing", caption = "Room between the keys and the navigation bar")
                FrogSegments(
                    values = KeyboardLift.entries,
                    selected = bottomLift,
                    title = { it.label },
                    onSelect = { bottomLift = it; prefs.bottomLift = it },
                )
            }
        }
    }
}

private val SKIN_TONE_LABELS = listOf("Default", "Light", "Medium-light", "Medium", "Medium-dark", "Dark")

// Previews (placeholder data only) ----------------------------------------------------------------

@Preview(name = "Frog Keyboard card", widthDp = 393, showBackground = true)
@Composable
fun KeyboardCardPreview() = FrogTheme {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        KeyboardCard(KeyboardState(enabled = false, selected = false), {})
        KeyboardCard(KeyboardState(enabled = true, selected = true), {})
    }
}
