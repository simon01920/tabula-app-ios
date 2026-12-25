package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.reminders.*
import java.time.Instant
import java.util.UUID

/**
 * The add/remove/cancel/schedule operations that turn what is pending in the system into a new plan.
 *
 * Notifications (ids = planner [ReminderID]s):
 * - "known" = the last applied plan's notifications that are still pending (delivered or externally removed ones simply count as absent);
 *   with `valuesKnown == false` (render signature changed) nothing counts as known, so every pending planner notification is replaced;
 * - planner ids pending in the system that the new plan no longer has are removed (also after a lost or stale state);
 * - planner ids pending with unknown values that the new plan has are removed and added again, so their text, tier and time are current;
 * - ids that are not planner ids (snoozes, tests, anything foreign) are never touched, except snoozes of a task/exam that is no longer open.
 *
 * Alarms (ids = `PlannedAlarm.alarmID`, deterministic UUIDs):
 * - only alarms in the adapter's ledger (or whose id the new plan derives itself and that are merely scheduled) are ever cancelled; test
 *   alarms have random ids and are never touched;
 * - IN PROGRESS = the client reports it ringing or snoozed, or its applied fire date is at or before `now`. The planner only plans fire dates
 *   after `now`, so such alarms are never in the new plan: they are KEPT, unless their task/exam is no longer open, and remembered in
 *   [lingeringAlarms] until the client stops listing them;
 * - scheduled (future) alarms are diffed like notifications: changed ones are cancelled, then scheduled again with the same id.
 */
