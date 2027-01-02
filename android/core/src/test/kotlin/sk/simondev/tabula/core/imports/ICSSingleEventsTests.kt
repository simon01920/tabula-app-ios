package sk.simondev.tabula.core.imports

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.ICSEventInfo
import sk.simondev.tabula.core.schoolsync.ICSEventText
import sk.simondev.tabula.core.schoolsync.ICSSchoolText
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.support.next

private val exam = ICSSingleChoice.exam
private val lesson = ICSSingleChoice.lesson
private val leaveOut = ICSSingleChoice.leaveOut

private fun named(summary: String, lines: String) = event(lines, summary)
private fun calendar(vararg events: String) = calendar(events.joinToString("\n"))

/** Weekly lessons, a one-off talk, two exams by name, one by category in a weekly slot, an exam day, a holiday. */
private val semester = calendar(
    named("Math", "UID:1\nLOCATION:A1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=10"),
    named("Physics (Lecture)", "UID:2\nDTSTART:20270106T100000\nDTEND:20270106T113000\nRRULE:FREQ=WEEKLY;COUNT=10"),
    named("Robotics talk", "UID:3\nDTSTART:20270115T140000\nDTEND:20270115T153000"),
    named("Math exam", "UID:4\nLOCATION:Aula\nDTSTART:20270222T090000\nDTEND:20270222T110000"),
    named("Math", "UID:5\nCATEGORIES:Exam\nLOCATION:A1\nDTSTART:20270315T080000\nDTEND:20270315T093000"),
    named("Skúška z fyziky", "UID:6\nDTSTART;VALUE=DATE:20270224\nDTEND;VALUE=DATE:20270225"),
    named("Rector's Day", "UID:7\nDTSTART;VALUE=DATE:20270113"),
)

private fun texts(singles: List<ICSSingleEvent>) = singles.map {
    val time = it.start?.let { start -> "$start-${it.end}" } ?: "all-day"
    "${it.date} $time ${it.subject} ${it.room ?: "-"} ${it.suggestion}" + it.examKind?.let { kind -> "/${kind.rawValue}" }.orEmpty()
}

/** Resolved lessons of `payload` must be the file's occurrences without the events that are no longer lessons. */
private fun checkInvariant(result: ICSImportResult, choices: List<ICSSingleChoice>, context: CalendarContext = bratislava) {
    val removed = result.singles.zip(choices).mapNotNull { (single, choice) -> if (choice == lesson) null else single.occurrence }.toSet()
    val payload = result.payload(choices)
    lines(resolved(payload, context)) shouldBe lines(result.occurrences.filter { it !in removed })
    payload.exams.size shouldBe choices.filterIndexed { index, choice -> choice == exam && exam in result.singles[index].choices }.size
}

/** Lesson for every timed event, nothing for the all-day ones: the import as it was. */
private fun allLessons(result: ICSImportResult) = result.singles.map { if (it.start == null) leaveOut else lesson }

/** STUDENT_TOOLS §4.1: one-time events of a calendar import, their suggestions and the student's choice per event. */
class ICSSingleEventsTests {
    // Classification

    @Test fun singlesAreApartFromTheWeeklyLessons() {
        val result = checked(semester)
        texts(result.singles) shouldBe listOf(
            "2027-01-15 14:00-15:30 Robotics talk - lesson",
            "2027-02-22 09:00-11:00 Math exam Aula exam/final",
            "2027-02-24 all-day Skúška z fyziky - exam/final",
            "2027-03-15 08:00-09:30 Math A1 exam/final", // an exam by category, once, at the weekly lesson's slot
        )
        result.notices shouldBe listOf(ICSImportNotice.AllDay(1)) // the exam day is offered, not counted
        result.singles.map { it.choices } shouldBe ICSSingleChoice.entries.let { listOf(it, it, listOf(exam, leaveOut), it) }
    }

    @Test fun aWeeklySeriesThatSaysExamIsListedDateByDate() {
        val result = checked(calendar(
            named("Quiz", "UID:1\nDTSTART:20270108T120000\nDTEND:20270108T123000\nRRULE:FREQ=WEEKLY;COUNT=3"),
            named("Math", "UID:2\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=3"),
        ))
        texts(result.singles) shouldBe listOf("08", "15", "22").map { "2027-01-$it 12:00-12:30 Quiz - lesson/quiz" }
    }

