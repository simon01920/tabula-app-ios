package sk.simondev.tabula.core.schoolsync

import java.net.IDN
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.TabulaSHA256

// Calendar links that refresh by themselves (docs/specs/CALENDAR_LINKS.md): the feed as a snapshot with its window, the connection's
// state, and when to refresh. Pure; the app does the secret store, the file and the request. The link itself is a secret and never
// appears here: the connection holds only its host.

/** Why the last refresh did not arrive. */
enum class CalendarLinkProblem {
    /** 401, 403, 404 or 410: the university revoked or replaced the link. The data stays. */
    linkGone,
    /** Offline, timeout, another status. */
    download,
    /** The answer is not a calendar (a login page) or is damaged. */
    unreadable,
    /** Over `ICSImport.maxBytes`. */
    tooLarge,
    /** The user deleted the connection's timetable. */
    timetableDeleted,
    /** The calendar was read but the database refused the change (validation, read-only store). */
    refused;

    val l10nKey: String get() = "calendarLink.problem.$name"
}

/** What applying a refreshed snapshot did (the app maps `AppModel.apply`'s result to it). */
enum class CalendarLinkApply {
    applied,
    /** Far fewer lessons than last time: the user is asked first. */
    suspicious,
    timetableDeleted,
    refused,
}

/** One calendar link connection, as kept in the device-local connection file (never the link). */
data class CalendarLinkConnection(
    /**
     * SHA-256 of the normalised link when the connection was made ([scope]): part of every derived ID and the key in the secret store.
     * The same link on a second phone or after a reinstall finds the same timetable; Replace Link keeps it, so nothing is doubled. It
     * reaches the database only inside derived UUIDs.
     */
    val scope: String,
    /** Shown instead of the link. */
    val host: String,
    /** The group chosen when the calendar names groups; null = all. */
    val group: String?,
    /** Name of the timetable it creates. */
    val name: String,
    /** The zone of floating times, fixed when the connection is made: travelling never moves the lessons. */
    val timeZoneID: String,
    val lastSuccess: Instant? = null,
    val lastAttempt: Instant? = null,
    /** Failed refreshes in a row. */
    val failures: Int = 0,
    val problem: CalendarLinkProblem? = null,
    /** Validators of the last 200 answer, for the next conditional request. */
    val etag: String? = null,
    val lastModified: String? = null,
    /** The snapshot applied last (the planner's `previous`). */
    val previous: SchoolSnapshot? = null,
) : JSONEncodable {
    /** The timetable `applySchoolSync` writes into (Add as New and Replace both use it). */
    val timetableID: EntityID<Timetable> get() = SchoolSyncPlanner.timetableID(source, scope)

    /** The connection's zone; the timetable's when the stored one is unknown to this system. */
    fun timeZone(fallback: ZoneId): ZoneId = timeZone(timeZoneID) ?: fallback

    /** Automatic refresh has stopped: the link is dead, the timetable is gone, or it failed too often. A manual refresh still runs. */
    val isPaused: Boolean
        get() = problem == CalendarLinkProblem.linkGone || problem == CalendarLinkProblem.timetableDeleted || failures >= CalendarLinkPolicy.maxFailures

    /** A refresh that arrived: [snapshot] is what was applied (null = 304 or a file that changes nothing). */
    fun succeeded(at: Instant, etag: String?, lastModified: String?, snapshot: SchoolSnapshot?): CalendarLinkConnection {
        val hasValidators = etag != null || lastModified != null
        return copy(
            lastSuccess = at, lastAttempt = at, failures = 0, problem = null, etag = if (hasValidators) etag else this.etag,
            lastModified = if (hasValidators) lastModified else this.lastModified, previous = snapshot?.keepingUnread(previous) ?: previous,
        )
    }

    /** A refresh that did not arrive. A dead link or a deleted timetable is not a failure to retry. */
    fun failed(problem: CalendarLinkProblem, at: Instant): CalendarLinkConnection {
        val isFinal = problem == CalendarLinkProblem.linkGone || problem == CalendarLinkProblem.timetableDeleted
        return copy(lastAttempt = at, problem = problem, failures = if (isFinal) failures else failures + 1)
    }

    /** [asksUser]: ask about a much smaller answer. */
    data class Recorded(val connection: CalendarLinkConnection, val asksUser: Boolean)

    /**
     * The outcome of applying [snapshot] (already written to disk when `applied`). Until the user has answered the question about a much
     * smaller answer nothing changes, and the next automatic refresh waits the usual 6 hours ("Not Now" is not asked again at every
     * opening).
     */
    fun record(result: CalendarLinkApply, snapshot: SchoolSnapshot, etag: String?, lastModified: String?, at: Instant): Recorded = Recorded(
        when (result) {
            CalendarLinkApply.applied -> succeeded(at, etag, lastModified, snapshot)
            CalendarLinkApply.suspicious -> copy(lastAttempt = at)
            CalendarLinkApply.timetableDeleted -> failed(CalendarLinkProblem.timetableDeleted, at)
            CalendarLinkApply.refused -> failed(CalendarLinkProblem.refused, at)
        },
        asksUser = result == CalendarLinkApply.suspicious,
    )

    /** A new link for the same connection (same scope, so the same IDs): the old validators and problems no longer apply. */
    fun linkReplaced(host: String): CalendarLinkConnection = copy(host = host, etag = null, lastModified = null, failures = 0, problem = null)

    override fun toString(): String = "CalendarLinkConnection($host, failures $failures, problem $problem)"

    override fun toJSON() = jsonObject(
        "scope" to scope, "host" to host, "group" to group, "name" to name, "timeZoneID" to timeZoneID, "lastSuccess" to lastSuccess,
        "lastAttempt" to lastAttempt, "failures" to failures, "problem" to problem, "etag" to etag, "lastModified" to lastModified,
        "previous" to previous,
    )

    companion object : JSONDecodable<CalendarLinkConnection> {
        const val source = "ics"

        private val address = Regex("https://((?:[^/?#@]*@)?)(\\[[^\\]]*]|[^/?#:]*)(?::([0-9]*))?([^#]*)(?:#.*)?", RegexOption.IGNORE_CASE)

        /** A new connection for [link] (from `ICSLink.url`); only its host and the hash of the link are kept. Null when it is no https address. */
        fun of(link: String, group: String?, name: String, timeZone: ZoneId, previous: SchoolSnapshot?, at: Instant): CalendarLinkConnection? {
            val host = WebAddress.host(link)?.ifEmpty { null } ?: return null
            return CalendarLinkConnection(scope(link) ?: return null, host, group, name, timeZone.id, at, at, previous = previous)
        }

        /**
         * The scope of a link: hex SHA-256 of its normalised https address (host in lower case, no default port, no fragment), so the same
         * feed always gives the same IDs, on iOS too. Null for anything that is not an https address with a host.
         */
        fun scope(link: String): String? {
            val (user, server, port, rest) = address.matchEntire(link)?.destructured ?: return null
            val host = server.lowercase()
            // A name Foundation cannot decode has no host there either.
            if (host.isEmpty() || "xn--" in host && IDN.toUnicode(host) == host) return null
            val number = port.toIntOrNull()
            val normalised = "https://" + user + host + (if (number == null || number == 443) "" else ":$number") + rest
            return TabulaSHA256.hexDigest("tabula.calendar-link.v1|$normalised".toByteArray())
        }

        override fun fromJSON(json: JSONValue) = CalendarLinkConnection(
            json.need("scope", Decode.string), json.need("host", Decode.string), json.opt("group", Decode.string), json.need("name", Decode.string),
            json.need("timeZoneID", Decode.string), json.opt("lastSuccess", Decode.instant), json.opt("lastAttempt", Decode.instant),
            json.need("failures", Decode.int), json.opt("problem", Decode.enumeration<CalendarLinkProblem>()), json.opt("etag", Decode.string),
            json.opt("lastModified", Decode.string), json.opt("previous", SchoolSnapshot),
        )
    }
}

