package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.validate
import sk.simondev.tabula.core.sync.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

// Backup and restore glue. iOS also moves data from its Application Support fallback into the App Group store
// (`StrandedStoreMigration`); Android has one store only, so that part does not exist here.

/**
 * Applies [backup] to the current database ([BackupRestore.apply]). The clock first receives the backup's newest timestamp, so later edits
 * always stamp above the restored data. `settings.syncEnabled` keeps this device's value in both modes (re-stamped now if the merge took
 * the backup's), so a restore never switches cloud sync.
 */
fun DatabaseMutation.Companion.restore(backup: TabulaDatabase, mode: BackupRestore.Mode) = DatabaseMutation(
    if (mode == BackupRestore.Mode.merge) "restore backup (merge)" else "restore backup (replace)",
    // The backup's own validation errors do not block it (it could never be restored); errors a merge newly creates still do.
    knownIssues = backup.validate(),
) { database, clock, now ->
    clock.receive(backup.latestTimestamp, now)
    val restored = BackupRestore.apply(backup, database, mode, clock, now)
    val syncEnabled = database.settings.syncEnabled
    if (restored.settings.syncEnabled == syncEnabled) restored else restored.copy(
        settings = MutationStamper.stamp(restored.settings, restored.settings.copy(syncEnabled = syncEnabled), clock, now),
    )
}

/** Why a file cannot be restored, in the words the user sees ([messageKey]). */
enum class BackupImportProblem(name: String) {
    /** The file could not be read (not downloaded, no access, too large). */
    unreadableFile("unreadable"),
    /** Not a Tabula backup. */
    notABackup("notBackup"),
    /** Truncated, checksum mismatch or an undecodable database. */
    damaged("damaged"),
    /** Written by a newer app version (container format or schema). */
    newerVersion("newer");

    val messageKey: String = "settings.backup.error.$name"
}

class BackupImportError(val problem: BackupImportProblem) : Exception(problem.name)

/** Reading a `.tabulabackup` chosen by the user. Never modifies anything; failures are [BackupImportError]s. */
object BackupImport {
    /** Bigger files are refused (real backups are well under 1 MB). */
    const val maxFileSize = 64 * 1024 * 1024

    data class Backup(val manifest: BackupArchive.Manifest, /** Migrated to the current schema. */ val database: TabulaDatabase)

    /** The verified manifest and database of the document [open] opens (null = no access). Blocking. */
    fun read(open: () -> InputStream?): Backup {
        val data = try {
            open()?.use(::limited)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
        return read(data ?: throw BackupImportError(BackupImportProblem.unreadableFile))
    }

    /** All bytes, or null when there are too many (the size a document provider reports can be missing or wrong). */
    private fun limited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size() + count > maxFileSize) return null
            out.write(buffer, 0, count)
        }
    }

    /** The verified manifest and database of archive bytes. */
    fun read(data: ByteArray): Backup = try {
        BackupArchive.decode(data).let { Backup(it.manifest, it.database()) }
    } catch (error: Exception) {
        throw BackupImportError(
            when (error) {
                is BackupArchiveError.NotABackup -> BackupImportProblem.notABackup
                is BackupArchiveError.UnsupportedFormatVersion, is BackupArchiveError.NewerSchema -> BackupImportProblem.newerVersion
                else -> BackupImportProblem.damaged
            },
        )
    }
}

/**
 * `<store directory>/Backups`: archives Tabula writes before it replaces, merges or moves data (labels: pre-restore, pre-import,
 * pre-demo). Every [write] prunes older archives of its label: one is deleted only when it is beyond the newest [keepPerLabel] of its
 * label AND more than [minimumAge] older than the write (the pre-restore copy that "Replace" promises must survive a burst of further
 * restores). The archive just written is never deleted; other labels and files that are not archives are never touched.
 */
object BackupFolder {
    const val keepPerLabel = 5
    val minimumAge: Duration = Duration.ofDays(30)
    const val fileExtension = "tabulabackup"

    /** One archive in the folder. */
    data class Entry(val file: File, val createdAt: Instant)

    fun file(forStoreDirectory: File): File = File(forStoreDirectory, "Backups")

