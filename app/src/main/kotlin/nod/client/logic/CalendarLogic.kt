package nod.client.logic

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** A line of a plan as a calendar takes it. Without a time it fills the whole day. */
data class CalendarTime(val start: LocalDateTime, val end: LocalDateTime?, val allDay: Boolean)

/**
 * Reads the days and times on Nod's plans. They are words for people ("Sat 28 Nov", "19:00"), so
 * whatever can be read in more than one way is not read at all, and the plan gets no calendar button.
 */
object CalendarLogic {
    private val iso = Regex("""(?<!\d)(\d{4})-(\d{2})-(\d{2})(?!\d)""")
    private val dotted = Regex("""(?<![\d.])(\d{1,2})\.(\d{1,2})\.(\d{4})?(?!\d)""")
    private val time = Regex("""(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.|uhr)?""", RegexOption.IGNORE_CASE)
    private val months = listOf(
        setOf("jan", "january", "januar"), setOf("feb", "february", "februar"),
        setOf("mar", "march", "mär", "märz", "mrz"), setOf("apr", "april"), setOf("may", "mai"),
        setOf("jun", "june", "juni"), setOf("jul", "july", "juli"), setOf("aug", "august"),
        setOf("sep", "sept", "september"), setOf("oct", "october", "okt", "oktober"),
        setOf("nov", "november"), setOf("dec", "december", "dez", "dezember"),
    )
    private val days = listOf(
        setOf("mon", "monday", "mo", "montag"), setOf("tue", "tues", "tuesday", "di", "dienstag"),
        setOf("wed", "wednesday", "mi", "mittwoch"), setOf("thu", "thur", "thurs", "thursday", "do", "donnerstag"),
        setOf("fri", "friday", "fr", "freitag"), setOf("sat", "saturday", "sa", "samstag", "sonnabend"),
        setOf("sun", "sunday", "so", "sonntag"),
    )

    fun of(day: String, start: String, end: String, today: LocalDate = LocalDate.now()): CalendarTime? {
        val date = date(day, today) ?: return null
        if (start.isBlank()) return CalendarTime(date.atStartOfDay(), null, allDay = true)
        val from = time(start) ?: return null
        val to = time(end)
        val begin = date.atTime(from)
        return CalendarTime(begin, to?.let { if (it > from) date.atTime(it) else date.plusDays(1).atTime(it) }, allDay = false)
    }

    private fun date(raw: String, today: LocalDate): LocalDate? {
        var text = raw.trim().lowercase()
        var year: Int? = null
        var month: Int? = null
        var dayOfMonth: Int? = null
        val named = iso.find(text) ?: dotted.find(text)
        if (named != null) {
            val parts = named.groupValues.drop(1)
            if (parts[0].length == 4) {
                year = parts[0].toInt()
                month = parts[1].toInt()
                dayOfMonth = parts[2].toInt()
            } else {
                dayOfMonth = parts[0].toInt()
                month = parts[1].toInt()
                year = parts[2].toIntOrNull()
            }
            text = text.replaceRange(named.range, " ")
        }
        var weekday: DayOfWeek? = null
        for (word in text.split(' ', ',', '.', '\u00a0').filter { it.isNotEmpty() }) {
            val number = word.removeSuffix("th").removeSuffix("st").removeSuffix("nd").removeSuffix("rd").toIntOrNull()
            val monthIndex = months.indexOfFirst { word in it }
            val dayIndex = days.indexOfFirst { word in it }
            when {
                number != null && number in 1..31 && dayOfMonth == null -> dayOfMonth = number
                number != null && number in 2000..2100 && year == null -> year = number
                monthIndex >= 0 && month == null -> month = monthIndex + 1
                dayIndex >= 0 && weekday == null -> weekday = DayOfWeek.of(dayIndex + 1)
                else -> return null
            }
        }
        if (month == null || dayOfMonth == null) return null
        fun at(inYear: Int) = runCatching { LocalDate.of(inYear, month, dayOfMonth) }.getOrNull()
        val found = if (year != null) at(year) else {
            // Without a year the nearest one is meant.
            (-1..1).mapNotNull { at(today.year + it) }.minByOrNull { abs(ChronoUnit.DAYS.between(today, it)) }
        }
        return found?.takeIf { weekday == null || it.dayOfWeek == weekday }
    }

    private fun time(raw: String): LocalTime? {
        val match = time.matchEntire(raw.trim()) ?: return null
        val (hourText, minuteText, half) = match.destructured
        if (minuteText.isEmpty() && half.isEmpty()) return null
        var hour = hourText.toInt()
        val mark = half.lowercase().replace(".", "")
        if (mark == "am" || mark == "pm") {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (mark == "pm") 12 else 0
        }
        return runCatching { LocalTime.of(hour, minuteText.ifEmpty { "0" }.toInt()) }.getOrNull()
    }
}
