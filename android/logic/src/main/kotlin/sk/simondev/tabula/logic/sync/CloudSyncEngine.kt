package sk.simondev.tabula.logic.sync

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.support.Data
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.io.File
import java.time.Instant
import java.util.UUID

/** What the engine needs from the app; called on the thread the engine runs on (the main thread). */
interface CloudSyncHost {
    val database: TabulaDatabase?
    val now: Instant
    /** Applies data merged from the cloud; false when it was refused. */
    fun merge(mutation: DatabaseMutation): Boolean
    /** Saves the current state now; false when it is not on disk. */
    suspend fun flush(): Boolean
    /** Switches sync off in the settings. */
    fun switchOff()
}

/**
 * Sync through a private cloud folder (iOS: `CloudSyncController` over CKSyncEngine). The folder offers no "write only if unchanged", so
 * no file has two writers: **each device writes one file of its own**, holding all its records (tombstones included), and merges the files
 * of the others. The field-level merge gives the same result in any order, so concurrent edits on two devices can never overwrite each
 * other.
 *
 * One [sync]:
 * 1. account and file list; a different account, or a folder that was emptied, starts over (see [folderWasDeleted]);
 * 2. files whose version is new are read and merged, and the store is saved, before the ledger notes them (data before acknowledgement:
 *    a kill in between only reads them again);
 * 3. first sync: when both sides hold data the user is asked first ([isAwaitingFirstSyncChoice], [choose]); nothing is written before that;
 * 4. when a local record differs from what the folder is known to hold, this device's file is written.
 *
 * Ledger: `serverHashes` = record name → payload hash some file holds; `systemFields` = [accountKey], [ownKey] and `file:<id>` → version.
 */
