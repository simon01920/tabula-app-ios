package sk.simondev.tabula.core.schedule

import java.time.Instant
import kotlin.random.Random
import sk.simondev.tabula.core.Fixture
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.core.theme.ColorValue

/**
 * A small, mutable school used by the schedule tests.
 *
 * Default bell schedule "Normal" (all Mon–Fri except Friday):
 * ```
 * P1 08:00–08:45 · B1 break 08:45–08:55 · P2 08:55–09:40 · B2 break 09:40–10:00 · P3 10:00–10:45
 * P4 10:55–11:40 · L lunch 11:40–12:20 · P5 12:20–13:05 · P6 13:15–14:00
 * ```
 * "Short" (Friday via `perWeekday`, same period IDs, no breaks):
 * `P1 08:00–08:30 · P2 08:40–09:10 · P3 09:20–09:50 · P4 10:00–10:30 · P5 10:40–11:10 · P6 11:20–11:50`.
 */
class ScheduleWorld(
    rotation: RotationScheme = RotationScheme.None, enabledDays: Set<Weekday> = Weekday.workweek, zone: String = "Europe/Bratislava",
    firstWeekday: Weekday = Weekday.monday, freeForm: Boolean = false,
) {
    val ids = SequentialIDGenerator(namespace = 0x2B)
    private val ttID: EntityID<Timetable> = ids.next()
    val normalID: EntityID<BellSchedule> = ids.next()
    val shortID: EntityID<BellSchedule> = ids.next()
    /** Lesson periods 1…6 (index 0 = P1). */
    val p = List(6) { ids.next<Period>() }
    val break1: EntityID<Period> = ids.next()
    val break2: EntityID<Period> = ids.next()
    val lunch: EntityID<Period> = ids.next()
    /** Subject with defaults: room "101", building "A", teacher "Novák", notes "Calculator". */
    val math: EntityID<Subject> = ids.next()
    /** Subject without defaults. */
    val physics: EntityID<Subject> = ids.next()
    /** Subject with default room "201". */
    val english: EntityID<Subject> = ids.next()
    var timetable = Timetable(
        ttID, meta(), "School", enabledDays = enabledDays, rotation = rotation,
        timeStructure = if (freeForm) TimeStructure.FreeForm(90) else TimeStructure.BellSchedule(normalID, mapOf(Weekday.friday to shortID)),
    )
    val context = CalendarContext(Fixture.zone(zone), firstWeekday)
    val subjects = mutableListOf(
        Subject(
            math, meta(), ttID, "Math", "MAT", ColorValue.of("#E53935")!!, defaultRoom = "101", defaultBuilding = "A", defaultTeacher = "Novák",
            notes = "Calculator",
        ),
        Subject(physics, meta(), ttID, "Physics", color = ColorValue.of("#1E88E5")!!),
        Subject(english, meta(), ttID, "English", color = ColorValue.of("#43A047")!!, defaultRoom = "201"),
    )
    val bellSchedules = mutableListOf<BellSchedule>()
    val lessons = mutableListOf<Lesson>()
    val terms = mutableListOf<Term>()
    val breaks = mutableListOf<CalendarBreak>()
    val overrides = mutableListOf<ScheduleOverride>()

    init {
        if (!freeForm) {
            val normal = listOf(
                period(p[0], "08:00", "08:45"), period(break1, "08:45", "08:55", PeriodKind.breakTime), period(p[1], "08:55", "09:40"),
                period(break2, "09:40", "10:00", PeriodKind.breakTime), period(p[2], "10:00", "10:45").copy(label = "3rd"),
                period(p[3], "10:55", "11:40"), period(lunch, "11:40", "12:20", PeriodKind.lunch), period(p[4], "12:20", "13:05"),
                period(p[5], "13:15", "14:00"),
            )
            val short = listOf(
                "08:00" to "08:30", "08:40" to "09:10", "09:20" to "09:50", "10:00" to "10:30", "10:40" to "11:10", "11:20" to "11:50",
            ).mapIndexed { index, (start, end) -> period(p[index], start, end) }
            // Not in order, so tests prove the engine sorts its inputs.
            bellSchedules += BellSchedule(normalID, meta(), ttID, "Normal", normal.drop(4).reversed() + normal.take(4))
            bellSchedules += BellSchedule(shortID, meta(), ttID, "Short", short)
        }
    }

    // Builders

    fun lesson(
        subject: EntityID<Subject>, day: DayKey, slot: LessonSlot, weeks: Set<Int>? = null, validity: LessonValidity = LessonValidity.Always,
        room: String? = null, building: String? = null, teacher: String? = null, lessonType: LessonType? = null, notes: String? = null,
        bringList: List<String> = emptyList(),
    ): EntityID<Lesson> {
        val id: EntityID<Lesson> = ids.next()
        lessons += Lesson(
            id, meta(), timetable.id, subject, LessonOccurrenceRule(day, weeks), slot, validity, room, building, teacher, lessonType, notes,
            bringList,
        )
        return id
    }

    /** A lesson in lesson period [period] (1-based) on [weekday]. */
    fun lesson(
        subject: EntityID<Subject>, weekday: Weekday, period: Int, span: Int = 1, weeks: Set<Int>? = null,
        validity: LessonValidity = LessonValidity.Always, room: String? = null, teacher: String? = null, bringList: List<String> = emptyList(),
    ): EntityID<Lesson> = lesson(
        subject, DayKey.Weekday(weekday), LessonSlot.Period(p[period - 1], span), weeks, validity, room, teacher = teacher, bringList = bringList,
    )

    fun override(date: String, change: OverrideChange, updatedAt: Long = baseMillis): EntityID<ScheduleOverride> {
        val id: EntityID<ScheduleOverride> = ids.next()
        overrides += ScheduleOverride(id, meta(updatedAt), timetable.id, Fixture.date(date), change)
        return id
    }

    fun holiday(start: String, end: String, ownTimetable: Boolean = false, kind: BreakKind = BreakKind.holiday): EntityID<CalendarBreak> {
        val id: EntityID<CalendarBreak> = ids.next()
        breaks += CalendarBreak(
            id, meta(), if (ownTimetable) timetable.id else null, "Break", LocalDateRange(Fixture.date(start), Fixture.date(end)), kind,
        )
        return id
    }

    fun term(start: String, end: String): EntityID<Term> {
        val id: EntityID<Term> = ids.next()
        terms += Term(id, meta(), timetable.id, "Term", LocalDateRange(Fixture.date(start), Fixture.date(end)))
        return id
    }

    fun bellSchedule(periods: List<Period>): EntityID<BellSchedule> {
        val id: EntityID<BellSchedule> = ids.next()
        bellSchedules += BellSchedule(id, meta(), timetable.id, "Variant", periods)
        return id
    }

    fun period(id: EntityID<Period>, start: String, end: String, kind: PeriodKind = PeriodKind.lesson) =
        Period(id, null, Fixture.time(start), Fixture.time(end), kind)

    val resolver: ScheduleResolver get() = resolver(context)

    fun resolver(context: CalendarContext) =
        ScheduleResolver(timetable, subjects, bellSchedules, lessons, terms, breaks, overrides, context)

    // Date helpers

    fun day(date: String, options: ResolutionOptions = ResolutionOptions.actual): DaySchedule = resolver.day(Fixture.date(date), options)

    fun resolution(date: String, options: ResolutionOptions = ResolutionOptions.actual): DayResolution =
        resolver.resolution(Fixture.date(date), options)

    /** The instant of wall-clock [date] [time] in this world's context. */
    fun instant(date: String, time: String, seconds: Long = 0): Instant =
        context.date(Fixture.date(date), Fixture.time(time)).plusSeconds(seconds)

    companion object {
        const val baseMillis = 1_759_744_800_000

        fun meta(updatedAt: Long = baseMillis) =
            EntityMeta(createdAt = HLCTimestamp(baseMillis, 0u, 0xC0FFEEu), updatedAt = HLCTimestamp(updatedAt, 0u, 0xC0FFEEu))
    }
}

