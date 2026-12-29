package sk.simondev.tabula.settings

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.design.*

@Composable
fun SettingsAboutView() {
    val context = LocalContext.current
    val version = BuildConfig.VERSION_NAME
    NavigationPage(l10n("settings.aboutfeedback.title")) {
        Form {
            Section {
                LabeledContent(l10n("settings.about.version"), version)
                LabeledContent(l10n("settings.about.build"), BuildConfig.VERSION_CODE.toString())
            }
            Section {
                LinkRow(l10n("settings.about.feedback"), "envelope") {
                    context.startSafely(Intent(Intent.ACTION_SENDTO, AppLinks.feedbackURL(version).toUri()))
                }
                LinkRow(l10n("settings.about.privacyPolicy"), "hand.raised") {
                    context.startSafely(Intent(Intent.ACTION_VIEW, AppLinks.privacyPolicyURL.toUri()))
                }
                AppLinks.reviewURL?.let { url ->
                    LinkRow(l10n("settings.about.rate"), "star") { context.startSafely(Intent(Intent.ACTION_VIEW, url.toUri())) }
                }
            }
            Section(header = l10n("settings.about.privacy.title")) {
                Text(l10n("settings.about.privacy.body"))
                Text(l10n("settings.about.privacy.online"))
            }
            Section {
                NavigationLink({ AcknowledgementsPage() }) { Label(l10n("settings.about.acknowledgements.title"), "doc.text") }
            }
        }
    }
}

@Composable
private fun LinkRow(title: String, icon: String, open: () -> Unit) = TapRow(open) {
    LabeledContent({ Label(title, icon, color = Color.ink) }) {
        Icon("arrow.up.forward", font = Font.footnote.semibold(), color = Color.ink)
    }
}

/** Libraries without a notice file of their own in `assets/licenses`; their licence text is there as `Apache-2.0`. */
private const val apacheLibraries = "AndroidX, Jetpack Compose, Kotlin, kotlinx.coroutines, kotlinx.serialization, Haze, ZXing"

/** Unlike iOS, the Android app ships third-party fonts, symbols and libraries, so their notices are listed. */
@Composable
private fun AcknowledgementsPage() {
    val assets = LocalContext.current.assets
    val notices by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { assets.list("licenses").orEmpty().sorted() }
    }
    NavigationPage(l10n("settings.about.acknowledgements.title")) {
        Form {
            Section(footer = "$apacheLibraries: Apache License 2.0") { Text(l10n("settings.about.acknowledgements.body2")) }
            Section { Text(markdownLinks(l10n("settings.about.acknowledgements.holidays"))) }
            if (notices.isNotEmpty()) Section {
                for (file in notices) {
                    val name = file.removeSuffix(".txt")
                    NavigationLink({ NoticePage(name, file) }) { Text(name) }
                }
            }
        }
    }
}

/** `[text](address)` as links, the only Markdown in the catalog. */
@Composable
private fun markdownLinks(text: String): AnnotatedString {
    val style = TextLinkStyles(SpanStyle(color = Color.ink))
    return buildAnnotatedString {
        var end = 0
        for (link in Regex("\\[(.+?)]\\((.+?)\\)").findAll(text)) {
            append(text, end, link.range.first)
            withLink(LinkAnnotation.Url(link.groupValues[2], style)) { append(link.groupValues[1]) }
            end = link.range.last + 1
        }
        append(text, end, text.length)
    }
}

@Composable
private fun NoticePage(name: String, file: String) {
    val assets = LocalContext.current.assets
    val text by produceState("") {
        value = withContext(Dispatchers.IO) { assets.open("licenses/$file").bufferedReader().use { it.readText() } }
    }
    NavigationPage(name) { Form { Section { Text(text, font = Font.footnote) } } }
}
