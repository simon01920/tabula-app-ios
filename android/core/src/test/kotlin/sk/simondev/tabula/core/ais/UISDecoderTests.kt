package sk.simondev.tabula.core.ais

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.Data

internal val uisWeeks = AISWeekAnchor.OddWeek(date("2026-09-21"), null)

internal const val uisPeriodic = """
    {"modificationDate":"20260915","periodicLessons":[
     {"courseId":"390001","courseCode":"I-PRG1","courseName":"Programovanie 1","dayOfWeek":"1","startTime":"08:00","endTime":"09:50",
      "room":"BC300","roomStructured":{"name":"BC300","id":"11"},"teachers":[{"fullName":"Ing. U. Jeden, PhD.","shortName":"U. Jeden","id":"1"}],
      "typeName":"Prednáška","isSeminar":"false","week":"","periodicity":1,"note":"","campus":"Mlynská dolina","isDefaultCampus":"true","facultyCode":"FIIT"},
     {"courseId":"390001","courseCode":"I-PRG1","courseName":"Programovanie 1","dayOfWeek":"3","startTime":"10:00","endTime":"11:50",
      "room":"PU1","roomStructured":{"name":"PU1","id":"12"},"teachers":[],"typeName":"Cvičenie","isSeminar":"true","week":"Párny týždeň",
      "periodicity":2,"note":"","campus":"Mlynská dolina","isDefaultCampus":"true","facultyCode":"FIIT"},
     {"courseId":"390002","courseCode":"I-MAT1","courseName":"Matematika 1","dayOfWeek":4,"startTime":"12:00","endTime":"13:50","room":"",
      "roomStructured":{"name":"T-12","id":"13"},"teachers":[{"fullName":"","shortName":"K. Druhý","id":"2"}],"typeName":"","isSeminar":"true",
      "week":"","note":"Len nepárny týždeň","campus":"Trnava","isDefaultCampus":"false","facultyCode":"FIIT"}
    ],"blockLessons":[],"daysOff":[]}
    """

internal fun block(id: String, date: String, course: String, start: String, end: String, room: String, extra: String = "") = """
        {"id":"$id","date":"$date","startTime":"$start","endTime":"$end","courseId":"$course","courseCode":"C$course",
         "courseName":"Predmet $course","room":"$room","roomStructured":{"name":"$room","id":"5"},"teachers":[],"campus":"Mlynská dolina",
         "isDefaultCampus":"true","facultyCode":"FIIT","isSeminar":"false","isConsultation":"false","studyId":"123456","periodId":"999"$extra}
        """

/** UIS answers, hand-written in the shapes ais-mobile (STU, periodic) and mendelu-is-extension (MENDELU, dated) show; anonymised. */
class UISDecoderTests {
    private fun page(text: String, status: Int = 200) = AISAnswer(status, body = Data(text.toByteArray()))
    private val range = LocalDateRange(date("2026-12-14"), date("2026-12-20"))

    @Test fun periodicLessonsKeepDaysTimesRoomsCampusTypesAndOddEvenWeeks() {
        failsWith(AISError.WeekParityNeeded) { UIS.decodeTimetable(answer(uisPeriodic)) }
        val read = UIS.decodeTimetable(answer(uisPeriodic), uisWeeks)
        read.subjects shouldBe listOf(SchoolSubject("390002", "Matematika 1", "I-MAT1"), SchoolSubject("390001", "Programovanie 1", "I-PRG1"))
        read.part.weekCycle shouldBe SchoolWeekCycle(2, null, date("2026-09-21"), 1)
        read.part.lessons.map { it.copy(externalID = "") } shouldBe listOf(
            SchoolLesson(
                "", "390001", Weekday.monday, start = time("08:00"), end = time("09:50"), room = "BC300", teacher = "Ing. U. Jeden, PhD.", lessonType = LessonType.lecture,
            ),
            SchoolLesson("", "390001", Weekday.wednesday, setOf(2), start = time("10:00"), end = time("11:50"), room = "PU1", lessonType = LessonType.tutorial),
            SchoolLesson(
                "", "390002", Weekday.thursday, setOf(1), start = time("12:00"), end = time("13:50"), room = "T-12", building = "Trnava", teacher = "K. Druhý",
                lessonType = LessonType.seminar,
            ),
        )
    }

