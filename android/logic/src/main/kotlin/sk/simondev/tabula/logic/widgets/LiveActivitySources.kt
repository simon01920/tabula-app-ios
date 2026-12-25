package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.logic.exams.ExamFacts
import sk.simondev.tabula.logic.thenByText
import java.time.Instant
import java.util.UUID

/** One school day with lessons, as instants. */
data class LiveActivityLessonDay(
    val day: LocalDate,
    /** Lessons that take place, by (start, end); never empty. */
    val lessons: List<LiveActivityLesson>,
) {
    val firstStart: Instant get() = lessons.first().start
    val lastEnd: Instant get() = lessons.maxOf { it.end }
}

/** An exam that can get an exam-day live update. */
data class LiveActivityExam(
    val id: UUID, val day: LocalDate, val title: String, val subject: LiveActivitySubject?, val room: String?, val start: Instant,
    /** After [start]. */
    val end: Instant?,
) {
    /** End of the "in progress" phase. */
    val close: Instant get() = end ?: (start + LiveActivityPolicy.examAssumedDuration)
}

/** Everything the live update planner reads from the app's data. */
data class LiveActivitySources(
    val style: LiveActivityStyle,
    /** The calendar context of [style] (day boundaries). */
    val context: CalendarContext,
    /** School days with at least one lesson that takes place, ascending, from today on (covered by the snapshot). */
    val lessonDays: List<LiveActivityLessonDay>,
    /** Exams with a start time from today on, within [LiveActivityPolicy.scheduleHorizonDays], by start. */
    val exams: List<LiveActivityExam>,
) {
    fun lessonDay(day: LocalDate): LiveActivityLessonDay? = lessonDays.firstOrNull { it.day == day }

    companion object {
        /**
         * The sources from the widget snapshot the app built for this data, context and minute (the same days, cancellations, changes and room rule as
         * the Today tab and the widgets). Exams follow the Exams tab; only exams with a start time can count down.
         */
        fun of(snapshot: WidgetSnapshot, database: TabulaDatabase?, now: Instant, context: CalendarContext) = LiveActivitySources(
            LiveActivityStyle(snapshot.localeID, snapshot.languageCode, snapshot.hourCycle, context.timeZone.id), context,
            snapshot.days.mapNotNull { day ->
                val lessons = TimedLessons.active(day, context).take(LiveActivityLimits.maxLessons).map {
                    LiveActivityLesson(
                        LiveActivitySubject(it.lesson.subject), LiveActivityLimits.cut(it.lesson.room, LiveActivityLimits.maxRoomLength), it.start, it.end,
                    )
                }
                if (lessons.isEmpty()) null else LiveActivityLessonDay(day.date, lessons)
            },
            if (database == null) emptyList() else exams(database, context.localDate(now), context),
        )

        private fun exams(database: TabulaDatabase, today: LocalDate, context: CalendarContext): List<LiveActivityExam> {
            val last = today.adding(days = LiveActivityPolicy.scheduleHorizonDays)
            val subjects = database.subjects.filter { !it.isDeleted }.associate { it.id to LiveActivitySubject(SubjectSummary(it)) }
            return database.exams.filter { !it.isDeleted && !it.isCompleted && it.date >= today && it.date <= last }.mapNotNull { exam ->
                val start = context.date(exam.date, exam.start ?: return@mapNotNull null)
                val subject = subjects[exam.subjectID]
                LiveActivityExam(
                    exam.id.uuid, exam.date,
                    LiveActivityLimits.cut(exam.title, LiveActivityLimits.maxTitleLength, LiveActivityLimits.maxTitleBytes) ?: subject?.name.orEmpty(),
                    subject, LiveActivityLimits.cut(ExamFacts.of(exam, ExamFacts.visibility(exam, database)).room, LiveActivityLimits.maxRoomLength),
                    start, exam.end?.let { context.date(exam.date, it) }?.takeIf { it > start },
                )
            }.sortedWith(compareBy<LiveActivityExam> { it.start }.thenByText { it.title }.thenBy { it.id.uuidString })
        }
    }
}
