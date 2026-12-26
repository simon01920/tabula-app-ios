package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.logic.reminders.ReminderFixture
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
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.formatting.CatalogFormat
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.IcuTextFormats
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.routing.ItemLinkURL
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.logic.components.TodayState
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.abs

private val bratislava = SampleScenarios.timeZone
private val newYork = CalendarContext(zone("America/New_York"), Weekday.monday)
private val context = sampleContext
private val today = W.today
private val tomorrow = today.adding(days = 1)
private fun state(snapshot: WidgetSnapshot, at: Instant) = WidgetTimelinePlanner.state(snapshot, at, context)
private fun plan(snapshot: WidgetSnapshot?, now: Instant) = WidgetTimelinePlanner.plan(snapshot, now, bratislava)
private fun midnight(day: LocalDate) = context.startOfDay(day)
private fun unavailable(reason: NowNextState.Unavailable) = NowNextState.NotAvailable(reason)

class WidgetTimelinePlannerTests {
    /**
     * The widget never disagrees with the Today tab: every 5 minutes across the covered days, on school days, a weekend, a holiday, the DST end and a
     * cancelled day, for three scenarios.
     */
    @Test fun stateMatchesTheTodayTab() {
        val cases = listOf("2026-10-13", "2026-10-16", "2026-10-29", "2026-10-23").map { SeedKind.secondary to it } +
            listOf(SeedKind.university to "2026-10-13", SeedKind.elementary to "2026-10-13")
        for ((seed, first) in cases) {
            var database = SampleScenarios.make(seed).database!!
            if (seed == SeedKind.elementary) {
                val cancel = ScheduleOverride(newID(), ReminderFixture.meta, database.timetables[0].id, date("2026-10-14"), OverrideChange.CancelDay("Výlet"))
                database = database.copy(overrides = database.overrides + cancel)
            }
            val resolver = resolver(database)
            val snapshot = W.build(database, midnight(date(first)))
            val end = midnight(snapshot.lastDay!!.adding(days = 1))
            val probes = generateSequence(midnight(date(first))) { it.plusSeconds(300) }.takeWhile { it < end }.toList()
            expect(probes.size >= 2 * 288)
            for (probe in probes) {
                val header = TodayState.make(probe, resolver, database).header
                fun same(a: WidgetSnapshot.Lesson?, b: ResolvedLesson?) = a?.id == b?.id?.rawValue
                val shown = state(snapshot, probe)
                val matches = same(shown.next, header.next) && when (header) {
                    is TodayState.Header.Current -> shown is NowNextState.Current && same(shown.lesson, header.lesson)
                    is TodayState.Header.Upcoming -> shown is NowNextState.Upcoming && shown.isFirstOfDay == header.isFirstOfDay
                    is TodayState.Header.DayOver -> shown is NowNextState.DayOver
                    is TodayState.Header.Free -> shown is NowNextState.Free
                    is TodayState.Header.Holiday -> shown is NowNextState.Holiday && shown.name == header.name
                    is TodayState.Header.DayCancelled -> shown is NowNextState.DayCancelled && shown.note == header.note
                }
                expect(matches, "$seed at $probe: widget $shown vs Today $header")
            }
        }
    }

    @Test fun entriesStartNowFollowBoundariesAndStayUnder30() {
        val snapshot = W.build(W.secondary)
        val plan = plan(snapshot, W.now)
        val dates = plan.entries.map { it.date }
        expect(dates.size <= WidgetTimelinePlanner.maxEntries && WidgetTimelinePlanner.maxEntries < 30 && dates.first() == W.now)
        val midnights = snapshot.days.map { midnight(it.date.adding(days = 1)) }
        val lessons = snapshot.days.flatMap { it.lessons }.filter { it.takesPlace }
        val future = (midnights + lessons.flatMap { listOf(it.start(context), it.end(context)) }).filter { it > W.now }.toSortedSet().toList()
        dates.drop(1) shouldBe future.take(dates.size - 1)
        for (entry in plan.entries) entry.state shouldBe state(snapshot, entry.date)
        // Three school days have more boundaries than one timeline holds: cut at the last midnight inside the cap.
        expect(future.size > dates.size - 1 && dates.last() in midnights && midnight(tomorrow) in dates)
        plan.reloadDate shouldBe minOf(dates.last(), W.now + WidgetTimelinePlanner.maxReloadInterval)
    }

