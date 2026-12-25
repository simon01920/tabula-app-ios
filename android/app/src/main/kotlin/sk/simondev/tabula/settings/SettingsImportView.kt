package sk.simondev.tabula.settings

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.PhotoImportView

// Settings › Import: start the photo import; the honest AI status (Android has no Apple Intelligence: always "not on this
// device", the deterministic parser runs alone); the recognition-model rows in the same disabled state as iOS.

/** Size of the planned model download. */
private const val modelBytes = 1_100_000_000L

@Composable
fun SettingsImportView() {
    val model = appModel
    var importing by rememberSaveable { mutableStateOf(false) }
    NavigationPage(l10n("settings.import.title")) {
        Form {
            Section(footer = l10n("settings.import.footer")) {
                ButtonRow(
                    l10n("import.entry.photoOrPDF"), { importing = true }, icon = "doc.viewfinder",
                    enabled = !model.isReadOnly && model.database != null,
                )
            }
            Section(header = l10n("settings.import.ai.header"), footer = l10n("import.ai.footer.device")) {
                LabeledContent(l10n("settings.import.ai.status"), l10n("import.ai.status.device"), icon = "sparkles")
            }
            Section(header = l10n("settings.import.model.header"), footer = l10n("settings.import.model.footer")) {
                Text(l10n("settings.import.model.explanation"))
                LabeledContent(
                    l10n("settings.import.model.size"),
                    l10n("settings.import.model.size.value", model.formatter.fileSize(modelBytes)),
                )
                LabeledContent(l10n("settings.import.model.status"), l10n("settings.import.model.status.later"))
                val later = l10n("settings.import.model.status.later")
                TapRow({}, Modifier.semantics { stateDescription = later }, enabled = false) {
                    // Visibly unavailable, not just inert.
                    Label(l10n("settings.import.model.download"), "arrow.down.circle", color = Color.secondary)
                }
            }
        }
    }
    Sheet(importing, { importing = false }) { PhotoImportView() }
}
