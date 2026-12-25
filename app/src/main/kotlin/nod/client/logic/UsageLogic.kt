package nod.client.logic

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import nod.client.model.Usage
import nod.client.model.UsageEntry

/** What the page of recent actions shows. */
enum class ActionFilter {
    ALL,

    /** Nod did more than look something up. */
    CHANGED,
    APPROVED,
    FAILED,
    ;

    fun shows(entry: UsageEntry): Boolean = when (this) {
        ALL -> true
        CHANGED -> entry.actions.any { !it.read }
        APPROVED -> entry.actions.any { it.because == "approved" || it.because == "scheduleApproval" }
        FAILED -> entry.error != null
    }
}

/** The month Nod counts in. Its days are those of Nod's time zone, not of the phone's. */
object UsageLogic {
    fun firstDay(usage: Usage): LocalDate? {
        val start = Moments.parse(usage.monthStart, ZoneOffset.UTC) ?: return null
        val zone = usage.monthZone.ifBlank { null }?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        // Without a zone: noon of the first day is the same day almost everywhere.
        return if (zone != null) start.withZoneSameInstant(zone).toLocalDate() else start.plusHours(12).toLocalDate()
    }

    /** The day on which the limit and the allowance begin again. */
    fun resets(usage: Usage): LocalDate? = firstDay(usage)?.plusDays(usage.days.toLong())

    /** How many days have begun, today included. */
    fun daysSoFar(usage: Usage): Int = minOf(usage.daily.size, ceil(usage.elapsedDays).toInt()).coerceAtLeast(1)

    /** The day the limit is reached when Nod goes on like this, or null when it lasts. */
    fun crossing(usage: Usage): LocalDate? {
        val limit = usage.limitUsd ?: return null
        val pace = usage.spentUsd / usage.elapsedDays.coerceAtLeast(1.0)
        if (usage.limitReached || usage.forecastUsd <= limit || pace <= 0) return null
        val day = usage.elapsedDays + (limit - usage.spentUsd).coerceAtLeast(0.0) / pace
        return firstDay(usage)?.plusDays(floor(day).toLong())
    }

    /** A round number above [highest], for the top line of a chart. */
    fun topLine(highest: Double): Double {
        if (highest <= 0) return 1.0
        val unit = 10.0.pow(floor(log10(highest)))
        return listOf(1.0, 2.0, 3.0, 4.0, 6.0, 8.0, 10.0).first { it * unit >= highest * (1 - 1e-9) } * unit
    }
}
