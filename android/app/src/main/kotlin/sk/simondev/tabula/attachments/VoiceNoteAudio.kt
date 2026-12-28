package sk.simondev.tabula.attachments

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.model.AttachmentRef
import sk.simondev.tabula.core.model.EntityID
import java.io.File
import java.io.IOException
import java.util.UUID

/** Exclusive use of the speaker / microphone; [onLoss] runs when a call, an alarm or another app takes it. */
private class AudioFocus(context: Context, private val onLoss: () -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    fun take(gain: Int, attributes: AudioAttributes): Boolean {
        release()
        val new = AudioFocusRequest.Builder(gain).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) onLoss() }.build()
        if (manager.requestAudioFocus(new) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        request = new
        return true
    }

    fun release() {
        request?.let(manager::abandonAudioFocusRequest)
        request = null
    }
}

private val speech: AudioAttributes =
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

/** Records one voice note at a time as AAC (.m4a) in the cache folder. Main thread only; the caller holds RECORD_AUDIO. */
class VoiceNoteRecorder(private val context: Context) {
    /** Why a recording stopped without the user tapping Stop. */
    enum class AutoStop {
        /** The 10-minute cap was reached. */
        limitReached,
        /** A call, an alarm, another app, or this app left the screen (Android then feeds silence). */
        interrupted,
        /** The encoder failed; what was recorded so far is kept. */
        failed,
    }

    var isRecording by mutableStateOf(false)
        private set
    /** The finished (or in-progress) recording's temporary file. */
    var recordedFile by mutableStateOf<File?>(null)
        private set
    /** Set when the recording stopped by itself (shown under the timer). */
    var autoStop by mutableStateOf<AutoStop?>(null)
        private set
    private var startedAt = 0L
    private var recordedMillis = 0L
    private var recorder: MediaRecorder? = null
    private val focus = AudioFocus(context) { stoppedByItself(AutoStop.interrupted) }

    /** The recorder stopped on its own: keep the file, show why. */
    fun stoppedByItself(reason: AutoStop) {
        if (!isRecording) return
        stop()
        if (recordedFile != null) autoStop = reason
    }

    /** Starts recording (an earlier recording is deleted); false when it could not start. */
    fun start(): Boolean {
        discard()
        val file = File(context.cacheDir, "tabula-voice-${UUID.randomUUID()}.m4a")
        val new = MediaRecorder(context)
        try {
            if (!focus.take(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, speech)) throw IOException("audio is in use")
            new.setAudioSource(MediaRecorder.AudioSource.MIC)
            new.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            new.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            new.setAudioSamplingRate(44_100)
            new.setAudioChannels(1)
            new.setAudioEncodingBitRate(96_000)
            new.setMaxDuration(maxMillis.toInt())
            new.setOutputFile(file)
            // Only the current recorder may stop the session, never a late callback of an earlier one.
            new.setOnInfoListener { from, what, _ ->
                if (from === recorder && what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stoppedByItself(AutoStop.limitReached)
            }
            new.setOnErrorListener { from, _, _ -> if (from === recorder) stoppedByItself(AutoStop.failed) }
            new.prepare()
            new.start()
        } catch (_: Exception) {   // IOException, IllegalStateException, SecurityException and vendor RuntimeExceptions
            new.release()
            file.delete()
            focus.release()
            return false
        }
        recorder = new
        recordedFile = file
        startedAt = SystemClock.elapsedRealtime()
        isRecording = true
        return true
    }

    /** Stops recording; the file stays until [take] or [discard], unless nothing at all was recorded. */
    fun stop() {
        val current = recorder ?: return
        recordedMillis = elapsedMillis()
        recorder = null
        isRecording = false
        try {
            current.stop()
        } catch (_: RuntimeException) {   // stopped before the first sample: the file is not playable
            recordedFile?.delete()
            recordedFile = null
            recordedMillis = 0
        }
        current.release()
        focus.release()
    }

    /** Milliseconds recorded so far (capped where the recorder stops by itself). */
    fun elapsedMillis(): Long = if (isRecording) (SystemClock.elapsedRealtime() - startedAt).coerceIn(0, maxMillis) else recordedMillis

    /** Hands the finished recording over (the caller now owns the temporary file). */
    fun take(): File? {
        stop()
        return recordedFile.also { recordedFile = null }
    }

    /** Stops and deletes the recording. */
    fun discard() {
        stop()
        recordedFile?.delete()
        recordedFile = null
        recordedMillis = 0
        autoStop = null
    }

    companion object {
        /** Longest recording. */
        const val maxMillis = 600_000L
    }
}

/** Plays one voice note at a time. Main thread only. */
class VoiceNotePlayer(private val context: Context) {
    /** The attachment playing now. */
    var playingID by mutableStateOf<EntityID<AttachmentRef>?>(null)
        private set
    private var player: MediaPlayer? = null
    private val focus = AudioFocus(context) { stop() }
    /** Headphones were unplugged: never go on over the loudspeaker. Registered while playing. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = stop()
    }

    /** Plays [file] for [id], or stops when [id] is already playing. */
    fun toggle(id: EntityID<AttachmentRef>, file: File) {
        val wasPlaying = playingID == id
        stop()
        if (wasPlaying || !focus.take(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, speech)) return
        val new = MediaPlayer()
        try {
            new.setAudioAttributes(speech)
            new.setDataSource(file.path)
            // Only the current player may stop playback, never a late callback of an earlier one.
            new.setOnCompletionListener { if (it === player) stop() }
            new.setOnErrorListener { from, _, _ -> if (from === player) stop(); true }
            new.prepare()
            new.start()
        } catch (_: Exception) {
            new.release()
            focus.release()
            return
        }
        player = new
        playingID = id
        ContextCompat.registerReceiver(context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun stop() {
        if (player != null) context.unregisterReceiver(unplugged)
        player?.release()
        player = null
        playingID = null
        focus.release()
    }

    companion object {
        /** Duration of an audio file in milliseconds. */
        suspend fun duration(of: File): Long? = withContext(Dispatchers.IO) {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(of.path)
                reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } catch (_: RuntimeException) {
                null
            } finally {
                reader.release()
            }
        }
    }
}
