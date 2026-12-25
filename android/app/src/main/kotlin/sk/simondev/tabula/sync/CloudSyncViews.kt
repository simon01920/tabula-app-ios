package sk.simondev.tabula.sync

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.sync.CloudSyncStatus
import sk.simondev.tabula.core.sync.FirstSyncChoice
import sk.simondev.tabula.design.Alert
import sk.simondev.tabula.design.AlertAction
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import java.time.Instant

/**
 * The first-sync question, shown over any screen when this device and Google Drive both hold data. The safe choice, Merge, comes first and
 * there is no Cancel: the alert closes only through a choice.
 */
@Composable
fun FirstSyncAlert(cloudSync: CloudSyncController) {
    val isAsking by cloudSync.isAwaitingFirstSyncChoice.collectAsStateWithLifecycle()
    Alert(
        l10n("sync.firstSync.title"), isAsking, {}, l10n("sync.firstSync.message"),
        listOf(
            AlertAction(l10n("sync.firstSync.merge")) { cloudSync.choose(FirstSyncChoice.merge) },
            AlertAction(l10n("sync.firstSync.keepThisDevice"), AlertAction.Role.Destructive) { cloudSync.choose(FirstSyncChoice.keepThisDevice) },
            AlertAction(l10n("sync.firstSync.useICloud"), AlertAction.Role.Destructive) { cloudSync.choose(FirstSyncChoice.useCloud) },
        ),
    )
}

/** Opens Google's account and consent screen when access is missing. Call it when the switch is turned on. */
@Composable
fun rememberCloudSyncSignIn(): () -> Unit {
    val cloudSync = LocalServices.current.cloudSync
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { cloudSync?.signInFinished(it.data) }
    return { scope.launch { cloudSync?.signInRequest()?.let { launcher.launch(IntentSenderRequest.Builder(it).build()) } } }
}

/** The status line under the switch. */
fun CloudSyncStatus.text(renderer: LocalizedTextRenderer, now: Instant): String = when (this) {
    is CloudSyncStatus.Synced -> renderer.format("settings.icloud.status.synced", renderer.formatter.relative(at, now))
    CloudSyncStatus.Off -> renderer.string("settings.icloud.status.off")
    CloudSyncStatus.NotSyncedYet -> renderer.string("settings.icloud.status.notSyncedYet")
    CloudSyncStatus.Syncing -> renderer.string("settings.icloud.status.syncing")
    CloudSyncStatus.NoAccount -> renderer.string("settings.icloud.status.noAccount")
    CloudSyncStatus.QuotaExceeded -> renderer.string("settings.icloud.status.quotaExceeded")
    CloudSyncStatus.ItemsTooLarge -> renderer.string("settings.icloud.status.itemsTooLarge")
    CloudSyncStatus.NewerAppVersion -> renderer.string("settings.icloud.status.newerAppVersion")
    CloudSyncStatus.CloudDataDeleted -> renderer.string("settings.icloud.status.iCloudDataDeleted")
}
