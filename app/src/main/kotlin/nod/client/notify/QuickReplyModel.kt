package nod.client.notify

import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.data.AppSettings
import nod.client.data.SettingsStore
import nod.client.logic.ChatLogic
import nod.client.logic.QuickAction
import nod.client.logic.QuickReplyLogic
import nod.client.logic.QuickRequest
import nod.client.model.Approval
import nod.client.model.ChatMessage
import nod.client.net.ApiException
import nod.client.net.NodApiClient
import nod.client.net.PhoneKey
import nod.client.net.TlsProxyTransport
import nod.client.ts.TailscaleManager
import nod.client.ts.TailscaleStart

/** The quick reply screen's state (ACT-6). It sends only after a tap on Send, Approve or Decline. */
class QuickReplyModel(application: Application) : AndroidViewModel(application) {
    enum class Phase { LOADING, READY, SENDING, DONE, ANSWERED, OPEN_CHAT, UNREACHABLE }

    var request by mutableStateOf<QuickRequest?>(null)
        private set
    var phase by mutableStateOf(Phase.LOADING)
        private set
    var chatName by mutableStateOf("")
        private set
    var last by mutableStateOf<ChatMessage?>(null)
        private set
    var approval by mutableStateOf<Pair<ChatMessage, Approval>?>(null)
        private set
    var text by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
        private set

    /** The owner's choice of theme and colours, once read. */
    var looks by mutableStateOf<AppSettings?>(null)
        private set
    var prepared by mutableStateOf(false)
        private set
    val settingsUnavailable: Boolean get() = prepared && looks == null && testApi == null

    private var threadId: String? = null
    private var clearedAt: String? = null
    private var seenMessageId: String? = null

    /** One id for every try of the same words, so Nod keeps one copy however often Retry is tapped. Other words are another message. */
    private var clientMessageId = ChatLogic.newClientMessageId()
    private var triedWords: String? = null

    private val context get() = getApplication<Application>()

    /** Reads only the local settings before the activity decides whether to show the lock. */
    fun prepare() {
        if (prepared) return
        viewModelScope.launch {
            if (looks == null) looks = withContext(Dispatchers.IO) { runCatching { saved() }.getOrNull() }
            prepared = true
        }
    }

    fun start(next: QuickRequest) {
        if (request != null) return
        request = next
        load(next)
    }

    fun retryLoad() {
        val current = request ?: return
        phase = Phase.LOADING
        load(current)
    }

    private fun load(current: QuickRequest) {
        viewModelScope.launch {
            if (looks == null) looks = withContext(Dispatchers.IO) { runCatching { saved() }.getOrNull() }
            prepared = true
            val outcome = withContext(Dispatchers.IO) { runCatching { read(current) } }
            outcome.fold(
                onSuccess = { loaded ->
                    threadId = loaded.threadId
                    clearedAt = loaded.clearedAt
                    seenMessageId = loaded.seenMessageId
                    chatName = loaded.chatName
                    last = loaded.last
                    approval = loaded.approval
                    phase = loaded.phase
                },
                onFailure = {
                    error = friendly(it)
                    phase = Phase.UNREACHABLE
                },
            )
        }
    }

    private class Loaded(
        val phase: Phase,
        val threadId: String? = null,
        val seenMessageId: String? = null,
        val chatName: String = "",
        val last: ChatMessage? = null,
        val approval: Pair<ChatMessage, Approval>? = null,
        val clearedAt: String? = null,
    )

