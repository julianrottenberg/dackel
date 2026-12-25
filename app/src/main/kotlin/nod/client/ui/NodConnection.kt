package nod.client.ui

import android.app.NotificationManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nod.client.R
import nod.client.data.AppSettings
import nod.client.data.parseServerUrl
import nod.client.data.validHostname
import nod.client.logic.ConnectionState
import nod.client.net.PhoneKey
import nod.client.notify.NotificationScheduler
import nod.client.ts.TailscaleStart
import nod.client.widget.NodWidget

enum class ConnectProblem { ADDRESS, TOKEN }

/** What the owner types into the connection form. It stays in memory until Nod has accepted it. */
class ConnectForm(address: String = "") {
    var address by mutableStateOf(address)
    var token by mutableStateOf("")
    var authKey by mutableStateOf("")
    var problem by mutableStateOf<ConnectProblem?>(null)

    /** Why the last try did not work. What was typed is still there. */
    var failure by mutableStateOf<String?>(null)

    /** How many unsent messages and files the next tap gives up. Zero until the owner was told. */
    var unsent by mutableIntStateOf(0)
}

/**
 * Setting up, changing and ending the connection. A new address or token is only a candidate until
 * Nod itself has answered to it. Until then nothing of the old connection is written over or deleted.
 */
class NodConnection(private val controller: NodController) {
    private val context: Context get() = controller.getApplication()

    var form by mutableStateOf(ConnectForm())
        private set

    private class Candidate(val previous: AppSettings, val target: AppSettings, val restarted: Boolean) {
        val moves: Boolean get() = previous.serverUrl != target.serverUrl
    }

    /** The one that waits for the sign-in in the browser. */
    private var candidate: Candidate? = null
    val pending: Boolean get() = candidate != null

    fun resetForm() {
        form = ConnectForm(controller.settings?.serverUrl.orEmpty())
    }

    /** The saved token goes to the saved server only. A new address needs its token typed again. */
    fun save() {
        if (controller.connecting) return
        val form = form
        val previous = controller.settings ?: AppSettings(hostname = validHostname(null))
        val address = parseServerUrl(form.address)
        val typed = form.token.trim()
        val token = typed.ifBlank { previous.token.takeIf { address == previous.serverUrl }.orEmpty() }
        form.failure = null
        form.problem = when {
            address == null -> ConnectProblem.ADDRESS
            token.isBlank() -> ConnectProblem.TOKEN
            else -> null
        }
        if (address == null || token.isBlank()) return
        val moves = address != previous.serverUrl
        val unsent = if (moves && previous.isValid()) controller.outbox.size + controller.uploads.size else 0
        if (unsent > form.unsent) {
            form.unsent = unsent
            return
        }
        // Another computer under Nod's name is accepted only by typing Nod's token again (NET-8).
        val pinned = !moves && !(controller.peerChanged && typed.isNotEmpty())
        val target = previous.copy(
            serverUrl = address,
            token = token,
            tailscalePeerId = if (pinned) previous.tailscalePeerId else "",
        )
        val authKey = form.authKey.takeIf { it.isNotBlank() }
        val restart = !pinned || authKey != null || !controller.nodeRunning
        candidate = null
        controller.connecting = true
        controller.connectionState = ConnectionState.Connecting
        controller.viewModelScope.launch {
            try {
                controller.withConnection {
                    val started = controller.guarded {
                        if (restart) controller.node.restart(context, target, authKey) else controller.node.start(context, target)
                    }
                    finish(Candidate(previous, target, restart), started)
                }
            } finally {
                controller.connecting = false
            }
            controller.requestRefresh()
        }
    }

    /** After the sign-in in the browser. The app also looks by itself when it comes back. */
    fun checkAgain() {
        if (controller.connecting) return
        if (candidate == null && controller.settings?.isValid() != true) {
            controller.connectionState = ConnectionState.NotSetUp
            return
        }
        controller.connecting = true
        controller.connectionState = ConnectionState.Connecting
        controller.viewModelScope.launch {
            try {
                controller.refreshNow()
            } finally {
                controller.connecting = false
            }
            controller.requestRefresh()
        }
    }

    /** Looks whether the sign-in for the candidate is done. Runs under the refresh lock. */
    internal suspend fun continueSignIn() {
        val waiting = candidate ?: return
        finish(waiting, controller.guarded { controller.node.refresh(context, waiting.target) })
    }

