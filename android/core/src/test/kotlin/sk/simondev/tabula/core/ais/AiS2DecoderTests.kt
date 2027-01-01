package sk.simondev.tabula.core.ais

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.Data

internal val sheet = AiS2Sheet("5002", "101", "2026/2027", null)

internal const val ais2Timetable = """
    {"data":[
     {"den":1,"casOd":"08:00","casDo":"09:30","predmetNazov":"Matematická analýza","predmetSkratka":"1-MAT-110","typ":"RSP",
      "miestnostNazov":"A","budovaKod":"F1","vyucujuci":["doc. A. Učiteľ","Mgr. B. Asistent"],"pravidelnost":"TYZ",
      "datumOd":"22.09.2026","datumDo":"19.12.2026"},
     {"den":"Streda","casOd":"09:15 - 10:45 (90min)","casDo":"10:45","predmetNazov":"Matematická analýza","predmetSkratka":"1-MAT-110",
      "typ":"RSC","miestnosti":["M-II",null],"ucitel":"Mgr. B. Asistent"},
     {"dayOfWeek":"5","od":"13:10","do":"16:20","nazov":"Blokový seminár","skratka":"1-SEM-01","typRozsahu":"S",
      "datumOd":"2026-10-16","datumDo":"2026-10-16"}
    ]}
    """

/** AiS2 answers, hand-written in the shapes ais-euba and ais2-exam-watcher show (anonymised: no real people or IDs). */
class AiS2DecoderTests {
    private val today = date("2026-12-01")

    @Test fun timetableBecomesFreeFormLessonsWithTheirOwnTimesDatesTypesAndRooms() {
        val read = AiS2.decodeTimetable(answer(ais2Timetable))
        read.subjects shouldBe
            listOf(SchoolSubject("1-SEM-01", "Blokový seminár", "1-SEM-01"), SchoolSubject("1-MAT-110", "Matematická analýza", "1-MAT-110"))
        val table = read.part
        expect(table.periods.isEmpty() && table.weekCycle == null && table.days == Weekday.workweek)
        table.lessons.map { it.copy(externalID = "") } shouldBe listOf(
            SchoolLesson(
                "", "1-MAT-110", Weekday.monday, start = time("08:00"), end = time("09:30"), validity = LocalDateRange(date("2026-09-22"), date("2026-12-19")),
                room = "A", building = "F1", teacher = "doc. A. Učiteľ, Mgr. B. Asistent", lessonType = LessonType.lecture,
            ),
            SchoolLesson(
                "", "1-MAT-110", Weekday.wednesday, start = time("09:15"), end = time("10:45"), room = "M-II", teacher = "Mgr. B. Asistent", lessonType = LessonType.tutorial,
            ),
            SchoolLesson("", "1-SEM-01", Weekday.friday, start = time("13:10"), end = time("16:20"), validity = LocalDateRange(date("2026-10-16")), lessonType = LessonType.seminar),
        )
        table.lessons.map { it.externalID }.toSet().size shouldBe 3
    }

    @Test fun oddAndEvenWeeksNeedTheUsersOddWeek() {
        val json = """
        [{"den":2,"casOd":"10:00","casDo":"11:30","predmetNazov":"Fyzika","pravidelnost":"nepárny týždeň"},
         {"den":2,"casOd":"10:00","casDo":"11:30","predmetNazov":"Chémia","pravidelnost":"Párny týždeň"}]
        """
        failsWith(AISError.WeekParityNeeded) { AiS2.decodeTimetable(answer(json)) }
        val read = AiS2.decodeTimetable(answer(json), AISWeekAnchor.OddWeek(date("2026-09-23"), null)).part
        read.weekCycle shouldBe SchoolWeekCycle(2, null, date("2026-09-23"), 1)
        read.lessons.map { it.subjectID to it.cycleWeeks } shouldBe listOf("Chémia" to setOf(2), "Fyzika" to setOf(1))
    }

