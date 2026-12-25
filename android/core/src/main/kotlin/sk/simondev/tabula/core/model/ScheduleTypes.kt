package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue
import java.time.Instant

// Result types of the schedule engine. **Derived, not persisted** in the database; coded for widget/watch snapshots.

/**
 * Deterministic identifier of one lesson occurrence: `"lesson:<LESSON-UUID>:<yyyy-MM-dd>"` (stable across re-resolution and
 * patches) or `"override:<OVERRIDE-UUID>"`. Notification identifiers and widget entries derive from it: never change the format.
 */
@JvmInline
value class OccurrenceID(val rawValue: String) : Comparable<OccurrenceID>, JSONEncodable {
    override fun compareTo(other: OccurrenceID): Int = compareScalars(rawValue, other.rawValue)
    override fun toString(): String = rawValue
    override fun toJSON() = JSONValue.Text(rawValue)

    companion object : JSONDecodable<OccurrenceID> {
        /** The occurrence of recurring [lessonID] on [on]. */
        fun lesson(lessonID: EntityID<Lesson>, on: LocalDate) = OccurrenceID("lesson:${lessonID.uuidString}:${on.isoString}")
        /** The one-off lesson added by override [overrideID]. */
        fun oneOff(overrideID: EntityID<ScheduleOverride>) = OccurrenceID("override:${overrideID.uuidString}")
        override fun fromJSON(json: JSONValue) = OccurrenceID(Decode.string.fromJSON(json))
    }
}

/** The subject fields a resolved lesson needs for display without a database lookup. */
data class SubjectSummary(
    val id: EntityID<Subject>,
    val name: String,
    val shortName: String? = null,
    val color: ColorValue,
    val symbol: SubjectSymbol? = null,
) : JSONEncodable {
    constructor(subject: Subject) : this(subject.id, subject.name, subject.shortName, subject.color, subject.symbol)

    override fun toJSON() = jsonObject("id" to id, "name" to name, "shortName" to shortName, "color" to color, "symbol" to symbol)

    companion object : JSONDecodable<SubjectSummary> {
        override fun fromJSON(json: JSONValue) = SubjectSummary(
            json.need("id", EntityID.json()), json.need("name", Decode.string), json.opt("shortName", Decode.string),
            json.need("color", ColorValue), json.opt("symbol", SubjectSymbol),
        )
    }
}

