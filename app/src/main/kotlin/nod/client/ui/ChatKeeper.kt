package nod.client.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import nod.client.data.ChatArchive
import nod.client.data.DraftStore
import nod.client.model.Bot
import nod.client.net.NodApiClient
import org.json.JSONArray
import org.json.JSONObject

/** Keeps the chats on the phone while the owner wants that (DAT-9): what is written, when, and when it goes. */
class ChatKeeper internal constructor(
    private val nod: NodController,
    context: Context,
    private val standIn: () -> ChatArchive?,
) {
    /** Nod's newest answer and the chats fetched since the last write. */
    private data class Write(val state: JSONObject, val pages: Map<String, JSONArray>)

    private val store = ChatArchive(context)
    internal val archive get() = standIn() ?: store
    private var job: Job? = null
    private var pending: Write? = null
    private var writtenAt = 0L

    /** Counts up when stored chats are taken away, so nothing that was on its way brings them back. */
    private var round = 0
    private var newest: JSONObject? = null

    /** Per helper the answer its chat was last fetched for. One without a storable answer is not asked for again. */
    private val fetched = HashMap<String, String>()
    private val helperLock = Mutex()

    internal fun queue(state: JSONObject, pages: Map<String, JSONArray>) {
        if (nod.sampleMode || nod.settings?.keepChats != true) return
        newest = state
        pending = Write(state, pending?.pages.orEmpty() + pages)
        job?.cancel()
        job = nod.viewModelScope.launch {
            delay((writtenAt + WRITE_GAP_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            flush()
        }
    }

    /** Hands the waiting write to the disk thread, where it comes before any later deletion. */
    internal fun flush() {
        val write = pending ?: return
        pending = null
        job?.cancel()
        writtenAt = SystemClock.elapsedRealtime()
        nod.diskScope.launch { runCatching { archive.save(write.state, write.pages) } }
    }

    private fun dropWork() {
        round++
        job?.cancel()
        pending = null
        newest = null
        // A chat whose write was dropped has to be fetched again. For the others the files say what is there.
        fetched.clear()
    }

    internal fun clear() {
        if (nod.sampleMode) return
        dropWork()
        nod.diskScope.launch { archive.delete() }
    }

    internal fun clearMain() {
        if (nod.sampleMode) return
        dropWork()
        nod.diskScope.launch { archive.clearMain() }
    }

    /** The chats with helpers come page by page, so the ones with a new answer are fetched for the archive. */
    internal fun fetchHelpers(api: NodApiClient, bots: List<Bot>) {
        if (nod.sampleMode || nod.settings?.keepChats != true) return
        val mine = round
        val news = bots.filter { it.latestReplyAt.isNotBlank() && fetched[it.id] != it.latestReplyAt }
        if (news.isEmpty()) return
        nod.viewModelScope.launch {
            if (!helperLock.tryLock()) return@launch
            try {
                val found = HashMap<String, JSONArray>()
                var asked = 0
                for (bot in news) {
                    if (asked == MAX_HELPERS || mine != round) break
                    val stored = withContext(Dispatchers.IO) { runCatching { archive.newestAnswerAt(bot.id) }.getOrNull() }
                    if (stored == null || bot.latestReplyAt > stored) {
                        asked++
                        // Without an answer from Nod the next refresh tries again.
                        val page = nod.guarded { nod.helperPage(api, bot.id) }.getOrElse { break }
                        page?.let { found[DraftStore.chatKey(bot.id)] = it.messages }
                    }
                    if (mine == round) fetched[bot.id] = bot.latestReplyAt
                }
                val state = newest
                if (found.isNotEmpty() && mine == round && state != null) queue(state, found)
            } finally {
                helperLock.unlock()
            }
        }
    }

    private companion object {
        const val WRITE_GAP_MS = 10_000L
        const val MAX_HELPERS = 5
    }
}