    /**
     * Writes [archive] as `<UTC yyyyMMddTHHmmssZ>-<label>[-n].tabulabackup` (never overwrites; temporary file + rename), then prunes older
     * archives of [label] (best effort: a failed delete never fails the write). [now] is the time the 30-day age is measured from.
     */
    fun write(
        archive: BackupArchive, label: String, folder: File, now: Instant = archive.manifest.createdAt,
        fileSystem: RepositoryFileSystem = DiskFileSystem(),
    ): File {
        val file = writeArchive(archive, label, folder, fileSystem)
        prune(label, folder, protecting = file, now = now, fileSystem = fileSystem)
        return file
    }

    /** Deletes what [prunable] returns. Best effort: unreadable folders and failed deletes are ignored. */
    fun prune(
        label: String, folder: File, keep: Int = keepPerLabel, protecting: File, now: Instant, minimumAge: Duration = this.minimumAge,
        fileSystem: RepositoryFileSystem = DiskFileSystem(),
    ) {
        for (name in prunable(folder.list().orEmpty().toList(), label, keep, protecting.name, now, minimumAge)) {
            try {
                fileSystem.removeItem(File(folder, name))
            } catch (_: Exception) {
            }
        }
    }

    /**
     * The pruning policy (pure): the names among [names] to delete. Archives labelled [label] are ordered newest first by (UTC stamp, `-n`
     * counter); the newest [keep] (at least 1) always stay, and one beyond them is returned only when its stamp is more than [minimumAge]
     * before [now] (a stamp in the future, after the clock moved back, is never old enough). [protecting] is never returned and counts as one
     * of the newest when present.
     */
    fun prunable(
        names: List<String>, label: String, keep: Int, protecting: String, now: Instant, minimumAge: Duration = this.minimumAge,
    ): List<String> {
        val matching = names.mapNotNull { archiveName(it, label) }
            .sortedWith(compareByDescending<ArchiveName> { it.stamp }.thenByDescending { it.counter }.thenByDescending { it.name })
        val kept = maxOf(keep, 1) - if (matching.any { it.name == protecting }) 1 else 0
        val cutoff = now - minimumAge
        return matching.filter { it.name != protecting }.drop(kept).filter { it.stamp < cutoff }.map { it.name }
    }

    private class ArchiveName(val name: String, val stamp: Instant, val counter: Int)

    /** `<stamp>-<label>.tabulabackup` (counter 1) or `<stamp>-<label>-<n>.tabulabackup`; null for anything else. */
    private fun archiveName(name: String, label: String): ArchiveName? {
        val suffix = ".$fileExtension"
        if (!name.endsWith(suffix) || name.length <= 17 + suffix.length || name[16] != '-') return null
        val stamp = parseStamp(name.take(16)) ?: return null
        val rest = name.substring(17).removeSuffix(suffix)
        if (rest == label) return ArchiveName(name, stamp, 1)
        if (!rest.startsWith("$label-")) return null
        val digits = rest.substring(label.length + 1)
        if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
        return digits.toIntOrNull()?.let { ArchiveName(name, stamp, it) }
    }

    private fun writeArchive(archive: BackupArchive, label: String, folder: File, fileSystem: RepositoryFileSystem): File {
        fileSystem.createDirectory(folder)
        val stem = "${stampFormatter.format(archive.manifest.createdAt.atOffset(ZoneOffset.UTC))}-$label"
        val file = generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) "$stem.$fileExtension" else "$stem-$it.$fileExtension") }
            .first { !fileSystem.fileExists(it) }
        val temporary = File(folder, ".${file.name}.tmp")
        fileSystem.write(archive.encoded(), temporary)
        fileSystem.replaceItem(file, temporary)
        return file
    }

    /** The archives in [folder], newest first (empty when the folder does not exist). */
    fun entries(folder: File): List<Entry> = folder.list().orEmpty()
        .filter { it.endsWith(".$fileExtension") && !it.startsWith(".") }
        .mapNotNull { name -> parseStamp(name.take(16))?.let { Entry(File(folder, name), it) } }
        .sortedWith(compareByDescending<Entry> { it.createdAt }.thenByDescending { it.file.name })

    private val stampFormatter = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withResolverStyle(ResolverStyle.STRICT)

    private fun parseStamp(text: String): Instant? = try {
        LocalDateTime.parse(text, stampFormatter).toInstant(ZoneOffset.UTC)
    } catch (_: DateTimeParseException) {
        null
    }
}
