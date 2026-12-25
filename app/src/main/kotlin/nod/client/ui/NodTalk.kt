package nod.client.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nod.client.R
import nod.client.data.DraftStore
import nod.client.logic.SpeechEnd
import nod.client.logic.SpokenText
import nod.client.model.ChatMessage
import nod.client.ui.components.QuietButton

enum class TalkStep { LISTENING, WAITING, READING }

/**
 * Talking without touching the phone: the owner speaks, a pause sends it, the phone reads the
 * answer aloud and listens again. It ends by itself as soon as Nod wants something decided,
 * because a yes belongs on the screen, and whenever the app leaves it.
 */
class NodTalk internal constructor(private val nod: NodController) {
    var step by mutableStateOf<TalkStep?>(null)
        internal set
    internal var key: String? = null
    private var job: Job? = null
    private var sendNow = false

    fun isIn(chatKey: String): Boolean = step != null && key == chatKey

    fun start(botId: String?) {
        stop()
        if (nod.voice.recorder != null) {
            nod.notice = nod.text(R.string.recording_elsewhere)
            return
        }
        key = DraftStore.chatKey(botId)
        step = TalkStep.LISTENING
        // It may end before its first pause, so the job is known before it begins.
        val next = nod.viewModelScope.launch(start = CoroutineStart.LAZY) {
            val own = coroutineContext[Job]
            try {
                do {
                    val goesOn = listen(botId)
                } while (goesOn)
            } finally {
                // The next conversation may have begun already.
                if (job === own) {
                    step = null
                    key = null
                }
            }
        }
        job = next
        next.start()
    }

    /** What was said and not sent yet is thrown away. */
    fun stop() {
        val at = step ?: return
        job?.cancel()
        job = null
        step = null
        key = null
        if (at == TalkStep.LISTENING) nod.voice.cancelRecording()
        if (at == TalkStep.READING) nod.stopReading()
    }

    /** Sends without waiting for a pause. */
    fun finishSentence() {
        sendNow = true
    }

    /** One turn of the conversation. False ends it. */
    private suspend fun listen(botId: String?): Boolean {
        step = TalkStep.LISTENING
        sendNow = false
        if (stopForCard(botId)) return false
        nod.voice.startRecording(botId)
        val recorder = nod.voice.recorder ?: return false
        val end = SpeechEnd()
        while (recorder.running && !sendNow) {
            delay(TICK_MS)
            if (stopForCard(botId)) return false
            when (end.heard(recorder.loudness, SystemClock.elapsedRealtime())) {
                SpeechEnd.Verdict.GO_ON -> Unit
                SpeechEnd.Verdict.FINISHED -> sendNow = true
                SpeechEnd.Verdict.NOTHING_SAID -> {
                    nod.voice.cancelRecording()
                    nod.notice = nod.text(R.string.talk_nothing_said)
                    return false
                }
            }
        }
        // The microphone was taken away in the middle of a sentence.
        if (!sendNow && !recorder.full) {
            nod.voice.cancelRecording()
            nod.notice = nod.text(R.string.voice_unavailable)
            return false
        }
        if (stopForCard(botId)) return false
        step = TalkStep.WAITING
        val sent = nod.voice.finishAndSend(botId) ?: return false
        val answers = answersTo(sent, botId) ?: return false
        step = TalkStep.READING
        for (answer in answers) if (!read(answer, botId)) return false
        if (stopForCard(botId)) return false
        // The last word is still in the room.
        delay(ECHO_MS)
        return true
    }

    private suspend fun answersTo(sent: String, botId: String?): List<ChatMessage>? {
        val since = SystemClock.elapsedRealtime()
        var stableSince = 0L
        var before = emptyList<ChatMessage>()
        while (SystemClock.elapsedRealtime() - since < LONGEST_WAIT_MS) {
            delay(TICK_MS)
            // The message itself says why it could not be sent.
            if (nod.outbox.any { it.clientId == sent && it.failed }) return null
            val messages = nod.messagesOf(botId)?.messages.orEmpty()
            val mine = messages.indexOfFirst { it.id == sent }
            val answers = if (mine < 0) emptyList() else messages.drop(mine + 1).filter { it.isAssistant }
            // While Nod waits for the owner it may count as working for hours.
            if (answers.isEmpty() || answers != before || (nod.isWorking(botId) && answers.none(::needsEyes))) {
                before = answers
                stableSince = SystemClock.elapsedRealtime()
                continue
            }
            // Nod may write several messages in a row.
            if (SystemClock.elapsedRealtime() - stableSince >= STABLE_MS) return answers
        }
        nod.notice = nod.text(R.string.talk_no_answer)
        return null
    }

    /** False when the owner or another sound stopped it. */
    private suspend fun read(answer: ChatMessage, botId: String?): Boolean {
        if (SpokenText.of(answer, nod.text(R.string.aloud_code_block)) == null) return true
        nod.readAloud(answer, botId)
        while (nod.reading?.messageId == answer.id) delay(TICK_MS)
        return nod.reader.finished == answer.id
    }

    /** Nod could take spoken words as the answer to whatever waits in this chat, so nothing is recorded or sent then (ACT-11). */
    private fun stopForCard(botId: String?): Boolean {
        if (nod.messagesOf(botId)?.messages.orEmpty().none(::needsEyes)) return false
        nod.voice.cancelRecording()
        nod.notice = nod.text(R.string.talk_needs_you)
        return true
    }

    private fun needsEyes(message: ChatMessage): Boolean =
        message.isQuestion || message.isUnsentDraft || message.approval?.isPending == true

    private companion object {
        const val TICK_MS = 100L
        const val STABLE_MS = 700L
        const val ECHO_MS = 400L
        const val LONGEST_WAIT_MS = 5 * 60_000L
    }
}

/** Stands where the message field is while owner and Nod talk. */
@Composable
internal fun TalkRow(controller: NodController) {
    val step = controller.talk.step ?: return
    if (step == TalkStep.READING) ReadingClock(controller.reader)
    val line = stringResource(
        when (step) {
            TalkStep.LISTENING -> R.string.talk_listening
            TalkStep.WAITING -> R.string.talk_waiting
            TalkStep.READING -> R.string.talk_reading
        },
    )
    // A dark screen would end the conversation.
    Column(
        modifier = Modifier.keepScreenOn().fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (step == TalkStep.WAITING) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    painter = painterResource(if (step == TalkStep.LISTENING) R.drawable.ic_mic else R.drawable.ic_volume_up),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = line,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val recorder = controller.voice.recorder
        if (step == TalkStep.LISTENING && recorder != null) {
            LinearProgressIndicator(
                progress = { (recorder.loudness * 2f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                drawStopIndicator = {},
            )
        }
        Row(Modifier.align(Alignment.End)) {
            if (step == TalkStep.LISTENING) QuietButton(stringResource(R.string.talk_send_now), onClick = controller.talk::finishSentence)
            QuietButton(stringResource(R.string.talk_end), onClick = controller.talk::stop)
        }
    }
}
