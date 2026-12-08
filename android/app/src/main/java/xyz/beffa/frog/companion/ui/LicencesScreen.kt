package xyz.beffa.frog.companion.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A licence or notice text the app ships in `assets/`: what it covers, and the file that holds it. */
internal data class LicenceNotice(val title: String, val caption: String, val asset: String)

/**
 * Every third-party notice in the APK, shown by [LicencesScreen] (Settings → Open-source licences).
 * LicencesTest checks that each file exists and that no notice under `assets/` is left out.
 */
internal object OpenSourceLicences {
    val notices = listOf(
        LicenceNotice(
            "Fonts",
            "Frog Sans, Frog Key Sans, Frog Strip Sans and Frog Tile Sans, made from Google Sans Flex · SIL Open Font License 1.1",
            "licenses/GoogleSansFlex-OFL.txt",
        ),
        LicenceNotice(
            "Dictionaries",
            "AOSP LatinIME, Tatoeba, Taskmaster, MultiWOZ and Unicode CLDR",
            "dict/NOTICE.txt",
        ),
        LicenceNotice(
            "Emoji data",
            "Unicode emoji and CLDR annotations, AndroidX emoji picker lists",
            "emoji/NOTICE.txt",
        ),
        LicenceNotice(
            "AOSP LatinIME",
            "The long-press panel's layout and English accents · Apache License 2.0",
            "licenses/aosp-latinime.txt",
        ),
        LicenceNotice(
            "Hex",
            "Space-bar cursor steps, the Enter key's order, URL and no-suggestion field rules and Gboard measurements · MIT License",
            "licenses/hex-mit.txt",
        ),
        LicenceNotice(
            "Material Icons",
            "Icons on the app's screens · Apache License 2.0",
            "licenses/material-icons.txt",
        ),
        LicenceNotice(
            "Libraries",
            "AndroidX, Jetpack Compose, Kotlin, kotlinx and ZXing · Apache License 2.0",
            "licenses/third-party-libraries.txt",
        ),
    )

    /** [text] in paragraphs (split at blank lines), each kept as written, for a lazy list. */
    fun paragraphs(text: String): List<String> =
        text.replace("\r\n", "\n").split(Regex("\n([ \t]*\n)+")).map { it.trim('\n').trimEnd() }.filter { it.isNotBlank() }
}

/**
 * Settings → Open-source licences: the notices in [OpenSourceLicences], and the full text of one in a
 * monospace scroll. Handles its own Back: from a text to the list, from the list to [onBack].
 */
@Composable
fun LicencesScreen(onBack: () -> Unit) {
    var openAsset by rememberSaveable { mutableStateOf<String?>(null) }
    val notice = OpenSourceLicences.notices.firstOrNull { it.asset == openAsset }
    BackHandler { if (notice != null) openAsset = null else onBack() }
    if (notice == null) {
        LicenceList(onBack = onBack, onOpen = { openAsset = it.asset })
    } else {
        LicenceText(notice, onBack = { openAsset = null })
    }
}

@Composable
private fun LicenceList(onBack: () -> Unit, onOpen: (LicenceNotice) -> Unit) {
    FrogScreen(title = "Open-source licences", navigation = { FrogBackButton(onBack) }) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = FrogSize.pagePadding,
                end = FrogSize.pagePadding,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(FrogSize.sectionSpacing),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                FrogSection(
                    footer = "Frog Companion is free and open source under the MIT License: github.com/t1llo/frog-connect",
                ) {
                    for (notice in OpenSourceLicences.notices) {
                        row {
                            FrogRow(notice.title, caption = notice.caption) {
                                FrogButton("View", { onOpen(notice) }, size = FrogButtonSize.Compact)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenceText(notice: LicenceNotice, onBack: () -> Unit) {
    val context = LocalContext.current
    val frog = frogColors
    val paragraphs by produceState<List<String>>(emptyList(), notice.asset) {
        value = withContext(Dispatchers.IO) {
            val text = runCatching { context.assets.open(notice.asset).bufferedReader().use { it.readText() } }
                .getOrDefault("This notice could not be read.")
            OpenSourceLicences.paragraphs(text)
        }
    }
    FrogScreen(title = notice.title, navigation = { FrogBackButton(onBack) }) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = FrogSize.pagePadding,
                end = FrogSize.pagePadding,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(paragraphs) { paragraph ->
                Text(
                    paragraph,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp),
                    color = frog.ink,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
