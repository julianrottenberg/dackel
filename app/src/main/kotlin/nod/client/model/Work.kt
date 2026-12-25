package nod.client.model

import nod.client.logic.ClipboardText
import org.json.JSONArray
import org.json.JSONObject

/** One thing Nod is doing right now, from the `activity` event and the state. */
data class Activity(
    val turnId: String,
    val botId: String?,
    val title: String,
    val step: String,
    val site: String,
    val doing: String,
    val since: String,
)

data class NodTask(
    val id: String,
    val title: String,
    val now: String,
    val result: String,
    val status: String,
    val question: String,
    val questionMessageId: String?,
    val messageId: String?,
    val waitingFor: String,
    val nextCheck: String,
    val updatedAt: String,
    val closedAt: String?,
    val steps: List<String>,
    val stepIndex: Int,
    val botId: String?,
    /** The helper's name when Nod gave this task to one from its own chat. */
    val delegatedTo: String? = null,
    /** The question is answered in Nod's browser, not with words. */
    val browserHandoff: Boolean = false,
    /** Where a finished task's result stands. */
    val finishMessageId: String? = null,
    /** Why a stopped task was stopped, in Nod's own word for it. Nod before 0.11.4 does not say. */
    val cancelReason: String = "",
    /** The model of its own this task runs on. */
    val model: ModelSelection? = null,
) {
    val needsYou: Boolean get() = status == "needs_you"
    val isOpen: Boolean get() = status !in closed

    private companion object {
        val closed = setOf("done", "failed", "cancelled")
    }
}

data class ScheduleRunInfo(val status: String, val at: String, val error: String?, val preview: String)

data class NodSchedule(
    val id: String,
    val title: String,
    val prompt: String,
    val recurring: Boolean,
    val cron: String,
    val runAt: String,
    val timeZone: String,
    val enabled: Boolean,
    val needsInstruction: Boolean,
    val revision: Int,
    val nextRun: String,
    val lastRun: ScheduleRunInfo?,
    /** Set while a run is going on. */
    val activeTurnId: String?,
    val questionMessageId: String?,
    val botId: String?,
    val model: ModelSelection? = null,
)

/** What a finished task was asked for, from GET /api/tasks/:id/schedule-draft, to make a schedule of it. */
data class ScheduleDraft(
    val title: String,
    val prompt: String,
    /** Nod left out a code or another secret the owner had written. */
    val omittedSensitive: Boolean,
    /** The task had files. A schedule does not get them. */
    val hasAttachments: Boolean,
)

/** One of Nod's own suggestions for a new schedule, from GET /api/schedules/ideas. */
data class ScheduleIdea(
    val title: String,
    val whenText: String,
    val app: String?,
    val sensitive: Boolean,
)

/** One run of a schedule, from GET /api/schedule-runs. */
data class ScheduleRun(
    val id: String,
    val scheduledFor: String,
    val createdAt: String,
    /** queued, running, waiting, succeeded, failed or cancelled. */
    val status: String,
    val error: String?,
    /** The answer it left in the chat, to open there. */
    val messageId: String?,
    val preview: String,
    val quiet: Boolean,
)

/** What GET /api/speech says this server can do with a recording. */
data class SpeechInfo(
    val transcription: Boolean,
    /** What Nod can speak with in its own voice messages. Empty when nothing is set up on the server. */
    val voices: List<NodVoiceChoice> = emptyList(),
    val defaultVoice: String? = null,
)

data class NodVoiceChoice(val id: String, val name: String, val description: String, val service: String)

object WorkParser {
    fun parseSpeech(json: JSONObject): SpeechInfo {
        // The free voices on the server work only once Nod has downloaded them.
        val local = json.optJSONObject("local")?.optString("state") == "ready"
        val voices = objects(json.optJSONArray("voices")).map { voice ->
            NodVoiceChoice(text(voice, "id"), text(voice, "name"), text(voice, "description"), text(voice, "engine"))
        }
        return SpeechInfo(
            transcription = json.optBoolean("transcription", false),
            voices = voices.filter { it.id.isNotEmpty() && (local || !it.id.startsWith("local:")) },
            defaultVoice = textOrNull(json, "defaultVoice"),
        )
    }

    fun parseActivities(array: JSONArray?): List<Activity> = objects(array).map { json ->
        Activity(
            turnId = text(json, "turnId"),
            botId = textOrNull(json, "botId"),
            title = text(json, "title"),
            step = text(json, "step"),
            site = text(json, "site"),
            doing = text(json, "doing"),
            since = text(json, "since"),
        )
    }

    fun parseTasks(array: JSONArray?): List<NodTask> = objects(array).mapNotNull(::parseTask)

    fun parseTask(json: JSONObject): NodTask? {
        val id = text(json, "id")
        if (id.isBlank()) return null
        return NodTask(
            id = id,
            title = text(json, "title"),
            now = text(json, "now"),
            result = text(json, "result"),
            status = text(json, "status"),
            question = text(json, "question"),
            questionMessageId = textOrNull(json, "questionMessageId"),
            messageId = textOrNull(json, "messageId"),
            waitingFor = waits(json.optJSONArray("waitingFor")),
            nextCheck = text(json, "nextCheck"),
            updatedAt = text(json, "updatedAt"),
            closedAt = textOrNull(json, "closedAt"),
            steps = strings(json.optJSONArray("steps")),
            stepIndex = json.optInt("stepIndex", -1),
            botId = textOrNull(json, "botId"),
            delegatedTo = json.optJSONObject("delegation")?.let { text(it, "name") },
            browserHandoff = json.optBoolean("browserHandoff", false),
            finishMessageId = textOrNull(json, "finishMessageId"),
            cancelReason = text(json, "cancelReason"),
            model = json.optJSONObject("model")?.let(AgentParser::selection),
        )
    }

