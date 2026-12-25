package nod.client.logic

import java.net.URI

enum class OwnPage {
    CHAT,
    TASKS,
    APPS,
    CHANNELS,
    USAGE,
    VAULT,
    FILES,
    SETTINGS,
    NOD_SETTINGS,
    MODELS,
    MEMORY,
    COMPUTER_USE,
    PRIVACY,
    HELPER,
    PREPARED,
}

/** [appId] is set when the link leads to the form of one app; [botId] when it is a helper's chat. */
data class OwnPageLink(
    val page: OwnPage,
    val appId: String? = null,
    val botId: String? = null,
    val addCard: Boolean = false,
    val preparedId: String? = null,
)

/** Nod's own pages, as its messages link to them. Some of them have a screen in the app. */
object OwnPages {
    private val paths = mapOf(
        "/" to OwnPage.CHAT,
        "/tasks" to OwnPage.TASKS,
        "/apps" to OwnPage.APPS,
        "/channels" to OwnPage.CHANNELS,
        "/usage" to OwnPage.USAGE,
        "/trust" to OwnPage.USAGE,
        "/vault" to OwnPage.VAULT,
        "/artifacts" to OwnPage.FILES,
        "/settings" to OwnPage.SETTINGS,
        "/settings/notifications" to OwnPage.NOD_SETTINGS,
        "/settings/voice" to OwnPage.NOD_SETTINGS,
        "/settings/models" to OwnPage.MODELS,
        "/settings/memory" to OwnPage.MEMORY,
        "/memory" to OwnPage.MEMORY,
        "/settings/computer-use" to OwnPage.COMPUTER_USE,
        "/settings/privacy" to OwnPage.PRIVACY,
    )

    private val botPath = Regex("^/bot/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$", RegexOption.IGNORE_CASE)
    private val preparedPath = Regex("^/prepared/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$", RegexOption.IGNORE_CASE)

    /** Pages the app cannot show, because they only exist in Nod on a computer. */
    fun hasScreen(page: OwnPage): Boolean = page != OwnPage.COMPUTER_USE && page != OwnPage.PRIVACY

    /** For a path such as "/apps?connect=…" or "/vault?add=card". Anything else is no own page. */
    fun at(path: String): OwnPageLink? {
        if (!path.startsWith("/") || path.startsWith("//") || path.contains('#')) return null
        if (path.any { it.isWhitespace() || Character.isWhitespace(it) || Character.isSpaceChar(it) || Character.isISOControl(it) }) return null
        AppSignIn.formIn(path)?.let { return OwnPageLink(OwnPage.APPS, it) }
        if (path == "/vault?add=card") return OwnPageLink(OwnPage.VAULT, addCard = true)
        if (path.contains('?')) return null
        botPath.matchEntire(path)?.let { return OwnPageLink(OwnPage.HELPER, botId = it.groupValues[1]) }
        preparedPath.matchEntire(path)?.let { return OwnPageLink(OwnPage.PREPARED, preparedId = it.groupValues[1]) }
        return paths[path]?.let(::OwnPageLink)
    }

    /** The same for a whole address, when it is on the [server] the app talks to. */
    fun of(url: String, server: String): OwnPageLink? {
        if (url.startsWith("/")) return at(url)
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val own = runCatching { URI(server) }.getOrNull() ?: return null
        val same = uri.host != null && uri.host.equals(own.host, ignoreCase = true) &&
            uri.scheme.equals(own.scheme, ignoreCase = true) && port(uri) == port(own)
        if (!same || uri.rawUserInfo != null || uri.rawFragment != null) return null
        return at(uri.rawPath.orEmpty() + uri.rawQuery?.let { "?$it" }.orEmpty())
    }

    private fun port(uri: URI): Int = if (uri.port >= 0) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
}
