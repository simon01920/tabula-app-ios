package sk.simondev.tabula.sync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.*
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
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.sync.CloudSyncStatus
import sk.simondev.tabula.core.sync.FirstSyncChoice
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.DeviceIdentity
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
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ExecutionException
import kotlin.time.Duration.Companion.seconds

/**
 * Google Drive sync of the store: runs the [CloudSyncEngine] after launch, after changes and when the app comes to the front, while the
 * switch (`AppSettings.syncEnabled`) is on. The onboarding sample timetable is ordinary data and syncs too. Main thread only.
 *
 * In the background iOS sends what is left and is woken by a silent push when another device wrote. Drive has no push without a server, so
 * [CloudSyncWorker] runs once after the app was left and then every hour, both only with a network.
 */
class CloudSyncController private constructor(private val context: Context, private val model: AppModel) : CloudSyncHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val authorization = DriveAuthorization(context)
    private val transport = if (testServer.isEmpty()) GoogleDriveTransport(authorization) else GoogleDriveTransport(TestTokens, testServer)
    private val engine = CloudSyncEngine(this, transport, ledger(context))
    /** Whether the hourly job is set; null = not known yet. */
    private var isPeriodic: Boolean? = null
    private var pending: Job? = null
    private var running: Job? = null

    /** The status line (Settings › Google Drive Sync). */
    val status: StateFlow<CloudSyncStatus> = engine.status
    val isAwaitingFirstSyncChoice: StateFlow<Boolean> = engine.isAwaitingFirstSyncChoice

    private val isAllowed get() = !model.isLoading && model.problem == null && !model.isReadOnly && model.settings.syncEnabled

    init {
        model.observe { change ->
            if (!model.isLoading && isPeriodic != isAllowed) setPeriodic(isAllowed)
            if (!isAllowed) { pending?.cancel(); running?.cancel(); engine.stopped() }
            // What sync itself merged needs no new round: the running one writes the rest.
            else if (change != AppModelChange.Data(ApplyOrigin.sync)) schedule(if (change is AppModelChange.Data) 3.seconds else kotlin.time.Duration.ZERO)
        }
    }

    /** Debounced. A change never cancels a running sync; the next one waits for it. */
    private fun schedule(after: kotlin.time.Duration) {
        pending?.cancel()
        pending = scope.launch {
            delay(after)
            running = scope.launch { if (isAllowed) engine.sync() }
        }
    }

    private fun setPeriodic(on: Boolean) {
        isPeriodic = on
        val work = WorkManager.getInstance(context)
        if (!on) { work.cancelUniqueWork(hourlyWork); work.cancelUniqueWork(leftWork) }
        else work.enqueueUniquePeriodicWork(
            hourlyWork, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CloudSyncWorker>(Duration.ofHours(1)).setConstraints(online).setInitialDelay(Duration.ofHours(1)).build(),
        )
    }

    /** The app left the screen: what the debounce or a missing network held back is written by a job, also when the process is killed. */
    fun sceneDidEnterBackground() {
        if (isAllowed) WorkManager.getInstance(context).enqueueUniqueWork(
            leftWork, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<CloudSyncWorker>().setConstraints(online).build(),
        )
    }

    /** One sync, awaited ([CloudSyncWorker]). A question for the user waits until the app is opened. */
    suspend fun syncInBackground() {
        model.load()
        // Loading the store started one already.
        running?.takeIf { it.isActive }?.join() ?: if (isAllowed) engine.sync() else Unit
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
        schedule(kotlin.time.Duration.ZERO)
    }

    // CloudSyncHost

    override val database: TabulaDatabase? get() = model.database
    override val now: Instant get() = model.now
    override fun merge(mutation: DatabaseMutation): Boolean = model.apply(mutation, ApplyOrigin.sync) is ApplyResult.Applied
    override suspend fun flush(): Boolean = model.flushForSync()
    override fun switchOff() { model.apply(DatabaseMutation.settings { it.copy(syncEnabled = false) }) }

    companion object {
        /** False until a Google OAuth client exists (`docs/GOOGLE_DRIVE_SETUP.md`): the settings then say "Not Available". */
        val isAvailable: Boolean = BuildConfig.GOOGLE_DRIVE_SYNC || BuildConfig.DRIVE_TEST_SERVER.isNotEmpty()

        /** Debug builds only (`-PdriveTestServer=http://127.0.0.1:8099`): the fake Drive of the tests instead of Google. */
        private const val testServer = BuildConfig.DRIVE_TEST_SERVER
        private const val hourlyWork = "sk.simondev.tabula.sync.hourly"
        private const val leftWork = "sk.simondev.tabula.sync.left"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Which cloud file is this phone's, and what the folder holds. Never part of a device backup ([DeviceIdentity]). */
        fun ledger(context: Context) = File(context.noBackupFilesDir, "cloudsync.json")

        /** Null when sync is not available, and for seed runs (sample data never reaches the cloud). */
        fun install(context: Context, model: AppModel): CloudSyncController? =
            if (isAvailable && model.environment.seed == null) CloudSyncController(context.applicationContext, model) else null
    }
}

/** Syncs without a screen, then brings reminders and widgets up to date with what came in. */
class CloudSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main.immediate) {
        val services = (applicationContext as TabulaApplication).services
        services.cloudSync?.syncInBackground()
        services.refreshAll()
        Result.success()
    }
}

private object TestTokens : AccessTokens {
    override fun token() = "token-1"
    override fun invalidate(token: String) {}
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
