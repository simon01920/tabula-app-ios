package sk.simondev.tabula.reminders

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.schedule.LessonIntervals
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.logic.intents.AlarmSecondaryAction
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.routing.AppNavigation
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.AppModelChange
import sk.simondev.tabula.state.ApplyOrigin
import sk.simondev.tabula.state.ApplyResult
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Why a re-plan was requested (log). */
enum class ReplanReason {
    launch, environment, dataChange, notificationAction, backgroundRefresh, timer, permission,
    /** A widget checkbox or a loud alarm's "Done" completed an item. */
    intentAction,
}

/**
 * Decides WHEN to re-plan, gathers the snapshot from [AppModel], runs [ReminderEngine] (planner → diff → clients) and asks for the next background
 * refresh. It never decides reminder timing itself.
 *
 * Triggers, all coalesced: launch, app in front / zone / locale / clock changes, every accepted data change (1 s debounce), a notification action,
 * the background worker, `SystemEventReceiver`, and a timer at the plan's next re-plan date while the app runs. Editors do nothing: `model.apply(…)`
 * re-plans.
 *
 * Never plans while the store is loading or failed to load: an unreadable store must not wipe every pending reminder. With no database yet
 * (onboarding) it applies an empty plan, which removes only our own requests. Seed runs use in-memory clients, so nothing reaches the system.
 */
class ReminderCoordinator(private val context: Context, private val model: AppModel, private val navigation: AppNavigation) : ReminderDelivery {
    data class PermissionOfferRequest(val requestedAt: Instant, val id: UUID = UUID.randomUUID())

    /** The notification pre-explainer waits to be shown after a save (null = nothing to offer). */
    var permissionOffer by mutableStateOf<PermissionOfferRequest?>(null)
        private set
    /** The last run's result (null before the first run). */
    var lastResult by mutableStateOf<ReminderRunResult?>(null)
        private set

    /** For the developer screen: when and why the last run happened, and the background wake-up it asked for. */
    var lastRun by mutableStateOf("not yet")
        private set
    var lastBackgroundRequest: String? = null
        private set

    private val isLive = model.environment.let { it.seed == null || it.launchOptions.liveReminders }
    private val schedule = (context.applicationContext as TabulaApplication).schedule
    private val silence = (context.applicationContext as TabulaApplication).silence
    val engine = if (isLive) ReminderEngine(
        LiveNotificationCenterClient(context, schedule, ::notificationAuthorization), LiveAlarmClient(schedule, ::alarmAuthorization),
        PreferencesReminderStateStore(context.devicePreferences),
    ) else ReminderEngine(InMemoryNotificationCenterClient(), InMemoryAlarmClient(), InMemoryReminderStateStore())
    private val offerStore: ReminderPermissionOfferStore =
        if (isLive) PreferencesReminderPermissionOfferStore(context.devicePreferences) else InMemoryReminderPermissionOfferStore()

    /** Another feature's wish for an earlier background refresh (the next boundary while a live update runs). */
    var additionalRefreshDate: () -> Instant? = { null }
    /** Runs after a notification's "Mark as Done" was saved and planned: widgets and live updates must not wait for a debounce. */
    var afterCompletion: suspend () -> Unit = {}

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pendingReasons = mutableSetOf<ReplanReason>()
    private var debounceTask: Job? = null
    private var timerTask: Job? = null
    private var isRunning = false
    private var rerunRequested = false
    private var idle = CompletableDeferred<Unit>()
    /** The launch re-plan was requested and no run has covered it yet. */
    private var launchReplanPending = false
    /** A user save happened since the last run started. */
    private var offerArmed = false

    init {
        model.observe { change ->
            when (change) {
                AppModelChange.Loaded -> { launchReplanPending = true; requestReplan(ReplanReason.launch, launchDelay) }
                is AppModelChange.Data -> {
                    if (change.origin == ApplyOrigin.userSave) offerArmed = true
                    requestReplan(ReplanReason.dataChange)
                }
                AppModelChange.Environment -> requestReplan(ReplanReason.environment)
            }
        }
    }

    private fun notificationAuthorization() = ReminderSystemState.notificationAuthorization(context, model)

    /** A loud alarm rings through a notification, so it needs both permissions. */
    private fun alarmAuthorization() =
        if (notificationAuthorization().allowsDelivery) ReminderSystemState.alarmAuthorization(context) else AlarmAuthorization.denied

    /** The app left the screen: a launch re-plan that still waits runs now, before the process can go. */
    fun sceneDidEnterBackground() {
        if (launchReplanPending) scope.launch { replanNow(ReplanReason.launch) }
    }

    // Triggers

    /** Coalesced, debounced re-plan. */
    fun requestReplan(reason: ReplanReason, debounce: kotlin.time.Duration = 1.seconds) {
        pendingReasons += reason
        debounceTask?.cancel()
        debounceTask = scope.launch {
            delay(debounce)
            // Not in this job: a later request cancels the wait, never a run.
            scope.launch { runCoalesced() }
        }
    }

    /** Re-plans now and returns when this and any requested follow-up run finished. */
    suspend fun replanNow(reason: ReplanReason) {
        pendingReasons += reason
        debounceTask?.cancel()
        scope.async { runCoalesced() }.await()
    }

    private suspend fun runCoalesced() {
        if (isRunning) {
            rerunRequested = true
            return idle.await()
        }
        isRunning = true
        try {
            do {
                rerunRequested = false
                runOnce()
            } while (rerunRequested)
        } finally {
            isRunning = false
            idle.complete(Unit)
            idle = CompletableDeferred()
        }
    }

