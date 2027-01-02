package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.bakalari.BakalariPage.SchoolClass
import sk.simondev.tabula.core.bakalari.BakalariSchool
import sk.simondev.tabula.core.bakalari.BakalariTimetable
import sk.simondev.tabula.core.bakalari.BakalariTimetable.Selection
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.time.Instant

/**
 * The Bakaláři connection as the phone keeps it (docs/specs/SCHOOL_SYNC_BAKALARI.md §4a, SCHOOL_SYNC §5): the school, the class and its choices, the
 * snapshot applied last and when it refreshes ([SchoolRefreshStatus]). A public page: no session, no password.
 */
data class BakalariConnection(
    val school: BakalariSchool,
    /** The finder's name of the school (or its host), only for showing. */
    val schoolName: String,
    val selection: Selection,
    /** The snapshot applied last (the planner's `previous`). */
    val previous: SchoolSnapshot?,
    val status: SchoolRefreshStatus<Problem>,
    /**
     * With `classChanged`: the classes to offer (the one the old ID shows now, the one with the old name). Only the user's answer changes the stored
     * class.
     */
    val classSuggestions: List<SchoolClass>? = null,
) : JSONEncodable {
    /** Why the last refresh did not arrive. Keys: the matching `BakalariError` text where there is one. */
    enum class Problem : SchoolRefreshProblem {
        invalidAddress, notSecure, certificate, unreachable, moved, signInRequired, notPublished, empty, unreadable, tooLarge, classNotFound, groupsChanged,
        /** The stored class shows another name, or its ID is gone: "Which class are you in now?" (`classSuggestions`). */
        classChanged,
        /** The user deleted the connection's timetable. */
        timetableDeleted,
        /** The data was read but the database refused the change. */
        refused;

        val l10nKey: String
            get() = when (this) {
                timetableDeleted -> SchoolSyncError.TimetableDeleted.l10nKey
                refused, classChanged -> "bakalari.problem.$name"
                else -> "bakalari.error.$name"
            }

        /** Only the user (or the school) can fix these. An empty week (holidays), a certificate, a timeout or a page that could not be read are tried again later. */
        override val pausesRefresh: Boolean
            get() = this in setOf(invalidAddress, notSecure, moved, signInRequired, notPublished, classNotFound, groupsChanged, classChanged, timetableDeleted)

        companion object {
            fun of(error: BakalariError): Problem = entries.firstOrNull { it.name == error.rawValue } ?: unreadable
        }
    }

    val scope: String get() = BakalariTimetable.scope(school, selection.classID)
    val timetableID: EntityID<Timetable> get() = SchoolSyncPlanner.timetableID(source, scope)

    /**
     * A refresh that did not arrive. Null = nothing to record ("unreachable" while the app is not in front is Android cutting the network). An empty week is
     * the school's holidays, not a failure: it is shown and tried again in 6 hours, never pausing (the connection would otherwise stop for the rest of
     * the holidays). An open class question stays whatever fails meanwhile: only the answer or a class that can be read again ends it.
     */
    fun recordFailure(problem: Problem, isAppActive: Boolean, at: Instant): BakalariConnection? = when {
        status.problem == Problem.classChanged -> if (problem == Problem.unreachable && !isAppActive) null else copy(status = status.copy(lastAttempt = at))
        problem == Problem.empty -> copy(status = status.asked(at).copy(problem = problem))
        else -> status.failed(problem, at, isAppActive)?.let { copy(status = it) }
    }

    /** The refresh found the class changed: nothing is applied, automatic refresh waits for the answer. */
    fun askClass(suggestions: List<SchoolClass>, at: Instant): BakalariConnection =
        copy(status = status.asked(at).copy(problem = Problem.classChanged), classSuggestions = suggestions)

    /** [asksUser]: ask about the much smaller answer (nothing changed yet). */
    data class Recorded(val connection: BakalariConnection, val asksUser: Boolean)

    /** A refresh that arrived; [applied]: what the database did with it. */
    fun recordRefresh(result: BakalariRefresh.Result, applied: CalendarLinkApply, at: Instant): Recorded = Recorded(
        when (applied) {
            CalendarLinkApply.applied ->
                copy(status = SchoolRefreshStatus(at), classSuggestions = null, previous = result.snapshot.keepingUnread(previous), selection = result.selection)
            CalendarLinkApply.suspicious -> copy(status = status.asked(at), classSuggestions = null)
            CalendarLinkApply.timetableDeleted -> copy(status = status.failed(Problem.timetableDeleted, at)!!, classSuggestions = null)
            CalendarLinkApply.refused -> copy(status = status.failed(Problem.refused, at)!!, classSuggestions = null)
        },
        asksUser = applied == CalendarLinkApply.suspicious,
    )

    /** Without the school and the class. */
    override fun toString(): String = "BakalariConnection(${status.failures}, ${status.problem})"

    override fun toJSON() = jsonObject(
        "school" to school, "schoolName" to schoolName, "selection" to selection, "previous" to previous, "status" to status, "classSuggestions" to classSuggestions,
    )

    companion object : JSONDecodable<BakalariConnection> {
        const val source = "bakalari"

        override fun fromJSON(json: JSONValue) = BakalariConnection(
            json.need("school", BakalariSchool), json.need("schoolName", Decode.string), json.need("selection", Selection), json.opt("previous", SchoolSnapshot),
            json.need("status", SchoolRefreshStatus.json(Decode.enumeration<Problem>())), json.opt("classSuggestions", Decode.list(SchoolClass)),
        )

        /**
         * Add as New / Replace from the preview (the user saw its counts: confirmed). With [replacing], the automatic copy of the database comes first:
         * [writeBackup] failing stops everything (null: nothing is replaced). Add writes no copy.
         */
        suspend fun connectMutation(
            previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: EntityID<Timetable>?, today: LocalDate, writeBackup: suspend () -> Boolean,
        ): DatabaseMutation? =
            if (replacing != null && !writeBackup()) null else DatabaseMutation.applySchoolSync(previous, current, replacing, confirmed = true, today = today)
    }
}

