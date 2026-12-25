package sk.simondev.tabula.core.presets

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

/**
 * Generates the lesson periods of a regular bell schedule: [count] lessons of [lessonMinutes], starting at [firstStart], separated by
 * breaks. `breakMinutes[i]` is the break after lesson `i + 1`; a shorter list repeats its **last** value, an empty one means no breaks.
 * Breaks are gaps (no break periods are generated). Lessons that would end after 23:59 are dropped.
 */
data class BellScheduleTemplate(val firstStart: LocalTime, val lessonMinutes: Int, val breakMinutes: List<Int>, val count: Int) {
    data class LessonTime(val start: LocalTime, val end: LocalTime)

    /** The break after lesson [lesson] + 1. */
    fun breakAfter(lesson: Int): Int = breakMinutes.getOrNull(lesson) ?: breakMinutes.lastOrNull() ?: 0

    /** Start/end of each generated lesson (truncated before midnight; empty for invalid parameters). */
    fun lessonTimes(): List<LessonTime> {
        if (lessonMinutes < 1 || count < 1 || breakMinutes.any { it < 0 }) return emptyList()
        val result = ArrayList<LessonTime>()
        var start = firstStart
        for (index in 0 until count) {
            val end = start.adding(minutes = lessonMinutes) ?: break
            result += LessonTime(start, end)
            start = end.adding(minutes = breakAfter(index)) ?: break
        }
        return result
    }

    /** The generated lesson periods with fresh IDs (labels null: the UI numbers them). */
    fun makePeriods(ids: IDGenerator): List<Period> = lessonTimes().map { Period(id = ids.next(), start = it.start, end = it.end) }

    companion object {
        /** Typical primary school: 6 × 45 min from 08:00, 20-minute break after the 2nd lesson. */
        val elementary = BellScheduleTemplate(LocalTime.of(8, 0)!!, 45, listOf(10, 20, 10), 6)
        /** Typical secondary school: 8 × 45 min from 08:00, 20-minute break after the 2nd lesson. */
        val secondary = elementary.copy(count = 8)
    }
}
