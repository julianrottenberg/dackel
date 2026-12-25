package nod.client.logic

import nod.client.data.Recording
import nod.client.model.ChatMessage
import java.time.Duration
import java.time.Instant

/** A message the owner sent that Nod has not stored yet. */
data class OutgoingMessage(
    val clientId: String,
    val botId: String?,
    val text: String,
    val createdAt: String,
    val attachments: List<UploadedAttachment> = emptyList(),
    val replyToMessageId: String? = null,
    val replyQuote: String? = null,
    /** A voice message that still has to be uploaded. */
    val recording: Recording? = null,
    /** The conversation it was written in. */
    val threadId: String? = null,
    /** The clear Nod's chat had last when it was written, "" for none. Null when that was not known. */
    val clearedAt: String? = null,
    /** When the chat on the screen had been stored, for words written under one whose clear mark was not known. */
    val writtenUnder: String? = null,
    /** Null while it is on its way. */
    val error: String? = null,
    /** What the owner's bubble shows instead of the protocol word in [text]. */
    val displayText: String? = null,
    /** Nod's newest message on the screen when this was written. */
    val seenMessageId: String? = null,
    /** A written reply to an open question is its answer, as in Nod's web chat. */
    val answers: Boolean = false,
    /** Nod refuses this number, because a first try of the recording is still with it. */
    val conflict: Boolean = false,
) {
    val failed: Boolean get() = error != null
}

/** Why a message that waited needs a second yes: by now it could mean something else to Nod (ACT-10). */
enum class SecondLook { NEW_CHAT, OPEN_QUESTION, NEWER_ANSWER, OLD }

object Outbox {
    private val OLD: Duration = Duration.ofHours(12)

    fun secondLook(message: OutgoingMessage, shown: List<ChatMessage>, threadId: String?, now: Instant, clearedAt: String = ""): SecondLook? {
        val written = runCatching { Instant.parse(message.createdAt) }.getOrNull()
        val newer = shown.any { other ->
            other.isAssistant && written != null && runCatching { Instant.parse(other.createdAt) }.getOrNull()?.isAfter(written) == true
        }
        val cleared = message.botId == null && when (message.clearedAt) {
            null -> clearedAfter(clearedAt, message.writtenUnder ?: message.createdAt)
            else -> message.clearedAt != clearedAt
        }
        return when {
            cleared -> SecondLook.NEW_CHAT
            message.threadId != null && !threadId.isNullOrBlank() && message.threadId != threadId -> SecondLook.NEW_CHAT
            // Written as the answer to exactly that question, it means what it says.
            shown.any { (it.isQuestion || it.approval?.isPending == true) && it.id != message.replyToMessageId } -> SecondLook.OPEN_QUESTION
            newer -> SecondLook.NEWER_ANSWER
            written == null || Duration.between(written, now) > OLD -> SecondLook.OLD
            else -> null
        }
    }

    /** Whether the clear [mark] is younger than [time]. */
    fun clearedAfter(mark: String?, time: String?): Boolean {
        val cut = runCatching { Instant.parse(mark) }.getOrNull() ?: return false
        val then = runCatching { Instant.parse(time) }.getOrNull() ?: return false
        return cut.isAfter(then)
    }

    /** Nod stores a message under the id the app gave it, so a stored one leaves the outbox. */
    fun settle(outbox: List<OutgoingMessage>, stored: List<ChatMessage>): List<OutgoingMessage> {
        if (outbox.isEmpty()) return outbox
        val ids = stored.mapTo(HashSet()) { it.id }
        return outbox.filterNot { it.clientId in ids }
    }

    fun forChat(outbox: List<OutgoingMessage>, botId: String?): List<OutgoingMessage> =
        outbox.filter { it.botId == botId }
}
