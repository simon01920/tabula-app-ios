package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.jsonObject
import sk.simondev.tabula.core.support.need
import sk.simondev.tabula.core.support.opt
import sk.simondev.tabula.core.support.unknownKind

/**
 * How a timetable's schedule changes between weeks or days.
 * JSON: `{"kind":"none"}`, `{"kind":"weekCycle","weekCycle":{…}}` or `{"kind":"dayCycle","dayCycle":{…}}`. Closed union.
 */
sealed interface RotationScheme : JSONEncodable {
    /** The same week every week. */
    data object None : RotationScheme
    /** A cycle of 2…6 weeks. Lessons pick weeks via `LessonOccurrenceRule.cycleWeeks`. */
    data class WeekCycle(val cycle: sk.simondev.tabula.core.model.WeekCycle) : RotationScheme
    /** A cycle of 2…10 school days that advances only on school days. */
    data class DayCycle(val cycle: sk.simondev.tabula.core.model.DayCycle) : RotationScheme

    override fun toJSON() = when (this) {
        None -> jsonObject("kind" to "none")
        is WeekCycle -> jsonObject("kind" to "weekCycle", "weekCycle" to cycle)
        is DayCycle -> jsonObject("kind" to "dayCycle", "dayCycle" to cycle)
    }

    companion object : JSONDecodable<RotationScheme> {
        override fun fromJSON(json: JSONValue): RotationScheme = when (val kind = json.need("kind", Decode.string)) {
            "none" -> None
            "weekCycle" -> WeekCycle(json.need("weekCycle", sk.simondev.tabula.core.model.WeekCycle))
            "dayCycle" -> DayCycle(json.need("dayCycle", sk.simondev.tabula.core.model.DayCycle))
            else -> unknownKind(kind, "RotationScheme")
        }
    }
}

/** A repeating cycle of weeks. Cycle weeks are numbered 1…[length]. */
data class WeekCycle(
    /** 2…6. */
    val length: Int,
    /** How the cycle is aligned to the calendar. */
    val anchor: WeekCycleAnchor,
    /** User labels per cycle week (`labels[0]` = week 1), exactly [length] entries; null → the UI derives "A/B" or "Week n". */
    val labels: List<String>? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject("length" to length, "anchor" to anchor, "labels" to labels)

    companion object : JSONDecodable<WeekCycle> {
        val validLengths: IntRange = 2..6
        override fun fromJSON(json: JSONValue) = WeekCycle(
            json.need("length", Decode.int), json.need("anchor", WeekCycleAnchor), json.opt("labels", Decode.list(Decode.string)),
        )
    }
}

/**
 * How a week cycle is aligned to the calendar. Closed union.
 * JSON: `{"kind":"isoWeekParity","policy":"strict","offset":0}` or `{"kind":"referenceWeek","date":"2026-09-01","cycleWeek":1}`.
 */
sealed interface WeekCycleAnchor : JSONEncodable {
    /** Derive the cycle week from the ISO week number; [offset] shifts the mapping, e.g. to swap A and B. */
    data class IsoWeekParity(val policy: ISOWeekParityPolicy, val offset: Int) : WeekCycleAnchor
    /** The week containing [date] is cycle week [cycleWeek] (1-based); weeks count continuously in both directions. */
    data class ReferenceWeek(val date: LocalDate, val cycleWeek: Int) : WeekCycleAnchor

    override fun toJSON() = when (this) {
        is IsoWeekParity -> jsonObject("kind" to "isoWeekParity", "policy" to policy, "offset" to offset)
        is ReferenceWeek -> jsonObject("kind" to "referenceWeek", "date" to date, "cycleWeek" to cycleWeek)
    }

    companion object : JSONDecodable<WeekCycleAnchor> {
        override fun fromJSON(json: JSONValue): WeekCycleAnchor = when (val kind = json.need("kind", Decode.string)) {
            "isoWeekParity" -> IsoWeekParity(json.need("policy", ISOWeekParityPolicy), json.opt("offset", Decode.int) ?: 0)
            "referenceWeek" -> ReferenceWeek(json.need("date", LocalDate), json.need("cycleWeek", Decode.int))
            else -> unknownKind(kind, "WeekCycleAnchor")
        }
    }
}

