package sk.simondev.tabula.core.reminders

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.PlannerFixture as F
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*

/** Hashing, identifiers, sources, actions, categories, l10n keys and Codable round trips. */
class ReminderSupportTypesTests {
    @Test fun fnv1a64KnownVectors() {
        StableHash.fnv1a64("") shouldBe 0xCBF2_9CE4_8422_2325uL
        StableHash.fnv1a64("a") shouldBe 0xAF63_DC4C_8601_EC8CuL
        StableHash.fnv1a64("foobar") shouldBe 0x8594_4171_F739_67E8uL
        StableHash.hex(0xAF63_DC4C_8601_EC8CuL) shouldBe "af63dc4c8601ec8c"
        StableHash.hex(1uL) shouldBe "0000000000000001"
    }

    @Test fun derivedUUIDIsDeterministicVersion8() {
        val a = StableHash.uuid("r1|exam/X|rule|m30|2026-10-08T08:00")
        a shouldBe StableHash.uuid("r1|exam/X|rule|m30|2026-10-08T08:00")
        expect(a != StableHash.uuid("r1|exam/X|rule|m31|2026-10-08T08:00"))
        a.version() shouldBe 8
        a.variant() shouldBe 2
    }

    @Test fun reminderIDFormat() {
        val id = ReminderID.make(key = "x")
        id.rawValue shouldBe ("rem." + StableHash.hex(StableHash.fnv1a64("x")))
        id.toString() shouldBe id.rawValue
        expect(ReminderID.isPlannerID(id.rawValue))
        for (bad in listOf("rem.", "rem.0123456789ABCDEF", "rem.0123456789abcde", "rem.0123456789abcdefa", "x.0123456789abcdef",
                    "rem.0123456789abcdeg")) {
            expect(!ReminderID.isPlannerID(bad), "${bad}")
        }
        expect(ReminderID("rem.1") < ReminderID("rem.2"))
    }

    @Test fun reminderSourceRawValueRoundTrips() {
        val sources: List<ReminderSource> = listOf(ReminderSource.Task(F.taskID(1)), ReminderSource.Exam(F.examID(2)),
                                         ReminderSource.Lesson(OccurrenceID.lesson(F.id(3, ns = F.lessonNS), on = F.d("2026-10-07"))),
                                         ReminderSource.Lesson(OccurrenceID.oneOff(F.id(4, ns = 0x2C07))), ReminderSource.PackTonight(F.d("2026-10-07")))
        for (source in sources) {
            ReminderSource.parse(source.rawValue) shouldBe source
            Fixture.roundTrip(ReminderSource, source) shouldBe source
        }
        sources[0].rawValue shouldBe "task/00002C02-0000-4000-8000-000000000001"
        sources[2].rawValue shouldBe "lesson/lesson:00002C05-0000-4000-8000-000000000003:2026-10-07"
        sources[4].rawValue shouldBe "packTonight/2026-10-07"
        sources.map { it.isCompletable } shouldBe listOf(true, true, false, false, false)
        for (bad in listOf("", "task", "task/nope", "exam/", "lesson/", "packTonight/2026-13-01", "other/x")) {
            expect(ReminderSource.parse(bad) == null, "${bad}")
        }
        expectThrows<DecodingError> { Fixture.decode(ReminderSource, "\"task/nope\"") }
    }

    @Test fun actionsAndCategories() {
        ReminderCategory.task.actions shouldBe listOf(ReminderAction.markDone, ReminderAction.snoozeOneHour, ReminderAction.snoozeTomorrow)
        ReminderCategory.exam.actions shouldBe listOf(ReminderAction.markDone, ReminderAction.snoozeOneHour, ReminderAction.snoozeTomorrow)
        expect(ReminderCategory.lesson.actions.isEmpty())
        ReminderCategory.packTonight.actions shouldBe listOf(ReminderAction.snoozeOneHour)
        ReminderAction.markDone.l10nKey shouldBe "reminder.action.markDone"
        ReminderAction.snoozeTomorrow.rawValue shouldBe "tabula.action.snoozeTomorrow"
        ReminderCategory.task.rawValue shouldBe "tabula.reminder.task"
    }

