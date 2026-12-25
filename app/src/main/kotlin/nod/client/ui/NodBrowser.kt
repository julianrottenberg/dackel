package nod.client.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import nod.client.logic.BrowserInput
import nod.client.logic.BrowserInputs
import nod.client.model.BrowserState
import nod.client.model.ModelParser
import nod.client.model.Turn
import nod.client.net.ApiException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Nod's browser on the phone. Nod hands it over when a login or a check needs a person.
 * Until then the owner can watch what Nod does in it.
 */
class NodBrowser internal constructor(private val nod: NodController) {
    var state by mutableStateOf<BrowserState?>(null)
    var picture by mutableStateOf<Bitmap?>(null)

    /** Nod hides its screen while it types a password. */
    var passwordHidden by mutableStateOf(false)
        private set

    /** The address of the open page, such as https://example.org. */
    var site by mutableStateOf("")

    /** Set while the owner has control. */
    var turnId by mutableStateOf<String?>(null)
    var live by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var lost by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    var returned by mutableStateOf(false)
    var savableLogin by mutableStateOf<String?>(null)
    var saved by mutableStateOf(false)

    private var queue: List<BrowserInput> = emptyList()
    private var sender: Job? = null

    /** The message the owner came from. Another request must not take its place unseen. */
    private var askId: String? = null

    /** Nothing may be typed into a page whose address is unknown. */
    val siteKnown: Boolean get() = site.startsWith("https://") || site.startsWith("http://")

    /** Starts over when the page opens. */
    fun reset(askId: String?) {
        this.askId = askId
        state = null
        picture = null
        passwordHidden = false
        site = ""
        turnId = null
        live = false
        lost = false
        error = null
        returned = false
        savableLogin = null
        saved = false
        queue = emptyList()
        lostInputs = 0
    }

    /** The turn that hands the browser over. From the settings page any request will do. */
    internal fun requestIn(turns: List<Turn>): String? =
        turns.firstOrNull { it.handoffMessageId != null && (askId == null || it.handoffMessageId == askId) }?.id

    /** Runs while the page is on the screen. */
    suspend fun follow() {
        if (nod.sampleMode) return
        try {
            while (!returned) {
                val turn = requestIn(nod.appState?.turns.orEmpty())
                if (turn != null) hold(turn) else watch()
            }
        } finally {
            live = false
        }
    }

    /** One look at what Nod does, and a pause. */
    private suspend fun watch() {
        turnId = null
        nod.guarded { ModelParser.parseBrowserState(nod.runningApi().browserState()) }.fold(
            onSuccess = {
                state = it
                error = null
            },
            onFailure = { error = nod.friendly(it) },
        )
        if (state?.active != true) {
            picture = null
            delay(IDLE_LOOK_MS)
            return
        }
        nod.guarded { nod.runningApi().browserScreen().let(::decode) }.fold(
            onSuccess = {
                if (it != null) picture = it
                error = null
                passwordHidden = false
            },
            onFailure = {
                // Nod hides the page while it types a password. That is no fault. After any other failure the
                // last picture stays, with the reason below it.
                passwordHidden = (it as? ApiException)?.status == HANDOFF_OVER
                if (passwordHidden) picture = null
                error = if (passwordHidden) null else nod.friendly(it)
            },
        )
        delay(WATCH_LOOK_MS)
    }

    /** Shows the page and takes input until the owner or Nod ends it. */
    private suspend fun hold(turn: String) {
        turnId = turn
        error = null
        passwordHidden = false
        var failures = 0
        while (true) {
            val ended = stream(turn) { failures = 0 }
            live = false
            if (returned) return
            if ((ended as? ApiException)?.status == HANDOFF_OVER) {
                turnId = null
                picture = null
                nod.requestRefresh()
                delay(WATCH_LOOK_MS)
                return
            }
            failures++
            if (failures < TRIES) {
                delay(RETRY_MS)
                continue
            }
            error = ended?.let(nod::friendly)
            lost = true
            snapshotFlow { lost }.first { !it }
            error = null
            failures = 0
        }
    }

