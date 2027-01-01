package sk.simondev.tabula.core.ais

import java.time.Duration
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.schoolsync.SchoolSyncCount
import sk.simondev.tabula.core.schoolsync.SchoolSyncKind
import sk.simondev.tabula.core.schoolsync.SchoolTimetable
import sk.simondev.tabula.core.support.JSONValue

/** Second review round of feature/ais (2026-12-31), after the reviewer's probes. */
class AISReviewFix2Tests {
    private fun grades(json: String, year: String) = AiS2.decodeGrades(answer(json), sheetOf(year))
    private fun exams(json: String, today: String) = AiS2.decodeExams(answer(json), date(today))

    @Test fun h1ASeptemberResitOfTheOldSheetSurvivesTheNewEmptyYear() {
        val old = grades(
            """[{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"E","hodnotenieDatum":"05.09.2026"},{"predmetSkratka":"B","kredit":5,"hodnotenieKod":"C","hodnotenieDatum":"31.08.2026"}]""",
            "2025/2026",
        )
        val new = grades("[]", "2026/2027")
        new.part.range shouldBe LocalDateRange(date("2026-10-01"), date("2027-09-30"))
        refresh(AISSnapshot.make(person(), "U", grades = old).snapshot, AISSnapshot.make(person(), "U", grades = new).snapshot).deletedGrades shouldBe emptyList()
    }

    @Test fun h1ARepeatedSubjectKeepsLastYearsGrade() {
        val old = grades("""[{"predmetSkratka":"A","kredit":5,"kodSemesterSK":"Z","hodnotenieKod":"FX","hodnotenieDatum":"20.01.2026"}]""", "2025/2026")
        val new = grades("""[{"predmetSkratka":"A","kredit":5,"kodSemesterSK":"Z","hodnotenieKod":"A","hodnotenieDatum":"20.01.2027"}]""", "2026/2027")
        (old.part.items + new.part.items).map { it.externalID } shouldBe listOf("A|Z|2025", "A|Z|2026")
        val plan = refresh(AISSnapshot.make(person(), "U", grades = old).snapshot, AISSnapshot.make(person(), "U", grades = new).snapshot)
        plan.deletedGrades shouldBe emptyList()
        plan.grades.map { it.title } shouldBe listOf("A")
        plan.counts[SchoolSyncKind.grades] shouldBe SchoolSyncCount(added = 1)
    }

    @Test fun lowAnExamAiS2DropsOnItsOwnDayStays() {
        val before = exams("""[{"id":1,"predmetSkratka":"A","datumEn":"2026-12-01","datumPrihlasenia":"x"}]""", "2026-11-20")
        val now = exams("[]", "2026-12-01")
        now.part.range?.start shouldBe date("2026-12-02")
        refresh(AISSnapshot.make(person(), "U", exams = before).snapshot, AISSnapshot.make(person(), "U", exams = now).snapshot).deletedExams shouldBe emptyList()
    }

