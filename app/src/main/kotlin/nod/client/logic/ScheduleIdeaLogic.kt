package nod.client.logic

import nod.client.model.ScheduleIdea
import java.util.Locale

/** How Nod's ideas fill the Planned tab, and the names of the apps they name. */
object ScheduleIdeaLogic {
    private val APP_NAMES = mapOf(
        "googlecalendar" to "Google Calendar",
        "gmail" to "Gmail",
        "slack" to "Slack",
        "notion" to "Notion",
        "linear" to "Linear",
        "outlook" to "Outlook",
        "googledrive" to "Google Drive",
    )

    /**
     * Nod's own ideas first, then the fixed ones up to three, starting at [dayOfYear].
     * Fixed ideas whose title another idea or an existing schedule already has are left out.
     */
    fun withFixed(
        server: List<ScheduleIdea>,
        scheduleTitles: Collection<String>,
        fixed: List<ScheduleIdea>,
        dayOfYear: Int,
    ): List<ScheduleIdea> {
        val result = ArrayList<ScheduleIdea>()
        for (idea in server) {
            if (result.size >= LIMIT) break
            if (idea.title.isBlank()) continue
            result += idea
        }
        if (result.size >= LIMIT || fixed.isEmpty()) return result
        val blocked = HashSet<String>()
        for (idea in server) blocked += titleKey(idea.title)
        for (title in scheduleTitles) blocked += titleKey(title)
        val start = Math.floorMod(dayOfYear - 1, fixed.size)
        for (step in fixed.indices) {
            if (result.size >= LIMIT) break
            val idea = fixed[(start + step) % fixed.size]
            val key = titleKey(idea.title)
            if (key.isEmpty() || key in blocked) continue
            blocked += key
            result += idea
        }
        return result
    }

    /** A known app's proper name, or the slug with a capital first letter. */
    fun appName(slug: String): String? {
        val name = slug.trim()
        if (name.isEmpty()) return null
        APP_NAMES[name.lowercase(Locale.ROOT)]?.let { return it }
        return name.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    private fun titleKey(title: String): String = title.trim().lowercase(Locale.ROOT)

    private const val LIMIT = 3
}
