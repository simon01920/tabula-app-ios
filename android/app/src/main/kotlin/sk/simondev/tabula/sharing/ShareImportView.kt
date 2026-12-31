package sk.simondev.tabula.sharing

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.core.share.ShareExport
import sk.simondev.tabula.core.share.ShareImport
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.imports.ImportImageLoader
import sk.simondev.tabula.logic.sharing.*
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.routing.AppTab

/**
 * "Import Timetable…" (Settings, onboarding, share links): scan a QR code, choose a photo of one, type a code or paste a link → decode (untrusted) →
 * [ShareImportPreview]. Nothing is written before the choice there. [initial]: an incoming link to open at once. [profile]: the school type chosen
 * in onboarding.
 */
@Composable
fun ShareImportView(initial: ShareInbound? = null, profile: UserProfile? = null) {
    val model = appModel
    val navigation = appNavigation
    val dismiss = LocalDismiss.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var codeText by remember { mutableStateOf("") }
    var resolved by remember { mutableStateOf<ResolvedShare?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }

    suspend fun resolve(inbound: ShareInbound) {
        isLoading = true
        try {
            val envelope = when (inbound) {
                is ShareInbound.Envelope -> inbound.text
                is ShareInbound.Code -> ShareServiceClient(context).fetch(inbound.code)
            }
            val payload = ShareImport.decode(envelope)
            resolved = ResolvedShare(payload, ShareImportSummary.of(payload, model.calendarContext))
        } catch (error: ShareError) {
            problem = model.renderer.string(error.text)
        } catch (error: ShareServiceException) {
            problem = model.renderer.string(error.problem.messageKey)
        } finally {
            isLoading = false
        }
    }
    LaunchedEffect(Unit) { if (initial != null) resolve(initial) }

    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            isLoading = true
            val image = ImportImageLoader.image(context.contentResolver, uri)
            val inbound = image?.let { QRScanning.payloads(it) }?.firstNotNullOfOrNull(::parsedShare)
            isLoading = false
            when {
                image == null -> problem = model.renderer.string("share.import.photo.unreadable")
                inbound == null -> problem = model.renderer.string("share.import.photo.noCode")
                else -> resolve(inbound)
            }
        }
    }
    val askForCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) scanning = true else cameraDenied = true }

    val cancel: @Composable () -> Unit = { ToolbarButton(null, l10n("editor.common.cancel"), { dismiss() }) }
    val title = l10n("share.import.title")
    NavigationStack {
        val shown = resolved
        if (shown != null) ShareImportPreview(title, shown, profile, cancel) { imported ->
            if (imported) navigation.selectedTab = AppTab.timetable
            dismiss()
        } else NavigationPage(title, leading = cancel) {
            Disabled(isLoading) {
                EntryForm(
                    codeText, { codeText = it },
                    scan = if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) ({ askForCamera.launch(Manifest.permission.CAMERA) }) else null,
                    choosePhoto = { choosePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    open = { inbound -> if (!isLoading) scope.launch { resolve(inbound) } },
                    paste = {
                        val text = context.clipboardText()
                        if (text != null) try {
                            val inbound = ShareInbound.parsePasted(text, ShareService.configuration)
                            scope.launch { resolve(inbound) }
                        } catch (error: ShareError) {
                            problem = model.renderer.string(error.text)
                        }
                    },
                )
            }
            if (isLoading) Box(Modifier.fillMaxSize(), Alignment.Center) {
                Box(Modifier.glass(ContinuousShape(16.dp)).padding(24.dp)) { ProgressView(label = l10n("share.import.loading")) }
            }
        }
    }
    FullScreenCover(scanning, { scanning = false }) {
        ScannerScreen({
            scanning = false
            scope.launch { resolve(it) }
        }) {
            scanning = false
            cameraDenied = true
        }
    }
    Alert(l10n("share.import.error.title"), problem != null, { problem = null }, problem, listOf(AlertAction(l10n("editor.warnings.ok"))))
    CameraDeniedAlert(cameraDenied, { cameraDenied = false }, l10n("share.import.camera.denied"))
}

