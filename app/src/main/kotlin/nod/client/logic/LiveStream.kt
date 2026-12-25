package nod.client.logic

import nod.client.model.Activity
import nod.client.model.ChatMessage
import nod.client.model.Turn
import nod.client.model.WorkParser
import org.json.JSONObject

/** An answer Nod is still writing. */
data class LiveAnswer(
    val id: String,
    val turnId: String,
    val botId: String?,
    val text: String,
    /** Nod finished writing; the stored message arrives with the next refresh. */
    val done: Boolean = false,
    /** The stream broke off here, so words may be missing before the next ones. */
    val broken: Boolean = false,
)

data class LiveState(
    val answers: List<LiveAnswer> = emptyList(),
    val closed: List<String> = emptyList(),
    /** When Nod's chat was last cleared, as the last refresh said. Blank for never, null before the first refresh. */
    val clearedAt: String? = null,
) {
    fun forChat(botId: String?): List<LiveAnswer> = answers.filter { it.botId == botId && it.text.isNotBlank() }
}

sealed interface LiveEvent {
    data object Refresh : LiveEvent
    data class Delta(
        val threadId: String,
        val turnId: String,
        val botId: String?,
        val streamId: String,
        val text: String,
        val done: Boolean,
    ) : LiveEvent
    data class Working(val items: List<Activity>) : LiveEvent
    data object Other : LiveEvent
}

/** Turns the frames of GET /api/events into the text the chat shows while Nod writes. */
object LiveStream {
    private const val CLOSED_LIMIT = 256

    /** Nod and its helpers rarely write more than a few answers at once. */
    internal const val MAX_ANSWERS = 50
    internal const val MAX_LIVE_CHARS = 200_000
    private const val GAP = " … "

    fun parse(json: JSONObject): LiveEvent = when (json.optString("type")) {
        "refresh" -> LiveEvent.Refresh
        "activity" -> LiveEvent.Working(WorkParser.parseActivities(json.optJSONArray("items")))
        "delta" -> {
            val turnId = json.optString("turnId")
            LiveEvent.Delta(
                threadId = if (json.isNull("threadId")) "" else json.optString("threadId"),
                turnId = turnId,
                botId = if (json.isNull("botId")) null else json.optString("botId").takeIf { it.isNotBlank() },
                streamId = json.optString("streamId").ifBlank { "turn:$turnId" },
                text = if (json.isNull("text")) "" else json.optString("text"),
                done = json.optBoolean("done", false),
            )
        }
        else -> LiveEvent.Other
    }

    /** Deltas of another conversation, of a closed stream or without text change nothing. */
    fun apply(state: LiveState, delta: LiveEvent.Delta, threadId: String): LiveState {
        if (threadId.isNotBlank() && delta.threadId.isNotBlank() && delta.threadId != threadId) return state
        if (delta.streamId in state.closed) return state
        val current = state.answers.firstOrNull { it.id == delta.streamId }
        if (current != null && current.turnId != delta.turnId) return state
        if (delta.done) {
            if (current == null) return state.copy(closed = (state.closed + delta.streamId).takeLast(CLOSED_LIMIT))
            return state.copy(answers = state.answers.map { if (it.id == delta.streamId) it.copy(done = true) else it })
        }
        if (delta.text.isEmpty() || current?.done == true) return state
        // The whole answer arrives with the next refresh.
        if (current != null && current.text.length >= MAX_LIVE_CHARS) return state
        val grown = (current?.copy(text = if (current.broken) current.text.trimEnd() + GAP + delta.text.trimStart() else current.text + delta.text, broken = false)
            ?: LiveAnswer(delta.streamId, delta.turnId, delta.botId, delta.text))
        if (current == null && state.answers.size >= MAX_ANSWERS) return state
        val next = grown.copy(text = grown.text.take(MAX_LIVE_CHARS))
        return state.copy(
            answers = if (current == null) {
                state.answers + next
            } else {
                state.answers.map { if (it.id == delta.streamId) next else it }
            },
        )
    }

    /** The stream starts again. Nod does not repeat what it sent before, so the text so far stays. */
    fun resume(state: LiveState): LiveState =
        state.copy(answers = state.answers.map { if (it.done) it else it.copy(broken = true) })

    /** After a refresh: whatever is stored, finished or failed is no longer live. */
    fun settle(state: LiveState, messages: List<ChatMessage>, turns: List<Turn>, clearedAt: String = ""): LiveState {
        // After a clear the stored answer never comes, so in Nod's own chat the end of the turn has to do.
        val cleared = state.clearedAt != null && state.clearedAt != clearedAt
        if (state.answers.isEmpty()) return if (state.clearedAt == clearedAt) state else state.copy(clearedAt = clearedAt)
        val stored = messages.mapNotNullTo(HashSet()) { it.streamId }
        val ended = turns.filter { it.status == "failed" || it.status == "cancelled" }.mapTo(HashSet()) { it.id }
        val finished = if (cleared) turns.filter { it.status == "succeeded" }.mapTo(HashSet()) { it.id } else emptySet()
        val active = turns.filter { it.isActive }.mapTo(HashSet()) { it.id }
        val (gone, kept) = state.answers.partition {
            // The end of a broken answer may have been missed. Its turn tells.
            it.done || it.id in stored || it.turnId in ended || (it.broken && it.turnId !in active) ||
                (it.botId == null && it.turnId in finished)
        }
        if (gone.isEmpty()) return state.copy(clearedAt = clearedAt)
        return LiveState(kept, (state.closed + gone.map { it.id }).takeLast(CLOSED_LIMIT), clearedAt)
    }
}