/** A repeating cycle of school days. Cycle days are numbered 1…[length]. */
data class DayCycle(
    /** 2…10. */
    val length: Int,
    /** A school day whose cycle day is known. */
    val anchorDate: LocalDate,
    /** Cycle day (1-based) of [anchorDate]. */
    val anchorIndex: Int = 1,
    /** Weekdays on which the cycle advances. */
    val schoolDays: Set<Weekday> = Weekday.workweek,
    /** When true, days inside a `CalendarBreak` do not advance the cycle. */
    val skipsBreaks: Boolean = true,
    /** User labels per cycle day (`labels[0]` = day 1); exactly [length] entries when present. */
    val labels: List<String>? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "length" to length, "anchorDate" to anchorDate, "anchorIndex" to anchorIndex, "schoolDays" to schoolDays,
        "skipsBreaks" to skipsBreaks, "labels" to labels,
    )

    companion object : JSONDecodable<DayCycle> {
        val validLengths: IntRange = 2..10
        override fun fromJSON(json: JSONValue) = DayCycle(
            json.need("length", Decode.int), json.need("anchorDate", LocalDate), json.need("anchorIndex", Decode.int),
            json.need("schoolDays", Decode.set(Weekday)), json.need("skipsBreaks", Decode.bool),
            json.opt("labels", Decode.list(Decode.string)),
        )
    }
}

/**
 * Which day of the schedule a lesson belongs to; weekdays sort before cycle days. Closed union.
 * JSON: `{"kind":"weekday","weekday":1}` (ISO numbering) or `{"kind":"cycleDay","index":3}` (1-based).
 */
sealed interface DayKey : JSONEncodable, Comparable<DayKey> {
    /** A weekday (timetables without rotation or with a week cycle). */
    data class Weekday(val weekday: sk.simondev.tabula.core.calendar.Weekday) : DayKey { override fun toString() = "weekday($weekday)" }
    /** A day of a [DayCycle], 1-based. */
    data class CycleDay(val index: Int) : DayKey { override fun toString() = "cycleDay($index)" }

    override fun compareTo(other: DayKey): Int = when (this) {
        is Weekday -> if (other is Weekday) weekday.compareTo(other.weekday) else -1
        is CycleDay -> if (other is CycleDay) index.compareTo(other.index) else 1
    }

    override fun toJSON() = when (this) {
        is Weekday -> jsonObject("kind" to "weekday", "weekday" to weekday)
        is CycleDay -> jsonObject("kind" to "cycleDay", "index" to index)
    }

    companion object : JSONDecodable<DayKey> {
        override fun fromJSON(json: JSONValue): DayKey = when (val kind = json.need("kind", Decode.string)) {
            "weekday" -> Weekday(json.need("weekday", sk.simondev.tabula.core.calendar.Weekday))
            "cycleDay" -> CycleDay(json.need("index", Decode.int))
            else -> unknownKind(kind, "DayKey")
        }
    }
}

/** When a lesson occurs. JSON: `{"day":{…DayKey…},"cycleWeeks":[1,3]}`; `cycleWeeks` is omitted for "every week". */
data class LessonOccurrenceRule(
    val day: DayKey,
    /** 1-based cycle weeks in which the lesson occurs; null = every week. Only meaningful with a week cycle. */
    val cycleWeeks: Set<Int>? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject("day" to day, "cycleWeeks" to cycleWeeks)

    companion object : JSONDecodable<LessonOccurrenceRule> {
        /** Every week on [weekday]. */
        fun every(weekday: Weekday) = LessonOccurrenceRule(DayKey.Weekday(weekday))

        override fun fromJSON(json: JSONValue) =
            LessonOccurrenceRule(json.need("day", DayKey), json.opt("cycleWeeks", Decode.set(Decode.int)))
    }
}
