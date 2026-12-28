package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.DeliveryTier
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import java.time.Instant
import java.util.UUID

/** `userInfo` keys of every request the app schedules. */
object ReminderUserInfo {
    /** The planner reminder id (`rem.…`), also on snoozes (the reminder that was snoozed). */
    const val reminderID = "tabula.reminderID"
    /** `ReminderSource.rawValue` (`task/<UUID>`, `exam/<UUID>`, `lesson/<id>`, `packTonight/<date>`). */
    const val source = "tabula.source"
    /** `ReminderTarget.rawValue` of the item (`exam`, `homework`, `study`, …); also on snoozes. Absent on tests and notices. */
    const val target = "tabula.target"
    /** `planned`, `snooze`, `test` or `notice`. */
    const val kind = "tabula.kind"
    const val kindPlanned = "planned"
    const val kindSnooze = "snooze"
    const val kindTest = "test"
    /** An immediate notice about an action ("Mark as Done" could not be saved). */
    const val kindNotice = "notice"
}

/**
 * Identifier schemes of requests the adapter adds outside the plan. None of them passes `ReminderID.isPlannerID`, so the plan diff never
 * touches them.
 */
object ReminderRequestID {
    /** `snooze.` + the snoozed planner id. One snooze per reminder: snoozing again replaces the pending one (same id). */
    const val snoozePrefix = "snooze."
    /** Prefix of the health check's test notification. */
    const val testPrefix = "tabula.test."
    /** Prefix of immediate notices: `tabula.notice.markDoneFailed.<source>`, one per item (a repeated failure replaces the earlier one). */
    const val noticePrefix = "tabula.notice."

    /** The snooze id for [reminderID] (a planner id or, when snoozing a snooze, the id it was derived from). */
    fun snooze(reminderID: String): String = snoozePrefix + reminderID.removePrefix(snoozePrefix)

    /** True for ids created by [snooze]. */
    fun isSnooze(id: String): Boolean = id.startsWith(snoozePrefix)
}

/** The text and behaviour of a delivered notification, as the action handler gets it. */
data class DeliveredNotification(
    val requestID: String, val title: String, val subtitle: String?, val body: String, val interruption: NotificationInterruption,
    val threadID: String, val categoryID: String, val userInfo: Map<String, String>,
) {
    constructor(request: NotificationRequestSpec) : this(
        request.id, request.title, request.subtitle, request.body, request.interruption, request.threadID, request.categoryID, request.userInfo,
    )

    /** The source item, if any. */
    val source: ReminderSource? get() = userInfo[ReminderUserInfo.source]?.let(ReminderSource::parse)
}

/**
 * Turns the planner's [PlannedNotification] / [PlannedAlarm] into client specs: renders the catalog keys (one catalog format per line, never
 * concatenated), maps the effective tier to an interruption level and carries the ids the action handler needs in `userInfo`. Also builds
 * snooze and test requests and the category/action set.
 */
class ReminderRequestBuilder(private val renderer: LocalizedTextRenderer) {
    /** Catalog keys owned by the adapter (the planner's own keys are `ReminderL10n.allKeys`). */
    object Keys {
        /** "Snoozed: %@": title of a snoozed loud alarm. */
        const val alarmSnoozedTitle = "alarm.snoozed.title"
        const val testTitle = "reminder.test.title"
        const val testBody = "reminder.test.body"
        const val testAlarmTitle = "reminder.test.alarmTitle"
        /** "Couldn't mark as done" / "Open Tabula to try again." */
        const val markDoneFailedTitle = "reminder.markDoneFailed.title"
        const val markDoneFailedBody = "reminder.markDoneFailed.body"

        val all = listOf(alarmSnoozedTitle, testTitle, testBody, testAlarmTitle, markDoneFailedTitle, markDoneFailedBody)
    }

    /** The request for a planned notification (the planner never hands an alarm tier to notifications). */
    fun request(planned: PlannedNotification) = NotificationRequestSpec(
        id = planned.id.rawValue, title = renderer.string(planned.content.title), subtitle = planned.content.subtitle?.let(renderer::string),
        body = renderer.string(planned.content.body),
        interruption = if (planned.effectiveTier.effective == DeliveryTier.timeSensitive) NotificationInterruption.timeSensitive else NotificationInterruption.active,
        threadID = planned.threadID, categoryID = planned.categoryID.rawValue,
        userInfo = mapOf(
            ReminderUserInfo.reminderID to planned.id.rawValue, ReminderUserInfo.source to planned.source.rawValue,
            ReminderUserInfo.kind to ReminderUserInfo.kindPlanned,
        ) + planned.target?.let { mapOf(ReminderUserInfo.target to it.rawValue) }.orEmpty(),
        fireDate = planned.fireDate,
    )

