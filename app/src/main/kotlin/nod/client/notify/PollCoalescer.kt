package nod.client.notify

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Calls [trigger] whenever nothing else has made a check for [every]. [age] is the time since the last one. */
suspend fun pollWhenQuiet(
    every: Long,
    age: () -> Long,
    pause: suspend (Long) -> Unit = { delay(it) },
    trigger: () -> Unit,
) {
    var wait = every
    while (currentCoroutineContext().isActive) {
        pause(wait)
        val since = age()
        wait = if (since >= every) every else every - since
        if (since >= every) trigger()
    }
}

/**
 * Turns bursts of SSE `refresh` frames into one poll now and at most one more after a short pause.
 * The conflated channel keeps the newest trigger's round and never builds a queue of coroutines;
 * running polls from one coroutine also guarantees never two polls at once from here.
 */
class PollCoalescer(
    private val pauseMillis: Long = 1_000L,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /** Longer while the screen is off, so a busy turn does not keep the phone awake. */
    private val pauseNow: () -> Long = { pauseMillis },
    private val poll: suspend (Int) -> Unit,
) {
    private val triggers = Channel<Int>(Channel.CONFLATED)

    fun trigger(round: Int) {
        triggers.trySend(round)
    }

    suspend fun run() {
        try {
            while (currentCoroutineContext().isActive) {
                var round = triggers.receive()
                while (true) {
                    val newer = triggers.tryReceive().getOrNull() ?: break
                    round = newer
                }
                poll(round)
                pause(pauseNow())
                val trailing = triggers.tryReceive().getOrNull() ?: continue
                poll(trailing)
                pause(pauseNow())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ClosedReceiveChannelException) {
            // close() ended the coalescer after its current poll.
        }
    }

    fun close() {
        triggers.close()
    }
}
