package nod.client.logic

import nod.client.model.ChatMessage
import nod.client.model.MessagePage

/** A message and the chat it is in. Null is Nod's own chat. */
data class Found(val botId: String?, val message: ChatMessage)

/** [missing] chats gave no answer, so something may be missing from [items]. */
data class FoundEverywhere(val items: List<Found>, val missing: Int = 0)

object SearchLogic {
    /** Newest first. When no chat answered at all, that is a failure and not an empty result. */
    fun merge(answers: List<Pair<String?, Result<MessagePage>>>): Result<FoundEverywhere> {
        val failed = answers.filter { it.second.isFailure }
        if (failed.isNotEmpty() && failed.size == answers.size) return Result.failure(failed.first().second.exceptionOrNull()!!)
        val items = answers.flatMap { (bot, page) -> page.getOrNull()?.let { found(bot, it) }.orEmpty() }
        return Result.success(FoundEverywhere(items.sortedByDescending { it.message.createdAt }, failed.size))
    }

    fun found(botId: String?, page: MessagePage): List<Found> =
        page.messages.filterNot { it.cardAnswer }.map { Found(botId, it) }
}
