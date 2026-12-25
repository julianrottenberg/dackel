package nod.client.model

import nod.client.logic.ClipboardText
import org.json.JSONArray
import org.json.JSONObject

data class ApprovalField(val label: String, val value: String)

/** What Nod's action check answered: a refusal or an error with its HTTP status and code. */
data class TrustCheck(
    val rejection: String = "",
    val errorClass: String = "",
    val status: Int? = null,
    val code: String = "",
)

data class Approval(
    val id: String,
    val state: String,
    val title: String,
    val decline: String?,
    val app: String,
    val slug: String,
    val fields: List<ApprovalField>,
    val body: String,
    val bodyCut: Boolean,
    /** Why the approved action did not run, in Nod's words. */
    val failure: String? = null,
    /** Why Nod asks instead of acting on its own. */
    val reason: String? = null,
    val trustCheck: TrustCheck? = null,
) {
    val isPending: Boolean get() = state == "pending"
}

data class AnswerChoice(
    val id: String,
    val label: String,
    val description: String,
)

data class AnswerChoices(
    val options: List<AnswerChoice>,
    val multiple: Boolean,
)

data class Artifact(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val url: String,
    val title: String = "",
    val type: String = "",
    val groupId: String = "",
    val version: Int = 0,
    val createdAt: String = "",
    /** Set by Nod on some attachments, such as `browser_screenshot`. */
    val source: String = "",
)

data class ArtifactVersion(
    val version: Int,
    val createdAt: String,
    val artifact: Artifact,
)

data class ArtifactMetadata(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val url: String,
    val title: String = "",
    val type: String = "",
    val groupId: String = "",
    val version: Int = 0,
    val createdAt: String = "",
)

data class MessageReaction(val emoji: String, val actor: String = "user")

data class ChatMessage(
    val id: String,
    val role: String,
    val text: String,
    val createdAt: String,
    val turnId: String?,
    val botId: String?,
    val approval: Approval?,
    val answerChoicesPending: Boolean,
    val interactionOpen: Boolean,
    val displayText: String? = null,
    val cardChoice: Boolean = false,
    val answerChoices: AnswerChoices? = null,
    val replyToMessageId: String? = null,
    val replyQuote: String? = null,
    val attachments: List<Artifact> = emptyList(),
    val reactions: List<MessageReaction> = emptyList(),
    val snippet: String? = null,
    val interactionId: String? = null,
    val isPassCard: Boolean = false,
    val passed: Boolean = false,
    /** The live stream this message replaces once it is stored. */
    val streamId: String? = null,
    val presentation: Presentation? = null,
    /** open, selected, fulfilled, superseded, expired or cancelled. */
    val interactionStatus: String? = null,
    /** The choices the owner picked, when the question is answered. */
    val answeredChoiceIds: List<String> = emptyList(),
    val answeredText: String? = null,
    /** Nod offers to run the turn behind this message again. */
    val retryable: Boolean = false,
    /** The owner's side of an answered card. The card shows the answer, so the list skips this. */
    val cardAnswer: Boolean = false,
    /** What the owner said in a voice message. */
    val audioCaption: String? = null,
    /** The helper whose words Nod's chat shows here. The name stays when the helper is gone. */
    val speakerBotId: String? = null,
    val speakerName: String? = null,
) {
    val isAssistant: Boolean get() = role == "assistant"
    val shownText: String get() = audioCaption ?: displayText ?: text
    val isQuestion: Boolean get() = answerChoicesPending || interactionOpen

    /** A card the server still lets this client dismiss. */
    val canDismiss: Boolean get() = isAssistant && isQuestion

    val isUnsentDraft: Boolean get() = (presentation?.body as? PresentationBody.Draft)?.isWaiting == true

    /** Nod reads a reaction as a reply, so there is none where a yes would set something off (ACT-8, ACT-13). */
    val takesReaction: Boolean get() = isAssistant && !isUnsentDraft && !isQuestion && approval?.isPending != true

    /** A "pass to helper" card that has not been handed over yet. */
    val canPassNow: Boolean get() = isPassCard && !passed
}

