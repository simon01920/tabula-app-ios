package sk.simondev.tabula.attachments

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.AttachmentKind
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.tasks.TaskDraft
import sk.simondev.tabula.logic.tasks.TaskDraftRescue
import sk.simondev.tabula.state.AppModel
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** Puts the new list into the editor's draft: `{ value -> edit { it.copy(attachments = value) } }`. */
typealias AttachmentsUpdate = (List<AttachmentRef>) -> Unit

/**
 * One attachment-editing session per open task editor. The editor creates it with [rememberAttachmentEditorSession] and wraps itself in
 * [AttachmentsHost] once, so:
 * - presenters (photo and file pickers, recorder, alerts, dialogs) exist once, outside the form;
 * - store protection lives exactly as long as the editor: every ID it showed or added stays protected until it closes;
 * - [importingCount] lets the editor disable Save and swipe-to-dismiss while a copy runs, so a save can never drop an attachment whose
 *   file is still being copied; a copy that finishes after the editor closed is deleted, nobody can add it any more;
 * - a recording's temporary file is deleted only after its ref is in the draft; when the copy fails the user can retry or delete it.
 * Every change to the attachments goes through this session, so it always knows the current refs. Main thread only; the store is called on one background lane, in order.
 */
@Stable
class AttachmentEditorSession(private val context: Context, private val model: AppModel) {
    /** Copies in flight. While > 0 the editor must not save or be swiped away. */
    var importingCount by mutableIntStateOf(0)
        private set
    /** Stored files of the current refs (missing = not on this device). */
    var files by mutableStateOf<Map<EntityID<AttachmentRef>, File>>(emptyMap())
        private set
    /** Bytes used by all attachments (footer). */
    var usage by mutableStateOf<Long?>(null)
        private set
    val player = VoiceNotePlayer(context)

    // What the host presents.
    internal var showPhotoPicker by mutableStateOf(false)
    internal var showFilePicker by mutableStateOf(false)
    internal var showRecorder by mutableStateOf(false)
    internal var showLinkPrompt by mutableStateOf(false)
    internal var linkText by mutableStateOf("")
    internal var showInvalidLink by mutableStateOf(false)
    internal var renameTarget by mutableStateOf<AttachmentRef?>(null)
    internal var renameText by mutableStateOf("")
    internal var deleteTarget by mutableStateOf<AttachmentRef?>(null)
    internal var linkToOpen by mutableStateOf<String?>(null)
    /** Message of the error alert. */
    internal var importError by mutableStateOf<String?>(null)
    /** A recording whose copy failed: kept until the user retries or deletes it. */
    internal var pendingVoiceNote by mutableStateOf<File?>(null)

    /** The editor's current draft, kept in a file while another app (picker, viewer) is in front. */
    var draft: TaskDraft? = null
    private val rescue = draftRescue(model)
    internal fun keepDraft() { draft?.let { rescue.keep(it, model.now) } }
    internal fun forgetDraft() = rescue.forget()

    private var target: AttachmentsUpdate? = null
    private var refs: List<AttachmentRef> = emptyList()
    private val protection = AttachmentEditorProtection()
    private val owner = UUID.randomUUID()
    private var isEnded = false
    private val store = model.environment.attachments
    private val quota get() = AttachmentQuota(model.entitlements)
    // Not tied to the composition: a copy that outlives the editor still has to clean up after itself.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lane = Dispatchers.IO.limitedParallelism(1)

    // Lifecycle (called by the host)

    internal fun begin(initial: List<AttachmentRef>) {
        refs = initial
        protection.record(initial)
        refresh()
    }

    /** The editor closed: stop playback, end protection (orphans are then subject to the grace period). */
    internal fun end() {
        isEnded = true
        player.stop()
        deletePendingVoiceNote()
        scope.launch(lane) { store.clearProtection(owner) }
    }

    /** Protection, files and usage for the current refs. Nothing once the editor ended: an orphan would stay protected until relaunch. */
    private fun refresh() {
        if (isEnded) return
        val ids = protection.ids
        val shown = AttachmentReferences.visible(refs).filter { it.kind != AttachmentKind.link }
        scope.launch {
            withContext(lane) {
                store.setProtectedIDs(ids, owner)
                shown.mapNotNull { ref -> store.file(ref.id, ref.fileName)?.let { ref.id to it } }.toMap() to store.totalUsage()
            }.let { (found, used) -> files = found; usage = used }
        }
    }

