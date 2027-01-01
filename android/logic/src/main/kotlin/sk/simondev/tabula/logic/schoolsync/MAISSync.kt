package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.mais.MAISChoice
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendarResult
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlan
import sk.simondev.tabula.core.schoolsync.SchoolSyncPlanner
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.logic.schoolsync.MAISConnection.Part
import sk.simondev.tabula.logic.schoolsync.MAISConnection.Status
import sk.simondev.tabula.logic.schoolsync.MAISConnection.StudentPart
import sk.simondev.tabula.logic.schoolsync.MAISConnection.TimetablePart
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * Keeps the MAIS connection up to date (SCHOOL_SYNC_MAIS §4, the rules of SCHOOL_SYNC §2/§5 and CALENDAR_LINKS §3). The decisions are [MAISRefresh]'s and
 * [MAISConnection]'s; this class reads the store, runs one operation at a time, applies with `applySchoolSync` and writes the state back. Never logs a
 * secret, a name or a page.
 *
 * Two independent parts: A, the public timetable (its own timetable, one per term); B, grades and exam dates after sign-in, into a timetable of the
 * student's ([StudentPart.into], chosen once). MAIS has no stored password: an ended session means "sign in again"; A goes on.
 *
 * Order of writes: the database reaches the disk, then the session (only with "Stay signed in"), then the connection file names the new snapshot as
 * `previous`. A session without a connection that wants it is deleted at the next start.
 *
 * Every function that returns text returns the catalog key of what went wrong, or null.
 */
