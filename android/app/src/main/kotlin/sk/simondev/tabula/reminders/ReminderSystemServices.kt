package sk.simondev.tabula.reminders

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.logic.reminders.AppliedReminderState
import sk.simondev.tabula.logic.reminders.BackgroundRefreshPolicy
import sk.simondev.tabula.logic.reminders.ReminderPermissionOfferStore
import sk.simondev.tabula.logic.reminders.ReminderStateStore
import java.time.Duration
import java.time.Instant

/** The background wake-up that keeps the rolling plan full when the app is not opened for days. */
class ReminderRefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main.immediate) {
        (applicationContext as TabulaApplication).services.refreshAll(ReplanReason.backgroundRefresh)
        Result.success()
    }
}

/** Asks for the next wake-up (replaces the pending one). */
fun Context.submitBackgroundRefresh(earliestBeginDate: Instant, fromWorker: Boolean) {
    val request = OneTimeWorkRequestBuilder<ReminderRefreshWorker>()
        .setInitialDelay(Duration.between(Instant.now(), earliestBeginDate).coerceAtLeast(Duration.ZERO)).build()
    // Replacing would cancel the worker that is asking.
    val policy = if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
    WorkManager.getInstance(this).enqueueUniqueWork(BackgroundRefreshPolicy.taskIdentifier, policy, request)
}

class PreferencesReminderStateStore(private val preferences: SharedPreferences) : ReminderStateStore {
    override fun load() = AppliedReminderState.decode(preferences.getString(key, null))
    override fun save(state: AppliedReminderState) = preferences.edit(commit = true) { putString(key, TabulaJSON.encodeToString(state)) }

    private companion object { const val key = "tabula.reminders.state.v1" }
}

class PreferencesReminderPermissionOfferStore(private val preferences: SharedPreferences) : ReminderPermissionOfferStore {
    override val isDeclined get() = preferences.getBoolean(key, false)
    override fun recordDeclined() = preferences.edit { putBoolean(key, true) }

    private companion object { const val key = "tabula.reminders.permissionOfferDeclined.v1" }
}