/** One concrete lesson on one date, after rotation, validity, breaks, overrides, bell schedules and subject defaults. */
data class ResolvedLesson(
    val id: OccurrenceID,
    val source: Source,
    val timetableID: EntityID<Timetable>,
    /** Wall-clock. */
    val date: LocalDate,
    /** Subject after patches. */
    val subject: SubjectSummary,
    val startTime: LocalTime,
    val endTime: LocalTime,
    /** Instants in the `CalendarContext` used for resolution. */
    val start: Instant,
    val end: Instant,
    /** First period, when slotted by period. */
    val periodID: EntityID<Period>? = null,
    /** The period's user label, if any. */
    val periodLabel: String? = null,
    /** 1-based number among the schedule's lesson periods, if slotted by period. */
    val periodNumber: Int? = null,
    /** Number of lesson periods covered, if slotted by period. */
    val periodSpan: Int? = null,
    /** Effective values (lesson → patch → subject default); null = absent. */
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val lessonType: LessonType? = null,
    val notes: String? = null,
    val bringList: List<String> = emptyList(),
    val status: Status = Status.scheduled,
    /** Overrides that affected this occurrence, ascending by ID. */
    val appliedOverrideIDs: List<EntityID<ScheduleOverride>> = emptyList(),
) : JSONEncodable {
    /** Lifecycle of the occurrence on its date. */
    enum class Status {
        scheduled,
        /** Changed by a `ModifyLesson` override. */
        modified,
        /** A one-off lesson. */
        added,
        /** Kept so the UI can show it struck through. */
        cancelled,
    }

    /** Where the occurrence comes from. */
    sealed interface Source : JSONEncodable {
        data class Lesson(val id: EntityID<sk.simondev.tabula.core.model.Lesson>) : Source
        data class OneOff(val id: EntityID<ScheduleOverride>) : Source

        // The shape Swift synthesises for enums with payloads.
        override fun toJSON() = when (this) {
            is Lesson -> jsonObject("lesson" to jsonObject("_0" to id))
            is OneOff -> jsonObject("oneOff" to jsonObject("_0" to id))
        }

        companion object : JSONDecodable<Source> {
            override fun fromJSON(json: JSONValue): Source =
                json["lesson"]?.let { Lesson(it.need("_0", EntityID.json())) }
                    ?: OneOff(json.need("oneOff", Decode.value).need("_0", EntityID.json()))
        }
    }

    /** The occurrence's instants as an interval. */
    val interval: DateInterval get() = DateInterval(start, maxOf(start, end))

    override fun toJSON() = jsonObject(
        "id" to id, "source" to source, "timetableID" to timetableID, "date" to date, "subject" to subject,
        "startTime" to startTime, "endTime" to endTime, "start" to start, "end" to end, "periodID" to periodID,
        "periodLabel" to periodLabel, "periodNumber" to periodNumber, "periodSpan" to periodSpan, "room" to room,
        "building" to building, "teacher" to teacher, "lessonType" to lessonType, "notes" to notes, "bringList" to bringList,
        "status" to status, "appliedOverrideIDs" to appliedOverrideIDs,
    )

    companion object : JSONDecodable<ResolvedLesson> {
        override fun fromJSON(json: JSONValue) = ResolvedLesson(
            id = json.need("id", OccurrenceID),
            source = json.need("source", Source),
            timetableID = json.need("timetableID", EntityID.json()),
            date = json.need("date", LocalDate),
            subject = json.need("subject", SubjectSummary),
            startTime = json.need("startTime", LocalTime),
            endTime = json.need("endTime", LocalTime),
            start = json.need("start", Decode.instant),
            end = json.need("end", Decode.instant),
            periodID = json.opt("periodID", EntityID.json()),
            periodLabel = json.opt("periodLabel", Decode.string),
            periodNumber = json.opt("periodNumber", Decode.int),
            periodSpan = json.opt("periodSpan", Decode.int),
            room = json.opt("room", Decode.string),
            building = json.opt("building", Decode.string),
            teacher = json.opt("teacher", Decode.string),
            lessonType = json.opt("lessonType", LessonType),
            notes = json.opt("notes", Decode.string),
            bringList = json.need("bringList", Decode.list(Decode.string)),
            status = json.need("status", Decode.enumeration<Status>()),
            appliedOverrideIDs = json.need("appliedOverrideIDs", Decode.list(EntityID.json())),
        )
    }
}

/** A schedule problem on one date. Conflicts warn; they never block. Create with [of] (it sorts the occurrences). */
data class Conflict(
    val kind: Kind,
    val date: LocalDate,
    /** Ascending (an occurrence may be absent from `DaySchedule.entries` when it could not be placed). */
    val occurrenceIDs: List<OccurrenceID>,
) : JSONEncodable {
    enum class Kind {
        /** Two or more occurrences overlap in time. */
        overlap,
        /** The lesson's period does not exist in the bell schedule that applies on this date. */
        periodNotInSchedule,
        /** The period span runs past the last lesson period of the applicable schedule. */
        spanExceedsSchedule,
        /** The (patched) subject does not exist or is deleted. */
        missingSubject,
        /** End is not after start (after patches / schedule changes). */
        invalidTimeRange;

        val rawValue: String get() = name
        val l10nKey: String get() = "conflict.$name"
    }

    /** Localisable message (argument: number of occurrences). */
    val message: LocalizedText get() = LocalizedText(kind.l10nKey, listOf(LocalizedArgument.Integer(occurrenceIDs.size)))

    override fun toJSON() = jsonObject("kind" to kind, "date" to date, "occurrenceIDs" to occurrenceIDs)

    companion object : JSONDecodable<Conflict> {
        fun of(kind: Kind, date: LocalDate, occurrenceIDs: List<OccurrenceID>) = Conflict(kind, date, occurrenceIDs.sorted())

        override fun fromJSON(json: JSONValue) = Conflict(
            json.need("kind", Decode.enumeration<Kind>()), json.need("date", LocalDate),
            json.need("occurrenceIDs", Decode.list(OccurrenceID)),
        )
    }
}

