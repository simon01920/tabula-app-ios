package sk.simondev.tabula.logic.widgets

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.routing.ItemLinkURL
import sk.simondev.tabula.logic.samples.*
import java.time.Duration
import java.time.Instant

private val bratislava = SampleScenarios.timeZone
private val context = sampleContext
private val today = W.today
private val tomorrow = today.adding(days = 1)
private val renderer = renderer()
private val formatter = renderer.formatter
private val examDay = date("2026-10-22")
private fun at(clock: String, day: LocalDate = today) = instant(day, clock)
private fun dot() = EnglishCatalog.values.getValue("widget.separator")
private val scenes = WidgetGallerySamples.scenes(W.enGB, "en")

class HomeworkWidgetTests {
    private val presenter = HomeworkPresenter(renderer, context)
    private val fixture = W.snapshot().copy(
        tasks = listOf(W.task("noon", today, "12:00"), W.task("evening", today, "16:00"), W.task("anyTime", today), W.task("tomorrow", tomorrow)),
        overdueItems = listOf(W.task("late3", date("2026-10-10")), W.task("late1", date("2026-10-12"))), overdueTaskCount = 2,
    )
    private val order = listOf("late3", "late1", "noon", "evening", "anyTime", "tomorrow")

    private fun list(snapshot: WidgetSnapshot, at: Instant) = (HomeworkPlanner.state(snapshot, at, context) as HomeworkState.Tasks).list
    private fun plan(snapshot: WidgetSnapshot?, now: Instant) = HomeworkPlanner.plan(snapshot, now, bratislava)
    private fun display(snapshot: WidgetSnapshot?, now: Instant) = presenter.display(plan(snapshot, now).entries[0])

    @Test fun overdueFirstOldestFirstThenDueSoonest() {
        val list = list(fixture, at("14:00"))
        list.rows.map { it.task.title } shouldBe order
        list.rows.map { it.isOverdue } shouldBe listOf(true, true, true, false, false, false)
        expect(list.overdueTotal == 3 && list.unlistedOverdue == 0 && list.knownTotal == 6)
    }

    @Test fun aTaskTurnsOverdueOneMinuteAfterItsDueTimeAndAtMidnight() {
        fun overdue(at: Instant) = list(fixture, at).rows.filter { it.isOverdue }.map { it.task.title }
        overdue(at("16:00")) shouldBe order.take(3)
        overdue(at("16:01")) shouldBe order.take(4) // no time: due all day
        list(fixture, at("16:01")).overdueTotal shouldBe 4
        overdue(at("00:01", tomorrow)) shouldBe order.take(5)
    }

    @Test fun unlistedOverdueTasksAreCounted() {
        val base = W.snapshot().copy(tasks = listOf(W.task("open", today)), overdueItems = listOf(W.task("late", date("2026-10-01"))), overdueTaskCount = 5)
        list(base, at("09:00")).let { expect(it.unlistedOverdue == 4 && it.overdueTotal == 5 && it.knownTotal == 6) }
        list(W.snapshot().copy(overdueTaskCount = 2), at("09:00")).let { expect(it.rows.isEmpty() && it.unlistedOverdue == 2 && it.knownTotal == 2) }
    }

    @Test fun entriesFollowMidnightsAndDueTimesWithinTheBudget() {
        val now = at("14:00")
        val plan = plan(fixture, now)
        val dates = plan.entries.map { it.date }
        expect(dates.first() == now && dates == dates.sorted() && dates.size <= WidgetTimelinePlanner.maxEntries)
        expect(at("16:01") in dates && at("12:01") !in dates && at("00:00", tomorrow) in dates)
        expect(plan.reloadDate > now && plan.reloadDate <= now + WidgetTimelinePlanner.maxReloadInterval)
    }

    @Test fun unavailableWithoutASnapshotOrWhenOutdated() {
        val now = at("09:00", today.adding(days = 3))
        for ((snapshot, reason) in listOf(null to NowNextState.Unavailable.noSnapshot, W.snapshot() to NowNextState.Unavailable.outdated)) {
            val plan = plan(snapshot, now)
            plan.entries.map { it.state } shouldBe listOf(HomeworkState.NotAvailable(reason))
            plan.reloadDate shouldBe now + WidgetTimelinePlanner.unavailableRetry
        }
    }

