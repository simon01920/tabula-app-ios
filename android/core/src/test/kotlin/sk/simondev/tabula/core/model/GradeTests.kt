package sk.simondev.tabula.core.model

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.ShareExport
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.schedule.AbsenceFixture as F

/** Student tools (DOMAIN_MODEL Appendix D): grades, revision sessions and the quiet switch in the stored data. */
class StudentToolsModelTests {
    companion object {
        fun grade(
            n: Int, value: Int, weight: Int = 100, subject: EntityID<Subject> = F.math, date: String = "2026-10-05", exam: EntityID<Exam>? = null,
            meta: EntityMeta = Fixture.meta(),
        ) = Grade(SyncFixture.id(n.toLong(), 0x6D), meta, F.tt, subject, "Test $n", value, weight, date(date), exam)

        fun session(
            n: Int, exam: EntityID<Exam>, due: String = "2026-10-08", end: String = "15:45", minutes: Int? = 45, done: Boolean = false,
        ) = TaskItem(
            SyncFixture.id(n.toLong(), 0x6E), Fixture.meta(), "Topic", TaskKind.study, F.math, F.tt, TaskDue.DateTime(date(due), time(end)),
            completedAt = if (done) Fixture.now else null, examID = exam, durationMinutes = minutes,
        )

        val exam = Exam(SyncFixture.id(1, 0x6F), Fixture.meta(), F.tt, F.math, "Algebra", date = date("2026-10-20"))

        fun filled(): TabulaDatabase = F.database().let {
            it.copy(
                exams = listOf(exam), grades = listOf(grade(2, 150, weight = 200), grade(1, 300, exam = exam.id)),
                tasks = listOf(session(1, exam.id)), settings = it.settings.copy(quietDuringLessons = true),
            )
        }
    }

    @Test fun oldStoresKeepTheirBytes() {
        val bytes = Fixture.fullDatabase().encoded()
        for (key in listOf("grades", "examID", "durationMinutes", "quietDuringLessons")) expect(key !in String(bytes), key)
        String(TabulaDatabase.decode(bytes).encoded()) shouldBe String(bytes)
    }

    @Test fun everythingRoundTripsWithUnknownFields() {
        val unknown = UnknownFieldsBuilder()
        val filled = filled()
        unknown.set(EntityUnknownFields(mapOf("colour" to JSONValue.Text("blue"))), EntityType.grade, filled.grades[0].id.uuid)
        val db = filled.copy(unknownFields = unknown.build(emptyMap()))
        val bytes = db.encoded()
        val text = String(bytes)
        expect("\"colour\":\"blue\"" in text && "\"quietDuringLessons\":true" in text)
        expect("\"valueHundredths\":150,\"weightHundredths\":200" in text)
        val decoded = TabulaDatabase.decode(bytes)
        decoded shouldBe db.canonicalized()
        decoded.grades.map { it.valueHundredths } shouldBe listOf(300, 150)
        String(decoded.encoded()) shouldBe text
        db.validate().filter { it.severity != ValidationIssue.Severity.info } shouldBe emptyList()
    }

    @Test fun recordsTravelThroughBackupAndCloud() {
        val db = filled()
        BackupArchive.liveCounts(db)["grade"] shouldBe 2
        val batch = CloudRecordBatch(db.cloudRecords())
        expect(batch.rejected.isEmpty() && batch.database.grades.size == 2)
        batch.database.tasks.first().examID shouldBe exam.id
        val clock = HybridLogicalClock(9u).also { it.receive(db.latestTimestamp, Fixture.now) }
        val replaced = BackupRestore.apply(F.database(), db, BackupRestore.Mode.replace, clock, Fixture.now)
        expect(replaced.grades.size == 2 && replaced.grades.all { it.isDeleted })
    }

    /** Android only: a backup written before grades existed has no count for them. */
    @Test fun oldBackupsStillOpen() {
        val text = String(BackupArchive.make(from = F.database(), createdAt = Fixture.now).encoded())
        val old = text.replace("\"grade\":0,", "")
        expect(old != text)
        val archive = BackupArchive.decode(old.toByteArray())
        archive.database() shouldBe F.database().canonicalized()
    }

