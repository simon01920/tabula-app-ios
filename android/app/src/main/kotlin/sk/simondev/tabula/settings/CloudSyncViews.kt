package sk.simondev.tabula.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import sk.simondev.tabula.design.*

/**
 * Settings › Google Drive sync (`Sync/CloudSyncViews.swift`). It needs an OAuth client that does not exist yet, so this is
 * the honest informational row of the iOS build without iCloud: no switch.
 */
@Composable
fun CloudSyncSettingsSection() {
    Section(footer = l10n("settings.icloud.unavailable.footer")) {
        LabeledContent({ SettingsRowLabel(l10n("settings.icloud.title"), "icloud.fill", Color.blue) }) {
            Text(l10n("settings.icloud.unavailable.value"), color = Color.secondary)
        }
    }
}