    // Actions of the section (each passes the way into the draft)

    fun requestPhoto(update: AttachmentsUpdate) { target = update; showPhotoPicker = true }
    fun requestFile(update: AttachmentsUpdate) { target = update; showFilePicker = true }
    fun requestVoiceNote(update: AttachmentsUpdate) { target = update; player.stop(); showRecorder = true }
    fun requestLink(update: AttachmentsUpdate) { target = update; linkText = ""; showLinkPrompt = true }
    fun requestRename(ref: AttachmentRef, update: AttachmentsUpdate) { target = update; renameText = ref.title.orEmpty(); renameTarget = ref }
    fun requestDelete(ref: AttachmentRef, update: AttachmentsUpdate) { target = update; deleteTarget = ref }

    fun move(ref: AttachmentRef, by: Int, update: AttachmentsUpdate) {
        target = update
        mutate { current ->
            val order = AttachmentReferences.visible(current).map { it.id }.toMutableList()
            val index = order.indexOf(ref.id)
            if (index < 0 || index + by !in order.indices) return@mutate current
            order.add(index + by, order.removeAt(index))
            AttachmentReferences.reordered(current, order)
        }
    }

    /** Tap on a row: open, play/pause, or the link confirmation. */
    fun activate(ref: AttachmentRef) {
        val file = files[ref.id]
        when {
            // Validated again: refs can arrive through sync; only http(s) is ever offered.
            ref.kind == AttachmentKind.link -> {
                linkToOpen = AttachmentLink.validated(ref.url.orEmpty())
                showInvalidLink = linkToOpen == null
            }
            file == null -> {}
            ref.kind == AttachmentKind.voiceNote -> player.toggle(ref.id, file)
            else -> open(file)
        }
    }

    /** Shows the stored file in another app (read access to this one file). Without a viewer for its type, the share sheet. */
    fun open(file: File) {
        player.stop()
        keepDraft()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(AttachmentFileName.pathExtension(file.name))
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        try {
            // Play services takes "application/octet-stream" for a Wallet pass and closes without a word.
            if (type == null) throw ActivityNotFoundException()
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(flags))
        } catch (_: ActivityNotFoundException) {
            val send = Intent(Intent.ACTION_SEND).setType(type ?: "application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri).addFlags(flags)
            send.clipData = ClipData.newRawUri(null, uri)   // carries the grant through the chooser
            context.startActivity(Intent.createChooser(send, null).addFlags(flags))
        }
    }

    // Actions of the host's dialogs

    internal fun commitRename() {
        val id = renameTarget?.id ?: return
        val title = EditorText.trimmedOrNil(renameText)?.let { text -> text.take(text.offsetByCodePoints(0, minOf(200, text.codePointCount(0, text.length)))) }
        mutate { refs -> refs.map { if (it.id == id) it.copy(title = title) else it } }
        renameTarget = null
    }

    /** Only the ref leaves the draft; the file is removed by the cleanup after the task is saved. */
    internal fun confirmDelete(ref: AttachmentRef) {
        if (player.playingID == ref.id) player.stop()
        mutate { refs -> refs.filter { it.id != ref.id } }
        deleteTarget = null
    }

    internal fun addLink() {
        val url = AttachmentLink.validated(linkText)
        linkText = ""
        if (url == null) { showInvalidLink = true; return }
        append(EntityID(UUID.randomUUID()), AttachmentKind.link) { it.copy(url = url) }
    }

    internal fun openLink(url: String) = try {
        keepDraft()
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }

    internal fun importPhoto(uri: Uri) = import(AttachmentKind.photo) { id, quota ->
        val mime = context.contentResolver.getType(uri)
        val name = AttachmentFileName.generated("Photo", fileExtension(mime) ?: "jpg", Instant.now(), ZoneId.systemDefault())
        store.importStream({ context.contentResolver.openInputStream(uri) }, null, id, name, contentType(mime, name), quota)
    }

