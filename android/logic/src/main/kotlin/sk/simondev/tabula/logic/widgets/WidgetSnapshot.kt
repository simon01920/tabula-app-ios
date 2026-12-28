package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.reminders.uuidDecoder
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The compact, versioned data the app hands to its widgets and to the watch. The app writes it after every data change, on day / time-zone /
 * locale changes and when it comes to the front; widgets only read it, never open the database and never run the schedule engine. It must stay
 * small ([WidgetSnapshotBuilder.maxEncodedBytes]).
 *
 * Contents: the active timetable's days from today through the next school day after tomorrow (every day in between, so holidays and free days
 * are known), the first lesson after that range, open tasks due within 7 days plus the overdue count, the next exams, the entitlement tier and
 * the presentation preferences (locale, language, 12/24 h).
 *
 * Wall-clock values only: lessons carry their date and time, never instants. Instants are derived when the timeline is planned
 * ([WidgetTimelinePlanner]) in the zone that applies *then*: the device zone for "follow device" timetables (so a zone change made after the
 * snapshot was written still shows 08:00 lessons at 08:00 local time) or the timetable's fixed zone.
 *
 * The JSON has short keys (size). A snapshot from a newer app version is ignored (the widget shows "Open Tabula" until the app writes again):
 * phone and watch update independently. New keys must be optional.
 */
