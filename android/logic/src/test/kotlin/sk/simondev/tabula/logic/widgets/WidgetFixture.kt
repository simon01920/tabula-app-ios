package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.logic.reminders.ReminderFixture
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.Store
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.instant
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.sampleContext
import sk.simondev.tabula.logic.samples.*
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Hand-made snapshots (exact boundaries) and the seeded databases, shared by the widget, watch, live update and intent tests. */
object W {
    val today = SampleScenarios.today // Tue 2026-10-13
    val now = SampleScenarios.referenceNow // 10:20
    val secondary: TabulaDatabase get() = SampleScenarios.secondary().database
    val enGB: Locale = Locale.forLanguageTag("en-GB")

    val math = SubjectSummary(newID(), "Mathematics", "MAT", ColorValue(30, 90, 200))
    val bio = SubjectSummary(newID(), "Biology", color = ColorValue(240, 220, 60), symbol = SubjectSymbol.Emoji("🧬"))

    fun build(
        database: TabulaDatabase?, at: Instant = now, tier: Tier = Tier.pro, language: String = "en", context: CalendarContext = sampleContext,
    ): WidgetSnapshot = WidgetSnapshotBuilder.make(database, at, context, tier, if (language == "sk") Locale.forLanguageTag("sk-SK") else enGB, language)

    fun lesson(
        name: String, day: LocalDate, start: String, end: String, subject: SubjectSummary = math, room: String? = "214",
        status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled, reasons: List<ModificationReason>? = null,
    ) = WidgetSnapshot.Lesson("lesson:$name:${day.isoString}", subject, day, time(start), time(end), room, status, reasons)

    fun day(date: LocalDate, kind: WidgetSnapshot.Day.Kind, note: String? = null) = WidgetSnapshot.Day(date, kind, note)
    fun school(date: LocalDate, vararg lessons: WidgetSnapshot.Lesson) = WidgetSnapshot.Day(date, WidgetSnapshot.Day.Kind.school, lessons = lessons.toList())

    fun task(title: String, due: LocalDate, at: String? = null, priority: TaskPriority = TaskPriority.normal) =
        WidgetSnapshot.DueTask(UUID.randomUUID(), title, math, due, at?.let(::time), priority = priority)

    fun exam(on: LocalDate, start: String? = "10:00", end: String? = "10:45", room: String? = "Lab") =
        WidgetSnapshot.UpcomingExam(UUID.randomUUID(), "Organic chemistry", bio, on, start?.let(::time), end?.let(::time), room)

    /** Covers today … today + 2 unless [days] is given; written at 08:00 today. */
    fun snapshot(vararg days: WidgetSnapshot.Day, following: WidgetSnapshot.Lesson? = null, follows: Boolean = true) = WidgetSnapshot(
        generatedAt = instant(today, "08:00"), timeZoneID = SampleScenarios.timeZone.id, followsDeviceTimeZone = follows, localeID = "en-GB",
        languageCode = "en", hourCycle = HourCycle.h24, tier = Tier.pro, hasTimetable = true,
        days = days.toList().ifEmpty { (0..2).map { school(today.adding(days = it)) } }, followingLesson = following,
    )

    /** The secondary scenario with [count] duplicated timetables, and their ids. */
    fun withCopies(count: Int, database: TabulaDatabase = secondary, name: (Int) -> String = { "Copy ${it + 1}" }): Pair<TabulaDatabase, List<EntityID<Timetable>>> {
        val store = Store(database)
        val ids = SequentialIDGenerator(0xB3B3)
        val source = database.timetables[0].id
        return List(count) {
            val copy = TimetableManagement.duplicateMutation(source, name(it), store.database, ids)!!
            store.apply(copy.mutation)
            copy.timetableID
        }.let { store.database to it }
    }

    /** 12 extra lessons every day with maximal multibyte text, 50 tasks, 6 exams and 3 timetables. */
    fun worstCase(): TabulaDatabase {
        val base = secondary
        val wide = "語".repeat(80)
        val timetable = base.timetables[0]
        val subjectIDs = base.subjects.filter { !it.isDeleted && it.timetableID == timetable.id }.map { it.id }
        val meta = ReminderFixture.meta
        val overrides = (0 until 8).flatMap { offset ->
            (0 until 12).map { slot ->
                val lesson = OneOffLesson(
                    subjectIDs[slot % subjectIDs.size], LessonSlot.Time(LocalTime.of(7 + slot, 5)!!, LocalTime.of(7 + slot, 50)!!), room = "室".repeat(80),
                )
                ScheduleOverride(EntityID(ReminderFixture.uuid(5001 + offset * 12 + slot)), meta, timetable.id, today.adding(days = offset), OverrideChange.AddLesson(lesson))
            }
        }
        val tasks = List(50) {
            val due = if (it < 40) today.adding(days = it % 7) else today.adding(days = -(it - 39))
            base.tasks[0].copy(id = EntityID(ReminderFixture.uuid(7000 + it)), title = "課題".repeat(50) + it, due = TaskDue.Date(due), completedAt = null)
        }
        val exams = List(6) {
            Exam(EntityID(ReminderFixture.uuid(8000 + it)), meta, title = "試験".repeat(50), date = today.adding(days = it + 1), start = time("08:00"), room = "講堂".repeat(50))
        }
        val database = base.copy(
            subjects = base.subjects.map { it.copy(name = wide, shortName = wide) }, overrides = base.overrides + overrides, tasks = base.tasks + tasks,
            exams = exams,
        )
        return withCopies(2, database) { "時間割".repeat(30) + it }.first
    }
}