    internal fun importFile(uri: Uri) = import(AttachmentKind.file) { id, quota ->
        val mime = context.contentResolver.getType(uri)
        val (shownName, size) = describe(uri)
        val name = AttachmentFileName.sanitize(shownName.orEmpty(), fileExtension(mime))
        store.importStream({ context.contentResolver.openInputStream(uri) }, size, id, name, contentType(mime, name), quota)
    }

    /** Copies a finished recording in. On failure it is kept for Try Again / Delete, unless the editor is gone. */
    internal fun importVoiceNote(recording: File) {
        pendingVoiceNote = null
        val name = AttachmentFileName.generated("VoiceNote", "m4a", Instant.now(), ZoneId.systemDefault())
        import(AttachmentKind.voiceNote, { recording.delete() }, { if (isEnded) recording.delete() else pendingVoiceNote = recording }) { id, quota ->
            store.importFile(recording, id, name, null, quota)
        }
    }

    internal fun retryVoiceNote() { pendingVoiceNote?.let(::importVoiceNote) }

    internal fun deletePendingVoiceNote() {
        pendingVoiceNote?.delete()
        pendingVoiceNote = null
    }

    // Footer

    val usageText: String?
        get() {
            val used = model.formatter.fileSize(usage ?: return null)
            val limit = quota.limitBytes ?: return model.renderer.format("attachments.usage.unlimited", used)
            return model.renderer.format("attachments.usage.limited", used, model.formatter.fileSize(limit))
        }

    // Internals

    private fun mutate(change: (List<AttachmentRef>) -> List<AttachmentRef>) {
        if (isEnded) return
        refs = change(refs)
        protection.record(refs)
        target?.invoke(refs)
        refresh()
    }

    private fun append(id: EntityID<AttachmentRef>, kind: AttachmentKind, fill: (AttachmentRef) -> AttachmentRef) = mutate { refs ->
        refs + fill(AttachmentRef(id, EditorEntities.placeholderMeta, kind, sortIndex = AttachmentReferences.nextSortIndex(refs)))
    }

    /** Copies one file in (counted in [importingCount]), then appends its ref. Failures show an alert. */
    private fun import(
        kind: AttachmentKind, onSuccess: () -> Unit = {}, onFailure: () -> Unit = {},
        copy: (EntityID<AttachmentRef>, AttachmentQuota) -> StoredAttachmentFile,
    ) {
        val id = EntityID<AttachmentRef>(UUID.randomUUID())
        val quota = quota
        protection.record(id)   // protected before the folder exists
        refresh()
        importingCount += 1
        scope.launch {
            val stored = try {
                withContext(lane) { copy(id, quota) }
            } catch (error: Exception) {   // a document provider of another app can throw anything
                onFailure()
                importError = message(error)
                importingCount -= 1
                return@launch
            }
            onSuccess()
            if (isEnded) withContext(lane) { runCatching { store.deleteFiles(id) } }   // no orphan left behind
            else append(id, kind) { it.copy(fileName = stored.fileName, contentType = stored.contentType, byteCount = stored.byteCount) }
            importingCount -= 1
        }
    }

    private fun message(error: Exception): String = when (error) {
        is AttachmentStoreError.QuotaExceeded ->
            model.renderer.format("attachments.error.quota", model.formatter.fileSize(error.needed), model.formatter.fileSize(error.available))
        is AttachmentStoreError.NotARegularFile -> model.renderer.string("attachments.error.folder")
        else -> model.renderer.string("attachments.error.generic")
    }

    /** Name and size a document provider reports; both can be missing. */
    private fun describe(uri: Uri): Pair<String?, Long?> =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
            if (!row.moveToFirst()) return@use null
            fun <T> value(column: String, read: Cursor.(Int) -> T): T? = row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let { row.read(it) }
            value(OpenableColumns.DISPLAY_NAME, Cursor::getString) to value(OpenableColumns.SIZE, Cursor::getLong)
        } ?: (null to null)

    private fun fileExtension(mime: String?): String? = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it.lowercase(Locale.ROOT)) }

    /** The stored type identifier: by extension, else the family of the MIME type. */
    private fun contentType(mime: String?, name: String): String? = if (AttachmentContentType.resolve(null, name) != AttachmentContentType.generic) null
    else when (mime?.substringBefore('/')) {
        "image" -> "public.image"
        "audio" -> "public.audio"
        "video" -> "public.movie"
        "text" -> "public.text"
        else -> null
    }
}

