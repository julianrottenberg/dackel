package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import nod.client.data.DraftStore
import nod.client.logic.ChatRows
import nod.client.logic.SeenLogic

/** The first unread answer of a visit. [placed] once the list has gone there, or the owner went elsewhere. */
internal data class UnreadPlace(val chatKey: String, val messageId: String, val placed: Boolean = false)

/**
 * Finds the first unread answer when the owner comes to a chat, by opening it or by coming back to the
 * app with it open. Until that is known, nothing in the chat counts as read.
 */
internal class UnreadStart(private val nod: NodController) {
    var place by mutableStateOf<UnreadPlace?>(null)
        private set

    /** The chat whose unread answers are still being looked for. */
    private var looking by mutableStateOf<String?>(null)
    private var visited: String? = null
    private var bot: String? = null

    /** Nod's state is newer than the moment the app came to the screen. */
    private var fresh = false

    /** Nod does not answer. What is here can be read and counts, and the search goes on once Nod is back. */
    private var stalled by mutableStateOf(false)
    private var olderPages = 0
    private var refreshes = 0

    /** Nothing in this chat may be marked as read, and the list must not jump to its end. */
    fun holds(chatKey: String): Boolean = looking == chatKey && !(stalled && !isBehind(chatKey)) || goesTo(chatKey) != null

    /** Where the list still has to go. */
    fun goesTo(chatKey: String): String? = place?.takeIf { it.chatKey == chatKey && !it.placed }?.messageId

    /** The chat is on the screen. Turning the phone, or a picture opened from it, is no new visit. */
    fun arrived(botId: String?) {
        val key = DraftStore.chatKey(botId)
        if (visited == key) return
        visited = key
        bot = botId
        if (nod.settings?.unreadFirst != true) return
        looking = key
        olderPages = 0
        refreshes = 0
        if (fresh || stalled) look()
    }

    fun refreshFailed() {
        stalled = true
        look()
    }

    fun refreshed() {
        fresh = true
        stalled = false
        refreshes++
        look()
    }

    /** After a failure the search ends with what is here. */
    fun olderLoaded(worked: Boolean) {
        if (!worked) olderPages = MOST_PAGES
        look()
    }

    /** The owner moved the list, wrote something, or the list has arrived. */
    fun settle(chatKey: String) {
        if (looking == chatKey) looking = null
        place = place?.let { if (it.chatKey == chatKey) it.copy(placed = true) else it }
    }

    /** Another page. A chat below it keeps its place. */
    fun moved(stack: List<Route>) {
        val key = visited ?: return
        if (stack.none { it is Route.Chat && it.messageId == null && DraftStore.chatKey(it.botId) == key }) forget()
    }

    /** The app left the screen. The next visit looks again. */
    fun left() {
        fresh = false
        stalled = false
        forget()
    }

    private fun forget() {
        visited = null
        bot = null
        looking = null
        place = null
    }

    /** The page of a chat ends before the newest answer the chat list knows of. */
    private fun isBehind(key: String): Boolean =
        SeenLogic.isNew(nod.latestAnswerAt(key), nod.pages[key]?.messages?.lastOrNull { it.isAssistant }?.createdAt)

    private fun look() {
        val key = looking ?: return
        if (nod.storedChatsAt != null) return
        val page = nod.pages[key] ?: return
        // As the list shows them, or the place could be a message that has no row of its own.
        val messages = ChatRows.collapseScreenshots(nod.messagesOf(bot)?.messages.orEmpty())
        // A helper's page may be older than the chat list. The second refresh of a visit has brought it.
        if (refreshes < 2 && isBehind(key)) return
        val seen = nod.seenIn(key)
        val first = SeenLogic.firstUnread(messages, seen)
        val before = messages.indexOf(first)
        if (first != null && page.hasMore && messages.take(before).none { it.isAssistant } && olderPages < MOST_PAGES) {
            olderPages++
            // Its end calls olderLoaded, also when an earlier one is still running.
            if (nod.loadOlder(bot, quiet = true)) return
        }
        if (first == null && stalled) return
        looking = null
        // A chat that was never looked at has no place to go on from, unless all of it is here.
        place = first?.takeIf { seen != null || !page.hasMore }?.let { UnreadPlace(key, it.id) }
    }

    private companion object {
        const val MOST_PAGES = 4
    }
}