/** The resolved schedule of one timetable on one date. */
data class DaySchedule(
    val date: LocalDate,
    val timetableID: EntityID<Timetable>,
    /** The day key the date resolved to (after `FollowDay`); null when not a school day. */
    val dayKey: DayKey? = null,
    /** 1-based week of a week cycle, if the timetable has one. */
    val cycleWeek: Int? = null,
    /** User label of the cycle week/day, if defined (null → the UI derives "A"/"B"/"Day 3"). */
    val cycleLabel: String? = null,
    /** True when lessons can take place (enabled weekday, not in a break, not cancelled). */
    val isSchoolDay: Boolean,
    val activeBreakID: EntityID<CalendarBreak>? = null,
    /** The `CancelDay` override, if the whole day is cancelled. */
    val cancellingOverrideID: EntityID<ScheduleOverride>? = null,
    /** Bell schedule used (after `UseBellSchedule`), if any. */
    val bellScheduleID: EntityID<BellSchedule>? = null,
    val termID: EntityID<Term>? = null,
    /** Sorted by start, then end, then ID (cancelled ones included, flagged by status). */
    val entries: List<ResolvedLesson> = emptyList(),
    val conflicts: List<Conflict> = emptyList(),
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "date" to date, "timetableID" to timetableID, "dayKey" to dayKey, "cycleWeek" to cycleWeek, "cycleLabel" to cycleLabel,
        "isSchoolDay" to isSchoolDay, "activeBreakID" to activeBreakID, "cancellingOverrideID" to cancellingOverrideID,
        "bellScheduleID" to bellScheduleID, "termID" to termID, "entries" to entries, "conflicts" to conflicts,
    )

    companion object : JSONDecodable<DaySchedule> {
        override fun fromJSON(json: JSONValue) = DaySchedule(
            json.need("date", LocalDate), json.need("timetableID", EntityID.json()), json.opt("dayKey", DayKey),
            json.opt("cycleWeek", Decode.int), json.opt("cycleLabel", Decode.string), json.need("isSchoolDay", Decode.bool),
            json.opt("activeBreakID", EntityID.json()), json.opt("cancellingOverrideID", EntityID.json()),
            json.opt("bellScheduleID", EntityID.json()), json.opt("termID", EntityID.json()),
            json.need("entries", Decode.list(ResolvedLesson)), json.need("conflicts", Decode.list(Conflict)),
        )
    }
}

/** "Now & Next" at an instant: the current lesson with remaining time, the next lesson and the gap state. */
data class NowNext(
    /** The instant evaluated. */
    val at: Instant,
    /** Lesson in progress (not cancelled), if any. */
    val current: ResolvedLesson? = null,
    /** Seconds until [current] ends. */
    val remaining: Double? = null,
    /** Next non-cancelled lesson (may be on a later day), if any within the resolver's horizon. */
    val next: ResolvedLesson? = null,
    /** Seconds until [next] starts. */
    val untilNext: Double? = null,
    val state: State,
) : JSONEncodable {
    /** Where [at] falls relative to the day's lessons. */
    sealed interface State : JSONEncodable {
        data object InLesson : State
        /** Between two lessons of the same day (a break or free period). */
        data object BetweenLessons : State
        data object BeforeFirstLesson : State
        data object AfterLastLesson : State
        /** Weekend, cancelled day, empty day. */
        data object NoLessonsToday : State
        /** Inside a calendar break (holidays). */
        data class InBreak(val breakID: EntityID<CalendarBreak>) : State

        // The shape Swift synthesises: `{"inLesson":{}}`, `{"inBreak":{"_0":"…"}}`.
        override fun toJSON() = when (this) {
            is InBreak -> jsonObject("inBreak" to jsonObject("_0" to breakID))
            else -> jsonObject(toString().replaceFirstChar(Char::lowercaseChar) to jsonObject())
        }

        companion object : JSONDecodable<State> {
            override fun fromJSON(json: JSONValue): State =
                listOf(InLesson, BetweenLessons, BeforeFirstLesson, AfterLastLesson, NoLessonsToday).firstOrNull { it.toJSON() == json }
                    ?: InBreak(json.need("inBreak", Decode.value).need("_0", EntityID.json()))
        }
    }

    override fun toJSON() = jsonObject(
        "at" to at, "current" to current, "remaining" to remaining, "next" to next, "untilNext" to untilNext, "state" to state,
    )

    companion object : JSONDecodable<NowNext> {
        override fun fromJSON(json: JSONValue) = NowNext(
            json.need("at", Decode.instant), json.opt("current", ResolvedLesson), json.opt("remaining", Decode.double),
            json.opt("next", ResolvedLesson), json.opt("untilNext", Decode.double), json.need("state", State),
        )
    }
}
