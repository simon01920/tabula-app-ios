package sk.simondev.tabula.core.ais

import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.ISOWeek
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.Exam
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.Data

internal fun sheetOf(year: String, id: String = "1") = AiS2Sheet(id, "101", year, null)
internal fun person(id: String = "101") = AISPerson.of(upjs, id, null)

/** Connects [previous], then plans [current]. */
internal fun refresh(previous: SchoolSnapshot, current: SchoolSnapshot): SchoolSyncPlan = T.plan(previous, current, T.sync(null, previous, T.empty, TestClock()))

/** Fixes from the independent review of feature/ais (2026-12-31): H1, M1–M6 and the low findings, one test each. */
class AISReviewFixTests {
    private fun grades(json: String, year: String) = AISSnapshot.make(person(), "U", grades = AiS2.decodeGrades(answer(json), sheetOf(year))).snapshot
    private fun exams(json: String, today: String) = AISSnapshot.make(person(), "U", exams = AiS2.decodeExams(answer(json), date(today))).snapshot

    // H1 an empty new year or a list without past exams deletes nothing

    @Test fun h1ANewEmptyAcademicYearKeepsLastYearsGrades() {
        val a = """{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2026"}"""
        val previous = grades("""[$a,{"predmetSkratka":"B","kredit":5,"hodnotenieKod":"C","hodnotenieDatum":"10.06.2026"}]""", "2025/2026")
        refresh(previous, grades("[]", "2026/2027")).deletedGrades shouldBe emptyList()
        // Control: the same year read again without one grade does delete it.
        refresh(previous, grades("[$a]", "2025/2026")).deletedGrades.size shouldBe 1
        refusal { AiS2.decodeGrades(answer("[]"), sheetOf("aktuálny")) } shouldBe listOf("data[].zapisneListy[].akRok")
        sheetOf("2026/27").academicYear shouldBe LocalDateRange(date("2026-09-01"), date("2027-08-31"))
        sheetOf("2026/2028").academicYear shouldBe null
    }

    @Test fun h1PastExamsStayWhenTheListNoLongerShowsThem() {
        val json = """[{"id":1,"predmetSkratka":"A","datumEn":"2026-11-20","datumPrihlasenia":"x"},{"id":2,"predmetSkratka":"A","datumEn":"2026-12-15","datumPrihlasenia":"x"}]"""
        val current = exams("[]", "2026-12-01")
        // The past exam stays; the future one the student left is removed.
        refresh(exams(json, "2026-11-01"), current).deletedExams shouldBe listOf(SchoolSyncPlanner.id<Exam>("exam", "2", "ais2", current.scope))
    }

    // M1 unknown keys inside items are ignored unless they may change when a lesson happens

    @Test fun m1UnknownItemKeysAreCollectedRiskyOnesAndRootKeysRefused() {
        fun read(extra: String) = AiS2.decodeTimetable(answer("""[{"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X",$extra}]"""))
        val read = read(""""poznamka":"x","idAkcie":7,"ján":1""")
        read.unknownFields shouldBe listOf("data[].?", "data[].idAkcie", "data[].poznamka")
        listOf("parnyTyzden", "tyzdne", "zrusena", "cancelled", "weekNumber", "parita", "oddWeeks", "evenWeeks", "Týždeň")
            .filter { refusal { read("\"$it\":true") } == null } shouldBe emptyList()
        refusal { AiS2.decodeTimetable(answer("""{"data":[],"extra":1}""")) } shouldBe listOf("(root).extra")
        refusal {
            UIS.decodeTimetable(answer("""{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00","isCancelled":"true"}]}"""))
        } shouldBe listOf("periodicLessons[].isCancelled")
        // The snapshot carries every read's ignored names for the report.
        AISSnapshot.make(person(), "U", read).unknownFields shouldBe read.unknownFields
    }

    // M2 nothing secret is ever printed (Kotlin data classes print every field)

    @Test fun m2LogsNeverShowCookiesTokensHeadersOrStudentNumbers() {
        val number = "987654321"
        val session = AiS2Session("CANARYCOOKIE", "CANARYTOKEN")
        val request = AiS2.studiesRequest(upjs, session)
        val answer = AISAnswer(200, mapOf("AISAuth" to "CANARYTOKEN2", "Set-Cookie" to "JSESSIONID=CANARYCOOKIE"), Data("CANARYBODY".toByteArray()))
        val studies = AiS2.decodeStudies(answer("""[{"id":$number,"name":"CANARY","zapisneListy":[{"id":"CANARY","akRok":"2026/2027"}]}]"""))
        val person = AISPerson.of(stuba, number, null)
        val snapshot = AISSnapshot.make(person, "S")
        listOf(
            session, request, UIS.timetableRequest(stuba, number, "CANARYUIS"), answer, person, listOf(session), studies, studies.part, studies.part[0].sheets, snapshot, snapshot.snapshot,
        ).map { it.toString() }.filter { "CANARY" in it || number in it } shouldBe emptyList()
        request.toString() shouldBe "AISRequest(studies, GET ais2.upjs.sk)"
    }

