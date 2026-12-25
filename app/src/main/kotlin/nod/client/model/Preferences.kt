package nod.client.model

import org.json.JSONObject

/** The part of Nod's own settings that the phone shows. Nod's standing rules are not among them. */
data class NodPreferences(
    val quietHoursEnabled: Boolean = true,
    /** "22:00", in [timeZone]. */
    val quietStart: String = "22:00",
    val quietEnd: String = "08:00",
    /** Null until Nod knows the owner's zone; Nod counts in UTC then. */
    val timeZone: String? = null,
    val proactivePaused: Boolean = true,
    /** One of auto, voice, always, never. */
    val speechReply: String = "auto",
    /** The id of Nod's voice; null for the server's own choice. */
    val speechVoice: String? = null,
)

object PreferencesParser {
    fun toJson(preferences: NodPreferences): JSONObject = JSONObject()
        .put("quietHoursEnabled", preferences.quietHoursEnabled)
        .put("quietStart", preferences.quietStart)
        .put("quietEnd", preferences.quietEnd)
        .put("timeZone", preferences.timeZone ?: JSONObject.NULL)
        .put("proactivePaused", preferences.proactivePaused)
        .put("speechReply", preferences.speechReply)
        .put("speechVoice", preferences.speechVoice ?: JSONObject.NULL)

    private val clock = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

    fun parse(json: JSONObject): NodPreferences {
        val base = NodPreferences()
        fun time(key: String, other: String) = json.optString(key).takeIf(clock::matches) ?: other
        return NodPreferences(
            quietHoursEnabled = json.optBoolean("quietHoursEnabled", base.quietHoursEnabled),
            quietStart = time("quietStart", base.quietStart),
            quietEnd = time("quietEnd", base.quietEnd),
            timeZone = if (json.isNull("timeZone")) null else json.optString("timeZone").takeIf { it.isNotBlank() },
            proactivePaused = json.optBoolean("proactivePaused", base.proactivePaused),
            speechReply = json.optString("speechReply").ifBlank { base.speechReply },
            speechVoice = if (json.isNull("speechVoice")) null else json.optString("speechVoice").takeIf { it.isNotBlank() },
        )
    }
}
