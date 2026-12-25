package sk.simondev.tabula.logic.attachments

import sk.simondev.tabula.core.entitlements.EntitlementsProvider
import sk.simondev.tabula.core.entitlements.Limit
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.SubjectOrder
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.uuidString
import java.io.File
import java.io.InputStream
import java.time.Duration
import java.time.Instant
import java.util.UUID

// Attachment file storage contract: the database holds only `AttachmentRef`s; the bytes live in
// `<store directory>/Attachments/<attachment UUID>/<sanitized file name>` next to the database.
//
// Data-loss rules:
// 1. Copy-in is atomic: bytes are staged in `Attachments/.staging/<random>/` and the finished folder is renamed to `Attachments/<UUID>`, so
//    a folder either holds the complete file or does not exist.
// 2. A file whose UUID is referenced by a live `AttachmentRef` (live task, ref not tombstoned) is never deleted.
// 3. Orphans are deleted only when they are older than `AttachmentCleanupPolicy.gracePeriod` and not protected by an open editor, so an
//    editor that has added a file but not saved yet is never raced, and a cancelled editor's files are removed later.
// 4. Entries the store does not recognise (non-UUID names, loose files) are never touched.
// 5. Cleanup never runs without a successfully loaded, writable database (`AttachmentCleanupGate`).

/** What a successful copy-in stored. The values go into the `AttachmentRef`. */
data class StoredAttachmentFile(val fileName: String, val byteCount: Long, /** Uniform type identifier. */ val contentType: String)

/** Why a store operation failed. */
sealed class AttachmentStoreError(message: String) : Exception(message) {
    /** The file would exceed the quota. Bytes: needed for this file, still available. */
    data class QuotaExceeded(val needed: Long, val available: Long) : AttachmentStoreError("needs $needed bytes, $available available")
    /** The source could not be read. */
    class SourceUnreadable : AttachmentStoreError("source unreadable")
    /** The source is a folder, symbolic link or other non-regular file. */
    class NotARegularFile : AttachmentStoreError("not a regular file")
    /** A folder for this attachment ID already exists (IDs are never reused). */
    class AlreadyExists : AttachmentStoreError("already exists")
    /** A file-system operation failed (message for logs only). */
    data class IoFailure(val detail: String) : AttachmentStoreError(detail)
}

/** The attachment quota; null = unlimited. */
data class AttachmentQuota(val limitBytes: Long?) {
    /** The quota of the current tier (10⁶ bytes per MB). */
    constructor(entitlements: EntitlementsProvider) : this(entitlements.limit(Limit.attachmentQuotaMB)?.let { maxOf(0, it) * 1_000_000L })

    /** Bytes still available at [currentUsage] (never negative), or null when unlimited. */
    fun available(currentUsage: Long): Long? = limitBytes?.let { maxOf(0, it - maxOf(0, currentUsage)) }

    /** True when a file of [adding] bytes fits at [currentUsage]. */
    fun allows(adding: Long, currentUsage: Long): Boolean = available(currentUsage).let { it == null || adding <= it }

    companion object {
        val unlimited = AttachmentQuota(null as Long?)
    }
}

/** One `Attachments/<UUID>/` folder as found on disk. */
data class AttachmentDirectoryEntry(
    val id: UUID,
    /** Total bytes of the files inside. */
    val byteCount: Long,
    /** Newest modification date of the folder and its files (the import stamps it with the import time). */
    val lastModified: Instant,
)

/** Which folders a cleanup may delete (rules 2–3 above). */
data class AttachmentCleanupPolicy(
    /** Files younger than this are kept even without a live ref (unsaved editors, app killed mid-edit). */
    val gracePeriod: Duration = Duration.ofHours(24),
    /** Abandoned staging folders (interrupted imports) older than this are removed. */
    val stagingMaxAge: Duration = Duration.ofHours(1),
) {
    /**
     * IDs of [entries] that are orphans and old enough to delete, sorted. An entry dated in the future (clock moved back) counts as recent, so
     * it is kept.
     */
    fun deletable(entries: List<AttachmentDirectoryEntry>, liveIDs: Set<UUID>, protectedIDs: Set<UUID>, now: Instant): List<UUID> =
        entries.filter { it.id !in liveIDs && it.id !in protectedIDs && Duration.between(it.lastModified, now) >= gracePeriod }
            .map { it.id }.sortedBy { it.uuidString }

    /** True when a staging folder last modified at [lastModified] is abandoned. */
    fun isAbandonedStaging(lastModified: Instant, now: Instant): Boolean = Duration.between(lastModified, now) >= stagingMaxAge
}