    // M3 a refresh never reads another student's data into a connection

    @Test fun m3TheRefreshsOwnProofReadMustBeTheStoredPerson() {
        val sheet = AiS2.latestSheets(AiS2.decodeStudies(answer("""[{"id":202,"zapisneListy":[{"id":9,"akRok":"2026/2027"}]}]""")).part).first()
        AiS2.person(sheet, upjs, stored = null).id shouldBe "202"
        AiS2.person(sheet, upjs, stored = "202").id shouldBe "202"
        failsWith(AISError.WrongPerson) { AiS2.person(sheet, upjs, stored = "101") }
        failsWith(AISError.NotAllowed) { AiS2.person(sheet, stuba, stored = null) }
        val page = """<a href="/auth/katalog/rozvrhy_view.pl?rozvrh_student=55555;zobraz=1">"""
        UIS.person(page, stuba, stored = "55555").id shouldBe "55555"
        failsWith(AISError.WrongPerson) { UIS.person(page, stuba, stored = "44444") }
        AISError.WrongPerson.l10nKey shouldBe "ais.error.wrongPerson"
        // The snapshot's scope comes from the checked person only.
        AISSnapshot.make(UIS.person(page, stuba, stored = null), "S").snapshot.scope shouldBe stuba.scope(person = "55555")
    }

    // M4 the odd week is asked again for a new term; calendar weeks across a 53-week year

    @Test fun m4ANewTermAsksAgainAndCalendarWeeksCrossWeek53() {
        fun odd(day: String, term: String?) = AISWeekAnchor.OddWeek(date(day), term)
        val winter = """[{"den":2,"casOd":"10:00","casDo":"11:30","predmetNazov":"F","pravidelnost":"nepárny týždeň","datumOd":"22.09.2026","datumDo":"19.12.2026"}]"""
        AiS2.decodeTimetable(answer(winter), odd("2026-09-22", null)).weekTerm shouldBe "2026-09-22"
        AiS2.decodeTimetable(answer(winter), odd("2026-09-22", "2026-09-22"))
        val summer = winter.replace("22.09.2026", "16.02.2027").replace("19.12.2026", "15.05.2027")
        failsWith(AISError.WeekParityNeeded) { AiS2.decodeTimetable(answer(summer), odd("2026-09-22", "2026-09-22")) }
        // A timetable without odd/even weeks has no term to keep.
        AiS2.decodeTimetable(answer("""[{"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}]""")).weekTerm shouldBe null
        // UIS: the term is the lessons' periodId.
        val uis = """{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00","week":"sudý","periodId":"900"}]}"""
        UIS.decodeTimetable(answer(uis), odd("2026-09-21", null)).weekTerm shouldBe "900"
        failsWith(AISError.WeekParityNeeded) { UIS.decodeTimetable(answer(uis), odd("2026-09-21", "899")) }
        // Calendar weeks: ISO 2026 has 53 weeks, so W53 (28 Dec) and W01 2027 (4 Jan) are both odd.
        val cycle = AiS2.decodeTimetable(answer(winter), AISWeekAnchor.CalendarWeeks).part.weekCycle!!
        ISOWeek.weeksInYear(2026) shouldBe 53
        listOf("2026-10-06", "2026-12-21", "2026-12-28", "2027-01-04", "2027-01-11").map { AISLessons.cycleWeek(date(it), cycle) } shouldBe listOf(1, 2, 1, 1, 2)
    }

    // M5 dates with a zone are converted, never cut off

    @Test fun m5ZonedDatesAreConvertedInBratislava() {
        for ((text, expected) in listOf(
            "2026-12-07T23:30:00Z" to "2026-12-08", "2026-12-07T22:59:59Z" to "2026-12-07", "2026-12-07T23:00:00Z" to "2026-12-08",
            "2026-06-30T22:30:00Z" to "2026-07-01", "2026-06-30T21:59:00Z" to "2026-06-30", "2026-12-07T23:30:00+01:00" to "2026-12-07",
            "2026-12-07T01:00:00.123-0500" to "2026-12-07", "2026-12-07T20:00:00-05:00" to "2026-12-08", "2026-12-07T10:00:00" to "2026-12-07",
            "2026-12-07 10:00" to "2026-12-07", "2026-12-07T00:30+02:00" to "2026-12-06", "2026-12-07x" to null, "2026-12-07T25:00:00Z" to null,
            "2026-12-07T10:00:00Q" to null, "2026-12-07T10:00:00+1" to null, "2026-12-07T10" to null, "2026-12-07T10:00:00.Z" to null,
        )) expect(AISDates.date(text) == expected?.let(Fixture::date), text)
    }

