package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** Tier policies (D6 Time Sensitive lead time, D7 alarms), the alarm soft limit and quiet hours. */
/** Now = 2026-10-06 12:00 CEST, Bratislava. */
class ReminderPlannerPolicyTests {
    // MARK: Time Sensitive (D6)

    @Test fun timeSensitiveBoundaryIsInclusiveAtSixtyMinutes() {
        val rules = listOf(F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(60)), tier = DeliveryTier.timeSensitive),
                     F.rule(2, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(61)), tier = DeliveryTier.timeSensitive))
        val plan = ReminderPlanner.plan(F.input(rules = rules, exams = listOf(F.exam(1, date = "2026-10-08", start = "10:00"))))
        val sixty = plan.notifications.firstOrNull { it.ruleID == F.ruleID(1) }!!
        val sixtyOne = plan.notifications.firstOrNull { it.ruleID == F.ruleID(2) }!!
        sixty.localFireTime.time shouldBe F.t("09:00")
        sixty.requestedTier shouldBe DeliveryTier.timeSensitive
        sixty.effectiveTier shouldBe DeliveryTier.timeSensitive
        expect(sixty.tierChanges.isEmpty())
        sixtyOne.localFireTime.time shouldBe F.t("08:59")
        sixtyOne.requestedTier shouldBe DeliveryTier.timeSensitive
        sixtyOne.effectiveTier shouldBe DeliveryTier.standard
        sixtyOne.tierChanges shouldBe listOf(TierChangeReason.leadTimeTooLong)
    }

    @Test fun timeSensitivePolicyIsReadFromSettings() {
        val rules = listOf(F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(45), ReminderOffset.MinutesBefore(50)), tier = DeliveryTier.timeSensitive))
        val exams = listOf(F.exam(1, date = "2026-10-08", start = "10:00"))
        val custom = ReminderPlanner.plan(F.input(
            settings = F.settings(timeSensitive = TimeSensitivePolicy(isEnabled = true, maxLeadMinutes = 45)),
            rules = rules, exams = exams))
        expect(custom.notifications.map { it.effectiveTier } == listOf(DeliveryTier.standard, DeliveryTier.timeSensitive), "50 min > 45, 45 min = 45")
        val off = ReminderPlanner.plan(F.input(
            settings = F.settings(timeSensitive = TimeSensitivePolicy(isEnabled = false, maxLeadMinutes = 60)),
            rules = rules, exams = exams))
        expect(off.notifications.all { it.effectiveTier == DeliveryTier.standard && it.tierChanges == listOf(TierChangeReason.timeSensitiveDisabled) })
    }

    @Test fun dayBeforeTimeSensitiveIsDowngraded() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("19:00"))), tier = DeliveryTier.timeSensitive)
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00"))))))
        val note = plan.notifications.first()
        note.effectiveTier shouldBe DeliveryTier.standard
        note.tierChanges shouldBe listOf(TierChangeReason.leadTimeTooLong)
    }

    @Test fun leadTimeIsMeasuredAfterQuietHours() {
        // 06:00 is quiet (22:00–07:00) → moved to 07:00, 45 min before the 07:45 exam → stays Time Sensitive.
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(105)), tier = DeliveryTier.timeSensitive)
        val plan = ReminderPlanner.plan(F.input(
            settings = F.settings(quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))),
            rules = listOf(rule), exams = listOf(F.exam(1, date = "2026-10-08", start = "07:45"))))
        val note = plan.notifications.first()
        note.localFireTime.time shouldBe F.t("07:00")
        expect(note.movedByQuietHours)
        note.effectiveTier shouldBe DeliveryTier.timeSensitive
    }

    // MARK: Alarms (D7)

    @Test fun userAlarmRuleProducesAnAlarm() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(0, at = F.t("06:30"))), tier = DeliveryTier.alarm, origin = RuleOrigin.user)
        val exam = F.exam(1, date = "2026-10-08", start = "08:00", title = "Maturita")
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(rule), exams = listOf(exam)))
        expect(plan.notifications.isEmpty())
        val alarm = plan.alarms.first()
        plan.alarms.size shouldBe 1
        alarm.fireDate shouldBe Fixture.utc("2026-10-08", "04:30")
        alarm.localFireTime shouldBe LocalDateTime(date = F.d("2026-10-08"), time = F.t("06:30"))
        alarm.source shouldBe ReminderSource.Exam(exam.id)
        alarm.ruleID shouldBe rule.id
        alarm.content.title shouldBe LocalizedText(key = "reminder.exam.title", args = listOf(LocalizedArgument.Text("Maturita")))
        alarm.content.body shouldBe LocalizedText(key = "reminder.exam.todayAt", args = listOf(LocalizedArgument.Time(F.t("08:00"))))
        expect(alarm.alarmID.uuidString[14] == '8', "RFC 9562 version 8")
        // Deterministic: planning again yields the same AlarmKit ID.
        val again = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(rule), exams = listOf(exam)))
        again.alarms.firstOrNull()?.alarmID shouldBe alarm.alarmID
        expect(plan.nextReplanDate == alarm.fireDate, "alarms count as scheduled fire dates")
    }

    @Test fun presetAlarmRuleIsDowngraded() {
        val rules = listOf(F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.alarm, origin = RuleOrigin.preset),
                     F.rule(2, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(120)), tier = DeliveryTier.alarm, origin = RuleOrigin.preset))
        val exams = listOf(F.exam(1, date = "2026-10-08", start = "10:00"))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = rules, exams = exams))
        expect(plan.alarms.isEmpty())
        val short = plan.notifications.firstOrNull { it.ruleID == F.ruleID(1) }!!
        val long = plan.notifications.firstOrNull { it.ruleID == F.ruleID(2) }!!
        short.requestedTier shouldBe DeliveryTier.alarm
        short.effectiveTier shouldBe DeliveryTier.timeSensitive
        short.tierChanges shouldBe listOf(TierChangeReason.presetRuleAlarm)
        long.effectiveTier shouldBe DeliveryTier.standard
        long.tierChanges shouldBe listOf(TierChangeReason.presetRuleAlarm, TierChangeReason.leadTimeTooLong)

        // The policy switch lets preset rules ring.
        val allowed = ReminderPlanner.plan(F.input(
            settings = F.settings(alarms = AlarmPolicy(isEnabled = true, allowsPresetRules = true)), rules = rules, exams = exams))
        allowed.alarms.size shouldBe 2
        expect(allowed.notifications.isEmpty())
    }

    @Test fun alarmsNeedThePolicyAndAvailability() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.alarm, origin = RuleOrigin.user)
        val exams = listOf(F.exam(1, date = "2026-10-08", start = "10:00"))
        val disabled = ReminderPlanner.plan(F.input(rules = listOf(rule), exams = exams))
        expect(disabled.alarms.isEmpty())
        disabled.notifications.map { it.tierChanges } shouldBe listOf(listOf(TierChangeReason.alarmsDisabled))
        disabled.notifications.map { it.effectiveTier } shouldBe listOf(DeliveryTier.timeSensitive)
        val unavailable = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(rule), exams = exams,
                                                       canScheduleAlarms = false))
        expect(unavailable.alarms.isEmpty())
        unavailable.notifications.map { it.tierChanges } shouldBe listOf(listOf(TierChangeReason.alarmsUnavailable))
    }

    @Test fun overrideTierCountsAsAUserChoice() {
        val preset = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)), origin = RuleOrigin.preset)
        val exam = F.exam(1, date = "2026-10-08", start = "10:00", override = ReminderOverride(tier = DeliveryTier.alarm))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(preset), exams = listOf(exam)))
        plan.alarms.size shouldBe 1
        expect(plan.notifications.isEmpty())
    }

    @Test fun alarmSoftLimitFallsBackToNotifications() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.alarm)
        val exams = (1..12).map { F.exam(it, date = "2026-10-${(it + 6).toString().padStart(2, '0')}", start = "09:00") }
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(rule), exams = exams))
        plan.alarms.size shouldBe 10
        expect(plan.alarms.map { it.source } == (1..10).map { ReminderSource.Exam(F.examID(it)) }, "soonest alarms are kept")
        plan.notifications.size shouldBe 2
        expect(plan.notifications.all { it.requestedTier == DeliveryTier.alarm && it.effectiveTier == DeliveryTier.timeSensitive
                                                && it.tierChanges == listOf(TierChangeReason.alarmLimitReached) })
        plan.alarmOverflow shouldBe plan.notifications.map { it.id }.sorted()
        expect(plan.isAlarmSaturated)
        expect(!plan.isSaturated)
        plan.alarmOverflowNotice shouldBe LocalizedText(key = "reminder.notice.alarmLimit", args = listOf(LocalizedArgument.Integer(2)))
        val none = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(rule), exams = exams,
                                                alarmSoftLimit = 0))
        expect(none.alarms.isEmpty())
        none.notifications.size shouldBe 12
    }

    @Test fun followUpsNeverRing() {
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(90)), tier = DeliveryTier.alarm, followUp = FollowUp.AfterMinutes(45))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = listOf(rule),
                                                exams = listOf(F.exam(1, date = "2026-10-08", start = "10:00"))))
        plan.alarms.map { it.localFireTime.time } shouldBe listOf(F.t("08:30"))
        val followUp = plan.notifications.first()
        expect(followUp.isFollowUp)
        followUp.localFireTime.time shouldBe F.t("09:15")
        followUp.effectiveTier shouldBe DeliveryTier.timeSensitive
        followUp.tierChanges shouldBe listOf(TierChangeReason.followUpNeverAlarm)
    }

    // MARK: Quiet hours

    @Test fun quietHoursSpanningMidnight() {
        val quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))
        val cases: List<Triple<String, LocalDateTime, Boolean>> = listOf(
            Triple("23:30", LocalDateTime(date = F.d("2026-10-08"), time = F.t("07:00")), true),
            Triple("22:00", LocalDateTime(date = F.d("2026-10-08"), time = F.t("07:00")), true),
            Triple("21:59", LocalDateTime(date = F.d("2026-10-07"), time = F.t("21:59")), false))
        for ((index, case) in cases.withIndex()) {
            val (offset, expected, moved) = case
            val rule = F.rule(index + 1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t(offset))))
            val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = quiet), rules = listOf(rule),
                                                    tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00"))))))
            val note = plan.notifications.first()
            expect(note.localFireTime == expected, offset)
            expect(note.movedByQuietHours == moved, offset)
        }
        // After midnight inside the window → the same morning; exactly at the end → untouched.
        val morning = F.rule(9, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(0, at = F.t("06:00")), ReminderOffset.DaysBefore(0, at = F.t("07:00"))))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = quiet), rules = listOf(morning),
                                                tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00"))))))
        // 06:00 → 07:00 collides with the 07:00 reminder of the same task: one is kept (deduplicated).
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("07:00"))
        plan.dropped.map { it.reason } shouldBe listOf(DropReason.duplicate)
    }

    @Test fun quietHoursPastTheStartTimeDropTheReminder() {
        val quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))
        val rule = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(30)))
        val early = F.exam(1, date = "2026-10-08", start = "06:45")
        val fine = F.exam(2, date = "2026-10-09", start = "07:30")
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = quiet), rules = listOf(rule), exams = listOf(early, fine)))
        plan.notifications.map { it.source } shouldBe listOf(ReminderSource.Exam(fine.id))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("07:00"))
        val dropped = plan.dropped.first()
        plan.dropped.size shouldBe 1
        dropped.reason shouldBe DropReason.quietHoursAfterDue
        dropped.source shouldBe ReminderSource.Exam(early.id)
        dropped.fireDate shouldBe F.at("2026-10-08", "07:00")
        expect(!dropped.isFollowUp)
    }

    @Test fun dateOnlyItemDroppedWhenQuietHoursPushPastTheDay() {
        val quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(0, at = F.t("23:30"))))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = quiet), rules = listOf(rule),
                                                tasks = listOf(F.task(1, due = TaskDue.Date(F.d("2026-10-08"))))))
        expect(plan.notifications.isEmpty())
        plan.dropped.map { it.reason } shouldBe listOf(DropReason.quietHoursAfterDue)
    }

    @Test fun globalAndRuleQuietHoursChain() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("23:00"))),
                          quiet = QuietHours(start = F.t("06:30"), end = F.t("08:00")))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))),
                                                rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-09"), F.t("12:00"))))))
        val note = plan.notifications.first()
        note.localFireTime shouldBe LocalDateTime(date = F.d("2026-10-09"), time = F.t("08:00"))
        note.fireDate shouldBe Fixture.utc("2026-10-09", "06:00")
    }

    @Test fun ruleQuietHoursApplyWithoutGlobalOnes() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("13:00"))), quiet = QuietHours(start = F.t("12:00"), end = F.t("14:00")))
        val plan = ReminderPlanner.plan(F.input(rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-09"), F.t("12:00"))))))
        plan.notifications.firstOrNull()?.localFireTime?.time shouldBe F.t("14:00")
    }

    @Test fun emptyQuietWindowIsIgnored() {
        val rule = F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("23:00"))))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(quiet = QuietHours(start = F.t("22:00"), end = F.t("22:00"))),
                                                rules = listOf(rule), tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-09"), F.t("12:00"))))))
        plan.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("23:00"))
        expect(plan.notifications.all { !it.movedByQuietHours })
    }

    @Test fun alarmsIgnoreGlobalButHonourRuleQuietHours() {
        val global = F.settings(quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00")), alarms = F.alarmsOn)
        val wakeUp = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(0, at = F.t("06:30"))), tier = DeliveryTier.alarm)
        val exams = listOf(F.exam(1, date = "2026-10-08", start = "08:00"))
        val plan = ReminderPlanner.plan(F.input(settings = global, rules = listOf(wakeUp), exams = exams))
        plan.alarms.map { it.localFireTime.time } shouldBe listOf(F.t("06:30"))
        expect(plan.alarms.all { !it.movedByQuietHours })
        val own = F.rule(1, ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(0, at = F.t("06:30"))), tier = DeliveryTier.alarm,
                         quiet = QuietHours(start = F.t("06:00"), end = F.t("06:45")))
        val moved = ReminderPlanner.plan(F.input(settings = global, rules = listOf(own), exams = exams))
        moved.alarms.map { it.localFireTime.time } shouldBe listOf(F.t("06:45"))
        expect(moved.alarms.all { it.movedByQuietHours })
        // A downgraded alarm request is a notification and honours global quiet hours again.
        val downgraded = ReminderPlanner.plan(F.input(settings = F.settings(quiet = QuietHours(start = F.t("22:00"), end = F.t("07:00"))),
                                                      rules = listOf(wakeUp), exams = exams))
        downgraded.notifications.map { it.localFireTime.time } shouldBe listOf(F.t("07:00"))
    }

    @Test fun quietHoursShiftHandlesDSTGapAtTheWindowEnd() {
        // Window ends at 02:30, which does not exist on 2027-03-28 in Bratislava → shifted to 03:30 CEST.
        val window = QuietHours(start = F.t("01:00"), end = F.t("02:30"))
        val (fire, moved) = QuietHoursShift.apply(F.at("2027-03-28", "01:15"), windows = listOf(window), context = F.bratislava)
        expect(moved)
        fire shouldBe Fixture.utc("2027-03-28", "01:30")
        F.bratislava.local(from = fire).time shouldBe F.t("03:30")
    }

    @Test fun quietHoursShiftHandlesTheRepeatedFallBackHour() {
        // New York 2026-11-01: 01:00–02:00 happens twice. 01:10 EST (06:10Z, the second pass) is inside a
        // 01:00–01:30 window; its end must be 01:30 EST (06:30Z), not the already-past 01:30 EDT (05:30Z).
        val window = QuietHours(start = F.t("01:00"), end = F.t("01:30"))
        val (second, movedSecond) = QuietHoursShift.apply(Fixture.utc("2026-11-01", "06:10"), windows = listOf(window), context = F.newYork)
        expect(movedSecond)
        second shouldBe Fixture.utc("2026-11-01", "06:30")
        val (first, movedFirst) = QuietHoursShift.apply(Fixture.utc("2026-11-01", "05:10"), windows = listOf(window), context = F.newYork)
        expect(movedFirst)
        first shouldBe Fixture.utc("2026-11-01", "05:30")
    }

    @Test fun quietHoursCoveringTheWholeDayTerminate() {
        val windows = listOf(QuietHours(start = F.t("00:00"), end = F.t("12:00")), QuietHours(start = F.t("12:00"), end = F.t("00:00")))
        val start = F.at("2026-10-08", "09:00")
        val (fire, moved) = QuietHoursShift.apply(start, windows = windows, context = F.bratislava)
        expect(moved)
        expect(fire > start)
    }
}