    @Test fun shortTimelineEndsWithTheCoveredRangeAndReloadsWithinSixHours() {
        val snapshot = W.snapshot(W.school(today, W.lesson("a", today, "08:00", "08:45")), W.day(tomorrow, WidgetSnapshot.Day.Kind.free))
        val now = instant(today, "07:00")
        val plan = plan(snapshot, now)
        val end = midnight(tomorrow.adding(days = 1))
        plan.entries.map { it.date } shouldBe listOf(now, instant(today, "08:00"), instant(today, "08:45"), midnight(tomorrow), end)
        plan.entries.last().state shouldBe unavailable(NowNextState.Unavailable.outdated)
        plan.reloadDate shouldBe now + Duration.ofHours(6)
        plan(snapshot, instant(tomorrow, "22:00")).reloadDate shouldBe end // the range ends in 2 h
    }

    @Test fun everyPlanReloadsWithinSixHours() {
        for (day in listOf("2026-10-13", "2026-10-16", "2026-10-29").map(::date)) {
            val snapshot = W.build(W.secondary, midnight(day))
            for (hour in listOf("00:00", "07:00", "10:00", "15:00", "21:00")) {
                val now = instant(day, hour)
                val reload = plan(snapshot, now).reloadDate
                expect(reload > now && reload <= now + Duration.ofHours(6), "$day $hour")
            }
        }
    }

    @Test fun manyLessonsAreCutAtTheLastMidnightBeforeTheCap() {
        val days = List(5) { offset ->
            val day = today.adding(days = offset)
            W.school(day, *Array(8) { W.lesson("l$it", day, "%02d:00".format(8 + it), "%02d:45".format(8 + it)) })
        }
        val plan = plan(W.snapshot(*days.toTypedArray()), instant(today, "06:00"))
        // 17 boundaries a day: 28 slots reach into day 2, so the timeline ends at the first midnight and its last state stays valid overnight.
        plan.entries.size shouldBe 18
        expect(plan.entries.last().date == midnight(tomorrow) && plan.entries.last().state == NowNextState.Upcoming(days[1].lessons[0], true))
    }

    @Test fun gapBetweenLessonsAfterTheLastLessonAndMidnight() {
        val a = W.lesson("a", today, "08:00", "08:45")
        val c = W.lesson("c", today, "10:00", "10:45")
        val t = W.lesson("t", tomorrow, "08:55", "09:40", W.bio)
        val snapshot = W.snapshot(W.school(today, a, c), W.school(tomorrow, t))
        fun at(clock: String, day: LocalDate = today) = state(snapshot, instant(day, clock))
        at("07:00") shouldBe NowNextState.Upcoming(a, isFirstOfDay = true)
        at("08:00") shouldBe NowNextState.Current(a, c)
        at("08:45") shouldBe NowNextState.Upcoming(c, isFirstOfDay = false) // half-open: ended
        at("09:15") shouldBe NowNextState.Upcoming(c, isFirstOfDay = false)
        at("10:30") shouldBe NowNextState.Current(c, t)
        at("10:45") shouldBe NowNextState.DayOver(t)
        at("23:59") shouldBe NowNextState.DayOver(t)
        at("00:00", tomorrow) shouldBe NowNextState.Upcoming(t, isFirstOfDay = true)
    }

