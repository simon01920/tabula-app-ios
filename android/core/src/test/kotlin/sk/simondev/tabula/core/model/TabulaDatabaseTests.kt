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

class TabulaDatabaseTests {
    @Test fun schemaVersionIsOne() {
        TabulaDatabase.currentSchemaVersion shouldBe 1
        TabulaDatabase.currentSchemaVersion shouldBe TimetableCoreInfo.schemaVersion
        Fixture.fullDatabase().schemaVersion shouldBe 1
    }

    @Test fun fullDatabaseRoundTripsAndIsCanonical() {
        val db = Fixture.fullDatabase()
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded shouldBe db.canonicalized()
        String(decoded.encoded()) shouldBe String(db.encoded()) // decode → encode is byte-stable
        TabulaDatabase.decode(db.encoded(pretty = true)) shouldBe decoded
    }

    @Test fun encodingIsDeterministicUnderPermutation() {
        val original = Fixture.fullDatabase()
        val reference = String(original.encoded())
        val rng = TestRNG(99)
        repeat(25) {
            val db = original.copy(
                timetables = original.timetables.shuffled(rng).map { it.copy(enabledDays = it.enabledDays.shuffled(rng).toCollection(LinkedHashSet())) },
                subjects = original.subjects.shuffled(rng), bellSchedules = original.bellSchedules.shuffled(rng),
                lessons = original.lessons.shuffled(rng), terms = original.terms.shuffled(rng), breaks = original.breaks.shuffled(rng),
                overrides = original.overrides.shuffled(rng),
                tasks = original.tasks.shuffled(rng).map { it.copy(subtasks = it.subtasks.shuffled(rng), attachments = it.attachments.shuffled(rng)) },
                exams = original.exams.shuffled(rng), reminderRules = original.reminderRules.shuffled(rng),
            )
            String(db.encoded()) shouldBe reference
            db.canonicalized() shouldBe original.canonicalized()
        }
    }

    @Test fun entityArraysAreSortedByID() {
        val lessons = (Fixture.fullDatabase().toJSON()["lessons"] as JSONValue.Array).items
        val ids = lessons.mapNotNull { it["id"]?.stringValue }
        expect(ids.size == lessons.size && ids == ids.sorted())
    }

    @Test fun missingArraysDecodeAsEmpty() {
        val db = TabulaDatabase.decode("""{"schemaVersion":1,"settings":${json(AppSettings(meta = Fixture.meta()))}}""".toByteArray())
        expect(db.timetables.isEmpty() && db.lessons.isEmpty() && db.reminderRules.isEmpty())
        db.settings.id shouldBe AppSettings.singletonID
        db.validate() shouldBe emptyList()
    }

    @Test fun otherSchemaVersionsStillDecode() {
        TabulaDatabase.decode(Fixture.fullDatabase().copy(schemaVersion = 2).encoded()).schemaVersion shouldBe 2
    }

    @Test fun datesAreIntegerMilliseconds() {
        val tree = Fixture.fullDatabase().toJSON()
        TabulaJSON.milliseconds(Fixture.now) shouldBe 1_791_280_800_000 // 2026-10-06T10:00:00Z
        tree["settings"]?.get("onboardingCompletedAt") shouldBe JSONValue.Integer(1_791_280_800_000)
        expect((tree["tasks"] as JSONValue.Array).items.any { it["completedAt"] == JSONValue.Integer(1_759_750_000_123) })
    }

    /** An older app must preserve values it does not know. */
    @Test fun unknownValuesSurviveDecodeAndReencode() {
        var tree: JSONValue = Fixture.fullDatabase().toJSON()
        fun patch(collection: String, field: String, value: Any) {
            tree = SyncJSONPatch.set(tree, listOf(collection, 0, field), jsonOf(value))
        }
        patch("overrides", "change", jsonObject("kind" to "swapRooms", "roomA" to "101", "roomB" to "B2", "weights" to listOf(1, 2.5, true, JSONValue.Null)))
        patch("lessons", "lessonType", "colloquium")
        patch("reminderRules", "offsets", listOf(jsonObject("kind" to "weekdayBefore", "weekday" to 3), jsonObject("kind" to "minutesBefore", "minutes" to 10)))
        patch("timetables", "fieldVisibility", listOf("onlineLink", "room"))
        patch("timetables", "defaultView", "kanban")
        val input = TabulaJSON.encode(tree)

        val db = TabulaDatabase.decode(input)
        expect(db.overrides.any { it.change.isUnknown })
        expect(db.lessons.any { it.lessonType == LessonType("colloquium") })
        expect(db.reminderRules.any { rule -> rule.offsets.any { it is ReminderOffset.Unknown } })
        expect(db.timetables.any { it.fieldVisibility.isVisible(LessonField("onlineLink")) })
        String(db.encoded()) shouldBe String(input)

        val infos = db.validate().filter { it.code == ValidationIssue.Code.unknownValue }
        infos.size shouldBe 5
        expect(infos.all { it.severity == ValidationIssue.Severity.info })
        infos.mapNotNull { it.value }.toSet() shouldBe setOf("swapRooms", "colloquium", "weekdayBefore", "onlineLink", "kanban")
        expect(db.isValid)
    }
}
