package sk.simondev.tabula.logic.state

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.sync.FileRepository
import sk.simondev.tabula.core.sync.LoadReport
import sk.simondev.tabula.core.sync.RepositoryError
import sk.simondev.tabula.core.sync.TabulaRepository

/** Outcome of one save request. */
sealed interface SaveOutcome {
    data class Saved(val generation: Int) : SaveOutcome
    /** Skipped: a newer (or the same) generation was already written or requested. */
    data class SkippedStale(val generation: Int, val lastSaved: Int) : SaveOutcome
    /** The store is read-only (written by a newer app version); nothing was written. */
    data object ReadOnly : SaveOutcome
    /** Writing failed; the previous state on disk is intact. */
    data class Failed(val detail: String) : SaveOutcome
}

/**
 * Serial, generation-ordered saving in front of a [TabulaRepository]. `AppModel` numbers every accepted mutation (generation) and asks
 * for the latest snapshot to be saved after a short debounce. An older generation is never written after a newer one, whatever order the
 * save requests arrive in.
 */
class PersistenceController(private val repository: TabulaRepository, private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    /** Highest generation written **successfully** so far (-1 before the first save; [loadedGeneration] after a clean load). */
    @Volatile var lastSavedGeneration = -1
        private set
    /** Number of successful writes (tests, debug screen). */
    @Volatile var writeCount = 0
        private set
    /** Highest generation requested so far (-1 before the first request). */
    @Volatile private var lastRequestedGeneration = -1
    private val writing = Mutex()

    /** True when the newest requested generation has not been written successfully (a retry is due). */
    val hasPendingChanges: Boolean get() = lastRequestedGeneration > lastSavedGeneration

    /**
     * Loads the stored database and maps the result (banners, read-only, first launch, failures). A clean load counts as generation
     * [loadedGeneration] already written, so a launch without edits writes nothing. A migrated, recovered or read-only load still writes
     * on the first flush.
     */
    suspend fun load(): StoreLoadOutcome = withContext(dispatcher) {
        try {
            val database = repository.load()
            val report = (repository as? FileRepository)?.lastLoadReport
            if (report != null && isUnchangedOnDisk(report)) synchronized(this@PersistenceController) {
                lastSavedGeneration = maxOf(lastSavedGeneration, loadedGeneration)
                lastRequestedGeneration = maxOf(lastRequestedGeneration, loadedGeneration)
            }
            StoreLoadOutcome.loaded(database, report)
        } catch (error: Exception) {
            StoreLoadOutcome.failed(error)
        }
    }

    /**
     * Saves [database] as [generation]. Writes happen strictly one after another in request order, and a started save is finished even
     * when the caller is cancelled.
     * - A generation already written successfully (or older) is skipped: flushing after a successful save does nothing.
     * - A generation whose last write **failed** stays pending: requesting it again (the app goes to the background) retries the write.
     * - A request superseded by a newer one while it waited for the previous write is skipped (the newer one writes the newer data).
     */
    suspend fun save(database: TabulaDatabase, generation: Int): SaveOutcome {
        synchronized(this) {
            if (generation <= lastSavedGeneration || generation < lastRequestedGeneration) return stale(generation)
            lastRequestedGeneration = generation
        }
        return withContext(NonCancellable + dispatcher) { writing.withLock { write(database, generation) } }
    }

    private fun write(database: TabulaDatabase, generation: Int): SaveOutcome {
        if (generation != lastRequestedGeneration || generation <= lastSavedGeneration) return stale(generation)
        return try {
            repository.save(database)
            lastSavedGeneration = generation
            writeCount += 1
            SaveOutcome.Saved(generation)
        } catch (_: RepositoryError.ReadOnly) {
            SaveOutcome.ReadOnly
        } catch (error: Exception) {
            SaveOutcome.Failed(error.toString())
        }
    }

    private fun stale(generation: Int) = SaveOutcome.SkippedStale(generation, lastSavedGeneration)

    companion object {
        /** The generation `AppModel` gives the snapshot it loaded (its counter starts at 0; every accepted change adds 1). */
        const val loadedGeneration = 0

        /** True when the loaded database is exactly what the primary file holds, so writing it again changes nothing. */
        internal fun isUnchangedOnDisk(report: LoadReport): Boolean =
            report.source == LoadReport.Source.primary && !report.migrated && !report.isReadOnly && report.events.isEmpty()
    }
}