data class Bot(
    val id: String,
    val name: String,
    val job: String,
    val status: String,
    val question: String,
    val lastMessageText: String,
    val lastMessageAt: String,
    val avatar: String = "",
    val lastMessageMine: Boolean = false,
    val latestReplyAt: String = "",
    /** What the owner told this helper, beyond its job. */
    val instructions: String = "",
    val model: ModelSelection? = null,
) {
    val needsYou: Boolean get() = status == "needs_you"
}

data class Turn(
    val id: String,
    val status: String,
    val source: String = "",
    val createdAt: String = "",
    val finishedAt: String? = null,
    val error: String? = null,
    val botId: String? = null,
    val handoffMessageId: String? = null,
) {
    val isActive: Boolean get() = status == "queued" || status == "running"
    val isWaiting: Boolean get() = status == "waiting"
}

data class ModelIssue(val reason: String)

data class ModelAlternative(val selection: ModelSelection, val label: String)

data class AppState(
    val threadId: String,
    val messages: List<ChatMessage>,
    val bots: List<Bot>,
    val llmReady: Boolean,
    val turns: List<Turn> = emptyList(),
    val hasEarlierMessages: Boolean = false,
    /** Set by the server while the last turn failed because the context ran out. */
    val chatRecoveryTurnId: String? = null,
    val activity: List<Activity> = emptyList(),
    val conversationResetEnabled: Boolean = true,
    val tasks: List<NodTask> = emptyList(),
    /** Another model Nod has set up and offers when the current one failed. */
    val modelAlternative: ModelAlternative? = null,
    /** A connection problem the server sees with the current model. */
    val modelIssue: ModelIssue? = null,
    /** When Nod's own chat was last cleared. Blank for never. */
    val chatClearedAt: String = "",
) {
    val pendingApprovals: List<Pair<ChatMessage, Approval>>
        get() = messages.mapNotNull { message ->
            message.approval?.takeIf { it.isPending }?.let { message to it }
        }

    val activeTurns: List<Turn>
        get() = turns.filter { it.isActive }

    val isThinking: Boolean
        get() = turns.any { it.isActive }

    fun activeTurnsFor(botId: String?): List<Turn> =
        turns.filter { it.isActive && it.botId == botId }

    fun isThinkingFor(botId: String?): Boolean = activeTurnsFor(botId).isNotEmpty()
}

data class MessagePage(val messages: List<ChatMessage>, val hasMore: Boolean)

/** The browser Nod ran most recently, from GET /api/browser's `currentBrowser`. */
data class BrowserState(
    val active: Boolean,
    val browserId: String,
    val title: String,
    val status: String,
    val lastActivityAt: String,
)

/** What GET /api/desktop/status reports about the running side of the server. */
data class DesktopStatus(
    val running: Int,
    val nextTitle: String,
    val channels: List<String>,
)

/** The public server configuration, GET /api/configuration plus the desktop status. */
data class ServerInfo(
    val provider: String,
    val model: String,
    val llmReady: Boolean,
    val integrationsReady: Boolean,
    val conversationResetEnabled: Boolean,
    /** Null when the server does not expose /api/desktop/status. */
    val desktop: DesktopStatus?,
)

object ModelParser {
    fun parseState(json: JSONObject): AppState {
        val configuration = json.optJSONObject("configuration")
        val alternative = configuration?.optJSONObject("modelAlternative")?.let { choice ->
            AgentParser.selection(choice)?.let { ModelAlternative(it, optText(choice, "label")) }
        }
        val issue = configuration?.optJSONObject("modelIssue")?.let { problem ->
            optNullable(problem, "reason")?.let(::ModelIssue)
        }
        return AppState(
            threadId = optText(json, "threadId"),
            messages = parseMessages(json.optJSONArray("messages")),
            bots = parseBots(json.optJSONArray("bots")),
            llmReady = configuration?.optBoolean("llmReady", false) ?: false,
            turns = parseTurns(json.optJSONArray("turns")),
            hasEarlierMessages = json.optBoolean("hasEarlierMessages", false),
            chatRecoveryTurnId = json.optJSONObject("chatRecovery")?.let { optNullable(it, "turnId") },
            activity = WorkParser.parseActivities(json.optJSONArray("activity")),
            conversationResetEnabled = configuration?.optBoolean("conversationResetEnabled", false) ?: false,
            tasks = WorkParser.parseTasks(json.optJSONArray("tasks")),
            modelAlternative = alternative,
            modelIssue = issue,
            chatClearedAt = optText(json, "chatClearedAt"),
        )
    }

