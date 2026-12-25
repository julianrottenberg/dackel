package nod.client.logic

import nod.client.model.ChatMessage
import java.time.Duration

/** One stored message and where it stands in a run of messages from the same side. */
data class ChatRow(
    val key: String,
    val message: ChatMessage,
    val time: String,
    val dayLabel: String?,
    val first: Boolean,
    val last: Boolean,
)

object ChatRows {
    private val pause = Duration.ofMinutes(10)

    /**
     * Browser screenshots of one turn arrive as one short message each. The web folds a run of
     * them into one gallery, and so does the chat list.
     */
    fun collapseScreenshots(messages: List<ChatMessage>): List<ChatMessage> {
        val result = ArrayList<ChatMessage>(messages.size)
        var previousWasScreenshot = false
        for (message in messages) {
            val screenshot = isBrowserScreenshot(message)
            val previous = result.lastOrNull()
            if (screenshot && previousWasScreenshot && previous != null && previous.turnId == message.turnId) {
                result[result.lastIndex] = previous.copy(
                    text = "",
                    displayText = null,
                    attachments = previous.attachments + message.attachments,
                    createdAt = message.createdAt,
                )
            } else {
                result += if (screenshot) message.copy(text = "", displayText = null) else message
            }
            previousWasScreenshot = screenshot
        }
        return result
    }

    private fun isBrowserScreenshot(message: ChatMessage): Boolean {
        if (message.role != "assistant" || message.presentation != null || message.turnId.isNullOrBlank()) return false
        if (message.attachments.size != 1) return false
        val artifact = message.attachments[0]
        if (artifact.mimeType != "image/png") return false
        val caption = message.text
        val matches = (caption.isEmpty() && artifact.source == "browser_screenshot") ||
            caption == "Browser screenshot." ||
            caption == "Browser screenshot: ${artifact.name}"
        if (!matches) return false
        return message.reactions.isEmpty() && message.replyToMessageId == null && message.replyQuote == null &&
            message.audioCaption == null
    }

    /**
     * Messages in chronological order. A run ends when somebody else speaks, a new day
     * starts or ten minutes pass. The key is the stream a message was written in, so the list
     * keeps its place when the stored message replaces the live one.
     */
    fun of(messages: List<ChatMessage>, todayLabel: String, yesterdayLabel: String, twentyFour: Boolean? = null): List<ChatRow> {
        val items = chatListItems(collapseScreenshots(messages), todayLabel, yesterdayLabel, twentyFour = twentyFour)
        val starts = items.mapIndexed { index, item ->
            index == 0 || item.dayLabel != null || parted(items[index - 1].message, item.message)
        }
        val used = HashSet<String>()
        return items.mapIndexed { index, item ->
            ChatRow(
                key = keyOf(item.message, index, used),
                message = item.message,
                time = item.time,
                dayLabel = item.dayLabel,
                first = starts[index],
                last = index == items.lastIndex || starts[index + 1],
            )
        }
    }

    private fun parted(before: ChatMessage, after: ChatMessage): Boolean {
        if (before.role != after.role || before.speakerBotId != after.speakerBotId) return true
        val from = Moments.parse(before.createdAt) ?: return false
        val to = Moments.parse(after.createdAt) ?: return false
        return Duration.between(from, to) > pause
    }

    /** A list must never hold the same key twice, whatever the server sends. */
    private fun keyOf(message: ChatMessage, index: Int, used: HashSet<String>): String {
        for (key in listOfNotNull(message.streamId, message.id)) {
            if (key.isNotBlank() && used.add(key)) return key
        }
        return "row-$index".also { used.add(it) }
    }
}
