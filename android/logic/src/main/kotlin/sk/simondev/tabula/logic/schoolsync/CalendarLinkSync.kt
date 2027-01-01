package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.imports.ICSImport
import sk.simondev.tabula.core.imports.ICSImportError
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.schoolsync.CalendarLinkPolicy.TransportError
import sk.simondev.tabula.core.support.WebAddress
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/** What a school connection needs from the app; called on the thread it runs on (the main thread). */
interface SchoolSyncHost {
    val database: TabulaDatabase?
    val isReadOnly: Boolean
    val now: Instant
    val today: LocalDate
    /** The timetable's zone. */
    val timeZone: ZoneId
    /** The app's languages, for the words of a calendar. */
    val languages: List<String>
    /** A screen of the app is in front: Android may cut the network of an app that is not. */
    val isAppActive: Boolean
    /** Waits until the store is loaded. */
    suspend fun load()
    fun apply(mutation: DatabaseMutation): CalendarLinkApply
    /** Saves the current state now; false when it is not on disk. */
    suspend fun flush(): Boolean
    /** Writes an automatic copy of the database; false when that failed. */
    suspend fun backUp(label: String): Boolean
}

/** What a refused school sync means for its connection. */
val MutationError.schoolSyncResult: CalendarLinkApply
    get() = when ((this as? MutationError.SchoolSync)?.error) {
        SchoolSyncError.SuspiciousAnswer, SchoolSyncError.NoLessons -> CalendarLinkApply.suspicious   // both: confirm to apply
        SchoolSyncError.TimetableDeleted -> CalendarLinkApply.timetableDeleted
        SchoolSyncError.OwnTimetable, SchoolSyncError.ConnectedElsewhere, null -> CalendarLinkApply.refused
    }

/** A much smaller answer, waiting for Apply Anyway (memory only; kept until the user answers). [previous]: the planner's. */
class PendingAnswer(val snapshot: SchoolSnapshot, val previous: SchoolSnapshot?, val etag: String?, val lastModified: String?)

/**
 * Keeps the calendar link connection up to date (docs/specs/CALENDAR_LINKS.md §2–§4, §7). The decisions are `:core`'s (`CalendarLinkPolicy`,
 * `CalendarLinkFeed`, `CalendarLinkConnection.record`); this class reads the store, sends one request at a time, applies with `applySchoolSync`
 * and writes the state back. Never logs a link.
 *
 * Order of writes: the database reaches the disk before the connection file names the new snapshot as `previous` (a kill in between must not
 * make the next refresh plan against a snapshot the database never saw).
 *
 * Every function that returns text returns the catalog key of what went wrong, or null.
 */
