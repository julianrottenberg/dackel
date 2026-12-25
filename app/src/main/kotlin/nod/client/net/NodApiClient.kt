package nod.client.net

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import nod.client.logic.ApprovalAnswer
import nod.client.logic.AttachmentLogic
import nod.client.logic.ChatLogic
import nod.client.logic.QuestionAnswer
import nod.client.logic.SafeJson
import nod.client.model.AgentParser
import nod.client.model.ModelWorkspace
import nod.client.model.AppState
import nod.client.model.Approval
import nod.client.model.Artifact
import nod.client.model.ChatMessage
import nod.client.model.MessagePage
import nod.client.model.ModelParser
import nod.client.model.ModelSelection
import nod.client.model.NodSchedule
import nod.client.model.ScheduleDraft
import nod.client.model.ScheduleIdea
import nod.client.model.ScheduleRun
import nod.client.model.NodTask
import nod.client.model.SpeechInfo
import nod.client.model.WorkParser
import org.json.JSONArray
import org.json.JSONObject

class ApiException(
    val status: Int,
    message: String,
    val code: String? = null,
    /** True when Nod wrote the message itself; the app words everything else in the owner's language. */
    val fromNod: Boolean = false,
    /** What Nod offers to choose from when a model key needs a workspace. */
    val workspaces: List<ModelWorkspace> = emptyList(),
) : Exception(message)

/** Parsed once, with the server's own JSON retained for the encrypted archive. */
data class RawState(val state: AppState, val json: JSONObject)
data class RawMessagePage(val page: MessagePage, val messages: JSONArray)

/** The code of an [ApiException] when the phone's proxy refused the way to Nod's address. */
const val WAY_REFUSED = "way-refused"

private fun unreachable(error: TransportException) =
    ApiException(0, error.message ?: "Can't reach your Nod server", code = WAY_REFUSED.takeIf { error.refused })

private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,128}$")

private val EMPTY_BODY: ByteArray = "{}".toByteArray(Charsets.UTF_8)

/**
 * The Nod API client used by the app. Routes are the ones in docs/app/nod-api.md; those of Nod's
 * own setup pages are in SetupApi.kt.
 * The bearer token and request bodies never appear in logs or exception messages.
 */