data class WidgetSnapshot(
    val version: Int = currentVersion,
    /** When the app built it (diagnostics, and the covered range without a timetable). */
    val generatedAt: Instant,
    /** The zone the wall-clock times are interpreted in when the snapshot was built. */
    val timeZoneID: String,
    /** True for "follow device" timetables: the planner uses the device zone at planning time instead. */
    val followsDeviceTimeZone: Boolean,
    /** The app's locale as a language tag (formatting of times and dates). */
    val localeID: String,
    /** The app's UI language, so widget texts match the app. */
    val languageCode: String?,
    val hourCycle: HourCycle,
    /** Entitlement tier (Pro gate of widget families). */
    val tier: Tier,
    /** False before onboarding finished / without a live timetable: the widgets ask the user to open the app. */
    val hasTimetable: Boolean = false,
    /** Contiguous days, ascending, starting with the app's "today" when it was built. Empty without a timetable. */
    val days: List<Day> = emptyList(),
    /** The first lesson after the last covered day (within 31 days), if any. */
    val followingLesson: Lesson? = null,
    /** Open tasks due within [WidgetSnapshotBuilder.taskHorizonDays] (overdue ones excluded), by due date. */
    val tasks: List<DueTask> = emptyList(),
    /** Open tasks whose due date / time has passed (all of them, also those not listed in [overdueItems]). */
    val overdueTaskCount: Int = 0,
    /** The first exam that has not ended yet at build time, if any (always the first of [exams]). */
    val nextExam: UpcomingExam? = null,
    /** The most overdue open tasks, oldest due date first; null when there are none. */
    val overdueItems: List<DueTask>? = null,
    /** The next upcoming exams: the exam widget moves to the next one when one ends, and over midnight, without the app. */
    val exams: List<UpcomingExam>? = null,
    /** The number of open tasks (the Tasks tab's Today + Upcoming + Overdue, undated ones included), for the Homework count. */
    val openTaskCount: Int? = null,
    /**
     * Every live timetable in display order (the widgets' timetable choice): the active one with its name only (its days are [days]), the others
     * with their own days while the encoded snapshot stays within the size budget. Null with a single timetable.
     */
    val timetables: List<TimetableSection>? = null,
) : JSONEncodable {
    /** The listed overdue tasks. */
    val overdueTasks: List<DueTask> get() = overdueItems.orEmpty()
    /** The exams the exam widget walks through. */
    val upcomingExams: List<UpcomingExam> get() = exams ?: listOfNotNull(nextExam)
    val firstDay: LocalDate? get() = days.firstOrNull()?.date
    val lastDay: LocalDate? get() = days.lastOrNull()?.date

    /** The covered day [date], if any. */
    fun day(date: LocalDate): Day? = days.firstOrNull { it.date == date }

    /** The zone to plan in: the device zone for "follow device", else the stored zone (device zone if unknown). */
    fun effectiveTimeZone(device: ZoneId): ZoneId = if (followsDeviceTimeZone) device else timeZone(timeZoneID) ?: device

    /** The same snapshot with [generatedAt] cleared, for "did anything change?" comparisons. */
    val contentOnly: WidgetSnapshot get() = copy(generatedAt = Instant.EPOCH)

    /** One calendar day of a timetable. */
    data class Day(
        val date: LocalDate,
        val kind: Kind,
        /** The break's user name (`holiday`) or the cancel note (`cancelled`); null when blank. */
        val note: String? = null,
        /** Lessons in start order, cancelled ones included (flagged by status). */
        val lessons: List<Lesson> = emptyList(),
    ) : JSONEncodable {
        /** Why a day has no lessons (or that it is a normal school day). */
        enum class Kind {
            /** A school day (lessons may still be empty). */
            school,
            /** Not a school day (weekend, disabled weekday, outside the timetable's validity). */
            free,
            /** A calendar break (holidays) covers it. */
            holiday,
            /** The whole day was cancelled. */
            cancelled,
        }

        override fun toJSON() = jsonObject("d" to date, "k" to kind, "n" to note, "l" to lessons.ifEmpty { null })

        companion object : JSONDecodable<Day> {
            override fun fromJSON(json: JSONValue) = Day(
                json.need("d", LocalDate), json.need("k", Decode.enumeration<Kind>()), json.opt("n", Decode.string),
                json.opt("l", Decode.list(Lesson)).orEmpty(),
            )
        }
    }

    /** One lesson occurrence, already resolved (subject patches, rooms, overrides applied). */
    data class Lesson(
        /** `OccurrenceID.rawValue` (stable; deep links use it). */
        val id: String,
        val subject: SubjectSummary,
        val date: LocalDate,
        val startTime: LocalTime,
        val endTime: LocalTime,
        /** Room, only when the timetable shows rooms and it is not blank. */
        val room: String? = null,
        val status: ResolvedLesson.Status = ResolvedLesson.Status.scheduled,
        /** What changed (modified lessons); null when nothing. */
        val reasons: List<ModificationReason>? = null,
    ) : JSONEncodable {
        /** True unless cancelled. */
        val takesPlace: Boolean get() = status != ResolvedLesson.Status.cancelled

        /** Start instant in [context] (its DST policy). */
        fun start(context: CalendarContext): Instant = context.date(date, startTime)
        /** End instant in [context]; never before the start. */
        fun end(context: CalendarContext): Instant = maxOf(start(context), context.date(date, endTime))

        override fun toJSON() = jsonObject(
            "id" to id, "s" to subject, "d" to date, "st" to startTime, "et" to endTime, "r" to room, "x" to status, "why" to reasons,
        )

        companion object : JSONDecodable<Lesson> {
            override fun fromJSON(json: JSONValue) = Lesson(
                json.need("id", Decode.string), json.need("s", SubjectSummary), json.need("d", LocalDate), json.need("st", LocalTime),
                json.need("et", LocalTime), json.opt("r", Decode.string), json.need("x", Decode.enumeration<ResolvedLesson.Status>()),
                json.opt("why", Decode.list(Decode.enumeration<ModificationReason>())),
            )
        }
    }

    /** An open task. */
    data class DueTask(
        val id: UUID,
        /** User text, shortened to [WidgetSnapshotBuilder.maxTextLength]. */
        val title: String,
        val subject: SubjectSummary? = null,
        val dueDate: LocalDate,
        val dueTime: LocalTime? = null,
        /** Start of a revision session that ends at [dueTime] (absent for other tasks and in older snapshots). */
        val startTime: LocalTime? = null,
        val priority: TaskPriority = TaskPriority.normal,
    ) : JSONEncodable {
        override fun toJSON() =
            jsonObject("id" to id.uuidString, "t" to title, "s" to subject, "d" to dueDate, "tm" to dueTime, "st" to startTime, "p" to priority)

        companion object : JSONDecodable<DueTask> {
            override fun fromJSON(json: JSONValue) = DueTask(
                json.need("id", uuidDecoder), json.need("t", Decode.string), json.opt("s", SubjectSummary), json.need("d", LocalDate),
                json.opt("tm", LocalTime), json.opt("st", LocalTime), json.need("p", Decode.enumeration<TaskPriority>()),
            )
        }
    }

    /** An exam. */
    data class UpcomingExam(
        val id: UUID,
        /** User text, shortened. */
        val title: String,
        val subject: SubjectSummary? = null,
        val date: LocalDate,
        val start: LocalTime? = null,
        val end: LocalTime? = null,
        /** Room (field rule applied), if any. */
        val room: String? = null,
    ) : JSONEncodable {
        override fun toJSON() =
            jsonObject("id" to id.uuidString, "t" to title, "s" to subject, "d" to date, "st" to start, "et" to end, "r" to room)

        companion object : JSONDecodable<UpcomingExam> {
            override fun fromJSON(json: JSONValue) = UpcomingExam(
                json.need("id", uuidDecoder), json.need("t", Decode.string), json.opt("s", SubjectSummary), json.need("d", LocalDate),
                json.opt("st", LocalTime), json.opt("et", LocalTime), json.opt("r", Decode.string),
            )
        }
    }

    override fun toJSON() = jsonObject(
        "v" to version, "at" to generatedAt, "tz" to timeZoneID, "ftz" to followsDeviceTimeZone, "loc" to localeID, "lang" to languageCode,
        "hc" to hourCycle, "tier" to tier, "tt" to hasTimetable, "days" to days, "after" to followingLesson, "tasks" to tasks,
        "overdue" to overdueTaskCount, "exam" to nextExam, "od" to overdueItems, "exs" to exams, "open" to openTaskCount, "tts" to timetables,
    )

    companion object : JSONDecodable<WidgetSnapshot> {
        /** Format version written by this app version. */
        const val currentVersion = 1

        override fun fromJSON(json: JSONValue) = WidgetSnapshot(
            json.need("v", Decode.int), json.need("at", Decode.instant), json.need("tz", Decode.string), json.need("ftz", Decode.bool),
            json.need("loc", Decode.string), json.opt("lang", Decode.string), json.need("hc", HourCycle),
            json.need("tier", Decode.enumeration<Tier>()), json.need("tt", Decode.bool), json.need("days", Decode.list(Day)),
            json.opt("after", Lesson), json.need("tasks", Decode.list(DueTask)), json.need("overdue", Decode.int), json.opt("exam", UpcomingExam),
            json.opt("od", Decode.list(DueTask)), json.opt("exs", Decode.list(UpcomingExam)), json.opt("open", Decode.int),
            json.opt("tts", Decode.list(TimetableSection)),
        )
    }
}
