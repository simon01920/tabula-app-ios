package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*

/** Loads and saves the whole database. Functions block: call them off the main thread. */
interface TabulaRepository {
    /**
     * The stored database. Throws [RepositoryError.NotFound] when nothing has been saved yet (first launch → onboarding) and never
     * returns an empty database in place of unreadable data.
     */
    fun load(): TabulaDatabase

    /** Replaces the stored database. Only databases of the current schema version are accepted. */
    fun save(database: TabulaDatabase)
}

/** Why a stored file could not be used. */
sealed interface CorruptionReason {
    data object Missing : CorruptionReason
    data object Empty : CorruptionReason
    /** I/O error. */
    data class Unreadable(val detail: String) : CorruptionReason
    /** Not valid JSON, or the root is not an object. */
    data class InvalidJSON(val detail: String) : CorruptionReason
    /** The root object has no integer `schemaVersion`. */
    data object MissingSchemaVersion : CorruptionReason
    /** No migration path from the file's version, or a migration step failed. */
    data class MigrationFailed(val fromVersion: Int, val detail: String) : CorruptionReason
    /** Valid JSON of the current version that does not decode as a `TabulaDatabase`. */
    data class DecodingFailed(val detail: String) : CorruptionReason
}

/** Errors of [TabulaRepository] implementations. */
sealed class RepositoryError(message: String) : Exception(message) {
    /** Nothing stored yet (no database file and no backup). */
    class NotFound : RepositoryError("nothing stored")
    /** Neither the database nor its backup can be used. The files are left for support. */
    data class Unrecoverable(val primary: CorruptionReason, val backup: CorruptionReason) :
        RepositoryError("database: $primary, backup: $backup")
    /** The stored file was written by a newer app version; the repository is read-only until the app updates. */
    data class ReadOnly(val fileSchemaVersion: Int) : RepositoryError("read-only: schema version $fileSchemaVersion")
    /** The stored file was written by a newer app version and cannot even be read by this version. */
    data class NewerSchemaUnreadable(val fileSchemaVersion: Int, val detail: String) :
        RepositoryError("schema version $fileSchemaVersion: $detail")
    /** [TabulaRepository.save] was called with a database whose `schemaVersion` is not the current one. */
    data class UnsupportedSchemaVersion(val version: Int) : RepositoryError("schema version $version")
    /** Writing failed; the previously stored state is intact. */
    data class WriteFailed(val detail: String) : RepositoryError(detail)
}

/** Something the repository did to recover while loading, for the app to surface. The UI owns the text. */
sealed interface RecoveryEvent {
    /** The last good backup was loaded and written back as the database. Changes saved after that backup are lost. */
    data class RestoredFromBackup(val primaryProblem: CorruptionReason) : RecoveryEvent
    /** The corrupt database file was kept for diagnostics. */
    data class QuarantinedCorruptFile(val fileName: String) : RecoveryEvent
    /** A save had been interrupted; its temporary file was discarded and the previous state loaded. */
    data class DiscardedIncompleteWrite(val fileName: String) : RecoveryEvent
}

/** What [FileRepository.load] found. */
data class LoadReport(
    /** The file the returned database was read from. */
    val source: Source,
    /** Schema version found in the file (before migration). */
    val fileSchemaVersion: Int,
    /** True when the file was migrated on load (written on the next save). */
    val migrated: Boolean = false,
    /** True when the file is from a newer app version: the data is shown, but saving throws. */
    val isReadOnly: Boolean = false,
    /** Recovery steps taken, in order. */
    val events: List<RecoveryEvent> = emptyList(),
) {
    enum class Source { primary, backup }
}

/** A repository in memory (tests, previews). Stores the canonical form. */
class InMemoryRepository(database: TabulaDatabase? = null) : TabulaRepository {
    private var stored: TabulaDatabase? = database?.canonicalized()
    /** Number of successful saves (for tests). */
    var saveCount = 0
        private set

    @Synchronized override fun load(): TabulaDatabase = stored ?: throw RepositoryError.NotFound()

    @Synchronized override fun save(database: TabulaDatabase) {
        if (database.schemaVersion != TabulaDatabase.currentSchemaVersion) {
            throw RepositoryError.UnsupportedSchemaVersion(database.schemaVersion)
        }
        stored = database.canonicalized()
        saveCount += 1
    }
}
