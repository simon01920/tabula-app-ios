package sk.simondev.tabula.environment

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import sk.simondev.tabula.attachments.AttachmentCleanupRunner
import sk.simondev.tabula.onboarding.SampleContentController
import sk.simondev.tabula.reminders.ReminderCoordinator
import sk.simondev.tabula.routing.AppNavigation
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.sync.CloudSyncController
import sk.simondev.tabula.widgets.WidgetSnapshotWriter

/** The objects that live as long as the process. Created before any activity, receiver or worker runs (`TabulaApplication`). */
class AppServices(context: Context, val environment: AppEnvironment) {
    val model = AppModel(environment)
    val navigation = AppNavigation()
    // Each installs itself on the model with `model.observe { change -> … }`, in this order.
    val reminders = ReminderCoordinator(model, navigation)
    val attachments = AttachmentCleanupRunner(model)
    val sampleContent = SampleContentController(model)
    val widgets = WidgetSnapshotWriter(model)
    /** Null in builds without Google Drive sync and in seed runs. */
    val cloudSync = CloudSyncController.install(context, model)
}

val LocalServices = staticCompositionLocalOf<AppServices> { error("AppServices are missing") }

/** `@Environment(AppModel.self) private var model`. */
val appModel: AppModel @Composable @ReadOnlyComposable get() = LocalServices.current.model
/** `@Environment(AppNavigation.self) private var navigation`. */
val appNavigation: AppNavigation @Composable @ReadOnlyComposable get() = LocalServices.current.navigation
