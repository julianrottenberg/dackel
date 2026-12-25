package nod.client.logic

import nod.client.model.ChatMessage

data class MergedMessages(val messages: List<ChatMessage>, val hasMore: Boolean)

/**
 * The server answers a refresh with the newest page only. Pages the owner loaded before stay
 * in front of it, as long as both meet. When they don't, something in between is missing, so
 * only the new page counts.
 */
fun mergeLatestPage(
    shown: List<ChatMessage>,
    shownHasMore: Boolean,
    page: List<ChatMessage>,
    pageHasMore: Boolean,
): MergedMessages {
    val pageIds = page.mapTo(HashSet()) { it.id }
    val overlap = shown.indexOfFirst { it.id.isNotBlank() && it.id in pageIds }
    if (overlap <= 0) return MergedMessages(page, pageHasMore)
    return MergedMessages(shown.subList(0, overlap) + page, shownHasMore)
}
