package sk.simondev.tabula.core.reminders

import java.time.Instant
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.trimBlank

data class NotificationBudget(val maxPending: Int = 64, val reserved: Int = 4) {
    val available: Int get() = maxOf(0, maxPending - maxOf(0, reserved))

    companion object {
        /** The limit of iOS, kept on Android so that both apps plan the same reminders. */
        val iOSDefault = NotificationBudget()
    }
}

data class PlannerInput(
    val now: Instant,
    val context: CalendarContext,
    val settings: AppSettings,
    val rules: List<ReminderRule>,
    val tasks: List<TaskItem> = emptyList(),
    val exams: List<Exam> = emptyList(),
    val lessons: List<ResolvedLesson> = emptyList(),
    val packTonight: List<PackTonightDay> = emptyList(),
    val budget: NotificationBudget = NotificationBudget.iOSDefault,
    val alarmSoftLimit: Int = 10,
    val horizonDays: Int = 14,
    val canScheduleAlarms: Boolean = true,
    val dateOnlyAnchorTime: LocalTime = defaultDateOnlyAnchorTime,
    /**
     * Reminders already delivered at the start of a lesson block, before their own time ("Quiet During Lessons"); they are not planned a
     * second time during the block.
     */
    val deliveredEarly: Set<ReminderID> = emptySet(),
) {
    companion object {
        val defaultDateOnlyAnchorTime = LocalTime.of(8, 0)!!
    }
}

data class PackTonightDay(val date: LocalDate, val firstLessonStart: LocalTime, val subjects: List<PackTonightSubject>) {
    val itemCount: Int get() = subjects.sumOf { it.itemCount }

    companion object {
        /** Days with something to bring: subjects in lesson order, each with its number of different items. */
        fun days(from: List<ResolvedLesson>): List<PackTonightDay> =
            from.filter { it.status != ResolvedLesson.Status.cancelled }.groupBy { it.date }.toSortedMap().mapNotNull { (date, lessons) ->
                val ordered = lessons.sortedWith(ScheduleResolver.wallClockOrder)
                val summaries = LinkedHashMap<EntityID<Subject>, SubjectSummary>()
                val items = HashMap<EntityID<Subject>, MutableSet<String>>()
                for (lesson in ordered) {
                    val cleaned = lesson.bringList.map { it.trimBlank() }.filter { it.isNotEmpty() }
                    if (cleaned.isEmpty()) continue
                    summaries.putIfAbsent(lesson.subject.id, lesson.subject)
                    items.getOrPut(lesson.subject.id) { HashSet() } += cleaned
                }
                if (summaries.isEmpty()) return@mapNotNull null
                PackTonightDay(date, ordered[0].startTime, summaries.map { (id, subject) -> PackTonightSubject(subject, items.getValue(id).size) })
            }
    }
}

data class PackTonightSubject(val subject: SubjectSummary, val itemCount: Int)