    fun parseScheduleDraft(json: JSONObject): ScheduleDraft = ScheduleDraft(
        title = text(json, "title"),
        prompt = text(json, "prompt"),
        omittedSensitive = json.optBoolean("omittedSensitive", false),
        hasAttachments = json.optBoolean("hasAttachments", false),
    )

    fun parseSchedules(array: JSONArray?): List<NodSchedule> = objects(array).mapNotNull(::parseSchedule)

    fun parseRuns(array: JSONArray?): List<ScheduleRun> = objects(array).mapNotNull { json ->
        val id = text(json, "id")
        if (id.isBlank()) return@mapNotNull null
        ScheduleRun(
            id = id,
            scheduledFor = text(json, "scheduledFor"),
            createdAt = text(json, "createdAt"),
            status = text(json, "status"),
            error = textOrNull(json, "error"),
            messageId = textOrNull(json, "messageId"),
            preview = text(json, "messagePreview"),
            quiet = json.optBoolean("quiet", false),
        )
    }

    fun parseSchedule(json: JSONObject): NodSchedule? {
        val id = text(json, "id")
        if (id.isBlank()) return null
        val active = json.optJSONObject("activeRun")
        return NodSchedule(
            id = id,
            title = text(json, "title"),
            prompt = text(json, "prompt"),
            recurring = text(json, "kind") == "recurring",
            cron = text(json, "cron"),
            runAt = text(json, "runAt"),
            timeZone = text(json, "timeZone"),
            enabled = json.optBoolean("enabled", false),
            needsInstruction = json.optBoolean("needsInstruction", false),
            revision = json.optInt("revision", 0),
            nextRun = text(json, "nextRun"),
            lastRun = json.optJSONObject("lastRun")?.let { run ->
                ScheduleRunInfo(
                    status = text(run, "status"),
                    at = text(run, "createdAt").ifBlank { text(run, "scheduledFor") },
                    error = textOrNull(run, "error"),
                    preview = text(run, "messagePreview"),
                )
            },
            activeTurnId = active?.let { textOrNull(it, "turnId") },
            questionMessageId = active?.let { textOrNull(it, "questionMessageId") },
            botId = textOrNull(json, "botId"),
            model = runCatching { (json.opt("model") as? JSONObject)?.let(AgentParser::selection) }.getOrNull(),
        )
    }

    /** Read from GET /api/schedules/ideas, with Nod's words kept short and plain for a card. */
    fun parseIdeas(json: JSONObject): List<ScheduleIdea> = parseIdeas(json.optJSONArray("ideas"))

    fun parseIdeas(array: JSONArray?): List<ScheduleIdea> {
        val result = ArrayList<ScheduleIdea>()
        for (item in objects(array)) {
            val title = cleanIdeaText(text(item, "title"), IDEA_TITLE_MAX)
            if (title.isBlank()) continue
            val whenText = cleanIdeaText(text(item, "when"), IDEA_WHEN_MAX)
            result += ScheduleIdea(
                title = title,
                whenText = whenText,
                app = cleanIdeaText(text(item, "app"), IDEA_APP_MAX).takeIf { it.isNotBlank() },
                sensitive = item.opt("sensitive") == true,
            )
            if (result.size == IDEA_COUNT) break
        }
        return result
    }

    private fun cleanIdeaText(raw: String, max: Int): String {
        if (raw.isEmpty()) return ""
        val spaced = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val codePoint = raw.codePointAt(index)
            when {
                codePoint < 0x20 || codePoint in 0x7F..0x9F || codePoint == 0x2028 || codePoint == 0x2029 -> spaced.append(' ')
                else -> spaced.appendCodePoint(codePoint)
            }
            index += Character.charCount(codePoint)
        }
        val text = ClipboardText.stripInvisible(spaced.toString()).replace(Regex("\\s+"), " ").trim()
        if (text.codePointCount(0, text.length) <= max) return text
        return text.substring(0, text.offsetByCodePoints(0, max)).trimEnd()
    }

    private const val IDEA_COUNT = 3
    private const val IDEA_TITLE_MAX = 200
    private const val IDEA_WHEN_MAX = 100
    private const val IDEA_APP_MAX = 60

    /** Whom Nod waits for, and where the answer is expected: "Ada (Mail), Ben". */
    private fun waits(array: JSONArray?): String = objects(array).mapNotNull { wait ->
        val who = textOrNull(wait, "who") ?: return@mapNotNull null
        textOrNull(wait, "via")?.let { "$who ($it)" } ?: who
    }.joinToString(", ")

    private fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull(array::optJSONObject)

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.optString(it, "") }.filter { it.isNotBlank() }
}

internal fun text(json: JSONObject, key: String): String = if (json.isNull(key)) "" else json.optString(key, "")

internal fun textOrNull(json: JSONObject, key: String): String? = text(json, key).takeIf { it.isNotBlank() }
