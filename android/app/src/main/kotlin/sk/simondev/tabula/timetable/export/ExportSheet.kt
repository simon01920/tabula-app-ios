package sk.simondev.tabula.timetable.export

import android.content.Context
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.TimeZoneMode
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.export.CSVExport
import sk.simondev.tabula.core.export.ExportRows
import sk.simondev.tabula.core.export.ICSExport
import sk.simondev.tabula.core.export.XLSXExport
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.clearTemporaryFiles
import sk.simondev.tabula.logic.export.ExportKind
import sk.simondev.tabula.logic.export.ExportPlan
import sk.simondev.tabula.logic.export.ExportRangeChoice
import sk.simondev.tabula.logic.export.ExportView
import java.io.File
import java.time.Instant
import java.util.UUID

val exportDetents = listOf(Detent.Medium, Detent.Large)

private val ExportKind.mimeType: String
    get() = when (this) {
        ExportKind.image -> "image/png"
        ExportKind.pdf -> "application/pdf"
        ExportKind.csv -> "text/csv"
        ExportKind.excel -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        ExportKind.calendar -> "text/calendar"
    }

/** A finished file in the cache. */
private class ExportedFile(val file: File, val mimeType: String)

/**
 * "Export…" in the Timetable menu: type (image, PDF, CSV, Excel, calendar), view (image and PDF only) and range. "Export" builds the file in the
 * cache, then offers the system's share sheet or saving it with the document picker. One export at a time; Cancel and closing the sheet stop it.
 */
