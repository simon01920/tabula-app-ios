package sk.simondev.tabula.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import sk.simondev.tabula.core.sync.CloudSyncStatus
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.sync.CloudSyncController
import sk.simondev.tabula.sync.rememberCloudSyncSignIn
import sk.simondev.tabula.sync.text

/**
 * Settings › Google Drive sync (`Sync/CloudSyncViews.swift`): the switch with a status line. Without a Google OAuth client
 * (`docs/GOOGLE_DRIVE_SETUP.md`) and in seed runs the honest informational row of the iOS build without iCloud: no switch.
 */
@Composable
fun CloudSyncSettingsSection() {
    val cloudSync = LocalServices.current.cloudSync
    if (cloudSync == null) Section(footer = l10n("settings.icloud.unavailable.footer")) {
        LabeledContent({ SettingsRowLabel(l10n("settings.icloud.title"), "icloud.fill", Color.blue) }) {
            Text(l10n("settings.icloud.unavailable.value"), color = Color.secondary)
        }
    } else CloudSyncSwitch(cloudSync)
}

@Composable
private fun CloudSyncSwitch(cloudSync: CloudSyncController) {
    val model = appModel
    val current by cloudSync.status.collectAsStateWithLifecycle()
    val signIn = rememberCloudSyncSignIn()
    val isOn = model.settings.syncEnabled
    // "Data deleted" is why the switch went off, so it stays readable.
    val status = if (isOn || current == CloudSyncStatus.CloudDataDeleted) current else CloudSyncStatus.Off
    Section(footer = status.text(model.renderer, model.now)) {
        Toggle(isOn, { value ->
            model.apply(DatabaseMutation.settings { it.copy(syncEnabled = value) })
            if (value) signIn()
        }, enabled = !model.isReadOnly) { SettingsRowLabel(l10n("settings.icloud.title"), "icloud.fill", Color.blue) }
        // The switch is on from the start and iOS has its account from the system; here somebody must be able to choose one.
        if (status == CloudSyncStatus.NoAccount) Button(l10n("settings.icloud.signIn"), signIn, enabled = !model.isReadOnly)
    }
}
