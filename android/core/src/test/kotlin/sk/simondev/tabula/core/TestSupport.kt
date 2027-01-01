package sk.simondev.tabula.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

// Shared test helpers, the port of Tests/…/Support/TestSupport.swift.

/** `#expect(a == b)`. */
infix fun <T> T.shouldBe(expected: T) = assertEquals(expected, this)

/** `#expect(condition, "message")`. */
fun expect(condition: Boolean, message: Any? = null) = assertTrue(condition) { "$message" }

/** `#expect(throws: E.self) { … }`; returns the error. */
inline fun <reified E : Throwable> expectThrows(message: Any? = null, crossinline body: () -> Unit): E =
    assertThrows(E::class.java, { body() }) { "$message" }

/** The list with the element at [index] replaced (Swift `list[index].x = y`). */
fun <T> List<T>.with(index: Int, change: T.() -> T): List<T> = mapIndexed { i, item -> if (i == index) item.change() else item }

/** The list with the first element matching [predicate] replaced. */
fun <T> List<T>.withFirst(predicate: (T) -> Boolean, change: T.() -> T): List<T> =
    indexOfFirst(predicate).let { check(it >= 0) { "fixture changed" }; with(it, change) }

/** Deterministic SplitMix64 random number generator for property-style tests. */
class TestRNG(seed: Long) : Random() {
    private var state = seed

    fun next(): Long {
        state += -0x61c8864680b583ebL
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    override fun nextBits(bitCount: Int): Int = if (bitCount == 0) 0 else (next() ushr (64 - bitCount)).toInt()
    override fun nextLong(): Long = next()
}

/** A minimal monotonic HLC-style clock for tests. */
class TestClock(private val node: ULong = 0xC0FFEEu) : TimestampClock {
    var last = HLCTimestamp.zero
        private set

    override fun tick(now: Instant): HLCTimestamp {
        val physical = maxOf(TabulaJSON.milliseconds(now), last.physicalMillis)
        last = HLCTimestamp(physical, if (physical == last.physicalMillis) last.logical + 1u else 0u, node)
        return last
    }

    /** Like `HybridLogicalClock.receive` after a merge: later ticks sort after [remote]. */
    fun receive(remote: HLCTimestamp) { if (remote > last) last = HLCTimestamp(remote.physicalMillis, remote.logical, node) }

    fun copy() = TestClock(node).also { it.last = last }
}

/** Collects a bounded number of property-test failures; call [verify] at the end (Swift `#expect(budget.count == 0)`). */
class FailureBudget(private val limit: Int = 5) {
    private val messages = ArrayList<String>()
    var count = 0
        private set

    fun record(message: String) {
        count += 1
        if (count <= limit) messages += message
    }

    fun verify() {
        if (count > 0) fail<Unit>("$count failures:\n${messages.joinToString("\n")}")
    }
}

/** Repository files (docs, catalogs, golden data). */
object RepositoryFile {
    fun file(relativePath: String) = File(System.getProperty("tabula.repo"), relativePath)
    fun text(relativePath: String): String = file(relativePath).readText()
}

/** Literal helpers and fixtures. */
object Fixture {
    fun date(string: String): LocalDate = LocalDate.parse(string) ?: error("bad date literal $string")
    fun time(string: String): LocalTime = LocalTime.parse(string) ?: error("bad time literal $string")

    /** The UTC instant of a wall-clock [date] [time] (+ [seconds]), computed with pure arithmetic. */
    fun utc(date: String, time: String, seconds: Long = 0): Instant =
        Instant.ofEpochSecond(date(date).daysSinceEpoch * 86_400L + time(time).minuteOfDay * 60L + seconds)

    fun zone(identifier: String): ZoneId = timeZone(identifier) ?: error("missing time zone $identifier")

    /** Fixed "now" used across tests: 2026-10-06T10:00:00Z. */
    val now: Instant = utc("2026-10-06", "10:00")

    /** Compact canonical JSON of [value]. */
    fun json(value: Any): String = TabulaJSON.encodeToString(jsonOf(value))
    fun <T> decode(type: JSONDecodable<T>, json: String): T = TabulaJSON.decode(type, json.toByteArray())
    /** Encode → decode with the canonical coders. */
    fun <T : JSONEncodable> roundTrip(type: JSONDecodable<T>, value: T): T = TabulaJSON.decode(type, TabulaJSON.encode(value))

    fun meta(millis: Long = 1_759_744_800_000, logical: UInt = 0u): EntityMeta =
        EntityMeta.created(at = HLCTimestamp(millis, logical, 0xC0FFEEu))

