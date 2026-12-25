package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.io.File

/** Classifies and decodes stored database bytes (database file, backup file, backup archive). */
internal object DatabaseFileDecoder {
    sealed interface Outcome {
        /** Current version, decoded. */
        data class Current(val database: TabulaDatabase) : Outcome
        /** Older version, migrated with the chain and decoded. */
        data class Migrated(val database: TabulaDatabase, val fromVersion: Int) : Outcome
        /** Newer version; decoded if this version can read it. */
        data class Newer(val version: Int, val database: TabulaDatabase?, val detail: String) : Outcome
        /** Unusable. */
        data class Corrupt(val reason: CorruptionReason) : Outcome
    }

    fun decode(data: ByteArray, migrations: MigrationChain): Outcome {
        if (data.isEmpty()) return Outcome.Corrupt(CorruptionReason.Empty)
        val root = try {
            TabulaJSON.parse(data)
        } catch (error: DecodingError) {
            return Outcome.Corrupt(CorruptionReason.InvalidJSON(error.toString()))
        }
        if (root !is JSONValue.Object) return Outcome.Corrupt(CorruptionReason.InvalidJSON("root is not an object"))
        val version = MigrationChain.schemaVersion(root) ?: return Outcome.Corrupt(CorruptionReason.MissingSchemaVersion)
        if (version < migrations.targetVersion) {
            return try {
                Outcome.Migrated(TabulaDatabase.fromJSON(migrations.migrate(root)), version)
            } catch (error: Exception) {
                Outcome.Corrupt(CorruptionReason.MigrationFailed(version, error.toString()))
            }
        }
        val isNewer = version > migrations.targetVersion
        return try {
            val database = TabulaDatabase.fromJSON(root)
            if (isNewer) Outcome.Newer(version, database, "") else Outcome.Current(database)
        } catch (error: DecodingError) {
            if (isNewer) Outcome.Newer(version, null, error.toString())
            else Outcome.Corrupt(CorruptionReason.DecodingFailed(error.toString()))
        }
    }
}

/**
 * The on-disk repository: one JSON file in a directory the app injects.
 *
 * Files (with the default base name `tabula`):
 * - `tabula.json`: the database (canonical compact JSON);
 * - `tabula.backup.json`: the **last good** database, the previous `tabula.json`, rotated in on every save but only from a file known
 *   to be good (never a corrupt or newer-version file);
 * - `.tabula.json.tmp`, `.tabula.backup.json.tmp`: temporary files of an in-progress save;
 * - `tabula.corrupt.json`: the last corrupt database file, kept for diagnostics after recovery;
 * - `tabula.premigration-v<N>.json`: a copy taken before the first migration from version N.
 *
 * **Atomic save:** write the new bytes to the temporary file and `fsync`, link (or copy) the current good file to the backup's
 * temporary name and rename it onto the backup, then rename the temporary file onto `tabula.json`. Files are never modified in place. A
 * crash at any point leaves `tabula.json` either completely old or completely new.
 *
 * **Load:** the database file, else the backup (which is then written back and reported), else a typed error (never an empty
 * database). An older file is migrated; a newer file is opened **read-only** and never overwritten.
 *
 * Use one instance per process; only the app process saves.
 */
