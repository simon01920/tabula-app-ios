package sk.simondev.tabula.logic.schoolsync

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
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.edupage.EduPageAccount
import sk.simondev.tabula.core.edupage.EduPageBase
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.edupage.EduPageSecret
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.logic.schoolsync.EduPageConnection.Problem
import sk.simondev.tabula.logic.schoolsync.EduPageFlow.Part
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Keeps the EduPage connection up to date (SCHOOL_SYNC §2–§6, the same rules as [CalendarLinkSync]). The decisions are `EduPageRefresh`'s and
 * `EduPageConnection`'s; this class reads the store, runs one operation at a time, applies with `applySchoolSync` and writes the state back. Never
 * logs a secret, a school or a class.
 *
 * Order of writes: the database reaches the disk, then the secrets, then the connection file names the new snapshot as `previous`. Killed before the
 * file of a new connection, the next start finds secrets without a connection and deletes them.
 *
 * Every function that returns text returns the catalog key of what went wrong, or null.
 */
class EduPageSync(
    private val host: SchoolSyncHost, private val store: SchoolConnectionStore<EduPageConnection>, scope: CoroutineScope,
    /** The bytes go through this: the network, or the made-up school of seed runs. */
    val wire: EduPageWire, private val io: CoroutineDispatcher = Dispatchers.IO, private val work: CoroutineDispatcher = Dispatchers.Default,
    private val pause: Duration = 250.milliseconds,
) {
    /**
     * What the connect sheet hands over after its preview. [hasSignedIn]: the user signed in there (Change Class goes on with the stored session);
     * [login]: the name and password of it, only with "Stay signed in".
     */
    class Connected(
        val school: EduPageSchool, val selection: EduPageBase.Selection, val account: EduPageAccount?, val parts: Set<Part>, val snapshot: SchoolSnapshot,
        val session: EduPageSecret?, val hasSignedIn: Boolean, val login: EduPageLogin?,
    )

    private val operations = ConnectionOperations(scope)
    private val connectionFlow = MutableStateFlow<EduPageConnection?>(null)
    private val pendingFlow = MutableStateFlow<EduPageRefresh.Result?>(null)
    private val saving = Mutex()
    private var isLoaded = false

    val connection: StateFlow<EduPageConnection?> = connectionFlow
    val isRefreshing: StateFlow<Boolean> = operations.isBusy
    /** A much smaller answer, waiting for Apply Anyway (memory only; kept until the user answers). */
    val pending: StateFlow<EduPageRefresh.Result?> = pendingFlow

    /** Reads the connection file once it can be read. */
    private suspend fun load() {
        host.load()
        if (isLoaded) return
        when (val loaded = withContext(io) { store.load() }) {
            SchoolConnectionStore.Loaded.None -> withContext(io) { store.forget() }   // secrets without a connection (S11)
            is SchoolConnectionStore.Loaded.Connection -> connectionFlow.value = loaded.connection
            SchoolConnectionStore.Loaded.Unreadable -> return
        }
        isLoaded = true
    }

    /** Debug builds' screenshot routes: a state without a request. */
    fun show(connection: EduPageConnection, pending: EduPageRefresh.Result? = null) {
        isLoaded = true
        connectionFlow.value = connection
        pendingFlow.value = pending
    }

    // Connect

    /** The session for a change on the connection; null when signed out or when it is gone. Throws [IOException] when it cannot be read now. */
    suspend fun session(): EduPageSecret? = if (connectionFlow.value?.account == null) null else withContext(io) { secret(sessionSecret) }

    /** The connect sheet's requests: one operation with refreshes and the rest, never two at once. They stop with their caller; null when Remove cut them. */
    suspend fun <T : Any> steps(body: suspend () -> T): T? = operations.steps { withContext(work) { body() } }

    /**
     * Add as New / Replace from the preview. Cancelling the caller counts until the change is applied; after that it is finished (the database, the
     * secrets and the file belong together).
     */
    suspend fun connect(result: Connected, replacing: EntityID<Timetable>?): String? {
        val sheet = currentCoroutineContext().job
        return operations.run {
            load()
            val before = connectionFlow.value
            val scope = EduPageBase.scope(result.school, result.selection.className)
            val isSame = before?.scope == scope
            val previous = if (isSame) before.previous else previousForConnecting(null, result.snapshot, host.database, host.today)
            // A change of class or groups never signs out, also when the sheet had to work without the stored session.
            val account = result.account ?: before?.account?.takeIf { before.school == result.school && !result.hasSignedIn }
            // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
            if (replacing != null && !host.backUp(backupLabel)) return@run "settings.backup.error.copyFailed"
            if (!sheet.isActive) return@run null
            // The user saw the preview's counts: confirmed. Change Class: the old class's grades, homework and tests go in the same change, else they come twice.
            val retiring = if (isSame) null else before?.previous
            val mutation = if (retiring == null) DatabaseMutation.applySchoolSync(previous, result.snapshot, replacing, confirmed = true, today = host.today)
            else DatabaseMutation.applySchoolSync(previous, result.snapshot, retiring, replacing, confirmed = true, today = host.today)
            if (host.apply(mutation) != CalendarLinkApply.applied) return@run "share.preview.error.apply"
            if (!host.flush()) return@run "edupage.error.flush"
            val stays = withContext(io) { keepSecrets(result, account, before?.staySignedIn ?: false) } ?: return@run "edupage.error.keychain"
            connectionFlow.value = EduPageConnection(
                result.school, result.selection, account, result.parts, stays, result.snapshot.keepingUnread(previous), host.now,
                autoSignInBlocked = !result.hasSignedIn && before?.autoSignInBlocked == true,
            )
            pendingFlow.value = null
            isLoaded = true
            if (save()) null else "edupage.error.save"
        }
    }

    /**
     * What stays of the sign-in (S10): without an account nothing; name and password only when the user signed in with "Stay signed in". Change Class and
     * the groups question leave the saved ones alone. Returns whether they are kept, null when the session could not be.
     */
    private fun keepSecrets(result: Connected, account: EduPageAccount?, wasStaying: Boolean): Boolean? {
        if (account == null) {
            store.deleteSecrets()
            return false
        }
        if (result.session != null && !store.saveSecret(result.session.value, sessionSecret)) return null
        if (!result.hasSignedIn) return wasStaying
        val login = result.login
        if (login != null && store.saveSecret(login.name, nameSecret) && store.saveSecret(login.password.value, passwordSecret)) return true
        deleteLogin()
        return false
    }

    // Refresh

    /** App opened, background work ([manual] false: only when due, and never behind another operation); pull or Refresh Now (true). */
    suspend fun refresh(manual: Boolean): String? {
        if (!manual && operations.isBusy.value) return null
        return operations.run {
            load()
            val start = connectionFlow.value
            if (start == null || host.database == null || host.isReadOnly || !manual && !start.isDue(host.now)) return@run null
            val today = host.today
            val session: EduPageSecret?
            val login: EduPageLogin?
            try {
                session = if (start.account == null) null else withContext(io) { secret(sessionSecret) }
                login = if (start.staySignedIn) withContext(io) { savedLogin() } else null
            } catch (_: IOException) {
                return@run if (manual) failed(Problem.unreachable) else null   // next time
            }
            // S5: the attempt is on the disk before the password may go, so a process killed after the sign-in waits 6 hours.
            if (login != null && start.account != null && !start.autoSignInBlocked) persist(start.copy(lastAttempt = host.now))
            val outcome = operations.request { withContext(work) { read(start, session, login, today) } } ?: return@run null   // cut: signed out or removed
            when (outcome) {
                is Outcome.Failed -> {
                    val error = outcome.error
                    val stops = afterSignIn(error.newSession, error.passwordRefused) || error.stopAutoSignIn
                    // Not in front: the system may have cut the request, which is no failure. With a sign-in on the way it is noted all the same (S5).
                    if (error.problem == Problem.unreachable && !host.isAppActive && !stops && error.newSession == null) null else failed(error.problem, stops)
                }
                is Outcome.Arrived -> {
                    val result = outcome.result
                    if (afterSignIn(result.newSession, result.passwordRefused)) persist(connectionFlow.value!!.copy(autoSignInBlocked = true))
                    val applied = host.apply(DatabaseMutation.applySchoolSync(start.previous, result.snapshot, today = today))
                    if (applied == CalendarLinkApply.applied && !host.flush()) return@run Problem.refused.l10nKey   // the next refresh repeats it
                    record(result, applied)
                }
            }
        }
    }

    private sealed interface Outcome {
        class Arrived(val result: EduPageRefresh.Result) : Outcome
        class Failed(val error: EduPageRefresh.Failed) : Outcome
    }

    /** What the automatic sign-in left: the new session into the store, a refused password out of it. True when no further one may follow by itself. */
    private suspend fun afterSignIn(newSession: EduPageSecret?, isRefused: Boolean): Boolean = withContext(io) {
        if (isRefused) store.deleteSecret(passwordSecret)
        isRefused || newSession != null && !store.saveSecret(newSession.value, sessionSecret)   // not kept: the next refresh would sign in again
    }

    private suspend fun read(connection: EduPageConnection, session: EduPageSecret?, login: EduPageLogin?, today: LocalDate): Outcome = try {
        Outcome.Arrived(EduPageRefresh.run(connection, wire, session, login, today, pause))
    } catch (error: EduPageRefresh.Failed) {
        Outcome.Failed(error)
    } catch (error: RuntimeException) {   // what a strange answer may trip: a refresh at every start must never crash the app
        if (error is CancellationException) throw error
        Outcome.Failed(EduPageRefresh.Failed(Problem.unreadable))
    }

    /** The outcome goes on the connection as it is now: the user may have changed a switch meanwhile. */
    private suspend fun record(result: EduPageRefresh.Result, applied: CalendarLinkApply): String? {
        val (recorded, asksUser) = connectionFlow.value!!.recorded(result, applied, host.now)
        pendingFlow.value = if (asksUser) result else null   // an older question is out of date in any case
        persist(recorded)
        return recorded.problem?.l10nKey
    }

    private suspend fun failed(problem: Problem, stopsAutoSignIn: Boolean = false): String {
        persist(connectionFlow.value!!.failed(problem, host.now, stopsAutoSignIn))
        return problem.l10nKey
    }

    /** The question about a much smaller answer: the user applies it anyway. Only the answer that waited at the tap (as [CalendarLinkSync.applyPending]). */
    suspend fun applyPending(): String? {
        val asked = pendingFlow.value
        return operations.run {
            val current = connectionFlow.value ?: return@run "share.preview.error.apply"   // removed meanwhile
            if (asked == null || pendingFlow.value !== asked) return@run null
            pendingFlow.value = null
            val applied = host.apply(DatabaseMutation.applySchoolSync(current.previous, asked.snapshot, confirmed = true, today = host.today))
            if (applied == CalendarLinkApply.applied && !host.flush()) return@run Problem.refused.l10nKey
            record(asked, if (applied == CalendarLinkApply.suspicious) CalendarLinkApply.refused else applied)
        }
    }

    fun dismissPending() { pendingFlow.value = null }

    // Switches

    /** "What Is Synced"; the next refresh reads accordingly (a part turned off is not read, which changes nothing in what is there). */
    suspend fun setPart(part: Part, isOn: Boolean) {
        val current = connectionFlow.value ?: return
        if (part != Part.timetable) persist(current.copy(parts = if (isOn) current.parts + part else current.parts - part))
    }

    /** "Stay Signed In" turned off: the saved name and password go at once; the session stays until it ends. */
    suspend fun stopStayingSignedIn() {
        withContext(io) { deleteLogin() }
        connectionFlow.value?.let { persist(it.copy(staySignedIn = false)) }
    }

    // Leaving

    /**
     * Sign Out, offline and at once (S22): session, name and password go first. [deleteData]: the grades, homework and tests from EduPage go too
     * (their texts are cleared, SCHOOL_SYNC §5); the timetable stays connected without sign-in.
     */
    suspend fun signOut(deleteData: Boolean): String? = operations.run(leaves = true) {
        load()
        withContext(io) { store.deleteSecrets() }
        var current = connectionFlow.value ?: return@run null
        val previous = current.previous
        if (deleteData && previous != null) {
            val emptied = EduPageConnection.withoutSignedInParts(previous)
            delete(DatabaseMutation.applySchoolSync(previous, emptied, confirmed = true, today = host.today))?.let { return@run it }
            current = connectionFlow.value!!.copy(previous = emptied)
        }
        pendingFlow.value = null
        persist(current.signedOut())
        null
    }

    /**
     * Settings › Remove Connection (S22, S23): the secrets go at once, offline too; [deleteLessons] then removes everything that came from EduPage (what
     * the user made stays, and so does the backup made before "Replace"); the file goes last. A refused change keeps the file, so Remove can be tried
     * again.
     */
    suspend fun remove(deleteLessons: Boolean): String? = operations.run(leaves = true) {
        load()
        withContext(io) { store.deleteSecrets() }
        val previous = (connectionFlow.value ?: return@run null).previous
        if (deleteLessons && previous != null) delete(DatabaseMutation.deleteSchoolData(previous, host.today))?.let { return@run it }
        connectionFlow.value = null
        pendingFlow.value = null
        saving.withLock { withContext(io) { store.forget() } }
        null
    }

    /** Refused, or not on the disk: the connection stays and the user can try again. */
    private suspend fun delete(mutation: DatabaseMutation): String? =
        if (!CalendarLinkPolicy.mayForget(host.apply(mutation))) "share.preview.error.apply" else if (!host.flush()) "school.delete.error.save" else null

    // Store

    private fun secret(name: String): EduPageSecret? = store.secret(name)?.let(::EduPageSecret)

    /** The saved name and password ("Stay signed in"), both or none. */
    private fun savedLogin(): EduPageLogin? {
        val name = store.secret(nameSecret) ?: return null
        return EduPageLogin(name, secret(passwordSecret) ?: return null)
    }

    private fun deleteLogin() {
        store.deleteSecret(nameSecret)
        store.deleteSecret(passwordSecret)
    }

    private suspend fun persist(updated: EduPageConnection) {
        connectionFlow.value = updated
        save()   // a full disk: the next refresh writes it again
    }

    /** Writes the connection as it is now; a switch and a refresh may both want to. */
    private suspend fun save(): Boolean = saving.withLock {
        val connection = connectionFlow.value ?: return true
        withContext(io) {
            try {
                store.save(connection)
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    companion object {
        private const val sessionSecret = "session"
        private const val nameSecret = "name"
        private const val passwordSecret = "password"
        /** The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here. */
        const val backupLabel = "edupage"
    }
}
