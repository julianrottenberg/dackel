package nod.client.model

import org.json.JSONArray
import org.json.JSONObject

data class PreparedSource(val label: String, val url: String)

/** Something Nod got ready by itself, from GET /api/prepared/:id. All of it is untrusted text. */
data class PreparedWork(
    val title: String,
    val draft: String,
    val unknowns: List<String>,
    val sources: List<PreparedSource>,
    /** open, offered, resolved or dismissed. */
    val state: String,
    val updatedAt: String,
)

object PreparedWorkParser {
    fun parse(json: JSONObject): PreparedWork? {
        val draft = text(json, "draft")
        if (textOrNull(json, "id") == null || draft.isBlank()) return null
        val unknowns = json.optJSONArray("unknowns") ?: JSONArray()
        val sources = json.optJSONArray("sources") ?: JSONArray()
        return PreparedWork(
            title = text(json, "title"),
            draft = draft,
            unknowns = (0 until unknowns.length()).map { unknowns.optString(it) }.filter { it.isNotBlank() },
            sources = (0 until sources.length()).mapNotNull { sources.optJSONObject(it) }.map { PreparedSource(text(it, "label"), text(it, "url")) },
            state = text(json, "state"),
            updatedAt = text(json, "updatedAt"),
        )
    }
}