class FileRepository(
    val directory: File,
    /** Base name of the files. */
    val baseName: String = "tabula",
    private val fileSystem: RepositoryFileSystem = DiskFileSystem(),
    private val migrations: MigrationChain = MigrationChain.standard,
) : TabulaRepository {
    private sealed interface PrimaryState {
        data object Unknown : PrimaryState
        data object Good : PrimaryState
        data object Corrupt : PrimaryState
        data object Missing : PrimaryState
        data class Newer(val version: Int) : PrimaryState
    }

    private var primaryState: PrimaryState = PrimaryState.Unknown

    /** What the last [load] found (null before the first load or after a failed one). */
    @get:Synchronized var lastLoadReport: LoadReport? = null
        private set

    init {
        require(migrations.targetVersion == TabulaDatabase.currentSchemaVersion) { "migration chain must end at the current schema version" }
    }

    val databaseFile: File get() = File(directory, "$baseName.json")
    val backupFile: File get() = File(directory, "$baseName.backup.json")
    val quarantineFile: File get() = File(directory, "$baseName.corrupt.json")
    internal val temporaryFile: File get() = File(directory, ".$baseName.json.tmp")
    internal val backupTemporaryFile: File get() = File(directory, ".$baseName.backup.json.tmp")
    fun preMigrationFile(fromVersion: Int): File = File(directory, "$baseName.premigration-v$fromVersion.json")

    /** True while the stored file is from a newer app version (after [load] or a refused [save]). */
    val isReadOnly: Boolean @Synchronized get() = primaryState is PrimaryState.Newer

    // Load

    @Synchronized override fun load(): TabulaDatabase {
        lastLoadReport = null
        return when (val outcome = read(databaseFile).second) {
            is DatabaseFileDecoder.Outcome.Current -> {
                primaryState = PrimaryState.Good
                val events = discardTemporaryFiles()
                lastLoadReport = LoadReport(LoadReport.Source.primary, outcome.database.schemaVersion, events = events)
                outcome.database
            }
            is DatabaseFileDecoder.Outcome.Migrated -> {
                primaryState = PrimaryState.Good
                val events = discardTemporaryFiles()
                val copy = preMigrationFile(outcome.fromVersion)
                if (!fileSystem.fileExists(copy)) bestEffort { fileSystem.copyItem(databaseFile, copy) }
                lastLoadReport = LoadReport(LoadReport.Source.primary, outcome.fromVersion, migrated = true, events = events)
                outcome.database
            }
            is DatabaseFileDecoder.Outcome.Newer -> newer(outcome, LoadReport.Source.primary, emptyList())
            is DatabaseFileDecoder.Outcome.Corrupt -> recoverFromBackup(outcome.reason)
        }
    }

    /** Shows a newer version's data read-only, touching nothing. */
    private fun newer(
        outcome: DatabaseFileDecoder.Outcome.Newer, source: LoadReport.Source, events: List<RecoveryEvent>,
    ): TabulaDatabase {
        primaryState = PrimaryState.Newer(outcome.version)
        val database = outcome.database ?: throw RepositoryError.NewerSchemaUnreadable(outcome.version, outcome.detail)
        lastLoadReport = LoadReport(source, outcome.version, isReadOnly = true, events = events)
        return database
    }

    private fun recoverFromBackup(problem: CorruptionReason): TabulaDatabase {
        val restored = RecoveryEvent.RestoredFromBackup(problem)
        val primaryExists = problem != CorruptionReason.Missing
        val (backupData, outcome) = read(backupFile)
        val (database, version) = when (outcome) {
            is DatabaseFileDecoder.Outcome.Current -> outcome.database to outcome.database.schemaVersion
            is DatabaseFileDecoder.Outcome.Migrated -> outcome.database to outcome.fromVersion
            is DatabaseFileDecoder.Outcome.Newer -> return newer(outcome, LoadReport.Source.backup, listOf(restored))
            is DatabaseFileDecoder.Outcome.Corrupt -> {
                discardTemporaryFiles()
                primaryState = if (primaryExists) PrimaryState.Corrupt else PrimaryState.Missing
                if (!primaryExists && outcome.reason == CorruptionReason.Missing) throw RepositoryError.NotFound()
                throw RepositoryError.Unrecoverable(problem, outcome.reason)
            }
        }
        val events = mutableListOf<RecoveryEvent>(restored)
        events += discardTemporaryFiles()
        // Keeping the corrupt file is best effort; it is overwritten below either way.
        if (primaryExists && bestEffort { fileSystem.replaceItem(quarantineFile, databaseFile) }) {
            events += RecoveryEvent.QuarantinedCorruptFile(quarantineFile.name)
        }
        // Write the backup back as the database so the next launch is clean. The backup itself stays.
        val written = bestEffort {
            fileSystem.write(backupData!!, temporaryFile)
            fileSystem.replaceItem(databaseFile, temporaryFile)
        }
        primaryState = if (written) PrimaryState.Good else PrimaryState.Missing
        val migrated = outcome is DatabaseFileDecoder.Outcome.Migrated
        lastLoadReport = LoadReport(LoadReport.Source.backup, version, migrated = migrated, events = events)
        return database
    }

    private fun read(file: File): Pair<ByteArray?, DatabaseFileDecoder.Outcome> {
        val data = try {
            fileSystem.contents(file)
        } catch (error: Exception) {
            return null to DatabaseFileDecoder.Outcome.Corrupt(CorruptionReason.Unreadable(error.toString()))
        }
        if (data == null) return null to DatabaseFileDecoder.Outcome.Corrupt(CorruptionReason.Missing)
        return data to DatabaseFileDecoder.decode(data, migrations)
    }

    private fun discardTemporaryFiles(): List<RecoveryEvent> = listOf(temporaryFile, backupTemporaryFile).mapNotNull { file ->
        if (!fileSystem.fileExists(file)) return@mapNotNull null
        bestEffort { fileSystem.removeItem(file) }
        if (file == temporaryFile) RecoveryEvent.DiscardedIncompleteWrite(file.name) else null
    }

    private inline fun bestEffort(action: () -> Unit): Boolean = try {
        action()
        true
    } catch (_: Exception) {
        false
    }

    // Save

    @Synchronized override fun save(database: TabulaDatabase) {
        if (database.schemaVersion != TabulaDatabase.currentSchemaVersion) {
            throw RepositoryError.UnsupportedSchemaVersion(database.schemaVersion)
        }
        if (primaryState == PrimaryState.Unknown) inspectPrimary()
        val state = primaryState
        if (state is PrimaryState.Newer) throw RepositoryError.ReadOnly(state.version)

        val data = try {
            database.encoded()
        } catch (error: Exception) {
            throw RepositoryError.WriteFailed("encoding: $error")
        }
        try {
            fileSystem.createDirectory(directory)
            fileSystem.write(data, temporaryFile)
            if (fileSystem.fileExists(databaseFile)) {
                if (state == PrimaryState.Good) {
                    fileSystem.linkItem(databaseFile, backupTemporaryFile)
                    fileSystem.replaceItem(backupFile, backupTemporaryFile)
                } else if (state == PrimaryState.Corrupt) {
                    fileSystem.replaceItem(quarantineFile, databaseFile)
                }
            }
            fileSystem.replaceItem(databaseFile, temporaryFile)
        } catch (error: Exception) {
            throw RepositoryError.WriteFailed(error.toString())
        }
        primaryState = PrimaryState.Good
    }

    /** Classifies the database file when [save] runs before any [load]. */
    private fun inspectPrimary() {
        primaryState = when (val outcome = read(databaseFile).second) {
            is DatabaseFileDecoder.Outcome.Current, is DatabaseFileDecoder.Outcome.Migrated -> PrimaryState.Good
            is DatabaseFileDecoder.Outcome.Newer -> PrimaryState.Newer(outcome.version)
            is DatabaseFileDecoder.Outcome.Corrupt ->
                if (outcome.reason == CorruptionReason.Missing) PrimaryState.Missing else PrimaryState.Corrupt
        }
    }
}
