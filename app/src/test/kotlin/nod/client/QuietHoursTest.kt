package nod.client

import nod.client.logic.QuietHours
import nod.client.model.NodPreferences
import nod.client.model.PreferencesParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class QuietHoursTest {
    private val night = NodPreferences(timeZone = "Europe/Berlin")

    private fun quiet(at: String, preferences: NodPreferences = night) = QuietHours.isQuiet(preferences, Instant.parse(at))

    @Test
    fun theNightGoesPastMidnightInNodsZone() {
        assertFalse(quiet("2026-12-24T20:59:59Z"))
        assertTrue(quiet("2026-12-24T21:00:00Z"))
        assertTrue(quiet("2026-12-25T06:59:59Z"))
        assertFalse(quiet("2026-12-25T07:00:00Z"))
    }

    @Test
    fun withoutAZoneNodCountsInUtc() {
        assertFalse(quiet("2026-12-24T21:30:00Z", night.copy(timeZone = null)))
        assertTrue(quiet("2026-12-24T22:00:00Z", night.copy(timeZone = "Nowhere/Else")))
    }

    @Test
    fun offOrEmptyHoursAreNeverQuiet() {
        assertFalse(quiet("2026-12-24T23:00:00Z", night.copy(quietHoursEnabled = false)))
        assertFalse(quiet("2026-12-24T23:00:00Z", night.copy(quietStart = "22:00", quietEnd = "22:00")))
    }

    @Test
    fun wordsNodDoesNotSendFallBackToNodsDefaults() {
        val read = PreferencesParser.parse(JSONObject("""{"quietStart":"7 pm","timeZone":null,"proactivePaused":false}"""))
        assertEquals(NodPreferences(proactivePaused = false), read)
    }
}