/**
 * The much smaller answer waiting for Apply Anyway (memory only). A newer answer (or a class question, Remove, a new connect) withdraws it; Apply takes only
 * the very answer the user was asked about, once.
 */
class BakalariPendingAnswer {
    private val waiting = MutableStateFlow<BakalariRefresh.Result?>(null)
    val answer: StateFlow<BakalariRefresh.Result?> = waiting

    fun ask(result: BakalariRefresh.Result) { waiting.value = result }
    fun withdraw() { waiting.value = null }

    /** [asked], the answer that waited at the tap, or null when a newer one came in or none waits. */
    fun take(asked: BakalariRefresh.Result?): BakalariRefresh.Result? = if (asked == null || waiting.value !== asked) null else asked.also { withdraw() }
}

/** One refresh of a connection: the school's three pages → the snapshot to apply. */
object BakalariRefresh {
    /** [selection]: with the week of the cycle checked again. Every answer is an object of its own (compared by identity). */
    class Result(val snapshot: SchoolSnapshot, val selection: Selection)

    class Failed(val problem: BakalariConnection.Problem) : Exception(problem.name, null, false, false)

    /**
     * Reads the permanent week, this week and next week again, checks the groups and the week, and makes the snapshot. Throws [Failed], or
     * [BakalariClassChanged] (ask the user; nothing is applied).
     */
    suspend fun run(connection: BakalariConnection, wire: BakalariWire, today: LocalDate): Result = try {
        val chosen = connection.selection
        val read = BakalariConnecting.readClass(connection.school, chosen.classID, chosen.className, wire, null, today)
        read.timetable.check(chosen)
        val selection = read.timetable.refreshed(chosen, read.dated)
        Result(read.timetable.snapshot(connection.school, selection, read.dated, today).snapshot, selection)
    } catch (error: BakalariError) {
        throw Failed(BakalariConnection.Problem.of(error))
    }
}
