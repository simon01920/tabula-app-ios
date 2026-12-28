package sk.simondev.tabula.core.reminders

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.support.trimBlank

object ReminderL10n {
    // Titles. Arg 1: user text.
    const val taskTitle = "reminder.task.title"
    const val examTitle = "reminder.exam.title"
    const val lessonTitle = "reminder.lesson.title"
    const val followUpTitle = "reminder.followUp.title"
    const val packTonightTitle = "reminder.packTonight.title"
    const val room = "reminder.room"

    val taskBodies = listOf("dueToday", "dueTodayAt", "dueTomorrow", "dueTomorrowAt", "dueInDays", "dueInDaysAt").map { "reminder.task.$it" }
    /** Revision sessions: `today` (start, end), `tomorrow` (start, end), `inDays` (date, start, end). */
    val studyBodies = listOf("today", "tomorrow", "inDays").map { "reminder.study.$it" }
    val examBodies = listOf("today", "todayAt", "tomorrow", "tomorrowAt", "inDays", "inDaysAt").map { "reminder.exam.$it" }
    val lessonBodies = listOf("todayAt", "tomorrowAt", "inDaysAt").map { "reminder.lesson.$it" }
    val packTonightBodies = listOf("today", "tomorrow", "inDays").map { "reminder.packTonight.$it" }

    const val noticeSaturated = "reminder.notice.saturated"
    const val noticeAlarmLimit = "reminder.notice.alarmLimit"

    val allKeys: List<String>
        get() = listOf(taskTitle, examTitle, lessonTitle, followUpTitle, packTonightTitle, room) +
            taskBodies + studyBodies + examBodies + lessonBodies + packTonightBodies + listOf(noticeSaturated, noticeAlarmLimit) +
            TierChangeReason.entries.map { it.l10nKey } + DropReason.entries.map { it.l10nKey } + ReminderAction.entries.map { it.l10nKey }
}

/** The texts of reminders, relative to the day they fire. */
internal object ReminderContentBuilder {
    /** [start] is set for a revision session, which runs from [start] to [time]. */
    fun task(title: String, due: LocalDate, time: LocalTime?, fire: LocalDate, isFollowUp: Boolean, start: LocalTime? = null) = ReminderContent(
        title(if (isFollowUp) ReminderL10n.followUpTitle else ReminderL10n.taskTitle, title),
        body = if (start != null && time != null) studyBody(due, start, time, fire)
        else datedBody("reminder.task.", listOf("dueToday", "dueTomorrow", "dueInDays"), due, time, fire),
    )

    fun exam(title: String, date: LocalDate, start: LocalTime?, room: String?, fire: LocalDate, isFollowUp: Boolean) = ReminderContent(
        title(if (isFollowUp) ReminderL10n.followUpTitle else ReminderL10n.examTitle, title), roomText(room),
        datedBody("reminder.exam.", listOf("today", "tomorrow", "inDays"), date, start, fire),
    )

    fun lesson(lesson: ResolvedLesson, fire: LocalDate) = ReminderContent(
        title(ReminderL10n.lessonTitle, lesson.subject.name), roomText(lesson.room),
        datedBody("reminder.lesson.", listOf("today", "tomorrow", "inDays"), lesson.date, lesson.startTime, fire),
    )

    fun packTonight(day: PackTonightDay, fire: LocalDate): ReminderContent {
        // At most one count per key (one plural axis): the item count. The day distance is shown as a date.
        val args = listOf(LocalizedArgument.Integer(day.itemCount), LocalizedArgument.Text(day.subjects.firstOrNull()?.subject?.name.orEmpty()))
        val days = fire.days(day.date)
        val body = when {
            days <= 0 -> LocalizedText("reminder.packTonight.today", args)
            days == 1 -> LocalizedText("reminder.packTonight.tomorrow", args)
            else -> LocalizedText("reminder.packTonight.inDays", args + LocalizedArgument.Date(day.date))
        }
        return ReminderContent(LocalizedText(ReminderL10n.packTonightTitle), body = body)
    }

    private fun studyBody(date: LocalDate, start: LocalTime, end: LocalTime, fire: LocalDate): LocalizedText {
        val times = listOf(LocalizedArgument.Time(start), LocalizedArgument.Time(end))
        val days = fire.days(date)
        return when {
            days <= 0 -> LocalizedText("reminder.study.today", times)
            days == 1 -> LocalizedText("reminder.study.tomorrow", times)
            else -> LocalizedText("reminder.study.inDays", listOf(LocalizedArgument.Date(date)) + times)
        }
    }

    private fun title(key: String, text: String) = LocalizedText(key, listOf(LocalizedArgument.Text(text)))

    private fun roomText(room: String?): LocalizedText? =
        room?.trimBlank()?.ifEmpty { null }?.let { title(ReminderL10n.room, it) }

    /** [names]: today, tomorrow, in days. */
    private fun datedBody(prefix: String, names: List<String>, date: LocalDate, time: LocalTime?, fire: LocalDate): LocalizedText {
        val suffix = if (time == null) "" else "At"
        val timeArgs = listOfNotNull(time?.let(LocalizedArgument::Time))
        val days = fire.days(date)
        return when {
            days <= 0 -> LocalizedText(prefix + names[0] + suffix, timeArgs)
            days == 1 -> LocalizedText(prefix + names[1] + suffix, timeArgs)
            else -> LocalizedText(prefix + names[2] + suffix, listOf(LocalizedArgument.Integer(days), LocalizedArgument.Date(date)) + timeArgs)
        }
    }
}
