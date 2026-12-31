package sk.simondev.tabula.settings

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.sync.BackupArchive
import sk.simondev.tabula.core.sync.BackupRestore
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.state.BackupFolder
import sk.simondev.tabula.logic.state.BackupImport
import sk.simondev.tabula.logic.state.BackupImportError
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.restore
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Locale

// Settings › Backup.
//
//   Export Backup           the document picker creates the file, then a `.tabulabackup` of the in-memory snapshot is written
//                           into it; a failure says so and offers Try Again. No temporary copy is made (iOS shares one)
//   Restore from Backup…    document picker → BackupImport (verified, nothing changed on failure) → Merge (default) /
//                           Replace… → destructive alert naming what is replaced and where the automatic pre-restore copy
//                           is kept → copy written to `<store>/Backups` FIRST (both modes), then applied and saved; the
//                           result alert waits for the save and says when it failed
//   Automatic copies        the archives in `<store>/Backups` (pre-restore, pre-import, pre-migration); tapping one saves it
//                           as a file
// Attachment files are not in a backup (BackupArchive format 1): the footer says so, and that the file is not encrypted.

/** A verified backup waiting for the user's choice. */
private class PickedBackup(val createdAt: Instant, val database: TabulaDatabase)

/** The alert after a restore attempt. */
private class RestoreResult(val titleKey: String, val messageKey: String) {
    companion object {
        fun problem(messageKey: String) = RestoreResult("settings.backup.error.title", messageKey)
    }
}

