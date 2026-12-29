package sk.simondev.tabula.logic.reminders

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import java.time.Instant
import java.util.UUID

/** Inputs of one run. */
data class ReminderRunInput(
    val database: TabulaDatabase,
    /** `ScheduleResolver.all(database, context)`. */
    val resolvers: List<ScheduleResolver>,
    val context: CalendarContext,
    /** Renders catalog keys in the app's language. */
    val renderer: LocalizedTextRenderer,
    val now: Instant,
    /** `EntitlementsProvider.isAllowed(loudAlarms)`. */
    val loudAlarmsEntitled: Boolean,
    val horizonDays: Int = 14,
    /**
     * `reserved` is the minimum reserve: the engine raises it to the number of non-planner requests actually pending (snoozes, tests), so they
     * never push planner requests out.
     */
    val budget: NotificationBudget = NotificationBudget.iOSDefault,
    val defaultAlarmSoftLimit: Int = 10,
    /** What the text is rendered with; a change adds every planner notification again. */
    val renderSignature: ReminderRenderSignature? = null,
)

/** Outcome of one run. */
data class ReminderRunResult(
    /** The plan as applied (failed adds left out). */
    val plan: ReminderPlan,
    val report: ReminderApplyReport,
    val alarmAuthorization: AlarmAuthorization,
    /**
     * Planner requests (notifications + loud alarms) in the last computed plan, counted before any add failed. The in-context permission offer
     * uses it: while the permission is "not determined" adds may fail, but the plan still says a reminder would be scheduled.
     */
    val plannedRequestCount: Int = 0,
) {
    /** Gentle in-app notices (saturation, loud alarms that fell back to notifications), in that order. */
    val notices: List<LocalizedText> get() = listOfNotNull(plan.saturationNotice, plan.alarmOverflowNotice)

    /** When to re-plan next: `nextReplanDate`, kept ≥ 1 min away from every fire instant. */
    val replanDate: Instant get() = BackgroundRefreshPolicy.replanDate(plan)
}

/**
 * One re-plan pass: planner input → [ReminderPlanner.plan] → operations against what is really pending → apply through the clients → persist
 * the applied state. Never decides timing itself. Use it from one thread (the main thread); only the planner runs on [planning].
 *
 * Loud-alarm limits: when an alarm is refused because of the system's limit, the engine learns the number of planner alarms that fit
 * ([LearnedAlarmLimit]) and plans once more with that soft limit, so the planner itself demotes the rest to Time Sensitive notifications and
 * reports them in `ReminderPlan.alarmOverflow`. Same for an authorisation lost between the check and the call.
 *
 * The state is saved once per run. The only extra save is the write-ahead of the alarm ledger, when a pass is about to schedule an alarm id the
 * ledger does not hold yet. A run cut short before its final save loses only that run's plan: the next run re-diffs against what is really
 * pending, and the ledger already lists every alarm that may exist.
 */
