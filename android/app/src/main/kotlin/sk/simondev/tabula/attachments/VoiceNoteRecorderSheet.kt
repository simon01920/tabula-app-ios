package sk.simondev.tabula.attachments

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import sk.simondev.tabula.appshell.ProtectsUnsavedWork
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.CountdownFormat
import sk.simondev.tabula.settings.startSafely
import java.io.File
import java.util.Locale

/**
 * Records a voice-note attachment: Record / Stop, elapsed time. Save hands the temporary .m4a to [onSave] (which copies it into the
 * attachment store and deletes it), Cancel deletes it. Microphone access is asked on the first tap of Record.
 */
@Composable
fun VoiceNoteRecorderSheet(onSave: (File) -> Unit) {
    val context = LocalContext.current
    val dismiss = LocalDismiss.current
    val locale = appModel.formatter.locale
    val recorder = remember { VoiceNoteRecorder(context.applicationContext) }
    var showDenied by remember { mutableStateOf(false) }
    var showFailed by remember { mutableStateOf(false) }
    /** Recording again deletes the previous take, so it asks first. */
    var confirmsReplace by remember { mutableStateOf(false) }
    val hasWork = recorder.isRecording || recorder.recordedFile != null

    fun start() { showFailed = !recorder.start() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) start() else showDenied = true }
    fun startRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    InteractiveDismissDisabled(hasWork)
    ProtectsUnsavedWork(hasWork)
    DisposableEffect(recorder) { onDispose { recorder.discard() } }   // nothing left to delete after Save
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { recorder.stoppedByItself(VoiceNoteRecorder.AutoStop.interrupted) }

    NavigationStack {
        NavigationPage(
            l10n("attachments.voice.title"),
            leading = { ToolbarButton(null, l10n("editor.common.cancel"), { recorder.discard(); dismiss() }) },
            trailing = {
                ToolbarButton(null, l10n("editor.common.save"), { recorder.take()?.let(onSave); dismiss() }, enabled = recorder.recordedFile != null, bold = true)
            },
        ) {
            val safe = LocalSafeArea.current
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth()
                        .padding(start = safe.start + 16.dp, top = safe.top + 16.dp, end = safe.end + 16.dp, bottom = safe.bottom + 16.dp),
                    Arrangement.spacedBy(28.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
                ) {
                    ElapsedTime(recorder, locale)
                    Button(
                        {
                            when {
                                recorder.isRecording -> recorder.stop()
                                recorder.recordedFile != null -> confirmsReplace = true
                                else -> startRecording()
                            }
                        },
                        style = ButtonStyle.BorderedProminent, tint = if (recorder.isRecording) Color.correction else Color.ink,
                    ) {
                        Label(
                            l10n(if (recorder.isRecording) "attachments.voice.stop" else "attachments.voice.record"),
                            if (recorder.isRecording) "stop.fill" else "mic.fill", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            Font.title3.semibold(),
                        )
                    }
                    recorder.autoStop?.let { reason ->
                        val key = when (reason) {
                            VoiceNoteRecorder.AutoStop.limitReached -> "attachments.voice.stopped.limit"
                            VoiceNoteRecorder.AutoStop.interrupted -> "attachments.voice.stopped.interrupted"
                            VoiceNoteRecorder.AutoStop.failed -> "attachments.voice.stopped.failed"
                        }
                        Label(l10n(key), "exclamationmark.circle", font = Font.footnote.semibold(), color = Color.secondary)
                    }
                    Text(l10n("attachments.voice.hint"), font = Font.footnote, color = Color.secondary, align = TextAlign.Center)
                }
            }
        }
    }
    ConfirmationDialog(
        l10n("attachments.voice.replace.title"), confirmsReplace, { confirmsReplace = false }, l10n("attachments.voice.replace.message"),
        listOf(
            AlertAction(l10n("attachments.voice.replace.confirm"), AlertAction.Role.Destructive) { startRecording() },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    Alert(
        l10n("attachments.voice.denied.title"), showDenied, { showDenied = false }, l10n("attachments.voice.denied.message"),
        listOf(
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
            AlertAction(l10n("attachments.voice.openSettings")) {
                context.startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            },
        ),
    )
    Alert(l10n("attachments.voice.failed"), showFailed, { showFailed = false }, actions = listOf(AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel)))
}

/** The time recorded so far, redrawn twice a second. */
@Composable
private fun ElapsedTime(recorder: VoiceNoteRecorder, locale: Locale) {
    val seconds by produceState(recorder.elapsedMillis() / 1000, recorder.isRecording, recorder.recordedFile) {
        value = recorder.elapsedMillis() / 1000
        while (recorder.isRecording) { delay(500); value = recorder.elapsedMillis() / 1000 }
    }
    val label = l10n("attachments.voice.elapsed")
    val spoken = remember(seconds, locale) { spokenDuration(seconds, locale) }
    Text(
        CountdownFormat.string(seconds.toDouble()), Modifier.clearAndSetSemantics { contentDescription = label; stateDescription = spoken },
        Font.largeTitle.monospacedDigit(),
    )
}

/** "1 minute, 5 seconds"; zero parts are left out. */
private fun spokenDuration(seconds: Long, locale: Locale): String {
    val parts = listOfNotNull(
        if (seconds >= 60) Measure(seconds / 60, MeasureUnit.MINUTE) else null,
        if (seconds % 60 > 0 || seconds < 60) Measure(seconds % 60, MeasureUnit.SECOND) else null,
    )
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE).formatMeasures(*parts.toTypedArray())
}
