package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.OnboardingAnswers
import sk.simondev.tabula.core.presets.OnboardingBuilder
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schedule.withCredits
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.study.StudySession
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.theme.PalettePack
import sk.simondev.tabula.logic.launch.SeedKind
import java.time.Instant
import java.time.ZoneId

/** One sample data set plus the environment it is meant to be viewed in. */
data class SampleScenario(
    val kind: SeedKind,
    /** Null for `empty` (first launch → onboarding). */
    val database: TabulaDatabase?,
    /** Time zone the scenario's wall-clock times are written for. */
    val timeZone: ZoneId,
    /** The fixed "now" used when no `-TabulaNow` is given. */
    val referenceNow: Instant,
    /** The local date of [referenceNow]. */
    val today: LocalDate,
    /** First weekday assumed for the scenario's locale. */
    val localeFirstWeekday: Weekday,
)

/**
 * Deterministic sample data for `-TabulaSeed`. Every ID comes from a `SequentialIDGenerator` with a per-scenario namespace and every
 * timestamp from a clock fed with fixed instants, so the databases are byte-identical to the iOS ones (tested): **the order of ID and
 * clock calls is part of the data**. Names, rooms and teachers are user data (what a user would type), not UI strings.
 *
 * Reference instant of the Slovak scenarios: Tuesday 2026-10-13 10:20 Europe/Bratislava, a school day mid-morning, so Today shows a
 * lesson in progress and a next lesson.
 */
object SampleScenarios {
    const val timeZoneIdentifier = "Europe/Bratislava"
    val timeZone: ZoneId = ZoneId.of(timeZoneIdentifier)

    /** Context used to turn the scenarios' fixed wall-clock instants into `Instant`s. */
    internal val bootstrapContext = CalendarContext(timeZone, Weekday.monday)

    internal fun d(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)!!
    internal fun t(hour: Int, minute: Int = 0): LocalTime = LocalTime.of(hour, minute)!!

    /** The shared "today" of the Slovak scenarios. */
    val today: LocalDate = d(2026, 10, 13)

    /** Tue 2026-10-13 10:20 in [timeZone]. */
    val referenceNow: Instant = bootstrapContext.date(today, t(10, 20))

    /**
     * Fixed clocks of the Today state routes (`today.before-school`, …): one hero moment each in the secondary scenario. Tue 7:20,
     * Tue 8:53 (between Math and Chemistry), Tue 16:00, Thu 2026-10-29 9:00 (autumn holidays).
     */
    object TodayMomentClocks {
        val beforeSchool = bootstrapContext.date(today, t(7, 20))
        val breakTime = bootstrapContext.date(today, t(8, 53))
        val afterSchool = bootstrapContext.date(today, t(16))
        val holiday = bootstrapContext.date(d(2026, 10, 29), t(9))
    }

    /** Builds the scenario for [kind]. */
    fun make(kind: SeedKind): SampleScenario {
        val database = when (kind) {
            SeedKind.empty -> null
            SeedKind.blank -> blank()
            SeedKind.elementary -> elementary()
            SeedKind.secondary -> secondary().database
            SeedKind.university -> university()
            SeedKind.preview, SeedKind.previewBlank -> return SampleScenario(
                kind, preview(blank = kind == SeedKind.previewBlank), previewTimeZone, previewReferenceNow, previewToday, Weekday.monday,
            )
        }
        return SampleScenario(kind, database, timeZone, referenceNow, today, Weekday.monday)
    }

    /** Onboarding finished (secondary profile, defaults), nothing entered: the "start blank" outcome. */
    fun blank(): TabulaDatabase {
        val answers = OnboardingAnswers(profile = UserProfile.secondary, timetableName = "Škola", bellScheduleName = "Zvonenie")
        return OnboardingBuilder.makeInitialDatabase(
            answers, SequentialIDGenerator(0x7AB0_B1A0), HybridLogicalClock(0xB1A0uL), bootstrapContext.date(d(2026, 9, 1), t(18)),
        )
    }
}

/** One subject of a scenario. */
data class SubjectSeed(
    val short: String, val name: String, val emoji: String, val teacher: String, val room: String? = null, val building: String? = null,
    val credits: SubjectCredits? = null,
)