    /** The spec for a planned loud alarm. */
    fun alarm(planned: PlannedAlarm): AlarmSpec {
        val title = renderer.string(planned.content.title)
        return AlarmSpec(
            planned.alarmID, planned.id.rawValue, planned.fireDate, title, renderer.string(planned.content.body), snoozedTitle(title),
            planned.source.rawValue, alarmSnoozeSeconds,
        )
    }

    /**
     * A one-off copy of [delivered] at [fireDate] with the snooze id. Keeps the text, tier, thread and category (so the snoozed notification
     * offers the same actions again).
     */
    fun snooze(delivered: DeliveredNotification, fireDate: Instant): NotificationRequestSpec {
        val reminderID = delivered.userInfo[ReminderUserInfo.reminderID] ?: delivered.requestID
        return NotificationRequestSpec(
            ReminderRequestID.snooze(reminderID), delivered.title, delivered.subtitle, delivered.body, delivered.interruption, delivered.threadID,
            delivered.categoryID,
            delivered.userInfo + mapOf(ReminderUserInfo.reminderID to reminderID, ReminderUserInfo.kind to ReminderUserInfo.kindSnooze), fireDate,
        )
    }

    /** The health check's test notification, 5 seconds from [now] (Standard tier, no actions). */
    fun testNotification(now: Instant) = NotificationRequestSpec(
        ReminderRequestID.testPrefix + "notification", renderer.string(Keys.testTitle), null, renderer.string(Keys.testBody),
        NotificationInterruption.active, "tabula.test", "", mapOf(ReminderUserInfo.kind to ReminderUserInfo.kindTest), now.plusSeconds(5),
    )

    /**
     * Told right away when a notification's "Mark as Done" could not be saved, so the user does not believe the item is done. Subtitle = the
     * original notification's title, so the user sees which item; no actions; a tap opens the item like the original (same `source`), and a
     * later successful Mark done removes it with the item's other notifications.
     */
    fun markDoneFailedNotice(delivered: DeliveredNotification, now: Instant): NotificationRequestSpec {
        val source = delivered.userInfo[ReminderUserInfo.source]
        val kind = mapOf(ReminderUserInfo.kind to ReminderUserInfo.kindNotice)
        return NotificationRequestSpec(
            ReminderRequestID.noticePrefix + "markDoneFailed." + (source ?: "unknown"), renderer.string(Keys.markDoneFailedTitle),
            delivered.title.ifEmpty { null }, renderer.string(Keys.markDoneFailedBody), NotificationInterruption.active, delivered.threadID, "",
            if (source == null) kind else kind + (ReminderUserInfo.source to source), now.plusSeconds(1),
        )
    }

    /** The health check's test alarm, 60 seconds from [now]. Random id: it is never in the ledger, so the plan diff never cancels it. */
    fun testAlarm(now: Instant): AlarmSpec {
        val title = renderer.string(Keys.testAlarmTitle)
        return AlarmSpec(
            UUID.randomUUID(), ReminderRequestID.testPrefix + "alarm", now.plusSeconds(60), title, null, snoozedTitle(title), "", alarmSnoozeSeconds,
        )
    }

    /** The categories to register, with localised action titles. */
    fun categories(): List<NotificationCategorySpec> = ReminderCategory.entries.map { category ->
        NotificationCategorySpec(
            category.rawValue, category.actions.map { NotificationActionSpec(it.rawValue, renderer.string(it.l10nKey), symbolName(it)) },
        )
    }

    private fun snoozedTitle(title: String) = renderer.format(Keys.alarmSnoozedTitle, title)

    companion object {
        /** Snooze length of loud alarms: 9 minutes, as in iOS. */
        const val alarmSnoozeSeconds = 9 * 60L

        fun symbolName(action: ReminderAction): String = when (action) {
            ReminderAction.markDone -> "checkmark.circle"
            ReminderAction.snoozeOneHour -> "clock.arrow.circlepath"
            ReminderAction.snoozeTomorrow -> "sunrise"
        }
    }
}