    /** A database that uses every entity type and every union case at least once, and passes `validate()` without errors. */
    fun fullDatabase(): TabulaDatabase {
        val ids = SequentialIDGenerator(namespace = 0xF1)
        val tt: EntityID<Timetable> = ids.next()
        val tt2: EntityID<Timetable> = ids.next()
        val normal: EntityID<BellSchedule> = ids.next()
        val short: EntityID<BellSchedule> = ids.next()
        val p1: EntityID<Period> = ids.next()
        val p2: EntityID<Period> = ids.next()
        val p3: EntityID<Period> = ids.next()
        val pBreak: EntityID<Period> = ids.next()
        val math: EntityID<Subject> = ids.next()
        val physics: EntityID<Subject> = ids.next()
        val lecture: EntityID<Subject> = ids.next()
        val winter: EntityID<Term> = ids.next()
        val l = List(6) { ids.next<Lesson>() }

        val settings = AppSettings(
            meta = meta(), profile = UserProfile.secondary, onboardingCompletedAt = now, activeTimetableID = tt,
            weekStartOverride = Weekday.monday, hourCycle = HourCycle.h24, timeZoneMode = TimeZoneMode.Fixed("Europe/Bratislava"),
            appearance = Appearance.dark, palettePackID = PalettePackID.ocean, globalQuietHours = QuietHours(time("22:00"), time("06:30")),
            timeSensitivePolicy = TimeSensitivePolicy(isEnabled = true, maxLeadMinutes = 45),
            alarmPolicy = AlarmPolicy(isEnabled = true, allowsPresetRules = false), syncEnabled = true,
        )
        val school = Timetable(
            id = tt, meta = meta(), name = "Škola", emoji = "🏫",
            rotation = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0), listOf("A", "B"))),
            timeStructure = TimeStructure.BellSchedule(normal, mapOf(Weekday.friday to short)),
            fieldVisibility = FieldVisibility(setOf(LessonField.room, LessonField.teacher, LessonField.notes)),
            density = Density.compact, palettePackID = PalettePackID.classic, sortIndex = 0,
        )
        val twoDays = setOf(Weekday.monday, Weekday.wednesday)
        val college = Timetable(
            id = tt2, meta = meta(), name = "College", enabledDays = twoDays,
            rotation = RotationScheme.DayCycle(DayCycle(2, date("2026-09-01"), 1, twoDays, true, listOf("A", "B"))),
            timeStructure = TimeStructure.FreeForm(90), fieldVisibility = FieldVisibility.all,
            defaultView = TimetableViewKind.timeBlocks, density = Density.comfortable, sortIndex = 1,
        )
        val bells = listOf(
            BellSchedule(
                normal, meta(), tt, "Normal",
                listOf(
                    Period(p1, "1", time("08:00"), time("08:45")),
                    Period(pBreak, null, time("08:45"), time("08:55"), PeriodKind.breakTime),
                    Period(p2, null, time("08:55"), time("09:40")),
                    Period(p3, null, time("10:00"), time("10:45")),
                ),
            ),
            BellSchedule(
                short, meta(), tt, "Short Friday",
                listOf(
                    Period(p1, null, time("08:00"), time("08:30")),
                    Period(p2, null, time("08:40"), time("09:10")),
                    Period(p3, null, time("09:20"), time("09:50")),
                ),
            ),
        )
        val subjects = listOf(
            Subject(
                math, meta(), tt, "Matematika", "MAT", ColorValue.of("#E53935")!!, TextValue.Key("palette.classic.color.red"),
                SubjectSymbol.Emoji("➗"), "101", "A", "Novák", "Calculator", 1,
            ),
            Subject(
                physics, meta(), tt, "Fyzika", color = ColorValue.of("#1E88E580")!!, colorName = TextValue.Literal("Blue-ish"),
                symbol = SubjectSymbol.SystemImage("atom"), sortIndex = 0,
            ),
            Subject(lecture, meta(), tt2, "Algebra", color = ColorValue.black),
        )
        val winterTerm = Term(winter, meta(), tt, "Winter", LocalDateRange(date("2026-09-01"), date("2027-01-31")))
        val lessons = Weekday.workweek.sorted().map { day ->
            Lesson(
                id = l[day.ordinal], meta = meta(), timetableID = tt, subjectID = if (day == Weekday.monday) physics else math,
                occurrence = LessonOccurrenceRule(DayKey.Weekday(day), if (day == Weekday.tuesday) setOf(2, 1) else null),
                slot = if (day == Weekday.wednesday) LessonSlot.Time(time("12:00"), time("12:45"))
                else LessonSlot.Period(p1, if (day == Weekday.thursday) 2 else 1),
                validity = when (day) {
                    Weekday.monday -> LessonValidity.Terms(setOf(winter))
                    Weekday.friday -> LessonValidity.Range(LocalDateRange(date("2026-09-01"), date("2027-06-30")))
                    else -> LessonValidity.Always
                },
                room = if (day == Weekday.monday) "Lab 2" else null, teacher = if (day == Weekday.tuesday) "Kováč" else null,
                lessonType = if (day == Weekday.monday) LessonType.lab else null,
                bringList = if (day == Weekday.monday) listOf("Goggles", "Notebook") else emptyList(),
            )
        } + listOf(
            Lesson(
                l[5], meta(), tt2, lecture, LessonOccurrenceRule(DayKey.CycleDay(1)), LessonSlot.Time(time("09:00"), time("10:30")),
                lessonType = LessonType.lecture,
            ),
            Lesson(
                ids.next(), meta(), tt2, lecture, LessonOccurrenceRule(DayKey.CycleDay(2)), LessonSlot.Time(time("11:00"), time("12:30")),
                lessonType = LessonType.seminar,
            ),
        )
        val breaks = listOf(
            CalendarBreak(ids.next(), meta(), null, "Christmas", LocalDateRange(date("2026-12-23"), date("2027-01-07")), BreakKind.vacation),
            CalendarBreak(ids.next(), meta(), tt, "Exams", LocalDateRange(date("2027-01-15")), BreakKind.examPeriod),
        )
        fun change(timetable: EntityID<Timetable>, day: String, change: OverrideChange) =
            ScheduleOverride(ids.next(), meta(), timetable, date(day), change)
        val overrides = listOf(
            change(tt, "2026-10-12", OverrideChange.CancelLesson(l[0])),
            change(tt, "2026-10-13", OverrideChange.ModifyLesson(l[1], LessonPatch(room = "204", teacher = "", bringList = emptyList()))),
            change(tt, "2026-10-14", OverrideChange.AddLesson(OneOffLesson(physics, LessonSlot.Period(p3, 1), room = "Aula"))),
            change(tt, "2026-10-15", OverrideChange.CancelDay("Sports day")),
            change(tt, "2026-10-16", OverrideChange.CancelDay(null)),
            change(tt, "2026-10-19", OverrideChange.UseBellSchedule(short)),
            change(tt, "2026-10-21", OverrideChange.FollowDay(DayKey.Weekday(Weekday.friday), 2)),
            change(tt2, "2026-10-22", OverrideChange.FollowDay(DayKey.CycleDay(2), null)),
        )
        val task = TaskItem(
            id = ids.next(), meta = meta(), title = "Úloha 3", subjectID = math, timetableID = tt,
            due = TaskDue.DateTime(date("2026-10-08"), time("08:00")), linkedLesson = LessonLink(l[2], date("2026-10-07")),
            priority = TaskPriority.high, notes = "p. 42",
            repeatRule = RepeatRule(RepeatFrequency.weekly, 1, setOf(Weekday.wednesday, Weekday.monday), date("2027-01-31")),
            subtasks = listOf(
                Subtask(ids.next(), meta(), "Read", now, 1),
                Subtask(ids.next(), meta(), "Write", null, 0),
            ),
            attachments = listOf(
                AttachmentRef(
                    ids.next(), meta(), AttachmentKind.photo, "Board", "board.jpg", contentType = "public.jpeg", byteCount = 1_234_567, sortIndex = 0,
                ),
                AttachmentRef(ids.next(), meta(), AttachmentKind.link, url = "https://example.com/a?b=c", sortIndex = 1),
            ),
            reminderOverride = ReminderOverride(
                true, listOf(ReminderOffset.MinutesBefore(30)), DeliveryTier.timeSensitive, FollowUpOverride.Custom(FollowUp.AfterMinutes(60)),
            ),
        )
        val todo = TaskItem(
            id = ids.next(), meta = meta(), title = "Buy pens", kind = TaskKind.todo, due = TaskDue.Date(date("2026-10-09")),
            priority = TaskPriority.low, completedAt = Instant.ofEpochMilli(1_759_750_000_123),
            reminderOverride = ReminderOverride(isEnabled = false, followUp = FollowUpOverride.None),
        )
        val exams = listOf(
            Exam(
                ids.next(), meta(), tt, math, "Písomka", ExamKind.test, date("2026-10-20"), time("08:00"), time("08:45"), "101", "A",
                listOf("Fractions", "Equations"), "No calculator", ReminderOverride(),
            ),
            Exam(ids.next(), meta(), title = "Driving theory", kind = ExamKind.oral, date = date("2026-11-02")),
        )
        val rules = listOf(
            ReminderRule(
                ids.next(), meta(), ReminderTarget.homework,
                listOf(ReminderOffset.DaysBefore(1, time("17:00")), ReminderOffset.DaysBefore(0, time("07:00"))),
                FollowUp.NextMorning(time("07:00")), origin = RuleOrigin.preset,
            ),
            ReminderRule(
                ids.next(), meta(), ReminderTarget.exam, listOf(ReminderOffset.DaysBefore(1, time("19:00"))), FollowUp.AfterMinutes(120),
                DeliveryTier.alarm, QuietHours(time("21:00"), time("07:00")),
            ),
            ReminderRule(
                ids.next(), meta(), ReminderTarget.lesson, listOf(ReminderOffset.MinutesBefore(5)), tier = DeliveryTier.timeSensitive,
                isEnabled = false, origin = RuleOrigin.preset,
            ),
        )
        return TabulaDatabase(
            settings = settings, timetables = listOf(school, college), subjects = subjects, bellSchedules = bells, lessons = lessons,
            terms = listOf(winterTerm), breaks = breaks, overrides = overrides, tasks = listOf(task, todo), exams = exams, reminderRules = rules,
        )
    }
}
