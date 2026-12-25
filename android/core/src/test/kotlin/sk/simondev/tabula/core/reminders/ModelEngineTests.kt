package sk.simondev.tabula.core.reminders

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.model.OpenVocabularyDegradationTests.Companion.futureDue
import sk.simondev.tabula.core.model.OpenVocabularyDegradationTests.Companion.futureFollowUp
import sk.simondev.tabula.core.model.OpenVocabularyDegradationTests.Companion.futureValidity
import sk.simondev.tabula.core.presets.OnboardingAnswers
import sk.simondev.tabula.core.presets.OnboardingBuilder
import sk.simondev.tabula.core.presets.SampleData
import sk.simondev.tabula.core.schedule.ConflictDetector
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ResolutionOptions
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schedule.WeekParity

// The parts of the model, support and preset suites that need the schedule engine and the reminder planner.

private val bratislava = CalendarContext(Fixture.zone("Europe/Bratislava"), Weekday.monday)
private val settings = AppSettings(meta = Fixture.meta())
private fun rule(vararg offsets: ReminderOffset, tier: DeliveryTier = DeliveryTier.standard, followUp: FollowUp? = null) =
    ReminderRule(SyncFixture.id(1), Fixture.meta(), ReminderTarget.homework, offsets.toList(), followUp, tier)
private fun task(n: Long, due: TaskDue?, override: ReminderOverride? = null) =
    TaskItem(SyncFixture.taskID(n), Fixture.meta(), "Task $n", due = due, reminderOverride = override)

class HostileEngineTests {
    /** Extreme integers and dates that decode fine must not crash validation, the resolver, the grid or the planner. */
    @Test fun extremeValuesNeverTrapTheEngines() {
        for ((index, value) in listOf(Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE - 1, Int.MIN_VALUE + 1, 0, -1, 4_000_000).withIndex()) {
            val even = index % 2 == 0
            val base = Fixture.fullDatabase()
            val policy = if (even) ISOWeekParityPolicy.strict else ISOWeekParityPolicy.continuous
            val cycle = DayCycle(
                maxOf(1, value), if (even) LocalDate.earliest else LocalDate.latest, value, setOf(Weekday.monday, Weekday.wednesday),
            )
            val db = base.copy(
                timetables = listOf(
                    base.timetables[0].copy(rotation = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(policy, value)))),
                    base.timetables[1].copy(rotation = RotationScheme.DayCycle(cycle)),
                ),
                lessons = base.lessons.withFirst({ it.slot is LessonSlot.Period }) {
                    copy(slot = (slot as LessonSlot.Period).copy(span = value), occurrence = occurrence.copy(cycleWeeks = setOf(value)))
                },
                overrides = base.overrides.withFirst({ it.change is OverrideChange.FollowDay }) {
                    copy(change = OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), value))
                },
                settings = base.settings.copy(
                    timeSensitivePolicy = base.settings.timeSensitivePolicy.copy(maxLeadMinutes = value),
                    globalQuietHours = QuietHours(time("22:00"), time("07:00")),
                ),
                reminderRules = base.reminderRules.map {
                    it.copy(
                        isEnabled = true, followUp = if (even) FollowUp.AfterMinutes(value) else FollowUp.NextMorning(time("07:00")),
                        offsets = listOf(
                            ReminderOffset.MinutesBefore(value), ReminderOffset.DaysBefore(value, time("19:00")), ReminderOffset.MinutesBefore(15),
                        ),
                    )
                },
                tasks = base.tasks.with(0) { copy(due = TaskDue.Date(if (even) LocalDate.latest else LocalDate.earliest)) },
                exams = base.exams.with(0) { copy(date = if (even) LocalDate.latest else LocalDate.earliest, start = time("23:59")) },
            )
            db.validate()
            val context = CalendarContext(Fixture.zone("Pacific/Kiritimati"), Weekday.sunday)
            for (timetable in db.timetables) {
                val resolver = ScheduleResolver.of(db, timetable.id, context)!!
                for (date in listOf(LocalDate.earliest, LocalDate.latest, date("2026-10-21"), date("2026-10-22"))) {
                    GridLayout.make(listOf(resolver.day(date)), resolver)
                }
                resolver.rotation.startOfWeek(withCycleWeek = 2, onOrAfter = LocalDate.latest)
            }
            val plan = ReminderPlanner.plan(PlannerInput(Fixture.now, context, db.settings, db.reminderRules, db.tasks, db.exams))
            expect(plan.notifications.all { it.fireDate > Fixture.now }, value)
        }
    }

    /** A hostile offset is dropped as `invalidOffset`, not planned at an instant outside the calendar. */
    @Test fun unrepresentableOffsetsAreDroppedAsInvalid() {
        // Swift's Int.max minutes do not fit our Int; Int.MAX_VALUE minutes are 4 083 years, before year 1.
        val rule = rule(
            ReminderOffset.MinutesBefore(Int.MAX_VALUE), ReminderOffset.DaysBefore(Int.MAX_VALUE, time("19:00")),
            ReminderOffset.DaysBefore(4_000_000, time("19:00")),
        )
        val plan = ReminderPlanner.plan(
            PlannerInput(Fixture.now, bratislava, settings, listOf(rule), listOf(task(1, TaskDue.DateTime(date("2026-10-08"), time("08:00"))))),
        )
        expect(plan.notifications.isEmpty() && plan.alarms.isEmpty() && plan.dropped.size == 3, plan.dropped)
        expect(plan.dropped.all { it.reason == DropReason.invalidOffset }, plan.dropped)
    }
}

