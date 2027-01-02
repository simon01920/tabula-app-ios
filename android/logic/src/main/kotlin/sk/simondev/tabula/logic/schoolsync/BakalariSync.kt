package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.bakalari.BakalariPage.SchoolClass
import sk.simondev.tabula.core.bakalari.BakalariSchool
import sk.simondev.tabula.core.bakalari.BakalariTimetable
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot
import sk.simondev.tabula.logic.schoolsync.BakalariConnection.Problem
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.io.IOException

/**
 * Keeps the Bakaláři connection up to date (SCHOOL_SYNC_BAKALARI §4a, the rules of [EduPageSync]). The decisions are `BakalariRefresh`'s and
 * `BakalariConnection`'s; this class reads the store, runs one operation at a time, applies with `applySchoolSync` and writes the state back. A public
 * timetable: no sign-in, no secret. Never logs a school or a class.
 *
 * Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous`. One Bakaláři connection per phone; it
 * lives beside an EduPage, MAIS or AIS connection, each in its own timetable.
 *
 * Every function that returns text returns the catalog key of what went wrong, or null.
 */
class BakalariSync(
    private val host: SchoolSyncHost, private val store: SchoolConnectionStore<BakalariConnection>, scope: CoroutineScope,
    /** The bytes go through this: the network, or the made-up school of seed runs. */
    val wire: BakalariWire, private val io: CoroutineDispatcher = Dispatchers.IO, private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    /** What the connect sheet hands over after its preview. */
    class Connected(val school: BakalariSchool, val schoolName: String, val selection: BakalariTimetable.Selection, val snapshot: SchoolSnapshot)

    private val operations = ConnectionOperations(scope)
    private val connectionFlow = MutableStateFlow<BakalariConnection?>(null)
    private val waiting = BakalariPendingAnswer()
    private var isLoaded = false

    val connection: StateFlow<BakalariConnection?> = connectionFlow
    val isRefreshing: StateFlow<Boolean> = operations.isBusy
    /** A much smaller answer, waiting for Apply Anyway. */
    val pending: StateFlow<BakalariRefresh.Result?> = waiting.answer

    /** Reads the connection file once it can be read. */
    private suspend fun load() {
        host.load()
        if (isLoaded) return
        when (val loaded = withContext(io) { store.load() }) {
            SchoolConnectionStore.Loaded.None -> withContext(io) { store.forget() }
            is SchoolConnectionStore.Loaded.Connection -> connectionFlow.value = loaded.connection
            SchoolConnectionStore.Loaded.Unreadable -> return
        }
        isLoaded = true
    }

    /** Debug builds' screenshot routes: a state without a request. */
    fun show(connection: BakalariConnection, pending: BakalariRefresh.Result? = null) {
        isLoaded = true
        connectionFlow.value = connection
        if (pending == null) waiting.withdraw() else waiting.ask(pending)
    }

    // Connect

    /** The connect sheet's requests: one operation with refreshes and the rest, never two at once. They stop with their caller; null when Remove cut them. */
    suspend fun <T : Any> steps(body: suspend () -> T): T? = operations.steps { withContext(work) { body() } }

    /**
     * Add as New / Replace from the preview. Cancelling the caller counts until the change is applied; after that it is finished (the database and the
     * file belong together). Change Class leaves the old class's timetable as it is: an ordinary one from then on, which Remove does not reach.
     */
    suspend fun connect(result: Connected, replacing: EntityID<Timetable>?): String? {
        val sheet = currentCoroutineContext().job
        return operations.run {
            load()
            val before = connectionFlow.value
            val scope = BakalariTimetable.scope(result.school, result.selection.classID)
            val previous = if (before?.scope == scope) before.previous else previousForConnecting(null, result.snapshot, host.database, host.today)
            val mutation = BakalariConnection.connectMutation(previous, result.snapshot, replacing, host.today) { host.backUp(backupLabel) }
                ?: return@run "settings.backup.error.copyFailed"
            if (!sheet.isActive) return@run null
            if (host.apply(mutation) != CalendarLinkApply.applied) return@run "share.preview.error.apply"
            if (!host.flush()) return@run "bakalari.error.flush"
            connectionFlow.value = BakalariConnection(
                result.school, result.schoolName, result.selection, result.snapshot.keepingUnread(previous), SchoolRefreshStatus(host.now),
            )
            waiting.withdraw()
            isLoaded = true
            if (save()) null else "bakalari.error.save"
        }
    }

    // Refresh

    private sealed interface Outcome {
        class Arrived(val result: BakalariRefresh.Result) : Outcome
        class Failed(val problem: Problem) : Outcome
        class ClassChanged(val suggestions: List<SchoolClass>) : Outcome
    }

    /** App opened, background work ([manual] false: only when due, and never behind another operation); pull or Refresh Now (true). */
    suspend fun refresh(manual: Boolean): String? {
        if (!manual && operations.isBusy.value) return null
        return operations.run {
            load()
            val start = connectionFlow.value
            if (start == null || host.database == null || host.isReadOnly || !manual && !start.status.isDue(host.now)) return@run null
            val today = host.today
            when (val outcome = operations.request { withContext(work) { read(start, today) } }) {
                null -> null   // cut by Remove
                // The class is not what it was: nothing is applied; only the user's answer changes the stored class.
                is Outcome.ClassChanged -> {
                    waiting.withdraw()
                    persist(start.askClass(outcome.suggestions, host.now))
                }
                is Outcome.Failed -> start.recordFailure(outcome.problem, host.isAppActive, host.now)?.let {
                    persist(it)
                    outcome.problem.l10nKey   // what went wrong now, also while the class question stays
                }
                is Outcome.Arrived -> {
                    waiting.withdraw()   // a newer answer: an unanswered question must never be applied over it
                    apply(outcome.result, start, confirmed = false)
                }
            }
        }
    }

    private suspend fun read(connection: BakalariConnection, today: LocalDate): Outcome = try {
        Outcome.Arrived(BakalariRefresh.run(connection, wire, today))
    } catch (error: BakalariRefresh.Failed) {
        Outcome.Failed(error.problem)
    } catch (error: BakalariClassChanged) {
        Outcome.ClassChanged(error.suggestions)
    } catch (error: RuntimeException) {   // what a strange answer may trip: a refresh at every start must never crash the app
        if (error is CancellationException) throw error
        Outcome.Failed(Problem.unreadable)
    }

    /** The answer into the database and onto the disk, then the connection file. */
    private suspend fun apply(result: BakalariRefresh.Result, current: BakalariConnection, confirmed: Boolean): String? {
        var applied = host.apply(DatabaseMutation.applySchoolSync(current.previous, result.snapshot, confirmed = confirmed, today = host.today))
        if (applied == CalendarLinkApply.applied && !host.flush()) return Problem.refused.l10nKey   // the next refresh repeats it
        if (confirmed && applied == CalendarLinkApply.suspicious) applied = CalendarLinkApply.refused
        val (recorded, asksUser) = current.recordRefresh(result, applied, host.now)
        if (asksUser) waiting.ask(result)
        return persist(recorded)
    }

    /** The question about a much smaller answer: the user applies it anyway. Only the answer that waited at the tap (as [CalendarLinkSync.applyPending]). */
    suspend fun applyPending(): String? {
        val asked = waiting.answer.value
        return operations.run {
            val current = connectionFlow.value ?: return@run "share.preview.error.apply"   // removed meanwhile
            apply(waiting.take(asked) ?: return@run null, current, confirmed = true)
        }
    }

    fun dismissPending() = waiting.withdraw()

    // Leaving

    /**
     * Settings › Remove Connection, offline and at once: [deleteLessons] removes everything that came from Bakaláři (what the user made stays, and so does
     * the backup made before "Replace"); the file goes last. A refused change keeps the file, so Remove can be tried again.
     */
    suspend fun remove(deleteLessons: Boolean): String? = operations.run(leaves = true) {
        load()
        val previous = (connectionFlow.value ?: return@run null).previous
        if (deleteLessons && previous != null) {
            if (!CalendarLinkPolicy.mayForget(host.apply(DatabaseMutation.deleteSchoolData(previous, host.today)))) return@run "share.preview.error.apply"
            if (!host.flush()) return@run "school.delete.error.save"
        }
        connectionFlow.value = null
        waiting.withdraw()
        withContext(io) { store.forget() }
        null
    }

    // Store

    /** Returns the key of the connection's problem. */
    private suspend fun persist(updated: BakalariConnection): String? {
        connectionFlow.value = updated
        save()   // a full disk: the next refresh writes it again
        return updated.status.problem?.l10nKey
    }

    private suspend fun save(): Boolean = withContext(io) {
        try {
            store.save(connectionFlow.value ?: return@withContext true)
            true
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        /** The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here. */
        const val backupLabel = "bakalari"
    }
}