    // M6 and Low 1 dated reads

    @Test fun m6DaysOffAreClampedAndLow1ADatedAnswerNeedsItsLessonsList() {
        val range = LocalDateRange(date("2026-12-14"), date("2026-12-20"))
        fun read(json: String) = UIS.decodeDated(answer(json), range, SchoolTimetable(emptyList(), Weekday.workweek, lessons = emptyList()))
        val wide = read("""{"blockLessons":[],"daysOff":[{"from":"1.1.2000","to":"31.12.2100","name":"x"},{"from":"10.12.2026","to":"15.12.2026"},{"date":"1.1.2027"},"25.12.2026"]}""")
        wide.part.items.map { it.date } shouldBe range.days.toList()
        wide.part.items.map { it.kind }.toSet() shouldBe setOf(SchoolChange.Kind.cancelDay)
        refusal { read("{}") } shouldBe listOf("(root).blockLessons")
        refusal { read("""{"blockLessons":null,"daysOff":[]}""") } shouldBe listOf("(root).blockLessons")
    }

    // Low 2–5, 9

    @Test fun low2NullPeriodicLessonsAreRefused() {
        refusal { UIS.decodeTimetable(answer("""{"periodicLessons":null}""")) } shouldBe listOf("(root).periodicLessons")
    }

    @Test fun low3OnlyTheExactHostPasses() {
        fun isAllowed(host: String) = refusal { AISAllowList.check(AISRequest.Method.GET, "https://$host/ais/rest/apps/rozvrh/data?lng=SK", upjs) } == null
        expect(isAllowed("ais2.upjs.sk"))
        listOf("ais2%2Eupjs%2Esk", "ais2.upjs.sk:", "ais2.upj\u0455.sk", "xn--ais2-upj-.sk", "AIS2.UPJS.SK", "ais2.upjs.sk.", "ais2.upjs.sk:443", "x\\@ais2.upjs.sk")
            .filter(::isAllowed) shouldBe emptyList()
    }

    @Test fun low4ManyDatedLessonsAgainstALargeBaseStayFast() {
        val base = UIS.decodeTimetable(
            answer("""{"periodicLessons":[""" + (0 until 400).joinToString(",") { """{"courseId":"$it","courseName":"C","dayOfWeek":"${it % 5 + 1}","startTime":"08:00","endTime":"09:00"}""" } + "]}"),
        ).part
        val dated = (0 until 4000).joinToString(",") { """{"date":"202612${14 + it % 5}","courseId":"${it % 800}","courseName":"C","startTime":"08:00","endTime":"09:00"}""" }
        assertTimeout(Duration.ofSeconds(10), Executable {
            val read = UIS.decodeDated(answer("""{"blockLessons":[$dated]}"""), LocalDateRange(date("2026-12-14"), date("2026-12-18")), base)
            expect(read.part.items.all { it.kind == SchoolChange.Kind.add })
        })
    }

    @Test fun low5DatedReadsArePacedAndABackwardsClockNeverBlocks() {
        val start = Instant.ofEpochSecond(1_800_000_000)
        val pacing = AISPacing().didStart(AISRequest.Kind.datedTimetable, start).didFinish()
        pacing.nextAllowed(AISRequest.Kind.datedTimetable, start.plusSeconds(60)) shouldBe start.plusSeconds(900)
        pacing.nextAllowed(AISRequest.Kind.timetable, start.plusSeconds(60)) shouldBe start.plusSeconds(60)
        // The clock goes back a day: the reads recorded "in the future" limit nothing.
        val earlier = start.plusSeconds(-86_400)
        pacing.nextAllowed(AISRequest.Kind.datedTimetable, earlier) shouldBe earlier
        pacing.nextAllowed(AISRequest.Kind.grades, earlier) shouldBe earlier
        pacing.didStart(AISRequest.Kind.grades, earlier).sent shouldBe listOf(earlier)
    }

    @Test fun low9LeftOutReachesTheSnapshotResult() {
        val grades = AiS2.decodeGrades(answer("""[{"predmetSkratka":"TV","kredit":0,"hodnotenieKod":"A","hodnotenieDatum":"20.01.2027"}]"""), sheetOf("2026/2027"))
        AISSnapshot.make(person(), "U", grades = grades).leftOut shouldBe mapOf(SchoolSyncKind.grades to 1)
        AISSnapshot.make(person(), "U").leftOut shouldBe emptyMap()
    }
}
