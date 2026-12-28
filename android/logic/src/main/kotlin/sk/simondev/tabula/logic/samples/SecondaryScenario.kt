package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.Weekday.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.BellScheduleTemplate
import sk.simondev.tabula.core.presets.OnboardingAnswers
import sk.simondev.tabula.core.schedule.WeekParity
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.logic.samples.SampleScenarios.d
import sk.simondev.tabula.logic.samples.SampleScenarios.t
import java.time.Instant

/**
 * A Slovak secondary school (gymnázium, 2.B) with odd/even (A/B) weeks, a short-day override on Thursday 2026-10-15, homework and exams.
 */
data class SecondaryScenario(
    val answers: OnboardingAnswers,
    /** The database straight after onboarding (before subjects, lessons, overrides …). */
    val onboardedDatabase: TabulaDatabase,
    val database: TabulaDatabase,
    /** The settings-derived calendar context (Europe/Bratislava, Monday). */
    val context: CalendarContext,
    val timetable: Timetable,
    val regularBell: BellSchedule,
    /** The short-day bell schedule used by the override. */
    val shortBell: BellSchedule,
    /** Date carrying the overrides (Thu 2026-10-15). */
    val overrideDate: LocalDate,
    /** 2026-09-01 18:00. */
    val onboardingInstant: Instant,
) {
    companion object {
        /** The subjects, in creation order. */
        val seeds = listOf(
            SubjectSeed("SJL", "Slovenský jazyk a literatúra", "📖", "Mgr. Kováčová", "214"),
            SubjectSeed("MAT", "Matematika", "📐", "Mgr. Horváth", "214"),
            SubjectSeed("ANJ", "Anglický jazyk", "🗣️", "Mgr. Baláž", "JAZ-2"),
            SubjectSeed("FYZ", "Fyzika", "⚛️", "RNDr. Tóth", "Lab FYZ"),
            SubjectSeed("CHE", "Chémia", "🧪", "Ing. Vargová", "Lab CHE"),
            SubjectSeed("BIO", "Biológia", "🧬", "Mgr. Lukáčová", "214"),
            SubjectSeed("DEJ", "Dejepis", "🏛️", "PhDr. Molnár", "214"),
            SubjectSeed("GEO", "Geografia", "🌍", "Mgr. Szabová", "214"),
            SubjectSeed("INF", "Informatika", "💻", "Ing. Kollár", "INF-1"),
            SubjectSeed("TSV", "Telesná a športová výchova", "⚽", "Mgr. Hudák", "Telocvičňa"),
            SubjectSeed("NEJ", "Nemecký jazyk", "💬", "Mgr. Németh", "JAZ-1"),
            SubjectSeed("ETV", "Etická výchova", "🤝", "Mgr. Králová", "214"),
        )
    }
}

