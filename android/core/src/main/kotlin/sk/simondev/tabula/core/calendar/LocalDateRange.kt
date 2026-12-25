package sk.simondev.tabula.core.calendar

import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.jsonObject
import sk.simondev.tabula.core.support.need

/**
 * An **inclusive** range of dates. JSON: `{"end":"yyyy-MM-dd","start":"yyyy-MM-dd"}`. Construction never fails: a range with
 * `end < start` is [isEmpty], contains nothing, and validation reports it.
 */
data class LocalDateRange(val start: LocalDate, val end: LocalDate) : JSONEncodable {
    /** A single-day range. */
    constructor(day: LocalDate) : this(day, day)

    val isEmpty: Boolean get() = end < start
    /** 0 when empty. */
    val dayCount: Int get() = if (isEmpty) 0 else start.days(end) + 1

    operator fun contains(date: LocalDate): Boolean = date in start..end

    /** True when the two ranges share at least one day. */
    fun overlaps(other: LocalDateRange): Boolean =
        !isEmpty && !other.isEmpty && start <= other.end && other.start <= end

    /** Every day, ascending (lazy; empty when `end < start`). */
    val days: Sequence<LocalDate> get() = (0 until dayCount).asSequence().map(start::adding)

    override fun toString(): String = "$start…$end"
    override fun toJSON() = jsonObject("start" to start, "end" to end)

    companion object : JSONDecodable<LocalDateRange> {
        override fun fromJSON(json: JSONValue) = LocalDateRange(json.need("start", LocalDate), json.need("end", LocalDate))
    }
}
