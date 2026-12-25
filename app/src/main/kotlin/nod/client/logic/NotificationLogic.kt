package nod.client.logic

import nod.client.data.NotificationMode
import nod.client.model.AppState
import nod.client.model.Bot
import nod.client.model.ChatMessage
import nod.client.model.NodTask
import org.json.JSONArray
import org.json.JSONObject

/** Bookkeeping for notifications. Chat keys and opaque ids only, never message text or names. */
data class SeenState(
    val initialized: Boolean = false,
    val messageIds: List<String> = emptyList(),
    val approvalIds: List<String> = emptyList(),
    val chatMessageIds: Map<String, List<String>> = emptyMap(),
    val chatApprovalIds: Map<String, List<String>> = emptyMap(),
    /** False in a seen file written before helper notifications existed (0.13.0). */
    val helpersInitialized: Boolean = false,
    /** Approvals and questions this phone posted, so a later poll can withdraw what is answered. */
    val postedItems: List<PostedItem> = emptyList(),
)

/** A posted approval or question notification, named only by ids so it can be withdrawn after a restart. */
data class PostedItem(val kind: NotificationKind, val id: String, val chatKey: String)

enum class NotificationKind { MESSAGE, APPROVAL, QUESTION }

enum class NotificationStatus { RUNNING, PAUSED, OFF, PERMISSION_MISSING }

data class PendingNotification(
    val kind: NotificationKind,
    val id: String,
    val chatKey: String,
    val previewText: String = "",
    /** Only ever drawn in FULL_TEXT mode by the poster; never written to the seen file. */
    val helperName: String = "",
)

data class NotificationDecision(
    val items: List<PendingNotification>,
    val next: SeenState,
    /** Posted approvals and questions the server no longer has open. Only computed from a full state. */
    val withdraw: List<PostedItem> = emptyList(),
)

object NotificationPolicy {
    const val POLL_INTERVAL_MINUTES = 15
    const val POLL_INTERVAL_MILLIS = 15L * 60L * 1000L
    const val RECONNECT_INITIAL_MILLIS = 1_000L
    const val RECONNECT_MAX_MILLIS = 60_000L

    fun usesPersistentService(mode: NotificationMode): Boolean = mode == NotificationMode.INSTANT

    /**
     * The job also runs for instant alerts: when Android refuses the service, it stands in
     * until the owner opens the app.
     */
    fun checksInJob(mode: NotificationMode): Boolean = mode != NotificationMode.OFF

    fun notificationStatus(
        mode: NotificationMode,
        permissionGranted: Boolean,
        instantPaused: Boolean,
    ): NotificationStatus = when {
        !permissionGranted -> NotificationStatus.PERMISSION_MISSING
        mode == NotificationMode.OFF -> NotificationStatus.OFF
        mode == NotificationMode.INSTANT && instantPaused -> NotificationStatus.PAUSED
        else -> NotificationStatus.RUNNING
    }

    /** Maps the notification mode to its periodic check interval, or null when there is none. */
    fun periodicIntervalMillis(mode: NotificationMode): Long? =
        if (mode == NotificationMode.EVERY_15_MINUTES) POLL_INTERVAL_MILLIS else null

    /** One reconnect delay for a zero based attempt count. It starts at 1 s, doubles and caps at 60 s. */
    fun reconnectDelayMillis(attempt: Int): Long {
        var delay = RECONNECT_INITIAL_MILLIS
        repeat(attempt.coerceAtLeast(0)) {
            delay = (delay * 2L).coerceAtMost(RECONNECT_MAX_MILLIS)
        }
        return delay
    }
}

object NotificationLogic {
    private const val MAX_REMEMBERED = 500
    const val MAIN_CHAT = "main"
    private const val TASK_ASK = "task-ask:"

    /** Marks the id of a question that Android did not let the app show. */
    private const val HELD = "held:"