    @Test fun cancelledLessonsAreSkipped() {
        val a = W.lesson("a", today, "08:00", "09:00")
        val b = W.lesson("b", today, "09:00", "10:00", status = ResolvedLesson.Status.cancelled)
        val c = W.lesson("c", today, "10:00", "11:00")
        val snapshot = W.snapshot(W.school(today, a, b, c))
        state(snapshot, instant(today, "08:30")) shouldBe NowNextState.Current(a, c)
        state(snapshot, instant(today, "09:30")) shouldBe NowNextState.Upcoming(c, isFirstOfDay = false)
        plan(snapshot, instant(today, "07:00")).entries.map { it.date } shouldBe
            listOf("07:00", "08:00", "09:00", "10:00", "11:00").map { instant(today, it) } + midnight(tomorrow)
        state(W.snapshot(W.school(today, b), following = c), instant(today, "08:00")) shouldBe NowNextState.Free(c)
        // The Today widget lists cancelled lessons: their end is a boundary on request.
        val x = W.lesson("x", today, "11:00", "11:45", status = ResolvedLesson.Status.cancelled)
        val listed = W.snapshot(W.school(today, a, x))
        fun dates(cancelled: Boolean) =
            WidgetTimelinePlanner.plan(listed, instant(today, "07:00"), bratislava, includeCancelledBoundaries = cancelled).entries.map { it.date }
        expect(instant(today, "11:45") !in dates(false) && instant(today, "11:45") in dates(true))
    }

    @Test fun emptyDayHolidayAndCancelledDay() {
        val next = W.lesson("n", today.adding(days = 3), "08:00", "08:45")
        val now = instant(today, "10:00")
        state(W.snapshot(W.school(today), following = next), now) shouldBe NowNextState.Free(next)
        val holiday = W.snapshot(W.day(today, WidgetSnapshot.Day.Kind.holiday, "Autumn break"), following = next)
        state(holiday, now) shouldBe NowNextState.Holiday("Autumn break", next)
        state(holiday, instant(today, "23:59")).next shouldBe next
        val gone = W.lesson("x", today, "08:00", "09:00", status = ResolvedLesson.Status.cancelled)
        state(W.snapshot(W.day(today, WidgetSnapshot.Day.Kind.cancelled).copy(lessons = listOf(gone))), now) shouldBe NowNextState.DayCancelled(null, null)
    }

    @Test fun overlappingLessonsPickTheOneThatStartedLast() {
        val long = W.lesson("long", today, "08:00", "09:30")
        val short = W.lesson("short", today, "09:00", "09:45")
        val snapshot = W.snapshot(W.school(today, long, short))
        state(snapshot, instant(today, "09:10")) shouldBe NowNextState.Current(short, null)
        state(snapshot, instant(today, "08:10")) shouldBe NowNextState.Current(long, short)
    }

    @Test fun autumnDSTEndKeepsWallClockTimes() {
        // Sun 2026-10-25: 03:00 CEST → 02:00 CET (a 25-hour day).
        val now = instant(date("2026-10-23"), "12:00")
        val snapshot = W.build(W.secondary, now)
        val sunday = midnight(date("2026-10-25"))
        val monday = midnight(date("2026-10-26"))
        Duration.between(sunday, monday) shouldBe Duration.ofHours(25)
        val first = snapshot.days.last().lessons.first { it.takesPlace }
        first.start(context) shouldBe monday.plusSeconds(first.startTime.minuteOfDay * 60L)
        // 02:30 happens twice on Sunday; both are a free day with Monday's first lesson next.
        val repeated = context.resolve(date("2026-10-25"), time("02:30")) as CalendarContext.Resolution.Repeated
        for (probe in listOf(repeated.earlier, repeated.later)) state(snapshot, probe) shouldBe NowNextState.Free(first)
        expect(plan(snapshot, now).entries.map { it.date }.containsAll(listOf(sunday, monday)))
    }

