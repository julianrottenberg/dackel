package nod.client

import nod.client.logic.ScheduleIdeaLogic
import nod.client.model.ScheduleIdea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which fixed ideas fill the Planned tab, and the names of the apps ideas name. */
class ScheduleIdeaLogicTest {
    private fun fixed() = listOf(
        ScheduleIdea("One", "Daily", null, false),
        ScheduleIdea("Two", "Weekly", null, false),
        ScheduleIdea("Three", "Monthly", null, false),
        ScheduleIdea("Four", "Yearly", null, false),
        ScheduleIdea("Five", "Hourly", null, false),
        ScheduleIdea("Six", "Never", null, false),
    )

    @Test
    fun serverIdeasComeFirstAndFixedIdeasFillUpToThree() {
        val server = ScheduleIdea("From Nod", "Soon", "gmail", false)
        val shown = ScheduleIdeaLogic.withFixed(listOf(server), emptyList(), fixed(), dayOfYear = 1)
        assertEquals(listOf("From Nod", "One", "Two"), shown.map { it.title })
        assertEquals(server, shown.first())

        val full = listOf(
            ScheduleIdea("A", "1", null, false),
            ScheduleIdea("B", "2", null, false),
            ScheduleIdea("C", "3", null, false),
        )
        assertEquals(full, ScheduleIdeaLogic.withFixed(full, emptyList(), fixed(), dayOfYear = 1))
        assertEquals(listOf("One", "Two", "Three"), ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), fixed(), dayOfYear = 1).map { it.title })
    }

    @Test
    fun fixedIdeasRotateWithTheDayOfTheYear() {
        assertEquals("One", ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), fixed(), dayOfYear = 1).first().title)
        assertEquals("Two", ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), fixed(), dayOfYear = 2).first().title)
        assertEquals("One", ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), fixed(), dayOfYear = 7).first().title)
        val a = ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), fixed(), dayOfYear = 10).map { it.title }
        val b = ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), fixed(), dayOfYear = 11).map { it.title }
        assertTrue("another day shows other ideas", a != b)
    }

    @Test
    fun fixedIdeasLeaveOutTitlesOfServerIdeasAndSchedulesIgnoringCase() {
        val server = ScheduleIdea("from nod", "Soon", null, false)
        val shown = ScheduleIdeaLogic.withFixed(
            server = listOf(server),
            scheduleTitles = listOf("  TWO "),
            fixed = fixed(),
            dayOfYear = 1,
        )
        assertEquals(listOf("from nod", "One", "Three"), shown.map { it.title })

        val sameAsServer = ScheduleIdeaLogic.withFixed(
            server = listOf(ScheduleIdea("  one ", "Soon", null, false)),
            scheduleTitles = emptyList(),
            fixed = fixed(),
            dayOfYear = 1,
        )
        assertEquals(listOf("  one ", "Two", "Three"), sameAsServer.map { it.title })
    }

    @Test
    fun ideasWithoutATitleAreSkipped() {
        val server = listOf(
            ScheduleIdea("", "Friday", null, false),
            ScheduleIdea("Real", "", null, false),
        )
        assertEquals(listOf("Real", "One", "Two"), ScheduleIdeaLogic.withFixed(server, emptyList(), fixed(), 1).map { it.title })
        val withBlankFixed = listOf(ScheduleIdea(" ", "Daily", null, false)) + fixed()
        assertEquals(listOf("One", "Two", "Three"), ScheduleIdeaLogic.withFixed(emptyList(), emptyList(), withBlankFixed, 1).map { it.title })
    }

    @Test
    fun appSlugsGetTheirProperNames() {
        assertEquals("Google Calendar", ScheduleIdeaLogic.appName("googlecalendar"))
        assertEquals("Gmail", ScheduleIdeaLogic.appName("gmail"))
        assertEquals("Slack", ScheduleIdeaLogic.appName("slack"))
        assertEquals("Notion", ScheduleIdeaLogic.appName("notion"))
        assertEquals("Linear", ScheduleIdeaLogic.appName("linear"))
        assertEquals("Outlook", ScheduleIdeaLogic.appName("outlook"))
        assertEquals("Google Drive", ScheduleIdeaLogic.appName("googledrive"))
        assertEquals("Someapp", ScheduleIdeaLogic.appName("someapp"))
        assertEquals("Someapp", ScheduleIdeaLogic.appName(" Someapp "))
        assertNull(ScheduleIdeaLogic.appName("   "))
    }
}