class OpenVocabularyEngineTests {
    @Test fun plannerTreatsUnknownTierAsStandardAndSkipsUnknownFollowUpsAndDueDates() {
        val rule = rule(ReminderOffset.DaysBefore(1, time("17:00")), tier = DeliveryTier("critical"), followUp = FollowUp.Unknown(futureFollowUp))
        val dated = task(1, TaskDue.Date(date("2026-10-08")))
        val undated = task(2, TaskDue.Unknown(futureDue))
        val plan = ReminderPlanner.plan(PlannerInput(Fixture.now, bratislava, settings, listOf(rule), listOf(dated, undated)))
        val only = plan.notifications.single()
        expect(only.source == ReminderSource.Task(dated.id) && !only.isFollowUp && plan.alarms.isEmpty())
        // The raw value is kept; the degradation is an explained tier change.
        expect(only.requestedTier == DeliveryTier("critical") && only.effectiveTier == DeliveryTier.standard)
        only.tierChanges shouldBe listOf(TierChangeReason.unknownTier)
        // The unknown follow-up is reported once, as coming from a newer version; the undated task plans nothing.
        plan.dropped.map { Triple(it.reason, it.isFollowUp, it.source) } shouldBe
            listOf(Triple(DropReason.unsupportedOffset, true, ReminderSource.Task(dated.id)))

        // An override tier from a newer version also degrades to standard (never to an alarm).
        val override = ReminderOverride(offsets = listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier("siren"))
        val timed = task(3, TaskDue.DateTime(date("2026-10-08"), time("09:00")), override)
        val overridden = ReminderPlanner.plan(PlannerInput(Fixture.now, bratislava, settings, emptyList(), listOf(timed))).notifications.single()
        expect(overridden.effectiveTier == DeliveryTier.standard && overridden.requestedTier == DeliveryTier("siren"))
        overridden.tierChanges shouldBe listOf(TierChangeReason.unknownTier)
    }

    @Test fun lessonWithUnknownValidityIsNeverShown() {
        val db = Fixture.fullDatabase()
        val monday = db.lessons[0].copy(validity = LessonValidity.Always)
        val hidden = monday.copy(id = SyncFixture.id(2), validity = LessonValidity.Unknown(futureValidity))
        val resolver = ScheduleResolver.of(db.copy(lessons = listOf(monday, hidden), overrides = emptyList()), db.timetables[0].id, bratislava)!!
        for (options in listOf(ResolutionOptions.actual, ResolutionOptions.regular, ResolutionOptions.allLessons)) {
            resolver.day(date("2026-10-12"), options).entries.map { it.source } shouldBe listOf(ResolvedLesson.Source.Lesson(monday.id))
        }
        expect(!ConflictDetector.validitiesMeet(LessonValidity.Unknown(futureValidity), LessonValidity.Always, emptyMap()))
    }

