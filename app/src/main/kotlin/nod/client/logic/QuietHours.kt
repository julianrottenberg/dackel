package nod.client.logic

import nod.client.model.NodPreferences
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Nod's quiet hours, counted as Nod itself counts them (src/server/preferences.ts, isQuietTime). */
object QuietHours {
    fun isQuiet(preferences: NodPreferences, now: Instant): Boolean {
        if (!preferences.quietHoursEnabled) return false
        val start = time(preferences.quietStart) ?: return false
        val end = time(preferences.quietEnd) ?: return false
        if (start == end) return false
        val zone = preferences.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneOffset.UTC
        val at = now.atZone(zone).toLocalTime().withSecond(0).withNano(0)
        return if (start < end) at >= start && at < end else at >= start || at < end
    }

    private fun time(text: String): LocalTime? = runCatching { LocalTime.parse(text) }.getOrNull()
}