data class ReminderApplyOperations(
    /** Pending ids to remove (planner ids + stale snoozes). */
    val removeNotificationIDs: List<String>,
    /** Requests to add, in plan order (ascending fire date). */
    val addNotifications: List<PlannedNotification>,
    /** Planner notifications already pending with identical values. */
    val unchangedNotifications: List<PlannedNotification>,
    /** Snooze ids among [removeNotificationIDs]. */
    val staleSnoozeIDs: List<String>,
    val cancelAlarmIDs: List<UUID>,
    /** Alarms to schedule, in plan order. */
    val scheduleAlarms: List<PlannedAlarm>,
    /** Planner alarms already scheduled with identical values. */
    val unchangedAlarms: List<PlannedAlarm>,
    /** In-progress planner alarms that are kept (not in the new plan, not cancelled), ascending by fire date. */
    val lingeringAlarms: List<PlannedAlarm>,
    /** In-progress alarms kept, including ledger alarms whose values are unknown. */
    val alarmsInProgressKept: Int,
    /** Due planner notifications (fire date ≤ now, still pending) that are kept although the new plan no longer has them. */
    val dueNotificationsKept: List<PlannedNotification>,
) {
    val isEmpty: Boolean
        get() = removeNotificationIDs.isEmpty() && addNotifications.isEmpty() && cancelAlarmIDs.isEmpty() && scheduleAlarms.isEmpty()

    companion object {
        /**
         * Computes the operations.
         *
         * @param lastApplied the persisted plan as applied (null = unknown).
         * @param activeAlarms in-progress alarms remembered from earlier runs.
         * @param alarmLedger alarm ids the adapter scheduled earlier.
         * @param scheduledAlarms the client's alarms, null when unreadable (then the ledger is assumed to be scheduled and "in progress" is
         *   decided by fire date alone).
         * @param openSources `ReminderSource.rawValue`s of open tasks and exams; snoozes and in-progress alarms of other task/exam sources are
         *   stale. Null = keep them all.
         * @param valuesKnown false when the render signature changed: nothing pending counts as up to date.
         */
        fun compute(
            lastApplied: ReminderPlan?, activeAlarms: List<PlannedAlarm> = emptyList(), alarmLedger: Set<UUID>, plan: ReminderPlan,
            pending: List<PendingNotificationInfo>, scheduledAlarms: List<ScheduledAlarmInfo>?, openSources: Set<String>?, now: Instant,
            valuesKnown: Boolean = true,
        ): ReminderApplyOperations {
            fun isClosed(source: String): Boolean =
                openSources != null && source !in openSources && ReminderSource.parse(source)?.isCompletable == true

            // Notifications

            val pendingPlanner = pending.map { it.id }.filter(ReminderID::isPlannerID).map(::ReminderID).toSet()
            val applied = lastApplied?.notifications.orEmpty()
            val known = if (valuesKnown) applied.filter { it.id in pendingPlanner } else emptyList()
            val diff = ReminderDiff.between(known, plan.notifications)
            val addIDs = diff.toAdd.map { it.id }.toSet()
            val unchangedIDs = diff.unchanged.toSet()
            val newIDs = plan.notifications.map { it.id }.toSet()
            val stale = pending.filter { ReminderRequestID.isSnooze(it.id) && it.userInfo[ReminderUserInfo.source]?.let(::isClosed) == true }
                .map { it.id }
            // Due but not yet delivered: the planner drops them because they are not in the future. Removing them would swallow a reminder
            // that is being delivered right now, so they stay unless their task/exam is no longer open.
            val dueKept = applied.filter { it.fireDate <= now && it.id in pendingPlanner && it.id !in newIDs && !isClosed(it.source.rawValue) }
            // Everything of ours that is not up to date goes; what the plan still has is added again.
            val remove = pendingPlanner - unchangedIDs - dueKept.map { it.id }.toSet()

            // Alarms

            val states = (scheduledAlarms ?: alarmLedger.map(::ScheduledAlarmInfo)).distinctBy { it.id }.associate { it.id to it.state }
            fun inProgress(id: UUID, fireDate: Instant?): Boolean =
                (states[id] ?: ScheduledAlarmInfo.State.scheduled) != ScheduledAlarmInfo.State.scheduled || (fireDate != null && fireDate <= now)

            val ours = states.keys.filter { it in alarmLedger }
            val knownAlarms = (lastApplied?.alarms.orEmpty() + activeAlarms).filter { it.alarmID in ours }.distinctBy { it.alarmID }
            val newAlarmIDs = plan.alarms.map { it.alarmID }.toSet()
            val (running, future) = knownAlarms.partition { inProgress(it.alarmID, it.fireDate) && it.alarmID !in newAlarmIDs }
            val (finished, lingering) = running.partition { isClosed(it.source.rawValue) } // its exam/task was completed or deleted
            // Ours but values unknown: kept when in progress (their item is unknown), else cancelled; still planned ones are scheduled again.
            val (unknownRunning, unknownFuture) = (ours - knownAlarms.map { it.alarmID }.toSet()).partition { inProgress(it, null) }

            val comparable = if (valuesKnown) future else emptyList()
            val alarmDiff = ReminderDiff.between(comparable, plan.alarms)
            val unchangedAlarms = plan.alarms.filter { it.id in alarmDiff.unchanged.toSet() }
            val cancel = buildSet {
                addAll(finished.map { it.alarmID })
                addAll(unknownFuture)
                if (!valuesKnown) addAll(future.map { it.alarmID })
                addAll(comparable.filter { it.id in alarmDiff.toRemove.toSet() }.map { it.alarmID })
                // A planned id that already exists but is missing from the ledger (ledger lost): the id is derived from our own reminder key,
                // so it is ours; a merely scheduled one is cancelled before it is scheduled again.
                addAll(states.keys.filter { id -> id in newAlarmIDs && unchangedAlarms.none { it.alarmID == id } && !inProgress(id, null) })
            }
            val scheduleIDs = alarmDiff.toAdd.map { it.id }.toSet()
            return ReminderApplyOperations(
                removeNotificationIDs = (remove.map { it.rawValue } + stale).sorted(),
                addNotifications = plan.notifications.filter { it.id in addIDs },
                unchangedNotifications = plan.notifications.filter { it.id in unchangedIDs },
                staleSnoozeIDs = stale.sorted(),
                cancelAlarmIDs = cancel.sortedBy { it.uuidString },
                scheduleAlarms = plan.alarms.filter { it.id in scheduleIDs },
                unchangedAlarms = unchangedAlarms,
                lingeringAlarms = lingering.sortedWith(compareBy({ it.fireDate }, { it.id })),
                alarmsInProgressKept = lingering.size + unknownRunning.size,
                dueNotificationsKept = dueKept,
            )
        }

        /** Open task/exam sources of [database] (for `openSources`). */
        fun openSources(database: TabulaDatabase): Set<String> =
            database.tasks.filter { !it.isDeleted && !it.isCompleted }.map { ReminderSource.Task(it.id).rawValue }.toSet() +
                database.exams.filter { !it.isDeleted && !it.isCompleted }.map { ReminderSource.Exam(it.id).rawValue }

        /** Non-planner pending requests (snoozes, tests): they share the 64 slots, so the planner's reserve is `max(4, this count)`. */
        fun foreignPendingCount(pending: List<PendingNotificationInfo>): Int = pending.count { !ReminderID.isPlannerID(it.id) }
    }
}
