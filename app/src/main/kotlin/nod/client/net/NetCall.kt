package nod.client.net

import java.net.Socket

/**
 * The connections one task of the app has open. A read blocks its thread, so ending the task means
 * closing them: otherwise a request nobody waits for any more keeps its tunnel up to its time limit.
 */
class NetCall {
    private val open = HashSet<Socket>()
    private var ended = false

    internal fun add(socket: Socket) {
        synchronized(open) { if (!ended) return Unit.also { open += socket } }
        runCatching { socket.close() }
        throw TransportException("The request was given up")
    }

    internal fun remove(socket: Socket) {
        synchronized(open) { open -= socket }
    }

    fun cancel() {
        val left = synchronized(open) {
            ended = true
            open.toList().also { open.clear() }
        }
        left.forEach { runCatching { it.close() } }
    }

    companion object {
        /** The task that runs on this thread. The app passes it on with its coroutines. */
        val current = ThreadLocal<NetCall?>()
    }
}