    @Test fun springDSTGapShiftsTheNonexistentEnd() {
        // Sun 2027-03-28: 02:00 CET → 03:00 CEST. A lesson 01:30–02:30 ends at 03:30 CEST.
        val day = date("2027-03-28")
        val early = W.lesson("early", day, "01:30", "02:30")
        val later = W.lesson("later", day, "09:00", "09:45")
        val snapshot = W.snapshot(W.school(day, early, later))
        val end = early.end(context)
        Duration.between(early.start(context), end) shouldBe Duration.ofHours(1)
        state(snapshot, end.minusSeconds(60)) shouldBe NowNextState.Current(early, later)
        state(snapshot, end) shouldBe NowNextState.Upcoming(later, isFirstOfDay = false)
    }

    @Test fun timeZoneChangeKeepsWallClockForFollowDeviceAndHomeZoneForFixed() {
        val first = W.lesson("a", today, "08:00", "08:45")
        val follow = W.snapshot(W.school(today, first))
        fun planned(snapshot: WidgetSnapshot, now: Instant) = WidgetTimelinePlanner.plan(snapshot, now, newYork.timeZone)
        // The snapshot was written in Bratislava; the phone is now in New York.
        val there = planned(follow, newYork.date(today, time("07:00")))
        expect(there.context?.timeZone == newYork.timeZone && there.entries[0].state == NowNextState.Upcoming(first, true))
        expect(newYork.date(today, time("08:00")) in there.entries.map { it.date })
        // The evening before in New York is not covered: outdated, never guessed.
        val evening = newYork.date(today.adding(days = -1), time("20:00"))
        val before = planned(follow, evening)
        before.entries.map { it.state } shouldBe listOf(unavailable(NowNextState.Unavailable.outdated))
        before.reloadDate shouldBe evening + WidgetTimelinePlanner.unavailableRetry
        val fixed = planned(W.snapshot(W.school(today, first), follows = false), instant(today, "07:00"))
        expect(fixed.context?.timeZone == bratislava && instant(today, "08:00") in fixed.entries.map { it.date })
    }

    @Test fun unavailableStates() {
        val none = plan(null, W.now)
        expect(none.entries.map { it.state } == listOf(unavailable(NowNextState.Unavailable.noSnapshot)) && none.context == null)
        none.reloadDate shouldBe W.now + WidgetTimelinePlanner.unavailableRetry
        plan(W.build(null), W.now).entries.map { it.state } shouldBe listOf(unavailable(NowNextState.Unavailable.noTimetable))
        plan(W.build(W.secondary), instant(date("2026-10-20"), "09:00")).entries.map { it.state } shouldBe
            listOf(unavailable(NowNextState.Unavailable.outdated))
    }

    @Test fun laterLessonsListTheNextLessonsDay() {
        val entry = WidgetTimelinePlanner.entry(W.build(W.secondary), W.now, context)
        val next = entry.state.next!!
        expect(entry.laterLessons.size in 1..WidgetTimelinePlanner.maxLaterLessons)
        expect(entry.laterLessons.all { it.date == next.date && it.takesPlace && it.id != next.id && it.start(context) >= next.start(context) })
    }

    @Test fun taskDueEntriesOnlyOnRequest() {
        val snapshot = W.snapshot().copy(tasks = listOf(W.task("due", today, "16:00")))
        fun dates(due: Boolean) =
            WidgetTimelinePlanner.plan(snapshot, instant(today, "09:00"), bratislava, includeTaskDueBoundaries = due).entries.map { it.date }
        expect(instant(today, "16:01") !in dates(false) && instant(today, "16:01") in dates(true))
    }
}