/** Builds the secondary scenario. */
fun SampleScenarios.secondary(): SecondaryScenario {
    val onboardingInstant = bootstrapContext.date(d(2026, 9, 1), t(18))
    val editInstant = bootstrapContext.date(d(2026, 10, 12), t(7, 30))
    val overrideDate = d(2026, 10, 15)

    val rotation = RotationScheme.WeekCycle(
        WeekCycle(2, WeekCycleAnchor.IsoWeekParity(WeekParity.defaultPolicy(UserProfile.secondary, "SK"), offset = 0), listOf("A", "B")),
    )
    val answers = OnboardingAnswers(
        profile = UserProfile.secondary, timetableName = "Gymnázium – 2.B", timetableEmoji = "🏫", bellScheduleName = "Bežný deň",
        rotation = rotation, term = term("1. polrok 2026/27", d(2026, 9, 2), d(2027, 1, 31)),
        enabledReminderTargets = setOf(ReminderTarget.homework, ReminderTarget.exam, ReminderTarget.packTonight), hourCycle = HourCycle.h24,
    )
    val b = ScenarioBuilder(0x7AB0_DE30, 0xDE30uL, answers, onboardingInstant, editInstant)
    val context = CalendarContext(b.onboarded.settings, timeZone, Weekday.monday)
    val regularBell = b.bellSchedules[0]
    val periods = regularBell.lessonPeriods
    b.addSubjects(SecondaryScenario.seeds)

    // A realistic gymnázium week; a few lessons only in week A = cycle week 1 or week B = 2.
    fun lesson(
        weekday: Weekday, period: Int, short: String, span: Int = 1, weeks: Set<Int>? = null, room: String? = null,
        bring: List<String> = emptyList(), notes: String? = null,
    ) = b.lesson(weekday, short, LessonSlot.Period(periods[period - 1].id, span), weeks, room, notes = notes, bring = bring)
    val sportsKit = listOf("športový úbor", "prezuvky do telocvične")
    listOf("SJL", "MAT", "ANJ", "FYZ", "DEJ").forEachIndexed { index, short -> lesson(monday, index + 1, short) }
    lesson(monday, 6, "TSV", bring = sportsKit)
    listOf("MAT", "CHE", "SJL", "BIO", "NEJ", "GEO").forEachIndexed { index, short -> lesson(tuesday, index + 1, short) }
    lesson(tuesday, 7, "INF", weeks = setOf(1), notes = "Len v týždni A")
    lesson(tuesday, 7, "ETV", weeks = setOf(2), notes = "Len v týždni B")
    listOf("ANJ", "SJL", "MAT").forEachIndexed { index, short -> lesson(wednesday, index + 1, short) }
    val doubleComputing = lesson(wednesday, 4, "INF", span = 2, notes = "Projekt: webová stránka triedy")
    lesson(wednesday, 6, "DEJ")
    lesson(thursday, 1, "FYZ")
    val thursdayMaths = lesson(thursday, 2, "MAT")
    lesson(thursday, 3, "CHE", bring = listOf("laboratórny plášť", "ochranné okuliare"))
    val thursdayEnglish = lesson(thursday, 4, "ANJ")
    lesson(thursday, 5, "SJL")
    lesson(thursday, 6, "TSV", bring = sportsKit)
    listOf("BIO", "GEO", "NEJ", "MAT").forEachIndexed { index, short -> lesson(friday, index + 1, short) }
    lesson(friday, 5, "BIO", weeks = setOf(1), room = "Lab BIO", bring = listOf("zošit na laboratórne práce"))
    lesson(friday, 5, "FYZ", weeks = setOf(2), notes = "Laboratórne cvičenie")
    lesson(friday, 6, "ETV", weeks = setOf(1))

    b.breaks += CalendarBreak(
        b.ids.next(), b.onboardingMeta(), null, "Jesenné prázdniny", LocalDateRange(d(2026, 10, 29), d(2026, 10, 30)), BreakKind.holiday,
    )

    // Short-day schedule: a copy of the regular schedule *with the same period IDs* and 30-minute lessons.
    val shortTimes = BellScheduleTemplate(firstStart = t(8), lessonMinutes = 30, breakMinutes = listOf(5, 10, 5), count = periods.size).lessonTimes()
    val shortBell = BellSchedule(
        b.ids.next(), b.meta(), b.timetable.id, "Skrátené vyučovanie",
        periods.zip(shortTimes) { period, time -> Period(period.id, period.label, time.start, time.end) },
    )
    b.bellSchedules += shortBell
    b.override(overrideDate, OverrideChange.UseBellSchedule(shortBell.id))
    b.override(overrideDate, OverrideChange.CancelLesson(thursdayEnglish.id))
    b.override(overrideDate, OverrideChange.ModifyLesson(thursdayMaths.id, LessonPatch(room = "Aula", teacher = "Mgr. Novák (suplovanie)")))
    b.override(
        overrideDate,
        OverrideChange.AddLesson(OneOffLesson(b.subject("INF"), LessonSlot.Period(periods[6].id, span = 1), notes = "Konzultácia k projektu")),
    )

    b.task("Slovná zásoba – Unit 4", "ANJ", TaskDue.Date(d(2026, 10, 14)))
    b.task("Pracovný list – kvadratické rovnice", "MAT", TaskDue.Date(d(2026, 10, 15)))
    b.task(
        "Slohová práca: úvaha", "SJL", TaskDue.DateTime(d(2026, 10, 19), t(8)),
        reminderOverride = ReminderOverride(
            offsets = listOf(ReminderOffset.DaysBefore(1, at = t(17)), ReminderOffset.MinutesBefore(30)), tier = DeliveryTier.timeSensitive,
        ),
    )
    b.task("Referát – Veľká Morava", "DEJ", TaskDue.Date(d(2026, 10, 16)), completedAt = editInstant)
    b.exam("Písomka – organická chémia", "CHE", ExamKind.test, d(2026, 10, 22), t(10), t(10, 45), "Lab CHE", topics = listOf("alkány", "alkény"))
    b.exam("Test – stavba bunky", "BIO", ExamKind.test, d(2026, 10, 27), t(8), reminderOverride = ReminderOverride(tier = DeliveryTier.alarm))

    // Relative to the reference day Tue 2026-10-13: overdue (due Mon 12th), due today with 2/5 subtasks + weekly repeat, a high-priority
    // assignment next week linked to one lesson occurrence, a completed task due today (no badge), a past History exam (Mon 12th).
    val yesterday = d(2026, 10, 12)
    val eveningBefore = bootstrapContext.date(yesterday, t(19))
    b.task("Laboratórny protokol – hustota telies", "FYZ", TaskDue.Date(yesterday))
    val vocabularyID: EntityID<TaskItem> = b.ids.next()
    val vocabularyMeta = b.meta()
    val steps = listOf("Slovíčka 1–10", "Slovíčka 11–20", "Gramatika: Perfekt", "Cvičenie 4 v pracovnom zošite", "Nahrať výslovnosť")
    val subtasks = steps.mapIndexed { index, title -> Subtask(b.ids.next(), b.meta(), title, if (index < 2) eveningBefore else null, index) }
    b.tasks += TaskItem(
        id = vocabularyID, meta = vocabularyMeta, title = "Nemčina – Lektion 3", subjectID = b.subject("NEJ"), timetableID = b.timetable.id,
        due = TaskDue.Date(today), notes = "Každý utorok nová lekcia.",
        repeatRule = RepeatRule(RepeatFrequency.weekly, interval = 1, weekdays = setOf(tuesday)), subtasks = subtasks,
    )
    val projectDate = d(2026, 10, 21)
    b.task(
        "Projekt – prvá verzia webovej stránky triedy", "INF", TaskDue.Date(projectDate), TaskKind.assignment, TaskPriority.high,
        LessonLink(doubleComputing.id, projectDate),
    )
    b.task("Prečítať kapitolu Bunka", "BIO", TaskDue.Date(today), completedAt = eveningBefore)
    b.exam(
        "Písomka – Veľká Morava", "DEJ", ExamKind.test, yesterday, periods[4].start, periods[4].end, "214",
        topics = listOf("Samova ríša", "Cyril a Metod"),
    )
    // Student tools: a revision plan for the Chemistry test (four sessions after school, the first one done) and the term's grades (1 is
    // best; tests count twice).
    val chemistry = b.exams.first { it.subjectID == b.subject("CHE") }
    for ((day, topic) in listOf(12 to "alkány", 16 to "alkény", 19 to "alkány", 21 to "alkény")) {
        b.session(chemistry, d(2026, 10, day), t(15), 45, topic, completedAt = if (day == 12) eveningBefore else null)
    }
    b.grade("SJL", "Ústna odpoveď", 100, 1, d(2026, 9, 22))
    b.grade("SJL", "Písomka 1", 200, 2, d(2026, 10, 1))
    b.grade("MAT", "Písomka 1", 100, 2, d(2026, 9, 24))
    b.grade("MAT", "Ústna odpoveď", 200, 1, d(2026, 10, 7))
    b.grade("ANJ", "Písomka 1", 100, 2, d(2026, 9, 28))
    b.grade("FYZ", "Písomka 1", 300, 2, d(2026, 10, 5))
    b.grade("FYZ", "Laboratórne cvičenie", 100, 1, d(2026, 10, 9))
    b.grade("CHE", "Písomka 1", 200, 2, d(2026, 9, 29))
    b.grade("CHE", "Ústna odpoveď", 300, 1, d(2026, 10, 8))
    b.grade("BIO", "Ústna odpoveď", 100, 1, d(2026, 10, 2))
    b.grade("DEJ", "Referát – Veľká Morava", 100, 1, yesterday)
    return SecondaryScenario(answers, b.onboarded, b.database, context, b.timetable, regularBell, shortBell, overrideDate, onboardingInstant)
}
