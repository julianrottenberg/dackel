package nod.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import java.time.ZoneId
import nod.client.R
import nod.client.logic.DayWords
import nod.client.logic.Rhythm
import nod.client.logic.Zones

/**
 * A moment of a schedule as the clocks in [zoneId] show it, with the zone named when they differ from
 * the phone's. "Today" is then that zone's today.
 */
@Composable
internal fun zoned(zoneId: String, words: DayWords, format: (LocalDate, ZoneId) -> String): String {
    val other = Zones.other(zoneId)
    val zone = other ?: ZoneId.systemDefault()
    val text = format(LocalDate.now(zone), zone)
    return if (other == null || text.isBlank()) text else stringResource(R.string.time_in_zone, text, other.id)
}

@Composable
internal fun rhythmWords(rhythm: Rhythm): String = when (rhythm) {
    is Rhythm.Daily -> stringResource(R.string.rhythm_daily, rhythm.time)
    is Rhythm.Weekdays -> stringResource(R.string.rhythm_weekdays, rhythm.time)
    is Rhythm.Weekly -> stringResource(R.string.rhythm_weekly, rhythm.day, rhythm.time)
    is Rhythm.Monthly -> stringResource(R.string.rhythm_monthly, rhythm.day, rhythm.time)
    Rhythm.Hourly -> stringResource(R.string.rhythm_hourly)
    Rhythm.Custom -> stringResource(R.string.rhythm_custom)
}