class WidgetPipelinePlannerTests {
    /** Eight days of ten lessons; the first also has two lessons with the same start, one that ends before it starts and a cancelled one. */
    private val dense = W.snapshot(*Array(8) { offset ->
        val day = today.adding(days = offset)
        fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
        val lessons = List(10) { W.lesson("L$it", day, clock(420 + it * 50), clock(465 + it * 50)) }
        val awkward = listOf(
            W.lesson("Same", day, "07:00", "07:30"), W.lesson("Backwards", day, "09:00", "08:30"),
            W.lesson("Gone", day, "08:00", "09:00", status = ResolvedLesson.Status.cancelled),
        )
        W.school(day, *(if (offset == 0) lessons + awkward else lessons).reversed().toTypedArray())
    })

    @Test fun eightDaysOfTenLessonsPlanQuickly() {
        val start = System.nanoTime()
        val plan = WidgetTimelinePlanner.plan(dense, instant(today, "06:00"), bratislava, includeCancelledBoundaries = true, includeTaskDueBoundaries = true)
        expect(System.nanoTime() - start < 1_000_000_000 && plan.entries.size in 2..WidgetTimelinePlanner.maxEntries)
    }

    @Test fun awkwardLessonsAreOrderedAndNeverEndBeforeTheyStart() {
        TimedLessons.active(dense.days[0], context).take(6).map { it.lesson.id.split(':')[1] } shouldBe listOf("Same", "L0", "L1", "L2", "Backwards", "L3")
        // Same start: the one that ends first is current; a lesson without length never is.
        (state(dense, instant(today, "07:10")) as NowNextState.Current).lesson.id shouldBe "lesson:Same:2026-10-13"
        (state(dense, instant(today, "09:00")) as NowNextState.Current).lesson.id shouldBe "lesson:L2:2026-10-13"
    }
}

class NowNextPresentationTests {
    private val presenter = NowNextPresenter(renderer(), context)
    private val a = W.lesson("a", today, "08:00", "08:45")
    private val b = W.lesson("b", today, "08:55", "09:40", W.bio, room = null)
    private fun display(snapshot: WidgetSnapshot, at: Instant) = presenter.display(WidgetTimelinePlanner.entry(snapshot, at, context))
    private fun display(at: String, vararg lessons: WidgetSnapshot.Lesson) = display(W.snapshot(W.school(today, *lessons)), instant(today, at))

    @Test fun currentLessonShowsTimerNextAndASpokenSentence() {
        val shown = display("08:15", a, b)
        val line = (shown.kind as NowNextDisplay.Kind.Current).lesson
        expect(line.name == "Mathematics" && line.room == "214" && "8:00" in line.timeRange)
        expect(shown.caption == "Now" && shown.timerCaption == "Time left" && shown.laterCaption == "Next" && shown.link == ItemLink.Today)
        shown.timer shouldBe instant(today, "08:00")..instant(today, "08:45")
        expect(shown.nextShort == "Next: Biology, 8:55" && shown.nextCompact == "Next: BIO, 8:55" && shown.inlineText == "MAT")
        expect(abs(shown.progress(instant(today, "08:15")) - 1.0 / 3) < 0.0001)
        for (part in listOf("Now", "Mathematics", "8:00 to 8:45", "room 214", "ends at 8:45", "Next", "Biology")) {
            expect(part in shown.accessibilityLabel, "$part missing from ${shown.accessibilityLabel}")
        }
    }

    @Test fun upcomingCountsDownToTheStartAndShowsChanges() {
        val shown = display("07:30", a.copy(room = "105", status = ResolvedLesson.Status.modified, reasons = listOf(ModificationReason.roomChanged)))
        expect(shown.caption == "First lesson" && shown.timerCaption == "Starts in" && shown.laterCaption == "Later")
        shown.timer shouldBe instant(today, "07:30")..instant(today, "08:00")
        shown.inlineText shouldBe "Next 8:00 MAT" // time first
        (shown.kind as NowNextDisplay.Kind.Upcoming).lesson.badgeText shouldBe EnglishCatalog.values[ModificationReason.roomChanged.l10nKey]
        expect("starts at 8:00" in shown.accessibilityLabel && "changed" in shown.accessibilityLabel)
        display("08:47", a, b).inlineText shouldBe "Next 8:55 BIO"
    }