    @Test fun unknownPolicyRoundTripsAndDegradesToStrict() {
        val text = """{"kind":"isoWeekParity","offset":1,"policy":"schoolTerm"}"""
        val unknown = ISOWeekParityPolicy("schoolTerm")
        val anchor = Fixture.decode(WeekCycleAnchor, text)
        anchor shouldBe WeekCycleAnchor.IsoWeekParity(unknown, 1)
        json(anchor) shouldBe text
        expect(!unknown.isKnown && unknown.effective == ISOWeekParityPolicy.strict)
        ISOWeekParityPolicy.continuous.effective shouldBe ISOWeekParityPolicy.continuous
        for (day in LocalDateRange(date("2026-08-01"), date("2027-12-31")).days.filterIndexed { index, _ -> index % 7 == 0 }) for (length in 2..6) {
            WeekParity.cycleWeek(day.isoWeek, unknown, 1, length) shouldBe WeekParity.cycleWeek(day.isoWeek, ISOWeekParityPolicy.strict, 1, length)
        }
    }
}

/** Each profile's default reminder rules, applied to a typical school week, stay well under the planned-notification budget. */
class PresetBudgetTests {
    /** Onboarding with the preset defaults + sample data + one task per school day and a second exam. */
    private fun typicalWeek(profile: UserProfile): Pair<TabulaDatabase, List<ResolvedLesson>> {
        val ids = SequentialIDGenerator(0xB0D6)
        val clock = TestClock()
        fun meta() = EntityMeta.created(at = clock.tick(Fixture.now))
        val onboarded = OnboardingBuilder.makeInitialDatabase(OnboardingAnswers(profile, "School", bellScheduleName = "Normal"), ids, clock, Fixture.now)
        val timetable = onboarded.timetables[0]
        val today = date("2026-10-06") // Tuesday
        val db = SampleData.make(
            profile, timetable, onboarded.bellSchedules.firstOrNull(), today = today, localize = { it.key }, ids = ids, clock = clock, now = Fixture.now,
        ).merged(into = onboarded)
        val kind = if (profile == UserProfile.university) TaskKind.assignment else TaskKind.homework
        val tasks = (1..7).map(today::adding).filter { it.weekday in Weekday.workweek }
            .map { TaskItem(ids.next(), meta(), "T$it", kind, timetableID = timetable.id, due = TaskDue.Date(it)) }
        val quiz = Exam(ids.next(), meta(), timetable.id, title = "Quiz", kind = ExamKind.quiz, date = today.adding(days = 3), start = time("10:00"))
        val week = DateInterval(Fixture.now, Fixture.now.plusSeconds(7 * 86_400))
        return db.copy(tasks = db.tasks + tasks, exams = db.exams + quiz) to ScheduleResolver.all(db, bratislava).flatMap { it.occurrences(week) }
    }

    private fun plan(db: TabulaDatabase, lessons: List<ResolvedLesson>, rules: List<ReminderRule> = db.reminderRules) = ReminderPlanner.plan(
        PlannerInput(Fixture.now, bratislava, db.settings, rules, db.tasks, db.exams, lessons, PackTonightDay.days(lessons), horizonDays = 7),
    )

    @Test fun defaultPlanForATypicalWeekStaysWellUnderTheBudget() {
        for (profile in UserProfile.knownValues) {
            val (db, lessons) = typicalWeek(profile)
            expect(lessons.isNotEmpty() && db.tasks.size >= 6)
            val plan = plan(db, lessons)
            expect(plan.notifications.size in 1..NotificationBudget.iOSDefault.available / 2, "$profile: ${plan.notifications.size}")
            expect(!plan.isSaturated && plan.alarms.isEmpty())
        }
    }

    /** Why the university lesson reminders are off by default: switched on, that rule alone adds one reminder per class. */
    @Test fun universityLessonRemindersWouldAddOnePerClass() {
        val (db, lessons) = typicalWeek(UserProfile.university)
        val enabled = db.reminderRules.map { if (it.target == ReminderTarget.lesson) it.copy(isEnabled = true) else it }
        plan(db, lessons, enabled).notifications.size - plan(db, lessons).notifications.size shouldBe
            lessons.count { it.start.minusSeconds(15 * 60) > Fixture.now }
    }
}
