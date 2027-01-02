package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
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
import sk.simondev.tabula.core.ais.AISSnapshot
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.logic.schoolsync.AISConnection.Status
import sk.simondev.tabula.logic.schoolsync.AISConnection.StudentPart
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * Keeps the AIS connection up to date (SCHOOL_SYNC_AIS §6, SCHOOL_SYNC §2/§5, CALENDAR_LINKS §3). The decisions are [AISRefresh]'s, [AISConnection]'s and
 * [AISClient]'s; this class reads the store, runs one operation at a time, applies with `applySchoolSync` and writes the state back. Never logs a secret, a person
 * or an answer. MAIS's pattern ([MAISSync]), with one sign-in for both parts.
 *
 * Order of writes: the database reaches the disk, then the session (only with "Stay signed in"), then the connection file. A session without a connection that
 * wants it is deleted at the next start. Every function that returns text returns the catalog key of what went wrong, or null.
 */
class AISSync(
    private val host: SchoolSyncHost, private val store: SchoolConnectionStore<AISConnection>, scope: CoroutineScope,
    /** The university of a connection file: only from the app's own list (S2); debug builds add the made-up ones. */
    val known: (id: String) -> AISUniversity? = AISUniversity::named,
    private val io: CoroutineDispatcher = Dispatchers.IO, private val work: CoroutineDispatcher = Dispatchers.Default,
    private val makeClient: (AISUniversity, AISPacer) -> AISClient,
) {
    /** What the connect sheet hands over after its preview. */
    class Connected(
        val university: AISUniversity, val study: AISStudy, val name: String, val staySignedIn: Boolean, val parts: Set<AISPart>, val weeks: AISWeeks?,
        val timetable: SchoolSnapshot?, val replacing: EntityID<Timetable>?,
        /** Already filtered by the switches and skipped subjects. */
        val student: SchoolSnapshot?,
        /** Null: into the timetable connected now. */
        val into: EntityID<Timetable>?,
        val matches: Map<String, EntityID<Subject>>, val skipped: Set<String>, val corrected: Set<String>, val session: EduPageSecret,
    )

    /** A much smaller answer waiting for Apply Anyway (memory only). A newer answer of the same part takes its place. */
    sealed interface Pending {
        class OfTimetable(val snapshot: SchoolSnapshot, val previous: SchoolSnapshot) : Pending
        class OfStudent(val snapshot: SchoolSnapshot) : Pending
    }

    private val operations = ConnectionOperations(scope)
    private val connectionFlow = MutableStateFlow<AISConnection?>(null)
    private val pendingFlow = MutableStateFlow<Pending?>(null)
    private val elsewhereFlow = MutableStateFlow<EntityID<Timetable>?>(null)
    private val hasSessionFlow = MutableStateFlow(false)
    private val saving = Mutex()
    private var isLoaded = false
    /** One pacing per university for the app's run: it spans the connect sheet and every refresh. */
    private val pacers = HashMap<String, AISPacer>()
    /** The connection's client per university: its session and token (memory only). */
    private val clients = HashMap<String, AISClient>()
    /** The session without "Stay signed in" (S10): memory only, gone when the app ends. */
    private var memorySession: EduPageSecret? = null
    /** Answers of a refresh that needs the odd-week answer (memory only). */
    private var held: AISAnswers? = null

    val connection: StateFlow<AISConnection?> = connectionFlow
    val isRefreshing: StateFlow<Boolean> = operations.isBusy
    val pending: StateFlow<Pending?> = pendingFlow
    /** After `connectedElsewhere` or a deleted target: the live timetable that holds the grades ("Keep Syncing There"). */
    val elsewhere: StateFlow<EntityID<Timetable>?> = elsewhereFlow
    val hasSession: StateFlow<Boolean> = hasSessionFlow

    private fun pacer(university: AISUniversity) = pacers.getOrPut(university.id, ::AISPacer)
    internal fun client(university: AISUniversity): AISClient = clients.getOrPut(university.id) { makeClient(university, pacer(university)) }
    /** A connect sheet's own: a refresh meanwhile never touches its session, nor the sheet the connection's. */
    fun sheetClient(university: AISUniversity): AISClient = makeClient(university, pacer(university))

    /** Reads the connection file once it can be read. */
    private suspend fun load() {
        host.load()
        if (isLoaded) return
        when (val loaded = withContext(io) { store.load() }) {
            SchoolConnectionStore.Loaded.None -> withContext(io) { store.forget() }   // a session without a connection (S11)
            is SchoolConnectionStore.Loaded.Connection -> {
                connectionFlow.value = loaded.connection
                if (!loaded.connection.staySignedIn) withContext(io) { store.deleteSecrets() }   // killed between the session and the file
                hasSessionFlow.value = try { session() != null } catch (_: IOException) { true }
            }
            SchoolConnectionStore.Loaded.Unreadable -> return
        }
        isLoaded = true
    }

    /** Throws [IOException] when it cannot be read now. */
    private suspend fun session(): EduPageSecret? = when (connectionFlow.value?.staySignedIn) {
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
        for (client in clients.values) client.use(null)
        withContext(io) { store.deleteSecrets() }
    }

    /** Debug builds' screenshot routes: a state without a request. */
    fun show(connection: AISConnection, hasSession: Boolean = true) {
        isLoaded = true
        connectionFlow.value = connection
        hasSessionFlow.value = hasSession
    }

    /** The connect sheet's requests: one operation with refreshes and the rest, never two at once. They stop with their caller; null when Sign Out cut them. */
    suspend fun <T : Any> steps(body: suspend () -> T): T? = operations.steps { withContext(work) { body() } }

    // Connect

    /**
     * Add as New, Replace or Add from the preview: the timetable, then grades and exam dates. When only these fail, the connection keeps the lessons without
     * them and the problem is returned. Cancelling the caller counts until the first change is applied.
     */
    suspend fun connect(result: Connected): String? {
        val sheet = currentCoroutineContext().job
        return operations.run {
            load()
            if (!sheet.isActive) return@run null
            val database = host.database ?: return@run AISProblem.refused.l10nKey
            // The automatic copy comes first; no copy → nothing is replaced.
            if (result.timetable != null && result.replacing != null && !host.backUp(backupLabel)) return@run "settings.backup.error.copyFailed"
            if (!sheet.isActive) return@run null
            var timetable: SchoolSnapshot? = null
            if (result.timetable != null) {
                val previous = previousForConnecting(null, result.timetable, database, host.today)
                if (applyTimetable(previous, result.timetable, result.replacing, confirmed = true) != CalendarLinkApply.applied) return@run AISProblem.refused.l10nKey
                timetable = result.timetable.keepingUnread(previous)
            }
            var student: StudentPart? = null
            var problem: String? = null
            if (result.student != null) {
                val into = result.into ?: timetable?.let { SchoolSyncPlanner.timetableID(it.source, it.scope) } ?: return@run AISProblem.timetableDeleted.l10nKey
                val applied = applyInto(null, result.student, into, result.matches, result.corrected, confirmed = true, isConnecting = true)
                if (applied.result == CalendarLinkApply.applied) student = StudentPart(into, result.matches, result.skipped, result.student.keepingUnread(null)).applied(applied.plan!!)
                else {
                    problem = applied.problem.l10nKey
                    if (timetable == null) return@run problem   // nothing applied at all: no connection
                }
            }
            if (!host.flush()) return@run "mais.error.save"
            val isStored = keep(result.session, result.staySignedIn)
            held = null
            pendingFlow.value = null
            val connection = AISConnection(
                result.university.id, result.study.id, result.study.name, result.name, result.staySignedIn && isStored, result.parts, result.weeks, timetable, student,
                Status(host.now),
            )
            if (!persist(connection)) return@run "mais.error.save"
            problem ?: if (isStored) null else "mais.error.keychain"
        }
    }

    /**
     * Sign In on the connection after the session ended: a refresh with the new session. It is stored only when the proof read named the stored person; else the
     * problem is returned. The requests stop with the caller.
     */
    suspend fun signedInAgain(session: EduPageSecret): String? {
        val sheet = currentCoroutineContext().job
        operations.run { load() }
        val start = connectionFlow.value ?: return null
        val university = known(start.universityID) ?: return null
        val client = client(university)
        client.use(session)
        val today = host.today
        try {
            val outcome = operations.steps { withContext(work) { attempt { AISRefresh.read(start, client, today) } } } ?: return null
            return operations.run { if (sheet.isActive) arrived(start, university, outcome, session, isSigningIn = true) else null }
        } finally {
            if (!hasSessionFlow.value) client.use(null)   // failed or cancelled (S6)
        }
    }

    // Refresh

    /** App opened, background work ([manual] false: only when due, and never behind another operation); pull or Refresh Now (true). */
    suspend fun refresh(manual: Boolean): String? = if (!manual && operations.isBusy.value) null else operations.run { performRefresh(manual) }

    private sealed interface Outcome {
        class Arrived(val answers: AISAnswers) : Outcome
        class Failed(val failure: AISFailure) : Outcome
    }

    private suspend fun attempt(read: suspend () -> AISAnswers): Outcome = try {
        Outcome.Arrived(read())
    } catch (failure: AISFailure) {
        Outcome.Failed(failure)
    } catch (error: RuntimeException) {   // what a strange answer may trip: a refresh at every start must never crash the app
        if (error is CancellationException) throw error
        Outcome.Failed(AISFailure(AISProblem.unexpectedAnswer))
    }

    private suspend fun performRefresh(manual: Boolean): String? {
        load()
        val start = connectionFlow.value ?: return null
        val university = known(start.universityID) ?: return null
        if (host.database == null || host.isReadOnly || !manual && !start.status.isDue(host.now)) return null
        if (start.readParts.isEmpty()) return null   // every switch off: nothing is asked
        val session = try {
            session()
        } catch (_: IOException) {
            return if (manual) failed(start, AISFailure(AISProblem.unreachable)) else null   // next time; not an ended session
        }
        val client = client(university)
        client.use(session)
        val today = host.today
        val outcome = operations.request { withContext(work) { attempt { AISRefresh.read(start, client, today) } } } ?: return null   // cut by Sign Out
        return arrived(start, university, outcome, session, isSigningIn = false)
    }

    private suspend fun arrived(start: AISConnection, university: AISUniversity, outcome: Outcome, asked: EduPageSecret?, isSigningIn: Boolean): String? {
        val now = connectionFlow.value
        if (now == null || now.person != start.person || now.universityID != start.universityID) return null   // signed out or another study meanwhile
        val answers = when (outcome) {
            is Outcome.Failed -> {
                // Never tried again by itself (S5); another person's session is dropped at once (S15).
                if (outcome.failure.problem == AISProblem.sessionExpired || outcome.failure.problem == AISProblem.wrongPerson) forgetSession()
                return failed(now, outcome.failure)
            }
            is Outcome.Arrived -> outcome.answers
        }
        // The proof read named the stored person: the session is kept whatever becomes of the answers.
        val session = client(university).cookie ?: asked
        if (session != null && (isSigningIn || session.value != asked?.value)) keep(session, now.staySignedIn)
        return apply(now, university, answers)
    }

    /** Decodes [answers] and applies them: the timetable, then grades and exam dates. */
    private suspend fun apply(now: AISConnection, university: AISUniversity, answers: AISAnswers): String? {
        held = null
        val today = host.today
        val result = try {
            withContext(work) { AISRefresh.decode(answers, now, university, today) }
        } catch (failure: AISFailure) {
            if (failure.problem == AISProblem.weekParityNeeded) held = answers
            return failed(now, failure)
        } catch (error: RuntimeException) {
            if (error is CancellationException) throw error
            return failed(now, AISFailure(AISProblem.unexpectedAnswer))
        }
        var updated = now.copy(weeks = now.weeks?.kept(result.weekTerm))
        var problem: AISProblem? = null
        // A newer answer: the unanswered question of that part is never applied over it. One about a timetable that was not read (its 15 minutes) stays.
        if (result.timetable != null && pendingFlow.value is Pending.OfTimetable || result.student != null && pendingFlow.value is Pending.OfStudent) pendingFlow.value = null
        if (result.timetable != null && now.timetable != null) when (applyTimetable(now.timetable, result.timetable, null, confirmed = false)) {
            CalendarLinkApply.applied -> updated = updated.copy(timetable = result.timetable.keepingUnread(now.timetable))
            CalendarLinkApply.suspicious -> pendingFlow.value = Pending.OfTimetable(result.timetable, now.timetable)
            CalendarLinkApply.timetableDeleted -> problem = AISProblem.timetableDeleted
            CalendarLinkApply.refused -> problem = AISProblem.refused
        }
        if (result.student != null && now.student != null) {
            val part = now.student
            val current = AISConnection.filtered(AISSnapshot.carryingCredits(result.student, part.previous), now.parts, part.skipped)
            val applied = applyInto(part.previous, current, part.into, part.matches, part.corrected, confirmed = false)
            when (applied.result) {
                CalendarLinkApply.applied -> updated = updated.copy(student = part.copy(previous = current.keepingUnread(part.previous)).applied(applied.plan!!))
                CalendarLinkApply.suspicious -> if (pendingFlow.value == null) pendingFlow.value = Pending.OfStudent(current)   // one question at a time; the next refresh asks again
                CalendarLinkApply.timetableDeleted, CalendarLinkApply.refused -> problem = problem ?: applied.problem
            }
        }
        if (!host.flush()) return AISProblem.refused.l10nKey   // the next refresh repeats it
        // The switches may have changed meanwhile.
        val latest = connectionFlow.value ?: return null
        persist(
            updated.copy(
                parts = latest.parts,
                status = if (problem != null) now.status.failed(problem, host.now)!! else if (pendingFlow.value != null) now.status.asked(host.now) else Status(host.now),
                reportFields = if (problem == null && pendingFlow.value == null) emptyList() else now.reportFields,
            ),
        )
        return problem?.l10nKey
    }

    private suspend fun failed(connection: AISConnection, failure: AISFailure): String? {
        val status = connection.status.failed(failure.problem, host.now, host.isAppActive) ?: return null
        persist(connection.copy(status = status, reportFields = if (failure.problem == AISProblem.unexpectedAnswer) failure.fields else connection.reportFields))
        return failure.problem.l10nKey
    }

    /** The odd-week question of a refresh is answered: the held answers are decoded again (no request); after a restart a refresh asks the university. */
    suspend fun answerWeeks(weeks: AISWeeks): String? = operations.run {
        load()
        val current = connectionFlow.value ?: return@run null
        val updated = current.copy(weeks = weeks, status = if (current.status.problem == AISProblem.weekParityNeeded) current.status.copy(problem = null) else current.status)
        persist(updated)
        val answers = held
        val university = known(updated.universityID)
        if (answers != null && university != null) apply(updated, university, answers) else performRefresh(manual = true)
    }

    /** The question about a much smaller answer: the user applies it anyway. Only the answer that waited at the tap. */
    suspend fun applyPending(): String? {
        val asked = pendingFlow.value
        return operations.run {
            val connection = connectionFlow.value
            if (asked == null || pendingFlow.value !== asked || connection == null) return@run null
            pendingFlow.value = null
            val updated = when (asked) {
                is Pending.OfTimetable -> {
                    val result = applyTimetable(asked.previous, asked.snapshot, null, confirmed = true)
                    if (result != CalendarLinkApply.applied || !host.flush()) return@run AISProblem.refused.l10nKey
                    connection.copy(timetable = asked.snapshot.keepingUnread(asked.previous))
                }
                is Pending.OfStudent -> {
                    val part = connection.student ?: return@run null
                    val applied = applyInto(part.previous, asked.snapshot, part.into, part.matches, part.corrected, confirmed = true)
                    if (applied.result != CalendarLinkApply.applied || !host.flush()) return@run applied.problem.l10nKey
                    connection.copy(student = part.copy(previous = asked.snapshot.keepingUnread(part.previous)).applied(applied.plan!!))
                }
            }
            persist(updated.copy(status = Status(host.now)))
            null
        }
    }

    fun dismissPending() { pendingFlow.value = null }

    // Settings

    /** A switch of what is synced: the next refresh reads accordingly (a part turned off changes nothing in what is there). */
    suspend fun setPart(part: AISPart, isOn: Boolean) {
        val connection = connectionFlow.value ?: return
        persist(connection.copy(parts = if (isOn) connection.parts + part else connection.parts - part))
    }

    /** "Stay Signed In": on moves the session from memory to the store; off deletes it there and keeps it in memory. A refusing store keeps the switch off. */
    suspend fun setStaySignedIn(isOn: Boolean): String? = operations.run {
        val connection = connectionFlow.value
        if (connection == null || connection.staySignedIn == isOn) return@run null
        val current = try { session() } catch (_: IOException) { null }
        val isStored = keep(current, isOn)
        persist(connection.copy(staySignedIn = isOn && isStored))
        if (isStored) null else "mais.error.keychainStay"
    }

    /** The subject list changed in Settings: applied at once from the last snapshot (no request). The pick is kept in the file first: a failed run is carried on. */
    suspend fun setSubjects(matches: Map<String, EntityID<Subject>>, skipped: Set<String>): String? = operations.run {
        val connection = connectionFlow.value
        val previous = connection?.student?.previous ?: return@run null
        val current = AISConnection.filtered(previous, AISPart.entries.toSet(), skipped)
        val part = connection.student.picked(matches, skipped)
        persist(connection.copy(student = part))
        val applied = applyInto(previous, current, part.into, part.matches, part.corrected, confirmed = true)
        if (applied.result != CalendarLinkApply.applied || !host.flush()) return@run applied.problem.l10nKey
        persist(connection.copy(student = part.copy(previous = current).applied(applied.plan!!)))
        null
    }

    /** `connectedElsewhere` or a deleted target, "Keep Syncing There": the grades follow the timetable that already holds them, then a refresh. */
    suspend fun keepSyncing(into: EntityID<Timetable>): String? = operations.run {
        val connection = connectionFlow.value ?: return@run null
        if (connection.student != null && connection.student.into != into)
            persist(connection.copy(student = connection.student.copy(into = into), status = connection.status.copy(problem = null)))
        performRefresh(manual = true)
    }

    /** After a restart [elsewhere] is empty: found again from the last answer when the page opens with that problem. */
    fun locateElsewhere() {
        val connection = connectionFlow.value ?: return
        if (elsewhereFlow.value != null || connection.status.problem != AISProblem.connectedElsewhere && connection.status.problem != AISProblem.timetableDeleted) return
        val previous = connection.student?.previous ?: return
        elsewhereFlow.value = SchoolSyncPlanner.connectedTimetable(previous, previous, host.database ?: return)
    }

    // Leaving

    /**
     * Sign Out, offline and at once (S22): the session goes first. [deleteData]: everything the university brought goes too; the student's own subjects and
     * lessons are never changed. A deletion that is refused or not on the disk keeps the connection, so it can be tried again.
     */
    suspend fun signOut(deleteData: Boolean): String? {
        memorySession = null
        hasSessionFlow.value = false
        return operations.run(leaves = true) {
            load()
            forgetSession()
            val connection = connectionFlow.value ?: return@run null
            if (deleteData) {
                // Grades first: then the lessons' subjects are used by nothing any more and go too.
                // One after the other: a refused step leaves the next one undone.
                val grades = connection.student?.run { previous?.let { applyInto(it, MAISConnection.StudentPart.emptied(it), into, matches, emptySet(), confirmed = true).result } }
                if (grades != null && !CalendarLinkPolicy.mayForget(grades)) return@run "share.preview.error.apply"
                val lessons = connection.timetable?.let { host.apply(DatabaseMutation.deleteSchoolData(it, host.today)) }
                if (lessons != null && !CalendarLinkPolicy.mayForget(lessons)) return@run "share.preview.error.apply"
                if (!host.flush()) return@run "school.delete.error.save"
            }
            pendingFlow.value = null
            held = null
            elsewhereFlow.value = null
            persist(null)
            null
        }
    }

    // Database

    /** [plan]: what the change does (its matches are what the connection keeps); null when it was refused. */
    private class Applied(val result: CalendarLinkApply, val problem: AISProblem, val plan: SchoolSyncPlan?)

    private fun applyInto(
        previous: SchoolSnapshot?, current: SchoolSnapshot, into: EntityID<Timetable>, matches: Map<String, EntityID<Subject>>, corrected: Set<String>, confirmed: Boolean,
        isConnecting: Boolean = false,
    ): Applied {
        val database = host.database ?: return Applied(CalendarLinkApply.refused, AISProblem.refused, null)
        var problem = AISProblem.refused
        val plan = try {
            SchoolSyncPlanner.planInto(into, previous, current, if (isConnecting) database.forConnecting(current) else database, matches, corrected, confirmed = true, host.today)
        } catch (error: SchoolSyncError) {
            if (error == SchoolSyncError.ConnectedElsewhere) problem = AISProblem.connectedElsewhere
            if (error == SchoolSyncError.TimetableDeleted) problem = AISProblem.timetableDeleted
            null
        }
        val result = host.apply(DatabaseMutation.applySchoolSyncInto(into, previous, current, matches, corrected, confirmed, host.today, isConnecting))
        // Where the items already are, for "Keep Syncing There".
        if (problem != AISProblem.refused) elsewhereFlow.value = SchoolSyncPlanner.connectedTimetable(previous, current, database)
        else if (result == CalendarLinkApply.applied) elsewhereFlow.value = null
        return Applied(result, problem, plan)
    }

    private fun applyTimetable(previous: SchoolSnapshot?, current: SchoolSnapshot, replacing: EntityID<Timetable>?, confirmed: Boolean): CalendarLinkApply =
        host.apply(DatabaseMutation.applySchoolSync(previous, current, replacing, confirmed, host.today))

    /** The file, or none ([updated] null: the session goes too). False = not on the disk; the next refresh writes it again. */
    private suspend fun persist(updated: AISConnection?): Boolean {
        connectionFlow.value = updated
        isLoaded = true
        if (updated == null) forgetSession()
        return saving.withLock {
            val connection = connectionFlow.value
            withContext(io) {
                try {
                    if (connection == null) store.forget() else store.save(connection)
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
        const val backupLabel = "ais"
    }
}
