package nod.client.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import nod.client.R
import nod.client.data.AppSettings
import nod.client.data.AttachmentFiles
import nod.client.data.ChatArchive
import nod.client.data.ChatTextSize
import nod.client.data.ColorChoice
import nod.client.data.DraftStore
import nod.client.data.LockAfter
import nod.client.data.NotificationContent
import nod.client.data.NotificationMode
import nod.client.data.OutboxStore
import nod.client.data.OutgoingFiles
import nod.client.data.PhotoSanitizer
import nod.client.data.ReadingSpeed
import nod.client.data.SeenStore
import nod.client.data.SettingsStore
import nod.client.data.ShareStaging
import nod.client.data.StartPage
import nod.client.data.StoredChats
import nod.client.data.ThemeChoice
import nod.client.data.VoiceFile
import nod.client.data.validHostname
import nod.client.logic.PendingShare
import nod.client.logic.QuickReplyLogic
import nod.client.logic.ShareLogic
import nod.client.logic.SharedItems
import nod.client.logic.ShortcutRequest
import nod.client.logic.StagedFile
import nod.client.logic.FoundEverywhere
import nod.client.logic.SearchLogic
import nod.client.logic.ActivityLogic
import nod.client.logic.AppLogic
import nod.client.logic.ArtifactBrowserLogic
import nod.client.logic.AttachmentLogic
import nod.client.logic.ChatLogic
import nod.client.logic.ChatUiLogic
import nod.client.logic.ConnectionLogic
import nod.client.logic.ConnectionState
import nod.client.logic.EmptyFileException
import nod.client.logic.LiveEvent
import nod.client.logic.LiveState
import nod.client.logic.LiveStream
import nod.client.logic.Outbox
import nod.client.logic.SecondLook
import nod.client.logic.OutgoingMessage
import nod.client.logic.OwnPage
import nod.client.logic.OwnPageLink
import nod.client.logic.OwnPages
import nod.client.logic.QuestionAnswer
import nod.client.logic.SeenLogic
import nod.client.logic.SpokenLanguage
import nod.client.logic.SpokenText
import nod.client.logic.UploadedAttachment
import nod.client.logic.mergeLatestPage
import nod.client.markdown.artifactTarget
import nod.client.model.Activity
import nod.client.model.AppState
import nod.client.model.Artifact
import nod.client.model.ChatMessage
import nod.client.model.MessagePage
import nod.client.model.MessageReaction
import nod.client.model.ModelParser
import nod.client.model.ScheduleIdea
import nod.client.model.ServerInfo
import nod.client.notify.LiveTask
import nod.client.logic.TaskTap
import nod.client.net.ApiException
import nod.client.net.NodApiClient
import nod.client.net.NetCall
import nod.client.net.PhoneKey
import nod.client.net.Tunnels
import nod.client.net.WAY_REFUSED
import nod.client.net.RawMessagePage
import nod.client.net.TlsProxyTransport
import nod.client.notify.SignInAlert
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationScheduler
import nod.client.ts.NetworkWatch
import nod.client.ts.TailscaleManager
import nod.client.ts.TailscaleNode
import nod.client.ts.TailscaleStart
import nod.client.widget.NodWidget
import org.json.JSONArray
import org.json.JSONObject

/** [error] says why there is nothing to show. */
data class ChatPage(val messages: List<ChatMessage>, val hasMore: Boolean, val error: String? = null)

private data class InitialData(
    val settings: AppSettings,
    val seen: Map<String, String>,
    val outbox: List<OutgoingMessage>,
    val stored: StoredChats?,
)

/** Messages that waited, and what happened since. */
data class StillSend(val messages: List<OutgoingMessage>, val look: SecondLook)

data class ReplyTarget(val messageId: String, val quote: String)

enum class UploadState { UPLOADING, READY, FAILED }

/** A file in the composer that has not been sent yet. */
data class PendingUpload(
    val localId: String,
    val chatKey: String,
    val name: String,
    val state: UploadState = UploadState.UPLOADING,
    val uploaded: UploadedAttachment? = null,
    val error: String? = null,
    /** The encrypted copy on the phone, until Nod has the file. With it the file can be sent again. */
    val source: StagedFile? = null,
)

/**
 * Everything the screens show and do. It lives as long as the app is open, so turning the
 * phone, changing the theme or a screen change loses nothing.
 */