    @Test fun m1UnknownItemKeysAreIgnoredRefusedOrUncertainByMeaning() {
        fun lesson(extra: String) = AiS2.decodeTimetable(answer("""[{"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X",$extra}]"""))
        fun kind(read: () -> AISRead<*>) = try {
            val fields = read()
            if (fields.uncertainFields.isNotEmpty()) "uncertain" else if (fields.unknownFields.isNotEmpty()) "ignored" else "?"
        } catch (_: AISError) {
            "refused"
        }
        fun ais2(key: String, value: String = "\"Z\"") = kind { lesson("\"$key\":$value") }
        val expected = mapOf(
            "stav" to "uncertain", "odpada" to "refused", "presunuta" to "refused", "zmenena" to "ignored", "nahradna" to "refused", "skupina" to "uncertain",
            "kruzok" to "uncertain", "zapisany" to "uncertain", "platnostOd" to "uncertain", "aktivna" to "uncertain", "storno" to "refused", "isVirtual" to "ignored",
            "oddelenie" to "ignored", "eventId" to "ignored", "evenement" to "ignored", "suplovanie" to "refused", "odhlaseny" to "refused", "cyklus" to "refused",
            "frekvencia" to "ignored", "frequency" to "refused", "pravidelnost2" to "refused",
        )
        expected.mapValues { ais2(it.key) } shouldBe expected
        // An empty value says nothing, whatever the name.
        for (value in listOf("null", "false", "0", "0.0", "\"\"", "\" \"", "[]")) expect(ais2("zrusena", value) == "ignored", value)
        listOf(ais2("zrusena", "true"), ais2("zrusena", "1"), ais2("skupina", "[1]")) shouldBe listOf("refused", "refused", "uncertain")
        val uis = mapOf(
            "datumOd" to "uncertain", "validFrom" to "uncertain", "pravidelnost" to "refused", "isRegistered" to "uncertain", "zapsan" to "uncertain",
            "group" to "uncertain", "frequency" to "refused", "color" to "ignored",
        )
        uis.mapValues { (key, _) ->
            kind { UIS.decodeTimetable(answer("""{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00","$key":"x"}]}""")) }
        } shouldBe uis
        refusal { exams("""[{"id":1,"predmetSkratka":"A","datumEn":"2026-12-15","datumPrihlasenia":"x","odhlaseny":true}]""", "2026-12-01") } shouldBe listOf("[].odhlaseny")
        // Root keys are still refused, and the snapshot carries the uncertain names (never values).
        refusal { AiS2.decodeTimetable(answer("""{"data":[],"skupina":null}""")) } shouldBe listOf("(root).skupina")
        val result = AISSnapshot.make(person(), "U", lesson(""""skupina":"CANARYVALUE""""))
        result.uncertainFields shouldBe listOf("data[].skupina")
        result.unknownFields shouldBe emptyList()
    }

    @Test fun m6ThousandsOfDaysOffStayCheap() {
        fun read(count: Int) = UIS.decodeDated(
            answer("""{"blockLessons":[],"daysOff":[""" + List(count) { """{"from":"1.1.2000","to":"31.12.2100"}""" }.joinToString(",") + "]}"),
            LocalDateRange(date("2026-01-01"), date("2026-12-31")), SchoolTimetable(emptyList(), Weekday.workweek, lessons = emptyList()),
        )
        assertTimeout(Duration.ofSeconds(10), Executable {
            refusal { read(20_000) } shouldBe listOf("(root).daysOff")
            read(UIS.maxDaysOff).part.items.size shouldBe 365
        })
    }

    @Test fun lowTheSnapshotResultPrintsNoPerson() {
        val result = AISSnapshot.make(person("CANARY42"), "U")
        listOf(result, listOf(result), result.snapshot, result.snapshot.scope).map { it.toString() }.filter { "CANARY" in it } shouldBe emptyList()
        result.snapshot.scope shouldBe person("CANARY42").university.scope(person = "CANARY42") // a hash, not the person
    }

    @Test fun lowWithoutATermTheOddEvenLessonsAreTheTerm() {
        fun read(start: String, term: String?) = UIS.decodeTimetable(
            answer("""{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"$start","endTime":"09:50","week":"sudý"}]}"""),
            AISWeekAnchor.OddWeek(date("2026-09-21"), term),
        ).weekTerm
        val term = read("08:00", null)!!
        expect(term.startsWith("lessons:"))
        read("08:00", term) shouldBe term
        failsWith(AISError.WeekParityNeeded) { read("08:30", term) }
    }
}

/** Numbers given as text: no hexadecimal, "nan" or "inf", as on iOS (`SchoolNumber`). */
class AISNumberTextTests {
    @Test fun hexadecimalAndNonNumbersAreNoNumbers() {
        val texts = mapOf("a" to "0x10", "b" to "1,5", "c" to "nan", "d" to "inf")
        val item = AISObject.of(JSONValue.Object(texts.mapValues { JSONValue.Text(it.value) }), "item", texts.keys, AISReport())!!
        texts.keys.map { item.number(it) } shouldBe listOf(null, 1.5, null, null)
    }
}
