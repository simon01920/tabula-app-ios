package sk.simondev.tabula.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.BuildConfig
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.sync.CloudSyncStatus
import sk.simondev.tabula.core.sync.FirstSyncChoice
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.sync.AccessTokens
import sk.simondev.tabula.logic.sync.CloudSyncEngine
import sk.simondev.tabula.logic.sync.CloudSyncHost
import sk.simondev.tabula.logic.sync.GoogleDriveTransport
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.AppModelChange
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ExecutionException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Google Drive sync of the store: runs the [CloudSyncEngine] after launch, after changes and when the app comes to the front, while the
 * switch (`AppSettings.syncEnabled`) is on. The onboarding sample timetable is ordinary data and syncs too. Main thread only.
 *
 * shortcut: no background sync; an edit made just before leaving is written at the next start. Add a WorkManager job when the feature
 * is switched on for users.
 */
class CloudSyncController private constructor(context: Context, private val model: AppModel) : CloudSyncHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val authorization = DriveAuthorization(context)
    // Never part of a device backup: a second phone with the same ledger would take this phone's file for its own.
    private val engine = CloudSyncEngine(this, GoogleDriveTransport(authorization), File(context.noBackupFilesDir, "cloudsync.json"))
    private var pending: Job? = null
    private var running: Job? = null

    /** The status line (Settings › Google Drive Sync). */
    val status: StateFlow<CloudSyncStatus> = engine.status
    val isAwaitingFirstSyncChoice: StateFlow<Boolean> = engine.isAwaitingFirstSyncChoice

    private val isAllowed get() = !model.isLoading && model.problem == null && !model.isReadOnly && model.settings.syncEnabled

    init {
        model.observe { change ->
            if (!isAllowed) { pending?.cancel(); running?.cancel(); engine.stopped() }
            // What sync itself merged needs no new round: the running one writes the rest.
            else if (change != AppModelChange.Data(ApplyOrigin.sync)) schedule(if (change is AppModelChange.Data) 3.seconds else Duration.ZERO)
        }
    }

    /** Debounced. A change never cancels a running sync; the next one waits for it. */
    private fun schedule(after: Duration) {
        pending?.cancel()
        pending = scope.launch {
            delay(after)
            running = scope.launch { if (isAllowed) engine.sync() }
        }
    }

    /** The user's answer to the first-sync question. */
    fun choose(choice: FirstSyncChoice) { scope.launch { engine.choose(choice) } }

    /**
     * Asks Google for access (the switch was turned on, or [status] is `NoAccount`). The result is Google's own account and consent screen
     * to start, null when access is granted already or cannot be asked now. Use `rememberCloudSyncSignIn()`.
     */
    suspend fun signInRequest(): PendingIntent? = withContext(Dispatchers.IO) { runCatching { authorization.authorize().pendingIntent }.getOrNull() }

    /** Google's screen was closed. */
    fun signInFinished(result: Intent?) {
        authorization.finished(result)
        schedule(Duration.ZERO)
    }

    // CloudSyncHost

    override val database: TabulaDatabase? get() = model.database
    override val now: Instant get() = model.now
    override fun merge(mutation: DatabaseMutation): Boolean = model.apply(mutation, ApplyOrigin.sync) is ApplyResult.Applied
    override suspend fun flush(): Boolean = model.flushForSync()
    override fun switchOff() { model.apply(DatabaseMutation.settings { it.copy(syncEnabled = false) }) }

    companion object {
        /** False until a Google OAuth client exists (`docs/GOOGLE_DRIVE_SETUP.md`): the settings then say "Not Available". */
        val isAvailable: Boolean = BuildConfig.GOOGLE_DRIVE_SYNC

        /** Null when sync is not available, and for seed runs (sample data never reaches the cloud). */
        fun install(context: Context, model: AppModel): CloudSyncController? =
            if (isAvailable && model.environment.seed == null) CloudSyncController(context.applicationContext, model) else null
    }
}

/** Access tokens for the app-data folder from Google Play services. Google finds the OAuth client by package name and signing key. */
private class DriveAuthorization(context: Context) : AccessTokens {
    private val client = Identity.getAuthorizationClient(context)
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata"))).build()

    /** Blocks. */
    fun authorize(): AuthorizationResult = Tasks.await(client.authorize(request))

    override fun token(): String? = try {
        authorize().takeIf { !it.hasResolution() }?.accessToken
    } catch (error: ExecutionException) {
        val code = (error.cause as? ApiException)?.statusCode
        if (code == CommonStatusCodes.NETWORK_ERROR || code == CommonStatusCodes.TIMEOUT || code == CommonStatusCodes.INTERNAL_ERROR) throw IOException(error.cause)
        null
    }

    override fun invalidate(token: String) {
        runCatching { Tasks.await(client.clearToken(ClearTokenRequest.builder().setToken(token).build())) }
    }

    fun finished(result: Intent?) {
        runCatching { client.getAuthorizationResultFromIntent(result) }   // refused: the next sync reports "no account"
    }
}
