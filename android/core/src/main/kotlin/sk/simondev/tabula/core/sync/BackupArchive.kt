package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

/**
 * A full backup: a manifest plus the database JSON, in one file. The same file on iOS and Android.
 *
 * ```
 * TABULA-BACKUP\n
 * {"createdAt":…,"databaseByteCount":…,"entityCounts":{…},"format":"tabula.backup","formatVersion":1,"schemaVersion":1,"sha256":"…"}\n
 * <database JSON, pretty-printed, exactly databaseByteCount bytes>
 * ```
 * Import verifies byte count and checksum before decoding anything. Attachment files are not part of the archive.
 */
@ConsistentCopyVisibility
data class BackupArchive private constructor(val manifest: Manifest, /** The bytes the checksum covers. */ val databaseData: Data) {
    /** Archive metadata. */
    data class Manifest(
        /** Always [formatName]. */
        val format: String,
        /** Version of this container format. */
        val formatVersion: Int,
        /** `schemaVersion` of the contained database. */
        val schemaVersion: Int,
        /** When the backup was made (injected). */
        val createdAt: Instant,
        /** Live (non-deleted) entities per `EntityType` name, for the import preview. */
        val entityCounts: Map<String, Int>,
        val databaseByteCount: Int,
        /** Lowercase hex SHA-256 of the database bytes. */
        val sha256: String,
    ) : JSONEncodable {
        override fun toJSON() = jsonObject(
            "format" to format, "formatVersion" to formatVersion, "schemaVersion" to schemaVersion, "createdAt" to createdAt,
            "entityCounts" to entityCounts, "databaseByteCount" to databaseByteCount, "sha256" to sha256,
        )

        companion object : JSONDecodable<Manifest> {
            override fun fromJSON(json: JSONValue) = Manifest(
                json.need("format", Decode.string), json.need("formatVersion", Decode.int), json.need("schemaVersion", Decode.int),
                json.need("createdAt", Decode.instant), json.need("entityCounts", Decode.map(Decode.int)),
                json.need("databaseByteCount", Decode.int), json.need("sha256", Decode.string),
            )
        }
    }

    /** The archive file bytes. */
    fun encoded(): ByteArray = "$magicLine\n${TabulaJSON.encodeToString(manifest)}\n".toByteArray() + databaseData.bytes

    /** Decodes the contained database, migrating an older one. A newer one throws [BackupArchiveError.NewerSchema]. */
    fun database(migrations: MigrationChain = MigrationChain.standard): TabulaDatabase =
        when (val outcome = DatabaseFileDecoder.decode(databaseData.bytes, migrations)) {
            is DatabaseFileDecoder.Outcome.Current -> outcome.database
            is DatabaseFileDecoder.Outcome.Migrated -> outcome.database
            is DatabaseFileDecoder.Outcome.Newer -> throw BackupArchiveError.NewerSchema(outcome.version)
            is DatabaseFileDecoder.Outcome.Corrupt -> throw BackupArchiveError.UnreadableDatabase(outcome.reason)
        }

    companion object {
        /** The first line of every archive. */
        const val magicLine = "TABULA-BACKUP"
        /** The container format version this app writes and reads. */
        const val formatVersion = 1
        const val formatName = "tabula.backup"

        /** Builds an archive of [database]. */
        fun make(from: TabulaDatabase, createdAt: Instant): BackupArchive {
            val data = from.encoded(pretty = true)
            val counts = liveCounts(from)
            val manifest =
                Manifest(formatName, formatVersion, from.schemaVersion, createdAt, counts, data.size, TabulaSHA256.hexDigest(data))
            return BackupArchive(manifest, Data(data))
        }

        internal fun liveCounts(database: TabulaDatabase): Map<String, Int> = mapOf(EntityType.settings.name to 1) +
            EntityCollection.all.associate { it.type.entityType.name to it.get(database).count { entity -> !entity.isDeleted } }

        /** Parses an archive and verifies its integrity (format, byte count, SHA-256). Does not decode the database. */
        fun decode(from: ByteArray): BackupArchive {
            val magic = "$magicLine\n".toByteArray()
            val manifestEnd = (magic.size until from.size).firstOrNull { from[it] == '\n'.code.toByte() }
            if (manifestEnd == null || !from.copyOf(magic.size).contentEquals(magic)) throw BackupArchiveError.NotABackup()
            val manifest = try {
                TabulaJSON.decode(Manifest, from.copyOfRange(magic.size, manifestEnd))
            } catch (error: DecodingError) {
                throw BackupArchiveError.MalformedManifest(error.toString())
            }
            if (manifest.format != formatName) throw BackupArchiveError.NotABackup()
            if (manifest.formatVersion > formatVersion) throw BackupArchiveError.UnsupportedFormatVersion(manifest.formatVersion)
            val database = from.copyOfRange(manifestEnd + 1, from.size)
            if (database.size != manifest.databaseByteCount) {
                throw BackupArchiveError.ByteCountMismatch(manifest.databaseByteCount, database.size)
            }
            val checksum = TabulaSHA256.hexDigest(database)
            if (checksum != manifest.sha256.lowercase()) throw BackupArchiveError.ChecksumMismatch(manifest.sha256, checksum)
            return BackupArchive(manifest, Data(database))
        }
    }
}