    @Test fun blockLessonsInTheWeeklyAnswerAreLessonsOnTheirOneDate() {
        fun read(extra: String = "") = UIS.decodeTimetable(answer("""{"periodicLessons":[],"blockLessons":[${block("1", "20261218", "7", "08:00", "12:00", "Aula", extra)}]}"""))
        read().part.lessons.first().let { Triple(it.weekday, it.validity, it.room) } shouldBe Triple(Weekday.friday, LocalDateRange(date("2026-12-18")), "Aula")
        // A day that contradicts the date is refused.
        refusal { read(""","dayOfWeek":"1"""") } shouldBe listOf("blockLessons[].dayOfWeek")
    }

    @Test fun unknownWeekCodesPeriodicityAndFieldsAreRefused() {
        fun fields(extra: String) = refusal {
            UIS.decodeTimetable(
                answer("""{"periodicLessons":[{"courseId":"1","courseName":"X","dayOfWeek":"1","startTime":"08:00","endTime":"09:00"$extra}]}"""), uisWeeks,
            )
        }
        for (fine in listOf(
            "", ""","periodicity":2,"week":"lichý týden"""", ""","teacher":"A"""", ""","teachers":[{"fullName":"A","email":"x"}]""",
            ""","note":"párny počet študentov"""", // only mentions a parity word: no parity (the word for "week" must follow)
        )) expect(fields(fine) == null, fine)
        for ((extra, field) in listOf(
            """"week":"S"""" to "week", """"week":"1.-7. týždeň"""" to "week", """"periodicity":2""" to "periodicity", """"periodicity":"3","week":"sudý"""" to "periodicity",
            """"roomStructured":"BC300"""" to "roomStructured", """"isSeminar":"yes"""" to "isSeminar", """"dayOfWeek":"8"""" to "dayOfWeek",
        )) expect(fields(",$extra") == listOf("periodicLessons[].$field"), extra)
        refusal { UIS.decodeTimetable(answer("""{"blockLessons":[]}""")) } shouldBe listOf("(root).periodicLessons")
        refusal { UIS.decodeTimetable(answer("""{"periodicLessons":[],"exams":[]}""")) } shouldBe listOf("(root).exams")
    }

    @Test fun pagesInsteadOfJSONAreNoLessonsADeadSessionOrUnknown() {
        UIS.decodeTimetable(page("<html><p>Zadaným kritériím nevyhovuje žádná rozvrhová akce.</p></html>")).part.lessons shouldBe emptyList()
        val empty = SchoolTimetable(emptyList(), Weekday.workweek, lessons = emptyList())
        UIS.decodeDated(page("No class match the selected criteria"), range, empty).part shouldBe SchoolPart(emptyList(), range)
        refusal { UIS.decodeTimetable(page("<html>Rozvrh</html>")) } shouldBe listOf("(page)")
        for (dead in listOf(page("<form action=\"/system/login.pl\" method=\"post\">"), page("<form>", 403), AISAnswer(302, mapOf("Location" to "/auth/system/login.pl")))) {
            failsWith(AISError.SessionExpired) { UIS.decodeTimetable(dead) }
        }
    }

    @Test fun datedLessonsBecomeChangesAgainstTheWeeklyBase() {
        val base = UIS.decodeTimetable(answer(uisPeriodic), uisWeeks).part
        val monday = base.lessons.first { it.weekday == Weekday.monday }.externalID
        val mat = """{"id":"3","date":"20261217","startTime":"12:00","endTime":"13:50","courseId":"390002","courseName":"Matematika 1","room":"T-12",""" +
            """"teachers":[{"shortName":"K. Druhý"}],"campus":"Trnava","isDefaultCampus":"false","isSeminar":"true"}"""
        val read = UIS.decodeDated(
            answer(
                """
                {"modificationDate":"20260919","periodicLessons":[],"blockLessons":[
                 ${block("1", "20261214", "390001", "08:00", "09:50", "BC301", ""","teachers":[{"fullName":"Ing. U. Jeden, PhD."}]""")},
                 ${block("2", "20261216", "390001", "10:00", "11:50", "PU1")},
                 $mat,
                 ${block("4", "20261218", "390003", "14:00", "15:00", "B-1", ""","isConsultation":"true"""")}
                ],"daysOff":["20261219",{"date":"18.12.2026","name":"Dekanské voľno"}]}
                """,
            ),
            range, base,
        )
        read.part shouldBe SchoolPart(
            listOf(
                // Same lesson, other room.
                SchoolChange("modify|2026-12-14|$monday", date("2026-12-14"), SchoolChange.Kind.modify, monday, room = "BC301"),
                // An even-week lesson in an odd week is extra.
                SchoolChange(
                    "add|2026-12-16|390001|10:00|11:50#1", date("2026-12-16"), SchoolChange.Kind.add, subjectID = "390001", start = time("10:00"), end = time("11:50"), room = "PU1",
                ),
                SchoolChange(
                    "add|2026-12-18|390003|14:00|15:00#1", date("2026-12-18"), SchoolChange.Kind.add, subjectID = "390003", start = time("14:00"), end = time("15:00"), room = "B-1",
                ),
                SchoolChange("dayOff|2026-12-18", date("2026-12-18"), SchoolChange.Kind.cancelDay, note = "Dekanské voľno"),
                SchoolChange("dayOff|2026-12-19", date("2026-12-19"), SchoolChange.Kind.cancelDay),
            ),
            range,
        )
        read.subjects.map { it.externalID } shouldBe listOf("390001", "390003")
        fun refused(json: String) = refusal { UIS.decodeDated(answer(json), range, base) }
        refused("""{"periodicLessons":[],"blockLessons":[${block("1", "20270104", "1", "08:00", "09:00", "A")}]}""") shouldBe listOf("blockLessons[].date")
        refused("""{"blockLessons":[],"daysOff":[{"day":"x"}]}""") shouldBe listOf("daysOff[].date")
        refused("""{"blockLessons":[],"daysOff":[7]}""") shouldBe listOf("daysOff[]")
    }

    @Test fun theStudentNumberComesFromTheTimetableLink() {
        UIS.studentID("""<a href="/auth/katalog/rozvrhy_view.pl?rozvrh_student=91984;zobraz=1;lang=sk">Rozvrh</a><a href="?rozvrh_student=91984">""") shouldBe "91984"
        for (page in listOf("<html></html>", "rozvrh_student=1 rozvrh_student=2", "rozvrh_student=x", "rozvrh_student=1234567890123")) {
            refusal { UIS.studentID(page) } shouldBe listOf("rozvrh_student")
        }
    }
}
