package nod.client.widget

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import nod.client.logic.AskLogic
import nod.client.logic.TaskGroup
import nod.client.logic.TaskLogic
import nod.client.model.AppState

/** The words for yesterday that the widget writes itself. */
data class WidgetWords(val yesterday: String)

/** The two numbers the widget shows. Nothing from Nod's chats goes in here. */
data class WidgetCounts(val waiting: Int, val open: Int) {
    fun waitingText(): String = text(waiting)

    fun openText(): String = text(open)

    companion object {
        const val MAX_SHOWN = 99
        const val OLD_AFTER_MILLIS = 6L * 60 * 60 * 1000
        const val UPDATE_AFTER_MILLIS = 15L * 60 * 1000

        fun from(state: AppState): WidgetCounts {
            val asks = AskLogic.openAsks(state)
            val messageAsks = asks.mapNotNull { ask -> ask.messageId.takeIf { it.isNotBlank() } }.toSet()
            // Only a helper ask without a message id is matched by the helper alone.
            val botAsks = asks
                .filter { it.messageId.isBlank() }
                .mapNotNull { it.botId?.takeIf(String::isNotBlank) }
                .toSet()
            val extraAsks = state.tasks.count { task ->
                if (TaskLogic.groupOf(task) != TaskGroup.NEEDS_YOU) {
                    false
                } else {
                    val ids = listOfNotNull(task.questionMessageId, task.messageId).filter { it.isNotBlank() }
                    if (ids.isNotEmpty()) {
                        ids.none { it in messageAsks }
                    } else {
                        val botId = task.botId?.takeIf { it.isNotBlank() }
                        botId == null || botId !in botAsks
                    }
                }
            }
            val open = state.tasks.count { task ->
                when (TaskLogic.groupOf(task)) {
                    TaskGroup.WORKING, TaskGroup.WAITING -> true
                    else -> false
                }
            }
            return WidgetCounts(asks.size + extraAsks, open)
        }

        fun text(value: Int): String = if (value > MAX_SHOWN) "$MAX_SHOWN+" else value.toString()

        fun isOld(updatedAt: Long, now: Long): Boolean = now - updatedAt > OLD_AFTER_MILLIS

        /** The time today, "Yesterday", or the date. */
        fun updatedText(
            updatedAt: Long,
            now: Long,
            words: WidgetWords,
            zone: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
        ): String {
            val at = Instant.ofEpochMilli(updatedAt).atZone(zone)
            val date = at.toLocalDate()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            return when {
                date == today -> at.format(DateTimeFormatter.ofPattern("HH:mm", locale))
                date == today.minusDays(1) -> words.yesterday
                else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale))
            }
        }
    }
}

/** What the widget store keeps: only the two numbers and when they were last refreshed. */
data class WidgetSnapshot(val waiting: Int, val open: Int, val updatedAt: Long) {
    val counts: WidgetCounts get() = WidgetCounts(waiting, open)

    fun waitingText(): String = WidgetCounts.text(waiting)

    fun openText(): String = WidgetCounts.text(open)

    fun isOld(now: Long): Boolean = WidgetCounts.isOld(updatedAt, now)
}