    @Test fun dueTextsAndTheOverdueMark() {
        val friday = date("2026-10-16")
        val snapshot = W.snapshot().copy(
            tasks = listOf(
                W.task("noon", today, "12:00"), W.task("evening", today, "16:00"), W.task("tomorrow", tomorrow, "08:00"), W.task("friday", friday),
                W.task("fridayAt", friday, "08:00"), W.task("far", date("2026-10-20")),
            ),
            overdueItems = listOf(W.task("late", date("2026-10-11"))), overdueTaskCount = 1,
        )
        val lines = display(snapshot, at("14:00")).lines.associateBy { it.title }
        lines.mapValues { it.value.dueText } shouldBe mapOf(
            "late" to "2 days overdue", "noon" to "Overdue", "evening" to "Today, ${formatter.time(time("16:00"))}",
            "tomorrow" to "Tomorrow, ${formatter.time(time("08:00"))}", "friday" to "Fri", "fridayAt" to "Fri, ${formatter.time(time("08:00"))}",
            "far" to formatter.date(date("2026-10-20"), DateStyle.dayMonth),
        )
        lines.filterValues { it.isOverdue }.keys shouldBe setOf("late", "noon")
        // Overdue is a sentence part too (not colour alone).
        for ((title, part) in listOf("late" to "2 days overdue", "noon" to "overdue", "friday" to "due Friday", "friday" to "Mathematics")) {
            expect(part in lines.getValue(title).accessibilityLabel, lines.getValue(title).accessibilityLabel)
        }
    }

    @Test fun countTopTaskAndLinks() {
        val urgent = W.task("urgent", tomorrow, priority = TaskPriority.urgent)
        val shown = display(W.snapshot().copy(tasks = listOf(urgent, W.task("later", today.adding(days = 2)))), at("09:00"))
        expect(shown.kind == HomeworkDisplay.Kind.Tasks && shown.countText == "2 tasks to do" && shown.title == "Tasks")
        expect(shown.lines[0].isHighPriority && "urgent priority" in shown.lines[0].accessibilityLabel)
        shown.link shouldBe ItemLink.Task(EntityID(urgent.id))
        ItemLinkURL.url(shown.link) shouldBe "tabula://open/task/${urgent.id.uuidString}"
        expect("2 tasks to do" in shown.accessibilityLabel && "urgent" in shown.accessibilityLabel)
    }

    @Test fun capacitiesAndTheMoreCount() {
        val many = List(12) { W.task("t$it", today.adding(days = minOf(it + 1, 6))) }
        val shown = display(W.snapshot().copy(tasks = many, overdueItems = listOf(W.task("late", date("2026-10-01"))), overdueTaskCount = 3), at("09:00"))
        fun visible(family: WidgetFamilyKind) = shown.visible(family).let { it.first.size to it.second }
        shown.lines.size shouldBe 13
        visible(WidgetFamilyKind.systemSmall) shouldBe (1 to 14) // 12 more lines + 2 unlisted overdue tasks
        visible(WidgetFamilyKind.systemMedium) shouldBe (3 to 12)
        visible(WidgetFamilyKind.systemLarge) shouldBe (9 to 6)
        expect(presenter.moreText(6) == "+6 more" && shown.lines.first().isOverdue)
        listOf(WidgetFamilyKind.systemSmall, WidgetFamilyKind.systemMedium, WidgetFamilyKind.systemLarge)
            .map { HomeworkDisplay.capacity(it, withCheckbox = true) } shouldBe listOf(1, 2, 7)
    }

    @Test fun emptyAndUnavailableStates() {
        val done = display(W.snapshot(), at("09:00"))
        done.kind shouldBe HomeworkDisplay.Kind.AllDone("All done", "Nothing is due this week.")
        expect(done.link == ItemLink.Today && done.lines.isEmpty() && "All done" in done.accessibilityLabel)
        display(null, at("09:00")).kind shouldBe HomeworkDisplay.Kind.NotAvailable("Open Tabula", "Open the app once to show your timetable here.")
    }

