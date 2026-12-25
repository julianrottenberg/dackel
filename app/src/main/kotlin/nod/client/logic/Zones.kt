package nod.client.logic

import java.time.ZoneId

/** Time zones, for schedules and quiet hours. */
object Zones {
    /** Only names that stand for a place, and UTC: Nod refuses some of Java's older ones. */
    private val all: List<String> by lazy {
        val regions = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")
        listOf("UTC") + ZoneId.getAvailableZoneIds().filter { '/' in it && it.substringBefore('/') in regions }.sorted()
    }

    fun matching(query: String): List<String> {
        val words = query.trim().replace(' ', '_')
        return all.filter { it.contains(words, ignoreCase = true) }
    }

    /** The zone to name beside a time: [id] when its clocks differ from the [phone]'s, else null. */
    fun other(id: String, phone: ZoneId = ZoneId.systemDefault()): ZoneId? {
        val zone = runCatching { ZoneId.of(id.trim()) }.getOrNull() ?: return null
        return zone.takeIf { it.rules != phone.rules }
    }
}