/** When to refresh, and what an answer means. */
object CalendarLinkPolicy {
    /** Opening the app refreshes when the last try (successful, or answered with "Not Now") is older. */
    val refreshAfter: Duration = Duration.ofHours(6)
    /** Wait before the next automatic try after the first, the second failure; after [maxFailures] automatic refresh stops. */
    val retryAfter: List<Duration> = listOf(Duration.ofHours(1), Duration.ofHours(3))
    const val maxFailures = 3

    /** An automatic refresh (app opened, background) is due. */
    fun isDue(connection: CalendarLinkConnection, now: Instant): Boolean =
        !connection.isPaused && isDue(connection.lastSuccess, connection.lastAttempt, connection.failures, now)

    /** The same for every connector (one that is not paused). */
    fun isDue(lastSuccess: Instant?, lastAttempt: Instant?, failures: Int, now: Instant): Boolean {
        // Without failures the last try counts too: a much smaller answer the user put off is asked again after 6 hours.
        val last = listOfNotNull(lastSuccess, lastAttempt.takeIf { failures == 0 }).maxOrNull()
        if (last != null && now >= last && Duration.between(last, now) < refreshAfter) return false
        return !(failures > 0 && lastAttempt != null && now >= lastAttempt &&
            Duration.between(lastAttempt, now) < retryAfter[minOf(failures, retryAfter.size) - 1])
    }