    @Test fun homeworkCountIsTheTrueOpenCount() {
        val snapshot = W.snapshot().copy(tasks = listOf(W.task("a", tomorrow), W.task("b", today.adding(days = 2))), openTaskCount = 14)
        val shown = display(snapshot, at("09:00"))
        expect(shown.countText == "14 tasks to do" && shown.totalCount == 14 && shown.visible(WidgetFamilyKind.systemMedium).second == 12)
        // Only far-away tasks open: no rows, but not "All done".
        val far = display(W.snapshot().copy(openTaskCount = 3), at("09:00"))
        expect(far.kind == HomeworkDisplay.Kind.Tasks && far.lines.isEmpty() && far.countText == "3 tasks to do")
    }

    @Test fun seededSecondaryShowsTheOverdueTaskFirst() {
        val lines = display(scenes[0].snapshot, scenes[0].date).lines
        expect(lines.size == 7 && lines[0].isOverdue && lines[0].title.startsWith("Laboratórny protokol") && lines.drop(1).none { it.isOverdue })
    }

    @Test fun dueTimeBoundaryAcrossTheAutumnDSTChange() {
        val dst = date("2026-10-25") // 25-hour day
        val snapshot = W.snapshot(W.school(date("2026-10-24")), W.school(dst), W.school(date("2026-10-26"))).copy(tasks = listOf(W.task("early", dst, "08:00")))
        val midnight = at("00:00", dst)
        val boundary = at("08:01", dst)
        Duration.between(midnight, boundary) shouldBe Duration.ofMinutes(9 * 60 + 1)
        expect(boundary in plan(snapshot, midnight).entries.map { it.date })
        expect(!list(snapshot, at("08:00", dst)).rows[0].isOverdue && list(snapshot, boundary).rows[0].isOverdue)
    }

    @Test fun plannersFollowTheDeviceZoneForFollowDeviceTimetables() {
        val newYork = CalendarContext(zone("America/New_York"), Weekday.monday)
        val now = newYork.date(today, time("09:00"))
        val base = W.snapshot().copy(tasks = listOf(W.task("due", today, "16:00")), nextExam = W.exam(tomorrow))
        fun dates(follows: Boolean) = HomeworkPlanner.plan(base.copy(followsDeviceTimeZone = follows), now, newYork.timeZone).entries.map { it.date }
        val there = newYork.date(today, time("16:01"))
        expect(there in dates(true) && there !in dates(false) && at("16:01") in dates(false))
        val exam = ExamPlanner.plan(base, newYork.date(tomorrow, time("08:00")), newYork.timeZone).entries[0].state as ExamState.Today
        exam.phase shouldBe ExamState.Phase.BeforeStart(newYork.date(tomorrow, time("10:00")))
    }
}

class ExamWidgetTests {
    private val presenter = ExamPresenter(renderer, context)
    private fun snapshot(vararg exams: WidgetSnapshot.UpcomingExam) = W.snapshot().copy(nextExam = exams.firstOrNull(), exams = exams.toList().ifEmpty { null })
    private fun state(snapshot: WidgetSnapshot, at: Instant) = ExamPlanner.state(snapshot, at, context)
    private fun phase(snapshot: WidgetSnapshot, at: Instant) = (state(snapshot, at) as ExamState.Today).phase
    private fun plan(snapshot: WidgetSnapshot, now: Instant) = ExamPlanner.plan(snapshot, now, bratislava)
    private fun display(snapshot: WidgetSnapshot, now: Instant) = presenter.display(plan(snapshot, now).entries[0])
    private fun info(snapshot: WidgetSnapshot, now: Instant) = (display(snapshot, now).kind as ExamDisplay.Kind.Exam).info
    private val outdated = ExamState.NotAvailable(NowNextState.Unavailable.outdated)

