package sk.simondev.tabula.sharing

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.sharing.*
import sk.simondev.tabula.logic.theme.AppSymbol

private sealed interface ShareState {
    data object Preparing : ShareState
    data class Ready(val link: ShareLink, val code: ShortCode?) : ShareState
    data class UploadFailed(val messageKey: String, val fallback: ShareLink?) : ShareState
    data class ExportFailed(val message: String) : ShareState
}

/**
 * "Share Timetable…". A timetable that fits the inline budget is a link at once (nothing is uploaded); otherwise the share service stores it for a
 * short code. Shown: a QR code of the link, the code in large type and the link through the system's share sheet. A failed upload says what went
 * wrong and offers Try Again, plus the inline link whenever it still fits a QR code. Completed tasks and exams are never shared.
 */
@Composable
fun ShareTimetableSheet(timetableID: EntityID<Timetable>) {
    val model = appModel
    val dismiss = LocalDismiss.current
    val context = LocalContext.current
    val name = model.timetables.firstOrNull { it.id == timetableID }?.name.orEmpty()
    var includeTasks by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<ShareState>(ShareState.Preparing) }
    var warnings by remember { mutableStateOf(emptyList<ShareWarning>()) }
    var attempt by remember { mutableIntStateOf(0) }
    /** Codes already uploaded in this sheet, by envelope: switching the tasks on and off must not store the same timetable again. */
    val uploaded = remember { HashMap<String, ShortCode>() }

    LaunchedEffect(includeTasks, attempt) {
        state = ShareState.Preparing
        val database = model.database
        state = try {
            if (database == null) throw ShareError.TimetableNotFound
            val (envelope, notes) = withContext(Dispatchers.Default) { ShareExport.encode(database, timetableID, includeTasks) }
            warnings = notes
            when (val plan = SharePlan.make(envelope)) {
                is SharePlan.Inline -> ShareState.Ready(plan.link, null)
                is SharePlan.Upload -> try {
                    val code = uploaded.getOrPut(plan.envelope) { ShareServiceClient(context).upload(plan.envelope) }
                    ShareState.Ready(ShareLink.Short(code), code)
                } catch (error: ShareServiceException) {
                    ShareState.UploadFailed(error.problem.messageKey, SharePlan.fallback(plan.envelope))
                }
            }
        } catch (error: ShareError) {
            warnings = emptyList()
            ShareState.ExportFailed(model.renderer.string(error.text))
        }
    }

    NavigationStack {
        NavigationPage(l10n("share.sheet.title"), trailing = { ToolbarButton(null, l10n("editor.common.done"), { dismiss() }, bold = true) }) {
            Form {
                when (val shown = state) {
                    ShareState.Preparing -> Section {
                        Row(Modifier.fillMaxWidth().heightIn(min = 120.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                            ProgressView()
                            Text(l10n("share.sheet.preparing"), color = Color.secondary)
                        }
                    }
                    is ShareState.Ready -> LinkSections(shown.link, shown.code, name)
                    is ShareState.UploadFailed -> {
                        Section(header = l10n("share.sheet.error.title"), footer = if (shown.fallback != null) l10n("share.sheet.fallback") else null) {
                            Label(l10n(shown.messageKey), AppSymbol.warning, iconColor = Color.correction)
                            ButtonRow(l10n("share.sheet.retry"), { attempt += 1 })
                        }
                        if (shown.fallback != null) LinkSections(shown.fallback, null, name)
                    }
                    is ShareState.ExportFailed -> Section { Label(shown.message, AppSymbol.warning, iconColor = Color.correction) }
                }
                Section(footerContent = if (warnings.isEmpty()) null else ({
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { for (warning in warnings) Text(model.renderer.string(warning.message)) }
                })) { Toggle(l10n("share.sheet.includeTasks"), includeTasks, { includeTasks = it }) }
            }
        }
    }
}

@Composable
private fun LinkSections(link: ShareLink, code: ShortCode?, name: String) {
    val context = LocalContext.current
    val url = link.urlString(ShareService.configuration)
    val message = l10n("share.sheet.message")
    Section(footerContent = { Text(l10n("share.sheet.qr.hint"), Modifier.fillMaxWidth(), align = TextAlign.Center) }, background = Color.Transparent) {
        Box(Modifier.fillMaxWidth().padding(vertical = 11.dp), Alignment.Center) { QRCodeView(url, name) }
    }
    if (code != null) Section(header = l10n("share.sheet.code.header"), footer = l10n("share.sheet.code.footer")) {
        val spelled = code.rawValue.toList().joinToString(" ")
        SelectionContainer {
            Text(
                code.formatted, Modifier.fillMaxWidth().padding(vertical = 8.dp).clearAndSetSemantics { contentDescription = spelled },
                Font.largeTitle.monospaced().semibold(), align = TextAlign.Center, maxLines = 1, minScale = .5f,
            )
        }
    }
    Section(footer = l10n(if (code == null) "share.sheet.footer.inline" else "share.sheet.footer.code")) {
        ButtonRow(l10n("share.sheet.shareLink"), { context.shareText("$message\n$url", name) }, icon = "square.and.arrow.up")
    }
}

internal fun Context.shareText(text: String, subject: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, subject)
    startActivity(Intent.createChooser(send, null))
}

/** The QR code on a white card (codes need dark modules on a light ground in dark mode too), scaled without smoothing. */
@Composable
private fun QRCodeView(text: String, timetableName: String) {
    val label = appModel.renderer.format("share.sheet.qr.a11y", timetableName)
    // null while drawing; a failed one says so.
    val rendered by produceState<Result<Bitmap?>?>(null, text) {
        value = null
        value = Result.success(QRCodeRenderer.image(text))
    }
    val result = rendered
    val image = result?.getOrNull()
    when {
        result == null -> Box(Modifier.height(280.dp), Alignment.Center) { ProgressView() }
        image == null -> Label(l10n("share.sheet.qr.failed"), AppSymbol.warning, iconColor = Color.correction)
        else -> Image(
            image.asImageBitmap(), label, Modifier.sizeIn(maxWidth = 280.dp, maxHeight = 280.dp).aspectRatio(1f).background(Color.White, ContinuousShape(16.dp)).padding(16.dp),
            filterQuality = FilterQuality.None,
        )
    }
}

/** Route `share.sheet`: the active timetable of the seed. */
@Composable
internal fun ShareTimetableRoute() {
    val id = appModel.activeTimetable?.id
    if (id != null) ShareTimetableSheet(id) else ProgressView()
}
