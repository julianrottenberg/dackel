package nod.client.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Per-chat composer drafts, encrypted with the app's Keystore key and kept in no_backup.
 * Nothing here logs draft text.
 */
class DraftStore internal constructor(
    private val file: File,
    private val encrypt: (ByteArray) -> ByteArray,
    private val decrypt: (ByteArray) -> ByteArray,
) {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, FILE_NAME),
        { SecureKeyStore.encrypt(ALIAS, it) },
        { SecureKeyStore.decrypt(ALIAS, it) },
    )

    @Synchronized
    fun load(chatKey: String): String = readDrafts()[chatKey].orEmpty()

    @Synchronized
    fun save(chatKey: String, text: String) {
        val drafts = readDrafts()
        if (text.isEmpty()) {
            drafts.remove(chatKey)
        } else {
            drafts[chatKey] = text
        }
        writeDrafts(drafts)
    }

    @Synchronized
    fun clear(chatKey: String) {
        val drafts = readDrafts()
        if (drafts.remove(chatKey) != null) writeDrafts(drafts)
    }

    @Synchronized
    fun clearAll() {
        file.delete()
    }

    private fun readDrafts(): MutableMap<String, String> {
        val result = LinkedHashMap<String, String>()
        if (!file.isFile) return result
        return try {
            val text = decrypt(file.readBytes()).toString(Charsets.UTF_8)
            val json = JSONObject(text)
            if (json.optInt("version", 0) != VERSION) return result
            val drafts = json.optJSONObject("drafts") ?: return result
            val keys = drafts.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = drafts.optString(key, "")
                if (key.isNotBlank() && value.isNotEmpty()) result[key] = value
            }
            result
        } catch (_: Exception) {
            result
        }
    }

    private fun writeDrafts(drafts: Map<String, String>) {
        if (drafts.isEmpty()) {
            file.delete()
            return
        }
        val json = JSONObject().apply {
            put("version", VERSION)
            put("drafts", JSONObject().apply {
                for ((key, value) in drafts) put(key, value)
            })
        }
        val dir = file.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val blob = encrypt(json.toString().toByteArray(Charsets.UTF_8))
        val temp = File(dir, file.name + ".tmp")
        temp.writeBytes(blob)
        if (!temp.renameTo(file)) {
            file.writeBytes(blob)
            temp.delete()
        }
    }

    companion object {
        private const val VERSION = 1
        private const val ALIAS = "nod-drafts"
        private const val FILE_NAME = "drafts/drafts.bin"

        fun chatKey(botId: String?): String =
            if (botId.isNullOrBlank()) "main" else "bot:$botId"
    }
}