    @Test fun afterSchoolNamesTomorrowAndMidnightDropsIt() {
        val snapshot = W.build(W.secondary, instant(today, "18:00"))
        val evening = display(snapshot, instant(today, "18:00"))
        expect((evening.kind as NowNextDisplay.Kind.Status).title == "Done for today" && evening.inlineText == "Done for today")
        val next = evening.next!!
        expect(next.whenText.startsWith("Tomorrow, ") && evening.nextCaption == "Next lesson" && evening.countdown == null)
        val midnight = display(snapshot, midnight(tomorrow))
        val line = (midnight.kind as NowNextDisplay.Kind.Upcoming).lesson
        expect(line.id == next.id && line.whenText == line.startText && midnight.caption == "First lesson")
        // The circular size gets tomorrow's first start time.
        val short = display(W.snapshot(W.school(today, a), W.school(tomorrow, W.lesson("t", tomorrow, "08:00", "08:45", W.bio))), instant(today, "17:00"))
        expect(short.nextStartText == "8:00" && short.nextCompact == "Next: BIO, Tomorrow, 8:00")
    }

    @Test fun holidayUnavailableAndNothingAhead() {
        val holidayTime = instant(date("2026-10-29"), "09:00")
        val holiday = display(W.build(W.secondary, holidayTime), holidayTime)
        holiday.kind shouldBe NowNextDisplay.Kind.Status("beach.umbrella", "Jesenné prázdniny", "Holidays")
        expect("2" in holiday.next!!.whenText && holiday.nothingAhead == null)
        val nothing = display(W.snapshot(W.day(today, WidgetSnapshot.Day.Kind.free)), instant(today, "10:00"))
        expect(nothing.next == null && nothing.nothingAhead == "No lessons in the next few weeks." && nothing.inlineText == "No lessons today")
        val outdated = presenter.display(NowNextTimelineEntry(W.now, unavailable(NowNextState.Unavailable.outdated)))
        outdated.kind shouldBe NowNextDisplay.Kind.NotAvailable("Open Tabula", "Open the app to update your timetable.")
        expect(outdated.timer == null && "Open Tabula" in outdated.accessibilityLabel)
        WidgetUnavailableText.pro(renderer()) shouldBe ("Available in Tabula Pro" to "Pro")
    }

    @Test fun countdownCarriesAUnitAndIsMinutesOnlyFromAnHour() {
        fun countdown(at: String, lesson: WidgetSnapshot.Lesson) = display(at, lesson).countdown!!
        val live = countdown("08:20", a)
        expect(live.mode == WidgetCountdown.Mode.timer && live.unitLabel == "left" && live.phrase == "25 min left" && live.durationText == "25 min")
        expect(live.start == instant(today, "08:00") && live.end == instant(today, "08:45"))
        val double = countdown("08:00", W.lesson("a", today, "08:00", "09:30"))
        expect(double.mode == WidgetCountdown.Mode.minutes && double.phrase == "1 h 30 min left")
        val ten = W.lesson("a", today, "10:00", "10:45")
        val early = countdown("08:30", ten)
        expect(early.mode == WidgetCountdown.Mode.minutes && early.unitLabel == "until start" && early.phrase == "in 1 h 30 min")
        countdown("09:00", ten).let { expect(it.mode == WidgetCountdown.Mode.minutes && it.phrase == "in 1 h") }
        countdown("09:01", ten).let { expect(it.mode == WidgetCountdown.Mode.timer && it.phrase == "in 59 min") }
    }

    @Test fun rendererUsesTheSnapshotLocaleAndHourCycle() {
        fun time(cycle: HourCycle) = NowNextPresenter.renderer(W.snapshot().copy(localeID = "en-US", hourCycle = cycle), context, EnglishCatalog.lookup, IcuTextFormats)
            .formatter.time(time("13:05"))
        expect("PM" in time(HourCycle.h12) && time(HourCycle.h24) == "13:05")
    }

