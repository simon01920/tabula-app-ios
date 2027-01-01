package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageAccount
import sk.simondev.tabula.core.edupage.EduPageBase
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageRequest
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.edupage.EduPageSignIn
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.schoolsync.EduPageConnection.Problem
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Part
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Step
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

/**
 * One EduPage connection as the phone keeps it (SCHOOL_SYNC §5, SECURITY_REQUIREMENTS S13), and when it refreshes (as calendar links do,
 * CALENDAR_LINKS §3). The session and a saved password are never part of it: they live in the secret store, and only the refresh gets them, as
 * `EduPageSecret`.
 */
data class EduPageConnection(
    val school: EduPageSchool,
    val selection: EduPageBase.Selection,
    /** The signed-in account (names and role only; no session). Null = the published timetable only. */
    val account: EduPageAccount?,
    val parts: Set<Part>,
    /** "Stay signed in" was on: the secret store holds the name and password (S10). */
    val staySignedIn: Boolean,
    /** The snapshot applied last (the planner's `previous`). */
    val previous: SchoolSnapshot?,
    val lastSuccess: Instant? = null,
    val lastAttempt: Instant? = lastSuccess,
    /** After EduPage refused the saved password, Tabula signs in by itself no more until the user signs in (S5). */
    val autoSignInBlocked: Boolean = false,
    /** Failed refreshes in a row. */
    val failures: Int = 0,
    val problem: Problem? = null,
) : JSONEncodable {
    /** Why the last refresh did not arrive. Keys: the matching `EduPageError` text where there is one. */
    enum class Problem {
        unreachable, unreadable, tooLarge, classNotFound, groupsChanged, wrongChild,
        /** The session ended and no saved password could renew it: Sign In again. */
        sessionExpired,
        /** EduPage refused the saved password: Tabula stopped signing in by itself until the user signs in. */
        passwordRefused,
        /** The school no longer publishes its timetable: sign in, or remove the connection. */
        schoolPrivate,
        nothingPublished,
        timetableDeleted,
        /** The data was read but the database refused the change. */
        refused,
        /** The session ended: the published timetable is still updated, grades, homework and tests are not (does not pause). */
        signInForParts,
        /** Signed in, the school still shows its timetable only to others: an own message, no Sign In loop. */
        accountNoTimetable;

        val l10nKey: String
            get() = when (this) {
                schoolPrivate, nothingPublished, passwordRefused, refused, signInForParts, accountNoTimetable -> "edupage.problem.$name"
                timetableDeleted -> SchoolSyncError.TimetableDeleted.l10nKey
                else -> "edupage.error.$name"
            }

        /** Automatic refresh stops: only the user can fix these. */
        val pausesRefresh: Boolean get() = this !in setOf(unreachable, unreadable, tooLarge, refused, wrongChild, signInForParts)

        /** Signing in again may help. */
        val asksForSignIn: Boolean get() = this in setOf(sessionExpired, passwordRefused, schoolPrivate, signInForParts)

        companion object {
            fun of(error: EduPageError): Problem = when (error) {
                EduPageError.WrongName, EduPageError.WrongPassword, EduPageError.Captcha, EduPageError.SecondFactorExpired -> passwordRefused
                // On a refresh a 404 is no school that is gone for good: "no such school" is only said while connecting.
                EduPageError.InvalidSchool, EduPageError.SchoolNotFound -> unreachable
                else -> entries.firstOrNull { it.name == error.rawValue } ?: unreadable
            }
        }
    }

    val scope: String get() = EduPageBase.scope(school, selection.className)
    /** The timetable `applySchoolSync` writes into. */
    val timetableID: EntityID<Timetable> get() = SchoolSyncPlanner.timetableID(source, scope)

    /** Automatic refresh has stopped; a manual refresh still runs. */
    val isPaused: Boolean get() = problem?.pausesRefresh == true || failures >= CalendarLinkPolicy.maxFailures

    /**
     * Opening the app (or the background work) refreshes after 6 hours, waits 1 h / 3 h after failures, and stops after three failures in a row or a
     * problem only the user can fix (the same rules as calendar links). Never more often than every 30 minutes (SCHOOL_SYNC §5).
     */
    fun isDue(now: Instant): Boolean = !isPaused && CalendarLinkPolicy.isDue(lastSuccess, lastAttempt, failures, now)

    fun succeeded(at: Instant, snapshot: SchoolSnapshot, selection: EduPageBase.Selection): EduPageConnection = copy(
        lastSuccess = at, lastAttempt = at, failures = 0, problem = null, selection = selection,
        previous = snapshot.keepingUnread(previous),   // a part not read this time keeps what the planner knew
    )

    /** A refresh that did not arrive. Problems that need the user are not failures to retry. [stopsAutoSignIn]: the password went in vain (S5). */
    fun failed(problem: Problem, at: Instant, stopsAutoSignIn: Boolean = false): EduPageConnection = copy(
        lastAttempt = at, problem = problem, failures = if (problem.pausesRefresh) failures else failures + 1,
        autoSignInBlocked = autoSignInBlocked || stopsAutoSignIn || problem == Problem.passwordRefused,
    )

    /** [asksUser]: ask about a much smaller answer (nothing changed yet). */
    data class Recorded(val connection: EduPageConnection, val asksUser: Boolean)

    /** A refresh that arrived; [applied]: what the database did with it. */
    fun recorded(result: EduPageRefresh.Result, applied: CalendarLinkApply, at: Instant): Recorded {
        // The sign-in failed whatever the database did with the answer (S5: the password is not sent again by itself).
        val start = copy(autoSignInBlocked = autoSignInBlocked || result.passwordRefused || result.stopAutoSignIn)
        return Recorded(
            when (applied) {
                CalendarLinkApply.applied -> start.succeeded(at, result.snapshot, result.selection).copy(problem = result.partsProblem)
                CalendarLinkApply.suspicious -> start.copy(lastAttempt = at)
                CalendarLinkApply.timetableDeleted -> start.failed(Problem.timetableDeleted, at)
                CalendarLinkApply.refused -> start.failed(Problem.refused, at)
            },
            asksUser = applied == CalendarLinkApply.suspicious,
        )
    }

    /** The user signed in again: a saved password may be tried again, and the session problem is gone. */
    fun signedIn(account: EduPageAccount, staySignedIn: Boolean): EduPageConnection = copy(
        account = account, staySignedIn = staySignedIn, autoSignInBlocked = false, failures = 0,
        problem = problem.takeUnless { it != null && (it.asksForSignIn || it == Problem.accountNoTimetable) },
    )

    /**
     * Signed out: the published timetable only (when the school publishes it). The grades, homework and tests that stay (Keep) are the user's own from
     * then on: the snapshot forgets them, so no later sync (Change Class, a new sign-in) removes them.
     */
    fun signedOut(): EduPageConnection = copy(
        account = null, staySignedIn = false, autoSignInBlocked = false, parts = parts - EduPageConnecting.signedInParts,
        previous = previous?.copy(grades = null, tasks = null, exams = null),
        problem = problem.takeUnless { it == Problem.sessionExpired || it == Problem.passwordRefused },
    )

    override fun toString(): String = "EduPageConnection(failures $failures, problem $problem)"

    override fun toJSON() = jsonObject(
        "school" to school, "selection" to selection, "account" to account, "parts" to parts, "staySignedIn" to staySignedIn,
        "autoSignInBlocked" to autoSignInBlocked, "lastSuccess" to lastSuccess, "lastAttempt" to lastAttempt, "failures" to failures, "problem" to problem,
        "previous" to previous,
    )

    companion object : JSONDecodable<EduPageConnection> {
        const val source = "edupage"

        override fun fromJSON(json: JSONValue) = EduPageConnection(
            json.need("school", EduPageSchool), json.need("selection", EduPageBase.Selection), json.opt("account", EduPageAccount),
            json.need("parts", Decode.set(Decode.enumeration<Part>())), json.need("staySignedIn", Decode.bool), json.opt("previous", SchoolSnapshot),
            json.opt("lastSuccess", Decode.instant), json.opt("lastAttempt", Decode.instant), json.need("autoSignInBlocked", Decode.bool),
            json.need("failures", Decode.int), json.opt("problem", Decode.enumeration<Problem>()),
        )

        private fun <T : JSONEncodable> none(part: SchoolPart<T>?): SchoolPart<T>? = part?.let { SchoolPart(emptyList()) }

        /**
         * What Delete applies to [previous] (confirmed by the user): the same scope with nothing in it, so every lesson, change, grade, task and exam that
         * came from EduPage goes, the past too; what the user made stays (planner rules).
         */
        fun emptied(previous: SchoolSnapshot): SchoolSnapshot =
            CalendarLinkFeed.emptied(previous).copy(changes = none(previous.changes), grades = none(previous.grades), tasks = none(previous.tasks))

        /** Without the grades, homework and tests (Sign Out with Delete, Change Class). */
        fun withoutSignedInParts(snapshot: SchoolSnapshot): SchoolSnapshot =
            snapshot.copy(grades = none(snapshot.grades), tasks = none(snapshot.tasks), exams = none(snapshot.exams))
    }
}

