package sk.simondev.tabula.core.ais

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.TimeStructure
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.schoolsync.SchoolTimetable
import sk.simondev.tabula.core.schoolsync.T
import sk.simondev.tabula.core.support.Data

/** AIS reads through the sync base: the snapshot applies cleanly, and the same answer twice changes nothing (property-style). */
class AISSnapshotTests {
    private fun applyTwice(snapshot: SchoolSnapshot): TabulaDatabase {
        val db = T.sync(null, snapshot, T.empty, TestClock(), confirmed = true)
        expect(T.plan(snapshot, snapshot, db, confirmed = true).isEmpty)
        return db
    }

    @Test fun ais2TimetableGradesAndExamsApplyAndASecondApplyChangesNothing() {
        val snapshot = AISSnapshot.make(
            AISPerson.of(upjs, "101", null), "UPJŠ", timetable = AiS2.decodeTimetable(answer(ais2Timetable)),
            grades = AiS2.decodeGrades(answer("""[{"predmetSkratka":"1-MAT-110","kredit":6,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"}]"""), sheet),
            exams = AiS2.decodeExams(answer("""[{"id":1,"predmetSkratka":"1-MAT-110","datumEn":"2027-01-20","datumPrihlasenia":"x"}]"""), date("2026-12-01")),
        ).snapshot
        snapshot.source to snapshot.scope shouldBe ("ais2" to upjs.scope(person = "101"))
        // The grade's code-only subject joins the timetable's named one.
        snapshot.subjects.map { it.externalID } shouldBe listOf("1-SEM-01", "1-MAT-110")
        snapshot.subjects[1].name shouldBe "Matematická analýza"
        val db = applyTwice(snapshot)
        db.lessons.count { !it.isDeleted } shouldBe 3
        db.grades.map { Triple(it.valueHundredths, it.weightHundredths, it.title) } shouldBe listOf(Triple(150, 600, "B"))
        db.exams.size shouldBe 1
        expect(db.timetables.first().timeStructure is TimeStructure.FreeForm)
    }

    @Test fun uisWeeksAndDatedChangesApplyAndASecondApplyChangesNothing() {
        val timetable = UIS.decodeTimetable(answer(uisPeriodic), uisWeeks)
        val dated = """{"periodicLessons":[],"blockLessons":[${block("2", "20261216", "390001", "10:00", "11:50", "PU1")}],"daysOff":["20261218"]}"""
        val changes = UIS.decodeDated(answer(dated), LocalDateRange(date("2026-12-14"), date("2026-12-20")), timetable.part)
        val snapshot = AISSnapshot.make(AISPerson.of(stuba, "91984", null), "STU", timetable, changes).snapshot
        snapshot.source shouldBe "uis"
        val db = applyTwice(snapshot)
        db.overrides.count { !it.isDeleted } shouldBe 2
        (db.timetables.first().rotation as RotationScheme.WeekCycle).cycle.length shouldBe 2
    }

    // Property-style

    /** A random AiS2 timetable answer in the spellings the clients disagree on, with repeated lessons and block teaching. */
    private fun randomAiS2(rng: TestRNG): List<Map<String, Any>> {
        val subjects = listOf("1-MAT-110" to "Matematika", "1-INF-120" to "Informatika", "1-FYZ-130" to "Fyzika", "1-ANG-1" to "Angličtina")
        return List(rng.nextInt(15)) {
            val day = rng.nextInt(1, 6)
            val start = rng.nextInt(7, 18)
            val length = listOf(45, 90, 100, 135).random(rng)
            val (code, name) = subjects.random(rng)
            fun clock(hour: Int, minute: Int) = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"
            fun maybe(key: String, value: Any) = if (rng.nextBoolean()) mapOf(key to value) else emptyMap()
            mapOf(
                (if (rng.nextBoolean()) "den" else "dayOfWeek") to if (rng.nextBoolean()) day else "$day", (if (rng.nextBoolean()) "casOd" else "od") to clock(start, 0),
                (if (rng.nextBoolean()) "casDo" else "do") to clock(start + length / 60, length % 60), "predmetSkratka" to code, "predmetNazov" to name,
                "typ" to listOf("RSP", "RSC", "RSS").random(rng),
            ) + maybe("miestnostNazov", "R${rng.nextInt(1, 4)}") + maybe("vyucujuci", listOf("T${rng.nextInt(1, 4)}")) + maybe("pravidelnost", "TYZ") +
                if (rng.nextInt(5) == 0) {
                    // Block teaching on the lesson's own day in the week of 2026-10-12 (a Monday).
                    val date = date("2026-10-12").adding(days = day - 1)
                    mapOf("datumOd" to "${date.day}.${date.month}.${date.year}", "datumDo" to "$date")
                } else emptyMap()
        }
    }

    @Test fun propertySameAnswerTwiceOrReorderedGivesTheSameSnapshotAndChangesNothing() {
        val rng = TestRNG(0xA152)
        val person = AISPerson.of(upjs, "1", null)
        val budget = FailureBudget()
        fun read(items: List<Map<String, Any>>, isWrapped: Boolean) = AiS2.decodeTimetable(answer(Fixture.json(if (isWrapped) mapOf("data" to items) else items)))
        for (round in 0 until 60) {
            val items = randomAiS2(rng)
            val first = read(items, true)
            val shuffled = read(items.shuffled(rng), false)
            if (first != read(items, true) || first != shuffled) budget.record("round $round: decoding is not stable")
            if (first.part.lessons.map { it.externalID }.toSet().size != items.size) budget.record("round $round: lost or merged lessons")
            if (first.part.lessons.isEmpty()) continue
            val snapshot = AISSnapshot.make(person, "AiS2", first).snapshot
            val db = T.sync(null, snapshot, T.empty, TestClock())
            if (!T.plan(snapshot, AISSnapshot.make(person, "AiS2", shuffled).snapshot, db).isEmpty) budget.record("round $round: second apply not empty")
        }
        budget.verify()
    }

    /** Random byte damage to valid answers: decoding throws an `AISError` or returns lessons that make sense, never crashes. */
    @Test fun propertyDamagedAnswersFailCleanly() {
        val rng = TestRNG(0xDA3A9E)
        val budget = FailureBudget()
        val sources = listOf(ais2Timetable, uisPeriodic).map { it.toByteArray().toList() }
        for (round in 0 until 400) {
            val bytes = sources[round % 2].toMutableList()
            repeat(rng.nextInt(1, 7)) {
                val index = rng.nextInt(bytes.size)
                when (rng.nextInt(3)) {
                    0 -> bytes[index] = rng.nextInt(256).toByte()
                    1 -> bytes.removeAt(index)
                    else -> bytes.add(index, "{}[]\",:0".toByteArray().random(rng))
                }
            }
            val answer = AISAnswer(200, body = Data(bytes.toByteArray()))
            val read: AISRead<SchoolTimetable> = try {
                if (round % 2 == 0) AiS2.decodeTimetable(answer) else UIS.decodeTimetable(answer, uisWeeks)
            } catch (_: AISError) {
                continue
            }
            val lessons = read.part.lessons
            if (lessons.any { it.start!! >= it.end!! || it.subjectID.isEmpty() }) budget.record("round $round: a lesson that makes no sense")
            if (lessons.map { it.externalID }.toSet().size != lessons.size) budget.record("round $round: duplicate IDs")
        }
        budget.verify()
    }
}