    @Test fun statesAcrossTheExamDay() {
        val snapshot = snapshot(W.exam(examDay)).copy(exams = null) // a file with only `nextExam`
        (state(snapshot, at("09:00")) as ExamState.Upcoming).daysUntil shouldBe 9
        (state(snapshot, at("23:59", date("2026-10-21"))) as ExamState.Upcoming).daysUntil shouldBe 1
        phase(snapshot, at("00:00", examDay)) shouldBe ExamState.Phase.BeforeStart(at("10:00", examDay))
        phase(snapshot, at("10:00", examDay)) shouldBe ExamState.Phase.InProgress(at("10:00", examDay), at("10:45", examDay))
        phase(snapshot, at("10:45", examDay)) shouldBe ExamState.Phase.Finished
        state(snapshot, at("00:00", examDay.adding(days = 1))) shouldBe outdated // the next exam is unknown until the app writes
    }

    @Test fun examsWithoutAnEndOrAStart() {
        val noon = at("12:00", examDay)
        phase(snapshot(W.exam(examDay, end = null)), noon) shouldBe ExamState.Phase.Started(at("10:00", examDay))
        phase(snapshot(W.exam(examDay, start = null, end = null)), noon) shouldBe ExamState.Phase.AllDay
        phase(snapshot(W.exam(examDay, end = "09:00")), noon) shouldBe ExamState.Phase.Started(at("10:00", examDay)) // end before start: ignored
    }

    @Test fun noExamIsEmptyUntilTheSnapshotIsOutdatedAndAFullListThatIsOverToo() {
        state(snapshot(), at("09:00")) shouldBe ExamState.None
        state(snapshot(), at("09:00", today.adding(days = 3))) shouldBe outdated
        val past = W.exam(date("2026-10-10"))
        state(snapshot(*Array(WidgetSnapshotBuilder.maxExams) { past }), at("09:00")) shouldBe outdated
        state(snapshot(past), at("09:00")) shouldBe ExamState.None
    }

    @Test fun entriesIncludeTheStartAndEndOnTheExamDay() {
        val now = at("08:30", examDay)
        plan(snapshot(W.exam(examDay)), now).entries.map { it.date } shouldBe
            listOf(now, at("10:00", examDay), at("10:45", examDay), at("00:00", examDay.adding(days = 1)))
    }

    @Test fun aFarExamStaysWithinTheBudgetAndEndsAtAMidnight() {
        val now = at("09:00")
        val plan = plan(snapshot(W.exam(today.adding(days = 60))), now)
        val last = plan.entries.last().date
        expect(plan.entries.size <= WidgetTimelinePlanner.maxEntries && last == context.startOfDay(context.localDate(last)))
        expect(plan.reloadDate <= now + WidgetTimelinePlanner.maxReloadInterval && plan.entries.all { it.state is ExamState.Upcoming })
    }

    @Test fun twoExamsInADayHandOverAtTheEndAndOverMidnight() {
        val first = W.exam(today, "09:00", "09:45")
        val second = W.exam(today, "11:00", "11:45", room = null)
        val next = W.exam(tomorrow, "08:00", null)
        val snapshot = snapshot(first, second, next)
        expect((state(snapshot, at("09:10")) as ExamState.Today).let { it.exam == first && it.phase is ExamState.Phase.InProgress })
        state(snapshot, at("09:50")) shouldBe ExamState.Today(second, ExamState.Phase.BeforeStart(at("11:00")))
        state(snapshot, at("12:00")) shouldBe ExamState.Upcoming(next, 1)
        state(snapshot, at("00:01", tomorrow)) shouldBe ExamState.Today(next, ExamState.Phase.BeforeStart(at("08:00", tomorrow)))
        val dates = plan(snapshot, at("08:00")).entries.map { it.date }
        expect(dates.containsAll(listOf("09:00", "09:45", "11:00", "11:45").map { at(it) } + at("08:00", tomorrow)))
    }