/** One refresh of a connection: the school's answers → the snapshot to apply. */
object EduPageRefresh {
    class Result(
        val snapshot: SchoolSnapshot,
        /** With the week of the cycle checked again. */
        val selection: EduPageBase.Selection,
        /** A new session when the saved password signed in again: the app stores it. */
        val newSession: EduPageSecret? = null,
        /** Applied, but with this problem to show (`signInForParts`: the session ended, only the published timetable was read). */
        val partsProblem: Problem? = null,
        /** EduPage refused the saved password on the way: the app deletes it and signs in by itself no more (S5). */
        val passwordRefused: Boolean = false,
        /**
         * The automatic sign-in brought no working session (a second factor, an unknown account, no answer, a fresh session dead on a page): no further
         * automatic sign-in until the user signs in, else the password would go every 6 hours (S5).
         */
        val stopAutoSignIn: Boolean = false,
    )

    /**
     * Nothing to apply. The other fields say what became of the automatic sign-in on the way, as in [Result]: a school that answers nothing after it must
     * not get the password at every wake-up.
     */
    class Failed(
        val problem: Problem, val newSession: EduPageSecret? = null, val passwordRefused: Boolean = false, val stopAutoSignIn: Boolean = false,
    ) : Exception(problem.name, null, false, false)

