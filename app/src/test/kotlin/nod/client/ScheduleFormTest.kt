package nod.client

import nod.client.logic.FormProblem
import nod.client.logic.ScheduleForm
import nod.client.logic.ScheduleForms
import nod.client.logic.Timing
import nod.client.model.AgentParser
import nod.client.model.ModelSelection
import nod.client.model.WorkParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** What the schedule editor turns into for Nod, and back. */
@RunWith(RobolectricTestRunner::class)
class ScheduleFormTest {
    private val berlin = "Europe/Berlin"
    private val base = ScheduleForm(title = "Morning", prompt = "Sum up the mail", hour = 8, minute = 5, timeZone = berlin)

    @Test
    fun everyChoiceBecomesAFiveFieldRule() {
        assertEquals("5 8 * * *", ScheduleForms.cron(base.copy(timing = Timing.DAILY)))
        assertEquals("5 8 * * 1-5", ScheduleForms.cron(base.copy(timing = Timing.WEEKDAYS)))
        assertEquals("5 8 * * 0", ScheduleForms.cron(base.copy(timing = Timing.WEEKLY, weekday = 0)))
        assertEquals("5 8 14 * *", ScheduleForms.cron(base.copy(timing = Timing.MONTHLY, monthDay = 14)))
        assertEquals("5 * * * *", ScheduleForms.cron(base.copy(timing = Timing.HOURLY)))
        assertEquals("0 9 * * 1-5", ScheduleForms.cron(base.copy(timing = Timing.CUSTOM, cron = "  0  9 * *   1-5 ")))
        assertNull(ScheduleForms.cron(base.copy(timing = Timing.ONCE)))
    }

    @Test
    fun aOneOffTimeCarriesItsOffset() {
        val form = base.copy(timing = Timing.ONCE, date = LocalDate.of(2031, 7, 1))
        assertEquals("2031-07-01T08:05:00+02:00", ScheduleForms.runAt(form))
        assertEquals("2031-12-01T08:05:00+01:00", ScheduleForms.runAt(form.copy(date = LocalDate.of(2031, 12, 1))))
        assertNull(ScheduleForms.runAt(base))
    }

    @Test
    fun problemsNameWhatIsMissing() {
        val now = ZonedDateTime.of(2031, 7, 1, 12, 0, 0, 0, ZoneId.of(berlin))
        assertEquals(emptySet<FormProblem>(), ScheduleForms.problems(base, now))
        assertEquals(setOf(FormProblem.TITLE, FormProblem.PROMPT), ScheduleForms.problems(base.copy(title = " ", prompt = ""), now))
        assertEquals(setOf(FormProblem.CRON), ScheduleForms.problems(base.copy(timing = Timing.CUSTOM, cron = "0 9 * *"), now))
        assertEquals(setOf(FormProblem.CRON), ScheduleForms.problems(base.copy(timing = Timing.CUSTOM, cron = "0 9 * * 1;rm"), now))
        assertEquals(setOf(FormProblem.ZONE), ScheduleForms.problems(base.copy(timeZone = "Mars/Olympus"), now))
        val once = base.copy(timing = Timing.ONCE, date = LocalDate.of(2031, 7, 1))
        assertEquals("08:05 is before noon", setOf(FormProblem.PAST), ScheduleForms.problems(once, now))
        assertEquals(emptySet<FormProblem>(), ScheduleForms.problems(once.copy(hour = 13), now))
    }

