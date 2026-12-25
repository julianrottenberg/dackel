package nod.client.ts

import android.content.Context
import nod.client.data.AppSettings
import nod.client.data.NOD_APP_TAG
import nod.client.data.TailscaleKeyStore
import nod.client.data.tailscaleTags
import nod.client.tsbridge.Config
import nod.client.tsbridge.Tsbridge
import org.json.JSONObject

sealed class TailscaleStart {
    data class Running(
        val proxyPort: Int,
        val credential: String,
        val peerStableId: String?,
        val tagged: Boolean = false,
        /** When the sign-in runs out, as RFC 3339. Empty when it does not. */
        val keyExpiry: String = "",
    ) : TailscaleStart()
    data class NeedsLogin(val loginUrl: String) : TailscaleStart()
    /** [code] names the reasons the app words itself; everything else is Tailscale's own text. */
    data class Failed(
        val message: String,
        val tagRefused: Boolean = false,
        val code: String = "",
    ) : TailscaleStart()
}

/**
 * Owns the one in-app Tailscale node from :bridge (tsbridge). All calls may block on the
 * network, so callers use a background dispatcher. Secrets never reach logs or toString.
 */
object TailscaleManager : TailscaleNode {
    private const val SIGN_OUT_MS = 10_000L
    private val lock = Any()
    private var state: TailscaleStart? = null
    private var stateHost: String? = null
    private var peerChangesBefore = 0

    override fun start(context: Context, settings: AppSettings, authKey: String?): TailscaleStart = synchronized(lock) {
        val host = settings.serverHost ?: return TailscaleStart.Failed("Invalid Nod server address")
        val cached = state
        if (stateHost == host && cached is TailscaleStart.Running) return cached
        if (stateHost == host && cached is TailscaleStart.NeedsLogin) {
            val refreshed = refreshRunning(context, settings)
            if (refreshed != null) return refreshed
            return TailscaleStart.NeedsLogin(cached.loginUrl.ifEmpty { runCatching { Tsbridge.loginURL() }.getOrDefault("") })
        }
        // The owner is trying another address right now. A check in the background must not get in between.
        if (cached != null) return TailscaleStart.Failed("Tailscale serves another address", code = "other-address")
        val key = try {
            TailscaleKeyStore.unwrapOrCreate(context)
        } catch (_: Exception) {
            return TailscaleStart.Failed("Tailscale state key is unavailable")
        }
        try {
            val config = Config().apply {
                stateDir = stateDir(context).absolutePath
                hostname = settings.hostname
                allowedHost = host
                gateStableID = settings.tailscalePeerId
                timeoutMs = 30_000L
                tagForNod = tailscaleTags(settings.tailscaleTag).isNotEmpty()
            }
            peerChangesBefore = peerChanges()
            try {
                Tsbridge.start(config, key, authKey.orEmpty())
                val running = buildRunning(settings)
                state = running
                stateHost = host
                running
            } catch (error: Exception) {
                val code = error.message ?: ""
                when {
                    code == "needs-login" -> {
                        val url = runCatching { Tsbridge.loginURL() }.getOrDefault("")
                        val result = TailscaleStart.NeedsLogin(url)
                        state = result
                        stateHost = host
                        result
                    }
                    code == "tags-refused" -> {
                        val message = runCatching {
                            JSONObject(Tsbridge.status()).optString("errorMessage", "")
                        }.getOrDefault("")
                        TailscaleStart.Failed(
                            message.ifBlank { "Tailscale refused the tag $NOD_APP_TAG" },
                            tagRefused = true,
                        )
                    }
                    else -> TailscaleStart.Failed(messageFor(code), code = code.ifBlank { "failed" })
                }
            }
        } finally {
            key.fill(0)
        }
    }

    /** Check again after the browser sign-in; the node stays up while it needs login. */
    override fun refresh(context: Context, settings: AppSettings): TailscaleStart = synchronized(lock) {
        val host = settings.serverHost ?: return TailscaleStart.Failed("Invalid Nod server address")
        if (stateHost == host && state is TailscaleStart.Running) return state!!
        refreshRunning(context, settings) ?: run {
            val cached = state
            if (stateHost == host && cached is TailscaleStart.NeedsLogin) {
                val url = runCatching { Tsbridge.loginURL() }.getOrDefault("")
                TailscaleStart.NeedsLogin(url).also { state = it }
            } else {
                TailscaleStart.Failed("Tailscale is not connected", code = "failed")
            }
        }
    }