    @Test fun unknownFieldsCodesAndFormsAreRefusedByNameNeverByValue() {
        fun root(json: String) = refusal { AiS2.decodeTimetable(answer(json)) }
        fun fields(lesson: String) = root("[$lesson]")
        fun more(extra: String) = fields(""" {"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"$extra} """)
        for (fine in listOf("", ""","poznamka":"Ján Novák, 0901 123 456"""", ""","ján novák":1""")) expect(more(fine) == null, fine)
        for ((extra, field) in listOf(
            """"pravidelnost":"PAR"""" to "pravidelnost", """"typ":"RSL"""" to "typ", """"datumOd":"22.09.2026"""" to "datumOd",
            """"datumOd":"19.12.2026","datumDo":"22.09.2026"""" to "datumOd", """"datumOd":1758492000000,"datumDo":1758492000000""" to "datumOd",
            // Block teaching on a date that is not the lesson's day (2026-10-16 is a Friday).
            """"datumOd":"16.10.2026","datumDo":"16.10.2026"""" to "den", """"vyucujuci":[{"meno":"A"}]""" to "vyucujuci[]", """"miestnosti":"A"""" to "miestnosti",
        )) expect(more(",$extra") == listOf("data[].$field"), extra)
        fields("""{"den":0,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}""") shouldBe listOf("data[].den")
        fields("""{"den":true,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}""") shouldBe listOf("data[].den")
        fields("""{"den":1.0,"casOd":"08:00","casDo":"09:00","predmetNazov":"X"}""") shouldBe listOf("data[].den")
        fields("""{"den":1,"casOd":"10:00","casDo":"09:00","predmetNazov":"X"}""") shouldBe listOf("data[].casDo")
        fields("""{"den":1,"casOd":"8 hod","casDo":"09:00","predmetNazov":"X"}""") shouldBe listOf("data[].casOd")
        fields("""{"den":1,"casOd":"08:00","casDo":"09:00"}""") shouldBe listOf("data[].predmetNazov")
        root("""{"data":[],"meta":1}""") shouldBe listOf("(root).meta")
        expect(root(""""rozvrh"""") != null)
        root("""{"data":{}}""") shouldBe listOf("(root)", "(root).data")
        root("[1]") shouldBe listOf("data[]")
    }

    @Test fun damagedAndHostileAnswersNeverCrash() {
        for (body in listOf("", "   ", "{", "[{\"den\":1,", "[".repeat(5000) + "]".repeat(5000), "null", "\u0000\u0001", "{\"data\":[{\"den\":1e999}]}")) {
            expect(refusal { AiS2.decodeTimetable(AISAnswer(200, body = Data(body.toByteArray()))) } != null, body.take(20))
        }
        // Control characters and long texts are cleaned, not stored as sent.
        val read = AiS2.decodeTimetable(
            answer("""[{"den":1,"casOd":"08:00","casDo":"09:00","predmetNazov":"A\u0000\n\tB","miestnostNazov":"${"x".repeat(5000)}"}]"""),
        )
        read.subjects.first().name shouldBe "A B"
        read.part.lessons.first().room?.length shouldBe 300
    }

    @Test fun studiesGiveTheNewestSheetAndRefuseUnsafeIDs() {
        fun studies(json: String) = AiS2.decodeStudies(answer(json))
        val found = studies(
            """
            {"data":[{"id":101,"name":"Informatika","zapisneListy":[{"id":5001,"akRok":"2025/2026"},{"id":"5002","akRok":"2026/2027","name":"2. rok"}]},
                     {"id":"102","program":"Matematika","zapisneListy":[]}]}
            """,
        ).part
        found.map { it.id to it.name } shouldBe listOf("101" to "Informatika", "102" to "Matematika")
        AiS2.latestSheets(found) shouldBe listOf(AiS2Sheet("5002", "101", "2026/2027", "2. rok"))
        val two = studies("""[{"id":1,"zapisneListy":[{"id":7,"akRok":"2026/2027"}]},{"id":2,"zapisneListy":[{"id":8,"akRok":"2026/2027"}]}]""").part
        AiS2.latestSheets(two).map { it.id } shouldBe listOf("7", "8")
        AiS2.latestSheets(emptyList()) shouldBe emptyList()
        refusal { studies("""[{"id":1,"zapisneListy":[{"id":"../../rozvrh-odhlasit/9"}]}]""") } shouldBe listOf("data[].zapisneListy[].id")
        studies("""[{"id":1,"zapisneListy":[{"id":7,"poradie":"A"}]}]""").unknownFields shouldBe listOf("data[].zapisneListy[].poradie")
        refusal { studies("""[{"zapisneListy":[]}]""") } shouldBe listOf("data[].id")
    }

    @Test fun letterGradesWeighByCredits() {
        fun grades(json: String) = AiS2.decodeGrades(answer(json), sheet)
        val read = grades(
            """
            {"znamky":[
             {"predmetSkratka":"1-MAT-110","predmetNazov":"Matematická analýza","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":"A","hodnotenieDatum":"20.01.2027"},
             {"skratka":"1-INF-120","nazov":"Programovanie","kredity":"2,5","semester":"Z","znamka":"fx","hodnotenieDatum":"2027-01-21"},
             {"predmetSkratka":"1-TV-1","predmetNazov":"Telesná výchova","kredit":0,"hodnotenieKod":"B","hodnotenieDatum":"20.01.2027"},
             {"predmetSkratka":"1-ANG-1","predmetNazov":"Angličtina","kredit":3,"hodnotenieKod":null,"popisSposobUkoncenia":"Skúška","rozsah":"0P+2C"}
            ]}
            """,
        )
        expect(read.subjects.size == 4 && read.leftOut == 1)
        read.part shouldBe SchoolPart(
            listOf(
                SchoolGrade("1-INF-120|Z|2026", "1-INF-120", "FX", 400, 250, date("2027-01-21")), SchoolGrade("1-MAT-110|Z|2026", "1-MAT-110", "A", 100, 600, date("2027-01-20")),
            ),
            LocalDateRange(date("2026-10-01"), date("2027-09-30")),
        )
        AISLetterGrade.entries.map { it.valueHundredths } shouldBe listOf(100, 150, 200, 250, 300, 400)
        listOf(" Fx ", "F", "1").map(AISLetterGrade::of) shouldBe listOf(AISLetterGrade.fx, null, null)
        val base = """"predmetSkratka":"X","kredit":5,"hodnotenieDatum":"20.01.2027""""
        refusal { grades("""[{$base,"hodnotenieKod":"P"}]""") } shouldBe listOf("znamky[].hodnotenieKod")
        refusal { grades("""[{"predmetSkratka":"X","kredit":5,"hodnotenieKod":"A"}]""") } shouldBe listOf("znamky[].hodnotenieDatum")
        refusal { grades("""[{"predmetSkratka":"X","hodnotenieKod":"A","hodnotenieDatum":"1.2.2027"}]""") } shouldBe listOf("znamky[].kredit")
        refusal { grades("""[{$base,"hodnotenieKod":"A","kredit":-1}]""") } shouldBe listOf("znamky[].kredit")
    }

    @Test fun examsAreOnlyTheTermsTheStudentIsRegisteredFor() {
        fun exams(json: String) = AiS2.decodeExams(answer(json), today)
        // ais2-exam-watcher's v2 shape, and ais-euba's spellings.
        val read = exams(
            """
            [{"id":9001,"idPredmetZl":77,"predmetSkratka":"L-S-VL-019","predmetNazov":"Histológia 2","datumSk":"15.12.2026","datumEn":"2026-12-15",
              "cas":"8:00","datumPrihlasDoSk":"14.12.2026, 08.00","terminNaplneny":false,"mozeSaPrihlasit":false,"datumPrihlasenia":"01.12.2026"},
             {"id":9002,"predmetSkratka":"L-S-VL-019","datumEn":"2026-12-16","cas":"8:00","terminNaplneny":true,"mozeSaPrihlasit":false,
              "datumPrihlasenia":null},
             {"terminId":"T-5","skratka":"1-MAT-110","nazovPredmetu":"Matematická analýza","datum":"20.01.2027","casOd":"09:00","miestnost":"A",
              "jePrihlaseny":"true","kapacita":40,"pocetPrihlasenych":12}]
            """,
        )
        read.part.items shouldBe listOf(
            SchoolExam("9001", "L-S-VL-019", "Histológia 2", ExamKind.final, date("2026-12-15"), "08:00"),
            SchoolExam("T-5", "1-MAT-110", "Matematická analýza", ExamKind.final, date("2027-01-20"), "09:00 · A"),
        )
        read.subjects.map { it.externalID } shouldBe listOf("L-S-VL-019", "1-MAT-110")
        refusal { exams("""[{"id":1,"predmetSkratka":"X","datumEn":"2026-12-15"}]""") } shouldBe listOf("[].datumPrihlasenia")
        refusal { exams("""[{"id":1,"predmetSkratka":"X","datumEn":"15/12/2026","prihlaseny":true}]""") } shouldBe listOf("[].datumEn")
        refusal { exams("""{"data":[]}""") } shouldBe listOf("(root)")
    }

    @Test fun datesAndTimesAcceptTheFormsTheClientsShow() {
        for (text in listOf("20261207", "2026-12-07", "2026-12-07T08:00:00", "7.12.2026", "07.12.2026", "7. 12. 2026", "07.12.2026, 08.00", "7.12.2026 08:00")) {
            expect(AISDates.date(text) == date("2026-12-07"), text)
        }
        listOf("", "2026-12-7", "32.12.2026", "7.12.26", "7.12.20261", "1999-01-01", "2026-02-30", "20261307", "7-12-2026", "x7.12.2026")
            .filter { AISDates.date(it) != null } shouldBe emptyList()
        listOf("9:15", "09:15 - 10:45 (90min)", "od 13:05").map(AISDates::time) shouldBe listOf(time("09:15"), time("09:15"), time("13:05"))
        listOf("", "915", "25:00", "123:45", "9:5", "9:155").filter { AISDates.time(it) != null } shouldBe emptyList()
    }
}
