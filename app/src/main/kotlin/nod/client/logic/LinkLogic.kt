package nod.client.logic

import java.net.URI

/** What the owner should know about a link before it opens (CON-2). */
data class LinkFacts(val host: String, val encrypted: Boolean, val ownNetwork: Boolean)

object LinkLogic {
    fun factsOf(url: String): LinkFacts {
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host.orEmpty().lowercase()
        return LinkFacts(
            host = host,
            encrypted = uri?.scheme.equals("https", ignoreCase = true),
            ownNetwork = isOwnNetwork(host),
        )
    }

    /** Names in the tailnet and addresses that never leave a home or the phone. */
    private fun isOwnNetwork(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".ts.net") || host.endsWith(".local")) return true
        if (host.startsWith("[")) {
            // Loopback, fc00::/7 and fe80::/10. Every other IPv6 address is somewhere on the internet.
            val address = host.removePrefix("[").removeSuffix("]")
            val first = address.substringBefore(':').toIntOrNull(16) ?: 0
            return address == "::1" || address == "0:0:0:0:0:0:0:1" || first and 0xFE00 == 0xFC00 || first and 0xFFC0 == 0xFE80
        }
        val parts = host.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4) return false
        val (a, b) = parts
        return a == 0 || a == 10 || a == 127 || (a == 100 && b in 64..127) || (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}