    fun reconnect() {
        lost = false
    }

    /** Returns why the stream ended, or null when the server closed it. */
    private suspend fun stream(turn: String, onPicture: () -> Unit): Throwable? {
        val wanted = AtomicBoolean(true)
        val pictures = Channel<Pair<Bitmap, String>>(Channel.CONFLATED)
        val view = UUID.randomUUID().toString()
        // The read blocks, so it runs on its own: leaving the page must not wait for it.
        val reader = nod.ioScope.launch {
            try {
                val api = nod.runningApi()
                api.streamBrowserHandoff(turn, view, wanted::get) { bytes ->
                    // Nod sends the next picture only after this, so none is ever out of date.
                    val page = api.acknowledgeFrame(turn, view).optString("origin")
                    val bitmap = decode(bytes)
                    if (bitmap != null) pictures.trySend(bitmap to page)
                }
                pictures.close()
            } catch (problem: Exception) {
                pictures.close(problem)
            }
        }
        return try {
            for ((bitmap, page) in pictures) {
                picture = bitmap
                site = page
                live = true
                onPicture()
            }
            null
        } catch (stopped: CancellationException) {
            throw stopped
        } catch (problem: Exception) {
            problem
        } finally {
            wanted.set(false)
            reader.cancel()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val pixels = bounds.outWidth.toLong() * bounds.outHeight
        if (pixels !in 1..MAX_PIXELS) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: OutOfMemoryError) {
        null
    }

    /** Counts up when typed letters did not reach the page. What the keyboard remembers is wrong then. */
    var lostInputs by mutableIntStateOf(0)
        private set

    fun send(inputs: List<BrowserInput>) {
        if (!live || busy || inputs.isEmpty()) return
        queue = inputs.fold(queue, BrowserInputs::add)
        val turn = turnId ?: return
        if (sender?.isActive == true) return
        sender = nod.viewModelScope.launch {
            while (queue.isNotEmpty()) {
                val (now, later) = BrowserInputs.batch(queue)
                queue = later
                val sent = nod.guarded(INPUT_TIMEOUT_MS) {
                    nod.runningApi(INPUT_TIMEOUT_MS.toInt()).startBrowserHandoff(turn, BrowserInputs.toJson(now))
                }
                error = sent.exceptionOrNull()?.let {
                    // What was typed after a failure would land in the wrong place.
                    queue = emptyList()
                    if (now.any { it is BrowserInput.Text || it is BrowserInput.Key }) lostInputs++
                    nod.friendly(it)
                }
            }
        }
    }

    /** "back" or "reload". */
    fun navigate(action: String) = act { turn ->
        nod.runningApi(INPUT_TIMEOUT_MS.toInt()).navigateBrowser(turn, action)
    }

    /** Nod gets the browser back and goes on. It may offer to keep the login. */
    fun giveBack() = act { turn ->
        val json = nod.runningApi(INPUT_TIMEOUT_MS.toInt()).endBrowserHandoff(turn)
        savableLogin = json.optJSONObject("savableLogin")?.optString("host")?.takeIf { it.isNotBlank() }
        returned = true
        nod.requestRefresh()
    }

    fun saveLogin() = act { turn ->
        nod.runningApi().saveBrowserLogin(turn)
        saved = true
    }

    private fun act(block: suspend (String) -> Unit) {
        val turn = turnId ?: return
        if (busy) return
        busy = true
        nod.viewModelScope.launch {
            sender?.join()
            error = nod.guarded(INPUT_TIMEOUT_MS) { block(turn) }.exceptionOrNull()?.let(nod::friendly)
            busy = false
        }
    }

    private companion object {
        const val HANDOFF_OVER = 423
        const val TRIES = 3
        const val RETRY_MS = 1_000L
        const val IDLE_LOOK_MS = 4_000L
        const val WATCH_LOOK_MS = 2_000L
        const val INPUT_TIMEOUT_MS = 75_000L
        const val MAX_PIXELS = 16_000_000L
    }
}
