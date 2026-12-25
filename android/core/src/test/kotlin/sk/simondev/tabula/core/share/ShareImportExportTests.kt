package sk.simondev.tabula.core.share

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.*

class ShareImportExportTests {
    @Test fun previewSummarisesThePayload() {
        val envelope = ShareExport.encode(ShareFixture.secondary(), timetableID = ShareFixture.secondaryTimetableID,
                                              includeTasks = true).first
        val preview = ShareImport.preview(envelope.text)
        preview.timetableName shouldBe "3.A Gymnázium"
        preview.emoji shouldBe "🏫"
        preview.subjectCount shouldBe 14
        preview.lessonCount shouldBe 32
        preview.bellScheduleCount shouldBe 2
        preview.termCount shouldBe 2
        preview.breakCount shouldBe 6
        expect(preview.includesTasks)
        preview.taskCount shouldBe 3
        preview.examCount shouldBe 1
        expect(preview.warnings.isEmpty())
        (preview.rotation as RotationScheme.WeekCycle).cycle.labels shouldBe listOf("A", "B")

        val without = ShareExport.encode(ShareFixture.secondary(), timetableID = ShareFixture.secondaryTimetableID,
                                             includeTasks = false).first
        val plain = ShareImport.preview(without.text)
        expect(!plain.includesTasks)
        plain.taskCount shouldBe 0
        plain.examCount shouldBe 0

        // "Include tasks" with nothing to include still says so.
        var empty = ShareFixture.minimalPayload()
        empty = empty.copy(includesTasks = true)
        expect(ShareImport.preview(ShareCodec.decode(ShareCodec.encode(empty).text)).includesTasks)
    }

    @Test fun materializeCreatesFreshEntitiesAndNeverReusesIDs() {
        val source = ShareFixture.secondary()
        val payload = ShareFixture.payload(source, ShareFixture.secondaryTimetableID, includeTasks = true)
        val ids = SequentialIDGenerator(namespace = 0x1234)
        val clock = TestClock(node = 0xABCDu)
        val imported = ShareImport.materialize(payload, ids = ids, clock = clock, now = Fixture.now, sortIndex = 3)

        val sourceIDs = source.timetables.map { it.id.uuid } + source.subjects.map { it.id.uuid } + source.lessons.map { it.id.uuid } +
                            source.bellSchedules.map { it.id.uuid } + source.terms.map { it.id.uuid } + source.breaks.map { it.id.uuid } +
                            source.tasks.map { it.id.uuid } + source.exams.map { it.id.uuid }.toSet()
        expect(imported.allIDs.none { it in sourceIDs })
        imported.allIDs.toSet().size shouldBe imported.allIDs.size
        val periodIDs = imported.bellSchedules.flatMap { it.periods.map { it.id } }
        periodIDs.toSet().size shouldBe 10 // shared across the two schedules (period-ID convention)
        imported.bellSchedules[0].periods.map { it.id } shouldBe imported.bellSchedules[1].periods.map { it.id }

        // Everything belongs to the new timetable, breaks included (never global).
        val tt = imported.timetable.id
        expect(imported.subjects.all { it.timetableID == tt })
        expect(imported.lessons.all { it.timetableID == tt })
        expect(imported.breaks.all { it.timetableID == tt })
        expect(imported.tasks.all { it.timetableID == tt && it.completedAt == null && it.attachments.isEmpty() })
        imported.timetable.sortIndex shouldBe 3

        // Fresh metadata: live, created now by the injected clock, strictly increasing in generation order.
        val metas = listOf(imported.timetable.meta) + imported.bellSchedules.map { it.meta } + imported.subjects.map { it.meta } +
            imported.terms.map { it.meta } + imported.breaks.map { it.meta } + imported.lessons.map { it.meta }
        expect(metas.all { !it.isDeleted && it.createdAt == it.updatedAt && it.fieldClocks.isEmpty() })
        expect(metas.all { it.createdAt.node == 0xABCDuL && it.createdAt.physicalMillis == TabulaJSON.milliseconds(Fixture.now) })
        expect(metas.zip(metas.drop(1)).all { (a, b) -> a.createdAt < b.createdAt })

        // References resolve to the new entities.
        val subjectIDs = imported.subjects.map { it.id }.toSet()
        expect(imported.lessons.all { subjectIDs.contains(it.subjectID) })
        imported.tasks[1].linkedLesson?.lessonID shouldBe imported.lessons[1].id
        imported.tasks[0].subtasks.map { it.title } shouldBe listOf("Osnova", "Koncept")
        imported.tasks[0].subtasks.map { it.sortIndex } shouldBe listOf(0, 1)
    }