    /**
     * /api/state's messages holds only the main chat (m.bot_id IS NULL in app.ts). Helper asks live in
     * `bots` (`needsYou`/`question`) and `tasks` that wait for the owner, helper replies in `bots.latestReply`.
     */
    fun decide(seen: SeenState, state: AppState): NotificationDecision {
        val assistantMessages = state.messages.filter { it.isAssistant && it.id.isNotBlank() }
        val currentOpenIds = currentOpenIds(state)
        if (!seen.initialized) {
            val baseline = ArrayList<SeenEntry>(assistantMessages.size + state.bots.size + state.tasks.size)
            for (message in assistantMessages) {
                baseline += SeenEntry(chatKeyFor(message.botId), message.id, message.approval?.takeIf { it.isPending }?.id)
            }
            val helperSeen = baselineHelperAndTasks(state)
            return NotificationDecision(
                items = emptyList(),
                next = snapshot(seen, baseline, helperSeen).copy(helpersInitialized = true),
            )
        }

        val newItems = ArrayList<PendingNotification>()
        val mainEntries = ArrayList<SeenEntry>(assistantMessages.size)
        val emitted = HashSet<String>()
        for (message in assistantMessages) {
            val chatKey = chatKeyFor(message.botId)
            val knownMessages = knownChatIds(seen.chatMessageIds, seen.messageIds, chatKey)
            val knownApprovals = knownChatIds(seen.chatApprovalIds, seen.approvalIds, chatKey)
            val approval = message.approval?.takeIf { it.isPending }
            mainEntries += SeenEntry(chatKey, message.id, approval?.id)
            when {
                approval != null -> {
                    if (approval.id !in knownApprovals && emitted.add(keyOf(chatKey, approval.id))) {
                        newItems += PendingNotification(
                            kind = NotificationKind.APPROVAL,
                            id = approval.id,
                            chatKey = chatKey,
                            previewText = approval.title.ifBlank { ChatUiLogic.messagePreview(message) },
                        )
                    }
                }
                message.id in knownMessages -> Unit
                // It was held back as a question and is answered by now. That makes it no new message.
                !message.isQuestion && HELD + message.id in knownMessages -> Unit
                message.isQuestion -> {
                    if (emitted.add(keyOf(chatKey, message.id))) {
                        newItems += PendingNotification(
                            kind = NotificationKind.QUESTION,
                            id = message.id,
                            chatKey = chatKey,
                            previewText = ChatUiLogic.messagePreview(message),
                        )
                    }
                }
                hasAnswerContent(message) -> {
                    if (emitted.add(keyOf(chatKey, message.id))) {
                        newItems += PendingNotification(
                            kind = NotificationKind.MESSAGE,
                            id = message.id,
                            chatKey = chatKey,
                            previewText = ChatUiLogic.messagePreview(message),
                        )
                    }
                }
            }
        }

        // The first run after the update from 0.13.0 knows main messages but no helper ids yet:
        // those old helper asks and replies must stay silent just like a fresh install's first run.
        val helpersFirstRun = !seen.helpersInitialized
        val helperSeen = LinkedHashMap<String, LinkedHashSet<String>>()
        helperSeen.putAll(baselineHelperAndTasks(state))
        val botsNeedingOwner = state.bots.filter { it.needsYou && it.id.isNotBlank() }
        val messageOpenBotIds = assistantMessages
            .filter { it.approval?.isPending == true || it.isQuestion }
            .mapNotNull { it.botId?.takeIf(String::isNotBlank) }
            .toSet()

        if (!helpersFirstRun) {
            for (bot in botsNeedingOwner) {
                if (bot.id in messageOpenBotIds) continue
                val askId = botAskId(bot)
                val known = knownChatIds(seen.chatMessageIds, seen.messageIds, bot.id)
                if (askId !in known && emitted.add(keyOf(bot.id, askId))) {
                    newItems += PendingNotification(
                        kind = NotificationKind.QUESTION,
                        id = askId,
                        chatKey = bot.id,
                        previewText = bot.question,
                        helperName = bot.name,
                    )
                }
            }
            for (bot in state.bots) {
                if (!isPlainHelperReply(bot)) continue
                val msgId = botReplyId(bot)
                val known = knownChatIds(seen.chatMessageIds, seen.messageIds, bot.id)
                if (msgId !in known && emitted.add(keyOf(bot.id, msgId))) {
                    newItems += PendingNotification(
                        kind = NotificationKind.MESSAGE,
                        id = msgId,
                        chatKey = bot.id,
                        previewText = bot.lastMessageText,
                        helperName = bot.name,
                    )
                }
            }
        }

        val windowIds = state.messages.mapTo(HashSet()) { it.id }.apply { remove("") }
        val openAskMessageIds = assistantMessages
            .filter { it.approval?.isPending == true || it.isQuestion }
            .mapTo(HashSet()) { it.id }

        for (task in state.tasks) {
            if (!task.needsYou) continue
            val chatKey = task.botId?.takeIf { it.isNotBlank() } ?: MAIN_CHAT
            val id = taskAskId(task)
            helperSeen.getOrPut(chatKey) { LinkedHashSet() } += id
            if (helpersFirstRun || taskCoveredElsewhere(task, windowIds, openAskMessageIds, state.bots)) continue
            val known = knownChatIds(seen.chatMessageIds, seen.messageIds, chatKey)
            if (id !in known && emitted.add(keyOf(chatKey, id))) {
                newItems += PendingNotification(
                    kind = NotificationKind.QUESTION,
                    id = id,
                    chatKey = chatKey,
                    previewText = task.question.ifBlank { task.title },
                    helperName = if (chatKey != MAIN_CHAT) taskHelperName(task, state.bots) else "",
                )
            }
        }

        val withdraw = ArrayList<PostedItem>()
        val keptPosted = LinkedHashMap<String, PostedItem>()
        for (posted in seen.postedItems) {
            if (isStillOpen(posted, state, currentOpenIds)) {
                keptPosted[postedKey(posted)] = posted
            } else {
                withdraw += posted
            }
        }
        for (item in newItems) {
            if (item.kind == NotificationKind.APPROVAL || item.kind == NotificationKind.QUESTION) {
                val posted = PostedItem(item.kind, item.id, item.chatKey)
                keptPosted[postedKey(posted)] = posted
            }
        }

        val next = snapshot(seen, mainEntries, helperSeen).copy(
            helpersInitialized = true,
            postedItems = keptPosted.values.toList().takeLast(MAX_REMEMBERED),
        )
        return NotificationDecision(newItems, next, withdraw)
    }

