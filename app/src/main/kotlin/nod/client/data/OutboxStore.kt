package nod.client.data

import android.content.Context
import nod.client.logic.OutgoingMessage
import nod.client.logic.UploadedAttachment
import nod.client.model.Artifact
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Messages Nod has not confirmed yet, so they are still there when Android ended the app in
 * between. Encrypted like the drafts, with the key of every recording that waits.
 */
class OutboxStore internal constructor(private val file: SealedFile, private val recordings: File? = null) {
    constructor(context: Context) : this(SealedFile(context, "outbox.bin"), VoiceFile.recordings(context))

    fun save(outbox: List<OutgoingMessage>) {
        val written = outbox.filter { it.recording == null || recordings != null }
        if (written.isEmpty()) return file.delete()
        file.write(JSONArray(written.map(::toJson)).toString())
    }

    fun load(): List<OutgoingMessage> = try {
        val items = JSONArray(file.read().orEmpty().ifBlank { "[]" })
        (0 until items.length()).mapNotNull { index -> items.optJSONObject(index)?.let(::fromJson) }
    } catch (_: Exception) {
        emptyList()
    }

    private companion object {
        const val LONG_AGO = "1970-01-01T00:00:00Z"
    }

    private fun toJson(message: OutgoingMessage) = JSONObject()
        .put("id", message.clientId)
        .putOpt("bot", message.botId)
        .put("text", message.text)
        .putOpt("display", message.displayText)
        .put("at", message.createdAt)
        .putOpt("reply", message.replyToMessageId)
        .putOpt("quote", message.replyQuote)
        .putOpt("thread", message.threadId)
        .putOpt("cleared", message.clearedAt)
        .put("under", message.writtenUnder.orEmpty())
        .putOpt("seen", message.seenMessageId)
        .put("answers", message.answers)
        .putOpt("sound", message.recording?.let { it.voice.toJson().put("bytes", it.dataBytes) })
        .put(
            "files",
            JSONArray(
                message.attachments.map {
                    JSONObject()
                        .put("id", it.artifact.id)
                        .put("name", it.artifact.name)
                        .put("type", it.artifact.mimeType)
                        .put("size", it.artifact.size)
                        .put("url", it.artifact.url)
                        .put("at", it.uploadedAtMs)
                },
            ),
        )

    private fun fromJson(json: JSONObject): OutgoingMessage? {
        fun word(key: String): String? = json.optString(key).takeIf { it.isNotBlank() }
        val files = json.optJSONArray("files") ?: JSONArray()
        val sound = json.optJSONObject("sound")
        val recording = sound?.let { kept -> recordings?.let { VoiceFile.fromJson(it, kept) } }
            ?.takeIf { it.length >= sound.optLong("bytes") && sound.optLong("bytes") > 0 }
            ?.let { Recording(it, sound.optLong("bytes")) }
        if (sound != null && recording == null) return null
        return OutgoingMessage(
            clientId = word("id") ?: return null,
            botId = word("bot"),
            text = json.optString("text"),
            createdAt = json.optString("at"),
            displayText = word("display"),
            replyToMessageId = word("reply"),
            replyQuote = word("quote"),
            threadId = word("thread"),
            clearedAt = if (json.has("cleared")) json.optString("cleared") else null,
            // 0.18.0 kept neither. Its words are asked about if the chat was ever cleared.
            writtenUnder = if (json.has("under") || json.has("cleared") || json.has("bot")) word("under") else LONG_AGO,
            seenMessageId = word("seen"),
            answers = json.optBoolean("answers"),
            recording = recording,
            attachments = (0 until files.length()).mapNotNull { files.optJSONObject(it) }.map {
                UploadedAttachment(
                    Artifact(it.optString("id"), it.optString("name"), it.optString("type"), it.optLong("size"), it.optString("url")),
                    it.optLong("at"),
                )
            },
        )
    }
}
