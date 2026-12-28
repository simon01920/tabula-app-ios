package sk.simondev.tabula.core.reminders

import java.time.Instant
import java.util.UUID
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

data class ReminderPlan(
    val generatedAt: Instant,
    val horizonEnd: Instant,
    val notifications: List<PlannedNotification>,
    val alarms: List<PlannedAlarm>,
    val dropped: List<DroppedReminder>,
    val isSaturated: Boolean,
    val alarmOverflow: List<ReminderID>,
    val nextReplanDate: Instant,
) : JSONEncodable {
    val isAlarmSaturated: Boolean get() = alarmOverflow.isNotEmpty()
    val budgetDroppedCount: Int get() = dropped.count { it.reason == DropReason.budget }
    val saturationNotice: LocalizedText?
        get() = if (isSaturated) LocalizedText(ReminderL10n.noticeSaturated, listOf(LocalizedArgument.Integer(budgetDroppedCount))) else null
    val alarmOverflowNotice: LocalizedText?
        get() = if (isAlarmSaturated) LocalizedText(ReminderL10n.noticeAlarmLimit, listOf(LocalizedArgument.Integer(alarmOverflow.size))) else null

    override fun toJSON() = jsonObject(
        "generatedAt" to generatedAt, "horizonEnd" to horizonEnd, "notifications" to notifications, "alarms" to alarms,
        "dropped" to dropped, "isSaturated" to isSaturated, "alarmOverflow" to alarmOverflow, "nextReplanDate" to nextReplanDate,
    )

    companion object : JSONDecodable<ReminderPlan> {
        override fun fromJSON(json: JSONValue) = ReminderPlan(
            json.need("generatedAt", Decode.instant), json.need("horizonEnd", Decode.instant),
            json.need("notifications", Decode.list(PlannedNotification)), json.need("alarms", Decode.list(PlannedAlarm)),
            json.need("dropped", Decode.list(DroppedReminder)), json.need("isSaturated", Decode.bool),
            json.need("alarmOverflow", Decode.list(ReminderID)), json.need("nextReplanDate", Decode.instant),
        )
    }
}

/** `rem.` and 16 hex digits: a hash of what makes the reminder itself, so an unchanged reminder keeps its ID. */
@JvmInline
value class ReminderID(val rawValue: String) : Comparable<ReminderID>, JSONEncodable {
    override fun compareTo(other: ReminderID): Int = compareScalars(rawValue, other.rawValue)
    override fun toString(): String = rawValue
    override fun toJSON() = JSONValue.Text(rawValue)

    companion object : JSONDecodable<ReminderID> {
        const val prefix = "rem."

        fun isPlannerID(identifier: String): Boolean = identifier.startsWith(prefix) &&
            identifier.length == prefix.length + 16 && identifier.drop(prefix.length).all { it in '0'..'9' || it in 'a'..'f' }

        fun make(key: String) = ReminderID(prefix + StableHash.hex(StableHash.fnv1a64(key)))

        override fun fromJSON(json: JSONValue) = ReminderID(Decode.string.fromJSON(json))
    }
}

sealed interface ReminderSource : JSONEncodable {
    data class Task(val id: EntityID<TaskItem>) : ReminderSource
    data class Exam(val id: EntityID<sk.simondev.tabula.core.model.Exam>) : ReminderSource
    data class Lesson(val occurrenceID: OccurrenceID) : ReminderSource
    data class PackTonight(val date: LocalDate) : ReminderSource

    val rawValue: String
        get() = when (this) {
            is Task -> "task/${id.uuidString}"
            is Exam -> "exam/${id.uuidString}"
            is Lesson -> "lesson/${occurrenceID.rawValue}"
            is PackTonight -> "packTonight/${date.isoString}"
        }

    val isCompletable: Boolean get() = this is Task || this is Exam

    override fun toJSON() = JSONValue.Text(rawValue)