    @Test fun gradesOfTwoDevicesMerge() {
        val base = filled()
        fun clock(node: ULong) = HybridLogicalClock(node).also { it.receive(base.latestTimestamp, Fixture.now) }
        val clockA = clock(1u)
        val clockB = clock(2u)
        // A changes the value and adds one, B changes the weight of the same grade and adds another.
        val old = base.grades[0]
        val a = base.copy(
            grades = listOf(MutationStamper.stamp(old, old.copy(valueHundredths = 100), clockA, Fixture.now), base.grades[1]) +
                grade(3, 200, meta = EntityMeta.created(at = clockA.tick(Fixture.now))),
        )
        val b = base.copy(
            grades = listOf(MutationStamper.stamp(old, old.copy(weightHundredths = 300), clockB, Fixture.now), base.grades[1]) +
                grade(4, 250, meta = EntityMeta.created(at = clockB.tick(Fixture.now))),
        )
        val merged = SyncMerge.merge(a, b)
        merged shouldBe SyncMerge.merge(b, a)
        merged.grades.size shouldBe 4
        val edited = merged.grades.first { it.id == old.id }
        expect(edited.valueHundredths == 100 && edited.weightHundredths == 300)
    }

    @Test fun validationReportsBadValues() {
        val issues = filled().copy(
            grades = listOf(
                grade(1, -1), grade(2, 100, weight = 0), grade(3, 100, subject = SyncFixture.id(99)), grade(4, 100, exam = SyncFixture.id(98)),
            ),
            tasks = listOf(session(1, SyncFixture.id(98), minutes = 601)),
        ).validate()
        fun severity(type: EntityType, field: String) = issues.firstOrNull { it.entityType == type && it.field == field }?.severity
        val error = ValidationIssue.Severity.error
        val warning = ValidationIssue.Severity.warning
        expect(severity(EntityType.grade, "valueHundredths") == error && severity(EntityType.grade, "weightHundredths") == error)
        // Soft: a record that syncs before its subject or exam must not make the merge fail.
        expect(severity(EntityType.grade, "subjectID") == warning && severity(EntityType.grade, "examID") == warning)
        expect(severity(EntityType.task, "examID") == warning && severity(EntityType.task, "durationMinutes") == error)
    }

    @Test fun sessionsAreNeverSharedAndStartBeforeTheirEnd() {
        val filled = filled()
        val db = filled.copy(tasks = filled.tasks + TaskItem(SyncFixture.id(7), Fixture.meta(), "Essay", timetableID = F.tt))
        val payload = ShareExport.makePayload(db, F.tt, includeTasks = true).payload
        payload.tasks.map { it.title } shouldBe listOf("Essay")
        expect("Test 1" !in TabulaJSON.encodeToString(payload))
        val session = db.tasks[0]
        session.studyStart shouldBe time("15:00")
        session(2, exam.id, end = "00:20").studyStart shouldBe null // would start the day before
        session(3, exam.id, minutes = null).studyStart shouldBe null
        expect(TaskKind.study !in TaskKind.selectableValues && TaskKind.study.isKnown)
        val next = session.copy(repeatRule = RepeatRule(RepeatFrequency.weekly)).nextOccurrence(HLCTimestamp.zero)!!
        expect(next.studyStart == time("15:00") && next.examID == exam.id)
    }
}

class GradeAverageTests {
    private fun grade(n: Int, value: Int, weight: Int = 100, subject: EntityID<Subject> = F.math, date: String = "2026-10-05") =
        StudentToolsModelTests.grade(n, value, weight, subject, date)

    @Test fun weightedMeanRoundsHalfUp() {
        GradeAverage.weighted(emptyList()) shouldBe null
        GradeAverage.weighted(listOf(grade(1, 100, weight = 200), grade(2, 300))) shouldBe 167 // 5/3
        GradeAverage.weighted(listOf(grade(1, 100), grade(2, 101))) shouldBe 101 // 1.005 → 1.01
        GradeAverage.weighted(listOf(grade(1, 100, weight = 300), grade(2, 101))) shouldBe 100 // 1.0025
        GradeAverage.weighted(listOf(grade(1, 100_000, weight = 10_000), grade(2, 100_000))) shouldBe 100_000
        GradeAverage.weighted(listOf(grade(1, Int.MAX_VALUE, weight = Int.MAX_VALUE), grade(2, 250))) shouldBe 250 // damaged data left out
    }

