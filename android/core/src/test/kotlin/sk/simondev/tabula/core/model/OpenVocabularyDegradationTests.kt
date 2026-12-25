package sk.simondev.tabula.core.model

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
import sk.simondev.tabula.core.presets.ProfilePreset

/** Unknown values round-trip byte for byte and degrade as documented in DOMAIN_MODEL §5. */
class OpenVocabularyDegradationTests {
    companion object {
        val futureFollowUp = jsonObject("kind" to "atLessonEnd", "lesson" to 2)
        val futureDue = jsonObject("kind" to "week", "week" to "2026-W42")
        val futureValidity = jsonObject("from" to 1, "kind" to "cycleRange")

        class FutureDatabase(val db: TabulaDatabase, val lessonID: EntityID<Lesson>, val taskID: EntityID<TaskItem>)

        /** `Fixture.fullDatabase()` with one unknown value per opened type. */
        fun futureDatabase(): FutureDatabase {
            val base = Fixture.fullDatabase()
            val task = base.tasks.first { !it.isCompleted }
            val lesson = base.lessons.first { it.validity == LessonValidity.Always && it.timetableID == base.timetables[0].id }
            val db = base.copy(
                settings = base.settings.copy(
                    profile = UserProfile("teacher"), hourCycle = HourCycle("h10"), appearance = Appearance("highContrast"),
                ),
                timetables = base.timetables.with(0) { copy(density = Density("spacious")) },
                reminderRules = base.reminderRules.with(0) { copy(tier = DeliveryTier("critical"), followUp = FollowUp.Unknown(futureFollowUp)) },
                tasks = base.tasks.withFirst({ it.id == task.id }) { copy(due = TaskDue.Unknown(futureDue)) },
                lessons = base.lessons.withFirst({ it.id == lesson.id }) { copy(validity = LessonValidity.Unknown(futureValidity)) },
            )
            return FutureDatabase(db, lesson.id, task.id)
        }
    }

    @Test fun unknownValuesRoundTripByteForByte() {
        val future = futureDatabase()
        val text = String(future.db.encoded())
        val decoded = TabulaDatabase.decode(future.db.encoded())
        String(decoded.encoded()) shouldBe text
        decoded shouldBe future.db.canonicalized()
        for (raw in listOf(
            """"profile":"teacher"""", """"hourCycle":"h10"""", """"appearance":"highContrast"""", """"density":"spacious"""",
            """"tier":"critical"""", """"followUp":{"kind":"atLessonEnd","lesson":2}""", """"due":{"kind":"week","week":"2026-W42"}""",
            """"validity":{"from":1,"kind":"cycleRange"}""",
        )) expect(raw in text, raw)
        decoded.lessons.first { it.id == future.lessonID }.validity.isKnown shouldBe false
        decoded.tasks.first { it.id == future.taskID }.due?.date shouldBe null
        // A known kind with a malformed payload stays a decoding error (never silently "unknown").
        expectThrows<DecodingError> { Fixture.decode(TaskDue, """{"kind":"date"}""") }
        expectThrows<DecodingError> { Fixture.decode(LessonValidity, """{"kind":"range"}""") }
        Fixture.decode(LessonValidity, "[1]") shouldBe LessonValidity.Unknown(jsonOf(listOf(1)))
        Fixture.decode(TaskDue, """{"date":"2026-10-08"}""") shouldBe TaskDue.Unknown(jsonObject("date" to "2026-10-08"))
    }

    @Test fun validationReportsEveryUnknownValue() {
        val future = futureDatabase()
        val unknown = future.db.validate().filter { it.code == ValidationIssue.Code.unknownValue }
        fun issue(type: EntityType, field: String) = unknown.first { it.entityType == type && it.field == field }
        for (field in listOf("profile", "hourCycle", "appearance")) issue(EntityType.settings, field).severity shouldBe ValidationIssue.Severity.info
        issue(EntityType.timetable, "density").value shouldBe "spacious"
        issue(EntityType.reminderRule, "tier").value shouldBe "critical"
        issue(EntityType.reminderRule, "followUp").value shouldBe "atLessonEnd"
        issue(EntityType.task, "due").entityID shouldBe future.taskID.uuid
        // Hiding a lesson is worth a warning, not just an info.
        issue(EntityType.lesson, "validity").severity shouldBe ValidationIssue.Severity.warning
        issue(EntityType.lesson, "validity").entityID shouldBe future.lessonID.uuid
        expect(future.db.isValid, "unknown values are never errors")
    }

    @Test fun effectiveValuesFallBackToSafeDefaults() {
        UserProfile("teacher").effective shouldBe UserProfile.other
        ProfilePreset.of(UserProfile("teacher")) shouldBe ProfilePreset.other
        UserProfile.university.effective shouldBe UserProfile.university
        expect(Density("spacious").effective == Density.comfortable && Density.compact.effective == Density.compact)
        expect(Appearance("highContrast").effective == Appearance.auto && Appearance.dark.effective == Appearance.dark)
        expect(HourCycle("h10").effective == HourCycle.auto && HourCycle.h12.effective == HourCycle.h12)
        val critical = DeliveryTier("critical")
        expect(critical.effective == DeliveryTier.standard && !critical.isKnown)
        // Order: by the effective rank, ties by raw value.
        expect(critical < DeliveryTier.timeSensitive && critical < DeliveryTier.standard && critical.compareTo(critical) == 0)
        listOf(DeliveryTier.alarm, DeliveryTier.standard, critical, DeliveryTier.timeSensitive).sorted() shouldBe
            listOf(critical, DeliveryTier.standard, DeliveryTier.timeSensitive, DeliveryTier.alarm)
    }
}
