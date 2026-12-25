package nod.client.logic

import nod.client.data.DraftStore
import nod.client.model.AppState
import nod.client.model.ChatMessage

/** Which chats hold an answer the owner has not looked at yet. */
object SeenLogic {
    /** The time of the newest answer per chat. */
    fun latestAnswers(state: AppState): Map<String, String> {
        val latest = LinkedHashMap<String, String>()
        state.messages.lastOrNull { it.isAssistant && it.botId == null && it.createdAt.isNotBlank() }
            ?.let { latest[DraftStore.chatKey(null)] = it.createdAt }
        for (bot in state.bots) {
            if (bot.latestReplyAt.isNotBlank()) latest[DraftStore.chatKey(bot.id)] = bot.latestReplyAt
        }
        return latest
    }

    /** On the first start nothing counts as new. */
    fun baseline(seen: Map<String, String>, latest: Map<String, String>): Map<String, String> =
        seen.ifEmpty { latest }

    fun isNew(latest: String?, seen: String?): Boolean {
        val answered = Moments.parse(latest) ?: return false
        val looked = Moments.parse(seen) ?: return true
        return answered.isAfter(looked)
    }

    /** The first answer after the owner's last look, or null. [messages] are in the order of the chat. */
    fun firstUnread(messages: List<ChatMessage>, seen: String?): ChatMessage? =
        messages.firstOrNull { it.isAssistant && it.id.isNotBlank() && isNew(it.createdAt, seen) }

    /** Never moves backwards, so an old page that loads late changes nothing. */
    fun look(seen: Map<String, String>, key: String, at: String?): Map<String, String> =
        if (at != null && isNew(at, seen[key])) seen + (key to at) else seen
}