    private fun baselineHelperAndTasks(state: AppState): Map<String, LinkedHashSet<String>> {
        val seen = LinkedHashMap<String, LinkedHashSet<String>>()
        for (bot in state.bots) {
            if (bot.id.isBlank()) continue
            val ids = seen.getOrPut(bot.id) { LinkedHashSet() }
            // A reply that is already known can still turn into a question, and an answered question is no new reply.
            if (bot.latestReplyAt.isNotBlank()) ids += botReplyId(bot)
            if (bot.needsYou) ids += botAskId(bot)
        }
        for (task in state.tasks) {
            if (!task.needsYou) continue
            val chatKey = task.botId?.takeIf { it.isNotBlank() } ?: MAIN_CHAT
            seen.getOrPut(chatKey) { LinkedHashSet() } += taskAskId(task)
        }
        return seen
    }

    /** A bot's item is tied to its newest non-quiet assistant message (bots.ts latestReply), never its wording. */
    private fun botReplyId(bot: Bot): String = "bot:${bot.id}:${bot.latestReplyAt}"

    private fun botAskId(bot: Bot): String = "ask:${bot.id}:${bot.latestReplyAt.ifBlank { bot.question.hashCode().toString() }}"

    private fun taskAskId(task: NodTask): String =
        task.questionMessageId?.takeIf { it.isNotBlank() }
            ?: "$TASK_ASK${task.id}:${task.question.hashCode()}"

    private fun isPlainHelperReply(bot: Bot): Boolean =
        bot.id.isNotBlank() && !bot.needsYou && bot.latestReplyAt.isNotBlank() &&
            !bot.lastMessageMine && bot.lastMessageText.isNotBlank()

    /** tasks.ts questionMessageId points into a chat. If that chat's message is in `messages`, `messages` raised it. */
    private fun taskCoveredElsewhere(
        task: NodTask,
        windowIds: Set<String>,
        openAskMessageIds: Set<String>,
        bots: List<Bot>,
    ): Boolean {
        if (!task.questionMessageId.isNullOrBlank() && task.questionMessageId in windowIds) return true
        if (!task.messageId.isNullOrBlank() && task.messageId in openAskMessageIds) return true
        val bot = task.botId?.let { botId -> bots.firstOrNull { it.id == botId && it.needsYou } } ?: return false
        return task.questionMessageId.isNullOrBlank() || bot.question.isBlank() || sameQuestion(bot.question, task.question)
    }