    @Test fun overallIsTheMeanOfUnroundedSubjectMeans() {
        // Math 1/3, Physics 1/6 (hundredths): 0.25 → 0; rounding first (0 + 0) would hide the next case.
        val math = listOf(grade(1, 0), grade(2, 0), grade(3, 1))
        val physics = listOf(0, 0, 0, 0, 0, 1).mapIndexed { index, value -> grade(10 + index, value, subject = F.physics) }
        GradeAverage.summary(math + physics).overallHundredths shouldBe 0
        // 4/3 and 5/3 → exactly 1.5 → 2.
        val summary = GradeAverage.summary(
            listOf(1, 1, 2).mapIndexed { index, value -> grade(1 + index, value) } +
                listOf(2, 2, 1).mapIndexed { index, value -> grade(4 + index, value, subject = F.physics) },
        )
        expect(summary.overallHundredths == 2 && summary.subjects.map { it.averageHundredths } == listOf(1, 2))
        summary.subjects.map { it.count } shouldBe listOf(3, 3)
        GradeAverage.summary(emptyList()) shouldBe GradeAverage.Summary(null, emptyList())
    }

    @Test fun periodsSelectTheGrades() {
        val db = F.database().copy( // Winter term 2026-09-21…2027-01-31
            grades = listOf(
                grade(1, 100, date = "2026-09-10"), grade(2, 200, date = "2026-10-05"), grade(3, 300, date = "2026-06-01"),
                grade(4, 400, subject = SyncFixture.id(99)),
            ),
        )
        fun values(period: GradePeriod, today: String = "2026-10-06") = GradeAverage.grades(F.tt, db, period, date(today)).map { it.valueHundredths }
        values(GradePeriod.term) shouldBe listOf(200)
        values(GradePeriod.schoolYear) shouldBe listOf(200, 100)
        values(GradePeriod.all) shouldBe listOf(200, 100, 300)
        GradePeriod.initial(date("2026-10-06"), db.terms) shouldBe GradePeriod.term
        GradePeriod.available(date("2026-09-10"), db.terms) shouldBe listOf(GradePeriod.schoolYear, GradePeriod.all)
        values(GradePeriod.term, "2026-09-10") shouldBe listOf(200, 100) // no current term: the school year
    }

    @Test fun gradesOfDeletedOwnersAreOrphans() {
        val db = F.database().copy(grades = listOf(grade(1, 100), grade(2, 200, subject = F.physics)))
        GradeAverage.orphanedRecordIDs(db) shouldBe emptyList()
        val noPhysics = db.copy(subjects = db.subjects.with(1) { copy(meta = meta.copy(isDeleted = true)) })
        GradeAverage.orphanedRecordIDs(noPhysics) shouldBe listOf(db.grades[1].id)
        GradeAverage.orphanedRecordIDs(noPhysics.copy(timetables = db.timetables.with(0) { copy(meta = meta.copy(isDeleted = true)) })).size shouldBe 2
    }

    /** Reference: exact fractions with a common denominator. */
    @Test fun randomAveragesMatchExactArithmetic() {
        val rng = TestRNG(0x6EAD)
        repeat(500) {
            val grades = (0 until rng.nextInt(1, 9)).map {
                grade(it, rng.nextInt(0, 1001), rng.nextInt(1, 7), listOf(F.math, F.physics, F.chemistry)[rng.nextInt(0, 3)])
            }
            var numerator = 0L
            var denominator = 1L
            val groups = grades.groupBy { it.subjectID }
            for (own in groups.values) {
                val points = own.sumOf { it.valueHundredths.toLong() * it.weightHundredths }
                val weight = own.sumOf { it.weightHundredths.toLong() }
                numerator = numerator * weight + points * denominator
                denominator *= weight
            }
            denominator *= groups.size
            GradeAverage.summary(grades.shuffled(rng)).overallHundredths shouldBe ((2 * numerator + denominator) / (2 * denominator)).toInt()
        }
    }
}
