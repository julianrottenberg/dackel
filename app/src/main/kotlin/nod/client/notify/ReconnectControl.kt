package nod.client.notify

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import nod.client.ts.TailscaleManager
import java.util.concurrent.atomic.AtomicInteger

/** Holds the service's reconnect backoff and lets a new network cut a reconnect wait short (NET-2). */
class ReconnectControl {
    val attempt: AtomicInteger = AtomicInteger(0)
    private val lock = Any()
    private var pending = CompletableDeferred<Unit>()

    suspend fun awaitBackoff(millis: Long) {
        val signal = synchronized(lock) { pending }
        withTimeoutOrNull(millis.coerceAtLeast(0L)) { signal.await() }
        synchronized(lock) {
            if (pending === signal) pending = CompletableDeferred()
        }
    }

    /** A default network appeared: tell tsbridge (NET-2), reset backoff and wake the loop now. */
    fun networkAvailable(notifyTailscale: () -> Unit = { TailscaleManager.networkChanged() }) {
        notifyTailscale()
        attempt.set(0)
        val signal = synchronized(lock) {
            val current = pending
            pending = CompletableDeferred()
            current
        }
        signal.complete(Unit)
    }
}
