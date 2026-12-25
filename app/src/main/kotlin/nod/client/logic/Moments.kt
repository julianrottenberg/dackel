package nod.client.logic

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** [twentyFour] is the phone's clock setting, for every time written with these words. */
data class DayWords(val today: String, val yesterday: String, val tomorrow: String, val twentyFour: Boolean? = null)

/** Dates and times the way a person would write them in a list. */
object Moments {
    fun parse(raw: String?, zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime? {
        if (raw.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(zone) }
            .recoverCatching { Instant.parse(raw).atZone(zone) }
            .getOrNull()
    }

    /** Only the time, to the second: "10:42:07". */
    fun clock(
        raw: String?,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        twentyFour: Boolean? = null,
    ): String = parse(raw, zone)?.format(timeFormat(locale, twentyFour, seconds = true)).orEmpty()

    /** For list rows: the time today, then "Yesterday", then the weekday, then the date. */
    fun short(
        raw: String?,
        words: DayWords,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val at = parse(raw, zone) ?: return ""
        val date = at.toLocalDate()
        return when {
            date == today -> at.format(timeFormat(locale, words.twentyFour))
            date == today.minusDays(1) -> words.yesterday
            date.isAfter(today.minusDays(7)) && date.isBefore(today) ->
                date.dayOfWeek.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
            else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale))
        }
    }

    /** A day as Nod's cards name it ("2026-02-01"). Anything else stays as it is written. */
    fun day(raw: String, locale: Locale = Locale.getDefault()): String = runCatching {
        val date = LocalDate.parse(raw)
        val weekday = date.dayOfWeek.getDisplayName(TextStyle.SHORT_STANDALONE, locale)
        "$weekday, " + date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }.getOrDefault(raw)

    /** For a moment that matters by itself: "Tomorrow, 08:00". */
    fun full(
        raw: String?,
        words: DayWords,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val at = parse(raw, zone) ?: return ""
        val date = at.toLocalDate()
        val day = when {
            date == today -> words.today
            date == today.plusDays(1) -> words.tomorrow
            date == today.minusDays(1) -> words.yesterday
            date.isAfter(today) && date.isBefore(today.plusDays(7)) ->
                date.dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale)
            else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
        }
        return "$day, ${at.format(timeFormat(locale, words.twentyFour))}"
    }
}

sealed interface Rhythm {
    data class Daily(val time: String) : Rhythm
    data class Weekdays(val time: String) : Rhythm
    data class Weekly(val day: String, val time: String) : Rhythm
    data class Monthly(val day: Int, val time: String) : Rhythm
    data object Hourly : Rhythm
    /** Any other cron line. The next run says enough then. */
    data object Custom : Rhythm
}

object Rhythms {
    fun of(cron: String, locale: Locale = Locale.getDefault(), twentyFour: Boolean? = null): Rhythm {
        val parts = cron.trim().split(Regex("\\s+"))
        if (parts.size != 5) return Rhythm.Custom
        val (minute, hour, dayOfMonth, month, dayOfWeek) = parts
        if (month != "*") return Rhythm.Custom
        val m = minute.toIntOrNull()?.takeIf { it in 0..59 } ?: return Rhythm.Custom
        if (hour == "*" && dayOfMonth == "*" && dayOfWeek == "*") return Rhythm.Hourly
        val h = hour.toIntOrNull()?.takeIf { it in 0..23 } ?: return Rhythm.Custom
        val time = java.time.LocalTime.of(h, m).format(timeFormat(locale, twentyFour))
        return when {
            dayOfMonth == "*" && dayOfWeek == "*" -> Rhythm.Daily(time)
            dayOfMonth == "*" && dayOfWeek.uppercase(Locale.ROOT) in setOf("1-5", "MON-FRI") -> Rhythm.Weekdays(time)
            dayOfMonth == "*" -> dayName(dayOfWeek, locale)?.let { Rhythm.Weekly(it, time) } ?: Rhythm.Custom
            dayOfWeek == "*" -> dayOfMonth.toIntOrNull()?.takeIf { it in 1..31 }?.let { Rhythm.Monthly(it, time) }
                ?: Rhythm.Custom
            else -> Rhythm.Custom
        }
    }

    private fun dayName(value: String, locale: Locale): String? {
        val names = listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        val index = value.toIntOrNull()?.let { it % 7 } ?: names.indexOf(value.uppercase(Locale.ROOT))
        if (index !in 0..6) return null
        val day = if (index == 0) java.time.DayOfWeek.SUNDAY else java.time.DayOfWeek.of(index)
        return day.getDisplayName(TextStyle.FULL_STANDALONE, locale)
    }
}