    @Test fun aFileWithoutSinglesHasNone() {
        val result = checked(calendar(named("Math", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=5")))
        expect(result.singles.isEmpty() && result.notices.isEmpty())
        result.payload(emptyList()) shouldBe result.payload
    }

    /** A weekly course whose name has an exam word is listed, but suggested as a lesson (its event has over 2 dates). */
    @Test fun aWeeklyCourseWithAnExamWordStaysALesson() {
        val result = checked(calendar(
            named("Test Driven Development", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=13"),
            named("Clinical Examination", "UID:2\nDTSTART:20270105T080000\nDTEND:20270105T093000\nRRULE:FREQ=WEEKLY;COUNT=13"),
            named("Kvíz", "UID:3\nDTSTART:20270106T150000\nDTEND:20270106T160000\nRRULE:FREQ=WEEKLY;COUNT=13"),
        ), languages = listOf("sk"))
        expect(result.singles.size == 39 && result.singles.all { it.suggestion == lesson && it.examKind != null })
        // The default result is the import as it was.
        result.payload(result.suggestedChoices) shouldBe result.payload

        fun midterms(count: Int) =
            checked(calendar(named("Midterm", "UID:1\nDTSTART:20270301T120000\nDTEND:20270301T130000\nRRULE:FREQ=WEEKLY;COUNT=$count"))).suggestedChoices
        midterms(2) shouldBe listOf(exam, exam) // twice in its slot is still an exam
        midterms(3) shouldBe listOf(lesson, lesson, lesson)
        // Three separate one-off events at one slot: each happens once, so each is an exam.
        checked(calendar(*arrayOf("01", "08", "15").map { named("Midterm", "UID:$it\nDTSTART:202703${it}T120000\nDTEND:202703${it}T130000") }.toTypedArray()))
            .suggestedChoices shouldBe listOf(exam, exam, exam)
    }

    /** A file with only exam days (all-day) is no "noLessons" error. */
    @Test fun aFileWithOnlyExamDays() {
        val result = run(calendar(
            named("Skúška", "UID:1\nDTSTART;VALUE=DATE:20270201"),
            named("Zápočet", "UID:2\nDTSTART;VALUE=DATE:20270203"),
            named("Rector's Day", "UID:3\nDTSTART;VALUE=DATE:20270204"),
        ), languages = listOf("sk"))
        expect(result.occurrences.isEmpty() && result.payload.lessons.isEmpty())
        result.notices shouldBe listOf(ICSImportNotice.AllDay(1))
        texts(result.singles) shouldBe listOf("2027-02-01 all-day Skúška - exam/final", "2027-02-03 all-day Zápočet - exam/test")
        val payload = result.payload(result.suggestedChoices)
        payload.lessons shouldBe emptyList()
        payload.exams.map { it.date } shouldBe listOf(date("2027-02-01"), date("2027-02-03"))
        payload.timetable.timeStructure shouldBe ShareTimeStructure.FreeForm(45)
        failsWith(ICSImportError.NoLessons) { result.payload(listOf(leaveOut, leaveOut)) }
        result.draft(listOf(leaveOut, exam)).exams.size shouldBe 1
        // Without an exam day it stays an error.
        failsWith(ICSImportError.NoLessons) { run(calendar(named("Rector's Day", "UID:1\nDTSTART;VALUE=DATE:20270201"))) }
    }

    // Suggestion words

    @Test fun examWordsInTheAppsLanguages() {
        for ((text, kind) in listOf(
            "Skúška z matematiky" to ExamKind.final, "Zápočet – Fyzika" to ExamKind.test, "Písomka" to ExamKind.test, "Priebežný test 2" to ExamKind.test, // sk
            "Zkouška" to ExamKind.final, "zápočet" to ExamKind.test, "Písemka" to ExamKind.test, // cs
            "Final exam" to ExamKind.final, "Midterm" to ExamKind.midterm, "Quiz 3" to ExamKind.quiz, "Examination" to ExamKind.final, // en
            "Prüfung Analysis" to ExamKind.final, "Klausur" to ExamKind.written, "Klassenarbeit" to ExamKind.test, // de
            "Egzamin" to ExamKind.final, "Kolokwium" to ExamKind.test, "Sprawdzian" to ExamKind.test, "Kartkówka" to ExamKind.quiz, "Zaliczenie" to ExamKind.test, // pl
            "Vizsga" to ExamKind.final, "Zárthelyi dolgozat" to ExamKind.test, // hu
            "Іспит" to ExamKind.final, "Екзамен з фізики" to ExamKind.final, "Залік" to ExamKind.test, "Контрольна робота" to ExamKind.test, // uk
            "Испит" to ExamKind.final, "Kolokvijum" to ExamKind.oral, "Контролни" to ExamKind.test, // sr
            "Partiel" to ExamKind.midterm, "Examen" to ExamKind.final, "Colocviu" to ExamKind.oral, "期末試験" to ExamKind.final, "数学考试" to ExamKind.final, // fr ro ja zh
            "小テスト" to ExamKind.quiz, "期中考试" to ExamKind.midterm,
            "Lineárna algebra" to null, "Software Testing" to null, "Examples" to null, "Zápočtová práca" to null, "" to null,
        )) expect(ICSSchoolText.suggestedExamKind(text) == kind, text)
    }

    /** The calendar link files exams by itself with its own list; the preview's extra words do not change it. */
    @Test fun theLinkRuleKeepsItsList() {
        for (text in listOf("Zápočet", "Klausur", "Іспит", "期末試験", "Sprawdzian")) {
            ICSSchoolText.examKind(text) shouldBe null
            ICSEventInfo.standard(ICSEventText(summary = text), listOf("sk"))?.exam shouldBe null
        }
    }

    // Equality with the import as it was

    /**
     * FNV-1a of the canonical payloads of 120 generated calendars, recorded with this import before one-time events existed. (Swift's
     * number differs: its test generates other calendars. That both engines agree is `ICSGoldenTests`.)
     */
    private val recordedDigest = -7731688149244463218L

    @Test fun allSingleLessonsIsTodaysImportByteForByte() {
        val rng = TestRNG(20261228)
        var today = -0x340d631b7bdddcdbL
        var chosen = today
        fun mix(digest: Long, payload: SharePayloadV1) = ShareCodec.canonicalJSON(payload).fold(digest) { value, byte -> (value xor (byte.toLong() and 0xFF)) * 0x100000001B3L }
        var withSingles = 0
        repeat(120) {
            val sample = ICSGenerator.make(rng)
            val result = try { run(sample.data, sample.context) } catch (_: ICSImportError) { return@repeat }
            if (result.singles.isNotEmpty()) withSingles += 1
            today = mix(today, result.payload)
            chosen = mix(chosen, result.payload(allLessons(result)))
        }
        today shouldBe recordedDigest
        chosen shouldBe recordedDigest
        expect(withSingles > 10)
        val result = run(semester)
        String(ShareCodec.canonicalJSON(result.payload(allLessons(result)))) shouldBe String(ShareCodec.canonicalJSON(result.payload))
    }

    @Test fun randomChoicesKeepTheInvariant() {
        val rng = TestRNG(41)
        repeat(60) {
            val sample = ICSGenerator.make(rng)
            val result = try { run(sample.data, sample.context) } catch (_: ICSImportError) { return@repeat }
            if (result.singles.isEmpty()) return@repeat
            val choices = result.singles.map { ICSSingleChoice.entries.random(rng) }
            try {
                checkInvariant(result, choices, sample.context)
            } catch (_: ICSImportError.NoLessons) {
                expect(exam !in choices)
            }
        }
    }

    // Exams

    @Test fun examsGetTheirFields() {
        val result = run(semester)
        val choices = result.suggestedChoices
        choices shouldBe listOf(lesson, exam, exam, exam)
        checkInvariant(result, choices)
        val payload = result.payload(choices)
        val math = payload.subjects.indexOfFirst { it.name == "Math" }
        expect(payload.includesTasks && payload.tasks.isEmpty())
        payload.exams shouldBe listOf(
            ShareExam("Math exam", ExamKind.final, math, date("2027-02-22"), time("09:00"), time("11:00"), "Aula"),
            ShareExam("Skúška z fyziky", ExamKind.final, null, date("2027-02-24")),
            ShareExam("Math", ExamKind.final, math, date("2027-03-15"), time("08:00"), time("09:30"), "A1"),
        )
        // Through the real share import: exams of the new timetable, the talk a lesson on its one date.
        val imported = ShareImport.materialize(payload, SequentialIDGenerator(0xE1), TestClock(), Fixture.now)
        imported.exams.map { it.timetableID } shouldBe List(3) { imported.timetable.id }
        expect(imported.exams[0].subjectID == imported.subjects[math].id && imported.exams[1].start == null)
        expect("2027-01-15 14:00-15:30 Robotics talk - -" in lines(resolved(payload)))
    }

    @Test fun aChosenExamWithoutAnExamWordIsWritten() {
        val result = run(semester)
        result.payload(listOf(exam) + result.suggestedChoices.drop(1)).exams.first() shouldBe
            ShareExam("Robotics talk", ExamKind.written, null, date("2027-01-15"), time("14:00"), time("15:30"))
    }

    @Test fun leaveOutAddsNothing() {
        val result = run(semester)
        val choices = List(4) { leaveOut }
        checkInvariant(result, choices)
        val payload = result.payload(choices)
        expect(payload.exams.isEmpty() && !payload.includesTasks)
        payload.subjects.map { it.name } shouldBe listOf("Math", "Physics")
        // A day without a time cannot be a lesson: as left out.
        result.payload(choices.with(2) { lesson }) shouldBe payload
    }

    @Test fun onlyExamsGiveATimetableWithoutLessons() {
        val result = run(calendar(
            named("Skúška: Matematika", "UID:1\nDTSTART:20270120T080000\nDTEND:20270120T100000"),
            named("Zápočet Fyzika", "UID:2\nDTSTART:20270122T080000\nDTEND:20270122T100000"),
        ), languages = listOf("sk"))
        result.suggestedChoices shouldBe listOf(exam, exam)
        val payload = result.payload(result.suggestedChoices)
        expect(payload.lessons.isEmpty() && payload.subjects.isEmpty() && payload.breaks.isEmpty())
        payload.exams.map { it.kind } shouldBe listOf(ExamKind.final, ExamKind.test)
        payload.timetable.name shouldBe result.payload.timetable.name
        payload.timetable.timeStructure shouldBe result.payload.timetable.timeStructure
        ShareImport.materialize(payload, SequentialIDGenerator(0xE2), TestClock(), Fixture.now).exams.size shouldBe 2
        failsWith(ICSImportError.NoLessons) { result.payload(listOf(leaveOut, leaveOut)) }
    }

    /** A chosen result with exams and no lessons goes into the student's active timetable. */
    @Test fun examsGoIntoAnExistingTimetable() {
        // The student's timetable: Fyzika and Matematika.
        val lessons = run(calendar(
            named("Fyzika", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=4"),
            named("Matematika", "UID:2\nDTSTART:20270105T080000\nDTEND:20270105T093000\nRRULE:FREQ=WEEKLY;COUNT=4"),
        ), languages = listOf("sk"))
        val ids = SequentialIDGenerator(0xE3)
        val clock = TestClock()
        val imported = ShareImport.materialize(lessons.payload, ids, clock, Fixture.now)
        val database = imported.inserted(TabulaDatabase(settings = AppSettings(meta = Fixture.meta())))
        val timetable = imported.timetable.id
        fun subject(name: String) = database.subjects.first { it.name == name }.id

        val file = run(calendar(
            named("Zápočet z fyziky", "UID:1\nDTSTART:20270201T100000\nDTEND:20270201T120000"),
            named("Skúška z matematiky", "UID:2\nDTSTART:20270203T090000\nDTEND:20270203T110000"),
            named("Skúška z chémie", "UID:3\nDTSTART;VALUE=DATE:20270205"),
        ), languages = listOf("sk"))
        val shared = file.payload(file.suggestedChoices).exams
        expect(shared.size == 3 && shared.all { it.subject == null })

        fun add(exams: List<ShareExam>, into: EntityID<Timetable> = timetable, of: TabulaDatabase = database) = calendarExams(exams, into, of, ids, clock, Fixture.now)
        val first = add(shared)
        first.skipped shouldBe 0
        first.exams.map { it.title } shouldBe listOf("Zápočet z fyziky", "Skúška z matematiky", "Skúška z chémie")
        first.exams.map { it.subjectID } shouldBe listOf(subject("Fyzika"), subject("Matematika"), null)
        expect(first.exams.all { it.timetableID == timetable })
        first.exams.map { it.kind } shouldBe listOf(ExamKind.test, ExamKind.final, ExamKind.final)
        expect(first.exams[1].start == time("09:00") && first.exams[2].start == null)

        // The same file again: nothing new, all counted.
        val after = database.copy(exams = database.exams + first.exams)
        add(shared, of = after).let { expect(it.exams.isEmpty() && it.skipped == 3) }
        // The student typed one of them in another case: still the same exam.
        add(shared, of = after.copy(exams = after.exams.with(after.exams.lastIndex) { copy(title = title.uppercase()) })).skipped shouldBe 3
        // Twice in one go: once.
        add(shared + shared).let { expect(it.exams.size == 3 && it.skipped == 3) }
        // Another timetable's exams do not count, nor its subjects.
        add(shared, into = ids.next(), of = after).let { found -> expect(found.skipped == 0 && found.exams.all { it.subjectID == null }) }
    }

    // Subjects

    @Test fun examSubjectsAreMatchedByWholeWords() {
        fun weekly(name: String, day: String) = named(name, "UID:$name\nDTSTART:2027010${day}T080000\nDTEND:2027010${day}T093000\nRRULE:FREQ=WEEKLY;COUNT=4")
        fun once(summary: String, day: String) = named(summary, "UID:x$day\nDTSTART:202702${day}T120000\nDTEND:202702${day}T130000")
        val result = run(calendar(
            weekly("Lineárna algebra", "4"), weekly("Lineárna algebra a geometria", "5"), weekly("Fyzika", "6"),
            once("Lineárna algebra a geometria - skúška", "10"), once("LINEARNA ALGEBRA – písomka", "11"), once("Skúška", "12"),
            once("Chémia skúška", "15"), once("Fyzikálna chémia test", "16"), once("Biológia", "17"), once("Biológia skúška", "18"),
        ), languages = listOf("sk"))
        result.suggestedChoices shouldBe listOf(exam, exam, exam, exam, exam, lesson, exam)
        // "Biológia" (a single lesson) left out: the exam after it finds no subject.
        val payload = result.payload(result.suggestedChoices.with(5) { leaveOut })
        payload.exams.map { found -> found.subject?.let { payload.subjects[it].name } ?: "-" } shouldBe
            listOf("Lineárna algebra a geometria", "Lineárna algebra", "-", "-", "-", "-")
        payload.subjects.map { it.name } shouldBe listOf("Lineárna algebra", "Lineárna algebra a geometria", "Fyzika")
    }

    private fun subjectOf(title: String, vararg names: String) = ExamSubjects.index(title, names.map(ExamSubjects::words))?.let { names[it] }

    /** A tie on word count gives no subject; a name of 2 letters or fewer must be the whole title. */
    @Test fun examSubjectTiesAndShortNames() {
        for ((title, expected) in listOf(
            "Fyzika a chémia – test" to null, "Fyzikálna chémia test" to "Fyzikálna chémia", "Chémia skúška" to "Chémia",
            "IT test" to null, "it" to "IT", "M skúška" to null, "Test z M" to null, "m" to "M",
            "Anglický jazyk test" to "Anglický jazyk", "Anglický jazyk a nemecký jazyk skúška" to null, "Jazyk test" to null,
        )) expect(subjectOf(title, "Fyzika", "Chémia", "IT", "M", "Fyzikálna chémia", "Anglický jazyk", "Nemecký jazyk") == expected, title)
    }

    /** Slovak and Czech inflect ("Zápočet z fyziky" names "Fyzika"); stems only when words find nothing. */
    @Test fun examSubjectByWordStems() {
        subjectOf("Zápočet z fyziky", "Fyzika", "Matematika") shouldBe "Fyzika"
        subjectOf("Skúška z matematiky", "Matematika", "Matematika 2") shouldBe "Matematika"
        subjectOf("Zkouška z chemie", "Chémia", "Fyzika") shouldBe "Chémia"
        subjectOf("Dejepisná exkurzia – test", "Dejepis") shouldBe null // "-ná" is no case ending
        subjectOf("Písomka z dejepisu", "Dejepis") shouldBe "Dejepis"
        subjectOf("Skúška z práva", "Právo", "Pravdepodobnosť") shouldBe "Právo"
        subjectOf("Zápočet z informatiky", "Informatika", "Informačné systémy") shouldBe "Informatika"
        subjectOf("Zápočet z fyziky", "Fyzika", "Fyzikálna chémia") shouldBe "Fyzika"
        // No case ending, no subject.
        subjectOf("Ekonomika podniku skúška", "Ekonómia") shouldBe null
        subjectOf("Physical Education test", "Physics") shouldBe null
        subjectOf("Historic Preservation exam", "History") shouldBe null
        subjectOf("Test z biológii", "Biológia", "Biologie") shouldBe null // two stems: no guess
        subjectOf("Skúška z fyziky", "Fyzika", "Fyzikum") shouldBe "Fyzika" // "-um" is no nominative ending here
        subjectOf("Skúška z fyziológie", "Fyzika") shouldBe null // "fyzi" + too many other letters
        subjectOf("Test z dejín", "Dejepis") shouldBe null
        subjectOf("Fyzika skúška", "Fyzika", "Fyzikum") shouldBe "Fyzika" // a whole word wins before stems
        subjectOf("Test z IT", "IT", "ITT") shouldBe null
        subjectOf("Fyzikálna chémia – test", "Fyzika") shouldBe null // "fyzikalna": 3 more letters is another word
    }

    // Time

    @Test fun timeZonesAndDaylightSaving() {
        val result = checked(calendar(
            named("Math", "UID:1\nDTSTART:20270301T080000\nDTEND:20270301T093000\nRRULE:FREQ=WEEKLY;COUNT=6"),
            named("Exam A", "UID:2\nDTSTART;TZID=America/New_York:20270310T090000\nDTEND;TZID=America/New_York:20270310T110000"),
            named("Exam B", "UID:3\nDTSTART;TZID=America/New_York:20270320T090000\nDTEND;TZID=America/New_York:20270320T110000"),
            named("Exam C", "UID:4\nDTSTART:20270328T013000Z\nDTEND:20270328T033000Z"),
        ))
        // New York is on summer time from 14 March, Bratislava from 28 March at 02:00 (01:00 UTC).
        texts(result.singles) shouldBe listOf(
            "2027-03-10 15:00-17:00 Exam A - exam/final", "2027-03-20 14:00-16:00 Exam B - exam/final", "2027-03-28 03:30-05:30 Exam C - exam/final",
        )
        result.notices shouldBe listOf(ICSImportNotice.ConvertedTimeZone("America/New_York"))
        checkInvariant(result, result.suggestedChoices)
        val shifted = run(calendar(named("Exam", "UID:1\nDTSTART:20270310T200000Z\nDTEND:20270310T210000Z")), CalendarContext(Fixture.zone("Asia/Tokyo"), Weekday.monday))
        texts(shifted.singles) shouldBe listOf("2027-03-11 05:00-06:00 Exam - exam/final") // the next day in Tokyo
    }

    @Test fun overMidnightIsLeftOutAndCounted() {
        val result = checked(calendar(
            named("Exam", "UID:1\nDTSTART:20270210T233000\nDTEND:20270211T003000"),
            named("Exam", "UID:2\nDTSTART:20270212T220000\nDTEND:20270212T235900"),
            named("Exam", "UID:3\nDTSTART:20270213T230000\nDTEND:20270214T000000"),
        ))
        texts(result.singles) shouldBe listOf("2027-02-12 22:00-23:59 Exam - exam/final")
        result.notices shouldBe listOf(ICSImportNotice.OverMidnight(2))
    }

    @Test fun allDayEvents() {
        val result = checked(calendar(
            named("Math", "UID:0\nDTSTART:20270104T080000\nDTEND:20270104T093000"),
            named("Exam", "UID:1\nDTSTART;VALUE=DATE:20270201"), // offered
            named("Zápočet", "UID:2\nDTSTART;VALUE=DATE:20270202\nDURATION:P1D"), // offered
            named("Exam week", "UID:3\nDTSTART;VALUE=DATE:20270208\nDTEND;VALUE=DATE:20270213"), // several days
            named("Exam", "UID:4\nDTSTART;VALUE=DATE:20270301\nRRULE:FREQ=WEEKLY;COUNT=3"), // repeats
            named("Dean's day", "UID:5\nDTSTART;VALUE=DATE:20270302"), // no exam word
            named("Exam", "UID:6\nDTSTART;VALUE=DATE:20300101"), // outside the period: counted
            named("Exam", "UID:7\nSTATUS:CANCELLED\nDTSTART;VALUE=DATE:20270203"), // cancelled
        ), languages = listOf("sk"))
        texts(result.singles) shouldBe listOf("2027-01-04 08:00-09:30 Math - lesson", "2027-02-01 all-day Exam - exam/final", "2027-02-02 all-day Zápočet - exam/test")
        result.notices shouldBe listOf(ICSImportNotice.AllDay(4))
        result.payload(listOf(lesson, exam, exam)).exams.map { "${it.date} ${it.start ?: "-"} ${it.kind.rawValue}" } shouldBe
            listOf("2027-02-01 - final", "2027-02-02 - test")
    }

    @Test fun duplicatesAreOneEvent() {
        val result = checked(calendar(
            named("Math", "UID:1\nDTSTART:20270104T080000\nDTEND:20270104T093000\nRRULE:FREQ=WEEKLY;COUNT=4"),
            named("Exam", "UID:2\nDTSTART:20270201T080000\nDTEND:20270201T100000"),
            named("Exam", "UID:3\nDTSTART:20270201T080000\nDTEND:20270201T100000"),
            named("Talk", "UID:4\nDTSTART:20270202T080000\nDTEND:20270202T100000"),
            named("Talk", "UID:5\nDTSTART:20270202T080000\nDTEND:20270202T100000"),
            named("Exam", "UID:6\nDTSTART;VALUE=DATE:20270203"),
            named("Exam", "UID:7\nDTSTART;VALUE=DATE:20270203"),
            // The same lesson once more, marked as an exam: the one date is offered as an exam.
            named("Math", "UID:8\nCATEGORIES:Exam\nDTSTART:20270111T080000\nDTEND:20270111T093000"),
        ))
        texts(result.singles) shouldBe listOf(
            "2027-01-11 08:00-09:30 Math - exam/final", "2027-02-01 08:00-10:00 Exam - exam/final", "2027-02-02 08:00-10:00 Talk - lesson",
            "2027-02-03 all-day Exam - exam/final",
        )
        checkInvariant(result, result.suggestedChoices)
    }

    // Size

    @Test fun aThousandEvents() {
        fun many(title: String, count: Int) = run(calendar(*Array(count) { index ->
            val day = date("2027-01-04").adding(days = index / 2).isoString.replace("-", "")
            val hour = if (index % 2 == 0) "08" else "10"
            named(title, "UID:$index\n" + (if (title == "Talk") "LOCATION:R$index\n" else "") + "DTSTART:${day}T${hour}0000\nDTEND:${day}T${hour}3000")
        }))
        // 1,001 exams: one over the share format's limit, so the student leaves one out.
        val exams = many("Exam", 1001)
        // Each event happens once: suggested as exams, though their slots have many dates.
        exams.suggestedChoices shouldBe List(1001) { exam }
        failsWith(ICSImportError.TooLarge) { exams.payload(List(1001) { exam }) }
        val payload = exams.payload(List(1000) { exam } + leaveOut)
        expect(payload.exams.size == 1000 && payload.lessons.isEmpty())
        exams.payload(allLessons(exams)) shouldBe exams.payload

        val talks = many("Talk", 1000)
        talks.suggestedChoices shouldBe List(1000) { lesson }
        talks.payload(talks.suggestedChoices) shouldBe talks.payload
        talks.payload(List(1000) { exam }).exams.size shouldBe 1000
    }
}