/** The attachment IDs a database still needs, and the order of an editor's refs. */
object AttachmentReferences {
    /** IDs of every non-tombstoned `AttachmentRef` of every non-tombstoned task (all kinds). */
    fun liveIDs(database: TabulaDatabase): Set<UUID> =
        database.tasks.filter { !it.isDeleted }.flatMap { it.attachments }.filter { !it.meta.isDeleted }.mapTo(HashSet()) { it.id.uuid }

    /** The live refs in display order. */
    fun visible(refs: List<AttachmentRef>): List<AttachmentRef> =
        refs.filter { !it.meta.isDeleted }.sortedWith(compareBy({ it.sortIndex }, { it.id }))

    /** [refs] with the live ones renumbered in [order]; tombstones and unknown IDs untouched. */
    fun reordered(refs: List<AttachmentRef>, order: List<EntityID<AttachmentRef>>): List<AttachmentRef> =
        refs.map { if (it.meta.isDeleted || it.id !in order) it else it.copy(sortIndex = order.indexOf(it.id)) }

    /** The `sortIndex` for a ref appended after the live ones; never overflows (then the tie is ordered by ID). */
    fun nextSortIndex(refs: List<AttachmentRef>): Int =
        SubjectOrder.appendedIndex(after = refs.filter { !it.meta.isDeleted }.map { it.sortIndex }) ?: Int.MAX_VALUE
}

/**
 * The IDs an open attachment editor protects: every ID it has shown or added since it opened (also the ones removed again), so nothing it
 * touched can be cleaned up before it closes. Grows only.
 */
class AttachmentEditorProtection {
    private val recorded = HashSet<UUID>()
    val ids: Set<UUID> get() = recorded.toSet()

    /** Adds the IDs of [refs] (tombstones included); true when the set grew. */
    fun record(refs: List<AttachmentRef>): Boolean = recorded.addAll(refs.map { it.id.uuid })

    /** Adds one ID (an import that is still copying); true when the set grew. */
    fun record(id: EntityID<AttachmentRef>): Boolean = recorded.add(id.uuid)
}

/** Whether a cleanup may run now (rule 5). */
object AttachmentCleanupGate {
    /**
     * True only for a loaded, writable database whose last save did not fail and that was not recovered from a backup or a discarded write in
     * this session (the files of the lost changes are kept until the next launch).
     */
    fun mayRun(databaseLoaded: Boolean, isReadOnly: Boolean, hasProblem: Boolean, recoveredThisSession: Boolean, lastSaveFailed: Boolean): Boolean =
        databaseLoaded && !isReadOnly && !hasProblem && !recoveredThisSession && !lastSaveFailed
}

/** What a cleanup did. */
data class AttachmentCleanupReport(
    /** Deleted orphan folders. */
    val deleted: List<UUID> = emptyList(),
    /** Bytes freed by [deleted]. */
    val freedBytes: Long = 0,
    /** Folders kept because they are live, protected or still in the grace period. */
    val kept: Int = 0,
    /** Abandoned staging folders removed. */
    val removedStaging: Int = 0,
    /** Deletions that failed (logged; retried by the next cleanup). */
    val failures: List<String> = emptyList(),
)

/** File storage for attachment bytes. All functions block and are serialised: call them on `Dispatchers.IO`. */
interface AttachmentStore {
    /**
     * Copies a document in atomically as `Attachments/<id>/<sanitized suggestedName>`. [open] opens it (null = no access); [knownSize] is only
     * used to refuse early. Throws [AttachmentStoreError]; nothing is stored then.
     */
    fun importStream(
        open: () -> InputStream?, knownSize: Long? = null, id: EntityID<AttachmentRef>, suggestedName: String, contentType: String?,
        quota: AttachmentQuota,
    ): StoredAttachmentFile

    /** The same for a file; folders and links are refused. */
    fun importFile(
        source: File, id: EntityID<AttachmentRef>, suggestedName: String, contentType: String?, quota: AttachmentQuota,
    ): StoredAttachmentFile

    /** The stored file, or null when the name is unsafe or the file is missing (e.g. a ref synced from another device). */
    fun file(id: EntityID<AttachmentRef>, fileName: String?): File?

    /** Deletes `Attachments/<id>` (nothing when missing). Only for refs known to be gone; editors never call it. */
    fun deleteFiles(id: EntityID<AttachmentRef>)

    /** Bytes used by all attachment folders (staging excluded). */
    fun totalUsage(): Long

    /** Marks [ids] as in use by an open editor ([owner]), replacing its previous set. */
    fun setProtectedIDs(ids: Set<UUID>, owner: UUID)

    /** Ends an editor's protection. */
    fun clearProtection(owner: UUID)

    /** Deletes orphan folders per [AttachmentCleanupPolicy] and removes abandoned staging folders. */
    fun cleanUpOrphans(liveIDs: Set<UUID>): AttachmentCleanupReport
}