    /** Reads the chat. Anything that needs more than a short reply goes to the full chat. */
    private fun read(current: QuickRequest): Loaded {
        if (!actionsAllowed()) return Loaded(Phase.OPEN_CHAT)
        val api = api()
        val state = api.state()
        val botId = current.botId
        val messages = if (botId == null) {
            QuickReplyLogic.chatMessages(state.messages, current.chatKey)
        } else {
            api.messages(botId = botId).messages
        }
        val name = if (botId == null) {
            context.getString(R.string.chat_title_nod)
        } else {
            state.bots.firstOrNull { it.id == botId }?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.quick_helper)
        }
        val seen = messages.lastOrNull { it.isAssistant }?.id
        return when (current.action) {
            QuickAction.REPLY -> if (QuickReplyLogic.needsFullChat(messages)) {
                Loaded(Phase.OPEN_CHAT)
            } else {
                Loaded(Phase.READY, state.threadId, seen, name, last = QuickReplyLogic.lastAnswer(messages), clearedAt = state.chatClearedAt)
            }
            QuickAction.APPROVE, QuickAction.DECLINE -> {
                val found = QuickReplyLogic.approvalIn(messages, current.itemId)
                val phase = if (found == null || !ChatLogic.canAnswer(found.second)) Phase.ANSWERED else Phase.READY
                Loaded(phase, state.threadId, seen, name, approval = found, clearedAt = state.chatClearedAt)
            }
        }
    }

    fun type(words: String) {
        // Changed words are not another try of the ones that failed.
        if (words != text) error = null
        text = words
    }

    /** Send. A command or a code goes to the full chat instead (ACT-6, ACT-9). */
    fun send() {
        val current = request ?: return
        val words = text.trim()
        if (phase != Phase.READY || current.action != QuickAction.REPLY || words.isEmpty()) return
        if (!QuickReplyLogic.sendsHere(words)) {
            phase = Phase.OPEN_CHAT
            return
        }
        if (triedWords != null && triedWords != words) clientMessageId = ChatLogic.newClientMessageId()
        triedWords = words
        phase = Phase.SENDING
        error = null
        val thread = threadId
        val cleared = clearedAt
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val api = api()
                    try {
                        sendText(api, current, words, thread, cleared)
                        null
                    } catch (failure: ApiException) {
                        // A conversation that was reset elsewhere has a new id, a cleared one a new mark. The words were meant for the old
                        // one, so the owner reads that first and taps Send once more (ACT-10).
                        if (failure.status !in setOf(400, 409)) throw failure
                        read(current).takeIf { it.threadId != null && (it.threadId != thread || current.botId == null && it.clearedAt != cleared) } ?: throw failure
                    }
                }
            }
            outcome.fold(
                onSuccess = { moved ->
                    if (moved == null) {
                        finished(current)
                    } else {
                        threadId = moved.threadId
                        clearedAt = moved.clearedAt
                        seenMessageId = moved.seenMessageId
                        last = moved.last
                        error = context.getString(if (moved.threadId == thread) R.string.quick_chat_cleared else R.string.quick_new_chat)
                        phase = Phase.READY
                    }
                },
                onFailure = {
                    error = friendly(it)
                    phase = Phase.READY
                },
            )
        }
    }

    private fun sendText(api: NodApiClient, current: QuickRequest, words: String, thread: String?, cleared: String?) {
        api.sendText(
            text = words,
            threadId = thread,
            botId = current.botId,
            seenMessageId = seenMessageId,
            clientMessageId = clientMessageId,
            clearedAt = cleared,
        )
    }

    /** The owner's answer to the approval, after a tap on its button in this window. */
    fun decide(approved: Boolean) {
        val current = request ?: return
        val (message, found) = approval ?: return
        if (phase != Phase.READY || !ChatLogic.canAnswer(found)) return
        phase = Phase.SENDING
        error = null
        val thread = threadId
        val cleared = clearedAt
        val seen = seenMessageId ?: message.id
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    api().sendApprovalAnswer(
                        approval = found,
                        approved = approved,
                        messageId = message.id,
                        threadId = thread,
                        botId = current.botId,
                        seenMessageId = seen,
                        clearedAt = cleared,
                    )
                }
            }
            outcome.fold(
                onSuccess = { finished(current) },
                onFailure = { failure ->
                    // Answered elsewhere meanwhile: say so rather than offer the buttons again.
                    val still = withContext(Dispatchers.IO) { runCatching { stillOpen(current) }.getOrDefault(true) }
                    if (!still) {
                        phase = Phase.ANSWERED
                    } else {
                        error = friendly(failure)
                        phase = Phase.READY
                    }
                },
            )
        }
    }

    private fun stillOpen(current: QuickRequest): Boolean {
        val api = api()
        val botId = current.botId
        val messages = if (botId == null) {
            QuickReplyLogic.chatMessages(api.state().messages, current.chatKey)
        } else {
            api.messages(botId = botId).messages
        }
        return QuickReplyLogic.approvalIn(messages, current.itemId)?.second?.let(ChatLogic::canAnswer) == true
    }

    private suspend fun finished(current: QuickRequest) {
        withContext(Dispatchers.IO) { runCatching { NotificationPoster.clearChat(context, current.chatKey) } }
        phase = Phase.DONE
    }

    fun openChat() {
        phase = Phase.OPEN_CHAT
    }

    /** The owner can turn the buttons off. One that was already posted then opens the full chat. */
    private fun actionsAllowed(): Boolean {
        val stand = testApi != null
        val settings = saved() ?: return stand
        return (stand || settings.isValid()) && settings.notificationActions
    }

    private fun saved(): AppSettings? = if (testApi != null) testSettings else SettingsStore(context).load()

    private fun api(): NodApiClient {
        testApi?.let { return it }
        val settings = SettingsStore(context).load()?.takeIf { it.isValid() }
            ?: throw QuickException(context.getString(R.string.not_configured))
        val host = settings.serverHost ?: throw QuickException(context.getString(R.string.not_configured))
        val started = TailscaleManager.ensureStarted(context, settings)
        if (started !is TailscaleStart.Running) throw QuickException(context.getString(R.string.error_unreachable))
        return NodApiClient(TlsProxyTransport(host, started.proxyPort, started.credential, READ_TIMEOUT_MS), settings.token)
    }

    /** Aligned with NodController.friendly: a revoked phone key's 401 wins over the door's English text (L2). */
    internal fun friendly(error: Throwable): String = when (error) {
        is QuickException -> error.message.orEmpty()
        is ApiException -> if (error.status == 401 && PhoneKey.isKey(looks?.token ?: testSettings?.token.orEmpty())) {
            context.getString(R.string.error_phone_key)
        } else if (error.fromNod) {
            error.message.orEmpty()
        } else {
            context.getString(
                when (error.status) {
                    0 -> R.string.error_unreachable
                    200 -> R.string.error_unreadable
                    401 -> R.string.error_token
                    403 -> R.string.error_forbidden
                    404 -> R.string.error_not_found
                    409 -> R.string.error_conflict
                    413 -> R.string.attachment_too_large
                    429 -> R.string.error_too_many
                    503 -> R.string.error_not_ready
                    else -> R.string.error_server
                },
            )
        }
        else -> context.getString(R.string.error_unreachable)
    }

    private class QuickException(message: String) : Exception(message)

    companion object {
        private const val READ_TIMEOUT_MS = 45_000

        /** Stands in for the server in tests. */
        @VisibleForTesting
        @Volatile
        internal var testApi: NodApiClient? = null

        /** The settings the tests stand in, with [testApi]. */
        @VisibleForTesting
        @Volatile
        internal var testSettings: AppSettings? = null
    }
}
