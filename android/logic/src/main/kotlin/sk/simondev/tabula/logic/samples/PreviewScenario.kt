package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.Weekday.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.OnboardingAnswers
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.logic.samples.SampleScenarios.d
import sk.simondev.tabula.logic.samples.SampleScenarios.t
import java.time.Instant
import java.time.ZoneId

// The English store preview scenario (`-TabulaSeed preview`): a fictional UK class, one plain week, no A/B rotation.
// Reference instant: Tue 2026-11-10 10:20 Europe/London: Mathematics now, Biology next.

val SampleScenarios.previewTimeZone: ZoneId get() = ZoneId.of("Europe/London")
private val previewContext get() = CalendarContext(SampleScenarios.previewTimeZone, Weekday.monday)

/** Tue 2026-11-10. */
val SampleScenarios.previewToday: LocalDate get() = d(2026, 11, 10)

/** Tue 2026-11-10 10:20 in London. */
val SampleScenarios.previewReferenceNow: Instant get() = previewContext.date(previewToday, t(10, 20))

/** Builds the preview database. [blank] stops after onboarding + the bell grid (the photo-import starting point). */
fun SampleScenarios.preview(blank: Boolean = false): TabulaDatabase {
    val answers = OnboardingAnswers(
        profile = UserProfile.secondary, timetableName = "Class 11B", timetableEmoji = "🏫", bellScheduleName = "Regular day",
        term = term("Autumn term 2026", d(2026, 9, 2), d(2026, 12, 18)),
        enabledReminderTargets = setOf(ReminderTarget.homework, ReminderTarget.exam), hourCycle = HourCycle.h24,
    )
    val b = ScenarioBuilder(
        0x7AB0_9E11, 0x9E11uL, answers, previewContext.date(d(2026, 9, 1), t(18)), previewContext.date(d(2026, 11, 9), t(19)),
    )
    // The exact grid of the printable import photo (6 periods, 45 minutes).
    val periods = listOf(t(8), t(8, 55), t(9, 55), t(10, 50), t(11, 45), t(13, 15)).map { Period(b.ids.next(), null, it, it.adding(45)!!) }
    b.bellSchedules[0] = b.bellSchedules[0].copy(periods = periods)
    if (blank) return b.database

    b.addSubjects(
        listOf(
            SubjectSeed("Maths", "Mathematics", "📐", "Ms Carter", "204"),
            SubjectSeed("Eng", "English", "📖", "Mr Patel", "112"),
            SubjectSeed("Bio", "Biology", "🧬", "Dr Okafor", "Lab 2"),
            SubjectSeed("Hist", "History", "🏛️", "Mr Hughes", "118"),
            SubjectSeed("Chem", "Chemistry", "🧪", "Ms Nguyen", "Lab 1"),
            SubjectSeed("Phys", "Physics", "⚛️", "Mr Fraser", "Lab 3"),
            SubjectSeed("Geog", "Geography", "🌍", "Ms Bailey", "120"),
            SubjectSeed("CS", "Computer Science", "💻", "Mr Ahmed", "IT 1"),
            SubjectSeed("PE", "PE", "⚽", "Ms Walker", "Sports hall"),
        ),
    )
    val grid = listOf(
        monday to "Eng Maths Hist Chem PE Geog", tuesday to "Hist Eng Maths Bio CS Phys", wednesday to "Maths Phys Eng Geog Bio PE",
        thursday to "Chem Maths Bio Hist Eng CS", friday to "Bio Geog Maths Eng Hist",
    )
    val lessons = grid.associate { (day, shorts) ->
        day to shorts.split(" ").mapIndexed { index, short -> b.lesson(day, short, LessonSlot.Period(periods[index].id, span = 1)) }
    }

    val algebraDue = d(2026, 11, 11) // next Mathematics lesson: Wed period 1
    val algebraID: EntityID<TaskItem> = b.ids.next()
    val algebraMeta = b.meta()
    val subtasks = listOf("Questions 1–10", "Check answers").mapIndexed { index, title -> Subtask(b.ids.next(), b.meta(), title, null, index) }
    b.tasks += TaskItem(
        id = algebraID, meta = algebraMeta, title = "Finish algebra exercises", subjectID = b.subject("Maths"), timetableID = b.timetable.id,
        due = TaskDue.DateTime(algebraDue, t(8)), linkedLesson = LessonLink(lessons.getValue(wednesday)[0].id, algebraDue), subtasks = subtasks,
    )
    b.task("Read chapter 4", "Eng", TaskDue.Date(d(2026, 11, 12)))
    b.task("Lab report draft", "Bio", TaskDue.Date(d(2026, 11, 13)))
    b.exam(
        "Biology quiz", "Bio", ExamKind.test, d(2026, 11, 13), periods[0].start, periods[0].end, "Lab 2",
        topics = listOf("Cells", "Photosynthesis"), reminderOverride = ReminderOverride(offsets = listOf(ReminderOffset.DaysBefore(1, at = t(18)))),
    )
    b.exam("History test", "Hist", ExamKind.test, d(2026, 11, 19), periods[3].start, periods[3].end, "118", topics = listOf("The Tudors"))
    return b.database
}