    /**
     * Reads the connection again. [session]: the stored one (null with an account = it is gone, read as an ended session). [savedLogin]: with "Stay
     * signed in", at most one new sign-in when the session ended (S5); never after it failed before (`autoSignInBlocked`), and never with a second
     * factor. Throws [Failed].
     */
    suspend fun run(
        connection: EduPageConnection, wire: EduPageWire, session: EduPageSecret?, savedLogin: EduPageLogin?, today: LocalDate,
        pause: kotlin.time.Duration = 250.milliseconds,
    ): Result {
        if (session != null || connection.account == null) try {
            return read(connection, wire, session, today, pause)
        } catch (error: Failed) {
            if (error.problem != Problem.sessionExpired || session == null) throw error
            // on to one new sign-in, else the published timetable
        }
        // The session ended, or it is gone from the secret store.
        var isRefused = false
        val account = connection.account
        val signsIn = savedLogin != null && account != null && connection.staySignedIn && !connection.autoSignInBlocked
        var fresh: EduPageSecret? = null
        if (signsIn) try {
            fresh = signInAgain(account, savedLogin, wire, pause)
            val result = read(connection, wire, fresh, today, pause, privateWithSession = Problem.accountNoTimetable)
            return Result(result.snapshot, result.selection, newSession = fresh)
        } catch (error: Failed) {
            // The sign-in worked, only the reading did not: the next refresh goes on with this session.
            if (fresh != null && error.problem != Problem.sessionExpired) throw Failed(error.problem, newSession = fresh)
            // Refused, a second factor, the account is gone, the fresh session is dead too, or no answer (the password may have arrived): on to the
            // published timetable, and no further sign-in without the user.
            isRefused = error.problem == Problem.passwordRefused
        }
        // The published timetable without the session; grades, homework and tests are not read, so they stay as they are.
        try {
            val result = read(connection.copy(parts = connection.parts - EduPageConnecting.signedInParts), wire, null, today, pause)
            return Result(result.snapshot, result.selection, partsProblem = Problem.signInForParts, passwordRefused = isRefused, stopAutoSignIn = signsIn)
        } catch (error: Failed) {
            val problem = if (error.problem != Problem.schoolPrivate) error.problem else if (isRefused) Problem.passwordRefused else Problem.sessionExpired
            throw Failed(problem, passwordRefused = isRefused, stopAutoSignIn = signsIn)
        }
    }

    /**
     * [privateWithSession]: what a session that still gets `asklogin` means (right after a new sign-in: the account has no access; otherwise the
     * session probably ended).
     */
    private suspend fun read(
        connection: EduPageConnection, wire: EduPageWire, session: EduPageSecret?, today: LocalDate, pause: kotlin.time.Duration,
        privateWithSession: Problem = Problem.sessionExpired,
    ): Result {
        val steps = EduPageConnecting(wire, EduPageFlow(connection.school, connection.selection, connection.parts), session, connection.account, pause)
        fun check() { steps.error?.let { throw Failed(Problem.of(it)) } }
        steps.readTimetable(today)
        check()
        when (steps.flow.step) {
            Step.SignInRequired -> throw Failed(if (session == null) Problem.schoolPrivate else privateWithSession)
            Step.NothingPublished -> throw Failed(Problem.nothingPublished)
            else -> if (steps.flow.selection == null) throw Failed(Problem.classNotFound)
        }
        val preview = steps.preview(today)
        check()
        return Result(preview!!.snapshot, steps.flow.selection!!)
    }

    /** The one automatic sign-in: the account of the connection, without a second factor. */
    private suspend fun signInAgain(account: EduPageAccount, login: EduPageLogin, wire: EduPageWire, pause: kotlin.time.Duration): EduPageSecret {
        val client = EduPageClient(account.school, wire, pause = pause)
        val accounts = try {
            EduPageSignIn.accounts(client.send(EduPageRequest.mobileLogin(account.school, login.name, login.password)))
        } catch (error: EduPageError) {
            throw Failed(Problem.of(error))
        }
        val found = accounts.firstOrNull { it.account.userID == account.userID && it.account.school == account.school }
        if (found == null || found.account.needsSecondFactor) throw Failed(Problem.sessionExpired)
        return found.session
    }
}
