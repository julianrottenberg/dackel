package nod.client.logic

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads JSON that comes from outside. Android's parser calls itself for every level, so thousands of brackets
 * would end the app with a StackOverflowError, which no `catch (Exception)` sees.
 */
object SafeJson {
    /** Nod's own answers have about ten levels. */
    const val MAX_DEPTH = 100

    fun obj(text: String): JSONObject = read(text) { JSONObject(it) }

    fun array(text: String): JSONArray = read(text) { JSONArray(it) }

    private inline fun <T> read(text: String, parse: (String) -> T): T {
        if (isTooDeep(text)) throw JSONException("Too many levels")
        return try {
            parse(text)
        } catch (_: StackOverflowError) {
            // The parser also takes text that is not strict JSON, which the count above may misread.
            throw JSONException("Too many levels")
        }
    }

    private fun isTooDeep(text: String): Boolean {
        var depth = 0
        var quote: Char? = null
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                quote != null -> if (char == '\\') index++ else if (char == quote) quote = null
                char == '"' || char == '\'' -> quote = char
                char == '[' || char == '{' -> if (++depth > MAX_DEPTH) return true
                char == ']' || char == '}' -> depth--
            }
            index++
        }
        return false
    }
}
