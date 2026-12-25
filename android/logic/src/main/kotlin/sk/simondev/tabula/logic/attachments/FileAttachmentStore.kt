package sk.simondev.tabula.logic.attachments

import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.parseUUID
import sk.simondev.tabula.core.model.uuidString
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.UUID

/**
 * Attachment files in a directory; serialises every operation, so quota checks cannot race two imports. Layout under [root]:
 *
 *     Attachments/<UUID>/<sanitized name>      one folder per AttachmentRef ID (uppercase UUID), one file inside
 *     Attachments/.staging/<random UUID>/...   in-progress copy-ins; renamed into place when complete
 *
 * [clock] stamps imports and drives the grace period: always the real clock in the app, injectable for tests.
 */
class FileAttachmentStore(
    val root: File, private val policy: AttachmentCleanupPolicy = AttachmentCleanupPolicy(), private val clock: () -> Instant = Instant::now,
) : AttachmentStore {
    private val staging = File(root, stagingName)
    private val protectedByOwner = HashMap<UUID, Set<UUID>>()

    private fun folder(id: UUID) = File(root, id.uuidString)

    @Synchronized override fun importFile(
        source: File, id: EntityID<AttachmentRef>, suggestedName: String, contentType: String?, quota: AttachmentQuota,
    ): StoredAttachmentFile {
        if (!Files.exists(source.toPath(), NOFOLLOW_LINKS)) throw AttachmentStoreError.SourceUnreadable()
        if (!Files.isRegularFile(source.toPath(), NOFOLLOW_LINKS)) throw AttachmentStoreError.NotARegularFile()
        return importStream({ source.inputStream() }, source.length(), id, suggestedName, contentType, quota)
    }

    /** On any failure the staging folder is removed and nothing is visible. */
    @Synchronized override fun importStream(
        open: () -> InputStream?, knownSize: Long?, id: EntityID<AttachmentRef>, suggestedName: String, contentType: String?,
        quota: AttachmentQuota,
    ): StoredAttachmentFile {
        val available = if (quota.limitBytes == null) null else quota.available(usage())
        if (available != null && knownSize != null && knownSize > available) throw AttachmentStoreError.QuotaExceeded(knownSize, available)
        val target = folder(id.uuid)
        if (target.exists()) throw AttachmentStoreError.AlreadyExists()
        val name = AttachmentFileName.sanitize(suggestedName)
        val stagingFolder = File(staging, UUID.randomUUID().uuidString)
        try {
            Files.createDirectories(stagingFolder.toPath())
            val stagedFile = File(stagingFolder, name)
            // The size a document provider reports can be missing or wrong, so the copied bytes decide.
            val size = copy(open, stagedFile, available)
            // Stamp the import time, so the grace period starts now.
            val now = FileTime.from(clock())
            Files.setLastModifiedTime(stagedFile.toPath(), now)
            Files.setLastModifiedTime(stagingFolder.toPath(), now)
            Files.move(stagingFolder.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return StoredAttachmentFile(name, size, AttachmentContentType.resolve(contentType, name))
        } catch (error: IOException) {
            throw AttachmentStoreError.IoFailure(error.toString())
        } finally {
            stagingFolder.deleteRecursively() // gone already after a successful move
        }
    }

    /** Copies until the end or until [available] bytes are exceeded; returns the size. */
    private fun copy(open: () -> InputStream?, to: File, available: Long?): Long {
        val input = try {
            open()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: throw AttachmentStoreError.SourceUnreadable()
        var size = 0L
        input.use {
            FileOutputStream(to).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = try {
                        input.read(buffer)
                    } catch (_: IOException) {
                        throw AttachmentStoreError.SourceUnreadable()
                    }
                    if (count < 0) break
                    size += count
                    if (available != null && size > available) throw AttachmentStoreError.QuotaExceeded(size, available)
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        return size
    }

    override fun file(id: EntityID<AttachmentRef>, fileName: String?): File? {
        if (fileName == null || !AttachmentFileName.isSafeStoredName(fileName)) return null
        return File(folder(id.uuid), fileName).takeIf { it.isFile }
    }

    @Synchronized override fun deleteFiles(id: EntityID<AttachmentRef>) {
        if (!folder(id.uuid).deleteRecursively()) throw AttachmentStoreError.IoFailure("delete ${id.uuidString}")
    }

    @Synchronized override fun totalUsage(): Long = usage()

    private fun usage(): Long = entries().sumOf { it.byteCount }

    @Synchronized override fun setProtectedIDs(ids: Set<UUID>, owner: UUID) { protectedByOwner[owner] = ids }

    @Synchronized override fun clearProtection(owner: UUID) { protectedByOwner -= owner }

    @Synchronized override fun cleanUpOrphans(liveIDs: Set<UUID>): AttachmentCleanupReport {
        val now = clock()
        val found = entries().associateBy { it.id }
        val doomed = policy.deletable(found.values.toList(), liveIDs, protectedByOwner.values.flatten().toSet(), now)
        val (deleted, failed) = doomed.partition { folder(it).deleteRecursively() }
        val abandoned = staging.listFiles().orEmpty().count {
            policy.isAbandonedStaging(stats(it.toPath()).second, now) && it.deleteRecursively()
        }
        return AttachmentCleanupReport(
            deleted, deleted.sumOf { found.getValue(it).byteCount }, kept = found.size - doomed.size, removedStaging = abandoned,
            failures = failed.map { it.uuidString },
        )
    }

    /**
     * Every real `<UUID>/` folder under the root. Non-UUID names, `.staging`, loose files and symbolic links (even to a folder) are ignored, so
     * they are neither counted nor ever deleted.
     */
    internal fun entries(): List<AttachmentDirectoryEntry> = root.list().orEmpty().mapNotNull { name ->
        val id = parseUUID(name) ?: return@mapNotNull null
        val path = File(root, name).toPath()
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return@mapNotNull null
        val (bytes, newest) = stats(path)
        AttachmentDirectoryEntry(id, bytes, newest)
    }

    /** Bytes of the regular files below [path] and the newest modification date; links are not followed. */
    private fun stats(path: Path): Pair<Long, Instant> = try {
        Files.walk(path).use { stream ->
            var bytes = 0L
            var newest = Instant.MIN
            for (item in stream) {
                newest = maxOf(newest, Files.getLastModifiedTime(item, NOFOLLOW_LINKS).toInstant())
                if (Files.isRegularFile(item, NOFOLLOW_LINKS)) bytes += Files.size(item)
            }
            bytes to newest
        }
    } catch (_: IOException) {
        0L to Instant.MAX // unreadable: counts as recent, so it is kept
    }

    companion object {
        const val stagingName = ".staging"

        /** The attachments root for a database directory. */
        fun root(forStoreDirectory: File): File = File(forStoreDirectory, "Attachments")
    }
}
