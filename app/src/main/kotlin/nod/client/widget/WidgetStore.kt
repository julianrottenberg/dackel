package nod.client.widget

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * Keeps the widget's two numbers and their time in the app's private no-backup folder.
 * There is no chat text in it, so the widget host can only ever show counts.
 */
class WidgetStore(context: Context) {
    private val file = File(context.noBackupFilesDir, FILE_NAME)
    private val temp = File(context.noBackupFilesDir, "$FILE_NAME.tmp")

    fun load(): WidgetSnapshot? {
        val target = file
        if (!target.isFile) return null
        return try {
            val json = JSONObject(target.readText(Charsets.UTF_8))
            WidgetSnapshot(
                waiting = json.getInt("waiting").coerceAtLeast(0),
                open = json.getInt("open").coerceAtLeast(0),
                updatedAt = json.getLong("updatedAt"),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun save(snapshot: WidgetSnapshot) {
        val target = file
        val dir = target.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val text = JSONObject()
            .put("waiting", snapshot.waiting)
            .put("open", snapshot.open)
            .put("updatedAt", snapshot.updatedAt)
            .toString()
        temp.writeText(text, Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(text, Charsets.UTF_8)
            temp.delete()
        }
    }

    fun clear() {
        file.delete()
        // Left behind when the app dies in the middle of a save.
        temp.delete()
    }

    private companion object {
        const val FILE_NAME = "widget/counts.json"
    }
}