class NodController(application: Application) : AndroidViewModel(application) {
    private val context: Context get() = getApplication<Application>()
    private val store = SettingsStore(application)
    internal var writeSettings: (AppSettings) -> Unit = store::save
    @VisibleForTesting
    internal var drafts = DraftStore(application)
    private val seenStore = SeenStore(application)
    private val outboxStore = OutboxStore(application)
    private val diskDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    internal val diskScope = CoroutineScope(SupervisorJob() + diskDispatcher)
    internal val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshLock = Mutex()
    private val sendLock = Mutex()
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)
    private val urgent = AtomicBoolean()
    private val draftJobs = HashMap<String, Job>()
    private val delivered = HashSet<String>()
    @Volatile private var streaming = false

    /** The open event stream. It reads from the network it began on. */
    @Volatile private var streamCall: NetCall? = null
    private var seenLoaded = false

    /** Counts the servers this app was set up with, so an answer of the last one is not shown for the next. */
    private var serverRound = 0
    private var liveAnswered = false

    @VisibleForTesting
    internal var testApi: NodApiClient? = null

    /** For tests that tell one server from another. */
    @VisibleForTesting
    internal var testApiFor: ((AppSettings) -> NodApiClient)? = null

    @VisibleForTesting
    internal var testArchive: ChatArchive? = null

    internal var node: TailscaleNode = TailscaleManager

    /** What helpers that work for Nod's chat ask, by the id of the message in the helper's chat. */
    var helperAsks by mutableStateOf<Map<String, HelperAsk>>(emptyMap())
        internal set

    /** The chats on the screen come from the phone, as of this time. Null once Nod has answered. */
    var storedChatsAt by mutableStateOf<String?>(null)
        internal set

    var settings by mutableStateOf<AppSettings?>(null)
    var stack by mutableStateOf<List<Route>>(listOf(Route.Chats))
        private set
    val route: Route get() = stack.last()

    var connectionState by mutableStateOf<ConnectionState>(ConnectionState.NotSetUp)
    var loginUrl by mutableStateOf("")
    var tagError by mutableStateOf<String?>(null)
    var nodeRunning by mutableStateOf(false)
    var nodeTagged by mutableStateOf(false)
    var connecting by mutableStateOf(false)

    /** Another computer answers under Nod's name. The app does not talk to it (NET-8). */
    var peerChanged by mutableStateOf(false)
        internal set

    /** When this phone's Tailscale sign-in runs out, as RFC 3339, or empty. */
    var signInExpiry by mutableStateOf("")
        private set

    var appState by mutableStateOf<AppState?>(null)
    var pages by mutableStateOf<Map<String, ChatPage>>(emptyMap())
    var live by mutableStateOf(LiveState())
    var activity by mutableStateOf<List<Activity>>(emptyList())
    var outbox by mutableStateOf<List<OutgoingMessage>>(emptyList())
    var uploads by mutableStateOf<List<PendingUpload>>(emptyList())
    /** Names of files that were in a message when Android ended the app. Their copies are gone. */
    val lostFiles = mutableStateMapOf<String, List<String>>()
    val inputs = mutableStateMapOf<String, String>()
    val replies = mutableStateMapOf<String, ReplyTarget>()

    /**
     * Words typed outside the composer. They live here and not in the saved state of a screen,
     * which Android keeps outside the app.
     */
    val begunAnswers = mutableStateMapOf<String, BegunAnswer>()
    var searchText by mutableStateOf("")
    var filesText by mutableStateOf("")
    private var seen by mutableStateOf<Map<String, String>>(emptyMap())
    private var dismissedIds by mutableStateOf<Set<String>>(emptySet())

    /** Cards whose answer is on its way. */
    var answering by mutableStateOf<Set<String>>(emptySet())
    var stopping by mutableStateOf<Set<String>>(emptySet())
    var loadingOlder by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var canRecord by mutableStateOf(false)

    /** One sentence for the bar at the bottom, shown once. */
    var notice by mutableStateOf<String?>(null)

    /** For tests: the speech engine the reader uses instead of the phone's. */
    internal var speechEngines: ((SpeechEngine.Listener) -> SpeechEngine)? = null

    internal val reader = ReadAloud(
        context = context,
        onNotice = { notice = text(it) },
        engineFactory = { listener ->
            speechEngines?.invoke(listener) ?: if (settings?.aloudOnline == true) {
                OnlineSpeech(listener, { settings?.let { it.aloudProvider to it.aloudAccount } }, onlineVoice.client)
            } else {
                AndroidSpeechEngine(context, listener, settings?.aloudEngine.orEmpty())
            }
        },
        choice = {
            settings?.let {
                SpeechChoice(mapOf(SpokenLanguage.GERMAN to it.aloudGerman, SpokenLanguage.ENGLISH to it.aloudEnglish), it.aloudSpeed.rate)
            } ?: SpeechChoice()
        },
    )
    internal val reading: Reading? get() = reader.reading

    /** Setting up the service that reads aloud over the internet. */
    internal val onlineVoice = OnlineVoice(this)

    var files by mutableStateOf<List<Artifact>?>(null)

    val library = NodFiles(this, application)
    val shareOut = ShareOut(this, application)
    val work = NodWork(this)
    val voice = NodVoice(this, application)
    val talk = NodTalk(this)
    internal val keeper = ChatKeeper(this, application) { testArchive }

    /** Nod's own browser, for the page that shows it. */
    val browser = NodBrowser(this)

    /** Memory, vault, apps, channels and usage. */
    val setup = NodSetup(this)
    val camera = NodCamera(this, application)

    /** Pending camera and picker results survive activity recreation and the lock cover. */
    internal val handovers = Handovers(this)

    /** The connection form, and what comes of it. */
    val connection = NodConnection(this)

    /** What another app shared, and its page. */
    val sharing = NodShare(this)

    /** What a notification, a shortcut or a share asked for. It waits here for the unlock, also when the phone turns. */
    var requestedChat by mutableStateOf<String?>(null)

    /** The task whose live notification was tapped. */
    var requestedTask by mutableStateOf<TaskTap?>(null)
    var requestedShortcut by mutableStateOf<ShortcutRequest?>(null)
    var requestedShare by mutableStateOf<SharedItems?>(null)

    /** The page that makes or changes a schedule. */
    val scheduleEditor = ScheduleEditor(this)

    var serverInfo by mutableStateOf<ServerInfo?>(null)
    var serverInfoLoading by mutableStateOf(false)
    var serverInfoError by mutableStateOf<String?>(null)

    /** Made-up data for screenshots and tests. Only debug builds can turn it on. */
    var sampleMode by mutableStateOf(false)

    /** From choosing the offered model until the failed answer is on its way again. */
    var modelSwitching by mutableStateOf(false)
        internal set

    /** The settings are there but could not be read. Nothing that belongs to them is deleted or replaced. */
    @Volatile private var settingsLost = false

    @VisibleForTesting
    internal var clock: () -> Long = System::currentTimeMillis

    init {
        viewModelScope.launch {
            // Tests put their settings and stores in place first.
            yield()
            load()
            // Messages on their way survive the end of the app, as drafts do.
            launch {
                var before = emptySet<String>()
                snapshotFlow { uploads }.collect { all ->
                    val names = all.groupBy({ it.chatKey }, { it.name.replace('\n', ' ') })
                    val gone = before - names.keys
                    before = names.keys
                    if (!sampleMode) withContext(diskDispatcher) {
                        runCatching {
                            gone.forEach { drafts.clear(filesKey(it)) }
                            names.forEach { (key, list) -> drafts.save(filesKey(key), list.joinToString("\n")) }
                        }
                    }
                }
            }
            snapshotFlow { outbox }.collect { waiting ->
                if (!sampleMode && !settingsLost) withContext(diskDispatcher) { runCatching { outboxStore.save(waiting.filterNot { QuickReplyLogic.carriesCardData(it.text) }) } }
            }
        }
    }

    private suspend fun load() {
        val initial = withContext(Dispatchers.IO) {
            // What an earlier run could not delete any more. Nothing in memory points to it.
            val waiting = outboxStore.load()
            VoiceFile.purgeRecordings(context, waiting.mapNotNull { it.recording?.voice?.path }.toSet())
            for (leftover in listOf(NodCamera.FOLDER, NodCamera.SEALED, OutgoingFiles.FOLDER, "voice", "attachment-images", "attachments")) {
                File(context.cacheDir, leftover).deleteRecursively()
            }
            // Shared files wait only while their share is open (APP-3).
            runCatching { ShareStaging.purge(context, PendingShare.current()?.files.orEmpty().map { it.sealed.path }.toSet()) }
            val found = store.load()
            val loaded = found ?: AppSettings(hostname = validHostname(null))
            val current = settings ?: loaded
            // A key store that fails once must not cost the owner the chats and the messages that wait.
            if (!sampleMode && settings == null && found == null && store.exists()) {
                settingsLost = true
                return@withContext InitialData(loaded, emptyMap(), emptyList(), null)
            }
            if (!sampleMode && !current.isValid()) runCatching { NodWidget.forget(context) }
            // An earlier run may have died before it could take the chats away.
            if (!sampleMode && !(current.isValid() && current.keepChats)) runCatching { keeper.archive.delete() }
            val stored = if (!sampleMode && current.isValid() && current.keepChats) keeper.archive.load() else null
            InitialData(loaded, seenStore.load(), waiting, stored)
        }
        val loaded = initial.settings
        val current = settings ?: loaded
        // Whether Nod got them is open. If it did, the next refresh takes them away again.
        if (!sampleMode && current.isValid()) outbox = initial.outbox.map { it.copy(error = text(R.string.app_closed)) } + outbox
        if (settings == null) settings = loaded
        if (settingsLost) notice = text(R.string.settings_unreadable)
        initial.stored?.takeIf { appState == null && !liveAnswered }?.let { stored ->
            appState = stored.state
            pages = buildMap {
                put(DraftStore.chatKey(null), ChatPage(stored.state.messages, stored.state.hasEarlierMessages))
                stored.pages.forEach { (key, page) -> put(key, ChatPage(page.messages, page.hasMore)) }
            }
            storedChatsAt = stored.savedAt
            storedClear = stored.clearedAt
        }
        // The owner chose to start in Nod's chat. Back leads to the chat list as always.
        if (!sampleMode && current.isValid() && current.startPage == StartPage.NOD && stack == listOf(Route.Chats)) {
            goTo(listOf(Route.Chats, Route.Chat(null)))
        }
        seen = initial.seen
        seenLoaded = true
        if (sampleMode) return
        nodeRunning = withContext(Dispatchers.IO) { TailscaleManager.statusText() } == "Connected"
        nodeTagged = nodeRunning && withContext(Dispatchers.IO) { TailscaleManager.runningTagged() }
        if (connectionState == ConnectionState.NotSetUp) connectionState = ConnectionLogic.initialState(current.isValid())
    }

    override fun onCleared() {
        voice.recorder?.pause()
        reader.shutdown()
        camera.drop()
        shareOut.drop()
        ioScope.cancel()
        keeper.flush()
        diskScope.launch { diskDispatcher.close() }
        wakeUps.close()
    }

    // Navigation

    fun open(next: Route) {
        if (next == route) return
        val below = stack.indexOf(next)
        goTo(
            when {
                next == Route.Chats -> listOf(next)
                next is Route.Tab -> listOf(Route.Chats, next)
                below >= 0 -> stack.take(below + 1)
                else -> stack + next
            },
        )
        requestRefresh()
    }

    internal fun goTo(next: List<Route>) {
        val form = Route.Page(SettingsPage.CONNECTION)
        if ((form in stack) != (form in next)) connection.resetForm()
        if (next.none { it is Route.Search || it is Route.SearchAll }) searchText = ""
        val leavesShare = Route.Share in stack && Route.Share !in next
        stack = next
        clearAsked = false
        unread.moved(next)
        if (leavesShare) sharing.left()
        setup.left(next)
        scheduleEditor.left(next)
        // The microphone is on only while its clock is on the screen.
        val chat = route as? Route.Chat
        if (chat == null || chat.messageId != null || DraftStore.chatKey(chat.botId) != voice.recordingKey) voice.pauseRecording()
        if (talk.step != null && (chat == null || chat.messageId != null || !talk.isIn(DraftStore.chatKey(chat.botId)))) talk.stop()
        reading?.let { current ->
            if (chat == null || DraftStore.chatKey(chat.botId) != current.chatKey) reader.stop()
        }
    }

    /** The chat page left the screen, such as behind the app lock. Turning the phone does not count. */
    fun stopReadingOnLeave(route: Route.Chat) {
        if (talk.isIn(DraftStore.chatKey(route.botId))) talk.stop()
        if (reading?.chatKey == DraftStore.chatKey(route.botId)) reader.stop()
    }

    /** Reads one answer aloud, stopping whatever was read before. */
    fun readAloud(message: ChatMessage, botId: String?) {
        val spoken = SpokenText.of(message, text(R.string.aloud_code_block)) ?: return
        val speaker = if (botId == null) {
            message.speakerName ?: text(R.string.chat_title_nod)
        } else {
            appState?.bots?.firstOrNull { it.id == botId }?.name?.trim().orEmpty().ifBlank { text(R.string.helper_default) }
        }
        voice.makeRoomForSound()
        reader.start(message.id, DraftStore.chatKey(botId), speaker, spoken)
    }

    fun stopReading() = reader.stop()

    /** The one sound file that may play now. A player that finds another one here pauses. */
    var sounding by mutableStateOf<Any?>(null)

    /** Each speech service has voices of its own, so the ones chosen before no longer count. */
    fun chooseSpeechService(name: String) {
        if (settings?.aloudEngine == name) return
        reader.forgetEngine()
        setHome { it.copy(aloudEngine = name, aloudGerman = "", aloudEnglish = "") }
    }

    internal val speaksGerman: Boolean get() = context.resources.configuration.locales[0].language == "de"

    /** Counts at once, also for what is being read or played. */
    fun setSpeed(speed: ReadingSpeed) {
        if (settings?.aloudSpeed == speed) return
        setHome { it.copy(aloudSpeed = speed) }
        reader.rateChanged()
    }

    /** The phone reads, or a service on the internet does. */
    fun readOnline(online: Boolean) {
        if (settings?.aloudOnline == online) return
        reader.forgetEngine()
        setHome { it.copy(aloudOnline = online) }
    }

    internal fun stopReadingIfGone() {
        val id = reading?.takeIf { it.chatKey != ReadAloud.SAMPLE }?.messageId ?: return
        if (id in dismissedIds || messageWith(id) == null) reader.stop()
    }

    /** When a shortcut asked for the keyboard in Nod's chat; 0 when nobody asks. */
    var composerWanted by mutableStateOf(0L)

    /** When a shortcut asked to record a voice message in Nod's chat; 0 when nobody asks. */
    var voiceWanted by mutableStateOf(0L)

    /** A long press on the app icon. It opens a screen; nothing is sent. */
    fun openShortcut(request: ShortcutRequest) {
        when (request) {
            ShortcutRequest.NEW_MESSAGE -> {
                openChatFromOutside(null)
                composerWanted = System.currentTimeMillis()
            }
            ShortcutRequest.VOICE_MESSAGE -> {
                openChatFromOutside(null)
                voiceWanted = System.currentTimeMillis()
            }
            ShortcutRequest.TASKS -> open(Route.Tasks)
        }
    }

    /** True once for a recent shortcut. A late answer from the server does not start the microphone. */
    fun takeVoiceWish(now: Long = System.currentTimeMillis()): Boolean {
        val asked = voiceWanted
        voiceWanted = 0L
        return asked > 0L && now - asked in 0..VOICE_WISH_MS
    }

    /** From a notification: the chat list lies underneath, so back does what it always does. */
    fun openChatFromOutside(botId: String?) {
        goTo(listOf(Route.Chats, Route.Chat(botId)))
        requestRefresh()
    }

    /** The page of this app that stands for a page of Nod's own web app, such as "/memory". */
    fun ownPage(url: String): OwnPageLink? = OwnPages.of(url, settings?.serverUrl.orEmpty())

    /** Opens a link to a file or a page in Nod here in the app. False for every other link. */
    fun openOwnLink(url: String): Boolean {
        val file = artifactTarget(url)
        val link = if (file == null) ownPage(url) ?: return false else null
        when {
            file != null -> openFile(file)
            link == null -> return false
            link.page == OwnPage.HELPER && link.botId != null -> open(Route.Chat(link.botId))
            link.page == OwnPage.CHAT -> open(Route.Chat(null))
            link.page == OwnPage.PREPARED && link.preparedId != null -> open(Route.Prepared(link.preparedId))
            link.page == OwnPage.TASKS -> open(Route.Tasks)
            link.page == OwnPage.FILES -> open(Route.Files)
            link.page == OwnPage.SETTINGS -> open(Route.Settings)
            link.page == OwnPage.VAULT && link.addCard -> setup.openVaultEntry(null, card = true)
            link.appId != null -> setup.openSetup(link.appId)
            OwnPages.hasScreen(link.page) -> open(Route.Setup(setupPage(link.page)))
            else -> return false
        }
        return true
    }

    private fun setupPage(page: OwnPage): SetupPage = when (page) {
        OwnPage.MEMORY -> SetupPage.MEMORY
        OwnPage.VAULT -> SetupPage.VAULT
        OwnPage.APPS -> SetupPage.APPS
        OwnPage.CHANNELS -> SetupPage.CHANNELS
        OwnPage.USAGE -> SetupPage.USAGE
        OwnPage.MODELS -> SetupPage.MODELS
        OwnPage.NOD_SETTINGS -> SetupPage.NOD
        else -> error("No setup page for $page")
    }

    /** The sign of an app, from the Nod server only. */
    suspend fun loadSign(logo: String): Bitmap? {
        val path = AppLogic.picturePath(logo) ?: return null
        AttachmentImageCache.get(path)?.let { return it }
        if (sampleMode) return null
        return guarded {
            val bytes = runningApi().smallPicture(path)
            library.decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        }.getOrNull()?.also { AttachmentImageCache.put(path, it) }
    }

    /** A link to a file in Nod. Its page loads the rest from the id. */
    fun openFile(id: String) = open(Route.File(Artifact(id = id, name = "", mimeType = "", size = 0L, url = "")))

    /** Another version of what the page shows takes its place, so back leads out of the page. */
    fun replace(next: Route) = goTo(stack.dropLast(1) + next)

    fun back() {
        if (stack.size <= 1) return
        goTo(stack.dropLast(1))
        // The app may have opened on Nod's chat, so the list has not loaded what it shows yet.
        if (route == Route.Chats && work.schedules == null && settings?.homeSchedules == true) requestRefresh()
    }

    // Connection

    /**
     * Keeps the screens current while the app is on screen: the event stream says when
     * something changed, and a slow poll catches what it misses.
     */
    suspend fun stayConnected() = coroutineScope {
        if (sampleMode || settings?.isValid() != true) return@coroutineScope
        launch { listen() }
        var misses = 0
        val moved = AtomicBoolean()
        // From Wi-Fi to mobile data, or out of a tunnel: what was open leads nowhere now.
        val network = NetworkWatch(context) {
            TailscaleManager.networkChanged()
            Tunnels.shared.clear()
            streaming = false
            streamCall?.cancel()
            moved.set(true)
            requestRefresh()
        }
        network.start()
        try {
            while (isActive) {
                urgent.set(false)
                val began = SystemClock.elapsedRealtime()
                refreshNow()
                val connected = connectionState is ConnectionState.Connected
                misses = if (connected || moved.getAndSet(false)) 0 else misses + 1
                val wait = when {
                    connected && streaming -> SLOW_POLL_MS
                    connected -> FAST_POLL_MS
                    connectionState is ConnectionState.NeedsSignIn -> SIGN_IN_POLL_MS
                    else -> FAST_POLL_MS shl misses.coerceAtMost(3)
                }
                withTimeoutOrNull(wait) { wakeUps.receive() }
                delay(SETTLE_MS)
                // While Nod works its stream reports a change many times a second. What the owner does goes first (RES-2).
                val rest = began + RELOAD_GAP_MS - SystemClock.elapsedRealtime()
                if (rest > 0) withTimeoutOrNull(rest) { while (!urgent.get()) wakeUps.receive() }
            }
        } finally {
            network.stop()
        }
    }

    fun requestRefresh() {
        urgent.set(true)
        wakeUps.trySend(Unit)
    }

    /** The owner pulled the list or pressed Retry. */
    fun refreshByHand() {
        if (sampleMode || refreshing) return
        viewModelScope.launch {
            refreshing = true
            refreshNow()
            refreshing = false
        }
    }

    suspend fun refreshNow() {
        if (sampleMode) return
        refreshLock.withLock { refreshOnce() }
        if (wantsSchedules() && connectionState is ConnectionState.Connected) work.loadSchedules()
    }

    /** The tasks page lists schedules, and so does the chat list when the owner asked for them. */
    private fun wantsSchedules(): Boolean = route == Route.Tasks || (route == Route.Chats && settings?.homeSchedules == true)

    private class Loaded(
        val started: TailscaleStart,
        val state: AppState? = null,
        val page: MessagePage? = null,
        val rawState: JSONObject? = null,
        val rawPage: JSONArray? = null,
        val api: NodApiClient? = null,
        val loginUrl: String = "",
    )

    private var askedForKeyAt: Long? = null

    /**
     * Nod's token opens everything and must not stay on the phone. Once Nod has accepted it, the door
     * on the server swaps it for a key of this phone's own. Where that failed, it is asked again after
     * a while, and the connection page says that the phone still holds the token.
     */
    private suspend fun swapToken(used: AppSettings, api: NodApiClient) {
        val now = SystemClock.elapsedRealtime()
        if (PhoneKey.isKey(used.token) || askedForKeyAt?.let { now - it < KEY_RETRY_MS } == true) return
        askedForKeyAt = now
        val key = guarded { api.pair(Build.MODEL) }.getOrNull() ?: return
        val current = settings ?: return
        if (current.serverUrl != used.serverUrl || current.token != used.token) return
        // In memory first, so that another setting changed meanwhile is saved with the key.
        val updated = current.copy(token = key)
        settings = updated
        val kept = write(updated)
        if (kept) {
            PhoneKey.retire(used.token)
        } else {
            settings?.takeIf { it.token == key }?.let { saveSoon(it.copy(token = used.token)) }
            guarded { api.giveBack(key) }
        }
    }

    internal suspend fun <T> withConnection(block: suspend () -> T): T = refreshLock.withLock { block() }

    internal suspend fun refreshOnce() {
        if (connection.pending) return connection.continueSignIn()
        val current = settings ?: return
        if (!current.isValid()) {
            connectionState = ConnectionState.NotSetUp
            return
        }
        if (appState == null && connectionState == ConnectionState.NotSetUp) connectionState = ConnectionState.Connecting
        val botId = (stack.lastOrNull { it is Route.Chat && it.messageId == null } as? Route.Chat)?.botId
        val sentBefore = delivered.toSet()
        val outcome = guarded {
            when (val started = node.start(context, current)) {
                is TailscaleStart.Running -> {
                    val api = apiFor(current, started)
                    val state = api.stateWithRaw()
                    val page = botId?.let { helperPage(api, it) }
                    Loaded(
                        started = started,
                        state = state.state,
                        page = page?.page,
                        rawState = state.json,
                        rawPage = page?.messages,
                        api = api,
                    )
                }
                is TailscaleStart.NeedsLogin ->
                    Loaded(started, loginUrl = started.loginUrl.ifEmpty { node.loginUrl() })
                is TailscaleStart.Failed -> Loaded(started)
            }
        }
        if (settings?.serverUrl != current.serverUrl || settings?.token != current.token) return
        val loaded = outcome.getOrElse {
            peerChanged = isRefused(it) && guarded { node.peerChanged() }.getOrDefault(false)
            connectionState = ConnectionState.Failed(if (peerChanged) text(R.string.error_peer_changed) else friendly(it))
            unread.refreshFailed()
            // Nothing gets through. The sign-in to Tailscale may have run out, which the node knows.
            if (!peerChanged && (it as? ApiException)?.status in setOf(null, 0)) {
                (guarded { node.recheck(context, current) }.getOrNull() as? TailscaleStart.NeedsLogin)?.let { asks -> showSignIn(asks) }
            }
            return
        }
        peerChanged = false
        applyStartState(loaded.started)
        when (val started = loaded.started) {
            is TailscaleStart.Running -> {
                pin(started)
                val state = loaded.state ?: return
                show(state, botId, loaded.page, sentBefore)
                loaded.rawState?.let { raw ->
                    val archivePages = if (botId != null && loaded.rawPage != null) {
                        mapOf(DraftStore.chatKey(botId) to loaded.rawPage)
                    } else {
                        emptyMap()
                    }
                    keeper.queue(raw, archivePages)
                    loaded.api?.let { api -> keeper.fetchHelpers(api, state.bots.filter { it.id != botId }) }
                }
                loginUrl = ""
                connectionState = ConnectionState.Connected
                if (!canRecord) loadSpeech()
                loaded.api?.let(setup.update::check)
                loaded.api?.let { swapToken(current, it) }
            }
            is TailscaleStart.NeedsLogin -> {
                loginUrl = loaded.loginUrl
                connectionState = ConnectionState.NeedsSignIn
                unread.refreshFailed()
            }
            is TailscaleStart.Failed -> {
                unread.refreshFailed()
                loginUrl = ""
                connectionState = ConnectionState.Failed(startMessage(started))
            }
        }
    }

    /** A helper that was deleted meanwhile must not make the whole refresh fail. */
    internal fun helperPage(api: NodApiClient, botId: String): RawMessagePage? = try {
        api.messagesWithRaw(botId = botId)
    } catch (error: ApiException) {
        if (error.status == 404) null else throw error
    }

    internal fun show(state: AppState, botId: String?, page: MessagePage?, sentBefore: Set<String>) {
        liveAnswered = true
        answersSeen++
        storedChatsAt = null
        if (appState != null && appState?.threadId != state.threadId) {
            // A new conversation. Nothing of the old one can be continued or answered.
            pages = emptyMap()
            live = LiveState()
            replies.clear()
        }
        // Named now. From here on a mark that looks like the old one is a real one again, as after a reset.
        if (markBeforeClear != state.chatClearedAt) markBeforeClear = null
        val next = pages.toMutableMap()
        next.merge(null, state.messages, state.hasEarlierMessages)
        if (botId != null && page != null) next.merge(botId, page.messages, page.hasMore)
        val stored = state.messages + page?.messages.orEmpty()
        val byId = stored.associateBy { it.id }
        // A search result shows the same messages, so a card answered there closes there too.
        for ((key, found) in next.toMap()) {
            if (key.startsWith(FOCUS)) next[key] = found.copy(messages = found.messages.map { byId[it.id] ?: it })
        }
        pages = next
        appState = state
        activity = state.activity
        live = LiveStream.settle(live, stored, state.turns, state.chatClearedAt)
        outbox = Outbox.settle(outbox, stored).filterNot { it.clientId in sentBefore }
        delivered -= sentBefore
        if (seenLoaded) {
            val first = SeenLogic.baseline(seen, SeenLogic.latestAnswers(state))
            if (first != seen) rememberSeen(first)
        }
        unread.refreshed()
        stopReadingIfGone()
        val widgetRound = NodWidget.round
        if (!sampleMode) ioScope.launch { NodWidget.update(context, state, round = widgetRound) }
    }

    private fun MutableMap<String, ChatPage>.merge(botId: String?, messages: List<ChatMessage>, hasMore: Boolean) {
        val key = DraftStore.chatKey(botId)
        val shown = this[key]
        val merged = mergeLatestPage(shown?.messages.orEmpty(), shown?.hasMore ?: hasMore, messages, hasMore)
        this[key] = ChatPage(merged.messages, merged.hasMore)
    }

    /** The chats on the phone go, and with them what is on the screen as long as Nod has not answered. */
    private fun clearArchive() {
        if (sampleMode) return
        if (storedChatsAt != null) {
            storedChatsAt = null
            appState = null
            pages = emptyMap()
        }
        keeper.clear()
    }

    /** Reads the event stream while the app is on screen and reconnects when it ends. */
    private suspend fun listen() {
        var short = 0
        while (true) {
            snapshotFlow { connectionState is ConnectionState.Connected }.first { it }
            val began = SystemClock.elapsedRealtime()
            val call = NetCall().also { streamCall = it }
            val wanted = AtomicBoolean(true)
            // A full channel holds the reader back, so a flood waits on the wire and not in memory.
            val events = Channel<LiveEvent>(EVENTS_WAITING)
            // The read blocks, so it runs on its own: leaving the app must not wait for it.
            val reader = ioScope.launch(NetCall.current.asContextElement(call)) {
                try {
                    runningApi().streamEvents({ wanted.get() }) { events.trySendBlocking(LiveStream.parse(it)) }
                } catch (_: Exception) {
                    // The poll below keeps the screens current until the next try.
                } finally {
                    events.close()
                }
            }
            try {
                live = LiveStream.resume(live)
                for (event in events) {
                    streaming = true
                    var next = applyEvent(live, event)
                    while (true) next = applyEvent(next, events.tryReceive().getOrNull() ?: break)
                    live = next
                    delay(LIVE_FRAME_MS)
                }
            } finally {
                streaming = false
                wanted.set(false)
                events.cancel()
                call.cancel()
                reader.cancel()
            }
            // A stream that ends at once again and again is asked for less often.
            short = if (SystemClock.elapsedRealtime() - began < STREAM_SHORT_MS) short + 1 else 0
            delay(STREAM_RETRY_MS shl (short - 1).coerceIn(0, 4))
        }
    }

    private fun applyEvent(state: LiveState, event: LiveEvent): LiveState = when (event) {
        LiveEvent.Refresh -> state.also { wakeUps.trySend(Unit) }
        is LiveEvent.Working -> state.also { activity = event.items }
        is LiveEvent.Delta -> LiveStream.apply(state, event, appState?.threadId.orEmpty())
        LiveEvent.Other -> state
    }

    private fun isRefused(error: Throwable): Boolean = (error as? ApiException)?.code == WAY_REFUSED

    internal suspend fun showSignIn(started: TailscaleStart.NeedsLogin) {
        loginUrl = started.loginUrl.ifEmpty { withContext(Dispatchers.IO) { node.loginUrl() } }
        nodeRunning = false
        connectionState = ConnectionState.NeedsSignIn
    }

    internal suspend fun pin(started: TailscaleStart.Running) {
        val peer = started.peerStableId ?: return
        val current = settings ?: return
        if (current.tailscalePeerId.isNotBlank()) return
        if (withContext(Dispatchers.IO) { node.pin(peer) }) save(current.copy(tailscalePeerId = peer))
    }

    internal fun applyStartState(started: TailscaleStart) {
        val running = started as? TailscaleStart.Running
        nodeRunning = running != null
        nodeTagged = running?.tagged == true
        signInExpiry = running?.keyExpiry.orEmpty()
        if (running != null) SignInAlert.running(context, signInExpiry)
        tagError = (started as? TailscaleStart.Failed)?.takeIf { it.tagRefused }?.message
    }

    internal fun apiFor(
        current: AppSettings,
        started: TailscaleStart.Running,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): NodApiClient {
        (testApiFor?.invoke(current) ?: testApi)?.let { return it }
        val host = current.serverHost ?: throw AppException(text(R.string.invalid_address))
        return NodApiClient(TlsProxyTransport(host, started.proxyPort, started.credential, readTimeoutMs), current.token)
    }

    internal fun runningApi(readTimeoutMs: Int = READ_TIMEOUT_MS): NodApiClient {
        if (testApiFor == null) testApi?.let { return it }
        val current = settings
        if (current == null || !current.isValid()) throw AppException(text(R.string.not_configured))
        val started = node.start(context, current)
        if (started !is TailscaleStart.Running) throw AppException(startMessage(started))
        return apiFor(current, started, readTimeoutMs)
    }

    private suspend fun save(updated: AppSettings) {
        settings = updated
        write(updated)
    }

    /** False when the phone could not write it down. */
    internal suspend fun write(updated: AppSettings): Boolean =
        withContext(diskDispatcher) { runCatching { writeSettings(updated) }.isSuccess }.also { if (it) settingsLost = false }

    private fun saveSoon(updated: AppSettings, after: () -> Unit = {}) {
        settings = updated
        diskScope.launch {
            runCatching {
                writeSettings(updated)
                after()
            }
        }
    }

    /** The apps that may read Nod's words along. Whoever loses that also loses what is shown at the moment (ACT-5). */
    fun trustReaders(keys: Set<String>) {
        val current = settings ?: return
        val updated = current.copy(trustedReaders = keys)
        settings = updated
        diskScope.launch {
            if (!keys.containsAll(current.trustedReaders)) runCatching { NotificationPoster.takeTextAway(context) }
            val kept = runCatching { writeSettings(updated) }.isSuccess
            runCatching { NotificationPoster.hideFromStrangers(context) }
            // The page must not claim a choice the next notification would not follow.
            if (!kept) withContext(Dispatchers.Main) { settings = settings?.copy(trustedReaders = current.trustedReaders) }
        }
    }

    fun setTagForNod(enabled: Boolean) {
        val current = settings ?: return
        tagError = null
        if (current.tailscaleTag != enabled) saveSoon(current.copy(tailscaleTag = enabled))
    }

    fun setTheme(choice: ThemeChoice) {
        val current = settings ?: return
        if (current.theme != choice) saveSoon(current.copy(theme = choice))
    }

    /** The owner said yes to this camera app. */
    fun setCameraApp(packageName: String) {
        val current = settings ?: return
        if (current.cameraApp != packageName) saveSoon(current.copy(cameraApp = packageName))
    }

    fun setColors(choice: ColorChoice) {
        val current = settings ?: return
        if (current.colors != choice) saveSoon(current.copy(colors = choice))
    }

    fun setPureBlack(on: Boolean) {
        val current = settings ?: return
        if (current.pureBlack != on) saveSoon(current.copy(pureBlack = on))
    }

    fun setChatText(size: ChatTextSize) {
        val current = settings ?: return
        if (current.chatText != size) saveSoon(current.copy(chatText = size))
    }

    /** What the chat list shows above the chats, and which tabs the bar has. */
    fun setHome(change: (AppSettings) -> AppSettings) {
        val current = settings ?: return
        val updated = change(current)
        if (updated == current) return
        saveSoon(updated)
        if (updated.homeSchedules && !current.homeSchedules && work.schedules == null) {
            viewModelScope.launch { if (connectionState is ConnectionState.Connected) work.loadSchedules() }
        }
    }

    fun setScreenshotsBlocked(blocked: Boolean) {
        val current = settings ?: return
        if (current.blockScreenshots != blocked) saveSoon(current.copy(blockScreenshots = blocked))
    }

    fun setLockAfter(after: LockAfter) {
        val current = settings ?: return
        if (current.lockAfter != after) saveSoon(current.copy(lockAfter = after))
    }

    fun setPhotosUnchanged(on: Boolean) {
        val current = settings ?: return
        if (current.photosUnchanged != on) saveSoon(current.copy(photosUnchanged = on))
    }

    fun setKeepChats(on: Boolean) {
        val current = settings ?: return
        if (current.keepChats == on) return
        saveSoon(current.copy(keepChats = on))
        if (!on) clearArchive()
    }

    /** Counts up when a notification setting has taken effect, so its page can look again. */
    var notificationsApplied by mutableIntStateOf(0)
        private set

    /** Applies at once, also before the connection is set up. */
    fun saveNotificationPreferences(mode: NotificationMode, content: NotificationContent) {
        val current = settings ?: return
        // Without the constant connection nothing would keep it fresh.
        if (mode != NotificationMode.INSTANT) LiveTask.unfollow(context)
        saveSoon(current.copy(notificationMode = mode, notificationContent = content)) {
            NotificationScheduler(context).apply(mode)
            notificationsApplied++
        }
    }

    /** Another token or server: this phone asks the door for a key again. */
    internal fun connectionReplaced() {
        askedForKeyAt = null
        peerChanged = false
    }

    internal fun forgetChats() {
        AttachmentImageCache.clear()
        clearArchive()
        appState = null
        pages = emptyMap()
        live = LiveState()
        activity = emptyList()
    }

    /** What the owner typed for this Nod and when they last read each chat. */
    internal suspend fun forgetTyped() {
        draftJobs.values.forEach { it.cancel() }
        draftJobs.clear()
        inputs.clear()
        lostFiles.clear()
        seen = emptyMap()
        dismissedIds = emptySet()
        withContext(diskDispatcher) {
            runCatching { drafts.clearAll() }
            runCatching { seenStore.save(emptyMap()) }
            runCatching { outboxStore.save(emptyList()) }
        }
    }

    internal fun signedOut() {
        loginUrl = ""
        tagError = null
        nodeRunning = false
        nodeTagged = false
        signInExpiry = ""
        SignInAlert.clear(context)
        connectionState = ConnectionState.NotSetUp
        goTo(listOf(Route.Chats))
    }

    internal fun forgetServer() {
        markBeforeClear = null
        storedClear = null
        clearId = null
        clearArchive()
        talk.stop()
        LiveTask.unfollow(context)
        voice.cancelRecording()
        stopReading()
        onlineVoice.forget()
        reader.forgetEngine()
        requestedChat = null
        requestedTask = null
        composerWanted = 0L
        voiceWanted = 0L
        AppShortcuts.clear(context)
        camera.drop()
        shareOut.drop()
        setup.clear()
        val recordings = outbox.mapNotNull { it.recording }
        val copies = uploads.mapNotNull { it.source }
        ioScope.launch {
            recordings.forEach { it.delete() }
            copies.forEach { it.sealed.delete() }
        }
        begunAnswers.clear()
        serverRound++
        helperAsks = emptyMap()
        searchText = ""
        filesText = ""
        appState = null
        pages = emptyMap()
        live = LiveState()
        activity = emptyList()
        outbox = emptyList()
        uploads = emptyList()
        replies.clear()
        work.clear()
        scheduleEditor.clear()
        files = null
        serverInfo = null
        canRecord = false
    }

    // Reading a chat

    fun messagesOf(botId: String?, focusMessageId: String? = null): ChatPage? {
        val page = pages[if (focusMessageId != null) focusKey(focusMessageId) else DraftStore.chatKey(botId)] ?: return null
        if (page.messages.none { it.cardAnswer || it.id in dismissedIds }) return page
        return page.copy(messages = page.messages.filterNot { it.cardAnswer || it.id in dismissedIds })
    }

    fun isWorking(botId: String?): Boolean {
        val state = appState ?: return false
        // What Nod was doing when the chats were stored says nothing about now.
        if (storedChatsAt != null) return false
        return state.isThinkingFor(botId) || (botId != null && state.bots.any { it.id == botId && it.status == "working" })
    }

    fun activityLine(botId: String?): String? = ActivityLogic.lineFor(activity, botId)

    fun hasNews(botId: String?): Boolean {
        if (storedChatsAt != null) return false
        val state = appState ?: return false
        val key = DraftStore.chatKey(botId)
        return SeenLogic.isNew(SeenLogic.latestAnswers(state)[key], seen[key])
    }

    /** Where the unread answers of the open chat begin. The list goes there once, the line above it stays. */
    internal val unread = UnreadStart(this)

    internal fun latestAnswerAt(key: String): String? = appState?.let { SeenLogic.latestAnswers(it)[key] }

    internal fun seenIn(key: String): String? = seen[key]

    /** The owner has read as far as this answer. */
    fun markSeenUpTo(botId: String?, message: ChatMessage) {
        if (storedChatsAt != null) return
        val next = SeenLogic.look(seen, DraftStore.chatKey(botId), message.createdAt)
        if (next != seen) rememberSeen(next)
    }

    /** The owner sees the end of this chat. */
    fun markSeen(botId: String?) {
        if (storedChatsAt != null) return
        val state = appState ?: return
        val key = DraftStore.chatKey(botId)
        val newest = pages[key]?.messages?.lastOrNull { it.isAssistant }?.createdAt
        var next = SeenLogic.look(seen, key, newest)
        next = SeenLogic.look(next, key, SeenLogic.latestAnswers(state)[key])
        if (next != seen) rememberSeen(next)
    }

    private fun rememberSeen(next: Map<String, String>) {
        seen = next
        if (!sampleMode) diskScope.launch { runCatching { seenStore.save(next) } }
    }

    /** A message that is on one of the pages read so far. */
    fun messageWith(id: String): ChatMessage? = pages.values.firstNotNullOfOrNull { page -> page.messages.firstOrNull { it.id == id } }

    /** The messages around a search result. */
    suspend fun loadAround(botId: String?, messageId: String) {
        if (sampleMode) {
            pages[DraftStore.chatKey(botId)]?.let { pages = pages + (focusKey(messageId) to it) }
            return
        }
        guarded { runningApi().messagesAround(messageId, botId) }.fold(
            onSuccess = { pages = pages + (focusKey(messageId) to ChatPage(it.messages, hasMore = false)) },
            onFailure = {
                val words = friendly(it)
                if (pages[focusKey(messageId)]?.messages.isNullOrEmpty()) {
                    pages = pages + (focusKey(messageId) to ChatPage(emptyList(), hasMore = false, error = words))
                } else {
                    notice = words
                }
            },
        )
    }

    /** Reads the question of a helper that works for Nod's chat. An older reading stays until the new one is here. */
    suspend fun loadHelperAsk(botId: String, messageId: String) {
        if (sampleMode) {
            val message = pages[DraftStore.chatKey(botId)]?.messages?.firstOrNull { it.id == messageId }
            helperAsks = helperAsks + (messageId to HelperAsk(message))
            return
        }
        val mine = serverRound
        val outcome = guarded { runningApi().messageAt(messageId, botId) }
        if (mine != serverRound) return
        val next = outcome.fold(
            onSuccess = { HelperAsk(it, if (it == null) text(R.string.helper_question_gone) else null) },
            onFailure = { HelperAsk(helperAsks[messageId]?.message, friendly(it)) },
        )
        helperAsks = helperAsks + (messageId to next)
    }

    fun retryAround(botId: String?, messageId: String) {
        pages = pages - focusKey(messageId)
        viewModelScope.launch { loadAround(botId, messageId) }
    }

    /** After an answer on a search result, whose messages the normal refresh may not cover. */
    private suspend fun refreshFound() {
        val chat = route as? Route.Chat ?: return
        if (chat.messageId != null) loadAround(chat.botId, chat.messageId)
    }

    /** True when older messages are on their way. [quiet] when the owner did not ask for them. */
    fun loadOlder(botId: String?, quiet: Boolean = false): Boolean {
        if (storedChatsAt != null) return false
        if (loadingOlder) return true
        val key = DraftStore.chatKey(botId)
        val page = pages[key] ?: return false
        val oldest = page.messages.firstOrNull() ?: return false
        if (sampleMode || !page.hasMore) return false
        loadingOlder = true
        viewModelScope.launch {
            val outcome = guarded {
                runningApi().messages(
                    botId = botId,
                    before = oldest.createdAt.takeIf { it.isNotBlank() },
                    beforeId = oldest.id.takeIf { it.isNotBlank() },
                    threadId = if (botId == null) appState?.threadId else null,
                )
            }
            outcome.fold(
                onSuccess = { older ->
                    val shown = pages[key] ?: page
                    val known = shown.messages.mapTo(HashSet()) { it.id }
                    val added = older.messages.filter { it.id.isBlank() || it.id !in known }
                    pages = pages + (key to ChatPage(added + shown.messages, older.hasMore && added.isNotEmpty()))
                },
                onFailure = { if (!quiet) notice = friendly(it) },
            )
            loadingOlder = false
            unread.olderLoaded(outcome.isSuccess)
        }
        return true
    }

    suspend fun searchMessages(query: String, botId: String?): Result<MessagePage> {
        if (sampleMode || storedChatsAt != null) {
            val all = pages[DraftStore.chatKey(botId)]?.messages.orEmpty()
            return Result.success(MessagePage(all.filter { ChatUiLogic.matchesSearch(it, query) }, hasMore = false))
        }
        return guarded { runningApi().searchMessages(query, botId) }.worded()
    }

    /** Looks in Nod's chat and in every helper's, a few at a time. */
    suspend fun searchEverywhere(query: String): Result<FoundEverywhere> = coroutineScope {
        val chats = listOf<String?>(null) + appState?.bots.orEmpty().map { it.id }
        val few = Semaphore(SEARCHES_AT_ONCE)
        val answers = chats.map { bot -> async { bot to few.withPermit { searchMessages(query, bot) } } }.awaitAll()
        SearchLogic.merge(answers)
    }

    // Writing

    fun prepareChat(botId: String?) {
        if (DraftStore.chatKey(botId) !in inputs) viewModelScope.launch { readDraft(botId) }
    }

    /** Brings the chat's stored draft into its message field, unless the field is already in use. */
    internal suspend fun readDraft(botId: String?) {
        val key = DraftStore.chatKey(botId)
        if (key in inputs) return
        val stored = withContext(diskDispatcher) { runCatching { drafts.load(key) }.getOrDefault("") }
        if (key !in lostFiles) lostNames(key).takeIf { it.isNotEmpty() }?.let { lostFiles[key] = it }
        // A message that is still on its way keeps its draft on the disk. It must not come back here.
        val onItsWay = outbox.any { it.botId == botId && it.text == stored.trim() }
        if (key !in inputs) inputs[key] = if (onItsWay) "" else stored
    }

    private suspend fun lostNames(key: String): List<String> {
        if (sampleMode || uploads.any { it.chatKey == key }) return emptyList()
        return withContext(diskDispatcher) { runCatching { drafts.load(filesKey(key)) }.getOrDefault("") }.lines().filter { it.isNotBlank() }
    }

    fun forgetLostFiles(botId: String?) {
        val key = DraftStore.chatKey(botId)
        lostFiles.remove(key)
        diskScope.launch { runCatching { drafts.clear(filesKey(key)) } }
    }

    private fun filesKey(key: String) = "files:$key"

    fun type(botId: String?, text: String) {
        val key = DraftStore.chatKey(botId)
        inputs[key] = text
        draftJobs.remove(key)?.cancel()
        draftJobs[key] = diskScope.launch {
            delay(DRAFT_PAUSE_MS)
            // What may be a card's code or number stays in memory only (ACT-9).
            runCatching { drafts.save(key, if (QuickReplyLogic.carriesCardData(text)) "" else text) }
        }
    }

    /** Adds shared text below what is in that chat's message field right now. [readDraft] comes first. */
    internal fun addToComposer(botId: String?, quote: String) {
        if (quote.isEmpty()) return
        type(botId, ShareLogic.intoField(inputs[DraftStore.chatKey(botId)].orEmpty(), quote))
    }

    /**
     * A shared file, a photo or a picked file whose encrypted copy lies ready. It goes to Nod as an attachment of the
     * next message, and the copy stays until Nod has it.
     */
    internal fun uploadStaged(botId: String?, file: StagedFile) {
        val item = PendingUpload(UUID.randomUUID().toString(), DraftStore.chatKey(botId), file.name, source = file)
        uploads = uploads + item
        sendFile(item)
    }

    /** A file Nod already has goes into the next message as it is. */
    fun attach(botId: String?, artifact: Artifact) {
        val key = DraftStore.chatKey(botId)
        if (uploads.any { it.chatKey == key && it.uploaded?.artifact?.id == artifact.id }) return
        uploads = uploads + PendingUpload(
            localId = UUID.randomUUID().toString(),
            chatKey = key,
            name = artifact.name.ifBlank { ArtifactBrowserLogic.displayTitle(artifact) },
            state = UploadState.READY,
            uploaded = UploadedAttachment(artifact, AttachmentLogic.LIES_IN_NOD),
        )
    }

    /** From the page of a file: into the chat the owner came from, or Nod's own. */
    fun attachToChat(artifact: Artifact) {
        val botId = stack.filterIsInstance<Route.Chat>().lastOrNull()?.botId
        attach(botId, artifact)
        open(Route.Chat(botId))
    }

    fun upload(botId: String?, uri: Uri) {
        val item = PendingUpload(
            localId = UUID.randomUUID().toString(),
            chatKey = DraftStore.chatKey(botId),
            name = AttachmentLogic.nameWithExtension(
                uri.lastPathSegment,
                runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty(),
            ),
        )
        uploads = uploads + item
        viewModelScope.launch {
            copyIn(uri).fold(
                onSuccess = { file ->
                    val ready = item.copy(name = file.name, source = file)
                    uploads = uploads.map { if (it.localId == item.localId) ready else it }
                    if (uploads.any { it.localId == item.localId }) sendFile(ready) else ioScope.launch { file.sealed.delete() }
                },
                onFailure = { uploaded(item.localId, Result.failure(it)) },
            )
        }
    }

    /** The app that offers the file may be gone at the next try, so the phone keeps a copy of its own until then. */
    private suspend fun copyIn(uri: Uri): Result<StagedFile> = library.fileCall {
        try {
            var sealed: VoiceFile? = null
            val copied = AttachmentFiles.copyToCache(context, uri, ShareStaging.dir(context)) { target ->
                VoiceFile(target).also { sealed = it }.create()
            }
            StagedFile(checkNotNull(sealed), copied.name, copied.mimeType, copied.size)
        } catch (error: IllegalArgumentException) {
            throw AppException(text(if (error is EmptyFileException) R.string.attachment_empty else R.string.attachment_too_large))
        } catch (_: Exception) {
            throw AppException(text(R.string.attachment_read_failed))
        }
    }

    fun retryUpload(upload: PendingUpload) {
        if (upload.source == null || upload.state != UploadState.FAILED) return
        uploads = uploads.map { if (it.localId == upload.localId) it.copy(state = UploadState.UPLOADING, error = null) else it }
        sendFile(upload)
    }

    private fun sendFile(item: PendingUpload) {
        val file = item.source ?: return
        val unchanged = file.cleaned || settings?.photosUnchanged == true
        viewModelScope.launch {
            val outcome = library.fileCall {
                val artifact = if (unchanged || !PhotoSanitizer.cleans(file.sealed::open, file.mimeType)) {
                    runningApi().upload(SealedBody(file.sealed), file.name, file.mimeType)
                } else {
                    sendCleaned(file)
                }
                file.sealed.delete()
                UploadedAttachment(artifact, System.currentTimeMillis())
            }
            uploaded(item.localId, outcome)
            // Taken out of the message meanwhile.
            if (uploads.none { it.localId == item.localId }) ioScope.launch { file.sealed.delete() }
        }
    }

    /** Only while a shared picture is cleaned and sent does it lie readable in the app's cache, as a picked one does. */
    private fun sendCleaned(file: StagedFile): Artifact {
        val plain = File(AttachmentFiles.cacheDir(context), UUID.randomUUID().toString())
        val temp = File(plain.parentFile, UUID.randomUUID().toString())
        try {
            file.sealed.open().use { from -> plain.outputStream().use(from::copyTo) }
            val prepared = PhotoSanitizer.prepare(plain, temp, file.name, file.mimeType)
                ?: throw AppException(text(R.string.photo_clean_failed))
            return runningApi().upload(prepared.file, prepared.name, prepared.mimeType)
        } finally {
            temp.delete()
            plain.delete()
        }
    }

    private fun uploaded(localId: String, outcome: Result<UploadedAttachment>) {
        uploads = uploads.map { shown ->
            if (shown.localId != localId) return@map shown
            outcome.fold(
                onSuccess = {
                    shown.copy(
                        name = it.artifact.name.ifBlank { shown.name },
                        state = UploadState.READY,
                        uploaded = it,
                        source = null,
                    )
                },
                onFailure = { shown.copy(state = UploadState.FAILED, error = it.message) },
            )
        }
    }

    fun removeUpload(localId: String) {
        val gone = uploads.firstOrNull { it.localId == localId } ?: return
        uploads = uploads - gone
        // One that is being sent right now is deleted when that is over.
        if (gone.state != UploadState.UPLOADING) gone.source?.let { file -> ioScope.launch { file.sealed.delete() } }
    }

    fun reply(botId: String?, target: ReplyTarget?) {
        val key = DraftStore.chatKey(botId)
        if (target == null) replies.remove(key) else replies[key] = target
    }

    fun canSend(botId: String?): Boolean {
        val key = DraftStore.chatKey(botId)
        val mine = uploads.filter { it.chatKey == key }
        return mine.none { it.state == UploadState.UPLOADING } &&
            (inputs[key].orEmpty().isNotBlank() || mine.any { it.uploaded != null })
    }

    /** The message shows at once. Sending goes on in the background, one after the other. */
    fun send(botId: String?) {
        if (!canSend(botId)) return
        val key = DraftStore.chatKey(botId)
        val words = inputs[key].orEmpty()
        if (ChatLogic.isClear(words)) {
            // Only Nod's own chat can be cleared like this. In a helper's Nod refuses the words.
            if (botId == null) clearAsked = true else notice = text(R.string.clear_only_nod)
            return
        }
        if (words.length > LONGEST_MESSAGE) {
            notice = text(R.string.message_too_long)
            return
        }
        if (refusedFullOutbox()) return
        val ready = uploads.filter { it.chatKey == key && it.uploaded != null }
        val reply = replies.remove(key)
        val message = OutgoingMessage(
            clientId = ChatLogic.newClientMessageId(),
            botId = botId,
            text = inputs[key].orEmpty().trim(),
            createdAt = Instant.now().toString(),
            attachments = ready.mapNotNull { it.uploaded },
            replyToMessageId = reply?.messageId,
            replyQuote = reply?.quote,
        )
        inputs[key] = ""
        uploads = uploads - ready.toSet()
        if (key in lostFiles) forgetLostFiles(botId)
        enqueue(message)
    }

    /** Set while the owner is asked whether the chat should start afresh. */
    var clearAsked by mutableStateOf(false)

    /** The same number until Nod has said yes. A second try after a lost answer clears nothing new. */
    private var clearId: String? = null

    /** The clear mark from before the owner's own /clear. Until Nod names the new one, none is known. */
    private var markBeforeClear: String? = null

    /** Counts the answers of Nod that reached the screen. */
    private var answersSeen = 0

    /** The clear mark of the stored chats. Words written under them belong to that chat, not to the one Nod has by now. */
    private var storedClear: String? = null

    private fun clearMark(): String? =
        if (storedChatsAt != null) storedClear else appState?.chatClearedAt?.takeIf { it != markBeforeClear }

    /** It goes out now or not at all: a stored "/clear" could wipe a later conversation. */
    fun clearChat() {
        clearAsked = false
        if (refusedWhileStored()) return
        val key = DraftStore.chatKey(null)
        val threadId = appState?.threadId
        val id = clearId ?: ChatLogic.newClientMessageId().also { clearId = it }
        type(null, "")
        if (sampleMode) return
        markBeforeClear = appState?.chatClearedAt
        viewModelScope.launch {
            // After what the owner sent before it, never past it.
            val failure = sendLock.withLock { guarded { runningApi().sendText(CLEAR, threadId = threadId, clientMessageId = id) } }.exceptionOrNull()
            if (failure == null) {
                clearId = null
                // What it would have replied to is behind the cut.
                replies.remove(key)
            } else {
                markBeforeClear = null
                if (inputs[key].isNullOrBlank()) type(null, CLEAR)
                notice = friendly(failure)
            }
            refreshNow()
        }
    }

    /** ACT-10's limits for what waits on the phone: how many, and how much sound. */
    internal fun refusedFullOutbox(): Boolean {
        val full = outbox.size >= MOST_WAITING || outbox.sumOf { it.recording?.voice?.length ?: 0L } >= MOST_WAITING_BYTES
        if (full) notice = text(R.string.outbox_full)
        return full
    }

    fun explainMicrophone() {
        notice = text(R.string.voice_permission)
    }

    fun explainCamera() {
        camera.drop()
        notice = text(R.string.camera_missing)
    }

    /** The app is no longer on the screen. */
    fun left() {
        talk.stop()
        voice.pauseRecording()
        stopReading()
        setup.lockVault()
        keeper.flush()
        ioScope.launch { Tunnels.shared.clear() }
    }

    /** Asks Nod to go on after a failed turn, the same way its web chat does. */
    fun retryTurn(message: ChatMessage, botId: String?) {
        if (refusedWhileStored() || refusedFullOutbox()) return
        enqueue(
            OutgoingMessage(
                clientId = ChatLogic.newClientMessageId(),
                botId = botId,
                text = "Continue",
                displayText = text(R.string.retry_turn_continue),
                createdAt = Instant.now().toString(),
                replyToMessageId = message.id,
            ),
        )
    }

    /** Set while the owner is asked once more whether these should go out. */
    var stillSend by mutableStateOf<StillSend?>(null)

    fun resend(message: OutgoingMessage) = sendAgain(listOf(message))

    /** Nod may still be busy with the first try of a recording and refuses its number. The owner sends it as another one. */
    fun resendAsNew(message: OutgoingMessage) {
        val fresh = message.copy(clientId = ChatLogic.newClientMessageId(), conflict = false)
        outbox = outbox.map { if (it.clientId == message.clientId) fresh else it }
        resend(fresh)
    }

    private fun newestAnswer(botId: String?): String? =
        pages[DraftStore.chatKey(botId)]?.messages.orEmpty().lastOrNull { it.isAssistant }?.id

    /** Everything this chat could not send, in the order it was written. */
    fun sendWaiting(botId: String?) = sendAgain(Outbox.forChat(outbox, botId).filter { it.failed })

    private fun sendAgain(messages: List<OutgoingMessage>) {
        // Whether something happened since can only be seen in what Nod says now.
        if (refusedWhileStored()) return
        val look = messages.firstNotNullOfOrNull {
            val shown = pages[DraftStore.chatKey(it.botId)]?.messages.orEmpty()
            Outbox.secondLook(it, shown, appState?.threadId, Instant.ofEpochMilli(clock()), appState?.chatClearedAt.orEmpty())
        }
        val asked = StillSend(messages, look ?: return sendAll(messages))
        stillSend = asked
    }

    fun sendAnyway(asked: StillSend) {
        stillSend = null
        val now = appState?.threadId
        // The owner has now seen what is there, and sends the words as a message, not as the answer to a question (ACT-10).
        sendAll(
            asked.messages.map {
                val sent = it.copy(threadId = now, clearedAt = clearMark(), writtenUnder = null, seenMessageId = newestAnswer(it.botId), answers = false)
                // Nod would hand a reply to the question it names, also without the mark of an answer.
                val target = pages[DraftStore.chatKey(it.botId)]?.messages.orEmpty().firstOrNull { shown -> shown.id == it.replyToMessageId }
                val plain = it.answers || target == null || target.isQuestion || target.approval?.isPending == true
                if (plain) sent.copy(replyToMessageId = null, replyQuote = null) else sent
            },
        )
    }

    private fun sendAll(messages: List<OutgoingMessage>) {
        if (sampleMode) return
        viewModelScope.launch {
            for (message in messages) {
                if (outbox.none { it.clientId == message.clientId && it.failed }) continue
                outbox = outbox.map { if (it.clientId == message.clientId) message.copy(error = null) else it }
                sendLock.withLock { deliver(message) }
                // They belong together in their order, so the first one that fails stops the rest.
                if (outbox.any { it.clientId == message.clientId && it.failed }) break
            }
        }
    }

    /** Takes a message that could not be sent back into the composer, in front of what is there. */
    fun discard(message: OutgoingMessage) {
        if (outbox.none { it.clientId == message.clientId }) return
        outbox = outbox.filterNot { it.clientId == message.clientId }
        message.recording?.let { recording -> ioScope.launch { recording.delete() } }
        val key = DraftStore.chatKey(message.botId)
        val typed = inputs[key].orEmpty()
        if (message.text.isNotBlank()) {
            type(message.botId, if (typed.isBlank()) message.text else message.text + "\n\n" + typed)
        }
        uploads = uploads + message.attachments.map {
            PendingUpload(UUID.randomUUID().toString(), key, it.artifact.name, UploadState.READY, it)
        }
        val replyTo = message.replyToMessageId
        if (replyTo != null && message.recording == null && key !in replies) {
            replies[key] = ReplyTarget(replyTo, message.replyQuote.orEmpty())
        }
    }

    internal fun enqueue(message: OutgoingMessage) {
        // What the owner saw and answered stays as it was now, however often the message is tried (ACT-10).
        val answers = storedChatsAt == null && message.text.isNotBlank() && message.recording == null &&
            pages[DraftStore.chatKey(message.botId)]?.messages.orEmpty().any { it.id == message.replyToMessageId && it.answerChoicesPending }
        outbox = outbox.filterNot { it.clientId == message.clientId } +
            message.copy(threadId = appState?.threadId, clearedAt = clearMark(), writtenUnder = storedChatsAt, seenMessageId = newestAnswer(message.botId), answers = answers)
        if (sampleMode) return
        viewModelScope.launch { sendLock.withLock { deliver(message) } }
    }

    private suspend fun deliver(queued: OutgoingMessage) {
        var message = outbox.firstOrNull { it.clientId == queued.clientId } ?: return
        if (message.botId == null && message.clearedAt == null) message = marked(message) ?: return
        // A conversation that was reset elsewhere has a new id. Then the owner is asked again before the next try.
        val failure = attempt(message).exceptionOrNull()?.takeUnless { arrivedAnyway(message, it) }
        if (failure == null) {
            delivered += message.clientId
            message.recording?.let { withContext(Dispatchers.IO) { it.delete() } }
            forgetDraft(message)
        } else {
            val words = friendly(failure)
            // What it replied to is gone. The next try goes out without it.
            val unanswerable = failure is ApiException && REPLY_GONE in failure.message.orEmpty()
            outbox = outbox.map {
                when {
                    it.clientId != message.clientId -> it
                    unanswerable -> it.copy(error = words, replyToMessageId = null, replyQuote = null)
                    else -> it.copy(error = words, conflict = it.recording != null && (failure as? ApiException)?.status == 409)
                }
            }
        }
        refreshNow()
        // Nod refuses with the same number when the chat was cleared since. Its state tells the two apart.
        if ((failure as? ApiException)?.status == 409 && message.botId == null && clearedSince(message.threadId, message.clearedAt)) {
            outbox = outbox.map {
                if (it.clientId == message.clientId) it.copy(error = text(R.string.error_chat_cleared), conflict = false) else it
            }
        }
    }

    /**
     * Without a clear mark Nod would take the words into whatever chat it has by now. So Nod is asked first,
     * and where it does not answer, or cleared the chat since, the message waits for the owner (ACT-10).
     */
    private suspend fun marked(message: OutgoingMessage): OutgoingMessage? {
        val before = answersSeen
        refreshNow()
        // It may have arrived with an earlier try.
        if (outbox.none { it.clientId == message.clientId }) return null
        val mark = if (answersSeen > before) appState?.chatClearedAt else null
        val cleared = Outbox.clearedAfter(mark, message.writtenUnder)
        val next = when {
            mark == null -> message.copy(error = (connectionState as? ConnectionState.Failed)?.reason ?: text(R.string.error_unreachable))
            // The mark of a chat that is gone, so the next try asks as well.
            cleared -> message.copy(clearedAt = "", error = text(R.string.error_chat_cleared))
            else -> message.copy(clearedAt = mark)
        }
        if (mark != null) markBeforeClear = null
        outbox = outbox.map { if (it.clientId == message.clientId) next else it }
        return next.takeUnless { it.failed }
    }

    /** The same conversation with another clear mark than [mark]. A reset one has a new id, and that is something else. */
    private fun clearedSince(threadId: String?, mark: String?): Boolean =
        mark != null && storedChatsAt == null && appState?.threadId == threadId && appState?.chatClearedAt != mark

    /** Nod may have the message although its answer got lost on the way (RES-1). */
    private suspend fun arrivedAnyway(message: OutgoingMessage, failure: Throwable): Boolean {
        val refused = failure is ApiException && failure.status in 400..499 && failure.status != 409
        if (refused || failure is AppException) return false
        return guarded { runningApi().messagesAround(message.clientId, message.botId).messages.any { it.id == message.clientId } }
            .getOrDefault(false)
    }

    private suspend fun attempt(message: OutgoingMessage): Result<Unit> {
        val known = message.threadId ?: appState?.threadId
        val recording = message.recording
        return guarded(if (recording != null) RECORDING_TIMEOUT_MS else ConnectionLogic.TIMEOUT_MS) {
            val api = runningApi(if (recording != null) RECORDING_READ_TIMEOUT_MS else READ_TIMEOUT_MS)
            val threadId = known?.takeIf { it.isNotBlank() } ?: api.state().threadId
            if (recording != null) {
                val payload = ChatLogic.recordingPayload(
                    threadId = threadId,
                    botId = message.botId,
                    seenMessageId = message.seenMessageId,
                    clientMessageId = message.clientId,
                    replyToMessageId = message.replyToMessageId,
                    replyQuote = message.replyQuote,
                )
                api.sendRecording(recording, ChatLogic.markClear(payload, message.clearedAt))
            } else {
                renewUploads(api, message.attachments)
                api.sendText(
                    text = message.text,
                    threadId = threadId,
                    botId = message.botId,
                    seenMessageId = message.seenMessageId,
                    clientMessageId = message.clientId,
                    replyToMessageId = message.replyToMessageId,
                    replyQuote = message.replyQuote,
                    displayText = message.displayText,
                    attachmentIds = message.attachments.map { it.artifact.id },
                    questionAnswer = if (message.answers) QuestionAnswer(custom = true) else null,
                    clearedAt = message.clearedAt,
                )
            }
        }.map { }
    }

    private fun renewUploads(api: NodApiClient, attachments: List<UploadedAttachment>) {
        val now = System.currentTimeMillis()
        val due = attachments.filter { AttachmentLogic.needsRenewal(it.uploadedAtMs, now) }.map { it.artifact.id }
        if (due.isEmpty()) return
        val renewed = runCatching { api.renewUploads(due).mapTo(HashSet()) { it.id } }.getOrDefault(HashSet())
        if (!renewed.containsAll(due)) throw AppException(text(R.string.attachment_reattach))
    }

    private suspend fun forgetDraft(message: OutgoingMessage) {
        if (message.text.isBlank()) return
        val key = DraftStore.chatKey(message.botId)
        if (inputs[key].isNullOrBlank()) draftJobs.remove(key)?.cancel()
        withContext(diskDispatcher) {
            runCatching { if (drafts.load(key).trim() == message.text) drafts.clear(key) }
        }
    }

    // Answering

    fun answerApproval(message: ChatMessage, approved: Boolean, botId: String?) {
        val approval = message.approval ?: return
        if (!ChatLogic.canAnswer(approval)) return
        answer(message, botId) { api, threadId, seenMessageId, clearedAt ->
            api.sendApprovalAnswer(
                approval = approval,
                approved = approved,
                messageId = message.id,
                threadId = threadId,
                botId = botId,
                seenMessageId = seenMessageId,
                clearedAt = clearedAt,
            )
        }
    }

    fun answerQuestion(message: ChatMessage, answer: QuestionAnswer, text: String, botId: String?) {
        if (text.isBlank() || (!answer.custom && answer.choiceIds.isEmpty()) || answer.choiceIds.size > 6) return
        if (answer.custom && ChatLogic.isClear(text)) {
            // Nod would clear the chat instead of taking the answer (ACT-8).
            notice = text(R.string.clear_as_message)
            return
        }
        val interaction = message.interactionId?.takeIf { message.interactionOpen }
        answer(message, botId) { api, threadId, seenMessageId, clearedAt ->
            if (interaction != null && !answer.custom) {
                api.selectInteraction(interaction, answer.choiceIds)
            } else {
                api.sendQuestionAnswer(
                    text = text.trim(),
                    answer = answer,
                    replyToMessageId = message.id,
                    threadId = threadId,
                    botId = botId,
                    seenMessageId = seenMessageId,
                    clearedAt = clearedAt,
                )
            }
        }
    }

    /** Answers a helper's open question with words, from Nod's chat. */
    fun replyToHelper(message: ChatMessage, text: String, botId: String) {
        if (text.isBlank()) return
        if (ChatLogic.isClear(text)) {
            notice = this.text(R.string.clear_only_nod)
            return
        }
        // The same words again after a lost answer are the same message to Nod.
        val clientId = UUID.nameUUIDFromBytes((message.id + "\n" + text.trim()).toByteArray()).toString()
        answer(message, botId) { api, threadId, seenMessageId, clearedAt ->
            api.sendText(
                text = text.trim(),
                threadId = threadId,
                botId = botId,
                seenMessageId = seenMessageId,
                clientMessageId = clientId,
                replyToMessageId = message.id,
                questionAnswer = if (message.answerChoicesPending) QuestionAnswer(custom = true) else null,
                clearedAt = clearedAt,
            )
        }
    }

    /** Stored chats can be out of date, so nothing in them is answered or stopped before Nod itself has answered. */
    internal fun refusedWhileStored(): Boolean {
        if (storedChatsAt == null) return false
        notice = text(R.string.stored_answer_unavailable)
        return true
    }

    private fun answer(message: ChatMessage, botId: String?, send: (NodApiClient, String?, String?, String?) -> Unit) {
        if (refusedWhileStored()) return
        if (message.id.isBlank() || message.id in answering || sampleMode) return
        answering = answering + message.id
        val threadId = appState?.threadId
        val clearedAt = clearMark()
        // A helper's question in Nod's chat can be newer than what was read of the helper's own chat.
        val seenMessageId = pages[DraftStore.chatKey(message.botId)]?.messages?.takeIf { shown -> shown.any { it.id == message.id } }
            ?.lastOrNull { it.isAssistant }?.id ?: message.id
        viewModelScope.launch {
            val failure = guarded { send(runningApi(), threadId, seenMessageId, clearedAt) }.exceptionOrNull()
            if (failure == null) {
                begunAnswers.remove(message.id)
            } else {
                notice = if (isClosed(failure)) text(R.string.ask_closed) else friendly(failure)
            }
            refreshNow()
            if ((failure as? ApiException)?.status == 409 && botId == null && clearedSince(threadId, clearedAt)) {
                notice = text(R.string.error_chat_cleared)
            }
            refreshFound()
            message.botId?.takeIf { message.id in helperAsks }?.let { loadHelperAsk(it, message.id) }
            answering = answering - message.id
        }
    }

    /** Sets the owner's reaction. The same one again takes it away. */
    fun react(message: ChatMessage, emoji: String, botId: String?) {
        if (message.id.isBlank() || emoji.isBlank() || refusedWhileStored()) return
        val before = message.reactions
        val next = ChatLogic.nextReaction(before.firstOrNull { it.actor == "user" }?.emoji, emoji)
        setReactions(botId, message.id, before.filterNot { it.actor == "user" } + listOfNotNull(next?.let { MessageReaction(it, "user") }))
        act(onFailure = { setReactions(botId, message.id, before) }) { it.sendReaction(message.id, next) }
    }

    private fun setReactions(botId: String?, messageId: String, reactions: List<MessageReaction>) {
        val key = DraftStore.chatKey(botId)
        pages = pages.mapValues { (pageKey, page) ->
            if (pageKey != key && !pageKey.startsWith(FOCUS)) return@mapValues page
            page.copy(messages = page.messages.map { if (it.id == messageId) it.copy(reactions = reactions) else it })
        }
    }

    fun stopTurn(botId: String?) {
        val key = DraftStore.chatKey(botId)
        if (key in stopping || refusedWhileStored()) return
        stopping = stopping + key
        act(always = { stopping = stopping - key }) { it.stopTurn(botId = botId) }
    }

    /** Closes a card. One that Nod already closed counts as dismissed. */
    fun dismiss(message: ChatMessage) {
        if (refusedWhileStored()) return
        act(
            ignore = ::isClosed,
            onSuccess = {
                dismissedIds = dismissedIds + message.id
                stopReadingIfGone()
            },
        ) { api ->
            val interaction = message.interactionId
            if (message.interactionOpen && !interaction.isNullOrBlank()) {
                api.dismissInteraction(interaction)
            } else {
                api.dismissMessage(message.id, botId = message.botId)
            }
        }
    }

    fun pass(message: ChatMessage) {
        if (refusedWhileStored()) return
        act { it.passMessage(message.id, botId = message.botId) }
    }

    /** Nod keeps the old thread in its archive; tasks, files, accounts and memory stay. */
    fun resetConversation() {
        val threadId = appState?.threadId.orEmpty()
        if (threadId.isBlank()) return
        stopReading()
        act(
            onSuccess = {
                dismissedIds = emptySet()
                pages = emptyMap()
                keeper.clearMain()
            },
        ) { it.resetConversation(threadId) }
    }

    /** Only offered while Nod reports a turn that ran out of context. */
    fun restartContext() {
        val threadId = appState?.threadId.orEmpty()
        val turnId = appState?.chatRecoveryTurnId.orEmpty()
        if (threadId.isBlank() || turnId.isBlank()) return
        act(onSuccess = {
            keeper.clearMain()
            notice = text(R.string.restart_context_done)
        }) { it.restartContext(threadId, turnId) }
    }

    /** One call that changes something, then a refresh so the screen shows the result. */
    internal fun act(
        ignore: (Throwable) -> Boolean = { false },
        onSuccess: () -> Unit = {},
        onFailure: () -> Unit = {},
        always: () -> Unit = {},
        block: (NodApiClient) -> Unit,
    ) {
        if (sampleMode) {
            onSuccess()
            always()
            return
        }
        viewModelScope.launch {
            val failure = guarded { block(runningApi()) }.exceptionOrNull()
            if (failure == null || ignore(failure)) {
                onSuccess()
            } else {
                onFailure()
                notice = friendly(failure)
            }
            refreshNow()
            refreshFound()
            always()
        }
    }

    /** Nod answers like this when a card is gone or was already closed. */
    private fun isClosed(error: Throwable): Boolean = error is ApiException && error.code in closedCodes

    internal fun loadSpeech() {
        viewModelScope.launch {
            canRecord = guarded { runningApi().speech().transcription }
                .onSuccess { if (!it && takeVoiceWish()) notice = text(R.string.voice_no_transcription) }.getOrDefault(false)
        }
    }

    /** The message that asks the owner to take over Nod's browser. */
    fun isHandoff(message: ChatMessage): Boolean =
        message.id.isNotBlank() && appState?.turns.orEmpty().any { it.handoffMessageId == message.id }

    suspend fun loadServerInfo() {
        if (sampleMode) return
        serverInfoLoading = true
        guarded {
            val api = runningApi()
            val desktop = try {
                ModelParser.parseDesktopStatus(api.desktopStatus())
            } catch (missing: ApiException) {
                // Only a server in desktop mode has this route.
                if (missing.status == 404) null else throw missing
            }
            ModelParser.parseConfiguration(api.configuration(), desktop)
        }.fold(
            onSuccess = {
                serverInfo = it
                serverInfoError = null
            },
            onFailure = { serverInfoError = friendly(it) },
        )
        serverInfoLoading = false
    }

    // Errors and time limits

    /** Words the app wrote itself, already in the owner's language. */
    internal class AppException(message: String) : Exception(message)

    private class TimeLimitException : Exception()

    internal suspend fun <T> guarded(timeoutMs: Long = ConnectionLogic.TIMEOUT_MS, block: suspend () -> T): Result<T> {
        val call = NetCall()
        val work = ioScope.async(NetCall.current.asContextElement(call)) { block() }
        return try {
            withTimeoutOrNull(timeoutMs) { Result.success(work.await()) } ?: Result.failure(TimeLimitException())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            // Nobody waits any more, so its connections must not stay open either.
            if (!work.isCompleted) call.cancel()
            work.cancel()
        }
    }

    private fun <T> Result<T>.worded(): Result<T> =
        fold(onSuccess = { Result.success(it) }, onFailure = { Result.failure(AppException(friendly(it))) })

    internal fun text(@StringRes id: Int): String = context.getString(id)

    internal fun startMessage(started: TailscaleStart): String = when (started) {
        is TailscaleStart.Running -> ""
        is TailscaleStart.NeedsLogin -> text(R.string.tailscale_sign_in)
        is TailscaleStart.Failed -> when (started.code) {
            "" -> started.message
            "no-network" -> text(R.string.error_offline)
            "timeout" -> text(R.string.error_sign_in_timeout)
            "state-unreadable" -> text(R.string.error_tailscale_state)
            else -> text(R.string.error_tailscale)
        }
    }

    internal fun friendly(error: Throwable, token: String = settings?.token.orEmpty()): String = when (error) {
        is AppException -> error.message.orEmpty()
        is TimeLimitException -> text(R.string.connection_timed_out)
        is ApiException -> if (error.status == 401 && PhoneKey.isKey(token)) {
            text(R.string.error_phone_key)
        } else if (error.fromNod) context.getString(R.string.error_from_nod, error.message.orEmpty()) else text(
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
        else -> text(R.string.error_unreachable)
    }

    internal companion object {
        private const val SEARCHES_AT_ONCE = 4
        @VisibleForTesting
        fun forTest(
            application: Application,
            settings: AppSettings,
            archive: ChatArchive,
            api: NodApiClient,
            writeSettings: (AppSettings) -> Unit = {},
        ): NodController = NodController(application).apply {
            this.writeSettings = writeSettings
            this.settings = settings
            testArchive = archive
            testApi = api
            node = AlwaysRunning
        }

        /** A node for tests that are not about Tailscale. */
        @VisibleForTesting
        internal object AlwaysRunning : TailscaleNode {
            private val running = TailscaleStart.Running(0, "", null)
            override fun start(context: Context, settings: AppSettings, authKey: String?): TailscaleStart = running
            override fun restart(context: Context, settings: AppSettings, authKey: String?): TailscaleStart = running
            override fun refresh(context: Context, settings: AppSettings): TailscaleStart = running
            override fun recheck(context: Context, settings: AppSettings): TailscaleStart = running
            override fun signOut(context: Context) = true
            override fun pin(peer: String) = true
            override fun loginUrl(): String = ""
            override fun peerChanged(): Boolean = false
        }

        const val FAST_POLL_MS = 4_000L
        const val VOICE_WISH_MS = 20_000L
        /** The stream says what changed. This only catches what it might have missed. */
        const val SLOW_POLL_MS = 60_000L
        const val SIGN_IN_POLL_MS = 3_000L
        const val SETTLE_MS = 120L
        const val RELOAD_GAP_MS = 2_000L
        const val KEY_RETRY_MS = 10 * 60_000L
        /** Nod takes no longer message. */
        const val LONGEST_MESSAGE = 100_000
        /** So many messages may wait on the phone (ACT-10). */
        const val MOST_WAITING = 100
        const val MOST_WAITING_BYTES = 200L * 1024 * 1024
        const val CLEAR = "/clear"
        const val STREAM_RETRY_MS = 2_000L
        const val STREAM_SHORT_MS = 30_000L
        const val EVENTS_WAITING = 256
        const val LIVE_FRAME_MS = 50L
        const val DRAFT_PAUSE_MS = 400L
        const val READ_TIMEOUT_MS = 45_000
        // Nod may take two minutes to write down a long recording.
        const val RECORDING_READ_TIMEOUT_MS = 130_000
        const val RECORDING_TIMEOUT_MS = 180_000L
        const val FOCUS = "at:"
        // Nod's words when the message a reply points to belongs to an earlier conversation.
        const val REPLY_GONE = "reply is unavailable"
        val closedCodes = setOf(
            "question_not_found",
            "question_unavailable",
            "interaction_not_found",
            "interaction_closed",
            "interaction_expired",
        )

        fun focusKey(messageId: String) = FOCUS + messageId
    }
}