    private suspend fun finish(tried: Candidate, outcome: Result<TailscaleStart>) {
        val started = outcome.getOrElse { return giveUp(tried, controller.friendly(it)) }
        controller.applyStartState(started)
        when (started) {
            is TailscaleStart.Running -> {
                val answer = controller.guarded { controller.apiFor(tried.target, started).state() }
                val error = answer.exceptionOrNull()
                if (error != null) giveUp(tried, controller.friendly(error, tried.target.token)) else keep(tried, started)
            }
            is TailscaleStart.NeedsLogin -> {
                controller.showSignIn(started)
                // The first set-up has nothing to lose, and it has to survive the way through the browser.
                if (tried.previous.isValid()) candidate = tried else keep(tried, null)
            }
            is TailscaleStart.Failed -> giveUp(tried, controller.startMessage(started))
        }
    }

    /** Nod has answered. From here on the new connection counts, and what belongs to another server goes. */
    private suspend fun keep(tried: Candidate, running: TailscaleStart.Running?) {
        candidate = null
        val old = tried.previous
        // The owner may have changed another setting while this ran.
        val now = (controller.settings ?: tried.target).connectedAs(tried.target)
        controller.settings = now
        if (!controller.write(now)) {
            controller.settings = (controller.settings ?: old).connectedAs(old)
            return giveUp(tried, controller.text(R.string.settings_not_saved))
        }
        PhoneKey.accept()
        controller.connectionReplaced()
        if (tried.moves) {
            controller.forgetServer()
            controller.forgetTyped()
            withContext(Dispatchers.IO) { NodWidget.forget(context) }
        } else if (old.token != now.token) {
            // Another token can belong to another Nod behind the same address. What waits to be sent stays.
            controller.forgetChats()
        }
        if (tried.moves || old.token != now.token) {
            // The running checks still ask the old server.
            NotificationScheduler(context).cancel()
            forgetNotifications()
        }
        NotificationScheduler(context).apply(now.notificationMode)
        form = ConnectForm(now.serverUrl)
        if (running == null) return
        controller.pin(running)
        controller.loginUrl = ""
        controller.connectionState = ConnectionState.Connected
        if (!tried.moves && old.token != now.token && PhoneKey.isKey(old.token)) {
            controller.guarded { controller.apiFor(now, running).giveBack(old.token) }
        }
    }

    /** The old connection goes on as if nothing had been tried. */
    private suspend fun giveUp(tried: Candidate, reason: String) {
        candidate = null
        controller.loginUrl = ""
        form.failure = reason
        val old = controller.settings?.takeIf { tried.previous.isValid() }
        if (old == null) {
            controller.connectionState = ConnectionState.Failed(reason)
            return
        }
        controller.connectionState = ConnectionState.Connecting
        if (tried.restarted) controller.guarded { controller.node.restart(context, old) }
        controller.refreshOnce()
    }

    private fun AppSettings.connectedAs(other: AppSettings) =
        copy(serverUrl = other.serverUrl, token = other.token, tailscalePeerId = other.tailscalePeerId)

    /** Ends the connection for good: this phone's key, its place in the tailnet and everything of Nod's on it. */
    fun signOut() {
        val current = controller.settings ?: return
        if (controller.connecting || controller.sampleMode) return
        controller.connecting = true
        controller.viewModelScope.launch {
            try {
                controller.withConnection { signOut(current) }
            } finally {
                controller.connecting = false
            }
        }
    }

    private suspend fun signOut(current: AppSettings) {
        // Reading may cost money, and Nod may take ten seconds to answer.
        controller.talk.stop()
        controller.stopReading()
        val told = !PhoneKey.isKey(current.token) ||
            controller.guarded(TELL_MS) { controller.runningApi().giveBack(current.token) }.getOrDefault(false)
        candidate = null
        NotificationScheduler(context).cancel()
        val empty = (controller.settings ?: current).copy(serverUrl = "", token = "", tailscalePeerId = "", aloudOnline = false, aloudAccounts = emptyMap())
        controller.settings = empty
        val written = controller.write(empty)
        PhoneKey.retire(current.token)
        controller.connectionReplaced()
        controller.forgetServer()
        controller.forgetTyped()
        clearCopied(context)
        val left = withContext(Dispatchers.IO) { controller.node.signOut(context) }
        forgetNotifications()
        withContext(Dispatchers.IO) { NodWidget.forget(context) }
        controller.signedOut()
        form = ConnectForm().apply {
            failure = when {
                !written -> controller.text(R.string.settings_not_saved)
                !told -> controller.text(R.string.signed_out_untold)
                !left -> controller.text(R.string.signed_out_tailnet)
                else -> null
            }
        }
    }

    /** What was shown and noted of one server means nothing on the next. */
    private suspend fun forgetNotifications() = withContext(Dispatchers.IO) {
        context.getSystemService(NotificationManager::class.java)?.cancelAll()
        nod.client.notify.AlertStore(context).clear()
    }

    private companion object {
        const val TELL_MS = 10_000L
    }
}
