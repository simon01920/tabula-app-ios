package sk.simondev.tabula.core.schedule

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.Golden.line
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.study.*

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

    private fun grades(id: EntityID<Timetable>, db: TabulaDatabase, today: LocalDate): List<String> = GradePeriod.entries.flatMap { period ->
        val grades = GradeAverage.grades(id, db, period, today)
        val summary = GradeAverage.summary(grades)
        listOf(line("P", period, summary.overallHundredths)) + summary.subjects.map { line("S", it.subjectID, it.averageHundredths, it.count) } +
            grades.map { line("G", it.id) }
    }

    private fun studyPlans(db: TabulaDatabase, resolvers: List<ScheduleResolver>, now: LocalDateTime): List<String> {
        val options = listOf(1, 3, 7, 20).flatMap { count ->
            StudyPlanOptions.minuteChoices.flatMap { minutes ->
                listOf(
                    StudyPlanOptions(count, minutes),
                    StudyPlanOptions(count, minutes, usesAfterSchool = false, usesDaysOff = true, latestEnd = LocalTime.of(17, 30)!!),
                )
            }
        }
        fun spans(spans: List<MinuteSpan>) = spans.map { "${it.start}-${it.end}" }
        return db.exams.filter { !it.isDeleted && it.date > now.date }.flatMap { exam ->
            val days = StudyPlanner.days(exam, db, resolvers, now.date)
            listOf(line("E", exam.id)) + days.map { line("D", it.date, spans(it.lessons), spans(it.busy)) } + options.flatMap { option ->
                val plan = StudyPlanner.plan(exam.topics, option, days, now)
                listOf(line(
                    "O", option.sessionCount, option.minutes, option.usesAfterSchool, option.usesDaysOff, option.latestEnd, plan.capacity,
                    plan.unplacedCount, StudyPlanner.defaultSessionCount(exam.topics, plan.capacity),
                )) + plan.sessions.map { line("S", it.date, it.start, it.end, it.topic, it.taskID(exam.id)) }
            }
        }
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
                "grades" to grades(resolver.timetable.id, db, LocalDate.parse(today)!!),
                "studyPlans" to studyPlans(db, ScheduleResolver.all(db, context), context.local(nowNext.at)),
                "lessonIntervals" to LessonIntervals.merged(
                    ScheduleResolver.all(db, context), DateInterval(nowNext.at, context.startOfDay(start.adding(days = 21))),
                ).map { line("L", it.start, it.end) },
            )
            for ((section, lines) in actual) Golden.assertLines(golden.getValue(section), lines, "$name $section")
        }
    }
}