    @Test
    fun aNewScheduleSaysEverythingAChangeOnlyWhatChanged() {
        val made = ScheduleForms.createBody(base.copy(timing = Timing.WEEKDAYS, botId = "6f1c5c1e-2222-4222-8222-222222222222"))
        assertEquals(setOf("kind", "cron", "timeZone", "title", "prompt", "botId"), made.keys().asSequence().toSet())
        assertEquals("recurring", made.getString("kind"))
        assertEquals("5 8 * * 1-5", made.getString("cron"))
        val once = ScheduleForms.createBody(base.copy(timing = Timing.ONCE, date = LocalDate.of(2031, 7, 1)))
        assertEquals(setOf("kind", "runAt", "timeZone", "title", "prompt"), once.keys().asSequence().toSet())

        assertNull("nothing changed, nothing to send", ScheduleForms.patchBody(base, base, 4))
        val renamed = ScheduleForms.patchBody(base.copy(title = "Early"), base, 4)!!
        assertEquals(setOf("title", "expectedRevision"), renamed.keys().asSequence().toSet())
        assertEquals(4, renamed.getInt("expectedRevision"))
        val moved = ScheduleForms.patchBody(base.copy(hour = 7), base, 4)!!
        assertEquals(setOf("kind", "cron", "timeZone", "expectedRevision"), moved.keys().asSequence().toSet())
        assertEquals("5 7 * * *", moved.getString("cron"))
        assertEquals("only the timing goes to the preview", setOf("cron", "timeZone"), ScheduleForms.previewBody(base).keys().asSequence().toSet())
    }

    @Test
    fun theModelGoesWithANewScheduleOnlyWhenChosen() {
        val model = ModelSelection("c", "m", "high")
        val withModel = ScheduleForms.createBody(base.copy(model = model))
        assertEquals(setOf("kind", "cron", "timeZone", "title", "prompt", "model"), withModel.keys().asSequence().toSet())
        assertEquals(model, AgentParser.selection(withModel.getJSONObject("model")))
        val plain = ScheduleForms.createBody(base)
        assertFalse(plain.has("model"))

        assertNull("the model never goes with the PATCH", ScheduleForms.patchBody(base.copy(model = model), base, 4))
        val both = ScheduleForms.patchBody(base.copy(title = "Early", model = model), base, 4)!!
        assertEquals(setOf("title", "expectedRevision"), both.keys().asSequence().toSet())

        val read = ScheduleForms.of(
            WorkParser.parseSchedule(
                JSONObject(
                    """{"id":"s","title":"T","prompt":"P","kind":"recurring","cron":"0 9 * * *",
                    "model":{"connectionId":"c","modelId":"m","effort":"high"}}""",
                ),
            )!!,
        )
        assertEquals(model, read.model)
    }

    @Test
    fun aStoredScheduleOpensOnItsChoice() {
        fun read(json: String) = ScheduleForms.of(WorkParser.parseSchedule(JSONObject(json))!!)
        val daily = read("""{"id":"s","title":"T","prompt":"P","kind":"recurring","cron":"30 7 * * *","timeZone":"$berlin"}""")
        assertEquals(Timing.DAILY, daily.timing)
        assertEquals(7, daily.hour)
        assertEquals(30, daily.minute)
        assertEquals(Timing.WEEKDAYS, read("""{"id":"s","kind":"recurring","cron":"0 9 * * 1-5"}""").timing)
        val weekly = read("""{"id":"s","kind":"recurring","cron":"0 9 * * 7"}""")
        assertEquals(Timing.WEEKLY, weekly.timing)
        assertEquals("cron's 7 is Sunday too", 0, weekly.weekday)
        assertEquals(14, read("""{"id":"s","kind":"recurring","cron":"0 9 14 * *"}""").monthDay)
        assertEquals(Timing.HOURLY, read("""{"id":"s","kind":"recurring","cron":"15 * * * *"}""").timing)
        val odd = read("""{"id":"s","kind":"recurring","cron":"*/10 9-17 * * 1-5"}""")
        assertEquals(Timing.CUSTOM, odd.timing)
        assertEquals("*/10 9-17 * * 1-5", odd.cron)
        val once = read("""{"id":"s","kind":"once","runAt":"2031-07-01T06:05:00Z","timeZone":"$berlin"}""")
        assertEquals(Timing.ONCE, once.timing)
        assertEquals(LocalDate.of(2031, 7, 1), once.date)
        assertEquals("shown in its own zone", 8, once.hour)
        assertEquals("what opened unchanged sends nothing", null, ScheduleForms.patchBody(once, once, 1))
        val schedule = WorkParser.parseSchedule(JSONObject("""{"id":"s","kind":"recurring","cron":"0 9 * * *"}"""))!!
        assertTrue(ScheduleForms.previewable(base, schedule))
        assertFalse("Nod's preview keeps the stored kind", ScheduleForms.previewable(base.copy(timing = Timing.ONCE), schedule))
    }
}