class MAISSync(
    private val host: SchoolSyncHost, private val store: SchoolConnectionStore<MAISConnection>, scope: CoroutineScope,
    /** The bytes go through this: the network, or the made-up university of seed runs. */
    val wire: EduPageWire, private val io: CoroutineDispatcher = Dispatchers.IO, private val work: CoroutineDispatcher = Dispatchers.Default,
    val pause: Duration = 250.milliseconds,
) {
    /** What the timetable sheet hands over after its preview. */
    class TimetableConnected(
        val university: MAISUniversity, val choice: MAISChoice, val labels: List<String>, val name: String, val snapshot: SchoolSnapshot,
        val plannerPrevious: SchoolSnapshot?,
    )

    /** What the sign-in sheet hands over after its preview (the snapshot already filtered by switches and skipped subjects). */
    class StudentConnected(
        val university: MAISUniversity, val owner: String, val parts: Set<Part>, val staySignedIn: Boolean, val into: EntityID<Timetable>,
        val matches: Map<String, EntityID<Subject>>, val skipped: Set<String>,
        /** The subjects the student picked by hand on the subjects page (the planner's `corrected`). */
        val corrected: Set<String>,
        val snapshot: SchoolSnapshot, val session: EduPageSecret,
    )

    /** A much smaller answer waiting for Apply Anyway (memory only). A newer answer of the same part takes its place. */
    sealed interface Pending {
        class OfTimetable(val snapshot: SchoolSnapshot, val previous: SchoolSnapshot?) : Pending
        class OfStudent(val snapshot: SchoolSnapshot) : Pending
    }

    private val operations = ConnectionOperations(scope)
    private val connectionFlow = MutableStateFlow(MAISConnection())
    private val pendingFlow = MutableStateFlow<Pending?>(null)
    private val noticesFlow = MutableStateFlow(emptyList<LocalizedText>())
    private val elsewhereFlow = MutableStateFlow<EntityID<Timetable>?>(null)
    private val hasSessionFlow = MutableStateFlow(false)
    private val saving = Mutex()
    private var isLoaded = false
    /** The session without "Stay signed in" (S10): memory only, gone when the app ends. */
    private var memorySession: EduPageSecret? = null

    val connection: StateFlow<MAISConnection> = connectionFlow
    val isRefreshing: StateFlow<Boolean> = operations.isBusy
    val pending: StateFlow<Pending?> = pendingFlow
    /** Notices of the last grades refresh (memory only): rows left out, grades waiting for the next refresh. */
    val studentNotices: StateFlow<List<LocalizedText>> = noticesFlow
    /** After `connectedElsewhere` or a deleted target: the live timetable that holds the grades ("Keep Syncing There"). */
    val elsewhere: StateFlow<EntityID<Timetable>?> = elsewhereFlow
    /** A session to refresh with: without one, Settings offers Sign In (also after a network problem). */
    val hasSession: StateFlow<Boolean> = hasSessionFlow

    /** Reads the connection file once it can be read. */
    private suspend fun load() {
        host.load()
        if (isLoaded) return
        when (val loaded = withContext(io) { store.load() }) {
            SchoolConnectionStore.Loaded.None -> withContext(io) { store.forget() }   // a session without a connection (S11)
            is SchoolConnectionStore.Loaded.Connection -> {
                connectionFlow.value = loaded.connection
                // Killed between the session and the file: nothing wants this session.
                if (loaded.connection.student?.staySignedIn != true) withContext(io) { store.deleteSecret(sessionSecret) }
                hasSessionFlow.value = try { session() != null } catch (_: IOException) { true }
            }
            SchoolConnectionStore.Loaded.Unreadable -> return
        }
        isLoaded = true
    }

    /** The session of B: the store's with "Stay signed in", else memory's. Throws [IOException] when it cannot be read now. */
    private suspend fun session(): EduPageSecret? = when (connectionFlow.value.student?.staySignedIn) {
        null -> null
        false -> memorySession
        true -> withContext(io) { store.secret(sessionSecret)?.let(::EduPageSecret) }
    }

    /** Keeps the session where "Stay signed in" says (S9, S10). False when the store refused: then it is in memory. */
    private suspend fun keep(session: EduPageSecret?, stay: Boolean): Boolean {
        hasSessionFlow.value = session != null
        if (stay && session != null && withContext(io) { store.saveSecret(session.value, sessionSecret) }) {
            memorySession = null
            return true
        }
        memorySession = session
        withContext(io) { store.deleteSecret(sessionSecret) }
        return !stay || session == null
    }

    private suspend fun forgetSession() {
        memorySession = null
        hasSessionFlow.value = false
        withContext(io) { store.deleteSecrets() }
    }

    /** Debug builds' screenshot routes: a state without a request. */
    fun show(connection: MAISConnection, pending: Pending? = null, hasSession: Boolean = true) {
        isLoaded = true
        connectionFlow.value = connection
        pendingFlow.value = pending
        hasSessionFlow.value = hasSession
    }

    /** The connect sheets' requests: one operation with refreshes and the rest, never two at once. They stop with their caller; null when a leaving operation cut them. */
    suspend fun <T : Any> steps(body: suspend () -> T): T? = operations.steps { withContext(work) { body() } }

    // Connect

    /** Add as New / Replace from the timetable preview. Cancelling the caller counts until the change is applied; after that it is finished. */
    suspend fun connectTimetable(result: TimetableConnected, replacing: EntityID<Timetable>?): String? {
        val sheet = currentCoroutineContext().job
        return operations.run {
            load()
            if (!sheet.isActive) return@run null
            if (host.database == null) return@run "share.preview.error.apply"
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            if (replacing != null && !host.backUp(backupLabel)) return@run "settings.backup.error.copyFailed"
            if (!sheet.isActive) return@run null
            // After Delete the timetable is still there with nothing of the school in it: everything comes back.
            val known = previousForConnecting(result.plannerPrevious, result.snapshot, host.database, host.today)
            if (applyTimetable(known, result.snapshot, replacing, confirmed = true) != CalendarLinkApply.applied) return@run MAISProblem.refused.l10nKey
            if (!host.flush()) return@run "mais.error.save"
            val part = TimetablePart(result.university, result.choice, result.labels, result.name, result.snapshot.keepingUnread(result.plannerPrevious), Status(host.now))
            if (pendingFlow.value is Pending.OfTimetable) pendingFlow.value = null
            if (!persist(connectionFlow.value.copy(timetable = part))) return@run "mais.error.save"
            // The grades' timetable was replaced: a refresh finds where they are now, for Keep Syncing There.
            if (replacing != null && connectionFlow.value.student?.into == replacing) refreshStudent(manual = true)
            null
        }
    }

    /** Add in the sign-in sheet: the grades and exam dates into the chosen timetable. Cancelling the caller counts until the change is applied. */
    suspend fun connectStudent(result: StudentConnected): String? {
        val sheet = currentCoroutineContext().job
        return operations.run {
            load()
            if (!sheet.isActive) return@run null
            val applied = applyInto(null, result.snapshot, result.into, result.matches, result.corrected, confirmed = true, isConnecting = true)
            if (applied.result != CalendarLinkApply.applied) return@run applied.problem.l10nKey
            if (!host.flush()) return@run "mais.error.save"
            // The session only now: the owner was confirmed and the data is in. A refusing store keeps it in memory.
            val isStored = keep(result.session, result.staySignedIn)
            val part = StudentPart(
                result.university, result.owner, result.parts, result.staySignedIn && isStored, result.into, result.matches, result.skipped, result.snapshot,
                Status(host.now),
            ).applied(applied.plan!!)
            if (pendingFlow.value is Pending.OfStudent) pendingFlow.value = null
            if (!persist(connectionFlow.value.copy(student = part))) return@run "mais.error.save"
            if (isStored) null else "mais.error.keychain"
        }
    }

    /**
     * Sign In on the connected part after the session ended: a refresh of the grades part only, with the new session. It is stored only when every page was the
     * connected student's (S15); else the problem is returned. The requests stop with the caller.
     */
    suspend fun signedInAgain(session: EduPageSecret): String? {
        val sheet = currentCoroutineContext().job
        operations.run { load() }
        val start = connectionFlow.value.student ?: return null
        val today = host.today
        val outcome = operations.steps { withContext(work) { attempt { MAISRefresh.student(start, wire, session, today, pause) } } } ?: return null
        return operations.run { if (sheet.isActive) studentArrived(start, outcome, session, isSigningIn = true) else null }
    }

    // Refresh

    /** App opened, background work ([manual] false: only what is due, and never behind another operation); pull or Refresh Now (true). Both parts, one after the other. */
    suspend fun refresh(manual: Boolean): String? {
        if (!manual && operations.isBusy.value) return null
        val timetable = operations.run { refreshTimetable(manual) }
        val student = operations.run { refreshStudent(manual) }
        return timetable ?: student
    }

    /** What the requests brought; [value] null = nothing was asked (both switches off). */
    private sealed interface Outcome<out T> {
        class Arrived<T>(val value: T?) : Outcome<T>
        class Failed(val problem: MAISProblem) : Outcome<Nothing>
    }

    private suspend fun <T> attempt(read: suspend () -> T?): Outcome<T> = try {
        Outcome.Arrived(read())
    } catch (error: MAISProblem.Failed) {
        Outcome.Failed(error.problem)
    } catch (error: RuntimeException) {   // what a strange page may trip: a refresh at every start must never crash the app
        if (error is CancellationException) throw error
        Outcome.Failed(MAISProblem.pageChanged)
    }

    private fun mayRefresh(status: Status, manual: Boolean) = host.database != null && !host.isReadOnly && (manual || status.isDue(host.now))

    private suspend fun refreshTimetable(manual: Boolean): String? {
        load()
        val start = connectionFlow.value.timetable
        if (start == null || !mayRefresh(start.status, manual)) return null
        val today = host.today
        val database = host.database
        // Null: cut, because it is being removed.
        return when (val outcome = operations.request { withContext(work) { attempt { MAISRefresh.timetable(start, wire, today, database, pause) } } }) {
            null -> null
            is Outcome.Failed -> failed(start, outcome.problem)
            is Outcome.Arrived -> timetableArrived(start, outcome.value!!)
        }
    }

    private suspend fun timetableArrived(start: TimetablePart, result: ICSSchoolCalendarResult): String? {
        if (pendingFlow.value is Pending.OfTimetable) pendingFlow.value = null   // a newer answer: the unanswered question is never applied over it
        return when (applyTimetable(result.plannerPrevious, result.snapshot, null, confirmed = false)) {
            CalendarLinkApply.applied -> {
                if (!host.flush()) return MAISProblem.refused.l10nKey   // the next refresh repeats it
                persist(start.copy(previous = result.snapshot.keepingUnread(result.plannerPrevious), status = Status(host.now)))
                null
            }
            CalendarLinkApply.suspicious -> {
                pendingFlow.value = Pending.OfTimetable(result.snapshot, result.plannerPrevious)
                persist(start.copy(status = start.status.copy(lastAttempt = host.now)))
                start.status.problem?.l10nKey
            }
            CalendarLinkApply.timetableDeleted -> failed(start, MAISProblem.timetableDeleted)
            CalendarLinkApply.refused -> failed(start, MAISProblem.refused)
        }
    }

    private suspend fun failed(part: TimetablePart, problem: MAISProblem): String? {
        val status = part.status.failed(problem, host.now, host.isAppActive) ?: return null
        persist(part.copy(status = status))
        return problem.l10nKey
    }

    private suspend fun refreshStudent(manual: Boolean): String? {
        load()
        val start = connectionFlow.value.student
        if (start == null || !mayRefresh(start.status, manual)) return null
        val session = try {
            session()
        } catch (_: IOException) {
            return if (manual) failed(start, MAISProblem.unreachable) else null   // next time; not an ended session
        }
        val today = host.today
        val outcome = operations.request { withContext(work) { attempt { MAISRefresh.student(start, wire, session, today, pause) } } } ?: return null
        // A switch may have changed meanwhile; the answer belongs to what was asked, the rest stays as it is now.
        return studentArrived(start, outcome, session, isSigningIn = false)
    }

    private suspend fun studentArrived(start: StudentPart, outcome: Outcome<MAISRefresh.StudentResult>, asked: EduPageSecret?, isSigningIn: Boolean): String? {
        val now = connectionFlow.value.student
        if (now == null || now.scope != start.scope) return null   // signed out or another student meanwhile
        val result = when (outcome) {
            is Outcome.Failed -> {
                // Never tried again by itself (S5); another person's session is dropped at once (S15).
                if (outcome.problem == MAISProblem.sessionExpired || outcome.problem == MAISProblem.notYourData) forgetSession()
                return failed(now, outcome.problem)
            }
            is Outcome.Arrived -> outcome.value ?: return null   // both switches off: nothing was asked, no session went anywhere
        }
        if (pendingFlow.value is Pending.OfStudent) pendingFlow.value = null   // a newer answer: the unanswered question is never applied over it
        // Every page was the student's: the session is kept whatever the database does with the answer (a deleted target, another timetable, a refused write),
        // so Keep Syncing There needs no second sign-in.
        val session = result.session ?: asked
        if (session != null && (isSigningIn || session.value != asked?.value)) keep(session, now.staySignedIn)
        noticesFlow.value = result.texts
        val applied = applyInto(now.previous, result.snapshot, now.into, now.matches, now.corrected, confirmed = false)
        return when (applied.result) {
            CalendarLinkApply.applied -> {
                if (!host.flush()) return MAISProblem.refused.l10nKey
                persist(now.copy(previous = result.snapshot.keepingUnread(now.previous), status = Status(host.now)).applied(applied.plan!!))
                null
            }
            CalendarLinkApply.suspicious -> {
                pendingFlow.value = Pending.OfStudent(result.snapshot)
                // The session worked: an ended one is no problem any more (Sign In would start again and again).
                persist(now.copy(status = now.status.copy(lastAttempt = host.now, failures = 0, problem = null)))
                null
            }
            CalendarLinkApply.timetableDeleted, CalendarLinkApply.refused -> failed(now, applied.problem)
        }
    }

    private suspend fun failed(part: StudentPart, problem: MAISProblem): String? {
        val status = part.status.failed(problem, host.now, host.isAppActive) ?: return null
        persist(part.copy(status = status))
        return problem.l10nKey
    }

    /** The question about a much smaller answer: the user applies it anyway. Only the answer that waited at the tap. */
    suspend fun applyPending(): String? {
        val asked = pendingFlow.value
        return operations.run {
            if (asked == null || pendingFlow.value !== asked) return@run null
            pendingFlow.value = null
            when (asked) {
                is Pending.OfTimetable -> {
                    val part = connectionFlow.value.timetable ?: return@run "share.preview.error.apply"
                    val result = applyTimetable(asked.previous, asked.snapshot, null, confirmed = true)
                    if (result != CalendarLinkApply.applied || !host.flush()) return@run MAISProblem.refused.l10nKey
                    persist(part.copy(previous = asked.snapshot.keepingUnread(asked.previous), status = Status(host.now)))
                }
                is Pending.OfStudent -> {
                    val part = connectionFlow.value.student ?: return@run "share.preview.error.apply"
                    val applied = applyInto(part.previous, asked.snapshot, part.into, part.matches, part.corrected, confirmed = true)
                    if (applied.result != CalendarLinkApply.applied || !host.flush()) return@run applied.problem.l10nKey
                    persist(part.copy(previous = asked.snapshot.keepingUnread(part.previous), status = Status(host.now)).applied(applied.plan!!))
                }
            }
            null
        }
    }

    fun dismissPending() { pendingFlow.value = null }

    // Settings

    /** A switch of "What Is Synced": the next refresh reads accordingly (a part turned off changes nothing in what is there). */
    suspend fun setPart(part: Part, isOn: Boolean) {
        val student = connectionFlow.value.student ?: return
        persist(student.copy(parts = if (isOn) student.parts + part else student.parts - part))
    }

    /** "Stay Signed In": on moves the session from memory to the store; off deletes it there and keeps it in memory. A refusing store keeps the switch off. */
    suspend fun setStaySignedIn(isOn: Boolean): String? = operations.run {
        val student = connectionFlow.value.student
        if (student == null || student.staySignedIn == isOn) return@run null
        val current = try { session() } catch (_: IOException) { null }
        val isStored = keep(current, isOn)
        persist(student.copy(staySignedIn = isOn && isStored))
        if (isStored) null else "mais.error.keychainStay"
    }

    /**
     * The subject list changed in Settings: applied at once from the last snapshot (no request), so the imported grades move to the chosen subject; a skipped
     * subject's grades and exams go.
     */
    suspend fun setSubjects(matches: Map<String, EntityID<Subject>>, skipped: Set<String>): String? = operations.run {
        val student = connectionFlow.value.student
        val previous = student?.previous ?: return@run null
        val current = StudentPart.filtered(previous, Part.entries.toSet(), skipped)
        // The pick is kept in the file first: if this run fails, the next refresh still carries it as `corrected`.
        val part = student.picked(matches, skipped)
        persist(part)
        val applied = applyInto(previous, current, part.into, part.matches, part.corrected, confirmed = true)
        if (applied.result != CalendarLinkApply.applied || !host.flush()) return@run applied.problem.l10nKey
        persist(part.copy(previous = current).applied(applied.plan!!))
        null
    }

    /**
     * `connectedElsewhere` or a deleted target, "Keep Syncing There": the connection follows the timetable that already holds its items
     * (`SchoolSyncPlanner.connectedTimetable`), then a refresh of the grades part.
     */
    suspend fun keepSyncing(into: EntityID<Timetable>): String? = operations.run {
        val student = connectionFlow.value.student
        if (student != null && student.into != into) persist(student.copy(into = into, status = student.status.copy(problem = null)))
        refreshStudent(manual = true)
    }

    /** After a restart [elsewhere] is empty: found again from the last answer when the page opens with that problem. */
    fun locateElsewhere() {
        val student = connectionFlow.value.student ?: return
        if (elsewhereFlow.value != null || student.status.problem != MAISProblem.connectedElsewhere && student.status.problem != MAISProblem.timetableDeleted) return
        val previous = student.previous ?: return
        elsewhereFlow.value = SchoolSyncPlanner.connectedTimetable(previous, previous, host.database ?: return)
    }

    // Leaving

    /**
     * Sign Out, offline and at once (S22): the session goes first. [deleteData]: the grades and exam dates from MAIS go too (texts cleared); the student's own
     * subjects are never changed. The timetable part stays. A deletion that is not on the disk keeps the part, so it can be tried again.
     */
    suspend fun signOut(deleteData: Boolean): String? {
        memorySession = null
        hasSessionFlow.value = false
        return operations.run(leaves = true) {
            load()
            forgetSession()
            val part = connectionFlow.value.student ?: return@run null
            val previous = part.previous
            if (deleteData && previous != null) {
                val applied = applyInto(previous, StudentPart.emptied(previous), part.into, part.matches, emptySet(), confirmed = true)
                deleted(applied.result)?.let { return@run it }
            }
            if (pendingFlow.value is Pending.OfStudent) pendingFlow.value = null
            noticesFlow.value = emptyList()
            persist(connectionFlow.value.copy(student = null))
            null
        }
    }

    /**
     * Remove the timetable part (S23): [deleteLessons] removes everything that came from the portal; what the user made and the backup made before "Replace"
     * stay. A refused change, or one that is not on the disk, shows its error and keeps the part.
     */
    suspend fun removeTimetable(deleteLessons: Boolean): String? = operations.run(leaves = true) {
        load()
        val previous = (connectionFlow.value.timetable ?: return@run null).previous
        if (deleteLessons && previous != null) deleted(host.apply(DatabaseMutation.deleteSchoolData(previous, host.today)))?.let { return@run it }
        if (pendingFlow.value is Pending.OfTimetable) pendingFlow.value = null
        persist(connectionFlow.value.copy(timetable = null))
        null
    }

    private suspend fun deleted(result: CalendarLinkApply): String? =
        if (!CalendarLinkPolicy.mayForget(result)) "share.preview.error.apply" else if (!host.flush()) "school.delete.error.save" else null

    // Database

    /** [plan]: what the change does (its `subjectMatches` and `unmatchedSubjects` are what the connection keeps); null when it was refused. */
    private class Applied(val result: CalendarLinkApply, val problem: MAISProblem, val plan: SchoolSyncPlan?)

    /** Grades and exam dates into the student's timetable. [corrected]: the school subjects whose match the student changed by hand. */
    private fun applyInto(
        previous: SchoolSnapshot?, current: SchoolSnapshot, into: EntityID<Timetable>, matches: Map<String, EntityID<Subject>>, corrected: Set<String>, confirmed: Boolean,
        isConnecting: Boolean = false,
    ): Applied {
        val database = host.database ?: return Applied(CalendarLinkApply.refused, MAISProblem.refused, null)
        var problem = MAISProblem.refused
        val plan = try {
            SchoolSyncPlanner.planInto(into, previous, current, if (isConnecting) database.forConnecting(current) else database, matches, corrected, confirmed = true, host.today)
        } catch (error: SchoolSyncError) {
            if (error == SchoolSyncError.ConnectedElsewhere) problem = MAISProblem.connectedElsewhere
            if (error == SchoolSyncError.TimetableDeleted) problem = MAISProblem.timetableDeleted
            null
        }
        val result = host.apply(DatabaseMutation.applySchoolSyncInto(into, previous, current, matches, corrected, confirmed, host.today, isConnecting))
        // Where the items already are, for "Keep Syncing There".
        if (problem != MAISProblem.refused) elsewhereFlow.value = SchoolSyncPlanner.connectedTimetable(previous, current, database)
        else if (result == CalendarLinkApply.applied) elsewhereFlow.value = null
        return Applied(result, problem, plan)
    }

    /** What the portal sent, into the timetable part (connect, refresh, Apply Anyway). */
    private fun applyTimetable(previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: EntityID<Timetable>?, confirmed: Boolean): CalendarLinkApply =
        host.apply(DatabaseMutation.applySchoolSync(previous, current, replacing, confirmed, host.today))

    // Store

    private suspend fun persist(part: TimetablePart): Boolean = persist(connectionFlow.value.copy(timetable = part))
    private suspend fun persist(part: StudentPart): Boolean = persist(connectionFlow.value.copy(student = part))

    /** The file, or none when both parts are gone (the session goes with the student part). False = not on the disk; the next refresh writes it again. */
    private suspend fun persist(updated: MAISConnection): Boolean {
        connectionFlow.value = updated
        isLoaded = true
        if (updated.student == null) forgetSession()
        return saving.withLock {
            val connection = connectionFlow.value
            withContext(io) {
                try {
                    if (connection.isEmpty) store.forget() else store.save(connection)
                    true
                } catch (_: IOException) {
                    false
                }
            }
        }
    }

    companion object {
        private const val sessionSecret = "session"
        /** The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here. */
        const val backupLabel = "mais"
    }
}
