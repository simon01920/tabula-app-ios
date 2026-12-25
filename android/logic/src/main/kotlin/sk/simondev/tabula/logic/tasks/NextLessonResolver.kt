package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import java.time.Instant

/**
 * The occurrence a task is due at. The task's `due` becomes the lesson's DATE (no time) and `linkedLesson` records the occurrence: reminders
 * then use the rule times (typically the evening before) instead of the lesson's start time.
 */
data class NextLesson(
    val date: LocalDate,
    /** Null when only the stored link is known (editing an existing task). */
    val startTime: LocalTime?,
    /** The recurring lesson; null for a one-off lesson added by a day change (it cannot be linked). */
    val lessonID: EntityID<Lesson>?,
) {
    /** The stored link for the task (null for one-off lessons). */
    val link: LessonLink? get() = lessonID?.let { LessonLink(it, date) }

    /** The due value: the lesson's date. */
    val due: TaskDue get() = TaskDue.Date(date)
}

/** Finds the next lesson of a subject; substitutions, cancelled lessons, breaks and rotation weeks are honoured. */
object NextLessonResolver {
    /** How many days ahead are searched. */
    const val horizonDays = 120

    /** The first non-cancelled occurrence of [subjectID] that starts after [now], or null within the horizon. */
    fun find(subjectID: EntityID<Subject>, resolver: ScheduleResolver, now: Instant): NextLesson? {
        val first = resolver.context.localDate(now)
        return (0..horizonDays).asSequence().flatMap { resolver.day(first.adding(days = it)).entries }
            .firstOrNull { it.status != ResolvedLesson.Status.cancelled && it.subject.id == subjectID && it.start > now }
            ?.let { NextLesson(it.date, it.startTime, (it.source as? ResolvedLesson.Source.Lesson)?.id) }
    }

    /** The stored link as a [NextLesson] (for editing a task that already has one). */
    fun stored(link: LessonLink) = NextLesson(link.date, null, link.lessonID)
}