    /** Lesson details are joined with the snapshot language's inline separator, not a hard-coded " · ". */
    @Test fun detailSeparatorFollowsTheSnapshotLanguage() {
        fun separator(format: String?): String {
            val lookup = CatalogLookup { key, arguments ->
                if (key == "widget.nowNext.inline.current %@ %@") format?.let { CatalogFormat.substitute(it, arguments) } else null
            }
            val renderer = NowNextPresenter.renderer(W.snapshot(), context, lookup, IcuTextFormats)
            return NowNextPresenter(renderer, context).display(WidgetTimelinePlanner.entry(W.snapshot(), W.now, context)).detailSeparator
        }
        separator("%1\$@ · %2\$@") shouldBe " · "
        separator("%1\$@・%2\$@") shouldBe "・"
        separator("%2\$@ %1\$@") shouldBe " · "
        separator(null) shouldBe " · "
    }
}

class WidgetCountdownTests {
    private val builder = WidgetCountdownBuilder(renderer())
    private val base = Instant.ofEpochSecond(1_800_000_000)
    private fun make(seconds: Long, kind: WidgetCountdown.Kind = WidgetCountdown.Kind.left, allowsSeconds: Boolean = true) =
        builder.make(base, base.plusSeconds(seconds), base, kind, allowsSeconds)

    @Test fun durationsAreWholeMinutesRoundedUpWithAbbreviatedUnits() {
        for ((seconds, text) in listOf(1500.0 to "25 min", 3600.0 to "1 h", 5400.0 to "1 h 30 min", 7500.0 to "2 h 5 min", 20.0 to "1 min", 0.0 to "0 min", -30.0 to "0 min")) {
            builder.durationText(seconds) shouldBe text
        }
    }

    @Test fun modeSwitchesAtSixtyMinutesAndExamsNeverShowSeconds() {
        make(3599).mode shouldBe WidgetCountdown.Mode.timer
        make(3600).mode shouldBe WidgetCountdown.Mode.minutes
        make(300, allowsSeconds = false).mode shouldBe WidgetCountdown.Mode.minutes
        expect(make(1500).phrase == "25 min left" && make(1500).unitLabel == "left")
        val until = make(5400, WidgetCountdown.Kind.untilStart)
        expect(until.phrase == "in 1 h 30 min" && until.unitLabel == "until start")
    }

    @Test fun aCountdownStartedBeforeTheIntervalCountsFromItsStart() {
        builder.make(base, base.plusSeconds(2700), base.minusSeconds(600), WidgetCountdown.Kind.left, true).durationText shouldBe "45 min"
    }

    @Test fun theShortNameWinsElseLettersAreDerived() {
        fun short(name: String, shortName: String? = null) = SubjectAbbreviation.short(W.math.copy(name = name, shortName = shortName))
        short("Slovenský jazyk a literatúra", "SJL") shouldBe "SJL"
        short("Mathematics", "  ") shouldBe "MAT" // blank short name ignored
        val derived = mapOf(
            "Slovenský jazyk a literatúra" to "SJL", "Anglický jazyk" to "AJ", "Physical Education" to "PE", "Biology" to "BIO", "Art" to "ART",
            "Matematika a informatika pre život" to "MIP", "" to "",
        )
        for ((name, letters) in derived) short(name) shouldBe letters
    }
}