@Composable
fun ExportSheet() {
    val services = LocalServices.current
    val model = services.model
    val context = LocalContext.current
    val activity = LocalActivity.current
    val dismiss = LocalDismiss.current
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(ExportKind.pdf) }
    var view by remember { mutableStateOf(ExportView.grid) }
    var choice by remember { mutableStateOf(ExportRangeChoice.thisWeek) }
    var from by remember { mutableStateOf(model.today) }
    var to by remember { mutableStateOf(model.today.adding(days = 6)) }
    var isWorking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf<ExportedFile?>(null) }
    var saving by remember { mutableStateOf<ExportedFile?>(null) }
    /** The last export while no other app has it: deleted with the sheet and before the next export. */
    var unshared by remember { mutableStateOf<File?>(null) }

    DisposableEffect(Unit) { onDispose { unshared?.deleteRecursively() } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = saving?.file
        saving = null
        val uri = result.data?.data
        if (file != null && uri != null) scope.launch {
            unshared = null // closing the sheet now must not take it away from the copy, which deletes it
            failed = !withContext(Dispatchers.IO) { ExportFiles.copy(context, file, uri) }
        }
    }

    val timetable = model.activeTimetable
    val allowed = model.entitlements.isAllowed(ProFeature.exports)
    val terms = model.database?.terms.orEmpty().filter { it.timetableID == timetable?.id && !it.isDeleted }
    val term = ExportPlan.currentTerm(terms, model.today)

    fun export() {
        val resolver = timetable?.let { model.resolver(it.id) } ?: return
        if (isWorking || activity == null) return
        isWorking = true // first, so a second tap does nothing
        unshared?.deleteRecursively()
        unshared = null
        scope.launch {
            val range = ExportPlan.range(choice, LocalDateRange(from, to), model.today, model.calendarContext, terms)
            val suffix = ExportPlan.fileSuffix(choice, range, term?.name, model.renderer)
            val name = ExportPlan.fileName(timetable.name, suffix, kind.fileExtension, model.renderer.string("export.file.fallback"))
            var folder: File? = null
            try {
                val file = File(withContext(Dispatchers.IO) { ExportFiles.newFolder(context) }.also { folder = it }, name)
                if (kind.showsView) {
                    val job = ExportPrintJob(activity, services, timetable, resolver, view, ExportPlan.pages(view, range, model.calendarContext, timetable.enabledDays))
                    if (kind == ExportKind.pdf) job.writePDF(file) else job.writePNG(file)
                } else {
                    val labels = ExportPlan.labels(model.renderer)
                    val zone = if (model.settings.timeZoneMode is TimeZoneMode.Fixed) model.calendarContext.timeZone else null
                    withContext(Dispatchers.Default) {
                        val rows = ExportRows.build(resolver, range)
                        ensureActive()
                        file.writeBytes(when (kind) {
                            ExportKind.csv -> CSVExport.data(rows, labels)
                            ExportKind.excel -> XLSXExport.data(rows, labels, timetable.name.take(31))
                            else -> ICSExport.data(rows, labels, zone, Instant.now(), timetable.name)
                        })
                    }
                }
                unshared = folder
                output = ExportedFile(file, kind.mimeType)
            } catch (error: Exception) {
                folder?.deleteRecursively()
                if (error is CancellationException) throw error
                failed = true
            } finally {
                isWorking = false
            }
        }
    }

    InteractiveDismissDisabled(isWorking)
    NavigationStack {
        NavigationPage(
            l10n("export.title"), leading = { ToolbarButton(null, l10n("editor.common.cancel"), { dismiss() }) },
            trailing = { ToolbarButton(null, l10n("export.action"), ::export, enabled = !isWorking && allowed && timetable != null, bold = true) },
        ) {
            Form {
                Section {
                    val kinds = ExportKind.entries.associateWith { l10n(it.nameKey) }
                    MenuPicker(l10n("export.type.header"), ExportKind.entries, kind, { kind = it }) { kinds.getValue(it) }
                    if (kind.showsView) {
                        val views = ExportView.entries.associateWith { l10n(it.nameKey) }
                        MenuPicker(l10n("export.view.header"), ExportView.entries, view, { view = it }) { views.getValue(it) }
                    }
                }
                Section(footer = when {
                    !allowed -> l10n("export.pro.footer")
                    kind == ExportKind.image && (choice != ExportRangeChoice.thisWeek || view == ExportView.day) -> l10n("export.image.footer")
                    choice == ExportRangeChoice.term && term == null -> l10n("export.range.term.footer")
                    else -> null
                }) {
                    val choices = ExportRangeChoice.entries.associateWith { l10n(it.nameKey) }
                    MenuPicker(l10n("export.range.header"), ExportRangeChoice.entries, choice, { choice = it }) { choices.getValue(it) }
                    if (choice == ExportRangeChoice.custom) {
                        DateRow(l10n("export.range.from"), from, { from = it; to = maxOf(to, it) })
                        DateRow(l10n("export.range.to"), to, { to = it }, range = from..LocalDate.latest)
                    }
                }
            }
            if (isWorking) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
        }
    }
    val ready = output
    ConfirmationDialog(ready?.file?.name.orEmpty(), ready != null, { output = null }, actions = listOf(
        AlertAction(l10n("export.output.share")) {
            if (ready != null) {
                unshared = null
                ExportFiles.share(context, ready.file, ready.mimeType)
            }
        },
        AlertAction(l10n("export.output.save")) {
            if (ready != null) {
                saving = ready
                save.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(ready.mimeType).putExtra(Intent.EXTRA_TITLE, ready.file.name))
            }
        },
        AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
    ))
    Alert(l10n("export.failed.title"), failed, { failed = false }, l10n("export.failed.message"), listOf(AlertAction(l10n("export.failed.ok"))))
}

/** Exported files: `cache/exports/<UUID>/<name>`, so the receiving app sees the real name. */
internal object ExportFiles {
    /** Another app may still read a shared file after our sheet closed, so shared files are removed an hour later ([clearTemporaryFiles]). */
    private const val keptMillis = 60 * 60 * 1000L

    private fun root(context: Context) = File(context.cacheDir, "exports")

    fun newFolder(context: Context): File = File(root(context), UUID.randomUUID().toString()).also { check(it.mkdirs()) }

    fun clearOld(context: Context) {
        val limit = System.currentTimeMillis() - keptMillis
        for (folder in root(context).listFiles().orEmpty()) if (folder.lastModified() < limit) folder.deleteRecursively()
    }

    fun share(context: Context, file: File, mimeType: String) {
        file.parentFile?.setLastModified(System.currentTimeMillis()) // the hour starts now
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        // The clip data carries the read permission through the chooser and shows the preview.
        val send = Intent(Intent.ACTION_SEND).setType(mimeType).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(file.name, uri)
        context.startActivity(Intent.createChooser(send, null))
    }

    /** False when the document cannot be written. */
    fun copy(context: Context, file: File, to: android.net.Uri): Boolean = try {
        checkNotNull(context.contentResolver.openOutputStream(to, "wt")).use { output -> file.inputStream().use { it.copyTo(output) } }
        file.parentFile?.deleteRecursively()
        true
    } catch (_: Exception) { // document providers throw all kinds
        false
    }
}