class CalendarLinkSync(
    private val host: SchoolSyncHost, private val store: SchoolConnectionStore<CalendarLinkConnection>, scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO, private val work: CoroutineDispatcher = Dispatchers.Default,
    private val get: suspend (link: String, etag: String?, lastModified: String?) -> HttpsFetch.Answer =
        { link, etag, lastModified -> HttpsFetch.get(link, etag, lastModified, ICSImport.maxBytes) },
) {
    private val operations = ConnectionOperations(scope)
    private val connectionFlow = MutableStateFlow<CalendarLinkConnection?>(null)
    private val pendingFlow = MutableStateFlow<PendingAnswer?>(null)
    private var isLoaded = false

    val connection: StateFlow<CalendarLinkConnection?> = connectionFlow
    val isRefreshing: StateFlow<Boolean> = operations.isBusy
    val pending: StateFlow<PendingAnswer?> = pendingFlow

    /** Reads the connection file once it can be read. */
    private suspend fun load() {
        host.load()
        if (isLoaded) return
        when (val loaded = withContext(io) { store.load() }) {
            SchoolConnectionStore.Loaded.None -> withContext(io) { store.forget() }   // a secret without a connection (§6)
            is SchoolConnectionStore.Loaded.Connection -> connectionFlow.value = loaded.connection
            SchoolConnectionStore.Loaded.Unreadable -> return
        }
        isLoaded = true
    }

    /** Debug builds' screenshot routes: a state without a request. */
    fun show(connection: CalendarLinkConnection, pending: PendingAnswer? = null) {
        isLoaded = true
        connectionFlow.value = connection
        pendingFlow.value = pending
    }

    // Connect

    /**
     * "Keep Up to Date" in the preview: the link into the store, the snapshot into the database and onto the disk, then the file. [previous] is the
     * preview's `plannerPrevious`: lessons a reinstall or a second phone already has.
     */
    suspend fun connect(link: String, snapshot: SchoolSnapshot, previous: SchoolSnapshot?, group: String?, replacing: EntityID<Timetable>?): String? = operations.run {
        load()
        val made = CalendarLinkConnection.of(link, group, snapshot.name, host.timeZone, snapshot, host.now)
        // The preview read the feed with the link's scope.
        if (connectionFlow.value != null || made == null || made.scope != snapshot.scope) return@run "share.preview.error.apply"
        val saved = withContext(io) {
            store.forget()   // one link per phone: nothing older stays behind
            store.saveSecret(link, secretName)
        }
        if (!saved) return@run abandon("calendarLink.error.keychain")
        // The automatic copy comes first; no copy → nothing is replaced (same rule as the share import).
        if (replacing != null && !host.backUp(backupLabel)) return@run abandon("settings.backup.error.copyFailed")
        val known = previousForConnecting(previous, snapshot, host.database, host.today)
        val applied = host.apply(DatabaseMutation.applySchoolSync(known, snapshot, replacing, confirmed = true, today = host.today))
        if (applied != CalendarLinkApply.applied) return@run abandon("share.preview.error.apply")
        if (!host.flush() || !save(made)) return@run abandon("calendarLink.error.save")   // the lessons arrived once; they will not be updated
        connectionFlow.value = made
        isLoaded = true
        null
    }

    private suspend fun abandon(key: String): String {
        withContext(io) { store.forget() }
        return key
    }

    // Refresh

    /** App opened, background work ([manual] false: only when due, and never behind another operation); pull or Refresh Now (true). */
    suspend fun refresh(manual: Boolean): String? {
        if (!manual && operations.isBusy.value) return null
        return operations.run {
            load()
            val start = connectionFlow.value
            if (start == null || host.database == null || host.isReadOnly || !manual && !CalendarLinkPolicy.isDue(start, host.now)) return@run null
            val link = try {
                withContext(io) { store.secret(secretName) }
            } catch (_: IOException) {
                return@run if (manual) failed(start, CalendarLinkProblem.download) else null   // next time
            }
            // This phone can no longer open the link (the system lost the key): only a new one helps.
            if (link == null) failed(start, CalendarLinkProblem.linkGone) else finish(fetch(link, start), start)
        }
    }

    /**
     * The question about a much smaller answer: the user applies it anyway. Only the answer that waited at the tap: one that a running refresh
     * replaced or cleared meanwhile is out of date, so nothing happens (a newer question is asked by itself).
     */
    suspend fun applyPending(): String? {
        val asked = pendingFlow.value
        return operations.run {
            val current = connectionFlow.value ?: return@run "share.preview.error.apply"   // removed meanwhile
            if (asked == null || pendingFlow.value !== asked) return@run null
            pendingFlow.value = null
            val result = host.apply(DatabaseMutation.applySchoolSync(asked.previous, asked.snapshot, confirmed = true, today = host.today))
            if (result == CalendarLinkApply.applied && !host.flush()) return@run CalendarLinkProblem.refused.l10nKey
            val recorded = current.record(
                if (result == CalendarLinkApply.suspicious) CalendarLinkApply.refused else result, asked.snapshot, asked.etag, asked.lastModified, host.now,
            ).connection
            persist(recorded)
            recorded.problem?.l10nKey
        }
    }

    fun dismissPending() { pendingFlow.value = null }

    /**
     * A new link from the university for the same connection: the connection keeps its scope (the old link's hash), so the lessons keep their IDs
     * and nothing is doubled. The new link is loaded and read first; the old one is replaced only when that worked.
     */
    suspend fun replaceLink(link: String): String? = operations.run {
        load()
        val start = connectionFlow.value
        val server = WebAddress.host(link)
        if (start == null || server.isNullOrEmpty()) return@run "share.preview.error.apply"
        val fresh = start.linkReplaced(server)
        when (val outcome = fetch(link, fresh)) {
            is Outcome.Transport -> (CalendarLinkPolicy.problem(outcome.error, appActive = true) ?: CalendarLinkProblem.download).l10nKey
            is Outcome.Failed -> outcome.problem.l10nKey
            is Outcome.Unchanged, is Outcome.Content -> {
                if (!withContext(io) { store.saveSecret(link, secretName) }) return@run "calendarLink.error.keychain"
                persist(fresh)
                finish(outcome, fresh)
            }
        }
    }

    // Remove

    /**
     * Settings › Remove Connection, offline and at once (S22). [deleteLessons]: everything that came from the link goes; what the user made stays, and
     * the backup made before "Replace" stays too (it is the user's own timetable). The link and the file go only when that worked;
     * otherwise nothing is forgotten.
     */
    suspend fun remove(deleteLessons: Boolean): String? = operations.run(leaves = true) {
        load()
        val current = connectionFlow.value ?: return@run null   // already gone: nothing left to do
        val previous = current.previous
        if (deleteLessons && previous != null) {
            val result = host.apply(DatabaseMutation.deleteSchoolData(previous, host.today))
            if (!CalendarLinkPolicy.mayForget(result)) return@run "share.preview.error.apply"
            if (!host.flush()) return@run "school.delete.error.save"   // not on the disk: the link stays, to try again
        }
        withContext(io) { store.forget() }
        connectionFlow.value = null
        pendingFlow.value = null
        null
    }

    // Private

    private sealed interface Outcome {
        class Unchanged(val etag: String?, val lastModified: String?) : Outcome
        class Content(val snapshot: SchoolSnapshot, val previous: SchoolSnapshot?, val etag: String?, val lastModified: String?) : Outcome
        class Failed(val problem: CalendarLinkProblem) : Outcome
        /** The request did not arrive (offline, timeout, cancelled, cut in the background). */
        class Transport(val error: TransportError) : Outcome
    }

    private suspend fun finish(outcome: Outcome, current: CalendarLinkConnection): String? {
        when (outcome) {
            is Outcome.Transport -> {
                // Cancelled, or the app was not in front: not a failure.
                val problem = CalendarLinkPolicy.problem(outcome.error, host.isAppActive) ?: return null
                return failed(current, problem)
            }
            is Outcome.Failed -> return failed(current, outcome.problem)
            is Outcome.Unchanged -> {
                pendingFlow.value = null
                persist(current.succeeded(host.now, outcome.etag, outcome.lastModified, null))
            }
            is Outcome.Content -> {
                val at = host.now
                val result = host.apply(DatabaseMutation.applySchoolSync(outcome.previous, outcome.snapshot, today = host.today))
                if (result == CalendarLinkApply.applied && !host.flush()) return CalendarLinkProblem.refused.l10nKey   // the next refresh repeats it
                val (recorded, asksUser) = current.record(result, outcome.snapshot, outcome.etag, outcome.lastModified, at)
                // An older question is out of date in any case.
                pendingFlow.value = if (asksUser) PendingAnswer(outcome.snapshot, outcome.previous, outcome.etag, outcome.lastModified) else null
                persist(recorded)
                return recorded.problem?.l10nKey
            }
        }
        return null
    }

    private suspend fun failed(current: CalendarLinkConnection, problem: CalendarLinkProblem): String {
        persist(current.failed(problem, host.now))
        return problem.l10nKey
    }

    private suspend fun persist(updated: CalendarLinkConnection) {
        connectionFlow.value = updated
        save(updated)   // a full disk: the next refresh writes it again
    }

    private suspend fun save(connection: CalendarLinkConnection): Boolean = withContext(io) {
        try {
            store.save(connection)
            true
        } catch (_: IOException) {
            false
        }
    }

    /** One conditional GET, then the feed as a snapshot with its window, off the main thread. */
    private suspend fun fetch(link: String, connection: CalendarLinkConnection): Outcome {
        val zone = connection.timeZone(fallback = host.timeZone)
        val today = host.today
        val languages = host.languages
        val database = if (connection.previous == null) host.database?.forReader(connection.scope) else null
        return operations.request { withContext(work) { read(link, connection, zone, today, languages, database) } } ?: Outcome.Transport(TransportError.cancelled)
    }

    private suspend fun read(
        link: String, connection: CalendarLinkConnection, zone: ZoneId, today: LocalDate, languages: List<String>, database: TabulaDatabase?,
    ): Outcome {
        val answer = try {
            get(link, connection.etag, connection.lastModified)
        } catch (_: HttpsFetch.TooLarge) {
            return Outcome.Transport(TransportError.tooLarge)
        } catch (_: IOException) {
            return Outcome.Transport(TransportError.other)
        }
        return when (CalendarLinkPolicy.answer(answer.status)) {
            CalendarLinkPolicy.Answer.notModified -> Outcome.Unchanged(null, null)
            CalendarLinkPolicy.Answer.linkGone -> Outcome.Failed(CalendarLinkProblem.linkGone)
            CalendarLinkPolicy.Answer.failed -> Outcome.Failed(CalendarLinkProblem.download)
            CalendarLinkPolicy.Answer.content -> try {
                val result = CalendarLinkFeed.snapshot(
                    CalendarLinkFeed.read(answer.data, languages), connection.scope, connection.name, connection.group, zone, today, connection.previous, database,
                )
                // Nothing in it (holidays, an empty window): a success that changes nothing.
                if (result.isEmpty) Outcome.Unchanged(answer.etag, answer.lastModified)
                else Outcome.Content(result.snapshot, result.plannerPrevious, answer.etag, answer.lastModified)
            } catch (_: ICSImportError.TooLarge) {
                Outcome.Failed(CalendarLinkProblem.tooLarge)
            } catch (_: Exception) {   // also what a strange file may trip: a refresh at every start must never crash the app
                Outcome.Failed(CalendarLinkProblem.unreadable)
            }
        }
    }

    companion object {
        private const val secretName = "link"
        /** The automatic copy written before "Replace": the user's own timetable from before, so it is never deleted here. */
        const val backupLabel = "calendar-link"
    }
}