/** Errors of [BackupArchive]. */
sealed class BackupArchiveError(message: String) : Exception(message) {
    /** Not a Tabula backup file. */
    class NotABackup : BackupArchiveError("not a backup")
    /** A container format from a newer app version. */
    data class UnsupportedFormatVersion(val version: Int) : BackupArchiveError("format version $version")
    data class MalformedManifest(val detail: String) : BackupArchiveError(detail)
    /** The database part is truncated or padded. */
    data class ByteCountMismatch(val expected: Int, val actual: Int) : BackupArchiveError("$actual bytes instead of $expected")
    data class ChecksumMismatch(val expected: String, val actual: String) : BackupArchiveError("checksum $actual instead of $expected")
    /** The database was written by a newer app version. */
    data class NewerSchema(val version: Int) : BackupArchiveError("schema version $version")
    /** The database part cannot be decoded. */
    data class UnreadableDatabase(val reason: CorruptionReason) : BackupArchiveError(reason.toString())
}

/** Applies a backup's database to the current one in a way that survives sync. */
object BackupRestore {
    enum class Mode {
        /** Field-level merge: nothing newer is lost; deleted items stay deleted unless the backup holds a later write. */
        merge,
        /**
         * The result shows exactly the backup's content, as **new local mutations** stamped now (changed fields re-stamped, entities
         * missing from the backup tombstoned, deleted ones restored), so the restore also wins on other devices after sync.
         */
        replace,
    }

    /** The database after applying [backup] to [current]. */
    fun apply(backup: TabulaDatabase, to: TabulaDatabase, mode: Mode, clock: TimestampClock, now: Instant): TabulaDatabase {
        if (mode == Mode.merge) return SyncMerge.merge(local = to, remote = backup)
        // Whether to sync is a device choice: a restore must not switch it.
        val settings = backup.settings.copy(id = to.settings.id, syncEnabled = to.settings.syncEnabled)
        val start = to.copy(settings = MutationStamper.stamp(to.settings, settings, clock, now))
        return EntityCollection.all.fold(start) { result, collection -> replace(collection, result, backup, clock, now) }
            .copy(unknownFields = backup.unknownFields).canonicalized()
    }

    private fun <E : SyncEntity> replace(
        collection: EntityCollection<E>, current: TabulaDatabase, backup: TabulaDatabase, clock: TimestampClock, now: Instant,
    ): TabulaDatabase {
        val currentByID = collection.get(current).asReversed().associateBy { it.id }
        val restored = collection.get(backup).sortedBy { it.id }.map { MutationStamper.stamp(currentByID[it.id], it, clock, now) }
        val backupIDs = restored.mapTo(HashSet()) { it.id }
        val removed = collection.get(current).sortedBy { it.id }.filter { it.id !in backupIDs }
            .map { if (it.isDeleted) it else MutationStamper.delete(it, clock, now) }
        return collection.set(current, restored + removed)
    }
}

/** A backup archive of the stored database. */
fun TabulaRepository.exportBackup(createdAt: Instant): BackupArchive = BackupArchive.make(load(), createdAt)