val DaySchedule.scheduleTimes: List<String> get() = entries.map { "${it.startTime}-${it.endTime}" }
fun DaySchedule.entry(lessonID: EntityID<Lesson>): ResolvedLesson? = entries.firstOrNull { it.source == ResolvedLesson.Source.Lesson(lessonID) }
fun DaySchedule.entryOneOff(overrideID: EntityID<ScheduleOverride>): ResolvedLesson? =
    entries.firstOrNull { it.source == ResolvedLesson.Source.OneOff(overrideID) }

/** Brute-force oracles for the property tests. */
object ScheduleOracle {
    /** Day-by-day count of the dates in `from…through` that advance a day cycle. */
    fun countedDays(cycle: DayCycle, breaks: List<LocalDateRange>, from: LocalDate, through: LocalDate): Int =
        LocalDateRange(from, through).days.count { advances(cycle, breaks, it) }

    fun advances(cycle: DayCycle, breaks: List<LocalDateRange>, date: LocalDate): Boolean =
        date.weekday in cycle.schoolDays && !(cycle.skipsBreaks && breaks.any { date in it })

    fun randomWeekdays(rng: Random): Set<Weekday> =
        Weekday.entries.filter { rng.nextInt(10) < 6 }.toSet().ifEmpty { setOf(Weekday.entries.random(rng)) }

    fun randomDate(rng: Random, from: LocalDate, days: Int): LocalDate = from.adding(days = rng.nextInt(days))

    fun randomBreaks(rng: Random, count: Int, from: LocalDate, days: Int): List<LocalDateRange> = List(count) {
        val first = randomDate(rng, from, days)
        LocalDateRange(first, first.adding(days = rng.nextInt(21)))
    }
}
