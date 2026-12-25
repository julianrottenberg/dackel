package nod.client.net

import java.io.BufferedInputStream
import java.net.Socket
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** One open way to Nod, with what was read from it so far. */
internal class Tunnel(val socket: Socket, val input: BufferedInputStream, val key: String) {
    var idleSince = 0L
    var used = false
}

/**
 * All tunnels of the app. The proxy in the phone allows sixteen, so twelve may work and four may wait
 * for the next request. Waiting ones save the handshake when the app asks several things in a row.
 */
internal class Tunnels(
    working: Int = 12,
    private val waiting: Int = 4,
    private val idleMs: Long = 15_000L,
    private val patienceMs: Long = 20_000L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val room = Semaphore(working, true)
    private val idle = ArrayDeque<Tunnel>()

    /** Runs [use] once there is room for another tunnel. */
    fun <T> withRoom(use: () -> T): T {
        val free = try {
            room.tryAcquire(patienceMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!free) throw TransportException("Too many connections at once")
        try {
            return use()
        } finally {
            room.release()
        }
    }

    fun take(key: String): Tunnel? {
        val old: List<Tunnel>
        val found = synchronized(idle) {
            old = dropOld()
            idle.indexOfLast { it.key == key }.takeIf { it >= 0 }?.let { idle.removeAt(it) }
        }
        close(old)
        return found
    }

    fun keep(tunnel: Tunnel) {
        tunnel.idleSince = clock()
        tunnel.used = true
        val old = synchronized(idle) {
            idle.addLast(tunnel)
            dropOld() + buildList { while (idle.size > waiting) add(idle.removeFirst()) }
        }
        close(old)
    }

    fun clear() = close(synchronized(idle) { idle.toList().also { idle.clear() } })

    private fun dropOld(): List<Tunnel> = buildList {
        while (idle.isNotEmpty() && clock() - idle.first().idleSince >= idleMs) add(idle.removeFirst())
    }

    private fun close(tunnels: List<Tunnel>) = tunnels.forEach { runCatching { it.socket.close() } }

    companion object {
        val shared = Tunnels()
    }
}

/** Closes a connection that has taken no byte for a while. A socket's own time limit covers only reading. */
internal class WriteWatch(private val socket: Socket, limitMs: Long) : AutoCloseable {
    private val moved = AtomicLong(System.nanoTime())
    private val limit = TimeUnit.MILLISECONDS.toNanos(limitMs)
    private val step = (limitMs / 4).coerceAtLeast(1)
    private val check = timer.scheduleWithFixedDelay(
        { if (System.nanoTime() - moved.get() > limit) runCatching { socket.close() } },
        step, step, TimeUnit.MILLISECONDS,
    )

    fun moved() = moved.set(System.nanoTime())

    override fun close() {
        check.cancel(false)
    }

    private companion object {
        val timer = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "nod-write-watch").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
    }
}
