package sk.simondev.tabula.attachments

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.logic.attachments.AttachmentCleanupGate
import sk.simondev.tabula.logic.attachments.AttachmentCleanupReport
import sk.simondev.tabula.logic.attachments.AttachmentReferences
import sk.simondev.tabula.logic.state.SaveOutcome
import sk.simondev.tabula.logic.state.StoreBanner
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.AppModelChange
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Orphan cleanup of attachment files: shortly after launch, and debounced after every accepted change (a deleted task or a removed
 * attachment was saved). The rules live in `:logic` (`AttachmentStore.kt`): live refs are never touched, orphans go only after the grace
 * period and when no open editor protects them. It never runs unless the database loaded and is writable, while the last save failed
 * (memory is not on disk), and for the rest of a session whose load recovered from a backup or discarded a write.
 */
class AttachmentCleanupRunner(private val model: AppModel) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null
    private var recoveredThisSession = false
    /** Last report (developer diagnostics). */
    var lastReport: AttachmentCleanupReport? = null
        private set

    init {
        model.observe { change ->
            when (change) {
                AppModelChange.Loaded -> {
                    recoveredThisSession = model.banners.any { it == StoreBanner.RestoredFromBackup || it == StoreBanner.DiscardedIncompleteWrite }
                    schedule(2.seconds)
                }
                is AppModelChange.Data -> schedule(3.seconds)
                AppModelChange.Environment -> {}
            }
        }
    }

    private fun schedule(after: Duration) {
        pending?.cancel()
        pending = scope.launch { delay(after); run() }
    }

    private suspend fun run() {
        val database = model.database ?: return
        val lastSaveFailed = StoreBanner.SaveFailed in model.banners || model.lastSaveOutcome is SaveOutcome.Failed
        if (!AttachmentCleanupGate.mayRun(!model.isLoading, model.isReadOnly, model.problem != null, recoveredThisSession, lastSaveFailed)) return
        // The live set is this moment's snapshot; anything added later is younger than the grace period or protected by its open editor.
        val live = AttachmentReferences.liveIDs(database)
        lastReport = withContext(Dispatchers.IO) { model.environment.attachments.cleanUpOrphans(live) }
    }
}