class NodApiClient(
    transport: HttpTransport,
    private val token: String,
) {
    /** For the two calls to the door itself, which bear its name already. */
    private val direct = transport
    private val transport = if (PhoneKey.isKey(token)) DoorTransport(transport) else transport

    private fun headers(withBody: Boolean, accept: String = "application/json"): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        result["Authorization"] = "Bearer $token"
        result["Accept"] = accept
        if (withBody) result["Content-Type"] = "application/json"
        return result
    }

    /** Whether this phone has its own key, so that there is a door to ask. */
    val paired: Boolean = PhoneKey.isKey(token)

    /** One of the door's own routes, not Nod's. Only for a paired phone. */
    internal fun askDoor(path: String): HttpResponse = try {
        check(paired)
        transport.execute(HttpRequest("GET", path, headers(withBody = false)))
    } catch (error: TransportException) {
        throw ApiException(0, error.message ?: "Can't reach your Nod server")
    }

    fun health() {
        val json = requestJson("GET", "/api/health")
        if (!json.optBoolean("ok", false)) throw ApiException(500, "Nod health check failed")
    }

    /**
     * Shows the door Nod's token this once and gets a key of this phone's own (GATE-13). Null when
     * there is no door, or it gives none.
     */
    fun pair(name: String): String? {
        if (PhoneKey.isKey(token)) throw ApiException(400, "Already paired")
        val body = bytes(JSONObject().put("name", name))
        val response = try {
            direct.execute(HttpRequest("POST", PhoneKey.DOOR + "/pair", headers(withBody = true), body))
        } catch (error: TransportException) {
            throw unreachable(error)
        }
        if (response.status != 200) return null
        return runCatching { SafeJson.obj(response.body).optString("key") }.getOrNull()?.takeIf(PhoneKey::isKey)
    }

    /** Tells the door to forget a key this phone no longer uses. True when the door did. */
    fun giveBack(key: String): Boolean {
        val headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json")
        return direct.execute(HttpRequest("POST", PhoneKey.DOOR + "/unpair", headers)).status in 200..299
    }

    fun state(): AppState = stateWithRaw().state

    fun stateWithRaw(): RawState {
        val json = requestJson("GET", "/api/state")
        return RawState(ModelParser.parseState(json), json)
    }

    fun messages(
        botId: String? = null,
        before: String? = null,
        beforeId: String? = null,
        threadId: String? = null,
    ): MessagePage = messagesWithRaw(botId, before, beforeId, threadId).page

    fun messagesWithRaw(
        botId: String? = null,
        before: String? = null,
        beforeId: String? = null,
        threadId: String? = null,
    ): RawMessagePage {
        val query = ArrayList<String>()
        if (before != null) query += "before=" + encode(before)
        if (beforeId != null) query += "beforeId=" + encode(beforeId)
        val path = if (botId != null) {
            "/api/bots/" + encode(botId) + "/messages"
        } else {
            if (threadId != null) query += "threadId=" + encode(threadId)
            "/api/messages"
        }
        val full = if (query.isEmpty()) path else "$path?" + query.joinToString("&")
        val json = requestJson("GET", full)
        return RawMessagePage(ModelParser.parsePage(json), json.optJSONArray("messages") ?: JSONArray())
    }

    fun searchMessages(query: String, botId: String? = null): MessagePage {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return MessagePage(emptyList(), false)
        val params = ArrayList<String>()
        params += "q=" + encode(trimmed)
        if (!botId.isNullOrBlank()) params += "botId=" + encode(botId)
        return requestMessagePage("/api/messages/search?" + params.joinToString("&"))
    }

    fun messagesAround(messageId: String): MessagePage = messagesAround(messageId, botId = null)

    /** One message of a helper's chat. */
    fun messageAt(messageId: String, botId: String): ChatMessage? = requestMessagePage(
        "/api/messages/around/" + encode(idOf(messageId, "message")) + "?limit=1&botId=" + encode(botId),
    ).messages.firstOrNull { it.id == messageId }

    fun messagesAround(messageId: String, botId: String?): MessagePage {
        val id = messageId.trim()
        if (id.isEmpty()) throw ApiException(400, "Message id missing")
        val query = if (botId.isNullOrBlank()) "" else "?botId=" + encode(botId)
        val page = requestMessagePage("/api/messages/around/" + encode(id) + query)
        return page.copy(
            messages = page.messages.sortedWith(
                compareBy<ChatMessage>({ it.createdAt }, { it.id }),
            ),
        )
    }

    fun downloadArtifact(
        artifact: Artifact,
        maxBytes: Long,
        onBytes: (ByteArray, Int) -> Unit,
    ) {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        val id = artifact.id.trim()
        if (!Regex("^[A-Za-z0-9_-]{1,128}$").matches(id)) {
            throw ApiException(400, "Invalid attachment")
        }
        val declared = artifact.size
        if (declared <= 0 || declared > maxBytes) {
            throw ApiException(413, "Attachment is too large")
        }
        val path = "/api/artifacts/$id"
        val request = HttpRequest("GET", path, headers(withBody = false, accept = "*/*"))
        var received = 0L
        val result = try {
            transport.download(
                request,
                onHeaders = { status, responseHeaders ->
                    if (status in 200..299) {
                        val length = responseHeaders["content-length"]?.toLongOrNull()
                        if (length != null && (length < 0 || length > maxBytes)) {
                            throw ApiException(413, "Attachment is too large")
                        }
                    }
                },
                onBytes = { buffer, count ->
                    if (count > 0) {
                        received += count
                        if (received > maxBytes) throw ApiException(413, "Attachment is too large")
                        onBytes(buffer, count)
                    }
                },
            )
        } catch (error: TransportException) {
            throw unreachable(error)
        }
        if (result.status !in 200..299) throw parseError(result.status, result.errorBody)
        if (received <= 0L) throw ApiException(500, "Nod sent an empty file")
    }

    fun listArtifacts(query: String? = null, type: String? = null, sort: String? = null): List<Artifact> {
        val params = ArrayList<String>()
        if (!query.isNullOrBlank()) params += "q=" + encode(query.trim().take(200))
        if (!type.isNullOrBlank()) params += "type=" + encode(type)
        if (!sort.isNullOrBlank()) params += "sort=" + encode(sort)
        val result = ArrayList<Artifact>()
        var cursor: String? = null
        val seen = HashSet<String>()
        for (page in 0 until MAX_ARTIFACT_PAGES) {
            val pageParams = if (cursor == null) params else params + ("before=" + encode(cursor))
            val path = if (pageParams.isEmpty()) "/api/artifacts" else "/api/artifacts?" + pageParams.joinToString("&")
            val json = requestJson("GET", path)
            result += ModelParser.parseArtifactEntries(json.optJSONArray("artifacts"))
            val next = json.optString("next").trim()
            if (next.isEmpty() || !seen.add(next)) break
            cursor = next
        }
        return result
    }

    fun artifactVersions(id: String): List<Artifact> {
        val json = requestJson("GET", "/api/artifacts/${artifactPathId(id)}/versions")
        return ModelParser.parseArtifactVersionItems(json.optJSONArray("versions"))
    }

    fun artifactMetadata(id: String): JSONObject =
        requestJson("GET", "/api/artifacts/${artifactPathId(id)}/metadata")

    fun deleteArtifact(id: String): JSONObject =
        requestJson("DELETE", "/api/artifacts/${artifactPathId(id)}")

    private fun artifactPathId(id: String): String {
        val trimmed = id.trim()
        if (!Regex("^[A-Za-z0-9_-]{1,128}$").matches(trimmed)) {
            throw ApiException(400, "Invalid artifact")
        }
        return trimmed
    }

    private companion object {
        const val MAX_ARTIFACT_PAGES = 20
    }

    fun upload(file: File, name: String, mimeType: String): Artifact {
        require(file.isFile) { "File not found" }
        return upload(FileBody(file), name, mimeType)
    }

    fun upload(body: BodySource, name: String, mimeType: String): Artifact {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        val boundary = "nod-" + UUID.randomUUID().toString()
        val request = AttachmentLogic.uploadRequest(body, name, mimeType, token, boundary)
        val raw = executeForBody(request)
        val json = try {
            SafeJson.obj(raw)
        } catch (_: Exception) {
            throw ApiException(200, "Nod sent an answer this app could not read")
        }
        return ModelParser.parseArtifact(json)
            ?: throw ApiException(200, "Nod sent an answer this app could not read")
    }

    fun renewUploads(ids: List<String>): List<Artifact> {
        val unique = ids.filter { it.isNotBlank() }.distinct()
        if (unique.isEmpty()) return emptyList()
        val result = ArrayList<Artifact>()
        for (payload in AttachmentLogic.renewPayloads(unique)) {
            val raw = requestRaw("POST", "/api/uploads/renew", payload.toString().toByteArray(Charsets.UTF_8))
            val array = try {
                SafeJson.array(raw)
            } catch (_: Exception) {
                throw ApiException(200, "Nod sent an answer this app could not read")
            }
            result += ModelParser.parseArtifacts(array)
        }
        return result
    }

    fun sendMessage(body: JSONObject): JSONObject {
        return requestJson("POST", "/api/messages", body.toString().toByteArray(Charsets.UTF_8))
    }

    fun sendReaction(messageId: String, reaction: String?): JSONObject {
        val id = messageId.trim()
        if (id.isEmpty()) throw ApiException(400, "Message id missing")
        val body = JSONObject().put("reaction", reaction ?: JSONObject.NULL)
        return requestJson(
            "POST",
            "/api/messages/" + encode(id) + "/reaction",
            body.toString().toByteArray(Charsets.UTF_8),
        )
    }

    fun sendApprovalAnswer(
        answer: ApprovalAnswer,
        threadId: String? = null,
        botId: String? = null,
        seenMessageId: String? = null,
        clientMessageId: String = ChatLogic.newClientMessageId(),
        clearedAt: String? = null,
    ): JSONObject = sendMessage(
        ChatLogic.markClear(ChatLogic.approvalAnswerPayload(
            answer = answer,
            threadId = threadId,
            botId = botId,
            seenMessageId = seenMessageId,
            clientMessageId = clientMessageId,
        ), clearedAt)
    )

    fun sendApprovalAnswer(
        approval: Approval,
        approved: Boolean,
        messageId: String,
        threadId: String? = null,
        botId: String? = null,
        seenMessageId: String? = null,
        clientMessageId: String = ChatLogic.newClientMessageId(),
        clearedAt: String? = null,
    ): JSONObject = sendMessage(
        ChatLogic.markClear(ChatLogic.approvalAnswerPayload(
            approval = approval,
            approved = approved,
            messageId = messageId,
            threadId = threadId,
            botId = botId,
            seenMessageId = seenMessageId,
            clientMessageId = clientMessageId,
        ), clearedAt)
    )

    fun sendText(
        text: String,
        threadId: String? = null,
        botId: String? = null,
        seenMessageId: String? = null,
        clientMessageId: String = ChatLogic.newClientMessageId(),
        replyToMessageId: String? = null,
        displayText: String? = null,
        replyQuote: String? = null,
        questionAnswer: QuestionAnswer? = null,
        cardChoice: Boolean = false,
        attachmentIds: List<String> = emptyList(),
        clearedAt: String? = null,
    ): JSONObject = sendMessage(
        ChatLogic.markClear(ChatLogic.textPayload(
            text = text,
            threadId = threadId,
            botId = botId,
            seenMessageId = seenMessageId,
            clientMessageId = clientMessageId,
            replyToMessageId = replyToMessageId,
            displayText = displayText,
            replyQuote = replyQuote,
            questionAnswer = questionAnswer,
            cardChoice = cardChoice,
            attachmentIds = attachmentIds,
        ), clearedAt)
    )

    fun sendQuestionAnswer(
        text: String,
        answer: QuestionAnswer,
        replyToMessageId: String,
        threadId: String? = null,
        botId: String? = null,
        seenMessageId: String? = null,
        clientMessageId: String = ChatLogic.newClientMessageId(),
        displayText: String? = null,
        clearedAt: String? = null,
    ): JSONObject = sendText(
        text = text,
        threadId = threadId,
        botId = botId,
        seenMessageId = seenMessageId,
        clientMessageId = clientMessageId,
        replyToMessageId = replyToMessageId,
        displayText = displayText,
        questionAnswer = answer,
        clearedAt = clearedAt,
    )

    fun sendCardChoice(
        text: String,
        replyToMessageId: String,
        threadId: String? = null,
        botId: String? = null,
        seenMessageId: String? = null,
        clientMessageId: String = ChatLogic.newClientMessageId(),
        clearedAt: String? = null,
    ): JSONObject = sendText(
        text = text,
        threadId = threadId,
        botId = botId,
        seenMessageId = seenMessageId,
        clientMessageId = clientMessageId,
        replyToMessageId = replyToMessageId,
        cardChoice = true,
        clearedAt = clearedAt,
    )

    fun stopTurn(botId: String? = null, all: Boolean = false): JSONObject {
        val body = ChatLogic.stopPayload(botId = botId, all = all)
        return requestJson("POST", "/api/thread/stop", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** POST /api/conversation/reset: archives this thread and starts a fresh one. */
    fun resetConversation(threadId: String): JSONObject {
        val body = JSONObject().put("threadId", idOf(threadId, "conversation"))
        return requestJson("POST", "/api/conversation/reset", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** POST /api/conversation/restart-context: continues a chat whose context ran out. */
    fun restartContext(threadId: String, turnId: String): JSONObject {
        val body = JSONObject()
            .put("threadId", idOf(threadId, "conversation"))
            .put("turnId", idOf(turnId, "turn"))
        return requestJson("POST", "/api/conversation/restart-context", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** POST /api/messages/:id/dismiss: cancels a pending question card. */
    fun dismissMessage(id: String, botId: String? = null): JSONObject =
        requestJson(
            "POST",
            withBotId("/api/messages/" + idOf(id, "message") + "/dismiss", botId),
            EMPTY_BODY,
        )

    /** POST /api/messages/:id/pass: hands a pass card over to a helper. */
    fun passMessage(id: String, botId: String? = null): JSONObject =
        requestJson(
            "POST",
            withBotId("/api/messages/" + idOf(id, "message") + "/pass", botId),
            EMPTY_BODY,
        )

    /** POST /api/interactions/:id/dismiss: cancels an open interaction card. */
    fun dismissInteraction(id: String): JSONObject =
        requestJson("POST", "/api/interactions/" + idOf(id, "interaction") + "/dismiss", EMPTY_BODY)

    /** GET /api/desktop/status: what the desktop side of the server is running. */
    fun desktopStatus(): JSONObject = requestJson("GET", "/api/desktop/status")

    /** GET /api/configuration: the public server configuration. */
    fun configuration(): JSONObject = requestJson("GET", "/api/configuration")

    /**
     * Opens GET /api/events and calls onEvent for every JSON data frame. [keepGoing] is asked
     * for every line, keepalives included, so a stream nobody reads ends within 15 seconds.
     */
    fun streamEvents(keepGoing: () -> Boolean = { true }, onEvent: (JSONObject) -> Unit): Int {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        if (PhoneKey.isRetired(token)) throw TransportException("Stream closed")
        val request = HttpRequest("GET", "/api/events", headers(withBody = false, accept = "text/event-stream"))
        val data = StringBuilder()
        var tooLong = false
        val result = transport.stream(request) { line ->
            if (!keepGoing() || PhoneKey.isRetired(token)) throw TransportException("Stream closed")
            when {
                line.startsWith(":") -> Unit // keepalive comment
                line.startsWith("data:") -> {
                    val part = line.removePrefix("data:").trimStart()
                    // One frame may come in many lines. Its loss costs nothing: the next refresh reads everything.
                    if (data.length + part.length > MAX_EVENT_CHARS) tooLong = true
                    if (tooLong) {
                        data.setLength(0)
                    } else {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(part)
                    }
                }
                line.isEmpty() && tooLong -> tooLong = false
                line.isEmpty() && data.isNotEmpty() -> {
                    val text = data.toString()
                    data.setLength(0)
                    runCatching { SafeJson.obj(text) }.getOrNull()?.let(onEvent)
                }
            }
        }
        if (result.status !in 200..299) {
            throw parseError(result.status, result.errorBody)
        }
        return result.status
    }

    /** GET /api/tasks: everything Nod works on or finished lately. */
    fun tasks(): List<NodTask> = WorkParser.parseTasks(requestArray("/api/tasks"))

    /** POST /api/tasks/:id/stop */
    fun stopTask(id: String): JSONObject =
        requestJson("POST", "/api/tasks/" + idOf(id, "task") + "/stop", EMPTY_BODY)

    /** GET /api/tasks/:id/schedule-draft: what the owner had asked for. Nod answers for finished tasks only. */
    fun scheduleDraft(taskId: String): ScheduleDraft =
        WorkParser.parseScheduleDraft(requestJson("GET", "/api/tasks/" + idOf(taskId, "task") + "/schedule-draft"))

    /** GET /api/schedules: what Nod does on its own at set times. */
    fun schedules(): List<NodSchedule> = WorkParser.parseSchedules(requestArray("/api/schedules"))

    /** GET /api/schedules/ideas: Nod's suggestions for new schedules, at most three. */
    fun scheduleIdeas(): List<ScheduleIdea> = WorkParser.parseIdeas(requestJson("GET", "/api/schedules/ideas"))

    /** PATCH /api/schedules/:id. The revision keeps two devices from overwriting each other. */
    fun setScheduleEnabled(schedule: NodSchedule, enabled: Boolean): JSONObject {
        val body = JSONObject().put("enabled", enabled).put("expectedRevision", schedule.revision)
        return requestJson("PATCH", "/api/schedules/" + idOf(schedule.id, "schedule"), bytes(body))
    }

    /** POST /api/schedules/:id/run */
    fun runSchedule(schedule: NodSchedule, requestId: String): JSONObject {
        val body = JSONObject().put("requestId", requestId).put("expectedRevision", schedule.revision)
        return requestJson("POST", "/api/schedules/" + idOf(schedule.id, "schedule") + "/run", bytes(body))
    }

    /** POST /api/schedules/:id/runs/:turnId/stop */
    fun stopScheduleRun(scheduleId: String, turnId: String): JSONObject = requestJson(
        "POST",
        "/api/schedules/" + idOf(scheduleId, "schedule") + "/runs/" + idOf(turnId, "turn") + "/stop",
        EMPTY_BODY,
    )

    /** POST /api/schedules: a new schedule, from the editor. */
    fun createSchedule(body: JSONObject): NodSchedule? =
        WorkParser.parseSchedule(requestJson("POST", "/api/schedules", bytes(body)))

    /** PATCH /api/schedules/:id with the revision the editor read. Nod answers 409 when it changed meanwhile. */
    fun updateSchedule(id: String, body: JSONObject): NodSchedule? =
        WorkParser.parseSchedule(requestJson("PATCH", "/api/schedules/" + idOf(id, "schedule"), bytes(body)))

    /** PUT /api/schedules/:id/model with exactly {"model": selection or null}. It keeps the revision. */
    fun setScheduleModel(id: String, model: ModelSelection?): NodSchedule? {
        val body = JSONObject().put("model", model?.toJson() ?: JSONObject.NULL)
        return WorkParser.parseSchedule(
            requestJson("PUT", "/api/schedules/" + idOf(id, "schedule") + "/model", bytes(body)),
        )
    }

    /** POST /api/schedules/:id/preview: when the changed timing would run next, or null. */
    fun previewSchedule(id: String, body: JSONObject): String? =
        requestJson("POST", "/api/schedules/" + idOf(id, "schedule") + "/preview", bytes(body))
            .let { if (it.isNull("nextRun")) null else it.optString("nextRun").ifBlank { null } }

    /** GET /api/schedule-runs: the newest runs of one schedule. */
    fun scheduleRuns(scheduleId: String, limit: Int = 10): List<ScheduleRun> = WorkParser.parseRuns(
        requestJson(
            "GET",
            "/api/schedule-runs?scheduleId=" + encode(idOf(scheduleId, "schedule")) + "&limit=" + limit.coerceIn(1, 100),
        ).optJSONArray("runs"),
    )

    /** DELETE /api/schedules/:id */
    fun deleteSchedule(id: String): JSONObject =
        requestJson("DELETE", "/api/schedules/" + idOf(id, "schedule"))

    /** POST /api/interactions/:id/select: answers an open question with one to six options. */
    fun selectInteraction(id: String, optionIds: List<String>): JSONObject {
        if (optionIds.isEmpty() || optionIds.size > 6) throw ApiException(400, "Choose one to six answers")
        val body = JSONObject().put("optionIds", JSONArray(optionIds))
        return requestJson("POST", "/api/interactions/" + idOf(id, "interaction") + "/select", bytes(body))
    }

    /** GET /api/speech: whether this server can turn a recording into text. */
    fun speech(): SpeechInfo = WorkParser.parseSpeech(requestJson("GET", "/api/speech"))

    /** POST /api/messages/audio: a recording, written down by Nod and sent as a message. */
    fun sendRecording(recording: BodySource, message: JSONObject): JSONObject {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        val boundary = "nod-" + UUID.randomUUID().toString()
        val raw = executeForBody(AttachmentLogic.recordingRequest(recording, message, token, boundary))
        return runCatching { SafeJson.obj(raw) }.getOrElse {
            throw ApiException(200, "Nod sent an answer this app could not read")
        }
    }

    internal fun bytes(body: JSONObject): ByteArray = body.toString().toByteArray(Charsets.UTF_8)

    internal fun requestArray(path: String): JSONArray = try {
        SafeJson.array(requestRaw("GET", path))
    } catch (error: ApiException) {
        throw error
    } catch (_: Exception) {
        throw ApiException(200, "Nod sent an answer this app could not read")
    }

    /** GET /api/browser: Nod's most recent browser session, as raw JSON. */
    fun browserState(): JSONObject = requestJson("GET", "/api/browser")

    /**
     * GET /api/browser/screen: the current PNG of Nod's browser screen, as bytes.
     * Nod answers 404 when there is no screen yet and 423 while it types a password.
     */
    fun browserScreen(): ByteArray {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        val request = HttpRequest("GET", "/api/browser/screen", headers(withBody = false, accept = "image/png"))
        val out = ByteArrayOutputStream()
        val result = try {
            transport.download(
                request,
                onHeaders = { status, responseHeaders ->
                    if (status in 200..299) {
                        val length = responseHeaders["content-length"]?.toLongOrNull()
                        if (length != null && (length < 0 || length > MAX_BROWSER_SCREEN_BYTES)) {
                            throw ApiException(413, "The browser screen is too large")
                        }
                    }
                },
                onBytes = { buffer, count ->
                    if (count > 0) {
                        if (out.size() + count > MAX_BROWSER_SCREEN_BYTES) {
                            throw ApiException(413, "The browser screen is too large")
                        }
                        out.write(buffer, 0, count)
                    }
                },
            )
        } catch (error: TransportException) {
            throw unreachable(error)
        } catch (_: IOException) {
            throw ApiException(0, "Can't reach your Nod server")
        }
        if (result.status !in 200..299) throw parseError(result.status, result.errorBody)
        if (out.size() == 0) throw ApiException(404, "There is no browser screen yet.")
        return out.toByteArray()
    }

    /**
     * POST /api/browser-handoff: sends one batch of pointer, wheel, key, text or copy input
     * to the browser Nod handed over. Nod starts a handoff itself, when a login or a human
     * check stops it; this call only drives the browser that is already handed over.
     */
    fun startBrowserHandoff(turnId: String, inputs: JSONArray): JSONObject {
        val body = handoffBody(turnId).put("inputs", inputs)
        return requestJson("POST", "/api/browser-handoff", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** POST /api/browser-handoff/frame-ack: releases the frame a `view` stream waits on. */
    fun acknowledgeFrame(turnId: String, view: String): JSONObject {
        if (view.isBlank()) throw ApiException(400, "Choose a browser handoff.")
        val body = handoffBody(turnId).put("view", view)
        return requestJson("POST", "/api/browser-handoff/frame-ack", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** POST /api/browser-handoff/done: hands the browser back to Nod. */
    fun endBrowserHandoff(turnId: String): JSONObject {
        val body = handoffBody(turnId)
        return requestJson("POST", "/api/browser-handoff/done", body.toString().toByteArray(Charsets.UTF_8))
    }

    /** POST /api/browser-handoff/save-login: saves the login Nod offered with `done`. */
    fun saveBrowserLogin(turnId: String): JSONObject {
        val body = handoffBody(turnId)
        return requestJson("POST", "/api/browser-handoff/save-login", body.toString().toByteArray(Charsets.UTF_8))
    }

    /**
     * POST /api/browser-handoff/navigate. Nod takes an action, not a URL: `action` is
     * "back" or "reload".
     */
    fun navigateBrowser(turnId: String, action: String): JSONObject {
        if (action != "back" && action != "reload") throw ApiException(400, "Choose back or reload.")
        val body = handoffBody(turnId).put("action", action)
        return requestJson("POST", "/api/browser-handoff/navigate", body.toString().toByteArray(Charsets.UTF_8))
    }

    /**
     * GET /api/browser-handoff/stream: reads Nod's browser view until the handoff ends.
     * The body is not SSE: a 4-byte big-endian length followed by that many JPEG bytes,
     * with a zero length as a keepalive. onFrame gets each complete image. With a [view] the
     * server waits for [acknowledgeFrame] before it sends the next one. [keepGoing] is asked
     * whenever something arrives.
     */
    fun streamBrowserHandoff(
        turnId: String,
        view: String? = null,
        keepGoing: () -> Boolean = { true },
        onFrame: (ByteArray) -> Unit,
    ) {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        val path = "/api/browser-handoff/stream?turnId=" + encode(handoffTurnId(turnId)) +
            if (view == null) "" else "&view=" + encode(view)
        val request = HttpRequest("GET", path, headers(withBody = false, accept = "application/octet-stream"))
        val parser = BrowserFrameParser(onFrame)
        val result = try {
            transport.download(
                request,
                onHeaders = { _, _ -> },
                onBytes = { buffer, count ->
                    if (!keepGoing()) throw TransportException("Stream closed")
                    if (count > 0) parser.feed(buffer, count)
                },
            )
        } catch (error: TransportException) {
            throw unreachable(error)
        } catch (_: IOException) {
            throw ApiException(0, "Can't reach your Nod server")
        }
        if (result.status !in 200..299) throw parseError(result.status, result.errorBody)
    }

    private fun handoffTurnId(turnId: String): String {
        if (turnId.isBlank()) throw ApiException(400, "Choose a browser handoff.")
        return turnId
    }

    private fun handoffBody(turnId: String): JSONObject = JSONObject().put("turnId", handoffTurnId(turnId))

    private fun requestMessagePage(path: String): MessagePage {
        val text = requestRaw("GET", path)
        val trimmed = text.trim()
        val messages = try {
            if (trimmed.startsWith("[")) {
                ModelParser.parseMessages(SafeJson.array(trimmed))
            } else {
                ModelParser.parseMessages(SafeJson.obj(trimmed).optJSONArray("messages"))
            }
        } catch (_: Exception) {
            throw ApiException(200, "Nod sent an answer this app could not read")
        }
        return MessagePage(messages = messages, hasMore = false)
    }

    internal fun requestJson(method: String, path: String, body: ByteArray? = null): JSONObject {
        val text = requestRaw(method, path, body)
        if (text.isBlank()) return JSONObject()
        return try {
            SafeJson.obj(text)
        } catch (_: Exception) {
            throw ApiException(200, "Nod sent an answer this app could not read")
        }
    }

    private fun requestRaw(method: String, path: String, body: ByteArray? = null): String {
        val request = HttpRequest(method, path, headers(withBody = body != null), body)
        return executeForBody(request)
    }

    private fun executeForBody(request: HttpRequest): String {
        val response = execute(request)
        if (response.status !in 200..299) throw parseError(response.status, response.body)
        return response.body
    }

    private fun execute(request: HttpRequest): HttpResponse {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        if (!request.path.startsWith("/api/")) throw ApiException(400, "Unexpected route")
        return try {
            transport.execute(request)
        } catch (error: TransportException) {
            throw unreachable(error)
        }
    }

    /** Where Nod sends a browser from [path], for the one route that always answers with a redirect. */
    internal fun redirectOf(path: String): String {
        val response = execute(HttpRequest("GET", path, headers(withBody = false, accept = "*/*")))
        if (response.status !in 300..399) throw parseError(response.status, response.body)
        return response.headers["location"].orEmpty()
    }

    /** A small picture that Nod keeps itself, such as the sign of an app. */
    internal fun smallPicture(path: String): ByteArray {
        if (token.isBlank()) throw ApiException(401, "No Nod token configured")
        if (!path.startsWith("/api/")) throw ApiException(400, "Unexpected route")
        val out = ByteArrayOutputStream()
        val result = try {
            transport.download(
                HttpRequest("GET", path, headers(withBody = false, accept = "image/*")),
                onHeaders = { _, _ -> },
                onBytes = { buffer, count ->
                    if (out.size() + count > MAX_SMALL_PICTURE_BYTES) throw ApiException(413, "The picture is too large")
                    out.write(buffer, 0, count)
                },
            )
        } catch (error: TransportException) {
            throw unreachable(error)
        }
        if (result.status !in 200..299) throw parseError(result.status, result.errorBody)
        return out.toByteArray()
    }

    private fun parseError(status: Int, body: String): ApiException {
        var message = when (status) {
            401 -> "Nod rejected the server token"
            403 -> "Nod refused this request"
            404 -> "Nod did not find that"
            409 -> "Nod could not accept that right now"
            429 -> "Too many requests. Wait a moment"
            503 -> "Nod is not ready to answer"
            else -> "Nod answered with an error"
        }
        var code: String? = null
        var fromNod = false
        var workspaces = emptyList<ModelWorkspace>()
        try {
            val json = SafeJson.obj(body)
            json.optString("error", "").takeIf { it.isNotBlank() }?.let {
                message = it.take(300)
                fromNod = true
            }
            json.optString("code", "").takeIf { it.isNotBlank() }?.let { code = it.take(80) }
            workspaces = AgentParser.workspaces(json)
        } catch (_: Exception) {
            // Keep the status-based text, never include the raw body.
        }
        return ApiException(status, message, code, fromNod, workspaces)
    }

    internal fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Server ids go into the path, so only accept the id shape Nod itself issues. */
    internal fun idOf(id: String, kind: String): String {
        val value = id.trim()
        if (!ID_PATTERN.matches(value)) throw ApiException(400, "Invalid $kind")
        return value
    }

    private fun withBotId(path: String, botId: String?): String =
        if (botId.isNullOrBlank()) path else "$path?botId=" + encode(botId.trim())
}

private const val MAX_EVENT_CHARS = 8 * 1024 * 1024
private const val MAX_SMALL_PICTURE_BYTES = 1024 * 1024
private const val MAX_BROWSER_SCREEN_BYTES = 16L * 1024 * 1024
private const val MAX_BROWSER_FRAME_BYTES = 4 * 1024 * 1024

/**
 * Reads Nod's browser stream: a 4-byte big-endian length, then that many bytes of image.
 * A zero length is a keepalive and a length above [MAX_BROWSER_FRAME_BYTES] is refused,
 * the way the web client refuses it.
 */
private class BrowserFrameParser(private val onFrame: (ByteArray) -> Unit) {
    private var header = true
    private var target = ByteArray(4)
    private var offset = 0

    fun feed(chunk: ByteArray, count: Int) {
        var consumed = 0
        while (consumed < count) {
            val take = minOf(target.size - offset, count - consumed)
            System.arraycopy(chunk, consumed, target, offset, take)
            offset += take
            consumed += take
            if (offset < target.size) continue
            if (header) {
                val size = ((target[0].toInt() and 0xff) shl 24) or
                    ((target[1].toInt() and 0xff) shl 16) or
                    ((target[2].toInt() and 0xff) shl 8) or
                    (target[3].toInt() and 0xff)
                if (size < 0 || size > MAX_BROWSER_FRAME_BYTES) {
                    throw ApiException(200, "Nod sent an answer this app could not read")
                }
                offset = 0
                if (size == 0) continue // keepalive
                target = ByteArray(size)
                header = false
            } else {
                onFrame(target)
                target = ByteArray(4)
                offset = 0
                header = true
            }
        }
    }
}
