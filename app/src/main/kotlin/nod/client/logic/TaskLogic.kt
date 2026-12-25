package nod.client.logic

import nod.client.model.Activity
import nod.client.model.AppState
import nod.client.model.ChatMessage
import nod.client.model.NodTask

enum class TaskGroup { NEEDS_YOU, WORKING, WAITING, FINISHED }

object TaskLogic {
    private const val FINISHED_LIMIT = 20

    fun groupOf(task: NodTask): TaskGroup = when (task.status) {
        "needs_you" -> TaskGroup.NEEDS_YOU
        "queued", "working" -> TaskGroup.WORKING
        "waiting", "scheduled" -> TaskGroup.WAITING
        else -> TaskGroup.FINISHED
    }

    /** Newest first in every group, and only the latest finished ones. */
    fun grouped(tasks: List<NodTask>): Map<TaskGroup, List<NodTask>> {
        val groups = tasks.sortedByDescending { it.closedAt ?: it.updatedAt }.groupBy(::groupOf)
        return TaskGroup.entries.mapNotNull { group ->
            val items = groups[group].orEmpty()
                .let { if (group == TaskGroup.FINISHED) it.take(FINISHED_LIMIT) else it }
            if (items.isEmpty()) null else group to items
        }.toMap()
    }
}

/** Something that waits for the owner, for the top of the chat list. */
data class OpenAsk(val messageId: String, val botId: String?, val text: String, val isApproval: Boolean)

object AskLogic {
    fun openAsks(state: AppState): List<OpenAsk> {
        val own = state.messages.mapNotNull { message -> askOf(message) }
        val known = own.mapTo(HashSet()) { it.botId }
        val helpers = state.bots.filter { it.needsYou && it.id !in known }.map { bot ->
            OpenAsk("", bot.id, bot.question.ifBlank { bot.lastMessageText }, isApproval = false)
        }
        return own + helpers
    }

    /** Tasks Nod gave to helpers that wait for the owner. Nod's own chat shows them too, so nobody has to go looking. */
    fun ofHelpers(tasks: List<NodTask>): List<NodTask> =
        tasks.filter { it.needsYou && it.delegatedTo != null && it.botId != null && it.questionMessageId != null }

    private fun askOf(message: ChatMessage): OpenAsk? {
        val approval = message.approval
        return when {
            approval != null && approval.isPending -> OpenAsk(message.id, message.botId, approval.title, true)
            message.isAssistant && message.isQuestion ->
                OpenAsk(message.id, message.botId, ChatUiLogic.messagePreview(message), false)
            else -> null
        }
    }
}

object ActivityLogic {
    /** What to write under a name while it works, or null when only "Thinking" fits. */
    fun lineFor(activity: List<Activity>, botId: String?): String? {
        val mine = activity.filter { it.botId == botId }
        val best = mine.lastOrNull { it.step.isNotBlank() } ?: mine.lastOrNull { it.title.isNotBlank() } ?: return null
        val text = best.step.ifBlank { best.title }.trim()
        return if (best.site.isBlank() || text.contains(best.site)) text else "$text (${best.site})"
    }
}
