package nod.client.logic

import nod.client.model.Artifact
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

enum class ArtifactSort(val wire: String) {
    NEWEST("newest"),
    OLDEST("oldest"),
    LARGEST("largest"),
    NAME("title"),
}

object ArtifactBrowserLogic {
    val types = listOf("docs", "slides", "data", "images", "files")

    /** The sort value Nod accepts. Nod has no largest sort, so it returns newest and the app sorts. */
    fun serverSort(sort: ArtifactSort): String = when (sort) {
        ArtifactSort.LARGEST -> ArtifactSort.NEWEST.wire
        else -> sort.wire
    }

    fun displayTitle(artifact: Artifact): String =
        artifact.title.ifBlank { artifact.name }.ifBlank { artifact.id }

    fun sortArtifacts(items: List<Artifact>, sort: ArtifactSort): List<Artifact> {
        val byTitle = compareBy<Artifact> { displayTitle(it).lowercase(Locale.ROOT) }
        return when (sort) {
            ArtifactSort.NEWEST -> items.sortedWith(
                compareByDescending<Artifact> { it.createdAt }
                    .thenByDescending { it.version }
                    .thenBy { displayTitle(it).lowercase(Locale.ROOT) },
            )
            ArtifactSort.OLDEST -> items.sortedWith(
                compareBy<Artifact> { it.createdAt }
                    .thenBy { it.version }
                    .thenBy { displayTitle(it).lowercase(Locale.ROOT) },
            )
            ArtifactSort.LARGEST -> items.sortedWith(
                compareByDescending<Artifact> { it.size }
                    .thenBy { displayTitle(it).lowercase(Locale.ROOT) },
            )
            ArtifactSort.NAME -> items.sortedWith(
                byTitle.thenByDescending { it.createdAt },
            )
        }
    }

    fun formatDate(
        raw: String?,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val time = parseTimestamp(raw, zone) ?: return ""
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(time)
    }

    fun formatDateTime(
        raw: String?,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        twentyFour: Boolean? = null,
    ): String {
        val time = parseTimestamp(raw, zone) ?: return ""
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(time)
        val clock = timeFormat(locale, twentyFour).format(time)
        return "$date $clock"
    }

    private fun parseTimestamp(raw: String?, zone: ZoneId): java.time.ZonedDateTime? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            OffsetDateTime.parse(raw).atZoneSameInstant(zone)
        }.recoverCatching {
            Instant.parse(raw).atZone(zone)
        }.getOrNull()
    }
}