    @Test fun snoozeDates() {
        val now = Fixture.utc("2026-10-24", "21:30") // 23:30 CEST, the night before fall-back
        ReminderAction.markDone.snoozeDate(now = now, context = F.bratislava) shouldBe null
        ReminderAction.snoozeOneHour.snoozeDate(now = now, context = F.bratislava) shouldBe now.plusSeconds(3600)
        expect(ReminderAction.snoozeTomorrow.snoozeDate(now = now, context = F.bratislava) == Fixture.utc("2026-10-25", "06:00"), "07:00 CET")
        ReminderAction.snoozeTomorrow.snoozeDate(now = now, context = F.bratislava, tomorrowAt = F.t("09:15")) shouldBe Fixture.utc("2026-10-25", "08:15")
    }

    @Test fun l10nKeysAreUniqueAndCoverEverythingEmitted() {
        val keys = ReminderL10n.allKeys
        keys.toSet().size shouldBe keys.size
        keys.size shouldBe 46
        expect(keys.all { it.startsWith("reminder.") })
        val maths = F.subject(1, "Math")
        val lessons = listOf(F.lesson(1, date = "2026-10-08", start = "08:00", end = "08:45", subject = maths, room = "1", bring = listOf("x")),
                       F.lesson(2, date = "2026-10-12", start = "08:00", end = "08:45", subject = maths, bring = listOf("y")))
        val offsets: List<ReminderOffset> = listOf(ReminderOffset.DaysBefore(4, at = F.t("18:00")), ReminderOffset.DaysBefore(1, at = F.t("18:00")), ReminderOffset.MinutesBefore(10))
        val rules = listOf(F.rule(1, ReminderTarget.homework, offsets, followUp = FollowUp.AfterMinutes(5)), F.rule(2, ReminderTarget.exam, offsets, followUp = FollowUp.AfterMinutes(5)),
                     F.rule(3, ReminderTarget.lesson, offsets), F.rule(4, ReminderTarget.packTonight, offsets))
        val plan = ReminderPlanner.plan(F.input(
            rules = rules,
            tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-12"), F.t("12:00"))), F.task(2, due = TaskDue.Date(F.d("2026-10-12")))),
            exams = listOf(F.exam(1, date = "2026-10-12", start = "12:00", room = "A"), F.exam(2, date = "2026-10-12")),
            lessons = lessons, packTonight = PackTonightDay.days(from = lessons)))
        val emitted = plan.plannerContentKeys
        emitted - keys.toSet() shouldBe emptySet()
        expect(emitted.size >= 20)
    }

    @Test fun planRoundTripsThroughCanonicalJSON() {
        val rules = listOf(F.rule(1, ReminderTarget.homework, listOf(ReminderOffset.DaysBefore(1, at = F.t("17:00"))), followUp = FollowUp.AfterMinutes(30)),
                     F.rule(2, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(60)), tier = DeliveryTier.alarm), F.rule(3, ReminderTarget.exam, listOf(ReminderOffset.MinutesBefore(-1))))
        val plan = ReminderPlanner.plan(F.input(settings = F.settings(alarms = F.alarmsOn), rules = rules,
                                                tasks = listOf(F.task(1, due = TaskDue.DateTime(F.d("2026-10-08"), F.t("08:00")))),
                                                exams = listOf(F.exam(1, date = "2026-10-09", start = "09:00")), alarmSoftLimit = 0))
        expect(!plan.notifications.isEmpty())
        expect(!plan.dropped.isEmpty())
        expect(!plan.alarmOverflow.isEmpty())
        Fixture.roundTrip(ReminderPlan, plan) shouldBe plan
        val json = Fixture.json(plan.notifications[0])
        expect(json.contains("\"id\":\"rem."))
        expect(json.contains("\"source\":\"task/"))
    }

    @Test fun tierAndDropReasonKeys() {
        TierChangeReason.leadTimeTooLong.l10nKey shouldBe "reminder.tierChange.leadTimeTooLong"
        DropReason.quietHoursAfterDue.l10nKey shouldBe "reminder.dropped.quietHoursAfterDue"
        TierChangeReason.entries.size shouldBe 8
        DropReason.entries.size shouldBe 6
    }
}
