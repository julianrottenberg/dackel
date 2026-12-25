package nod.client.widget

import java.time.ZoneOffset
import java.util.Locale
import nod.client.model.ModelParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WidgetCountsTest {
    private fun state(json: String) = ModelParser.parseState(JSONObject(json))

    @Test
    fun countsQuestionsApprovalsAndTasksWithoutCountingOneThingTwice() {
        val state = state(
            """{
              "messages":[
                {"id":"m1","role":"assistant","text":"Send it?","createdAt":"2026-01-02T08:00:00Z",
                 "approval":{"id":"a1","title":"Send the mail","status":"pending"}},
                {"id":"m2","role":"assistant","text":"Which day?","createdAt":"2026-01-02T08:01:00Z",
                 "answerChoicesPending":true,"answerChoices":{"options":[{"id":"c1","label":"Monday"}],"multiple":false}},
                {"id":"m3","role":"assistant","text":"Just so you know","createdAt":"2026-01-02T08:02:00Z"}
              ],
              "bots":[
                {"id":"b1","name":"Ada","status":"needs_you","question":"Tea or coffee?"},
                {"id":"b2","name":"Ben","status":"working"}
              ],
              "tasks":[
                {"id":"t1","title":"One","status":"working"},
                {"id":"t2","title":"Two","status":"waiting"},
                {"id":"t3","title":"Three","status":"scheduled"},
                {"id":"t4","title":"Four","status":"done"},
                {"id":"t5","title":"Same approval","status":"needs_you","questionMessageId":"m1"},
                {"id":"t6","title":"Same question","status":"needs_you","messageId":"m2"},
                {"id":"t7","title":"Same helper","status":"needs_you","botId":"b1"},
                {"id":"t8","title":"Separate question","status":"needs_you","botId":"b2","questionMessageId":"m9"}
              ]
            }""",
        )
        val counts = WidgetCounts.from(state)
        assertEquals("two message asks, one helper ask and one task of its own", 4, counts.waiting)
        assertEquals("working, waiting and scheduled tasks", 3, counts.open)
        assertEquals("4", counts.waitingText())
        assertEquals("3", counts.openText())
    }

    @Test
    fun aTaskNextToTheSameQuestionOrHelperIsNotCountedAgain() {
        val withMessage = state(
            """{
              "messages":[{"id":"m1","role":"assistant","text":"Which day?","createdAt":"2026-01-02T08:01:00Z",
                "answerChoicesPending":true,"answerChoices":{"options":[{"id":"c1","label":"Monday"}],"multiple":false}}],
              "tasks":[{"id":"t1","title":"Task","status":"needs_you","questionMessageId":"m1"}]
            }""",
        )
        assertEquals(WidgetCounts(1, 0), WidgetCounts.from(withMessage))
        val withHelper = state(
            """{
              "bots":[{"id":"b1","name":"Ada","status":"needs_you","question":"Tea?"}],
              "tasks":[{"id":"t1","title":"Task","status":"needs_you","botId":"b1"}]
            }""",
        )
        assertEquals(WidgetCounts(1, 0), WidgetCounts.from(withHelper))
        val separate = state(
            """{"tasks":[{"id":"t1","title":"Task","status":"needs_you"},{"id":"t2","title":"Other","status":"needs_you"}]}""",
        )
        assertEquals(WidgetCounts(2, 0), WidgetCounts.from(separate))
    }

    @Test
    fun numbersAbove99ShowNinetyNinePlus() {
        assertEquals("0", WidgetCounts.text(0))
        assertEquals("99", WidgetCounts.text(99))
        assertEquals("99+", WidgetCounts.text(100))
        assertEquals("99+", WidgetCounts(120, 145).waitingText())
        assertEquals("99+", WidgetCounts(120, 145).openText())
        assertNotEquals("120", WidgetCounts(120, 0).waitingText())
    }

    @Test
    fun numbersOlderThanSixHoursAreOld() {
        val now = 10_000_000L
        val sixHours = 6L * 60 * 60 * 1000
        assertFalse(WidgetCounts.isOld(now - sixHours, now))
        assertTrue(WidgetCounts.isOld(now - sixHours - 1, now))
        assertTrue(WidgetSnapshot(1, 2, now - sixHours - 1).isOld(now))
        assertFalse(WidgetSnapshot(1, 2, now - sixHours).isOld(now))
    }

    @Test
    fun theUpdateLabelShowsTimeTodayYesterdayAndTheDateOtherwise() {
        val words = WidgetWords(yesterday = "Yesterday")
        val zone = ZoneOffset.UTC
        val now = java.time.LocalDateTime.of(2026, 1, 15, 15, 30).toInstant(zone).toEpochMilli()
        val todayAt = { hour: Int, minute: Int ->
            java.time.LocalDateTime.of(2026, 1, 15, hour, minute).toInstant(zone).toEpochMilli()
        }
        val dayAt = { day: Int, hour: Int ->
            java.time.LocalDateTime.of(2026, 1, day, hour, 5).toInstant(zone).toEpochMilli()
        }
        assertEquals("14:32", WidgetCounts.updatedText(todayAt(14, 32), now, words, zone, Locale.US))
        assertEquals("08:00", WidgetCounts.updatedText(todayAt(8, 0), now, words, zone, Locale.US))
        assertEquals("Yesterday", WidgetCounts.updatedText(dayAt(14, 0), now, words, zone, Locale.US))
        val oldDate = java.time.LocalDate.of(2026, 1, 12)
            .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.SHORT).withLocale(Locale.US))
        assertEquals(oldDate, WidgetCounts.updatedText(dayAt(12, 0), now, words, zone, Locale.US))
    }

    @Test
    fun aTaskWithItsOwnQuestionIsNotDroppedWhenTheSameHelperHasAnotherQuestion() {
        val state = state(
            """{
              "messages":[{"id":"m1","role":"assistant","text":"Which day?","createdAt":"2026-01-02T08:01:00Z",
                "botId":"b1","answerChoicesPending":true,
                "answerChoices":{"options":[{"id":"c1","label":"Monday"}],"multiple":false}}],
              "tasks":[{"id":"t1","title":"Other question","status":"needs_you","botId":"b1","questionMessageId":"m9"}]
            }""",
        )
        assertEquals(WidgetCounts(2, 0), WidgetCounts.from(state))
        val helperOnly = state(
            """{
              "bots":[{"id":"b1","name":"Ada","status":"needs_you","question":"Tea?"}],
              "tasks":[{"id":"t1","title":"Same helper","status":"needs_you","botId":"b1"}]
            }""",
        )
        assertEquals(WidgetCounts(1, 0), WidgetCounts.from(helperOnly))
    }

    @Test
    fun theStoreKeepsOnlyTwoNumbersAndTheTime() {
        val numbers = WidgetSnapshot(waiting = 2, open = 5, updatedAt = 123_456L)
        assertEquals(2, numbers.counts.waiting)
        assertEquals(5, numbers.counts.open)
        assertEquals("2", numbers.counts.waitingText())
    }
}
