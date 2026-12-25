package nod.client.notify

import android.content.Context
import nod.client.logic.NotificationPolicy
import nod.client.model.NodPreferences
import nod.client.model.PreferencesParser
import nod.client.net.ApiException
import org.json.JSONObject
import java.io.File

/**
 * Remembers Nod's quiet hours settings in noBackupFilesDir/bg/ between polls. The poller reads
 * /api/preferences at most once every 15 minutes: a network hiccup keeps using what it kept, while a
 * 403 from a door that predates 0.14.0 means the phone has no quiet hours (brief item 8).
 */
class QuietPrefsStore(context: Context) {
    private val appContext = context.applicationContext
    private val file: File get() = File(appContext.noBackupFilesDir, "bg/quiet-prefs.json")

    private data class Entry(val attemptAt: Long, val forbidden: Boolean, val prefs: NodPreferences?)

    fun preferences(nowMillis: Long, fetch: () -> NodPreferences): NodPreferences? {
        val kept = runCatching { load() }.getOrNull()
        if (kept != null && nowMillis - kept.attemptAt in 0 until NotificationPolicy.POLL_INTERVAL_MILLIS) {
            return kept.effective()
        }
        return try {
            val fresh = fetch()
            runCatching { save(Entry(nowMillis, forbidden = false, prefs = fresh)) }
            fresh
        } catch (error: ApiException) {
            if (error.status == 403) {
                val entry = Entry(nowMillis, forbidden = true, prefs = null)
                runCatching { save(entry) }
                null
            } else {
                fallback(kept, nowMillis)
            }
        } catch (_: Exception) {
            fallback(kept, nowMillis)
        }
    }

    /** True when the door on the server is too old to tell the quiet hours, so there are none. */
    fun refused(): Boolean = runCatching { load()?.forbidden }.getOrNull() == true

    /** The next check asks Nod again. */
    fun forget() {
        file.delete()
    }

    private fun fallback(kept: Entry?, nowMillis: Long): NodPreferences? {
        if (kept == null) {
            runCatching { save(Entry(nowMillis, forbidden = false, prefs = null)) }
            return null
        }
        // Keep the last settings (or the door's 403) and remember when we last tried, so a broken
        // route is not retried on every poll.
        runCatching { save(kept.copy(attemptAt = nowMillis)) }
        return kept.effective()
    }

    private fun Entry.effective(): NodPreferences? = if (forbidden) null else prefs

    private fun load(): Entry? {
        val target = file
        if (!target.isFile) return null
        val json = JSONObject(target.readText(Charsets.UTF_8))
        val prefs = json.optJSONObject("prefs")?.let(PreferencesParser::parse)
        return Entry(
            attemptAt = json.optLong("attemptAt", 0L),
            forbidden = json.optBoolean("forbidden", false),
            prefs = prefs,
        )
    }

    private fun save(entry: Entry) {
        val target = file
        val dir = target.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val json = JSONObject()
            .put("attemptAt", entry.attemptAt)
            .put("forbidden", entry.forbidden)
            .put("prefs", entry.prefs?.let(::encodePrefs) ?: JSONObject.NULL)
        val temp = File(dir, "quiet-prefs.json.tmp")
        temp.writeText(json.toString(), Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(json.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    private fun encodePrefs(prefs: NodPreferences): JSONObject = JSONObject()
        .put("quietHoursEnabled", prefs.quietHoursEnabled)
        .put("quietStart", prefs.quietStart)
        .put("quietEnd", prefs.quietEnd)
        .put("timeZone", prefs.timeZone ?: JSONObject.NULL)
        .put("proactivePaused", prefs.proactivePaused)
        .put("speechReply", prefs.speechReply)
}
