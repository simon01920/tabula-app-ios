package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.core.support.*
import java.time.Instant

/** A connection's problem as [SchoolRefreshStatus] keeps it: an enum with a case `unreachable` (offline, a timeout). */
interface SchoolRefreshProblem {
    /** Automatic refresh stops: only the user can fix it (S5). */
    val pausesRefresh: Boolean
}

typealias MAISStatus = SchoolRefreshStatus<MAISProblem>
typealias AISStatus = SchoolRefreshStatus<AISProblem>

/** When a school connection refreshes by itself (CALENDAR_LINKS §3, SCHOOL_SYNC §5), shared by MAIS, AIS and Bakaláři. */
data class SchoolRefreshStatus<Problem>(
    val lastSuccess: Instant?, val lastAttempt: Instant? = lastSuccess, val failures: Int = 0, val problem: Problem? = null,
) : JSONEncodable where Problem : Enum<Problem>, Problem : SchoolRefreshProblem {
    /** Automatic refresh has stopped; a manual refresh still runs. */
    val isPaused: Boolean get() = problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures

    /** After 6 hours, 1 h / 3 h after failures, never after three failures in a row or a problem only the user can fix. */
    fun isDue(now: Instant): Boolean = !isPaused && CalendarLinkPolicy.isDue(lastSuccess, lastAttempt, failures, now)

    /** Null = nothing to record: "unreachable" while the app was not in front is Android cutting the network, not a failure. */
    fun failed(problem: Problem, at: Instant, isAppActive: Boolean = true): SchoolRefreshStatus<Problem>? =
        if (problem.name == "unreachable" && !isAppActive) null
        else copy(lastAttempt = at, problem = problem, failures = if (problem.pausesRefresh) failures else failures + 1)

    /** The school answered, so a session works, but the answer is much smaller and the user is asked: no success, but an old problem and its failures go. */
    fun asked(at: Instant): SchoolRefreshStatus<Problem> = copy(lastAttempt = at, failures = 0, problem = null)

    override fun toJSON() = jsonObject("lastSuccess" to lastSuccess, "lastAttempt" to lastAttempt, "failures" to failures, "problem" to problem)

    companion object {
        /** [problem]: `Decode.enumeration()`. */
        fun <Problem> json(problem: JSONDecodable<Problem>): JSONDecodable<SchoolRefreshStatus<Problem>> where Problem : Enum<Problem>, Problem : SchoolRefreshProblem = JSONDecodable {
            SchoolRefreshStatus(it.opt("lastSuccess", Decode.instant), it.opt("lastAttempt", Decode.instant), it.need("failures", Decode.int), it.opt("problem", problem))
        }
    }
}
