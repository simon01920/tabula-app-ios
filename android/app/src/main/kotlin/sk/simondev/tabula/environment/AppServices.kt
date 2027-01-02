package sk.simondev.tabula.environment

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import sk.simondev.tabula.attachments.AttachmentCleanupRunner
import sk.simondev.tabula.intents.AppIntentHost
import sk.simondev.tabula.onboarding.SampleContentController
import sk.simondev.tabula.reminders.ReminderCoordinator
import sk.simondev.tabula.reminders.ReplanReason
import sk.simondev.tabula.routing.AppNavigation
import sk.simondev.tabula.schoolsync.SignInPageData
import sk.simondev.tabula.schoolsync.aisSync
import sk.simondev.tabula.schoolsync.bakalariSync
import sk.simondev.tabula.schoolsync.calendarLinkSync
import sk.simondev.tabula.schoolsync.eduPageSync
import sk.simondev.tabula.schoolsync.maisSync
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.sync.CloudSyncController
import sk.simondev.tabula.widgets.LiveActivityController
import sk.simondev.tabula.widgets.WatchSnapshotSender
import sk.simondev.tabula.widgets.WidgetSnapshotWriter

/** The objects that live as long as the process. Created before any activity, receiver or worker runs (`TabulaApplication`). */
class AppServices(context: Context, val environment: AppEnvironment) {
    val model = AppModel(environment)
    val navigation = AppNavigation()
    // Each installs itself on the model with `model.observe { change -> … }`, in this order.
    val reminders = ReminderCoordinator(context, model, navigation)
    val attachments = AttachmentCleanupRunner(model)
    val sampleContent = SampleContentController(model)
    val widgets = WidgetSnapshotWriter(context, model, WatchSnapshotSender(context))
    val liveActivities = LiveActivityController(context, model, widgets.source)
    /** Null in builds without Google Drive sync and in seed runs. */
    val cloudSync = CloudSyncController.install(context, model)
    val calendarLinks = calendarLinkSync(context, model) { liveActivities.isAppActive }
    val edupage = eduPageSync(context, model) { liveActivities.isAppActive }
    val mais = maisSync(context, model) { liveActivities.isAppActive }
    val ais = aisSync(context, model) { liveActivities.isAppActive }
    val bakalari = bakalariSync(context, model) { liveActivities.isAppActive }
    /** What a university's sign-in page leaves on the phone; a process killed inside it is tidied up now. */
    val signInPage = SignInPageData(context).also { it.tidyUp() }
    val intents = AppIntentHost(model, reminders, widgets, liveActivities)

    init {
        reminders.additionalRefreshDate = { liveActivities.backgroundRefreshHint }
        reminders.afterCompletion = { liveActivities.refresh(); widgets.flushAndWait() }
    }

    /** Everything outside the app's screens, planned and drawn anew: the background worker, a reboot, a new clock, zone or language. */
    suspend fun refreshAll(reason: ReplanReason = ReplanReason.environment) {
        model.load()
        model.refreshEnvironment(forceEnvironment = true)
        liveActivities.refresh()   // first: the re-plan asks it for the next wake-up
        reminders.replanNow(reason)
        widgets.flushAndWait()
    }

    /** The app opened, or background work: each school connection that is due (CALENDAR_LINKS §3, SCHOOL_SYNC §5). */
    suspend fun refreshSchools() {
        calendarLinks.refresh(manual = false)
        edupage.refresh(manual = false)
        mais.refresh(manual = false)
        ais.refresh(manual = false)
        bakalari.refresh(manual = false)
    }

    /** The reminders' background wake-up: first they, then the school connections, and what those changed. */
    suspend fun backgroundRefresh() {
        refreshAll(ReplanReason.backgroundRefresh)
        val before = model.database
        refreshSchools()
        // A second wake-up after the one just asked for would stay in the queue, so this one replaces it; that also cancels the running worker.
        if (model.database !== before) withContext(NonCancellable) { refreshAll(ReplanReason.dataChange) }
    }
}

val LocalServices = staticCompositionLocalOf<AppServices> { error("AppServices are missing") }

/** `@Environment(AppModel.self) private var model`. */
val appModel: AppModel @Composable @ReadOnlyComposable get() = LocalServices.current.model
/** `@Environment(AppNavigation.self) private var navigation`. */
val appNavigation: AppNavigation @Composable @ReadOnlyComposable get() = LocalServices.current.navigation
