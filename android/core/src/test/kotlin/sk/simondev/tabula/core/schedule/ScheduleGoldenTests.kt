package sk.simondev.tabula.core.schedule

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.Golden.line
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.model.ResolvedLesson

class ScheduleGoldenTests {
    private fun lesson(e: ResolvedLesson) = line(
        "L", e.id, e.startTime, e.endTime, e.start, e.end, e.subject.name, e.subject.shortName, e.periodID, e.periodLabel, e.periodNumber,
        e.periodSpan, e.room, e.building, e.teacher, e.lessonType, e.notes, e.bringList, e.status, e.appliedOverrideIDs,
    )

    private fun week(start: LocalDate, resolver: ScheduleResolver): List<String> = (0 until 7).flatMap { offset ->
        val r = resolver.resolution(start.adding(offset))
        val d = r.schedule
        listOf(line(
            "D", d.date, d.dayKey, d.cycleWeek, d.cycleLabel, d.isSchoolDay, d.activeBreakID, d.cancellingOverrideID, d.bellScheduleID,
            d.termID, r.naturalDayKey, r.naturalCycleWeek, r.followDayOverrideID, r.bellScheduleOverrideID,
        )) + d.entries.map(::lesson) +
            d.conflicts.map { line("K", it.kind, it.date, it.occurrenceIDs) } +
            r.changes.map { line("M", it.occurrenceID, it.reasons) } +
            r.warnings.map {
                line(
                    "W", it.kind, it.date, it.occurrenceID, it.lessonID, it.overrideID, it.supersededByID, it.periodID, it.bellScheduleID,
                    it.subjectID,
                )
            }
    }

    private fun grid(g: GridLayout): List<String> {
        val lanes = g.cellLanes
        return listOf(line("G", g.weekStart, g.cycleWeek, g.cycleLabel, g.referenceBellScheduleID)) +
            g.rows.map { line("R", it.index, it.kind, it.periodID, it.label, it.lessonNumber, it.start, it.end) } +
            g.columns.map {
                line(
                    "C", it.index, it.date, it.dayKey, it.cycleWeek, it.cycleLabel, it.isSchoolDay, it.activeBreakID, it.cancellingOverrideID,
                    it.bellScheduleID,
                )
            } +
            g.cells.map {
                line("X", it.column, it.row, it.rowSpan, it.isInConflict, it.entry.id, lanes[it.entry.id]?.lane, lanes[it.entry.id]?.count)
            } +
            g.emptySlots.map { line("E", it.column, it.row) } + g.unplaced.map { line("U", it.id) }
    }

    private fun blocks(t: TimeBlockLayout): List<String> = listOf(line("T", t.startMinute, t.endMinute)) +
        t.columns.map { line("C", it.index, it.date, it.dayKey, it.cycleLabel, it.isSchoolDay, it.activeBreakID) } +
        t.blocks.map {
            line(
                "B", it.column, it.top, it.height, it.lane, it.laneCount, it.isClippedAtStart, it.isClippedAtEnd, it.isInConflict, it.entry.id,
            )
        } +
        t.hourMarks.map { line("H", it.minuteOfDay, it.position) } + t.outOfBounds.map { line("O", it.id) }

    private fun absences(s: AbsenceSummary): List<String> =
        listOf(line("A", s.period.start, s.period.end, s.total, s.untrackedTotal, s.cancelledRecordIDs)) + s.groups.map {
            val state = when (val state = it.state) {
                AbsenceState.NoAllowance -> "noAllowance"
                is AbsenceState.Under -> "under ${state.remaining}"
                AbsenceState.Reached -> "reached"
                is AbsenceState.Exceeded -> "exceeded ${state.by}"
            }
            line("G", it.group.subjectID, it.group.lessonType, it.count, it.allowance, state)
        }

    @Test fun scheduleResultsEqualSwift() {
        for (name in Golden.scenarios) {
            val golden = Golden.sections("$name.results.json")
            val db = Golden.database(name)
            val (_, zone, now, today, firstWeekday) = golden.getValue("scenario")[0].split("|")
            val context = CalendarContext(db.settings, timeZone(zone)!!, Weekday.of(firstWeekday.toInt())!!)
            val resolver = ScheduleResolver.all(db, context)[0]
            val start = context.startOfWeek(LocalDate.parse(today)!!)
            val next = start.adding(7)
            val nowNext = resolver.nowAndNext(Instant.ofEpochMilli(now.toLong()))
            val actual = mapOf(
                "weekCurrent" to week(start, resolver),
                "weekNext" to week(next, resolver),
                "gridCurrent" to grid(GridLayout.week(start, resolver)),
                "gridNextNoBreaks" to grid(GridLayout.week(next, resolver, includeBreakRows = false)),
                "blocksCurrent" to blocks(TimeBlockLayout.week(start, resolver)),
                "blocksNext" to blocks(TimeBlockLayout.week(next, resolver)),
                "templateConflicts" to ConflictDetector.templateConflicts(resolver).map { line("Q", it.dayKey, it.cycleWeek, it.lessonIDs) },
                "nowNext" to listOf(line(
                    "N", nowNext.at, nowNext.state.toString().replaceFirstChar(Char::lowercaseChar), nowNext.current?.id, nowNext.remaining,
                    nowNext.next?.id, nowNext.untilNext,
                )),
                "absences" to absences(AbsenceCounter.summary(resolver.timetable.id, db, LocalDate.parse(today)!!, context)),
            )
            for ((section, lines) in actual) Golden.assertLines(golden.getValue(section), lines, "$name $section")
        }
    }
}
