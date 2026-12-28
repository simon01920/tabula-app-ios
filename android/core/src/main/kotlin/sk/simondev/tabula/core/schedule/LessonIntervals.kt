package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.core.model.ResolvedLesson

/** When lessons take place, as instants: "Quiet During Lessons" of the reminder planner and Do Not Disturb. */
object LessonIntervals {
    /**
     * The `[start, end)` intervals of the lessons that are not cancelled, ascending; overlapping and back-to-back lessons are one interval.
     */
    fun merged(lessons: List<ResolvedLesson>): List<DateInterval> {
        val result = ArrayList<DateInterval>()
        for (lesson in lessons.filter { it.status != ResolvedLesson.Status.cancelled && it.end > it.start }.sortedBy { it.start }) {
            val last = result.lastOrNull()
            if (last != null && lesson.start <= last.end) result[result.lastIndex] = last.copy(end = maxOf(last.end, lesson.end))
            else result += DateInterval(lesson.start, lesson.end)
        }
        return result
    }

    /**
     * The merged intervals of every timetable in [resolvers] (`ScheduleResolver.all`: the live ones) that touch [window]. Intervals are whole
     * lessons, not cut at the window's edges.
     */
    fun merged(resolvers: List<ScheduleResolver>, window: DateInterval): List<DateInterval> = merged(resolvers.flatMap { it.occurrences(window) })
}