    @Test fun materializeIsDeterministic() {
        val payload = ShareFixture.payload(ShareFixture.university(), ShareFixture.universityTimetableID, includeTasks = true)
        fun run(): ShareImportedTimetable {
            val ids = SequentialIDGenerator(namespace = 9)
            val clock = TestClock()
            return ShareImport.materialize(payload, ids = ids, clock = clock, now = Fixture.now)
        }
        run() shouldBe run()
    }

    @Test fun insertingNeverOverwrites() {
        val existing = Fixture.fullDatabase()
        val payload = ShareFixture.payload(ShareFixture.secondary(), ShareFixture.secondaryTimetableID, includeTasks = true)
        val ids = SequentialIDGenerator(namespace = 0x77)
        val clock = TestClock()
        val imported = ShareImport.materialize(payload, ids = ids, clock = clock, now = Fixture.now)
        val merged = imported.inserted(into = existing)
        merged.timetables.size shouldBe (existing.timetables.size + 1)
        merged.subjects.size shouldBe (existing.subjects.size + 14)
        merged.lessons.size shouldBe (existing.lessons.size + 32)
        merged.subjects.take(existing.subjects.size).toList() shouldBe existing.subjects
        merged.lessons.take(existing.lessons.size).toList() shouldBe existing.lessons
        merged.settings shouldBe existing.settings
        merged.overrides shouldBe existing.overrides
        merged.reminderRules shouldBe existing.reminderRules
        expect(merged.validate().filter { it.severity == ValidationIssue.Severity.error }.isEmpty())

        // Importing the same share twice creates a second, independent copy.
        val again = ShareImport.materialize(payload, ids = ids, clock = clock, now = Fixture.now)
        val twice = again.inserted(into = merged)
        twice.timetables.size shouldBe (existing.timetables.size + 2)

        // An ID generator that collides with existing data inserts nothing.
        val colliding = SequentialIDGenerator(namespace = 0xF1) // the namespace of Fixture.fullDatabase()
        val clash = ShareImport.materialize(payload, ids = colliding, clock = clock, now = Fixture.now)
        failsWith(ShareError.IdCollision) { clash.inserted(into = existing) }
    }

    @Test fun materializeRevalidates() {
        var payload = ShareFixture.minimalPayload()
        payload = payload.copy(lessons = payload.lessons.with(0) { copy(subject = 5) })
        val ids = SequentialIDGenerator()
        val clock = TestClock()
        failsWith(ShareError.DanglingReference(path = "l[0].s")) {
            ShareImport.materialize(payload, ids = ids, clock = clock, now = Fixture.now)
        }
        failsWith(ShareError.DanglingReference(path = "l[0].s")) { ShareImport.preview(payload) }
    }

    // MARK: Export sanitising

