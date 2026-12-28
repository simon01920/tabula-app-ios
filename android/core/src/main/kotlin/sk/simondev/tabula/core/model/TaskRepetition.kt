package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

// Deterministic repetition of tasks (DOMAIN_MODEL §3.9). Normative and shared with iOS: changing a date rule or the ID
// derivation changes which task two devices create.

/**
 * The due date of the repetition that follows an occurrence due on [after], or null when the series ends or cannot continue.
 * Depends only on the date and the rule, never on when the task was completed.
 *
 * - `daily`: [after] + interval days.
 * - `weekly`: the repeat days are `weekdays`, or the date's weekday when empty. Weeks run Monday–Sunday whatever the user's week
 *   start. The next date is the first repeat day later in the week; otherwise the first one of the week `interval` weeks later.
 * - `monthly`: the same day of the month, `interval` months later; months without that day are **skipped** (31 Jan → 31 Mar), so
 *   a series never drifts. At most 400 steps are tried (covers 29 Feb with any interval).
 * - null when the frequency is unknown, `interval < 1`, the result is after `until` (inclusive) or leaves years 1…9999.
 */
fun RepeatRule.nextDate(after: LocalDate): LocalDate? {
    if (interval < 1) return null
    val next = when (frequency) {
        RepeatFrequency.daily -> after.addingIfValid(interval)
        RepeatFrequency.weekly -> nextWeekly(after)
        RepeatFrequency.monthly -> nextMonthly(after)
        else -> null
    }
    return next?.takeIf { until == null || it <= until }
}

private fun RepeatRule.nextWeekly(date: LocalDate): LocalDate? {
    val days = weekdays.ifEmpty { setOf(date.weekday) }.sorted()
    val monday = date.adding(-date.weekday.ordinal)
    days.firstOrNull { it > date.weekday }?.let { return monday.addingIfValid(it.ordinal) }
    return LocalDate.ofDays(monday.daysSinceEpoch + interval * 7L)?.addingIfValid(days.first().ordinal)
}

private fun RepeatRule.nextMonthly(date: LocalDate): LocalDate? {
    val start = date.year * 12L + (date.month - 1)
    for (step in 1..400) {
        val index = start + interval.toLong() * step
        if (index / 12 > LocalDate.validYears.last) return null
        LocalDate.of((index / 12).toInt(), (index % 12).toInt() + 1, date.day)?.let { return it }
    }
    return null
}

/**
 * The ID of the task that [nextOccurrence] creates from the task [after]. Derived from the predecessor alone, so two devices
 * that complete the same occurrence concurrently, or one that completes, reopens and completes it again, create the **same**
 * next task.
 */
fun TaskItem.Companion.nextOccurrenceID(after: EntityID<TaskItem>): EntityID<TaskItem> =
    EntityID(DerivedUUID.make("tabula.task.next.v1|" + after.uuidString))

/**
 * The next task of a repeating series, created when this one is completed, or null when there is none.
 *
 * Copied: title, kind, subject, timetable, priority, notes, rule, reminder override, live subtasks (reopened, derived IDs).
 * Reset: `completedAt`, `linkedLesson` (it named one occurrence), `attachments` (files belong to the completed occurrence).
 *
 * The caller inserts the result **only if no task with that ID exists yet, live or tombstoned**: a tombstone means the user
 * deleted that next occurrence.
 */
fun TaskItem.nextOccurrence(createdAt: HLCTimestamp): TaskItem? {
    val nextDate = repeatRule?.nextDate(due?.date ?: return null) ?: return null
    val nextID = TaskItem.nextOccurrenceID(id)
    val meta = EntityMeta.created(at = createdAt)
    return TaskItem(
        id = nextID, meta = meta, title = title, kind = kind, subjectID = subjectID, timetableID = timetableID,
        due = due.time?.let { TaskDue.DateTime(nextDate, it) } ?: TaskDue.Date(nextDate),
        priority = priority, notes = notes, repeatRule = repeatRule,
        subtasks = subtasks.filter { !it.meta.isDeleted }.map {
            Subtask(
                EntityID(DerivedUUID.make("tabula.subtask.next.v1|${nextID.uuidString}|${it.id.uuidString}")),
                meta, it.title, completedAt = null, sortIndex = it.sortIndex,
            )
        },
        reminderOverride = reminderOverride, examID = examID,
        durationMinutes = durationMinutes,
    )
}

/** Name-based UUIDs: the first 16 bytes of SHA-256(UTF-8 name) with the RFC 9562 version-8 and variant bits. */
internal object DerivedUUID {
    fun make(name: String): UUID {
        val bytes = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(name.toByteArray()))
        val high = bytes.getLong() and 0xF000L.inv() or 0x8000L
        val low = bytes.getLong() and (0b11L shl 62).inv() or (0b10L shl 62)
        return UUID(high, low)
    }
}
