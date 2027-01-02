package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.theme.PalettePack

/**
 * Finds the weekly pattern in dated occurrences and writes it as a timetable that resolves to exactly them.
 *
 * The occurrences of one lesson (same subject, type, room, weekday and times) become date ranges. A range may only skip a week when
 * that week's day is in a "No school" break, and a break only covers days without any lesson in the file; so nothing appears that the
 * file does not have, and nothing disappears.
 */
internal object ICSTimetable {
    private data class Slot(
        val weekday: Weekday, val start: LocalTime, val end: LocalTime, val subject: Int, val type: LessonType?, val room: String?,
    )

    private class Run(val slot: Slot, val range: LocalDateRange, val cycleWeek: Int?)
    private class Plan(val rotation: RotationScheme, val runs: List<Run>, val breaks: List<LocalDateRange>) {
        val size get() = runs.size + breaks.size
    }

    /** [occurrences] ascending by date, not empty. */
    fun payload(occurrences: List<ICSOccurrence>, name: String, breakName: String): SharePayloadV1 {
        val colors = PalettePack.classic.colors
        val names = occurrences.map { it.subject }.distinct()
        val subjectIndex = names.withIndex().associate { (index, subject) -> subject to index }
        val subjects = names.mapIndexed { index, subject ->
            val color = colors[index % colors.size]
            ShareSubject(subject, color = color.value, colorName = TextValue.Key(color.nameKey), sortIndex = index)
        }
        val groups = occurrences.groupBy(
            { Slot(it.date.weekday, it.start, it.end, subjectIndex.getValue(it.subject), it.lessonType, it.room) }, { it.date },
        )
        val commonLength = occurrences.groupingBy { it.start.minutes(it.end) }.eachCount().maxWith(compareBy({ it.value }, { -it.key })).key
        val schoolDays = occurrences.mapTo(HashSet()) { it.date }

        var best = plan(groups, schoolDays, RotationScheme.None)
        // Odd/even weeks by the printed ISO number, or strictly every second week (they differ after a 53-week year).
        val first = occurrences[0].date
        val parity = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0)))
        val week = RotationResolver(parity, Weekday.monday).cycleWeek(first)!!
        for (rotation in listOf(parity, RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.ReferenceWeek(first, week))))) {
            val resolver = RotationResolver(rotation, Weekday.monday)
            if (groups.values.none { dates -> dates.size >= 3 && dates.map { resolver.cycleWeek(it) }.toSet().size == 1 }) continue
            val candidate = plan(groups, schoolDays, rotation)
            if (candidate.size < best.size) best = candidate
        }

        val lessons = best.runs.sortedWith(
            compareBy({ it.slot.weekday }, { it.slot.start }, { it.slot.end }, { it.range.start }, { it.slot.subject }),
        ).map { run ->
            ShareLesson(
                run.slot.subject, DayKey.Weekday(run.slot.weekday), run.cycleWeek?.let(::setOf), ShareLessonSlot.Time(run.slot.start, run.slot.end),
                ShareValidity.Range(run.range), room = run.slot.room, lessonType = run.slot.type,
            )
        }
        return SharePayloadV1(
            ShareTimetable(
                name, enabledDays = Weekday.workweek + groups.keys.map { it.weekday }, rotation = best.rotation,
                timeStructure = ShareTimeStructure.FreeForm(commonLength),
                fieldVisibility = setOfNotNull(
                    LessonField.room.takeIf { groups.keys.any { it.room != null } },
                    LessonField.lessonType.takeIf { groups.keys.any { it.type != null } },
                ),
            ),
            subjects, lessons = lessons, breaks = best.breaks.map { ShareBreak(ICSExpansion.clean(breakName), it, BreakKind.noSchool) },
        )
    }

    /** A timetable without lessons: the file has only exam days, or the student kept only exams. */
    fun withoutLessons(name: String, timeStructure: ShareTimeStructure) = SharePayloadV1(ShareTimetable(name, timeStructure = timeStructure))

    /** The same weekday from [from], every week, up to and including [through]. */
    private fun weeks(from: LocalDate, through: LocalDate): Sequence<LocalDate> =
        (0..Math.floorDiv(from.days(to = through), 7)).asSequence().map { from.adding(days = 7 * it) }

    private fun plan(groups: Map<Slot, List<LocalDate>>, schoolDays: Set<LocalDate>, rotation: RotationScheme): Plan {
        val resolver = RotationResolver(rotation, Weekday.monday)

        // Days on which a regular lesson is missing and nothing else takes place.
        val missing = HashSet<LocalDate>()
        for (dates in groups.values) {
            if (dates.size < 3) continue
            val cycleWeeks = dates.map { resolver.cycleWeek(it) }.toSet()
            val expected = weeks(dates.first(), dates.last()).filter { cycleWeeks.size > 1 || resolver.cycleWeek(it) == cycleWeeks.first() }.toList()
            // A few scattered dates are no weekly lesson.
            if (dates.size * 3 > expected.size * 2) expected.filterTo(missing) { it !in schoolDays }
        }
        var breaks = ArrayList<LocalDateRange>()
        for (day in missing.sorted()) {
            val last = breaks.lastOrNull()
            if (last != null && last.end.days(to = day) <= 7 && LocalDateRange(last.end, day).days.none { it in schoolDays }) {
                breaks[breaks.size - 1] = last.copy(end = day)
            } else {
                breaks += LocalDateRange(day)
            }
        }
        breaks = ArrayList(breaks.take(ShareLimits.maxBreaks))
        val free = breaks.flatMapTo(HashSet()) { it.days }

        val runs = ArrayList<Run>()
        for ((slot, dates) in groups) {
            /** The last index of the run from [first]: every week in between has the lesson or is in a break. */
            fun reach(first: Int, week: Int?): Int {
                var last = first
                while (last + 1 < dates.size && (week == null || resolver.cycleWeek(dates[last + 1]) == week) &&
                    weeks(dates[last].adding(days = 7), dates[last + 1].adding(days = -1))
                        .all { it in free || week != null && resolver.cycleWeek(it) != week }
                ) last += 1
                return last
            }
            var first = 0
            while (first < dates.size) {
                val week = resolver.cycleWeek(dates[first])
                val every = reach(first, null)
                val alternating = if (week == null) first else reach(first, week)
                val last = maxOf(every, alternating)
                runs += Run(slot, LocalDateRange(dates[first], dates[last]), if (alternating > every) week else null)
                first = last + 1
            }
        }
        return Plan(rotation, runs, breaks)
    }
}
