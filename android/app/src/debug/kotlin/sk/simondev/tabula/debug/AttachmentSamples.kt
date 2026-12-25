package sk.simondev.tabula.debug

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import sk.simondev.tabula.attachments.AttachmentsHost
import sk.simondev.tabula.attachments.AttachmentsSection
import sk.simondev.tabula.attachments.VoiceNoteRecorderSheet
import sk.simondev.tabula.attachments.attachmentsBanner
import sk.simondev.tabula.attachments.rememberAttachmentEditorSession
import sk.simondev.tabula.core.model.AttachmentKind
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.editors.EditorScaffold
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.attachments.AttachmentQuota
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.state.ApplyResult
import java.io.ByteArrayOutputStream
import java.util.UUID

private data class Draft(val attachments: List<AttachmentRef>)

/** The attachments section with one attachment of each kind (and one that is not on this device). */
@Composable
fun AttachmentsSample() {
    val store = appModel.environment.attachments
    var initial by remember { mutableStateOf<Draft?>(null) }
    LaunchedEffect(Unit) {
        fun stored(kind: AttachmentKind, name: String, bytes: ByteArray, index: Int): AttachmentRef {
            val id = EntityID<AttachmentRef>(UUID.randomUUID())
            val file = store.importStream({ bytes.inputStream() }, null, id, name, null, AttachmentQuota.unlimited)
            return AttachmentRef(id, EditorEntities.placeholderMeta, kind, fileName = file.fileName, contentType = file.contentType, byteCount = file.byteCount, sortIndex = index)
        }
        val picture = ByteArrayOutputStream()
        Bitmap.createBitmap(IntArray(600 * 400) { Color.rgb(it % 600 / 3, 120, it / 600 / 2) }, 600, 400, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, picture)
        initial = Draft(
            listOf(
                stored(AttachmentKind.photo, "Photo.jpg", picture.toByteArray(), 0), stored(AttachmentKind.file, "Worksheet 4.pdf", ByteArray(182_000), 1),
                AttachmentRef(EntityID(UUID.randomUUID()), EditorEntities.placeholderMeta, AttachmentKind.link, url = "https://www.example.com/algebra", sortIndex = 2),
                stored(AttachmentKind.voiceNote, "VoiceNote.m4a", ByteArray(48_000), 3),
                AttachmentRef(EntityID(UUID.randomUUID()), EditorEntities.placeholderMeta, AttachmentKind.voiceNote, fileName = "x.m4a", byteCount = 9_000, sortIndex = 4),
            ),
        )
    }
    val draft = initial ?: return
    val session = rememberAttachmentEditorSession()
    AttachmentsHost(session, draft.attachments) {
        EditorScaffold(
            "Attachments", draft, { true }, { ApplyResult.Applied(emptyList()) }, isBusy = session.importingCount > 0, bottomBar = attachmentsBanner(session),
        ) { current, edit ->
            AttachmentsSection(current.attachments, { change -> edit { it.copy(attachments = change(it.attachments)) } }, EntityID(UUID(0, 1)))
        }
    }
}

@Composable
fun RecorderSample() = VoiceNoteRecorderSheet { it.delete() }
