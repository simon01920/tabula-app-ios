package sk.simondev.tabula.attachments

import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.AttachmentKind
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.attachments.AttachmentFileName
import sk.simondev.tabula.logic.attachments.AttachmentLink
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.CountdownFormat
import sk.simondev.tabula.logic.formatting.DynamicL10nKeys
import java.io.File
import java.io.IOException
import kotlin.math.max

/**
 * One row of the attachments section: thumbnail (decoded small, never the full image) or a symbol by kind and type, title, details (size,
 * link address, voice-note duration), play/pause for voice notes. [file]: null when it is not on this device, or for a link.
 */
@Composable
fun AttachmentRow(
    ref: AttachmentRef, file: File?, player: VoiceNotePlayer, activate: () -> Unit, onLongClick: (() -> Unit)? = null, actions: List<CustomAccessibilityAction> = emptyList(),
) {
    val renderer = appModel.renderer
    val formatter = appModel.formatter
    val isLink = ref.kind == AttachmentKind.link
    val isVoiceNote = ref.kind == AttachmentKind.voiceNote
    val isMissing = !isLink && file == null
    val isPlaying = player.playingID == ref.id
    val iconSize = scaledMetric(44.dp, FontRole.Body)
    val pixels = with(LocalDensity.current) { iconSize.roundToPx() }
    val thumbnail by produceState<ImageBitmap?>(null, file, pixels) { value = if (file != null && symbol(ref) == "photo") thumbnail(file, pixels) else null }
    val duration by produceState<Long?>(null, file) { value = if (file != null && isVoiceNote) VoiceNotePlayer.duration(file) else null }

    val details = (if (isLink) listOfNotNull(ref.url) else listOfNotNull(
        duration?.let { CountdownFormat.string((it + 500) / 1000 * 1.0) }, ref.byteCount?.takeIf { it > 0 }?.let(formatter::fileSize),
    )).ifEmpty { null }?.let(renderer::joined)
    val playing = l10n("attachments.voice.playing")
    val hint = when {
        isLink -> l10n("attachments.hint.link")
        isMissing -> null
        isVoiceNote -> l10n(if (isPlaying) "attachments.voice.pause" else "attachments.voice.play")
        else -> l10n("attachments.hint.preview")
    }
    TapRow(
        activate,
        Modifier.semantics {
            if (isPlaying) stateDescription = playing
            onClick(hint, null)
            customActions = actions
        },
        enabled = !isMissing, onLongClick = onLongClick,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(iconSize).clip(ContinuousShape(8.dp)).background(Color.quaternaryFill), Alignment.Center) {
                thumbnail?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    ?: Icon(symbol(ref), font = Font.title3, color = Color.secondary)
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(title(ref), color = Color.primary, maxLines = 3)
                if (details != null) Text(details, font = Font.caption, color = Color.secondary, maxLines = 2)
                if (isMissing) Text(l10n("attachments.missing"), font = Font.caption, color = Color.secondary)
            }
            if (isVoiceNote && !isMissing) Icon(if (isPlaying) "pause.circle.fill" else "play.circle.fill", font = Font.title2, color = Color.ink)
            if (isLink) Icon("arrow.up.forward.square", color = Color.ink)
        }
    }
}

/** User title, else the file name (files), host (links) or the name of the kind (photos, voice notes). */
@Composable
private fun title(ref: AttachmentRef): String = EditorText.trimmedOrNil(ref.title) ?: when (ref.kind) {
    AttachmentKind.file -> ref.fileName
    AttachmentKind.link -> AttachmentLink.host(ref.url) ?: ref.url
    else -> null
} ?: l10n(DynamicL10nKeys.attachmentKind(ref.kind))

private suspend fun thumbnail(file: File, pixels: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(max(1, minOf(info.size.width, info.size.height) / max(1, pixels)))   // keeps EXIF orientation
        }.asImageBitmap()
    } catch (_: IOException) {   // not an image this phone can decode: the symbol stays
        null
    }
}

/** The symbol of an attachment without a thumbnail: by kind, then by Apple's type family. */
private fun symbol(ref: AttachmentRef): String = when (ref.kind) {
    AttachmentKind.link -> "link"
    AttachmentKind.voiceNote -> "waveform"
    AttachmentKind.photo -> "photo"
    else -> symbols[AttachmentFileName.pathExtension(ref.fileName.orEmpty())] ?: families[ref.contentType] ?: "doc"
}

private val families = mapOf("public.image" to "photo", "public.audio" to "waveform", "public.movie" to "film", "public.text" to "doc.text")
private val symbols = listOf(
    "pdf" to "doc.richtext", "jpg jpeg png heic heif gif tif tiff webp" to "photo", "m4a mp3 wav" to "waveform", "mov mp4" to "film",
    "xls xlsx numbers" to "tablecells", "ppt pptx key" to "play.rectangle", "zip" to "doc.zipper", "txt rtf csv ics md" to "doc.text",
).flatMap { (extensions, symbol) -> extensions.split(' ').map { it to symbol } }.toMap()
