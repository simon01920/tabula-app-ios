package sk.simondev.tabula.tasks

import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TaskItem

// Placeholder with the signatures of `attachments/AttachmentsSection` until it is ported: delete this file and import the real one.

/** Attachment presenters and in-flight copies of one editor. */
class AttachmentEditorSession {
    val importingCount = 0
}

@Composable
fun AttachmentsHost(session: AttachmentEditorSession, initial: List<AttachmentRef>) {}

@Composable
fun AttachmentsSection(attachments: List<AttachmentRef>, onChange: (List<AttachmentRef>) -> Unit, ownerID: EntityID<TaskItem>) {}
