package nod.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nod.client.logic.ConnectionLogic
import nod.client.net.NodApiClient

/** What one of Nod's setup pages shows, and the changes that are on their way. */
class Desk<T : Any> internal constructor(private val nod: NodController, private val read: (NodApiClient) -> T) {
    var data by mutableStateOf<T?>(null)
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
        private set
    var busy by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Counts up when everything is thrown away. An answer from before that comes too late. */
    private var round = 0

    /** Counts changes. What was read before one no longer holds after it. */
    private var changes = 0

    /** Readings by number. One that answers after a newer one has nothing left to say. */
    private var started = 0
    private var answered = 0
    private val line = Mutex()

    suspend fun load() {
        if (nod.sampleMode) return
        val mine = round
        val before = changes
        val turn = ++started
        loading = true
        try {
            val outcome = nod.guarded { read(nod.runningApi()) }
            if (mine != round || turn < answered) return
            answered = turn
            outcome.fold(
                onSuccess = {
                    if (before == changes) data = it
                    error = null
                },
                onFailure = { error = nod.friendly(it) },
            )
        } finally {
            if (mine == round && turn == started) loading = false
        }
    }

    fun refresh() {
        nod.viewModelScope.launch { load() }
    }

    /**
     * Runs one change, one after the other. What [block] returns is shown at once. Without an
     * answer, or when it failed, the page is read again: the change may have happened anyway.
     */
    fun change(
        key: String,
        onDone: () -> Unit = {},
        onFailed: (String) -> Unit = { nod.notice = it },
        timeoutMs: Long = ConnectionLogic.TIMEOUT_MS,
        block: (NodApiClient) -> T?,
    ) {
        if (key in busy) return
        if (nod.sampleMode) {
            onDone()
            return
        }
        busy = busy + key
        val mine = round
        nod.viewModelScope.launch {
            line.withLock {
                if (mine != round) return@launch
                val outcome = nod.guarded(timeoutMs) { block(nod.runningApi(timeoutMs.toInt())) }
                if (mine != round) return@launch
                changes++
                val answer = outcome.getOrNull()
                if (answer != null) {
                    data = answer
                    error = null
                }
                busy = busy - key
                outcome.fold(onSuccess = { onDone() }, onFailure = { onFailed(nod.friendly(it)) })
                if (answer == null) load()
            }
        }
    }

    fun clear() {
        round++
        data = null
        error = null
        loading = false
        busy = emptySet()
    }
}
