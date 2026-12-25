package nod.client.logic

import nod.client.model.ChatMessage
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

data class ChatListItem(val message: ChatMessage, val time: String, val dayLabel: String?)

/**
 * A reverseLayout chat list is at its newest message when its first visible item is item 0
 * with no scroll offset. Item 0 is the newest message because the display list is reversed.
 */
fun isChatAtBottom(firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

fun shouldShowJumpToLatest(
    hasMessages: Boolean,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean = hasMessages && !isChatAtBottom(firstVisibleItemIndex, firstVisibleItemScrollOffset)

/**
 * Messages in chronological order, each day's separator attached to the first message of that day.
 */
fun chatListItems(
    messages: List<ChatMessage>,
    todayLabel: String,
    yesterdayLabel: String,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    twentyFour: Boolean? = null,
): List<ChatListItem> {
    val yesterday = today.minusDays(1)
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    val timeFormat = timeFormat(locale, twentyFour)
    var lastDate: LocalDate? = null
    val items = ArrayList<ChatListItem>(messages.size)
    for (message in messages) {
        val timestamp = parseTimestamp(message.createdAt, zone)
        val date = timestamp?.toLocalDate()
        val dayLabel = if (date != null && date != lastDate) {
            lastDate = date
            when (date) {
                today -> todayLabel
                yesterday -> yesterdayLabel
                else -> dateFormat.format(date)
            }
        } else {
            null
        }
        items += ChatListItem(
            message = message,
            time = timestamp?.format(timeFormat).orEmpty(),
            dayLabel = dayLabel,
        )
    }
    return items
}

/**
 * Items for a LazyColumn with reverseLayout = true: newest first, so item 0 sits at the
 * bottom. Reversing the whole item list keeps each day separator above the day's first
 * message once Compose draws the indices from the bottom up.
 */
fun chatDisplayItems(
    messages: List<ChatMessage>,
    todayLabel: String,
    yesterdayLabel: String,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): List<ChatListItem> = chatListItems(
    messages = messages,
    todayLabel = todayLabel,
    yesterdayLabel = yesterdayLabel,
    today = today,
    zone = zone,
    locale = locale,
).reversed()

fun chatListTime(
    raw: String?,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = parseTimestamp(raw, zone)
    ?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    .orEmpty()

private fun parseTimestamp(raw: String?, zone: ZoneId): ZonedDateTime? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        OffsetDateTime.parse(raw).atZoneSameInstant(zone)
    }.recoverCatching {
        Instant.parse(raw).atZone(zone)
    }.getOrNull()
}
