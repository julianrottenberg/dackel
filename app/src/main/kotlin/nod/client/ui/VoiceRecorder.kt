package nod.client.ui

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.data.Recording
import nod.client.data.VoiceFile
import nod.client.logic.Wav
import nod.client.model.Artifact
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Writes the microphone to a file until it is told to stop. A paused recording can go on. */
class VoiceRecorder(private val voice: VoiceFile) {
    var millis by mutableLongStateOf(0L)
        private set
    var loudness by mutableFloatStateOf(0f)
        private set
    var running by mutableStateOf(false)
        private set
    /** The longest message Nod takes. */
    val full: Boolean get() = written >= Wav.MAX_DATA_BYTES
    private val wanted = AtomicBoolean(false)

    @Volatile
    private var written = 0L
    private var worker: Thread? = null

    /** The screen has asked for the microphone before. Without it, this returns false. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        // After a pause the last words are still being written.
        worker?.join(3_000)
        if (worker?.isAlive == true || written >= Wav.MAX_DATA_BYTES) return false
        val least = AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (least <= 0) return false
        val input = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                Wav.RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(least * 2, Wav.RATE),
            )
        } catch (_: RuntimeException) {
            return false
        }
        if (input.state != AudioRecord.STATE_INITIALIZED) {
            input.release()
            return false
        }
        wanted.set(true)
        running = true
        worker = thread(name = "voice") { write(input) }
        return true
    }

    private fun write(input: AudioRecord) {
        try {
            (if (written == 0L) voice.create() else voice.append(written)).use { out ->
                val buffer = ByteArray(Wav.RATE / 10 * 2)
                input.startRecording()
                while (wanted.get() && written < Wav.MAX_DATA_BYTES) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), Wav.MAX_DATA_BYTES - written).toInt())
                    if (count <= 0) break
                    out.write(buffer, 0, count)
                    written += count
                    millis = Wav.millisOf(written)
                    loudness = Wav.peak(buffer, count)
                }
            }
        } catch (_: Exception) {
            // The microphone went away or the storage is full. What was said until then stays.
        } finally {
            runCatching { input.stop() }
            input.release()
            loudness = 0f
            running = false
        }
    }

    /** Ends the recording and waits until the file is complete. Not for the main thread. */
    fun finish(): Recording? {
        wanted.set(false)
        worker?.join(3_000)
        val complete = Recording(voice, minOf(written, voice.length) / 2 * 2)
        return if (complete.millis >= SHORTEST_MS) complete else null.also { voice.delete() }
    }

    /** The app left the screen. What was said so far can still be sent. */
    fun pause() = wanted.set(false)

    private companion object {
        /** Anything shorter was a slip of the finger. */
        const val SHORTEST_MS = 600L
    }
}

/** Hands a player the sound without ever writing it down in the clear. */
private class SoundSource(private val sound: VoiceFile) : MediaDataSource() {
    private val length = sound.length
    override fun getSize(): Long = length
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        try {
            sound.read(position, buffer, offset, size)
        } catch (_: IOException) {
            -1
        }

    override fun close() = Unit
}

/** Plays a sound file from a chat. It is fetched on the first tap and deleted afterwards. */
@Composable
internal fun AudioPlayer(controller: NodController, artifact: Artifact, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var player by remember(artifact.id) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(artifact.id) { mutableStateOf(false) }
    var loading by remember(artifact.id) { mutableStateOf(false) }
    var position by remember(artifact.id) { mutableLongStateOf(0L) }
    var length by remember(artifact.id) { mutableLongStateOf(0L) }
    var dragging by remember(artifact.id) { mutableStateOf(false) }
    var error by remember(artifact.id) { mutableStateOf<String?>(null) }
    val sound = remember(artifact.id) { VoiceFile(File(File(context.cacheDir, "voice"), "play-${UUID.randomUUID()}")) }
    val unplayable = stringResource(R.string.audio_failed)

    DisposableEffect(artifact.id) {
        onDispose {
            player?.release()
            sound.delete()
        }
    }
    LaunchedEffect(playing) {
        while (playing && isActive) {
            if (!dragging) player?.let { position = it.currentPosition.toLong() }
            delay(100)
        }
    }

    val speed = controller.settings?.aloudSpeed?.rate ?: 1f
    LaunchedEffect(player, playing, speed) {
        // Setting a speed starts a paused player.
        if (playing) runCatching { player?.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f) }
    }

    // One voice at a time: an answer read aloud pauses the sound, and the sound ends the reading.
    val aloud = controller.reading != null
    LaunchedEffect(aloud) {
        if (aloud && playing) {
            player?.pause()
            playing = false
        }
    }

    LaunchedEffect(controller.sounding) {
        if (controller.sounding !== sound && playing) {
            player?.pause()
            playing = false
        }
    }

    fun toggle() {
        val ready = player
        if (ready != null) {
            if (playing) {
                ready.pause()
                playing = false
            } else {
                controller.stopReading()
                controller.sounding = sound
                controller.voice.makeRoomForSound()
                ready.start()
                playing = true
            }
            return
        }
        if (loading) return
        controller.stopReading()
        loading = true
        error = null
        scope.launch {
            controller.library.downloadSound(artifact, sound).fold(
                onSuccess = {
                    controller.stopReading()
                    controller.sounding = sound
                    controller.voice.makeRoomForSound()
                    val opened = runCatching {
                        MediaPlayer().apply {
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build(),
                            )
                            setDataSource(SoundSource(sound))
                            setOnCompletionListener {
                                playing = false
                                position = 0L
                            }
                            prepare()
                            start()
                        }
                    }.getOrNull()
                    player = opened
                    playing = opened != null
                    length = opened?.duration?.toLong() ?: 0L
                    if (opened == null) error = unplayable
                },
                onFailure = { error = it.message },
            )
            loading = false
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val label = stringResource(if (playing) R.string.audio_pause else R.string.audio_play)
            FilledIconButton(
                onClick = ::toggle,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier.size(48.dp).semantics { contentDescription = label },
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play), contentDescription = null)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val seekLabel = stringResource(R.string.audio_position)
                Slider(
                    value = if (length > 0) (position.toFloat() / length).coerceIn(0f, 1f) else 0f,
                    onValueChange = { part ->
                        dragging = true
                        position = (part * length).toLong()
                    },
                    onValueChangeFinished = {
                        player?.seekTo(position, MediaPlayer.SEEK_CLOSEST)
                        dragging = false
                    },
                    enabled = player != null && length > 0,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = seekLabel },
                )
                Text(
                    text = error ?: if (length > 0) "${Wav.clock(position)} / ${Wav.clock(length)}" else fileLine(artifact),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
            SpeedButton(controller)
        }
    }
}