    enum class Answer { content, notModified, linkGone, failed }

    /** What an HTTP status means for a calendar link. */
    fun answer(status: Int): Answer = when (status) {
        200 -> Answer.content
        304 -> Answer.notModified
        401, 403, 404, 410 -> Answer.linkGone
        else -> Answer.failed
    }

    /** What went wrong with a request, in the app's terms (iOS: `URLError`). */
    enum class TransportError { tooLarge, cancelled, other }

    /**
     * What a transport error means; null = not a failure, nothing changes: cancelled (background time ran out, Remove), or the app was
     * not in front (the system may cut a request then, which arrives as "connection lost" or a timeout).
     */
    fun problem(error: TransportError, appActive: Boolean): CalendarLinkProblem? = when {
        error == TransportError.tooLarge -> CalendarLinkProblem.tooLarge
        error == TransportError.cancelled || !appActive -> null
        else -> CalendarLinkProblem.download
    }

    /** Remove Connection may forget the link and the file only after Delete Lessons did its work (or there is no timetable left). */
    fun mayForget(after: CalendarLinkApply): Boolean = after == CalendarLinkApply.applied || after == CalendarLinkApply.timetableDeleted
}

/** A calendar feed as a [SchoolSnapshot] with the dates it may change. */
object CalendarLinkFeed {
    /** Reads a feed; every event is described as the calendar import reads it. Throws `ICSImportError`. */
    fun read(data: ByteArray, languages: List<String>): ICSSchoolCalendar = ICSSchoolCalendar.read(data) { ICSEventInfo.standard(it, languages) }

    /**
     * The dates a refresh may change (CALENDAR_LINKS §4). A file cannot say whether it holds the whole term or only a moving window, so
     * it is always a window: from its first date, never before [today], to its last date, so nothing after the file's last date is
     * deleted. The planner (`today`) also freezes the past; the start here keeps past exams and the days before a feed that starts
     * later. Null when the snapshot has no dated lesson or exam.
     */
    fun window(snapshot: SchoolSnapshot, today: LocalDate): LocalDateRange? {
        val dates = snapshot.timetable?.lessons.orEmpty().mapNotNull { it.validity }.flatMap { listOf(it.start, it.end) } +
            snapshot.exams?.items.orEmpty().map { it.date }
        val start = maxOf(dates.minOrNull() ?: return null, today)
        return LocalDateRange(start, maxOf(dates.max(), start))
    }

    /**
     * The snapshot of [group] with its window. [previous]: the connection's last snapshot (keeps lesson IDs across refreshes);
     * [database]: only when there is none (a reinstall, a second phone), so the lessons already there are recognised.
     */
    fun snapshot(
        calendar: ICSSchoolCalendar, scope: String, name: String, group: String?, timeZone: ZoneId, today: LocalDate,
        previous: SchoolSnapshot? = null, database: TabulaDatabase? = null,
    ): ICSSchoolCalendarResult {
        // shortcut: the file is expanded twice (once to find its dates, once with the window); fine for 5 MB, merge the passes if it is slow.
        fun read(window: LocalDateRange?) =
            calendar.snapshot(CalendarLinkConnection.source, scope, name, group, timeZone, today, window, previous, database)
        val whole = read(null)
        return read(window(whole.snapshot, today) ?: return whole)
    }

    /**
     * What "Delete Lessons" applies to [previous] (confirmed by the user): the same feed with nothing in it and no window, so every
     * lesson, exam and subject that came from the link goes, the past too; what the user made stays (planner rules).
     */
    fun emptied(previous: SchoolSnapshot): SchoolSnapshot = previous.copy(
        subjects = emptyList(), timetable = previous.timetable?.copy(lessons = emptyList(), range = null),
        exams = previous.exams?.let { SchoolPart(emptyList()) },
    )
}