class WidgetAccentContrastTests {
    @Test fun progressTintReachesThreeToOneOnBothPages() {
        val yellow = ColorValue(240, 220, 60)
        val navy = ColorValue(20, 30, 80)
        val palette = PalettePack.classic.colors.map { it.value } + listOf(ColorValue.white, ColorValue.black, yellow, navy, ColorValue(200, 200, 200, 80))
        for (color in palette) for (isDark in listOf(false, true)) {
            val page = if (isDark) LessonTileStyle.darkPageBackground else LessonTileStyle.lightPageBackground
            expect(LessonTileStyle.contrastSafeAccent(color, isDark).contrastRatio(page) >= 3.0, "$color dark=$isDark")
        }
        val blue = ColorValue(30, 90, 200)
        LessonTileStyle.contrastSafeAccent(blue, false) shouldBe blue
        expect(LessonTileStyle.contrastSafeAccent(yellow, false).relativeLuminance < yellow.relativeLuminance)
        expect(LessonTileStyle.contrastSafeAccent(navy, true).relativeLuminance > navy.relativeLuminance)
    }
}

class WidgetGallerySampleTests {
    private val scenes = WidgetGallerySamples.scenes(W.enGB, "en")

    @Test fun previewSnapshotIsSmallAndRunsALiveLesson() {
        for (clock in listOf("10:20", "00:05", "23:50")) {
            val now = instant(today, clock)
            val snapshot = WidgetGallerySamples.previewSnapshot(now, bratislava, "en-GB", "en") { EnglishCatalog.values.getValue(it) }
            expect(WidgetSnapshotStore.encode(snapshot).size < 2_500)
            val current = state(snapshot, now) as NowNextState.Current
            expect(current.lesson.subject.name == "Mathematics" && current.lesson.end(context) > now)
            if (clock == "10:20") current.next?.subject?.name shouldBe "Biology"
            expect(snapshot.tasks.size == 2 && snapshot.tasks[0].title == "Exercises on page 42")
            expect(snapshot.nextExam?.title == "Unit test" && snapshot.nextExam?.date == today.adding(days = 5))
        }
    }

    @Test fun scenesShowTheirStates() {
        scenes.map { it.id } shouldBe listOf("lesson", "break", "after", "holiday")
        val states = scenes.map { plan(it.snapshot, it.date).entries[0].state }
        expect(states[0] is NowNextState.Current && (states[1] as NowNextState.Upcoming).isFirstOfDay.not())
        expect((states[2] as NowNextState.DayOver).next?.date == date("2026-10-14") && (states[3] as NowNextState.Holiday).name == "Jesenné prázdniny")
        expect("10:20" in scenes[0].caption(Locale.UK), scenes[0].caption(Locale.UK))
    }
}

class ItemLinkURLTests {
    @Test fun roundTripsEveryLinkKind() {
        val links = listOf(
            ItemLink.Today, ItemLink.NewTask, ItemLink.Lesson(OccurrenceID.lesson(newID(), today)), ItemLink.Lesson(OccurrenceID.oneOff(newID())),
            ItemLink.Task(newID()), ItemLink.Exam(newID()), ItemLink.PackTonight(today),
        )
        for (link in links) ItemLinkURL.link(ItemLinkURL.url(link)) shouldBe link
        ItemLinkURL.url(ItemLink.Today) shouldBe "tabula://open/today"
        ItemLinkURL.url(ItemLink.NewTask) shouldBe "tabula://open/new-task"
    }

    @Test fun rejectsMalformedOrForeignURLs() {
        val bad = listOf(
            "https://open/today", "tabula://other/today", "tabula://open/", "tabula://open/today/x", "tabula://open/today?x=1", "tabula://open/today#f",
            "tabula://open/task/not-a-uuid", "tabula://open/lesson/lesson:${ReminderFixture.uuid(1)}:2026-13-01", "tabula://open/lesson/lesson:x:2026-10-13",
            "tabula://open/lesson/override", "tabula://open/pack/2026-10-1", "tabula://open/unknown/1", "tabula://open/lesson/" + "a".repeat(300),
            "tabula://c/7KX2M9QH", "tabula://open/new-task/x", "", "tabula:", "::", "tabula://open/task/%zz",
        )
        for (url in bad) expect(ItemLinkURL.link(url) == null, url)
    }
}