    fun ensureStarted(context: Context, settings: AppSettings): TailscaleStart =
        start(context, settings, null)

    override fun restart(context: Context, settings: AppSettings, authKey: String?): TailscaleStart = synchronized(lock) {
        stop()
        start(context, settings, authKey)
    }

    override fun recheck(context: Context, settings: AppSettings): TailscaleStart = synchronized(lock) {
        val backend = runCatching { JSONObject(Tsbridge.status()).optString("backendState", "") }.getOrDefault("")
        if (backend == "NeedsLogin" && stateHost == settings.serverHost && state is TailscaleStart.Running) {
            state = TailscaleStart.NeedsLogin(loginUrl())
        }
        start(context, settings, null)
    }

    override fun pin(peer: String): Boolean = synchronized(lock) { runCatching { Tsbridge.pinGate(peer) }.isSuccess }

    override fun signOut(context: Context): Boolean = synchronized(lock) {
        val told = runCatching { Tsbridge.logout(SIGN_OUT_MS) }.isSuccess
        stop()
        // The bridge deletes its state only while a node runs. Without one the keys would stay and count.
        stateDir(context).deleteRecursively()
        told
    }

    private fun stateDir(context: Context) = java.io.File(context.noBackupFilesDir, "tailscale")

    fun stop(): Unit = synchronized(lock) {
        runCatching { Tsbridge.stop() }
        state = null
        stateHost = null
    }

    override fun peerChanged(): Boolean = synchronized(lock) { peerChanges() > peerChangesBefore }

    private fun peerChanges(): Int = runCatching { JSONObject(Tsbridge.counters()).optInt("peerChanged") }.getOrDefault(0)

    /** The phone's default network is another one (NET-2). Without a node there is nobody to tell. */
    fun networkChanged() {
        runCatching { Tsbridge.networkChanged() }
    }

    override fun loginUrl(): String = runCatching { Tsbridge.loginURL() }.getOrDefault("")

    private fun refreshRunning(context: Context, settings: AppSettings): TailscaleStart? {
        val status = runCatching { JSONObject(Tsbridge.status()) }.getOrNull() ?: return null
        if (status.optString("backendState", "") != "Running") return null
        return buildRunning(settings).also {
            state = it
            stateHost = settings.serverHost
        }
    }

    private fun buildRunning(settings: AppSettings): TailscaleStart.Running {
        val port = Tsbridge.proxyEndpoint().toInt()
        val credential = Tsbridge.proxyCredential()
        val peerId = findPeerStableId(settings)
        val expiry = runCatching { JSONObject(Tsbridge.status()).optString("selfKeyExpiry", "") }.getOrDefault("")
        return TailscaleStart.Running(port, credential, peerId, runningTagged(), expiry)
    }

    fun runningTagged(): Boolean {
        val status = runCatching { JSONObject(Tsbridge.status()) }.getOrNull() ?: return false
        val tags = status.optJSONArray("selfTags") ?: return false
        for (i in 0 until tags.length()) {
            if (tags.optString(i) == NOD_APP_TAG) return true
        }
        return false
    }

    private fun findPeerStableId(settings: AppSettings): String? {
        val status = runCatching { JSONObject(Tsbridge.status()) }.getOrNull() ?: return null
        val host = settings.serverHost ?: return null
        val peers = status.optJSONArray("peers") ?: return null
        for (i in 0 until peers.length()) {
            val peer = peers.optJSONObject(i) ?: continue
            val name = peer.optString("name", "").trimEnd('.')
            val stable = peer.optString("stableID", "")
            if (stable.isNotBlank() && (name == host || name.startsWith("$host."))) return stable
        }
        return null
    }

    fun statusText(): String {
        val status = runCatching { JSONObject(Tsbridge.status()) }.getOrNull()
            ?: return "Stopped"
        val backend = status.optString("backendState", "Stopped")
        return if (backend == "Running") "Connected" else backend
    }

    private fun messageFor(code: String): String = when {
        code == "no-network" -> "The phone is offline"
        code == "timeout" -> "Tailscale sign-in timed out"
        code == "state-unreadable" -> "Tailscale state is unreadable"
        code == "internal" -> "Tailscale is already starting or stopping"
        code == "tags-refused" -> "Tailscale refused the tag $NOD_APP_TAG"
        else -> "Tailscale could not start"
    }
}
