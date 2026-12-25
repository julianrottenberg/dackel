package nod.client.data

import android.os.CancellationSignal
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Reads from another app's provider for a limited time (APP-3). A provider can block for as long as
 * it likes, and a blocked call can't always be interrupted. So each read has a thread of its own,
 * which is left behind when the time is up. After one such read no other one starts.
 */
class ProviderDeadline(private val limitMs: Long) {
    private class Read(val signal: CancellationSignal, val stop: () -> Unit)

    @Volatile
    private var current: Read? = null

    @Volatile
    private var over = false

    /** The value of [block], or null when it failed or took too long. A value that comes late goes to [discard]. */
    fun <T : Any> read(discard: (T) -> Unit, block: (CancellationSignal) -> T): T? {
        val answer = CompletableFuture<T?>()
        val signal = CancellationSignal()
        current = Read(signal) { answer.complete(null) }
        if (over) return null
        thread(name = "shared-file", isDaemon = true) {
            val value = runCatching { block(signal) }.getOrNull()
            if (!answer.complete(value) && value != null) discard(value)
        }
        return try {
            answer.get(limitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            stop()
            // The value may have arrived in the same moment. Then it counts.
            answer.get()
        } finally {
            current = null
        }
    }

    /** Ends the read that is going on. Its stream is closed too, so that a read waiting on it can end. */
    fun stop() {
        over = true
        val read = current ?: return
        read.stop()
        runCatching { read.signal.cancel() }
    }
}