    companion object : JSONDecodable<ReminderSource> {
        fun parse(rawValue: String): ReminderSource? {
            if ('/' !in rawValue) return null
            val value = rawValue.substringAfter('/')
            return when (rawValue.substringBefore('/')) {
                "task" -> EntityID.parse<TaskItem>(value)?.let(::Task)
                "exam" -> EntityID.parse<sk.simondev.tabula.core.model.Exam>(value)?.let(::Exam)
                "lesson" -> if (value.isEmpty()) null else Lesson(OccurrenceID(value))
                "packTonight" -> LocalDate.parse(value)?.let(::PackTonight)
                else -> null
            }
        }

        override fun fromJSON(json: JSONValue): ReminderSource =
            Decode.string.fromJSON(json).let { parse(it) ?: throw DecodingError("Invalid ReminderSource '$it'") }
    }
}

data class ReminderContent(val title: LocalizedText, val subtitle: LocalizedText? = null, val body: LocalizedText) : JSONEncodable {
    override fun toJSON() = jsonObject("title" to title, "subtitle" to subtitle, "body" to body)

    companion object : JSONDecodable<ReminderContent> {
        override fun fromJSON(json: JSONValue) =
            ReminderContent(json.need("title", LocalizedText), json.opt("subtitle", LocalizedText), json.need("body", LocalizedText))
    }
}

enum class TierChangeReason {
    presetRuleAlarm, alarmsDisabled, alarmsUnavailable, followUpNeverAlarm, alarmLimitReached, timeSensitiveDisabled, leadTimeTooLong,
    unknownTier;

    val l10nKey: String get() = "reminder.tierChange.$name"
}

enum class DropReason {
    budget, quietHoursAfterDue, afterDue, duplicate, invalidOffset, unsupportedOffset;

    val l10nKey: String get() = "reminder.dropped.$name"
}

data class DroppedReminder(
    val id: ReminderID,
    val source: ReminderSource,
    val ruleID: EntityID<ReminderRule>?,
    val fireDate: Instant?,
    val isFollowUp: Boolean,
    val reason: DropReason,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "id" to id, "source" to source, "ruleID" to ruleID, "fireDate" to fireDate, "isFollowUp" to isFollowUp, "reason" to reason,
    )

    companion object : JSONDecodable<DroppedReminder> {
        override fun fromJSON(json: JSONValue) = DroppedReminder(
            json.need("id", ReminderID), json.need("source", ReminderSource), json.opt("ruleID", EntityID.json()),
            json.opt("fireDate", Decode.instant), json.need("isFollowUp", Decode.bool), json.need("reason", Decode.enumeration<DropReason>()),
        )
    }
}

enum class ReminderAction(val rawValue: String) {
    markDone("tabula.action.markDone"),
    snoozeOneHour("tabula.action.snoozeOneHour"),
    snoozeTomorrow("tabula.action.snoozeTomorrow");

    val l10nKey: String get() = "reminder.action.$name"

    /** When a snoozed reminder comes back; null for [markDone]. */
    fun snoozeDate(now: Instant, context: CalendarContext, tomorrowAt: LocalTime = defaultSnoozeMorning): Instant? = when (this) {
        markDone -> null
        snoozeOneHour -> now.plusSeconds(3600)
        snoozeTomorrow -> context.date(context.localDate(now).adding(days = 1), tomorrowAt)
    }

    companion object {
        val defaultSnoozeMorning = LocalTime.of(7, 0)!!
    }
}

enum class ReminderCategory(val rawValue: String, val actions: List<ReminderAction>) : JSONEncodable {
    task("tabula.reminder.task", ReminderAction.entries),
    exam("tabula.reminder.exam", ReminderAction.entries),
    lesson("tabula.reminder.lesson", emptyList()),
    packTonight("tabula.reminder.packTonight", listOf(ReminderAction.snoozeOneHour));

