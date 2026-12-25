package nod.client

import nod.client.logic.chatDisplayItems
import nod.client.logic.chatListItems
import nod.client.logic.chatListTime
import nod.client.logic.isChatAtBottom
import nod.client.logic.shouldShowJumpToLatest
import nod.client.model.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

class ChatListLogicTest {
    private val today = LocalDate.of(2026, 12, 18)
    private val zone = ZoneOffset.UTC
    private val locale = Locale.US

    private fun message(id: String, createdAt: String, text: String = "Message $id") = ChatMessage(
        id = id,
        role = "assistant",
        text = text,
        createdAt = createdAt,
        turnId = null,
        botId = null,
        approval = null,
        answerChoicesPending = false,
        interactionOpen = false,
    )

    private fun display(messages: List<ChatMessage>) = chatDisplayItems(
        messages = messages,
        todayLabel = "Today",
        yesterdayLabel = "Yesterday",
        today = today,
        zone = zone,
        locale = locale,
    )

    @Test
    fun emptyListProducesNoItems() {
        assertTrue(display(emptyList()).isEmpty())
        assertTrue(chatListItems(emptyList(), "Today", "Yesterday", today, zone, locale).isEmpty())
    }

    @Test
    fun singleMessageIsTheNewestAndHasItsDayLabel() {
        val items = display(listOf(message("only", "2026-12-18T09:05:00Z")))

        assertEquals(1, items.size)
        assertEquals("only", items[0].message.id)
        assertEquals("Today", items[0].dayLabel)
        assertTrue(items[0].time.isNotBlank())
    }

    @Test
    fun displayOrderIsNewestFirstAndDateSeparatorsStayWithTheirDay() {
        val messages = listOf(
            message("dec16-a", "2026-12-16T08:00:00Z"),
            message("dec16-b", "2026-12-16T09:00:00Z"),
            message("yesterday-a", "2026-12-17T10:00:00Z"),
            message("today-a", "2026-12-18T11:00:00Z"),
            message("today-b", "2026-12-18T12:00:00Z"),
        )

        val chronological = chatListItems(messages, "Today", "Yesterday", today, zone, locale)
        val shown = display(messages)

        assertEquals(listOf("dec16-a", "dec16-b", "yesterday-a", "today-a", "today-b"), chronological.map { it.message.id })
        assertEquals(listOf("today-b", "today-a", "yesterday-a", "dec16-b", "dec16-a"), shown.map { it.message.id })
        assertEquals(chronological.asReversed(), shown)

        // Drawn with reverseLayout = true, the visual top-to-bottom order is shown.reversed().
        val visual = shown.reversed()
        assertEquals(chronological, visual)
        assertEquals(listOf("dec16-a", "dec16-b", "yesterday-a", "today-a", "today-b"), visual.map { it.message.id })
        assertEquals(3, visual.count { it.dayLabel != null })
        assertNotNull(visual[0].dayLabel)
        assertEquals("Yesterday", visual[2].dayLabel)
        assertEquals("Today", visual[3].dayLabel)
        assertNull(visual[1].dayLabel)
        assertNull(visual[4].dayLabel)
    }

    @Test
    fun longConversationReversesWithoutLosingSeparators() {
        val messages = buildList {
            for (i in 1..30) {
                add(message("y-$i", "2026-12-17T10:${"%02d".format(i % 60)}:00Z", "Yesterday $i"))
            }
            for (i in 1..30) {
                add(message("t-$i", "2026-12-18T10:${"%02d".format(i % 60)}:00Z", "Today $i"))
            }
        }

        val shown = display(messages)

        assertEquals(60, shown.size)
        assertEquals("t-30", shown.first().message.id)
        assertEquals("y-1", shown.last().message.id)
        assertEquals(2, shown.count { it.dayLabel != null })
        val visual = shown.reversed()
        assertEquals("y-1", visual.first().message.id)
        assertEquals("t-30", visual.last().message.id)
        assertEquals("Yesterday", visual.first().dayLabel)
        assertEquals("Today", visual[30].dayLabel)
        assertEquals(2, visual.count { it.dayLabel != null })
        // The separator for each day belongs to that day's first message, not a later one.
        assertEquals("y-1", visual.single { it.dayLabel == "Yesterday" }.message.id)
        assertEquals("t-1", visual.single { it.dayLabel == "Today" }.message.id)
    }

    @Test
    fun chatListTimeFormatsKnownTimestampsAndIgnoresBadOnes() {
        val shown = chatListTime("2026-12-18T09:05:00Z", zone, locale)
        assertTrue(shown.isNotBlank())
        assertEquals("", chatListTime("", zone, locale))
        assertEquals("", chatListTime("not a time", zone, locale))
    }

    @Test
    fun atBottomOnlyAtFirstItemWithoutOffset() {
        assertTrue(isChatAtBottom(0, 0))
        assertFalse(isChatAtBottom(0, 1))
        assertFalse(isChatAtBottom(1, 0))
        assertFalse(isChatAtBottom(3, 40))
    }

    @Test
    fun jumpButtonOnlyShowsWithMessagesAndAwayFromBottom() {
        assertFalse(shouldShowJumpToLatest(false, 0, 0))
        assertFalse(shouldShowJumpToLatest(false, 4, 0))
        assertFalse(shouldShowJumpToLatest(true, 0, 0))
        assertTrue(shouldShowJumpToLatest(true, 0, 1))
        assertTrue(shouldShowJumpToLatest(true, 2, 0))
        assertTrue(shouldShowJumpToLatest(true, 5, 120))
    }
}