    @Test fun theCountdownCrossesTheAutumnDSTChangeInRealTime() {
        val dst = date("2026-10-25")
        val snapshot = snapshot(W.exam(dst, "08:00", null)).copy(days = listOf(W.school(date("2026-10-24")), W.school(dst)))
        val timer = info(snapshot, at("00:00", dst)).timer!!
        Duration.between(timer.start, timer.endInclusive) shouldBe Duration.ofHours(9)
    }

    @Test fun countdownEscalatesWithTheDays() {
        val expected = listOf(
            Triple(9, "in 9 days", ExamDisplay.Escalation.later), Triple(7, "in 7 days", ExamDisplay.Escalation.soon),
            Triple(2, "in 2 days", ExamDisplay.Escalation.soon), Triple(1, "Tomorrow", ExamDisplay.Escalation.tomorrow),
        )
        for ((days, text, level) in expected) {
            val info = info(snapshot(W.exam(today.adding(days = days))), at("09:00"))
            expect(info.whenText == text && info.escalation == level && info.circularValue == "$days" && info.timer == null, "$days days: $info")
        }
        val shown = display(snapshot(W.exam(examDay)), at("09:00"))
        val info = (shown.kind as ExamDisplay.Kind.Exam).info
        expect(info.title == "Organic chemistry" && info.subject?.name == "Biology" && info.room == "Lab")
        info.dateText shouldBe formatter.date(examDay, DateStyle.weekdayDayMonth)
        info.timeText shouldBe formatter.timeRange(time("10:00"), time("10:45"))
        // Short date + start time only, never the end time that would be cut.
        info.rectangularLine shouldBe listOf(formatter.date(examDay, DateStyle.weekdayDay), formatter.time(time("10:00")), "Lab").joinToString(dot())
        expect(shown.link == ItemLink.Exam(EntityID(info.id)) && shown.title == "Next exam")
        for (part in listOf("Next exam", "Organic chemistry", "Biology", "in 9 days", "Room Lab")) expect(part in shown.accessibilityLabel, part)
    }

    @Test fun examDayHasALiveCountdownThenProgressThenFinished() {
        val snapshot = snapshot(W.exam(examDay))
        val ten = formatter.time(time("10:00"))
        val before = info(snapshot, at("08:30", examDay))
        expect(before.whenText == "Today, $ten" && before.escalation == ExamDisplay.Escalation.today && before.timerCaption == "Starts in")
        before.timer shouldBe at("08:30", examDay)..at("10:00", examDay)
        // Never seconds before an exam; minutes only with a unit word.
        expect(before.countdown!!.mode == WidgetCountdown.Mode.minutes && before.countdown!!.unitLabel == "until start" && before.circularValue == ten)
        before.whenLine shouldBe "Today, $ten · in 1 h 30 min"
        before.rectangularLine shouldBe "$ten${dot()}Lab"
        before.smallLine shouldBe "${formatter.timeRange(time("10:00"), time("10:45"))}${dot()}Lab"
        expect(dot() == " · " && before.detailLine.startsWith(formatter.date(examDay, DateStyle.weekdayDayMonth) + dot()))
        expect("Today, $ten" in display(snapshot, at("08:30", examDay)).accessibilityLabel)
        info(snapshot, at("09:58", examDay)).countdown!!.let { expect(it.mode == WidgetCountdown.Mode.minutes && it.phrase == "in 2 min") }
        val during = info(snapshot, at("10:20", examDay))
        expect(during.whenText == "In progress" && during.escalation == ExamDisplay.Escalation.inProgress && during.timerCaption == "Time left")
        expect(during.timer == at("10:00", examDay)..at("10:45", examDay) && during.countdown?.phrase == "25 min left")
        expect(during.countdown?.mode == WidgetCountdown.Mode.minutes)
        info(snapshot, at("11:00", examDay)).let { expect(it.whenText == "Finished" && it.escalation == ExamDisplay.Escalation.finished && it.timer == null) }
        val allDay = info(snapshot(W.exam(examDay, null, null)), at("09:00", examDay))
        expect(allDay.whenText == "Today" && allDay.timer == null && allDay.timeText == null && allDay.circularValue == "Today") // a word, never "0"
    }