@Composable
fun SettingsBackupView() {
    val model = appModel
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folder = BackupFolder.file(model.environment.storeDirectory)
    var exportFailed by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var automatic by remember { mutableStateOf<List<BackupFolder.Entry>>(emptyList()) }
    var picked by remember { mutableStateOf<PickedBackup?>(null) }
    var confirmingReplace by remember { mutableStateOf<PickedBackup?>(null) }
    var result by remember { mutableStateOf<RestoreResult?>(null) }
    /** A restore was applied and its save is running: the result alert waits for it. */
    var restoring by remember { mutableStateOf(false) }
    var copying by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun reloadCopies() {
        automatic = withContext(Dispatchers.IO) { BackupFolder.entries(folder) }
    }
    LaunchedEffect(Unit) { reloadCopies() }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(backupType)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exporting = true
        scope.launch {
            model.load()   // the process may have been restarted while the picker was open
            val database = model.database
            val now = model.now
            exportFailed = database == null ||
                !context.writeDocument(uri) { BackupArchive.make(database, now).encoded() }
            exporting = false
        }
    }
    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(backupType)) { uri ->
        val path = copying
        if (uri == null || path == null) return@rememberLauncherForActivityResult
        scope.launch {
            if (!context.writeDocument(uri) { File(path).readBytes() }) result = RestoreResult.problem("settings.backup.error.unreadable")
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val backup = withContext(Dispatchers.IO) { BackupImport.read { context.contentResolver.openInputStream(uri) } }
                picked = PickedBackup(backup.manifest.createdAt, backup.database)
            } catch (error: BackupImportError) {
                result = RestoreResult.problem(error.problem.messageKey)
            }
        }
    }

    fun restore(backup: PickedBackup, mode: BackupRestore.Mode) {
        restoring = true
        scope.launch {
            // The automatic copy is written before anything changes, in both modes (a merge can also change or delete
            // items: newer clocks, tombstones); no copy → no restore.
            val current = model.database
            val now = model.now
            val copied = current != null && withContext(Dispatchers.IO) {
                runCatching { BackupFolder.write(BackupArchive.make(current, now), "pre-restore", folder) }.isSuccess
            }
            if (!copied) {
                restoring = false
                result = RestoreResult.problem("settings.backup.error.copyFailed")
                return@launch
            }
            reloadCopies()
            if (model.apply(DatabaseMutation.restore(backup.database, mode)) !is ApplyResult.Applied) {
                restoring = false
                result = RestoreResult.problem("settings.backup.error.apply")
                return@launch
            }
            // "Backup Restored" only once the restored data is on disk; a failed save says so instead (the data stays in
            // memory and the store's save banner and retry apply).
            val saved = model.flushForSync()
            restoring = false
            result = if (!saved) RestoreResult("settings.backup.notSaved.title", "settings.backup.notSaved.message")
            else RestoreResult(
                "settings.backup.done.title",
                if (mode == BackupRestore.Mode.merge) "settings.backup.done.merged" else "settings.backup.done.replaced",
            )
        }
    }

    NavigationPage(l10n("settings.backup.title"), TitleMode.Large) {
        Form {
            Section(
                footerContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (exportFailed) Text(l10n("settings.backup.export.failedRetry"))
                        Text(l10n("settings.backup.footer"))
                    }
                },
            ) {
                val start = {
                    exportFailed = false
                    val day = model.today
                    export.launch(String.format(Locale.ROOT, "Tabula %04d-%02d-%02d.%s", day.year, day.month, day.day, BackupFolder.fileExtension))
                }
                if (exporting || exportFailed) {
                    LabeledContent({ Label(l10n("settings.backup.export"), "square.and.arrow.up", color = Color.secondary) }) {
                        if (exporting) ProgressView()
                    }
                    if (exportFailed) ButtonRow(l10n("settings.backup.export.retry"), start, icon = "arrow.clockwise")
                } else {
                    ButtonRow(l10n("settings.backup.export"), start, icon = "square.and.arrow.up", enabled = model.database != null)
                }
                ButtonRow(
                    l10n("settings.backup.restore"), { pick.launch(arrayOf("*/*")) }, icon = "arrow.down.doc",
                    enabled = !model.isReadOnly && model.database != null && !restoring,
                )
            }
            if (automatic.isNotEmpty()) {
                Section(header = l10n("settings.backup.automatic.header"), footer = l10n("settings.backup.automatic.footer")) {
                    for (entry in automatic) {
                        ButtonRow(model.formatter.dateTime(entry.createdAt, abbreviated = true), {
                            copying = entry.file.path
                            saveCopy.launch(entry.file.name)
                        }, icon = "clock.arrow.circlepath")
                    }
                }
            }
        }
    }

    val backup = picked
    if (backup != null) {
        ConfirmationDialog(
            l10n("settings.backup.mode.title"), true, { picked = null },
            l10n("settings.backup.mode.message", model.formatter.dateTime(backup.createdAt)),
            listOf(
                AlertAction(l10n("settings.backup.mode.merge")) { restore(backup, BackupRestore.Mode.merge) },
                AlertAction(l10n("settings.backup.mode.replace"), AlertAction.Role.Destructive) { confirmingReplace = backup },
                AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
            ),
        )
    }
    val replacing = confirmingReplace
    if (replacing != null) {
        Alert(
            l10n("settings.backup.replace.title"), true, { confirmingReplace = null },
            l10n("settings.backup.replace.message", model.formatter.dateTime(replacing.createdAt)),
            listOf(
                AlertAction(l10n("settings.backup.replace.confirm"), AlertAction.Role.Destructive) { restore(replacing, BackupRestore.Mode.replace) },
                AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
            ),
        )
    }
    val shown = result
    if (shown != null) {
        Alert(l10n(shown.titleKey), true, { result = null }, l10n(shown.messageKey), listOf(AlertAction(l10n("editor.warnings.ok"))))
    }
}

/** A generic type keeps the `.tabulabackup` extension. */
private const val backupType = "application/octet-stream"

/** Writes [bytes] into the document the picker created; false when that fails (the unfinished file is removed). */
private suspend fun Context.writeDocument(uri: Uri, bytes: () -> ByteArray): Boolean = withContext(Dispatchers.IO) {
    try {
        val data = bytes()
        // "wt": truncate, so overwriting a longer file leaves no tail behind.
        checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(data) }
        true
    } catch (_: Exception) {
        try {
            DocumentsContract.deleteDocument(contentResolver, uri)
        } catch (_: Exception) {
        }
        false
    }
}
