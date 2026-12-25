package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.DayKey
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.theme.AppSymbol
import kotlin.math.abs
import kotlin.math.ceil

/** What the one badge slot of a grid cell shows. */
sealed class LessonCellBadge(val symbolName: String) {
    /** The lesson does not take place. Outranks everything: it is the state of the whole cell (also dimmed and struck through). */
    data object Cancelled : LessonCellBadge(AppSymbol.cancelled.rawValue)
    /**
     * The student marked this occurrence as missed. Second because a mark exists only on past occurrences, where it is the one fact the
     * student recorded: the exam already took place and open tasks are listed (overdue) in Tasks.
     */
    data object Absent : LessonCellBadge(AppSymbol.absent.rawValue)
    data object Exam : LessonCellBadge(AppSymbol.exam.rawValue)
    /** Open tasks for this occurrence. */
    data class Tasks(val count: Int) : LessonCellBadge(AppSymbol.task.rawValue)
    /** A one-off change (extra lesson, time / room / teacher …), with its symbol. */
    data class Change(val name: String) : LessonCellBadge(name)

    /** True for one-off changes (cancelled, extra, modified): what the symbol legend explains. */
    val isChange: Boolean get() = this is Cancelled || this is Change

    companion object {
        /** The badge of a cell, or null when there is nothing to mark. */
        fun make(status: ResolvedLesson.Status, reasons: List<ModificationReason>, badges: LessonBadges?): LessonCellBadge? = when {
            status == ResolvedLesson.Status.cancelled -> Cancelled
            badges?.isAbsent == true -> Absent
            badges?.hasExam == true -> Exam
            badges != null && badges.openTasks > 0 -> Tasks(badges.openTasks)
            else -> LessonStatusBadgeModel.make(status, reasons)?.let { Change(it.symbolName) }
        }
    }
}

/** "Now" in the timetable views. */
object NowLinePresentation {
    /** True when [lesson] is in progress at [minuteOfDay] on [today] (a cancelled lesson is never "now"). */
    fun isCurrent(lesson: ResolvedLesson, today: LocalDate, minuteOfDay: Int): Boolean =
        lesson.status != ResolvedLesson.Status.cancelled && lesson.date == today &&
            minuteOfDay in lesson.startTime.minuteOfDay until lesson.endTime.minuteOfDay

    /**
     * Hour marks whose gutter label is hidden because the now label at [nowMinute] would overlap it (closer than [clearanceMinutes]).
     * Without a now line every label stays.
     */
    fun hiddenHourMarks(marks: List<Int>, nowMinute: Int?, clearanceMinutes: Int): Set<Int> =
        if (nowMinute == null) emptySet() else marks.filterTo(HashSet()) { abs(it - nowMinute) < clearanceMinutes }

    /** Minutes covered by a label [labelHeight] tall on an axis of [hourHeight] per hour (rounded up). */
    fun clearanceMinutes(labelHeight: Double, hourHeight: Double): Int =
        if (hourHeight <= 0) 0 else ceil(labelHeight / hourHeight * 60).toInt()
}

/**
 * The header of the quick-add sheet. Quick add creates a **weekly** lesson slot, so the header names the repetition ("Every Monday · Week B ·
 * Period 7 (13:40–14:25)"), not one date. Each part is a complete catalog phrase, joined by full-format keys.
 */
object QuickAddScope {
    /** Catalog key of "Every Monday" … "Every Sunday". */
    fun everyWeekdayKey(weekday: Weekday): String = "timetable.quickAdd.every.$weekday"

    /** Every key this type renders. */
    val allCatalogKeys: List<String> = Weekday.entries.map(::everyWeekdayKey) + listOf(
        "timetable.quickAdd.every.numberedDay", "timetable.quickAdd.every.namedDay", "timetable.quickAdd.every.customDay",
        "timetable.quickAdd.slot.period", "timetable.quickAdd.scope.two", "timetable.quickAdd.scope.three",
    )

    /** "Every Monday" / "Every Day 3" for the target's day key. */
    fun every(dayKey: DayKey, userDayLabel: String?, renderer: LocalizedTextRenderer): String = when (dayKey) {
        is DayKey.Weekday -> renderer.string(everyWeekdayKey(dayKey.weekday))
        is DayKey.CycleDay -> when (val label = CycleLabel.day(dayKey, userDayLabel)) {
            is CycleLabel.NamedDay -> renderer.format("timetable.quickAdd.every.namedDay", label.label)
            is CycleLabel.CustomDay -> renderer.format("timetable.quickAdd.every.customDay", label.label)
            else -> renderer.format("timetable.quickAdd.every.numberedDay", dayKey.index)
        }
    }

    /** "Period 7 (13:40–14:25)" for a bell-schedule period, else the time range. */
    fun slot(target: QuickAddTarget, renderer: LocalizedTextRenderer): String {
        val range = renderer.formatter.timeRange(target.start, target.end)
        val number = target.lessonNumber
        return if (number == null || target.periodID == null) range else renderer.format("timetable.quickAdd.slot.period", number, range)
    }

    /** The whole header; without a week cycle the middle part is absent ("Every Monday · Period 7 (13:40–14:25)"). */
    fun text(target: QuickAddTarget, cycleWeek: CycleLabel?, userDayLabel: String?, renderer: LocalizedTextRenderer): String {
        val every = every(target.dayKey, userDayLabel, renderer)
        val slot = slot(target, renderer)
        return if (cycleWeek == null) renderer.format("timetable.quickAdd.scope.two", every, slot)
        else renderer.format("timetable.quickAdd.scope.three", every, cycleWeek.text(renderer), slot)
    }
}

/**
 * Where "Add Lesson" starts the new lesson: the first free period of the preferred day, else the first free period of the week, else the
 * first lesson period of the preferred day. Null when the week has no lesson rows (free-form timetable without lessons): the editor then
 * opens without a prefilled slot.
 */
object AddLessonSlot {
    fun pick(layout: GridLayout, preferredDate: LocalDate, timetable: Timetable): QuickAddTarget? {
        val preferred = layout.columns.firstOrNull { it.date == preferredDate && it.dayKey != null }
            ?: layout.columns.firstOrNull { it.dayKey != null && it.isSchoolDay }
        return layout.emptySlots.sortedWith(compareBy({ it.column != preferred?.index }, { it.column }, { it.row }))
            .firstNotNullOfOrNull { QuickAddTarget.make(layout, it.column, it.row, timetable) }
            ?: preferred?.let { day -> layout.rows.firstOrNull { it.isLessonRow }?.let { QuickAddTarget.make(layout, day.index, it.index, timetable) } }
    }
}

/** The navigation subtitle of the Timetable tab: the shown week's range and, for week cycles, its rotation phrase. */
object TimetableSubtitle {
    val catalogKeys = listOf("timetable.week.range", "timetable.subtitle.withCycle")

    /** "12 Oct – 16 Oct · Odd week" ([first]/[last] already formatted). */
    fun text(first: String, last: String, cycle: CycleLabel?, renderer: LocalizedTextRenderer): String {
        val range = renderer.format("timetable.week.range", first, last)
        return if (cycle == null) range else renderer.format("timetable.subtitle.withCycle", range, cycle.text(renderer))
    }
}