    private fun sameQuestion(a: String, b: String): Boolean =
        a == b || (b.isNotBlank() && a == b.take(399) + "…") || (a.isNotBlank() && b == a.take(399) + "…")

    private fun taskHelperName(task: NodTask, bots: List<Bot>): String =
        bots.firstOrNull { it.id == task.botId }?.name ?: task.delegatedTo.orEmpty()

    private fun hasAnswerContent(message: ChatMessage): Boolean =
        message.text.isNotBlank() || message.attachments.isNotEmpty() || message.presentation != null

    private fun currentOpenIds(state: AppState): Set<String> {
        val result = HashSet<String>()
        for (message in state.messages) {
            message.approval?.takeIf { it.isPending }?.id?.let { result += it }
            if (message.isAssistant && message.isQuestion) result += message.id
        }
        for (bot in state.bots) {
            if (bot.needsYou && bot.id.isNotBlank()) result += botAskId(bot)
        }
        for (task in state.tasks) {
            if (task.needsYou) result += taskAskId(task)
        }
        return result
    }

    /**
     * Withdraw only what the answer proves closed. An item missing from main `messages` while
     * `hasEarlierMessages` is true may simply have scrolled past the newest 150 and must stay.
     */
    private fun isStillOpen(posted: PostedItem, state: AppState, currentOpenIds: Set<String>): Boolean {
        if (posted.id in currentOpenIds) return true
        val seenInWindow = state.messages.any { message ->
            when (posted.kind) {
                NotificationKind.APPROVAL -> message.approval?.id == posted.id
                else -> message.id == posted.id
            }
        }
        if (seenInWindow) return false
        if (posted.chatKey != MAIN_CHAT || posted.id.startsWith(TASK_ASK)) return false
        return state.hasEarlierMessages
    }

    private fun keyOf(chatKey: String, id: String): String = "$chatKey\u0000$id"

    private fun postedKey(posted: PostedItem): String = "${posted.kind}:${posted.chatKey}\u0000${posted.id}"

    private data class SeenEntry(val chatKey: String, val messageId: String, val approvalId: String?)

    private fun chatKeyFor(botId: String?): String =
        botId?.takeIf { it.isNotBlank() } ?: MAIN_CHAT

    private fun knownChatIds(perChat: Map<String, List<String>>, flat: List<String>, chatKey: String): HashSet<String> {
        val result = HashSet<String>()
        // Older seen files only had the flat list. Treat it as the main chat history.
        if (perChat.isEmpty() && chatKey == MAIN_CHAT) result += flat
        perChat[chatKey]?.let { result += it }
        return result
    }

    /** What to remember when Android showed nothing: approvals and questions stay unseen, so a later check shows them. */
    fun stillToShow(decision: NotificationDecision): SeenState {
        val open = decision.items.filter { it.kind != NotificationKind.MESSAGE }
        if (open.isEmpty()) return decision.next
        val next = decision.next
        val ids = open.mapTo(HashSet()) { it.id }
        val held = open.filter { it.kind == NotificationKind.QUESTION }.groupBy({ it.chatKey }, { HELD + it.id })
        val keys = open.mapTo(HashSet()) { it.kind to it.id }
        return next.copy(
            messageIds = next.messageIds - ids,
            approvalIds = next.approvalIds - ids,
            chatMessageIds = next.chatMessageIds.mapValues { (chat, seen) -> seen - ids + held[chat].orEmpty() },
            chatApprovalIds = next.chatApprovalIds.mapValues { (_, seen) -> seen - ids },
            postedItems = next.postedItems.filterNot { (it.kind to it.id) in keys },
        )
    }