    @Test fun emptyAndUnavailableStates() {
        val none = display(snapshot(), at("09:00"))
        none.kind shouldBe ExamDisplay.Kind.Empty("No upcoming exams", "Add an exam in the app to see its countdown here.")
        none.link shouldBe ItemLink.Today
        display(snapshot(W.exam(date("2026-10-10"))), at("09:00", today.adding(days = 3))).kind shouldBe
            ExamDisplay.Kind.NotAvailable("Open Tabula", "Open the app to update your timetable.")
    }

    @Test fun galleryScenesShowTheirStates() {
        val (day, empty) = WidgetGallerySamples.extraScenes(W.enGB, "en")
        expect(day.id == "exam-day" && empty.id == "empty")
        val exam = state(day.snapshot, day.date) as ExamState.Today
        expect(exam.exam.title.startsWith("Písomka") && exam.phase == ExamState.Phase.BeforeStart(at("10:00", examDay)))
        state(empty.snapshot, empty.date) shouldBe ExamState.None
        expect((HomeworkPlanner.state(empty.snapshot, empty.date, context) as HomeworkState.Tasks).list.rows.isEmpty())
        (state(scenes[0].snapshot, scenes[0].date) as ExamState.Upcoming).daysUntil shouldBe 9
    }
}

class TodayWidgetTests {
    private val presenter = TodayPresenter(renderer, context)
    private val medium = WidgetFamilyKind.systemMedium
    private val large = WidgetFamilyKind.systemLarge
    private val morning = W.snapshot(
        W.school(
            today, W.lesson("a", today, "08:00", "08:45"), W.lesson("b", today, "08:55", "09:40", W.bio, status = ResolvedLesson.Status.cancelled),
            W.lesson("c", today, "09:50", "10:35", room = "105", status = ResolvedLesson.Status.modified, reasons = listOf(ModificationReason.roomChanged)),
            W.lesson("d", today, "10:45", "11:30", W.bio, room = null),
        ),
        W.school(tomorrow, W.lesson("e", tomorrow, "08:00", "08:45"), W.lesson("f", tomorrow, "08:55", "09:40", W.bio)), W.school(today.adding(days = 2)),
    ).copy(tasks = listOf(W.task("Essay", today, "18:00"), W.task("Worksheet", tomorrow)))

    private fun display(snapshot: WidgetSnapshot, at: Instant) = presenter.display(snapshot, WidgetTimelinePlanner.entry(snapshot, at, context))
    private fun day(display: TodayDisplay) = (display.kind as TodayDisplay.Kind.Lessons).day
    private fun hours(count: Int, first: Int) = Array(count) { W.lesson("l$it", today, "%02d:00".format(first + it), "%02d:45".format(first + it)) }

    @Test fun duringALessonTheCurrentRowIsHighlightedAndCancelledOnesAreMarked() {
        val shown = display(morning, at("10:00"))
        val day = day(shown)
        expect(day.header == "Today" && !day.isTomorrow && shown.link == ItemLink.Today)
        day.rows.map { it.line.id.substringAfter(':').substringBefore(':') } shouldBe listOf("a", "b", "c", "d")
        day.rows.map { it.isCurrent } shouldBe listOf(false, false, true, false)
        day.rows.map { it.isPast } shouldBe listOf(true, true, false, false)
        day.rows.map { it.isCancelled } shouldBe listOf(false, true, false, false)
        expect(day.rows[1].line.badgeText == EnglishCatalog.values["lesson.status.cancelled"] && day.rows[1].badgeSymbolName == "xmark.circle.fill")
        expect(day.rows[2].line.badgeText == EnglishCatalog.values[ModificationReason.roomChanged.l10nKey] && day.rows[2].line.room == "105")
        expect(day.rows[3].line.room == null && day.rows[3].badgeSymbolName == null)
    }

