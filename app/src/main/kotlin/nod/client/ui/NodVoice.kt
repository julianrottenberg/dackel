package nod.client.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.data.DraftStore
import nod.client.data.VoiceFile
import nod.client.logic.ChatLogic
import nod.client.logic.OutgoingMessage

/** Recording a voice message. The recording lies encrypted on the phone until Nod has it. */
class NodVoice internal constructor(private val nod: NodController, private val context: Context) {
    /** The recording in progress, and the chat it belongs to. */
    var recorder by mutableStateOf<VoiceRecorder?>(null)
        internal set
    var recordingKey by mutableStateOf<String?>(null)
        internal set

    fun startRecording(botId: String?) {
        if (recorder != null) {
            nod.notice = nod.text(R.string.recording_elsewhere)
            return
        }
        // Asked before the first word, not after the last.
        if (nod.refusedFullOutbox()) return
        nod.stopReading()
        nod.sounding = null
        val next = VoiceRecorder(VoiceFile(File(VoiceFile.recordings(context), UUID.randomUUID().toString())))
        if (next.start()) {
            recorder = next
            recordingKey = DraftStore.chatKey(botId)
        } else {
            nod.notice = nod.text(R.string.voice_unavailable)
        }
    }

    /** The microphone is off while the app is not on the screen. What was said can still be sent. */
    fun pauseRecording() {
        recorder?.pause()
    }

    /** What is about to sound must not end up in a voice message. A conversation that is listening ends instead. */
    fun makeRoomForSound() {
        if (nod.talk.step == TalkStep.LISTENING) nod.talk.stop() else pauseRecording()
    }

    /** Goes on after a pause, at the end of what was said. */
    fun resumeRecording() {
        val current = recorder ?: return
        nod.stopReading()
        nod.sounding = null
        nod.viewModelScope.launch {
            val going = withContext(Dispatchers.IO) { runCatching { current.start() }.getOrDefault(false) }
            if (!going) nod.notice = nod.text(R.string.voice_unavailable)
        }
    }

    fun cancelRecording() {
        val current = takeRecorder() ?: return
        nod.ioScope.launch { current.finish()?.delete() }
    }

    fun sendRecording(botId: String?) {
        nod.viewModelScope.launch { finishAndSend(botId) }
    }

    /** The id of the message that is on its way now, or null when nothing was recorded. */
    internal suspend fun finishAndSend(botId: String?): String? {
        val current = takeRecorder() ?: return null
        val asked = currentCoroutineContext()[Job]
        // Once taken it is sent or deleted, also when a conversation ends in this moment.
        return withContext(NonCancellable) {
            val recording = withContext(Dispatchers.IO) { current.finish() }
            if (recording == null) {
                nod.notice = nod.text(R.string.voice_too_short)
                return@withContext null
            }
            if (asked?.isCancelled == true) {
                nod.ioScope.launch { recording.delete() }
                return@withContext null
            }
            val reply = nod.replies.remove(DraftStore.chatKey(botId))
            val id = ChatLogic.newClientMessageId()
            nod.enqueue(
                OutgoingMessage(
                    clientId = id,
                    botId = botId,
                    text = "",
                    createdAt = Instant.now().toString(),
                    replyToMessageId = reply?.messageId,
                    replyQuote = reply?.quote,
                    recording = recording,
                ),
            )
            id
        }
    }

    private fun takeRecorder(): VoiceRecorder? = recorder.also {
        recorder = null
        recordingKey = null
    }
}