    private fun snapshot(
        seen: SeenState,
        current: List<SeenEntry>,
        helperSeen: Map<String, Set<String>>,
    ): SeenState {
        val messagesByChat = LinkedHashMap<String, LinkedHashSet<String>>()
        val approvalsByChat = LinkedHashMap<String, LinkedHashSet<String>>()
        for ((chat, ids) in seen.chatMessageIds) {
            // Whatever is still open and hidden is marked anew by [stillToShow].
            messagesByChat[chat] = ids.filterNotTo(LinkedHashSet()) { it.startsWith(HELD) }
        }
        for ((chat, ids) in seen.chatApprovalIds) {
            approvalsByChat[chat] = LinkedHashSet(ids)
        }
        if (messagesByChat.isEmpty() && seen.messageIds.isNotEmpty()) {
            messagesByChat[MAIN_CHAT] = LinkedHashSet(seen.messageIds)
        }
        if (approvalsByChat.isEmpty() && seen.approvalIds.isNotEmpty()) {
            approvalsByChat[MAIN_CHAT] = LinkedHashSet(seen.approvalIds)
        }
        val allMessageIds = LinkedHashSet(seen.messageIds)
        val allApprovalIds = LinkedHashSet(seen.approvalIds)
        for (entry in current) {
            if (entry.messageId.isNotBlank()) {
                messagesByChat.getOrPut(entry.chatKey) { LinkedHashSet() } += entry.messageId
                allMessageIds += entry.messageId
            }
            if (!entry.approvalId.isNullOrBlank()) {
                approvalsByChat.getOrPut(entry.chatKey) { LinkedHashSet() } += entry.approvalId
                allApprovalIds += entry.approvalId
            }
        }
        for ((chat, ids) in helperSeen) {
            val target = messagesByChat.getOrPut(chat) { LinkedHashSet() }
            for (id in ids) if (id.isNotBlank()) target += id
        }
        val trimmedMessages = messagesByChat.mapValues { (_, ids) -> ids.toList().takeLast(MAX_REMEMBERED) }
        val trimmedApprovals = approvalsByChat.mapValues { (_, ids) -> ids.toList().takeLast(MAX_REMEMBERED) }
        return SeenState(
            initialized = true,
            messageIds = allMessageIds.toList().takeLast(MAX_REMEMBERED),
            approvalIds = allApprovalIds.toList().takeLast(MAX_REMEMBERED),
            chatMessageIds = trimmedMessages,
            chatApprovalIds = trimmedApprovals,
            helpersInitialized = seen.helpersInitialized,
            postedItems = seen.postedItems,
        )
    }
}

object SeenCodec {
    fun encode(seen: SeenState): String {
        val posted = JSONArray()
        for (item in seen.postedItems) {
            posted.put(
                JSONObject()
                    .put("kind", item.kind.name)
                    .put("id", item.id)
                    .put("chatKey", item.chatKey),
            )
        }
        return JSONObject()
            .put("initialized", seen.initialized)
            .put("messageIds", JSONArray(seen.messageIds))
            .put("approvalIds", JSONArray(seen.approvalIds))
            .put("chatMessageIds", encodeMap(seen.chatMessageIds))
            .put("chatApprovalIds", encodeMap(seen.chatApprovalIds))
            .put("helpersInitialized", seen.helpersInitialized)
            .put("postedItems", posted)
            .toString()
    }

    fun decode(text: String): SeenState? = try {
        val json = JSONObject(text)
        SeenState(
            initialized = json.optBoolean("initialized", false),
            messageIds = stringList(json.optJSONArray("messageIds")),
            approvalIds = stringList(json.optJSONArray("approvalIds")),
            chatMessageIds = decodeMap(json.optJSONObject("chatMessageIds")),
            chatApprovalIds = decodeMap(json.optJSONObject("chatApprovalIds")),
            helpersInitialized = json.optBoolean("helpersInitialized", false),
            postedItems = postedList(json.optJSONArray("postedItems")),
        )
    } catch (_: Exception) {
        null
    }

    private fun postedList(array: JSONArray?): List<PostedItem> {
        if (array == null) return emptyList()
        val result = LinkedHashMap<String, PostedItem>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val kind = NotificationKind.entries.firstOrNull { it.name == obj.optString("kind") } ?: continue
            val id = obj.optString("id", "")
            val chatKey = obj.optString("chatKey", "")
            if (id.isBlank() || chatKey.isBlank()) continue
            val item = PostedItem(kind, id, chatKey)
            result["${kind}:${chatKey}\u0000${id}"] = item
        }
        return result.values.toList()
    }

    private fun encodeMap(map: Map<String, List<String>>): JSONObject {
        val obj = JSONObject()
        for ((key, value) in map) obj.put(key, JSONArray(value))
        return obj
    }

    private fun decodeMap(obj: JSONObject?): Map<String, List<String>> {
        if (obj == null) return emptyMap()
        val result = LinkedHashMap<String, List<String>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = stringList(obj.optJSONArray(key))
        }
        return result
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i, "")
            if (value.isNotBlank()) result += value
        }
        return result
    }
}