    @Test fun mediumListsTheLessonsFromNowOnLargeTheWholeDay() {
        val shown = display(morning, at("10:00"))
        shown.visibleRows(medium).let { (rows, hidden) -> expect(rows.map { it.line.name } == listOf("Mathematics", "Biology") && hidden == 0) }
        shown.visibleRows(large).let { (rows, hidden) -> expect(rows.size == 4 && hidden == 0) }
        val cancelled = EnglishCatalog.values.getValue("a11y.lesson.cancelled")
        shown.accessibilityLabel(medium).let { expect("Today" in it && "Now" in it && cancelled !in it) } // ended lessons are not listed
        shown.accessibilityLabel(large).let { expect(cancelled in it && "Due today" in it && "Essay" in it) }
    }

    @Test fun mediumShowsFourRowsOrThreeWhenAChangeLineIsShown() {
        val lessons = hours(6, 8)
        fun visible() = display(W.snapshot(W.school(today, *lessons)), at("07:00")).visibleRows(medium).let { it.first.size to it.second }
        visible() shouldBe (4 to 2)
        lessons[1] = lessons[1].copy(status = ResolvedLesson.Status.added)
        visible() shouldBe (3 to 3)
    }

    @Test fun largeDropsEndedLessonsFirstWhenTheDayIsTooLong() {
        val snapshot = W.snapshot(W.school(today, *hours(12, 7)))
        display(snapshot, at("06:00")).visibleRows(large).let { (rows, hidden) -> expect(rows.size == TodayDisplay.largeRowsWithoutTasks && hidden == 3) }
        val (rows, hidden) = display(snapshot, at("14:30")).visibleRows(large)
        expect(rows.size == 9 && hidden == 0 && rows.any { it.isCurrent } && rows.first().line.id.startsWith("lesson:l3:"))
    }

    @Test fun largeListsAtMostThreeDueTasks() {
        val tasks = List(5) { W.task("t$it", today, "%02d:00".format(15 + it % 3)) }
        val day = day(display(W.snapshot(W.school(today, W.lesson("a", today, "08:00", "08:45"))).copy(tasks = tasks), at("08:10")))
        expect(day.dueTasks.size == 3 && day.hiddenDue == 2 && day.dueTitle == "Due today" && day.dueTasks.none { it.isOverdue })
    }

    @Test fun afterSchoolShowsTomorrowUnderATomorrowHeader() {
        val day = day(display(morning, at("17:00")))
        expect(day.header == "Tomorrow" && day.isTomorrow && day.rows.map { it.line.name } == listOf("Mathematics", "Biology"))
        expect(day.rows.none { it.isPast || it.isCurrent } && day.dueTitle == "Due tomorrow" && day.dueTasks.map { it.title } == listOf("Worksheet"))
        day.dateText shouldBe formatter.date(tomorrow, DateStyle.weekdayDayMonth)
        day(display(morning, at("00:00", tomorrow))).let { expect(it.header == "Today" && it.rows.size == 2) }
    }

    @Test fun statusStatesReuseTheNowNextSemantics() {
        val following = W.lesson("m", date("2026-10-19"), "08:00", "08:45")
        val holiday = W.day(today, WidgetSnapshot.Day.Kind.holiday, "Autumn break")
        val shown = display(W.snapshot(holiday, W.school(tomorrow), following = following), at("09:00"))
        val status = shown.kind as TodayDisplay.Kind.Status
        status.status shouldBe NowNextDisplay.Kind.Status("beach.umbrella", "Autumn break", "Holidays")
        expect(status.next?.name == "Mathematics" && status.nextCaption == "Next lesson" && shown.visibleRows(medium).first.isEmpty())
        val over = display(W.snapshot(W.school(today, W.lesson("a", today, "08:00", "08:45")), W.school(tomorrow)), at("17:00"))
        (over.kind as TodayDisplay.Kind.Status).status.title shouldBe "Done for today"
    }

    @Test fun unavailableWithoutASnapshot() {
        val shown = presenter.display(null, WidgetTimelinePlanner.plan(null, at("09:00"), bratislava).entries[0])
        shown.kind shouldBe TodayDisplay.Kind.NotAvailable("Open Tabula", "Open the app once to show your timetable here.")
        expect("Open Tabula" in shown.accessibilityLabel(medium))
    }

