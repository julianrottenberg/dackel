package nod.client.ts

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/**
 * Android's default-network callback (NET-2). Android answers registration at once with the network
 * that is already there, which is not a change, so that callback is ignored. Another network is news.
 * Usable from the watch service and from the foreground alike; call [stop] in onDestroy.
 */
class NetworkWatch(context: Context, private val onAvailable: () -> Unit) {
    private val appContext = context.applicationContext
    private val manager get() = appContext.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()

    @Volatile
    private var started = false
    private var known: Network? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val deliver = synchronized(lock) {
                val same = network == known
                known = null
                started && !same
            }
            if (deliver) onAvailable()
        }
    }

    fun start() {
        synchronized(lock) {
            if (started) return
            val cm = manager ?: return
            known = cm.activeNetwork
            try {
                cm.registerDefaultNetworkCallback(callback)
                started = true
            } catch (_: Exception) {
                started = false
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            try {
                manager?.unregisterNetworkCallback(callback)
            } catch (_: Exception) {
                // Already unregistered by the system.
            }
        }
    }
}