    override fun toJSON() = JSONValue.Text(rawValue)

    companion object : JSONDecodable<ReminderCategory> {
        override fun fromJSON(json: JSONValue): ReminderCategory =
            Decode.string.fromJSON(json).let { raw -> entries.firstOrNull { it.rawValue == raw } ?: throw DecodingError("Unknown category '$raw'") }
    }
}

/** A planned reminder with a stable [id], as the diff sees it. */
interface PlannedReminder {
    val id: ReminderID
}

private fun LocalDateTime.json() = jsonObject("date" to date, "time" to time)
private val localDateTime = JSONDecodable { LocalDateTime(it.need("date", LocalDate), it.need("time", LocalTime)) }

data class PlannedNotification(
    override val id: ReminderID,
    val fireDate: Instant,
    val localFireTime: LocalDateTime,
    val requestedTier: DeliveryTier,
    val effectiveTier: DeliveryTier,
    val tierChanges: List<TierChangeReason>,
    val content: ReminderContent,
    val threadID: String,
    val categoryID: ReminderCategory,
    val source: ReminderSource,
    val ruleID: EntityID<ReminderRule>?,
    val isFollowUp: Boolean,
    val movedByQuietHours: Boolean,
    /** The kind of item. Null in a plan saved before it existed. */
    val target: ReminderTarget? = null,
) : PlannedReminder, JSONEncodable {
    override fun toJSON() = jsonObject(
        "id" to id, "fireDate" to fireDate, "localFireTime" to localFireTime.json(), "requestedTier" to requestedTier,
        "effectiveTier" to effectiveTier, "tierChanges" to tierChanges, "content" to content, "threadID" to threadID,
        "categoryID" to categoryID, "source" to source, "ruleID" to ruleID, "isFollowUp" to isFollowUp,
        "movedByQuietHours" to movedByQuietHours, "target" to target,
    )

    companion object : JSONDecodable<PlannedNotification> {
        override fun fromJSON(json: JSONValue) = PlannedNotification(
            json.need("id", ReminderID), json.need("fireDate", Decode.instant), json.need("localFireTime", localDateTime),
            json.need("requestedTier", DeliveryTier), json.need("effectiveTier", DeliveryTier),
            json.need("tierChanges", Decode.list(Decode.enumeration<TierChangeReason>())), json.need("content", ReminderContent),
            json.need("threadID", Decode.string), json.need("categoryID", ReminderCategory), json.need("source", ReminderSource),
            json.opt("ruleID", EntityID.json()), json.need("isFollowUp", Decode.bool), json.need("movedByQuietHours", Decode.bool),
            json.opt("target", ReminderTarget),
        )
    }
}

data class PlannedAlarm(
    override val id: ReminderID,
    val alarmID: UUID,
    val fireDate: Instant,
    val localFireTime: LocalDateTime,
    val content: ReminderContent,
    val source: ReminderSource,
    val ruleID: EntityID<ReminderRule>?,
    val movedByQuietHours: Boolean,
) : PlannedReminder, JSONEncodable {
    override fun toJSON() = jsonObject(
        "id" to id, "alarmID" to alarmID.uuidString, "fireDate" to fireDate, "localFireTime" to localFireTime.json(),
        "content" to content, "source" to source, "ruleID" to ruleID, "movedByQuietHours" to movedByQuietHours,
    )

    companion object : JSONDecodable<PlannedAlarm> {
        override fun fromJSON(json: JSONValue) = PlannedAlarm(
            json.need("id", ReminderID),
            json.need("alarmID", Decode.string).let { parseUUID(it) ?: throw DecodingError("Invalid UUID '$it'") },
            json.need("fireDate", Decode.instant), json.need("localFireTime", localDateTime), json.need("content", ReminderContent),
            json.need("source", ReminderSource), json.opt("ruleID", EntityID.json()), json.need("movedByQuietHours", Decode.bool),
        )
    }
}