@Composable
internal fun CameraDeniedAlert(isPresented: Boolean, onDismiss: () -> Unit, message: String) {
    val context = LocalContext.current
    Alert(
        l10n("share.import.camera.title"), isPresented, onDismiss, message,
        listOf(
            AlertAction(l10n("health.action.openSettings")) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
}

/** The share link or code in [text]; null when it is none of Tabula's. */
internal fun parsedShare(text: String): ShareInbound? = try {
    ShareInbound.parsePasted(text, ShareService.configuration)
} catch (_: ShareError) {
    null
}

internal fun Context.clipboardText(): String? =
    getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.ifBlank { null }

@Composable
private fun EntryForm(
    codeText: String, onCode: (String) -> Unit, scan: (() -> Unit)?, choosePhoto: () -> Unit, open: (ShareInbound) -> Unit, paste: () -> Unit,
) = Form {
    val state = ShareCodeInput.evaluate(codeText)
    val code = (state as? ShareCodeInput.Complete)?.code
    val submit = { if (code != null) open(ShareInbound.Code(code)) }
    Section(footer = l10n("share.import.scan.footer")) {
        if (scan != null) ButtonRow(l10n("share.import.scan"), scan, icon = "qrcode.viewfinder")
        ButtonRow(l10n("share.import.photo"), choosePhoto, icon = "photo")
    }
    Section(header = l10n("share.import.code.header"), footerContent = {
        when (state) {
            is ShareCodeInput.Incomplete -> Text(appModel.renderer.format("share.code.remaining", state.remaining))
            ShareCodeInput.InvalidCharacter, ShareCodeInput.TooLong -> Label(l10n(state.messageKey!!), AppSymbol.warning, color = Color.correction)
            else -> Text(l10n("share.import.code.footer"))
        }
    }) {
        TextField(
            codeText, onCode, l10n("share.import.code.header"), prompt = l10n("share.import.code.prompt"), font = Font.title3.monospaced(),
            keyboard = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, KeyboardType.Ascii, ImeAction.Go), onSubmit = submit,
        )
        ButtonRow(l10n("share.import.code.open"), submit, enabled = code != null && LocalEnabled.current)
    }
    Section(header = l10n("share.import.link.header"), footer = l10n("share.import.link.footer")) {
        Button(l10n("share.import.link.paste"), paste, icon = "doc.on.clipboard", style = ButtonStyle.BorderedProminent)
    }
}

/** Full-screen camera with Cancel and a hint; a QR code that is not Tabula's says so and scanning goes on. */
@Composable
private fun ScannerScreen(onFound: (ShareInbound) -> Unit, onUnavailable: () -> Unit) {
    val dismiss = LocalDismiss.current
    var foreignCode by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(false) } // the scanner reports the same code again before the cover closes
    NavigationStack {
        NavigationPage(l10n("share.import.scan"), leading = { ToolbarButton(null, l10n("editor.common.cancel"), { dismiss() }) }, background = Color.Black) {
            QRScannerView({ text ->
                val inbound = parsedShare(text)
                if (inbound == null) foreignCode = true
                else if (!found) {
                    found = true
                    onFound(inbound)
                }
            }, onUnavailable)
            Box(Modifier.fillMaxSize().padding(bottom = LocalSafeArea.current.bottom + 16.dp, start = 16.dp, end = 16.dp), Alignment.BottomCenter) {
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }.glass(CapsuleShape).padding(16.dp, 12.dp)) {
                    Text(l10n(if (foreignCode) "share.import.scan.foreign" else "share.import.scan.hint"), font = Font.callout, align = TextAlign.Center)
                }
            }
        }
    }
}

/** Route `share.import-preview`: the seed's active timetable as if it had arrived by link. */
@Composable
internal fun ShareImportPreviewRoute() {
    val model = appModel
    val envelope = remember {
        val database = model.database
        val id = model.activeTimetable?.id
        if (database == null || id == null) null else ShareExport.encode(database, id, includeTasks = true).first.text
    }
    if (envelope != null) ShareImportView(ShareInbound.Envelope(envelope)) else ProgressView()
}