    @Test fun exportCleansAndShortensHostileText() {
        var db = ShareFixture.secondary()
        db = db.copy(subjects = db.subjects.with(0) { copy(name = "Mat\u202Ehematika\u0000\u001B[0m") })
        db = db.copy(subjects = db.subjects.with(1) { copy(name = "A".repeat(10_000)) })
        db = db.copy(subjects = db.subjects.with(2) { copy(name = "a".repeat(99) + "👩‍🔬") }) // the emoji (3 scalars) would exceed 100
        db = db.copy(subjects = db.subjects.with(3) { copy(shortName = "Line\nbreak") })
        db = db.copy(subjects = db.subjects.with(4) { copy(notes = "Windows\r\nline\rendings\u2028and\ttabs") })
        db = db.copy(subjects = db.subjects.with(5) { copy(colorName = TextValue.Key("palette.neon.color.glow")) })
        db = db.copy(subjects = db.subjects.with(6) { copy(symbol = SubjectSymbol.SystemImage("Not A Symbol")) })
        db = db.copy(subjects = db.subjects.with(7) { copy(symbol = SubjectSymbol.Emoji("😀".repeat(20))) })
        db = db.copy(lessons = db.lessons.with(0) { copy(bringList = (0 until 60).map { "Item ${it}" }) })
        db = db.copy(lessons = db.lessons.with(1) { copy(lessonType = LessonType("lab work")) }) // not a vocabulary-shaped value
        db = db.copy(timetables = db.timetables.with(0) { copy(rotation = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 5), labels = listOf("A", "B")))) })

        val result = ShareExport.makePayload(db, timetableID = ShareFixture.secondaryTimetableID, includeTasks = false)
        val payload = result.payload
        result.warnings shouldBe listOf(ShareWarning.TextShortened(count = 2), ShareWarning.CharactersRemoved(count = 3), ShareWarning.ListsShortened(count = 1),
                                    ShareWarning.ValuesDropped(count = 4))
        val names = payload.subjects.map { it.name }
        expect(names.contains("Mathematika[0m"))
        expect(names.contains("A".repeat(100)))
        expect(names.contains("a".repeat(99)))
        expect(payload.subjects.any { it.shortName == "Line break" })
        expect(payload.subjects.any { it.notes == "Windows\nline\nendings\nand\ttabs" })
        expect(payload.subjects.all { it.colorName != TextValue.Key("palette.neon.color.glow") })
        expect(payload.lessons.any { it.bringList.size == 50 })
        (payload.timetable.rotation as RotationScheme.WeekCycle).cycle.anchor shouldBe WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 1) // 5 mod 2: same weeks
        // What export produces always imports.
        ShareCodec.decode(ShareCodec.encode(payload).text) shouldBe payload
    }

    @Test fun exportRefusesTooLargeCollections() {
        var db = ShareFixture.secondary()
        val lesson = db.lessons[0]
        db = db.copy(lessons = List(2001) { lesson.copy(id = EntityID.parse("11110000-0000-4000-8000-${it.toString(16).padStart(12, '0')}")!!) })
        failsWith(ShareError.TooMany(ShareCollection.lessons, count = 2001)) {
            ShareExport.makePayload(db, timetableID = ShareFixture.secondaryTimetableID, includeTasks = false)
        }
        ShareError.TooMany(ShareCollection.lessons, count = 2001).text.args shouldBe listOf(LocalizedArgument.Integer(2000))
    }

    @Test fun exportOfTheStageOneFullDatabase() {
        val db = Fixture.fullDatabase()
        val school = ShareExport.makePayload(db, timetableID = db.timetables[0].id, includeTasks = true)
        expect(school.warnings.isEmpty())
        school.payload.subjects.size shouldBe 2              // Matematika, Fyzika (Algebra belongs to College)
        school.payload.breaks.map { it.name } shouldBe listOf("Christmas", "Exams") // the global break and the timetable's own
        school.payload.tasks.map { it.title } shouldBe listOf("Úloha 3") // "Buy pens" is completed and has no timetable
        school.payload.exams.map { it.title } shouldBe listOf("Písomka")
        (school.payload.timetable.timeStructure as ShareTimeStructure.BellSchedule).perWeekday.keys.sorted() shouldBe listOf(Weekday.friday)
        val college = ShareExport.makePayload(db, timetableID = db.timetables[1].id, includeTasks = true)
        college.payload.lessons.map { it.day } shouldBe listOf(DayKey.CycleDay(1), DayKey.CycleDay(2))
        expect(college.payload.tasks.isEmpty())
        expect(college.payload.exams.isEmpty())
    }
}