internal fun draftRescue(model: AppModel) = TaskDraftRescue(File(model.environment.storeDirectory, "draft-rescue.json"))

/** The session of the hosting editor; null when `AttachmentsSection` is used without [AttachmentsHost]. */
val LocalAttachmentEditorSession = staticCompositionLocalOf<AttachmentEditorSession?> { null }

@Composable
fun rememberAttachmentEditorSession(): AttachmentEditorSession {
    val context = LocalContext.current.applicationContext
    val model = appModel
    return remember { AttachmentEditorSession(context, model) }
}

/** `EditorScaffold(bottomBar = …)`: "Adding attachment…" while a copy runs. */
fun attachmentsBanner(session: AttachmentEditorSession): (@Composable () -> Unit)? = if (session.importingCount == 0) null else ({
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        ProgressView()
        Text(l10n("attachments.adding.banner"), font = Font.footnote)
    }
})

/** `.attachmentsHost(session, initial:)`: presenters and lifecycle of a session. Wrap the editor's scaffold in it, once. */
@Composable
fun AttachmentsHost(session: AttachmentEditorSession, initial: List<AttachmentRef>, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAttachmentEditorSession provides session, content = content)

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(session) {
        session.begin(initial)
        onDispose {
            // Closed by the user, not taken down with the activity behind another app.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) session.forgetDraft()
            session.end()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session.player.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { session.forgetDraft() }   // back from the other app

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(session::importPhoto) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { it.forEach(session::importFile) }
    LaunchedEffect(session.showPhotoPicker) {
        if (session.showPhotoPicker) { session.showPhotoPicker = false; session.keepDraft(); photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    }
    LaunchedEffect(session.showFilePicker) {
        if (session.showFilePicker) { session.showFilePicker = false; session.keepDraft(); runCatching { documents.launch(arrayOf("*/*")) } }   // no document picker installed
    }

    Sheet(session.showRecorder, { session.showRecorder = false }) { VoiceNoteRecorderSheet(session::importVoiceNote) }

    val cancel = AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel)
    Alert(
        l10n("attachments.link.title"), session.showLinkPrompt, { session.showLinkPrompt = false }, l10n("attachments.link.message"),
        listOf(cancel, AlertAction(l10n("attachments.link.add")) { session.addLink() }),
    ) {
        TextField(
            session.linkText, { session.linkText = it }, l10n("attachments.link.field"), prompt = l10n("attachments.link.field"),
            keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Done),
        )
    }
    Alert(
        l10n("attachments.link.invalid.title"), session.showInvalidLink, { session.showInvalidLink = false }, l10n("attachments.link.invalid.message"),
        listOf(cancel),
    )
    Alert(
        l10n("attachments.rename.title"), session.renameTarget != null, { session.renameTarget = null },
        actions = listOf(cancel, AlertAction(l10n("editor.common.save")) { session.commitRename() }),
    ) {
        TextField(session.renameText, { session.renameText = it }, l10n("attachments.rename.field"), prompt = l10n("attachments.rename.field"))
    }
    val deleting = session.deleteTarget
    ConfirmationDialog(
        l10n("attachments.delete.title"), deleting != null, { session.deleteTarget = null }, l10n("attachments.delete.message"),
        listOf(AlertAction(l10n("attachments.delete.confirm"), AlertAction.Role.Destructive) { deleting?.let(session::confirmDelete) }, cancel),
    )
    val link = session.linkToOpen
    ConfirmationDialog(
        l10n("attachments.link.open.title"), link != null, { session.linkToOpen = null }, link,
        listOf(AlertAction(l10n("attachments.link.open.confirm")) { link?.let(session::openLink) }, cancel),
    )
    Alert(
        l10n("attachments.error.title"), session.importError != null, { session.importError = null }, session.importError,
        if (session.pendingVoiceNote == null) listOf(cancel) else listOf(
            AlertAction(l10n("attachments.voice.retry")) { session.retryVoiceNote() },
            AlertAction(l10n("attachments.voice.deleteRecording"), AlertAction.Role.Destructive) { session.deletePendingVoiceNote() },
        ),
    )
}
