package nod.client

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.ChatRows
import nod.client.logic.DayWords
import nod.client.logic.Moments
import nod.client.logic.Rhythm
import nod.client.logic.Rhythms
import nod.client.logic.Zones
import nod.client.model.ModelParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TimeAndZoneTest {
    private val today = LocalDate.of(2026, 12, 24)
    private val raw = "2026-12-24T14:05:09Z"

    private fun words(twentyFour: Boolean?) = DayWords("Today", "Yesterday", "Tomorrow", twentyFour)

    /** The phone's setting wins over what the language would do. */
    @Test
    fun timesFollowThePhonesTwentyFourHourSetting() {
        fun full(locale: Locale, wish: Boolean?) = Moments.full(raw, words(wish), today, ZoneOffset.UTC, locale)
        assertEquals("Today, 14:05", full(Locale.US, true))
        assertEquals("Today, 2:05\u202fPM", full(Locale.US, false))
        assertEquals("Today, 14:05", full(Locale.GERMANY, null))
        assertEquals("14:05", Moments.short(raw, words(true), today, ZoneOffset.UTC, Locale.US))
        assertEquals("14:05:09", Moments.clock(raw, ZoneOffset.UTC, Locale.US, true))
        assertEquals(Rhythm.Daily("18:30"), Rhythms.of("30 18 * * *", Locale.US, true))
        assertEquals(Rhythm.Daily("6:30\u202fPM"), Rhythms.of("30 18 * * *", Locale.US, false))
        assertTrue(ArtifactBrowserLogic.formatDateTime(raw, ZoneOffset.UTC, Locale.US, true).endsWith("14:05"))
    }

    @Test
    fun theTimesInAChatDoToo() {
        val message = ModelParser.parseMessage(JSONObject("""{"id":"m","role":"user","text":"hi","createdAt":"$raw"}"""))
        val shown = ChatRows.of(listOf(message), "Today", "Yesterday", twentyFour = true).single().time
        assertTrue(shown, Regex("\\d\\d:\\d\\d").matches(shown))
    }

    @Test
    fun aZoneIsNamedOnlyWhenItIsNotThePhones() {
        val berlin = ZoneId.of("Europe/Berlin")
        assertNull(Zones.other("Europe/Berlin", berlin))
        assertEquals(ZoneId.of("America/New_York"), Zones.other("America/New_York", berlin))
        assertNull("an alias is the same zone", Zones.other("Europe/Busingen", ZoneId.of("Europe/Zurich")))
        assertNull(Zones.other("", berlin))
        assertNull(Zones.other("Nowhere/At_All", berlin))
    }

    @Test
    fun theZoneListIsSearchable() {
        assertTrue("Europe/Berlin" in Zones.matching(""))
        assertTrue("UTC" in Zones.matching(""))
        assertEquals(listOf("Europe/Berlin"), Zones.matching(" berl "))
        assertTrue("America/New_York" in Zones.matching("new york"))
        assertFalse(Zones.matching("").any { it.startsWith("SystemV/") || it.startsWith("Etc/") })
        assertEquals(emptyList<String>(), Zones.matching("zzz"))
    }
}