    private suspend fun runOnce() {
        if (model.isLoading) return
        // An unreadable timetable has no known lessons: never silent because of it.
        if (isLive) silence.plan(
            if (model.problem != null) emptyList()
            else LessonIntervals.merged(model.resolvers.values.toList(), DateInterval(model.now, model.now + PhoneSilence.horizon)),
        )
        if (model.problem != null) return
        val reasons = pendingReasons.toSet()
        pendingReasons.clear()
        if (ReplanReason.launch in reasons) launchReplanPending = false
        val offers = offerArmed
        offerArmed = false
        val locale = model.environment.locale()
        val result = engine.run(ReminderRunInput(
            model.database ?: DatabaseMutation.emptyBase, model.resolvers.values.sortedBy { it.timetable.id.uuidString }, model.calendarContext,
            model.renderer, model.now, model.entitlements.isAllowed(ProFeature.loudAlarms),
            renderSignature = ReminderRenderSignature(
                locale.language, locale.toLanguageTag(), model.settings.hourCycle.rawValue, model.calendarContext.timeZone.id,
                AlarmSecondaryAction.policyID,
            ),
        ))
        lastResult = result
        lastRun = "${Instant.now()} · ${reasons.joinToString()}"
        if (isLive) {
            Log.i("Tabula", "re-plan $reasons: ${result.plan.notifications.size} notifications, ${result.plan.alarms.size} alarms, next ${result.replanDate}; " +
                "+${result.report.notificationsAdded} -${result.report.notificationsRemoved} =${result.report.notificationsUnchanged}")
            val earliest = BackgroundRefreshPolicy.earliestBeginDate(result.replanDate, model.now, additionalRefreshDate())
            lastBackgroundRequest = "earliest $earliest"
            context.submitBackgroundRefresh(earliest, ReplanReason.backgroundRefresh in reasons)
        }
        scheduleTimer(result.replanDate)
        if (offers && permissionOffer == null && ReminderPermissionOffer.shouldOffer(
                engine.notifications.settings().authorization, ReminderPermissionOffer.Trigger.userSave, offerStore.isDeclined, result.plannedRequestCount,
            )
        ) permissionOffer = PermissionOfferRequest(Instant.now())
    }

    /** While the app runs, re-plan at the plan's next re-plan date (live clock only). */
    private fun scheduleTimer(at: Instant) {
        timerTask?.cancel()
        val wait = Duration.between(model.now, at).toMillis()
        if (model.isClockFixed || wait <= 0 || wait >= Duration.ofDays(2).toMillis()) return
        timerTask = scope.launch { delay(wait); requestReplan(ReplanReason.timer, 0.seconds) }
    }

    // The in-context offer

    /** The shell put the offer on screen (or dropped it because it could not be shown in time). */
    fun permissionOfferShown() { permissionOffer = null }

    /** The sheet never appeared: offer it again, unless a newer offer is pending or the user declined meanwhile. */
    fun restorePermissionOffer(requestedAt: Instant) {
        if (permissionOffer == null && !offerStore.isDeclined) permissionOffer = PermissionOfferRequest(requestedAt)
    }

    override fun permissionExplainerClosed() {
        val authorization = notificationAuthorization()
        if (ReminderPermissionOffer.recordClose(authorization, offerStore)) permissionOffer = null
        else requestReplan(ReplanReason.permission, 0.seconds)
    }

    // Notification responses

    /**
     * Carries out a notification button. Loads the store first (the tap may have started the process); for Mark as Done saves, then re-plans, before
     * returning: the process may be gone right after.
     */
    suspend fun handle(action: NotificationResponseAction, delivered: DeliveredNotification) {
        model.load()
        when (val command = ReminderResponseInterpreter.command(action, delivered)) {
            is ReminderResponseCommand.MarkDone -> {
                val outcome = model.apply(ReminderResponseInterpreter.mutation(command.source, model.now) ?: return)
                val saved = model.flushForSync()
                when {
                    outcome is ApplyResult.Applied && saved -> engine.removeDelivered(command.source)   // the item's other reminders
                    // Deleted meanwhile: nothing to complete, the re-plan drops it.
                    outcome is ApplyResult.Failed && outcome.error is MutationError.NotFound -> {}
                    // Not saved: say so, or the user believes it is done.
                    else -> engine.notifyMarkDoneFailed(delivered, model.renderer, model.now)
                }
                replanNow(ReplanReason.notificationAction)
                afterCompletion()
            }
            is ReminderResponseCommand.Snooze -> engine.snooze(command.delivered, command.action, model.calendarContext, model.renderer, model.now)
            is ReminderResponseCommand.Open -> navigation.open(command.link)
            ReminderResponseCommand.None -> {}
        }
    }

    // ReminderDelivery: health check

    override val pendingCount: Int get() = if (isLive) schedule.notifications.size else 0
    override val lastPlan get() = engine.state.plan
    override val channelIds = listOf(ReminderNotifications.standardChannel, ReminderNotifications.priorityChannel)
    override val priorityChannelId = ReminderNotifications.priorityChannel
    override suspend fun sendTestNotification() = engine.sendTestNotification(model.renderer, model.now)
    override suspend fun sendTestAlarm() = engine.sendTestAlarm(model.renderer, model.now)

    private companion object {
        /** The launch re-plan misses the first frames; an action or a worker runs it at once. */
        val launchDelay = 1500.milliseconds
    }
}