    @Test fun seededSecondaryListsTheWholeDay() {
        val day = day(display(scenes[0].snapshot, scenes[0].date))
        expect(day.rows.size >= 5 && day.rows.count { it.isCurrent } == 1)
        day(display(scenes[2].snapshot, scenes[2].date)).header shouldBe "Tomorrow"
    }
}

class WatchPresentationTests {
    private val snapshot = W.snapshot(
        W.school(today, *listOf("a" to 8, "b" to 9, "c" to 10).map { (name, hour) -> W.lesson(name, today, "%02d:00".format(hour), "${hour + 1}:00".padStart(5, '0')) }.toTypedArray()),
        W.school(tomorrow, W.lesson("d", tomorrow, "08:00", "09:00")),
    )
    private fun show(snapshot: WidgetSnapshot?, clock: String, day: LocalDate = today) =
        WatchPresenter.display(snapshot, at(clock, day), bratislava, EnglishCatalog.lookup, sk.simondev.tabula.logic.formatting.IcuTextFormats)

    @Test fun transferRejectsWhatTheWatchCannotRead() {
        val data = WidgetSnapshotStore.encode(snapshot)
        expect(WatchSnapshotTransfer.canSend(data) && WatchSnapshotTransfer.accepted(data) === data)
        expect(!WatchSnapshotTransfer.canSend(ByteArray(WidgetSnapshotBuilder.maxEncodedBytes + 1)))
        val newer = WidgetSnapshotStore.encode(snapshot.copy(version = WidgetSnapshot.currentVersion + 1))
        for (bad in listOf("{".toByteArray(), "text".toByteArray(), null, newer)) WatchSnapshotTransfer.accepted(bad) shouldBe null
    }

    @Test fun receivedSizeIsBoundedByTheFileLimitNotTheSendCap() {
        fun padded(count: Int) = WidgetSnapshotStore.encode(
            W.snapshot(W.school(today, *Array(count) { W.lesson("x".repeat(200) + it, today, "08:00", "09:00") })),
        )
        val over = padded(150) // above 19 000 B, below 512 KB: accepted by design
        expect(over.size > WidgetSnapshotBuilder.maxEncodedBytes && WatchSnapshotTransfer.accepted(over) === over)
        val huge = padded(3_000)
        expect(huge.size > WidgetSnapshotStore.maxFileBytes && WatchSnapshotTransfer.accepted(huge) == null)
    }

    @Test fun noSnapshotFreeTierAndOutdated() {
        val title = EnglishCatalog.values.getValue("watch.open.title")
        show(null, "09:30") shouldBe WatchDisplay.OpenPhone(title, EnglishCatalog.values.getValue("watch.open.noSnapshot"))
        show(snapshot.copy(tier = sk.simondev.tabula.core.entitlements.Tier.free), "09:30") shouldBe WatchDisplay.Pro("Available in Tabula Pro")
        show(snapshot, "09:30", today.adding(days = 2)) shouldBe WatchDisplay.OpenPhone(title, "Open the app to update your timetable.")
    }

    @Test fun duringALessonShowsNowTheRestOfTodayAndTomorrow() {
        fun ids(day: TodayDisplay.Day?) = day?.rows?.map { it.line.id }
        val shown = show(snapshot, "09:30") as WatchDisplay.Content
        (shown.nowNext.kind as NowNextDisplay.Kind.Current).lesson.id shouldBe "lesson:b:2026-10-13"
        expect(shown.nowNext.countdown?.mode == WidgetCountdown.Mode.timer && shown.nowNext.countdown?.unitLabel == "left")
        ids(shown.today) shouldBe listOf("lesson:c:2026-10-13") // past + current dropped
        expect(shown.tomorrow!!.isTomorrow && ids(shown.tomorrow) == listOf("lesson:d:2026-10-14"))
        val after = show(snapshot, "12:30") as WatchDisplay.Content
        expect(after.today == null && after.tomorrow?.rows?.size == 1)
    }
}