class ReminderEngine(
    val notifications: NotificationCenterClient,
    val alarms: AlarmClient,
    private val store: ReminderStateStore,
    private val planning: CoroutineDispatcher = Dispatchers.Default,
) {
    /** The persisted state. */
    var state: AppliedReminderState = store.load() ?: AppliedReminderState()
        private set

    /** A run is in progress ([run] coalesces further calls). */
    var isRunning = false
        private set

    /** The newest input that arrived while a run was in progress; run once more after it. */
    private var queuedInput: ReminderRunInput? = null
    /** Completed with the result of the last run; one for all callers that wait. */
    private var waiting: CompletableDeferred<ReminderRunResult>? = null

    /**
     * Re-plans and applies. Safe to call repeatedly: a second run with the same input changes nothing. Never two at once: a call during a run
     * waits, its input (the newest of the waiting ones) runs right after, and every caller returns that last run's result. A started run is
     * finished even when its caller is cancelled.
     */
    suspend fun run(input: ReminderRunInput): ReminderRunResult {
        if (isRunning) {
            queuedInput = input
            return (waiting ?: CompletableDeferred<ReminderRunResult>().also { waiting = it }).await()
        }
        isRunning = true
        return withContext(NonCancellable) {
            try {
                var result = runOnce(input)
                while (true) result = runOnce(queuedInput?.also { queuedInput = null } ?: break)
                waiting?.complete(result)
                result
            } catch (error: Throwable) {
                waiting?.completeExceptionally(error)
                throw error
            } finally {
                queuedInput = null
                waiting = null
                isRunning = false
            }
        }
    }

    private suspend fun runOnce(input: ReminderRunInput): ReminderRunResult {
        state = state.notingDelivered(input.now) // saved with the run
        val authorization = alarms.authorization()
        var canScheduleAlarms = authorization == AlarmAuthorization.authorized && input.loudAlarmsEntitled
        var softLimit = state.learnedAlarmLimit?.softLimit(input.defaultAlarmSoftLimit, input.now) ?: input.defaultAlarmSoftLimit
        val builder = ReminderRequestBuilder(input.renderer)
        val openSources = ReminderApplyOperations.openSources(input.database)
        var report: ReminderApplyReport? = null
        var plannedRequestCount = 0
        lateinit var applied: ReminderPlan
        for (attempt in 1..2) {
            val pending = notifications.pendingRequests()
            val systemAlarms = alarms.scheduledAlarms()
            val budget = input.budget.copy(reserved = maxOf(input.budget.reserved, ReminderApplyOperations.foreignPendingCount(pending)))
            val options = ReminderPlanningOptions(
                input.horizonDays, budget, softLimit, canScheduleAlarms, state.deliveredMoved.orEmpty().keys.map(::ReminderID).toSet(),
            )
            val plan = withContext(planning) {
                ReminderPlanner.plan(ReminderInputBuilder.input(input.database, input.context, input.now, options, input.resolvers))
            }
            plannedRequestCount = plan.notifications.size + plan.alarms.size
            val valuesKnown = input.renderSignature == null || input.renderSignature == state.renderSignature
            val operations = ReminderApplyOperations.compute(
                state.plan, state.activeAlarms, state.alarmLedger, plan, pending, systemAlarms, openSources, input.now, valuesKnown,
            )
            val pass = apply(operations, plan, builder, systemAlarms?.map { it.id })
            if (input.renderSignature != null) state = state.copy(renderSignature = input.renderSignature)
            applied = pass.applied
            val passReport = pass.report.copy(renderSignatureChanged = !valuesKnown)
            report = report?.followedBy(passReport) ?: passReport
            if (passReport.alarmLimitReached) {
                softLimit = applied.alarms.size
                if (attempt == 1) state = state.copy(learnedAlarmLimit = LearnedAlarmLimit(softLimit, input.now))
            } else if (pass.alarmsUnauthorized) {
                canScheduleAlarms = false
            } else {
                break
            }
        }
        state = state.copy(lastReport = report, lastRunAt = input.now)
        store.save(state)
        return ReminderRunResult(applied, report!!, authorization, plannedRequestCount)
    }

    private class Pass(val applied: ReminderPlan, val report: ReminderApplyReport, val alarmsUnauthorized: Boolean)

    private suspend fun apply(
        operations: ReminderApplyOperations, plan: ReminderPlan, builder: ReminderRequestBuilder, systemAlarms: List<UUID>?,
    ): Pass {
        // Notifications: remove first (changed ids are added again under the same id), then add.
        if (operations.removeNotificationIDs.isNotEmpty()) notifications.removePending(operations.removeNotificationIDs)
        val added = HashSet<ReminderID>()
        val notificationFailures = ArrayList<String>()
        for (planned in operations.addNotifications) {
            when (val outcome = notifications.add(builder.request(planned))) {
                NotificationAddOutcome.Added -> added += planned.id
                is NotificationAddOutcome.Failed -> notificationFailures += "${planned.id}: ${outcome.message}"
            }
        }

        // Alarms: ledger first (an alarm must never exist without being in the persisted ledger), then cancel, then schedule in plan order.
        val previousLedger = state.alarmLedger
        state = state.copy(alarmLedger = previousLedger + operations.scheduleAlarms.map { it.alarmID })
        if (state.alarmLedger.size > previousLedger.size) store.save(state)
        for (id in operations.cancelAlarmIDs) alarms.cancel(id)
        val scheduled = HashSet<ReminderID>()
        val alarmFailures = ArrayList<String>()
        var stop: AlarmScheduleOutcome? = null
        for (planned in operations.scheduleAlarms) {
            val outcome = stop ?: alarms.schedule(builder.alarm(planned))
            if (outcome == AlarmScheduleOutcome.Scheduled) scheduled += planned.id else alarmFailures += planned.id.rawValue
            if (outcome == AlarmScheduleOutcome.LimitReached || outcome == AlarmScheduleOutcome.NotAuthorized) stop = outcome
        }

        // The applied subset of the plan. Kept due notifications stay in it, so the next run protects them too (until delivered).
        val keptNotifications = operations.unchangedNotifications.map { it.id } + added
        val keptAlarms = operations.unchangedAlarms.map { it.id } + scheduled
        val applied = plan.copy(
            notifications = operations.dueNotificationsKept + plan.notifications.filter { it.id in keptNotifications },
            alarms = plan.alarms.filter { it.id in keptAlarms },
        )
        // Ledger: what the applied plan holds, plus earlier ledger alarms that still exist and were not cancelled.
        val stillThere = previousLedger.filter { systemAlarms == null || it in systemAlarms } - operations.cancelAlarmIDs.toSet()
        state = state.copy(
            plan = applied, alarmLedger = applied.alarms.map { it.alarmID }.toSet() + stillThere, activeAlarms = operations.lingeringAlarms,
        )
        val report = ReminderApplyReport(
            notificationsAdded = added.size, notificationsRemoved = operations.removeNotificationIDs.size - operations.staleSnoozeIDs.size,
            notificationsUnchanged = operations.unchangedNotifications.size, alarmsScheduled = scheduled.size,
            alarmsCancelled = operations.cancelAlarmIDs.size, alarmsUnchanged = operations.unchangedAlarms.size,
            staleSnoozesRemoved = operations.staleSnoozeIDs.size, notificationFailures = notificationFailures, alarmFailures = alarmFailures,
            alarmLimitReached = stop == AlarmScheduleOutcome.LimitReached, alarmsInProgressKept = operations.alarmsInProgressKept,
        )
        return Pass(applied, report, stop == AlarmScheduleOutcome.NotAuthorized)
    }

    // Categories, snooze, tests

    /** Registers the notification categories (once per launch; titles follow the app language). */
    suspend fun registerCategories(renderer: LocalizedTextRenderer) =
        notifications.registerCategories(ReminderRequestBuilder(renderer).categories())

    /** Adds the snooze for a delivered notification (null for non-snooze actions). */
    suspend fun snooze(
        delivered: DeliveredNotification, action: ReminderAction, context: CalendarContext, renderer: LocalizedTextRenderer, now: Instant,
    ): NotificationAddOutcome? =
        action.snoozeDate(now, context)?.let { notifications.add(ReminderRequestBuilder(renderer).snooze(delivered, it)) }

    /** Tells the user right away that a notification "Mark as Done" could not be saved. */
    suspend fun notifyMarkDoneFailed(delivered: DeliveredNotification, renderer: LocalizedTextRenderer, now: Instant): NotificationAddOutcome =
        notifications.add(ReminderRequestBuilder(renderer).markDoneFailedNotice(delivered, now))

    /** Removes every shown notification of [source] (after Mark as Done). */
    suspend fun removeDelivered(source: ReminderSource) {
        val ids = notifications.deliveredNotifications().filter { it.userInfo[ReminderUserInfo.source] == source.rawValue }.map { it.id }
        if (ids.isNotEmpty()) notifications.removeDelivered(ids)
    }

    /** Schedules the health check's test notification (5 s). */
    suspend fun sendTestNotification(renderer: LocalizedTextRenderer, now: Instant): NotificationAddOutcome =
        notifications.add(ReminderRequestBuilder(renderer).testNotification(now))

    /** Schedules the health check's test alarm (60 s; random id, never cancelled by the diff). */
    suspend fun sendTestAlarm(renderer: LocalizedTextRenderer, now: Instant): AlarmScheduleOutcome =
        alarms.schedule(ReminderRequestBuilder(renderer).testAlarm(now))
}
