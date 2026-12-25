package nod.client.model

import org.json.JSONObject

/** The newest app the door knows of. */
data class AppVersion(val code: Int, val name: String)

object AppVersionParser {
    /** A version's name and nothing that could be read as anything else, such as an address. */
    private val plain = Regex("^[0-9A-Za-z][0-9A-Za-z.+-]{0,31}$")

    fun parse(body: String): AppVersion? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val code = json.opt("code") as? Int ?: return null
        val name = json.opt("name") as? String ?: return null
        return if (code > 0 && plain.matches(name)) AppVersion(code, name) else null
    }
}