/** Collects a scenario's entities; every `new…` call draws its ID first and its timestamp second, like the Swift code. */
internal class ScenarioBuilder(namespace: Long, node: ULong, answers: OnboardingAnswers, private val onboardingInstant: Instant, private val editInstant: Instant) {
    val ids = SequentialIDGenerator(namespace)
    private val clock = HybridLogicalClock(node)
    val onboarded: TabulaDatabase = OnboardingBuilder.makeInitialDatabase(answers, ids, clock, onboardingInstant)
    val timetable: Timetable = onboarded.timetables[0]
    val bellSchedules = onboarded.bellSchedules.toMutableList()
    private val subjects = LinkedHashMap<String, Subject>()
    private val lessons = mutableListOf<Lesson>()
    val overrides = mutableListOf<ScheduleOverride>()
    val breaks = mutableListOf<CalendarBreak>()
    val tasks = mutableListOf<TaskItem>()
    val exams = mutableListOf<Exam>()
    val absences = mutableListOf<Absence>()
    val grades = mutableListOf<Grade>()

    fun onboardingMeta() = EntityMeta.created(at = clock.tick(onboardingInstant))
    fun meta() = EntityMeta.created(at = clock.tick(editInstant))

    fun subject(short: String): EntityID<Subject> = subjects.getValue(short).id

    /** Adds the subjects with the colours of the Classic pack, every [colourStep]th. */
    fun addSubjects(seeds: List<SubjectSeed>, colourStep: Int = 1) = seeds.forEachIndexed { index, seed ->
        val colour = PalettePack.classic.colors[index * colourStep % PalettePack.classic.colors.size]
        subjects[seed.short] = Subject(
            id = ids.next(), meta = onboardingMeta(), timetableID = timetable.id, name = seed.name, shortName = seed.short,
            color = colour.value, colorName = TextValue.Key(colour.nameKey), symbol = SubjectSymbol.Emoji(seed.emoji),
            defaultRoom = seed.room, defaultBuilding = seed.building, defaultTeacher = seed.teacher,
        ).withCredits(seed.credits)
    }

    fun lesson(
        weekday: Weekday, short: String, slot: LessonSlot, weeks: Set<Int>? = null, room: String? = null, teacher: String? = null,
        type: LessonType? = null, notes: String? = null, bring: List<String> = emptyList(),
    ): Lesson = Lesson(
        id = ids.next(), meta = onboardingMeta(), timetableID = timetable.id, subjectID = subject(short),
        occurrence = LessonOccurrenceRule(DayKey.Weekday(weekday), weeks), slot = slot, room = room, teacher = teacher, lessonType = type,
        notes = notes, bringList = bring,
    ).also(lessons::add)

    fun override(date: LocalDate, change: OverrideChange) {
        overrides += ScheduleOverride(ids.next(), meta(), timetable.id, date, change)
    }

    fun task(
        title: String, short: String, due: TaskDue, kind: TaskKind = TaskKind.homework, priority: TaskPriority = TaskPriority.normal,
        linkedLesson: LessonLink? = null, completedAt: Instant? = null, reminderOverride: ReminderOverride? = null,
    ) {
        tasks += TaskItem(
            id = ids.next(), meta = meta(), title = title, kind = kind, subjectID = subject(short), timetableID = timetable.id, due = due,
            linkedLesson = linkedLesson, priority = priority, completedAt = completedAt, reminderOverride = reminderOverride,
        )
    }

    fun exam(
        title: String, short: String, kind: ExamKind, date: LocalDate, start: LocalTime? = null, end: LocalTime? = null, room: String? = null,
        building: String? = null, topics: List<String> = emptyList(), reminderOverride: ReminderOverride? = null,
    ) {
        exams += Exam(
            id = ids.next(), meta = meta(), timetableID = timetable.id, subjectID = subject(short), title = title, kind = kind, date = date,
            start = start, end = end, room = room, building = building, topics = topics, reminderOverride = reminderOverride,
        )
    }

    /** A revision session for [exam]. */
    fun session(exam: Exam, date: LocalDate, start: LocalTime, minutes: Int, topic: String, completedAt: Instant? = null) {
        tasks += StudySession(date, start, start.adding(minutes)!!, topic).task(ids.next(), meta(), exam).copy(completedAt = completedAt)
    }

    fun grade(short: String, title: String, hundredths: Int, weight: Int, date: LocalDate) {
        grades += Grade(ids.next(), meta(), timetable.id, subject(short), title, hundredths, weight * 100, date)
    }

    val database: TabulaDatabase
        get() = onboarded.copy(
            subjects = subjects.values.toList(), bellSchedules = bellSchedules.toList(), lessons = lessons.toList(), breaks = breaks.toList(),
            overrides = overrides.toList(), tasks = tasks.toList(), exams = exams.toList(), absences = absences.toList(),
            grades = grades.toList(),
        )
}

internal fun term(name: String, start: LocalDate, end: LocalDate) = OnboardingAnswers.TermAnswer(name, LocalDateRange(start, end))
