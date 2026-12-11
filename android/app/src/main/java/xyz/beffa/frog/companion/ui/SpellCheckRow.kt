package xyz.beffa.frog.companion.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import android.view.textservice.TextServicesManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import xyz.beffa.frog.companion.keyboard.spell.SpellPrefs

/**
 * The spell checker's rows in Settings' Frog Keyboard section: Android's spell checker, which apps underline
 * words with (whether it is on, whether it is Frog's, and the button to its settings page, where it is
 * chosen or turned off), then the Frog spell checker's one switch.
 */
fun FrogSectionScope.spellCheckerRows() {
    row { SystemSpellCheckerRow() }
    row { UnderlineRow() }
}

@Composable
private fun UnderlineRow() {
    val context = LocalContext.current
    val prefs = remember { SpellPrefs(context) }
    var underline by remember { mutableStateOf(prefs.underline) }
    FrogSwitchRow(
        "Underline misspelled words",
        underline,
        {
            underline = !underline
            prefs.underline = underline
        },
        caption = SpellCheckerText.UNDERLINE_CAPTION,
    )
}

@Composable
private fun SystemSpellCheckerRow() {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    var state by remember { mutableStateOf(if (preview) SpellCheckerState.UNKNOWN else SystemSpellChecker.read(context)) }
    // Back from Android's settings page, the line says what was chosen there.
    LifecycleResumeEffect(Unit) {
        if (!preview) state = SystemSpellChecker.read(context)
        onPauseOrDispose { }
    }
    SpellCheckerStatus(state) {
        if (!SystemSpellChecker.openSettings(context)) {
            Toast.makeText(context, SpellCheckerText.NO_SETTINGS, Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun SpellCheckerStatus(state: SpellCheckerState, onOpen: () -> Unit) {
    val frog = frogColors
    Column(Modifier.padding(bottom = 12.dp)) {
        FrogRow(
            "Spell checker",
            caption = SpellCheckerText.status(state),
            trailing = if (state.frogInUse && state.on == true) ({ FrogBadge("Frog", tone = frog.good) }) else null,
        )
        FrogButton("Open Android spell checker settings", onOpen, fill = true)
        Text(SpellCheckerText.HELP, style = FrogType.caption, color = frog.muted, modifier = Modifier.padding(top = 6.dp))
    }
}

/**
 * Android's spell checker as its settings page has it: [on] (null below Android 12, which does not tell
 * apps), whether the one chosen is Frog's, and otherwise its name, when it has one.
 */
data class SpellCheckerState(val on: Boolean?, val frogInUse: Boolean, val otherName: String?) {
    companion object {
        val UNKNOWN = SpellCheckerState(on = null, frogInUse = false, otherName = null)
    }
}

/** The rows' words, pure for tests. */
object SpellCheckerText {
    const val UNDERLINE_CAPTION = "Frog spell checker. Never in Schweizerdeutsch, never words you use."
    const val HELP = "There, choose Frog spell checker, or turn the spell checker off."
    const val NO_SETTINGS = "Android's settings could not be opened here. In Settings, search for \"Spell checker\"."

    fun status(state: SpellCheckerState): String = when {
        state.on == null -> "Apps underline words with the spell checker chosen there."
        !state.on -> "Off. Apps underline nothing."
        state.frogInUse -> "On, with Frog spell checker."
        state.otherName != null -> "On, with ${state.otherName}."
        else -> "On, with another spell checker."
    }
}

/** Reads Android's spell checker setting and opens its page. */
object SystemSpellChecker {
    /** Settings' own spell checker page; not every phone's Settings has it, or lets other apps open it. */
    private const val SETTINGS_PACKAGE = "com.android.settings"
    private const val SPELL_CHECKERS_PAGE = "com.android.settings.Settings\$SpellCheckersSettingsActivity"

    fun read(context: Context): SpellCheckerState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return SpellCheckerState.UNKNOWN
        return runCatching {
            val services = context.getSystemService(TextServicesManager::class.java) ?: return SpellCheckerState.UNKNOWN
            val info = services.currentSpellCheckerInfo
            val frog = info?.packageName == context.packageName
            val name = if (frog || info == null) null else runCatching { info.loadLabel(context.packageManager).toString() }.getOrNull()
            SpellCheckerState(services.isSpellCheckerEnabled, frog, name?.takeIf { it.isNotBlank() })
        }.getOrDefault(SpellCheckerState.UNKNOWN)
    }

    /**
     * The spell checker page, else the keyboards page (the spell checker is often next to it), else Settings;
     * false when this phone let none of them open.
     */
    fun openSettings(context: Context): Boolean {
        val tries = listOf(
            Intent().setClassName(SETTINGS_PACKAGE, SPELL_CHECKERS_PAGE),
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in tries) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (e: ActivityNotFoundException) {
                // Not on this phone: the next one.
            } catch (e: SecurityException) {
                // Not exported on this phone: the next one.
            }
        }
        return false
    }
}

// Previews (placeholder data only) ----------------------------------------------------------------

@Preview(name = "Spell checker rows", widthDp = 393, showBackground = true)
@Composable
fun SpellCheckerRowsPreview() = FrogTheme {
    Column(Modifier.padding(16.dp)) {
        FrogSection("Frog Keyboard") {
            row { SpellCheckerStatus(SpellCheckerState(on = true, frogInUse = true, otherName = null)) {} }
            row { FrogSwitchRow("Underline misspelled words", true, {}, caption = SpellCheckerText.UNDERLINE_CAPTION) }
        }
    }
}
