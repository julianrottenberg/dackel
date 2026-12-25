package nod.client.data

import android.content.Context
import org.json.JSONObject

/**
 * When the owner last looked at each chat, so the list can mark what is new since. Encrypted
 * like the drafts, because helper ids and times say something about the owner's day.
 */
class SeenStore internal constructor(private val file: SealedFile) {
    constructor(context: Context) : this(SealedFile(context, "seen.bin"))

    fun load(): Map<String, String> = try {
        val json = JSONObject(file.read().orEmpty().ifBlank { "{}" })
        json.keys().asSequence().associateWith { json.optString(it) }.filterValues { it.isNotBlank() }
    } catch (_: Exception) {
        emptyMap()
    }

    fun save(seen: Map<String, String>) = file.write(JSONObject(seen).toString())
}