class CloudSyncEngine(
    private val host: CloudSyncHost, private val transport: CloudSyncTransport, private val ledgerFile: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val running = Mutex()
    private var ledger = CloudSyncLedger.load(ledgerFile)
    /** Files of a newer app version, by version: not acknowledged (an update reads them), but not read again by this process. */
    private val skippedVersions = HashMap<String, String>()
    private var firstSync: Fetched? = null
    private val index = CloudRecordIndex()

    private val statusFlow = MutableStateFlow(restingStatus())
    private val awaitingFlow = MutableStateFlow(false)
    /** The status line of the settings. */
    val status: StateFlow<CloudSyncStatus> = statusFlow
    /** True while the first-sync choice waits for the user (both this device and the cloud hold data). */
    val isAwaitingFirstSyncChoice: StateFlow<Boolean> = awaitingFlow

    /** Files read in one sync, combined. */
    private class Fetched(val database: TabulaDatabase, val hashes: Map<String, List<String>>, val versions: Map<String, String>)

    private fun restingStatus(): CloudSyncStatus = ledger.lastSyncedAt?.let(CloudSyncStatus::Synced) ?: CloudSyncStatus.NotSyncedYet

    /** Fetches, merges and writes what changed. Never throws; the outcome is in [status]. */
    suspend fun sync() = running.withLock {
        if (awaitingFlow.value) return@withLock
        statusFlow.value = CloudSyncStatus.Syncing
        statusFlow.value = guarded {
            if (!fetch()) return@guarded statusFlow.value
            if (awaitingFlow.value) CloudSyncStatus.NotSyncedYet else send()
        }
    }

    /** The user's answer to the first-sync question. */
    suspend fun choose(choice: FirstSyncChoice) = running.withLock {
        val fetched = firstSync ?: return@withLock
        awaitingFlow.value = false
        firstSync = null
        statusFlow.value = CloudSyncStatus.Syncing
        statusFlow.value = guarded { if (apply(fetched, choice)) send() else restingStatus() }
    }

    /** Sync was switched off: unanswered questions go, the ledger stays. */
    fun stopped() {
        awaitingFlow.value = false
        firstSync = null
        if (statusFlow.value != CloudSyncStatus.CloudDataDeleted) statusFlow.value = CloudSyncStatus.Off
    }

    private suspend fun guarded(work: suspend () -> CloudSyncStatus): CloudSyncStatus = try {
        work()
    } catch (_: CloudTransportError.NotAuthorized) {
        CloudSyncStatus.NoAccount
    } catch (_: CloudTransportError.QuotaExceeded) {
        CloudSyncStatus.QuotaExceeded
    } catch (_: CloudTransportError) {
        restingStatus()   // the next sync tries again
    }

    // Fetch

    /** Reads and merges the changed files; false when the sync ends here ([status] is set then). */
    private suspend fun fetch(): Boolean {
        val account = withContext(io) { transport.account() }
        val known = ledger.systemFields[accountKey]?.text
        if (known != account) {
            if (known != null) reset()   // the ledger described another account's folder; local data stays, this is a first sync again
            ledger = ledger.copy(systemFields = ledger.systemFields + (accountKey to account.data))
        }
        val listed = withContext(io) { transport.list() }.associateBy { it.id }
        skippedVersions.keys.retainAll(listed.keys)
        val gone = knownFiles().keys - listed.keys
        if (gone.isNotEmpty()) {
            if (gone.size == knownFiles().size && withContext(io) { isGone(gone.first()) }) {
                folderWasDeleted()
                return false
            }
            // Records only those files held must be written again.
            ledger = ledger.copy(serverHashes = emptyMap(), systemFields = ledger.systemFields.filter { (key, value) ->
                key.removePrefix(filePrefix) !in gone && !(key == ownKey && value.text in gone)
            })
        }
        val fetched = read(listed.values.filter { it.version != knownFiles()[it.id] && it.version != skippedVersions[it.id] })
        if (!ledger.initialSyncDone && CloudFirstSync.needsChoice(host.database, fetched.database)) {
            firstSync = fetched
            awaitingFlow.value = true
            return true
        }
        if (apply(fetched, FirstSyncChoice.merge)) return true
        statusFlow.value = restingStatus()
        return false
    }

    /** The list could lag behind: only a direct "not found" counts. */
    private fun isGone(id: String): Boolean = try {
        transport.read(id)
        false
    } catch (_: CloudTransportError.NotFound) {
        true
    }

    private suspend fun read(files: List<CloudFile>): Fetched = withContext(io) {
        var combined = TabulaDatabase(settings = CloudRecordBatch(emptyList()).database.settings)
        val hashes = HashMap<String, MutableList<String>>()
        val versions = HashMap<String, String>()
        for (file in files) {
            val content = try {
                transport.read(file.id)
            } catch (_: CloudTransportError.NotFound) {
                continue   // deleted since the list
            }
            val decoded = try {
                CloudSnapshot.decode(content)
            } catch (_: Exception) {   // not a Tabula file: noted, so it is not read again until it changes
                versions[file.id] = file.version
                skippedVersions.remove(file.id)
                continue
            }
            val batch = CloudRecordBatch(decoded.records, decoded.unknownNames)
            combined = SyncMerge.merge(combined, batch.database)
            batch.hashes.forEach { (name, hash) -> hashes.getOrPut(name) { ArrayList() } += hash }
            if (decoded.isNewerFormat || batch.holdsBackState) skippedVersions[file.id] = file.version
            else { versions[file.id] = file.version; skippedVersions.remove(file.id) }
        }
        Fetched(combined, hashes, versions)
    }

    /** Merges [fetched], saves the store, then notes what the folder holds; false when that did not work (it is read again then). */
    private suspend fun apply(fetched: Fetched, choice: FirstSyncChoice): Boolean {
        if (fetched.hashes.isNotEmpty()) {
            if (!host.merge(DatabaseMutation.mergeRemote(fetched.database, choice)) || !host.flush()) return false
            val local = host.database?.let { hashes(it) }.orEmpty()
            // When files differ in a record, the one equal to ours counts; without any equal one, ours is written.
            val noted = fetched.hashes.mapValues { (name, found) -> local[name]?.takeIf { it in found } ?: found.last() }
            ledger = ledger.copy(serverHashes = ledger.serverHashes + noted)
        }
        ledger = ledger.copy(systemFields = ledger.systemFields + fetched.versions.map { (id, version) -> filePrefix + id to version.data }, initialSyncDone = true)
        save()
        return true
    }

    // Send

    private suspend fun send(): CloudSyncStatus {
        // Only what is on disk is written and noted: the snapshot is taken before the save that covers it.
        val database = host.database
        if (!host.flush()) return restingStatus()
        val records = database?.let { withContext(io) { index.records(it) } }.orEmpty()
        val (tooLarge, fitting) = records.partition { it.record.isTooLarge }
        if (ledger.pendingHashed(fitting).isNotEmpty()) {
            val content = withContext(io) { CloudSnapshot.encode(fitting.map { it.record }) }
            val own = ledger.systemFields[ownKey]?.text
            val written = withContext(io) { if (own == null) transport.create("device-${UUID.randomUUID()}.json.gz", content) else transport.update(own, content) }
            ledger = ledger.copy(
                serverHashes = ledger.serverHashes + fitting.map { it.record.name to it.hash },
                systemFields = ledger.systemFields + (ownKey to written.id.data) + (filePrefix + written.id to written.version.data),
            )
        }
        ledger = ledger.copy(lastSyncedAt = host.now)
        save()
        return when {
            tooLarge.isNotEmpty() -> CloudSyncStatus.ItemsTooLarge
            skippedVersions.isNotEmpty() -> CloudSyncStatus.NewerAppVersion
            else -> restingStatus()
        }
    }

    // Ledger

    private suspend fun hashes(database: TabulaDatabase): Map<String, String> =
        withContext(io) { index.records(database).associate { it.record.name to it.hash } }

    private fun knownFiles(): Map<String, String> =
        ledger.systemFields.filterKeys { it.startsWith(filePrefix) }.entries.associate { it.key.removePrefix(filePrefix) to it.value.text }

    /** The user deleted the app's data in the cloud: local data stays, nothing is written again until sync is switched on again. */
    private suspend fun folderWasDeleted() {
        reset()
        save()
        statusFlow.value = CloudSyncStatus.CloudDataDeleted
        host.switchOff()
    }

    private fun reset() {
        ledger = CloudSyncLedger()
        skippedVersions.clear()
    }

    private suspend fun save() {
        val ledger = ledger
        withContext(io) { runCatching { ledger.save(ledgerFile) } }   // shortcut: a failed write only costs reading and writing again
    }

    private companion object {
        const val accountKey = "account"
        const val ownKey = "own"
        const val filePrefix = "file:"
        val String.data get() = Data(toByteArray())
        val Data.text get() = String(bytes)
    }
}
