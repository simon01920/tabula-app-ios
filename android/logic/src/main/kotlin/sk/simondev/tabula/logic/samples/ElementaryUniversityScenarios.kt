package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.Weekday.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.OnboardingAnswers
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schedule.WeekParity
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.logic.samples.SampleScenarios.d
import sk.simondev.tabula.logic.samples.SampleScenarios.t

/**
 * Primary school (ZŠ, 3.A): 6 × 45 min bell schedule, no rotation, big tiles, a room change and a cancelled lesson on the reference day
 * (Tue 2026-10-13), one homework, one dictation.
 */
fun SampleScenarios.elementary(): TabulaDatabase {
    val answers = OnboardingAnswers(
        profile = UserProfile.elementary, timetableName = "ZŠ – 3.A", timetableEmoji = "🎒", bellScheduleName = "Zvonenie",
        term = term("1. polrok 2026/27", d(2026, 9, 2), d(2027, 1, 31)), hourCycle = HourCycle.h24,
    )
    val b = ScenarioBuilder(
        0x7AB0_E1E0, 0xE1E0uL, answers, bootstrapContext.date(d(2026, 9, 1), t(18)), bootstrapContext.date(d(2026, 10, 12), t(16)),
    )
    val periods = b.bellSchedules[0].lessonPeriods
    val classTeacher = "Mgr. Novotná"
    b.addSubjects(
        listOf(
            SubjectSeed("SJL", "Slovenský jazyk", "📖", classTeacher, "3.A"),
            SubjectSeed("MAT", "Matematika", "📐", classTeacher, "3.A"),
            SubjectSeed("ANJ", "Anglický jazyk", "🗣️", "Mgr. Hanková", "Jazyková učebňa"),
            SubjectSeed("PDA", "Prírodoveda", "🌱", classTeacher, "3.A"),
            SubjectSeed("VLA", "Vlastiveda", "🗺️", classTeacher, "3.A"),
            SubjectSeed("VYV", "Výtvarná výchova", "🎨", classTeacher, "3.A"),
            SubjectSeed("HUV", "Hudobná výchova", "🎵", "Mgr. Bartošová", "Hudobňa"),
            SubjectSeed("TSV", "Telesná a športová výchova", "⚽", "Mgr. Kučera", "Telocvičňa"),
            SubjectSeed("INF", "Informatika", "💻", "Mgr. Šimko", "Učebňa INF"),
        ),
    )
    val bring = mapOf("TSV" to listOf("cvičebný úbor", "tenisky"), "VYV" to listOf("vodové farby", "štetce", "obrus"))
    val week = listOf(
        monday to "SJL MAT ANJ PDA TSV", tuesday to "MAT SJL VLA VYV HUV", wednesday to "SJL MAT INF ANJ",
        thursday to "MAT SJL PDA TSV VYV", friday to "SJL MAT VLA HUV",
    )
    val lessons = week.associate { (weekday, shorts) ->
        weekday to shorts.split(" ").mapIndexed { index, short ->
            b.lesson(weekday, short, LessonSlot.Period(periods[index].id, span = 1), bring = bring[short].orEmpty())
        }
    }
    // Reference day: art moves to the school library, music is cancelled (teacher on a trip).
    b.override(today, OverrideChange.ModifyLesson(lessons.getValue(tuesday)[3].id, LessonPatch(room = "Knižnica")))
    b.override(today, OverrideChange.CancelLesson(lessons.getValue(tuesday)[4].id))
    b.task("Prečítať rozprávku na s. 24", "SJL", TaskDue.Date(d(2026, 10, 14)))
    b.exam("Diktát – vybrané slová po B", "SJL", ExamKind.written, d(2026, 10, 20))
    return b.database
}

/**
 * University (FIIT STU, 2nd year Bc.): free-form 90-minute blocks, odd/even weeks, buildings, lecture / seminar / lab types, a winter
 * semester, one cancelled lecture next week, an assignment and exams.
 */
