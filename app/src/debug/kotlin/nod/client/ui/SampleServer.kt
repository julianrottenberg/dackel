// The platform's reader is good enough to look for what must be gone.
@file:Suppress("ExifInterface")

package nod.client.ui

import android.media.ExifInterface
import androidx.core.net.toUri
import java.util.UUID
import nod.client.logic.AttachmentLogic
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.StreamResult
import nod.client.ui.Samples.filled
import org.json.JSONArray
import org.json.JSONObject

/**
 * A made-up Nod inside the app. With the samples the app saves nothing. With this one it saves its
 * settings, so the lock, the stored chats and the widget work as they do with a real server.
 * After a restart nobody answers any more, as without a connection.
 */
internal class SampleServer(
    private val state: String,
    private val helperChat: String,
    schedules: String,
    private val ideas: String,
) : HttpTransport {
    private val sent = ArrayList<JSONObject>()
    private val sentToAda = ArrayList<JSONObject>()
    private val schedules = JSONArray(schedules.filled())

    override fun execute(request: HttpRequest): HttpResponse {
        val path = request.path.substringBefore('?')
        val body = when (request.method + " " + path) {
            "GET /api/state" -> state().toString()
            "GET /api/messages" -> JSONObject().put("messages", state().getJSONArray("messages")).put("hasMore", false).toString()
            "GET /api/bots/bot-ada/messages" -> JSONObject().put("messages", adaChat()).put("hasMore", false).toString()
            "GET /api/messages/search" -> search(request.path)
            "GET /api/schedules" -> synchronized(sent) { schedules.toString() }
            "GET /api/models" -> MODELS
            "GET /api/speech" -> """{"transcription":true}"""
            "GET /api/schedules/ideas" -> ideas.filled()
            "GET /api/messages/around/h3" -> JSONArray().put(JSONObject(HELPER_QUESTION.filled())).toString()
            "GET /api/trust/entries/turn-m7/steps" -> STEPS.filled()
            "GET /api/tasks/t4/schedule-draft" -> DRAFT
            "POST /api/uploads" -> upload(request)
            "GET /api/artifacts" -> """{"artifacts":[$PLAN]}"""
            "POST /api/messages/audio" -> spoken(request)
            "POST /api/messages" -> message(JSONObject(request.body?.toString(Charsets.UTF_8) ?: "{}"))
            else -> scheduleModel(request, path) ?: taskPage(request, path) ?: return HttpResponse(404, emptyMap(), """{"error":"Not in the made-up server"}""")
        }
        return HttpResponse(200, emptyMap(), body)
    }

    private fun adaChat() = JSONArray(helperChat.filled()).also { all -> synchronized(sent) { sentToAda.forEach(all::put) } }

    private fun taskPage(request: HttpRequest, path: String): String? {
        val tasks = state().getJSONArray("tasks")
        val task = (0 until tasks.length()).map(tasks::getJSONObject).firstOrNull { "/api/tasks/" + it.getString("id") == path }
        if (request.method != "GET" || task == null) return null
        return JSONObject().put("task", task).put("events", JSONArray()).toString()
    }

    /** `PUT /api/schedules/:id/model`, which keeps the choice and answers with the schedule. */
    private fun scheduleModel(request: HttpRequest, path: String): String? {
        val id = Regex("/api/schedules/([^/]+)/model").matchEntire(path)?.groupValues?.get(1)
        if (request.method != "PUT" || id == null) return null
        val model = JSONObject(checkNotNull(request.body).toString(Charsets.UTF_8)).opt("model")
        return synchronized(sent) {
            val schedule = (0 until schedules.length()).map(schedules::getJSONObject).firstOrNull { it.getString("id") == id }
            schedule?.put("model", model)?.toString()
        }
    }

    /** `GET /api/messages/search?q=&botId=`: the messages of that one chat with the words in them. */
    private fun search(path: String): String {
        val asked = "https://nod.example.ts.net$path".toUri()
        val words = asked.getQueryParameter("q").orEmpty()
        val chat = if (asked.getQueryParameter("botId") == null) state().getJSONArray("messages") else JSONArray(helperChat.filled())
        val found = (0 until chat.length()).map(chat::getJSONObject).filter { it.optString("text").contains(words, ignoreCase = true) }
        return JSONObject().put("messages", JSONArray(found)).toString()
    }

    private fun state(): JSONObject = JSONObject(state.filled()).also { all ->
        val now = java.time.Instant.now()
        synchronized(sent) {
            sent.filter { java.time.Instant.parse(it.getString("createdAt")) <= now }.forEach { all.getJSONArray("messages").put(it) }
        }
    }

    private fun message(body: JSONObject): String {
        val message = JSONObject().put("id", UUID.randomUUID().toString()).put("role", "user").put("createdAt", java.time.Instant.now().toString())
            .put("text", body.optString("text")).put("clientMessageId", body.optString("clientMessageId"))
        synchronized(sent) {
            sent += message
            if (body.optString("text").trim().equals("five", ignoreCase = true)) sent += fiveAnswers()
        }
        return message.toString()
    }

    /** For "five": long answers that arrive while the owner is somewhere else. */
    private fun fiveAnswers(): List<JSONObject> = (1..5).map { number ->
        JSONObject().put("id", UUID.randomUUID().toString()).put("role", "assistant")
            .put("createdAt", java.time.Instant.now().plusSeconds(ANSWERS_WAIT + number).toString())
            .put("text", (1..6).joinToString("\n\n") { "Answer $number, paragraph $it. " + "The train to the coast leaves at nine and stops twice. ".repeat(3).trim() })
    }

    /** A voice message gets an answer at once, so the hands-free conversation has something to read. */
    private fun spoken(request: HttpRequest): String {
        val head = request.bodyPrefix?.toString(Charsets.UTF_8).orEmpty()
        val id = Regex("\"clientMessageId\":\"([^\"]+)").find(head)?.groupValues?.get(1) ?: UUID.randomUUID().toString()
        fun one(id: String, role: String, text: String) = JSONObject().put("id", id).put("role", role).put("text", text)
            .put("createdAt", java.time.Instant.now().toString())
        val message = one(id, "user", "What is next on Friday?")
        val chat = if ("\"botId\":\"bot-ada\"" in head) sentToAda else sent
        synchronized(sent) {
            chat += message
            chat += one(UUID.randomUUID().toString(), "assistant", "On Friday the train leaves at nine.")
        }
        return message.toString()
    }

    /** Looks into the file as Nod could, and says in its name whether a place or a camera is left. */
    private fun upload(request: HttpRequest): String {
        val source = checkNotNull(request.bodySource)
        val found = runCatching {
            source.open().use { input ->
                val exif = ExifInterface(input)
                listOfNotNull(
                    "PLACE".takeIf { exif.getLatLong(FloatArray(2)) },
                    exif.getAttribute(ExifInterface.TAG_MODEL)?.let { "CAMERA" },
                    exif.getAttribute(ExifInterface.TAG_DATETIME)?.let { "TIME" },
                )
            }
        }.getOrDefault(emptyList())
        val head = request.bodyPrefix?.toString(Charsets.UTF_8).orEmpty()
        val type = Regex("Content-Type: ([\\w/+.-]+)", RegexOption.IGNORE_CASE).findAll(head).lastOrNull()?.groupValues?.get(1).orEmpty()
        val id = UUID.randomUUID().toString()
        val words = if (found.isEmpty()) "clean" else found.joinToString("-", prefix = "LEFT-")
        return JSONObject().put("id", id).put("name", "$words-${type.substringAfter('/')}").put("mimeType", AttachmentLogic.safeMimeType(type))
            .put("size", source.length).put("url", "/api/artifacts/$id").toString()
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = StreamResult(404, "")

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult {
        if (request.path != "/api/artifacts/plan") return DownloadResult(404, "")
        val bytes = PLAN_TEXT.toByteArray()
        onHeaders(200, emptyMap())
        onBytes(bytes, bytes.size)
        return DownloadResult(200, "")
    }
}

private const val ANSWERS_WAIT = 15L
private const val PLAN_TEXT = "Friday\n09:00 Train to Example Town\n12:30 Lunch with Ben\n"
private val PLAN = JSONObject().put("id", "plan").put("name", "friday-plan.txt").put("mimeType", "text/plain")
    .put("size", PLAN_TEXT.length).put("url", "/api/artifacts/plan").put("title", "Friday plan").put("type", "document")
    .put("version", 1).put("createdAt", "2026-12-20T10:00:00.000Z").toString()

private const val STEPS = """
{"total": 3, "steps": [
  {"at": "@0 10:41", "kind": "read", "title": "Read a file", "detail": "calendar.pdf", "because": {"whole": true, "kind": "message", "text": ""}},
  {"at": "@0 10:41", "kind": "browser", "title": "Looked up trains", "detail": "example.org", "because": {"kind": "message", "text": "Which train should I take on Friday?"}},
  {"at": "@0 10:42", "kind": "command", "title": "Ran a command", "command": {"id": "c1", "command": "sort -k2 trains.txt | head -3"}}
]}
"""

private const val DRAFT = """
{"title": "Compare three desk lamps", "prompt": "Compare three desk lamps under 60 € and tell me which one is the brightest.",
 "omittedSensitive": true, "hasAttachments": true}
"""