    fun parseConfiguration(json: JSONObject, desktop: DesktopStatus? = null): ServerInfo = ServerInfo(
        provider = optText(json, "provider"),
        model = optText(json, "model"),
        llmReady = json.optBoolean("llmReady", false),
        integrationsReady = json.optBoolean("integrationsReady", false),
        conversationResetEnabled = json.optBoolean("conversationResetEnabled", false),
        desktop = desktop,
    )

    fun parseDesktopStatus(json: JSONObject): DesktopStatus {
        val next = json.optJSONObject("next")
        return DesktopStatus(
            running = json.optJSONArray("running")?.length() ?: 0,
            nextTitle = next?.let { optText(it, "title") } ?: "",
            channels = parseStrings(json.optJSONArray("channels")),
        )
    }

    private fun parseStrings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i, "")
            if (value.isNotBlank()) result += value
        }
        return result
    }

    fun parsePage(json: JSONObject): MessagePage = MessagePage(
        messages = parseMessages(json.optJSONArray("messages")),
        hasMore = json.optBoolean("hasMore", false),
    )

    /** `{"currentBrowser": {browserId, title, status, lastActivityAt} | null}`. */
    fun parseBrowserState(json: JSONObject): BrowserState {
        val current = json.optJSONObject("currentBrowser")
            ?: return BrowserState(active = false, browserId = "", title = "", status = "", lastActivityAt = "")
        return BrowserState(
            active = true,
            browserId = optText(current, "browserId"),
            title = optText(current, "title"),
            status = optText(current, "status"),
            lastActivityAt = optText(current, "lastActivityAt"),
        )
    }

    fun parseMessages(array: JSONArray?): List<ChatMessage> {
        if (array == null) return emptyList()
        val result = ArrayList<ChatMessage>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result += parseMessage(item)
        }
        return result
    }

    fun parseMessage(json: JSONObject): ChatMessage {
        val interaction = json.optJSONObject("interaction")
        val choiceAnswer = json.optJSONObject("choiceAnswer")
        val role = optText(json, "role")
        // The web hides it too where Nod only goes on after its own message.
        val replyTo = json.optJSONObject("replyTo")?.takeUnless { role == "assistant" && optText(it, "role") == "assistant" }
        return ChatMessage(
            id = optText(json, "id"),
            role = role,
            text = optText(json, "text", optText(json, "displayText")),
            createdAt = optText(json, "createdAt"),
            turnId = optNullable(json, "turnId"),
            botId = optNullable(json, "botId"),
            approval = json.optJSONObject("approval")?.let(::parseApproval),
            answerChoicesPending = json.optBoolean("answerChoicesPending", false),
            interactionOpen = interaction?.optString("status") == "open",
            displayText = optNullable(json, "displayText"),
            cardChoice = json.optBoolean("cardChoice", false),
            answerChoices = json.optJSONObject("answerChoices")?.let(::parseAnswerChoices),
            replyToMessageId = optNullable(json, "replyToMessageId") ?: replyTo?.let { optNullable(it, "id") },
            replyQuote = optNullable(json, "replyQuote") ?: replyTo?.let { optNullable(it, "text") },
            attachments = parseArtifacts(json.optJSONArray("attachments")),
            reactions = parseReactions(json),
            snippet = optNullable(json, "snippet"),
            interactionId = interaction?.let { optNullable(it, "id") },
            isPassCard = json.optJSONObject("presentation")?.optString("type") == "pass",
            passed = json.optBoolean("passed", false),
            streamId = optNullable(json, "streamId"),
            presentation = json.optJSONObject("presentation")?.let(PresentationParser::parse),
            interactionStatus = interaction?.let { optNullable(it, "status") },
            answeredChoiceIds = parseStrings(
                choiceAnswer?.optJSONArray("choiceIds") ?: interaction?.optJSONArray("selectedOptionIds"),
            ),
            answeredText = choiceAnswer?.let { optNullable(it, "text") },
            retryable = json.optBoolean("retryable", false),
            cardAnswer = json.optBoolean("cardAnswer", false),
            audioCaption = optNullable(json, "audioCaption"),
            speakerBotId = optNullable(json, "speakerBotId"),
            speakerName = optNullable(json, "speakerName"),
        )
    }

    fun parseReactions(json: JSONObject): List<MessageReaction> {
        val result = ArrayList<MessageReaction>()
        val array = json.optJSONArray("reactions")
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val emoji = optText(item, "reaction").trim()
                if (emoji.isEmpty()) continue
                val actor = optText(item, "actor", "user").trim().ifEmpty { "user" }
                if (result.none { it.actor == actor && it.emoji == emoji }) {
                    result += MessageReaction(emoji = emoji, actor = actor)
                }
            }
        }
        if (result.isEmpty()) {
            optNullable(json, "reaction")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                result += MessageReaction(emoji = it, actor = "user")
            }
            optNullable(json, "assistantReaction")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                result += MessageReaction(emoji = it, actor = "assistant")
            }
        }
        return result
    }

    fun parseArtifacts(array: JSONArray?): List<Artifact> {
        if (array == null) return emptyList()
        val result = ArrayList<Artifact>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            parseArtifact(item)?.let { result += it }
        }
        return result
    }

    fun parseArtifact(json: JSONObject): Artifact? {
        val id = optText(json, "id").trim()
        if (id.isEmpty()) return null
        val mime = optText(json, "mimeType").trim()
        val version = json.optJSONObject("version")
        return Artifact(
            id = id,
            // Hidden characters can make "report.pdf" out of a name that ends in something else.
            name = ClipboardText.stripInvisible(optText(json, "name")),
            mimeType = mime.ifEmpty { "application/octet-stream" },
            size = if (json.isNull("size")) 0L else json.optLong("size", 0L).coerceAtLeast(0L),
            url = optText(json, "url"),
            title = version?.let { optText(it, "title") } ?: optText(json, "title"),
            type = version?.let { optText(it, "type") } ?: optText(json, "type"),
            groupId = version?.let { optText(it, "id") } ?: optText(json, "groupId"),
            version = version?.optInt("version", 0) ?: json.optInt("version", 0),
            createdAt = optText(json, "createdAt"),
            source = optText(json, "source"),
        )
    }

    /** Parses the `artifacts` array of `GET /api/artifacts`, whose entries carry group fields. */
    fun parseArtifactEntries(array: JSONArray?): List<Artifact> {
        if (array == null) return emptyList()
        val result = ArrayList<Artifact>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val artifact = parseArtifact(item.optJSONObject("artifact") ?: item) ?: continue
            val versionInfo = (item.optJSONObject("artifact") ?: item).optJSONObject("version")
                ?: item.optJSONObject("version")
            val entryVersion = if (item.has("version") && item.opt("version") is Number) {
                item.optInt("version")
            } else {
                versionInfo?.optInt("version", artifact.version) ?: artifact.version
            }
            val title = optText(item, "title").ifBlank {
                versionInfo?.let { optText(it, "title") } ?: artifact.title
            }
            val type = optText(item, "type").ifBlank {
                versionInfo?.let { optText(it, "type") } ?: artifact.type
            }
            val groupId = optText(item, "id").ifBlank {
                versionInfo?.let { optText(it, "id") } ?: artifact.groupId
            }
            val createdAt = optText(item, "createdAt").ifBlank { artifact.createdAt }
            result += artifact.copy(
                title = title,
                type = type,
                groupId = groupId,
                version = entryVersion,
                createdAt = createdAt,
            )
        }
        return result
    }

    /** Parses the `versions` array of `GET /api/artifacts/:id/versions`. */
    fun parseArtifactVersions(array: JSONArray?): List<ArtifactVersion> {
        if (array == null) return emptyList()
        val result = ArrayList<ArtifactVersion>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val artifact = parseArtifact(item.optJSONObject("artifact") ?: item) ?: continue
            val version = item.optInt("version", artifact.version)
            val createdAt = optText(item, "createdAt").ifBlank { artifact.createdAt }
            result += ArtifactVersion(
                version = version,
                createdAt = createdAt,
                artifact = artifact.copy(version = version, createdAt = createdAt),
            )
        }
        return result
    }

    fun parseArtifactVersionItems(array: JSONArray?): List<Artifact> =
        parseArtifactVersions(array).map { it.artifact }

    fun parseArtifactMetadata(json: JSONObject): ArtifactMetadata? {
        val artifact = parseArtifact(json) ?: return null
        return ArtifactMetadata(
            id = artifact.id,
            name = artifact.name,
            mimeType = artifact.mimeType,
            size = artifact.size,
            url = artifact.url,
            title = artifact.title,
            type = artifact.type,
            groupId = artifact.groupId,
            version = artifact.version,
            createdAt = artifact.createdAt,
        )
    }

    fun parseAnswerChoices(json: JSONObject): AnswerChoices? {
        val array = json.optJSONArray("options") ?: return null
        val options = ArrayList<AnswerChoice>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = optText(item, "id")
            val label = optText(item, "label")
            if (id.isBlank() || label.isBlank()) continue
            options += AnswerChoice(
                id = id,
                label = label,
                description = optText(item, "description"),
            )
        }
        if (options.isEmpty()) return null
        return AnswerChoices(
            options = options,
            multiple = json.optBoolean("multiple", false),
        )
    }

    fun parseApproval(json: JSONObject): Approval {
        val fields = ArrayList<ApprovalField>()
        json.optJSONArray("fields")?.let { array ->
            for (i in 0 until array.length()) {
                val field = array.optJSONObject(i) ?: continue
                fields += ApprovalField(
                    label = optText(field, "label"),
                    value = optText(field, "value"),
                )
            }
        }
        return Approval(
            id = optText(json, "id"),
            state = optText(json, "state", "pending"),
            title = optText(json, "title"),
            decline = optNullable(json, "decline"),
            app = optText(json, "app"),
            slug = optText(json, "slug"),
            fields = fields,
            body = optText(json, "body"),
            bodyCut = json.optBoolean("bodyCut", false),
            failure = optNullable(json, "failure"),
            reason = optNullable(json, "reason"),
            trustCheck = json.optJSONObject("trustCheck")?.let(::parseTrustCheck),
        )
    }

    fun parseTrustCheck(json: JSONObject): TrustCheck = TrustCheck(
        rejection = optText(json, "rejection"),
        errorClass = optText(json, "errorClass"),
        status = if (json.has("status") && !json.isNull("status")) json.optInt("status") else null,
        code = optText(json, "code"),
    )

    fun parseBots(array: JSONArray?): List<Bot> {
        if (array == null) return emptyList()
        val result = ArrayList<Bot>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val last = item.optJSONObject("lastMessage")
            result += Bot(
                id = optText(item, "id"),
                name = optText(item, "name", "Helper"),
                job = optText(item, "job"),
                status = optText(item, "status", "idle"),
                question = optText(item, "question"),
                lastMessageText = last?.let { optText(it, "text") } ?: "",
                lastMessageAt = last?.let { optText(it, "at") } ?: "",
                avatar = optText(item, "avatar"),
                lastMessageMine = last?.let { optText(it, "from") } == "owner",
                latestReplyAt = item.optJSONObject("latestReply")?.let { optText(it, "at") } ?: "",
                instructions = optText(item, "instructions"),
                model = item.optJSONObject("model")?.let(AgentParser::selection),
            )
        }
        return result
    }

    fun parseTurns(array: JSONArray?): List<Turn> {
        if (array == null) return emptyList()
        val result = ArrayList<Turn>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result += parseTurn(item)
        }
        return result
    }

    fun parseTurn(json: JSONObject): Turn = Turn(
        id = optText(json, "id"),
        status = optText(json, "status"),
        source = optText(json, "source"),
        createdAt = optText(json, "createdAt"),
        finishedAt = optNullable(json, "finishedAt"),
        error = optNullable(json, "error"),
        botId = optNullable(json, "botId"),
        handoffMessageId = optNullable(json, "handoffMessageId"),
    )

    private fun optText(json: JSONObject, key: String, fallback: String = ""): String =
        if (json.isNull(key)) fallback else json.optString(key, fallback)

    private fun optNullable(json: JSONObject, key: String): String? =
        if (json.isNull(key)) null else json.optString(key, "").takeIf { it.isNotEmpty() && it != "null" }
}
