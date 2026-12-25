package nod.client.model

import org.json.JSONArray
import org.json.JSONObject

/** One model on one connection, and how hard it thinks. */
data class ModelSelection(val connectionId: String, val modelId: String, val effort: String) {
    fun toJson(): JSONObject = JSONObject().put("connectionId", connectionId).put("modelId", modelId).put("effort", effort)
}

/** Prices in US dollars per million tokens. */
data class ModelPrice(val input: Double, val output: Double)

data class ModelChoice(
    val id: String,
    val name: String,
    val efforts: List<String>,
    val images: Boolean,
    val contextWindow: Int,
    val price: ModelPrice?,
    val free: Boolean,
    val variable: Boolean,
    /** Speaks and listens itself. Nod takes it for its own chat only, next to a text model of the same provider. */
    val audio: Boolean = false,
    val textModelName: String = "",
) {
    /** Whether Nod accepts it, for its own chat or for a helper, a schedule, a task or a backup. */
    fun fits(ownChat: Boolean): Boolean = !audio || ownChat && textModelName.isNotBlank()
}

/** A provider Nod can reach, with the models it offers. */
data class ModelConnection(
    val id: String,
    val provider: String,
    val method: String,
    val label: String,
    val status: String,
    val models: List<ModelChoice>,
    val managed: Boolean,
    val keyEnding: String,
    val issue: String,
) {
    val connected: Boolean get() = status == "connected"
}

/** Which model scheduled work runs on. */
sealed interface ScheduleModel {
    data object SameAsNod : ScheduleModel
    data object Light : ScheduleModel
    data class Chosen(val selection: ModelSelection) : ScheduleModel
}

/** A part of an Anthropic account that a key can work in. */
data class ModelWorkspace(val id: String, val name: String)

/** What GET /api/models answers. */
data class ModelsView(
    val connections: List<ModelConnection>,
    val selection: ModelSelection?,
    val selectionIssue: String,
    val schedule: ScheduleModel,
    val backups: List<ModelSelection>,
    val light: ModelSelection?,
) {
    fun find(selection: ModelSelection?): Pair<ModelConnection, ModelChoice>? {
        if (selection == null) return null
        val connection = connections.firstOrNull { it.id == selection.connectionId } ?: return null
        val model = connection.models.firstOrNull { it.id == selection.modelId } ?: return null
        return connection to model
    }
}

object AgentParser {
    fun models(json: JSONObject): ModelsView {
        val routes = json.optJSONObject("routes")
        val schedule = when {
            routes == null || routes.isNull("schedule") || !routes.has("schedule") -> ScheduleModel.SameAsNod
            routes.opt("schedule") == "light" -> ScheduleModel.Light
            else -> routes.optJSONObject("schedule")?.let(::selection)?.let(ScheduleModel::Chosen) ?: ScheduleModel.SameAsNod
        }
        return ModelsView(
            connections = objects(json.optJSONArray("connections")).mapNotNull(::connection),
            selection = json.optJSONObject("selection")?.let(::selection),
            selectionIssue = json.optJSONObject("selectionIssue")?.let { text(it, "reason") }.orEmpty(),
            schedule = schedule,
            backups = objects(json.optJSONArray("backups")).mapNotNull(::selection),
            light = json.optJSONObject("light")?.let(::selection),
        )
    }

    /** Comes with the refusal of a key that belongs to more than one workspace. */
    fun workspaces(json: JSONObject): List<ModelWorkspace> = objects(json.optJSONArray("workspaces")).mapNotNull {
        val id = text(it, "id").ifBlank { return@mapNotNull null }
        ModelWorkspace(id, text(it, "name").ifBlank { id })
    }

    fun selection(json: JSONObject): ModelSelection? {
        val connection = (json.opt("connectionId") as? String).orEmpty().ifBlank { return null }
        val model = (json.opt("modelId") as? String).orEmpty().ifBlank { return null }
        val effort = (json.opt("effort") as? String).orEmpty().ifBlank { "medium" }
        return ModelSelection(connection, model, effort)
    }

    private fun connection(json: JSONObject): ModelConnection? {
        val id = text(json, "id").ifBlank { return null }
        return ModelConnection(
            id = id,
            provider = text(json, "provider"),
            method = text(json, "method"),
            label = text(json, "label"),
            status = text(json, "status"),
            models = objects(json.optJSONArray("models")).mapNotNull(::choice),
            managed = json.optBoolean("managed", false),
            keyEnding = text(json, "keyEnding"),
            issue = json.optJSONObject("issue")?.let { text(it, "reason") }.orEmpty(),
        )
    }

    private fun choice(json: JSONObject): ModelChoice? {
        val id = text(json, "id").ifBlank { return null }
        val pricing = json.opt("pricing")
        val owner = json.opt("ownerPricing")
        val efforts = json.optJSONArray("efforts")
        return ModelChoice(
            id = id,
            name = text(json, "name").ifBlank { id },
            efforts = if (efforts == null) emptyList() else (0 until efforts.length()).map { efforts.optString(it) }.filter { it.isNotBlank() },
            images = json.optBoolean("images", false),
            contextWindow = json.optInt("contextWindow", 0),
            price = (pricing as? JSONObject)?.let { price ->
                val input = price.optDouble("input")
                val output = price.optDouble("output")
                if (input.isFinite() && output.isFinite() && input >= 0 && output >= 0) ModelPrice(input, output) else null
            },
            free = owner == "free",
            variable = pricing == "variable",
            audio = json.optBoolean("audio", false),
            textModelName = text(json, "textModelName"),
        )
    }

    private fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull(array::optJSONObject)
}