fun SampleScenarios.university(): TabulaDatabase {
    // No user labels: the app's own localised "Odd week" / "Even week" phrases name the weeks.
    val rotation = RotationScheme.WeekCycle(
        WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(WeekParity.defaultPolicy(UserProfile.university, "SK"), offset = 0)),
    )
    val answers = OnboardingAnswers(
        profile = UserProfile.university, timetableName = "FIIT – 2. ročník", timetableEmoji = "🎓", bellScheduleName = "Bloky",
        rotation = rotation, term = term("Zimný semester 2026/27", d(2026, 9, 21), d(2026, 12, 18)), hourCycle = HourCycle.h24,
    )
    val b = ScenarioBuilder(
        0x7AB0_0E10, 0x0E10uL, answers, bootstrapContext.date(d(2026, 9, 18), t(20)), bootstrapContext.date(d(2026, 10, 12), t(21)),
    )
    // Credits (STUDENT_TOOLS §7): two courses already earned; "PS" has none, so the credit-weighted average says it leaves one out.
    b.addSubjects(
        listOf(
            SubjectSeed("MA", "Matematická analýza", "📈", "doc. RNDr. Kováč, PhD.", building = "FIIT", credits = SubjectCredits(600)),
            SubjectSeed("LA", "Lineárna algebra", "🧮", "Mgr. Pekárová, PhD.", building = "FIIT", credits = SubjectCredits(500)),
            SubjectSeed("PROG", "Procedurálne programovanie", "💻", "Ing. Tomko, PhD.", building = "FIIT", credits = SubjectCredits(600, earned = true)),
            SubjectSeed("DBS", "Databázové systémy", "🗄️", "doc. Ing. Lacko, PhD.", building = "FIIT", credits = SubjectCredits(500)),
            SubjectSeed("PS", "Pravdepodobnosť a štatistika", "📊", "RNDr. Ďurišová, PhD.", building = "FIIT"),
            SubjectSeed("AP", "Akademické písanie", "✍️", "Mgr. Rybárová", building = "FIIT", credits = SubjectCredits(300, earned = true)),
        ),
        colourStep = 2,
    )
    fun block(
        weekday: Weekday, start: LocalTime, short: String, type: LessonType, room: String, weeks: Set<Int>? = null, teacher: String? = null,
        notes: String? = null,
    ): Lesson = b.lesson(weekday, short, LessonSlot.Time(start, start.adding(90)!!), weeks, room, teacher, type, notes)

    val analysisLecture = block(monday, t(8), "MA", LessonType.lecture, "Aula Minor")
    val algebraSeminar = block(monday, t(10), "LA", LessonType.seminar, "-1.65", teacher = "Ing. Bednár")
    block(monday, t(14), "PROG", LessonType.lab, "3.14", teacher = "Ing. Holub")
    val databaseLecture = block(tuesday, t(9), "DBS", LessonType.lecture, "Aula Minor")
    block(tuesday, t(11), "PS", LessonType.lecture, "Aula Minor")
    block(tuesday, t(13), "DBS", LessonType.lab, "4.23", weeks = setOf(1), teacher = "Ing. Krajčí")
    block(tuesday, t(13), "PS", LessonType.seminar, "-1.40", weeks = setOf(2), teacher = "Mgr. Fedor")
    block(wednesday, t(8), "PROG", LessonType.lecture, "Aula Minor")
    val analysisSeminar = block(wednesday, t(10), "MA", LessonType.seminar, "-1.65", teacher = "Mgr. Šebo")
    block(thursday, t(9), "LA", LessonType.lecture, "Aula Minor")
    block(thursday, t(13), "AP", LessonType.seminar, "2.05", notes = "Konzultácie k semestrálnej práci")
    block(friday, t(8), "PS", LessonType.lab, "3.14", weeks = setOf(1), teacher = "Mgr. Fedor")

    // The Monday lecture next week is cancelled (dean's day).
    b.override(d(2026, 10, 19), OverrideChange.CancelLesson(analysisLecture.id))
    // Missed lessons of the semester so far, one course per state with the default allowance 2: MA seminar at it, LA seminar 1 over,
    // MA lecture 1 remaining, and this morning's DBS lecture (in progress at 10:20, so it can already be marked).
    val missed: List<Pair<Lesson, LocalDate>> = listOf(
        analysisSeminar to d(2026, 9, 30), analysisSeminar to d(2026, 10, 7),
        algebraSeminar to d(2026, 9, 28), algebraSeminar to d(2026, 10, 5), algebraSeminar to d(2026, 10, 12),
        analysisLecture to d(2026, 10, 12), databaseLecture to d(2026, 10, 13),
    )
    for ((lesson, date) in missed) b.absences += Absence(b.meta(), b.timetable.id, lesson.id, date, lesson.subjectID, lesson.lessonType)
    b.task(
        "Zadanie 2 – návrh databázy", "DBS", TaskDue.DateTime(d(2026, 10, 20), t(23, 59)), TaskKind.assignment, TaskPriority.high,
    )
    b.exam(
        "Priebežný test 1", "MA", ExamKind.midterm, d(2026, 10, 28), t(8), t(9, 30), "Aula Minor", "FIIT", listOf("limity", "derivácie"),
    )
    // The winter exam period (the Exams tab groups the finals under it; it lies after the semester) with two finals inside it.
    b.breaks += CalendarBreak(
        b.ids.next(), b.meta(), b.timetable.id, "Skúškové obdobie – zimný semester",
        LocalDateRange(d(2027, 1, 4), d(2027, 2, 12)), BreakKind.examPeriod,
    )
    b.exam(
        "Skúška – Matematická analýza", "MA", ExamKind.final, d(2027, 1, 12), t(8), t(11), "Aula Minor", "FIIT",
        listOf("limity", "derivácie", "integrály", "rady"),
    )
    b.exam("Skúška – Databázové systémy", "DBS", ExamKind.oral, d(2027, 1, 21), t(9), room = "4.23", building = "FIIT")
    // Student tools: a revision plan for the midterm (free periods on Mondays, one session after school; the first one done) and grades in
    // percent.
    val midterm = b.exams.first { it.kind == ExamKind.midterm }
    b.session(midterm, d(2026, 10, 12), t(11, 30), 90, "limity", completedAt = bootstrapContext.date(d(2026, 10, 12), t(21)))
    b.session(midterm, d(2026, 10, 19), t(11, 30), 90, "derivácie")
    b.session(midterm, d(2026, 10, 21), t(15), 90, "limity")
    b.session(midterm, d(2026, 10, 26), t(11, 30), 90, "derivácie")
    b.grade("MA", "Písomka 1", 7800, 1, d(2026, 10, 5))
    b.grade("LA", "Písomka 1", 9150, 1, d(2026, 10, 8))
    b.grade("PROG", "Laboratórne cvičenie", 8800, 1, d(2026, 9, 28))
    b.grade("PROG", "Písomka 1", 9500, 2, d(2026, 10, 7))
    b.grade("DBS", "Ústna odpoveď", 8400, 1, d(2026, 10, 6))
    b.grade("PS", "Písomka 1", 6700, 1, d(2026, 10, 9))
    return b.database
}
