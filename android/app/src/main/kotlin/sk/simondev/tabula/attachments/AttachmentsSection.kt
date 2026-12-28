package sk.simondev.tabula.attachments

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.AttachmentKind
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.attachments.AttachmentReferences

/**
 * The task editor's attachments section. It only shows rows and changes the draft through [onChange]; pickers, dialogs and lifecycle live in
 * [AttachmentsHost], which the editor wraps itself in once:
 *
 *     val session = rememberAttachmentEditorSession()
 *     AttachmentsHost(session, initial.attachments) {
 *         EditorScaffold(…, isBusy = session.importingCount > 0, bottomBar = attachmentsBanner(session)) { draft, edit ->
 *             AttachmentsSection(draft.attachments, { value -> edit { it.copy(attachments = value) } }, draft.taskID)
 *         }
 *     }
 *
 * Files are copied into the attachment store the moment they are added. If the editor is cancelled they are orphans and the cleanup removes
 * them after the grace period. [editing]: the editor's edit mode, which shows the drag handles here too. Removing an attachment only drops the ref; the file is deleted by the cleanup after the save.
 */
@Composable
fun AttachmentsSection(
    attachments: List<AttachmentRef>, onChange: AttachmentsUpdate, @Suppress("UNUSED_PARAMETER") ownerID: EntityID<TaskItem>, editing: Boolean = false,
) {
    val session = LocalAttachmentEditorSession.current
    val visible = AttachmentReferences.visible(attachments)
    Section(l10n("attachments.section.title"), session?.usageText?.takeIf { visible.isNotEmpty() || (session.usage ?: 0) > 0 }) {
        if (session == null) {
            // Not hosted (programming error): never offer actions without their presenters, and never claim "No attachments".
            Text(l10n("attachments.unavailable"), font = Font.subheadline, color = Color.secondary)
            return@Section
        }
        if (visible.isEmpty() && session.importingCount == 0) Text(l10n("attachments.empty"), font = Font.subheadline, color = Color.secondary)
        ReorderableRows(visible, { it.id }, editing, { from, to -> session.move(visible[from], to - from, onChange) }, lifts = true) { ref ->
            AttachmentItem(ref, visible.indexOf(ref), visible.lastIndex, session, onChange)
        }
        if (session.importingCount > 0) Row(
            Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            ProgressView()
            Text(l10n("attachments.importing"), color = Color.secondary)
        }
        Menu({
            MenuItem(l10n("attachments.add.photo"), "photo.on.rectangle") { session.requestPhoto(onChange) }
            MenuItem(l10n("attachments.add.file"), "doc") { session.requestFile(onChange) }
            MenuItem(l10n("attachments.add.link"), "link") { session.requestLink(onChange) }
            MenuItem(l10n("attachments.add.voiceNote"), "mic") { session.requestVoiceNote(onChange) }
        }) { Label(l10n("attachments.add"), "paperclip", color = Color.ink) }
    }
}

@Composable
private fun AttachmentItem(ref: AttachmentRef, index: Int, last: Int, session: AttachmentEditorSession, onChange: AttachmentsUpdate) {
    val file = session.files[ref.id]
    val rename = l10n("attachments.rename")
    val moveUp = l10n("attachments.moveUp")
    val moveDown = l10n("attachments.moveDown")
    val delete = l10n("editor.common.delete")
    fun action(title: String, run: () -> Unit) = CustomAccessibilityAction(title) { run(); true }
    ContextMenu({
        if (ref.kind != AttachmentKind.link && file != null) MenuItem(l10n("attachments.preview"), "eye") { session.open(file) }
        if (ref.kind == AttachmentKind.link) MenuItem(l10n("attachments.link.open.confirm"), "safari") { session.activate(ref) }
        MenuItem(rename, "pencil") { session.requestRename(ref, onChange) }
        MenuItem(moveUp, "arrow.up", enabled = index > 0) { session.move(ref, -1, onChange) }
        MenuItem(moveDown, "arrow.down", enabled = index < last) { session.move(ref, 1, onChange) }
        MenuItem(delete, "trash", destructive = true) { session.requestDelete(ref, onChange) }
    }) { openMenu ->
        SwipeActions(
            trailing = listOf(
                SwipeAction(delete, "trash", Color.red) { session.requestDelete(ref, onChange) },
                SwipeAction(rename, "pencil", Color.systemGray) { session.requestRename(ref, onChange) },
            ),
        ) {
            AttachmentRow(
                ref, file, session.player, { session.activate(ref) }, openMenu,
                listOf(
                    action(rename) { session.requestRename(ref, onChange) }, action(moveUp) { session.move(ref, -1, onChange) },
                    action(moveDown) { session.move(ref, 1, onChange) }, action(delete) { session.requestDelete(ref, onChange) },
                ),
            )
        }
    }
}
