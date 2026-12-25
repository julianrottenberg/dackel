package nod.client.net

import java.security.MessageDigest

/**
 * A phone's own key for the door on Nod's server (`door/`, GATE-13). With such a key the app never
 * talks to Nod directly: every request goes to the door, which lets through what this app needs.
 * Nod's own token has another form, so the key itself says which way to go.
 */
object PhoneKey {
    const val DOOR = "/phone"
    private val FORM = Regex("^phone_[A-Za-z0-9_-]{43}$")

    @Volatile private var retired: ByteArray? = null

    fun isKey(token: String): Boolean = FORM.matches(token)

    /**
     * From now on no live stream may use [token], also none that began before the swap: the notification
     * service keeps its stream for hours. Only the token's hash stays here.
     */
    fun retire(token: String) {
        retired = hash(token)
    }

    fun isRetired(token: String): Boolean = retired?.let { MessageDigest.isEqual(it, hash(token)) } == true

    /** The owner typed a token, perhaps the same one again. */
    fun accept() {
        retired = null
    }

    private fun hash(token: String) = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
}

/** Sends every request to the door. */
internal class DoorTransport(private val inner: HttpTransport) : HttpTransport {
    private fun HttpRequest.toDoor() = copy(path = PhoneKey.DOOR + path)

    override fun execute(request: HttpRequest): HttpResponse = inner.execute(request.toDoor())

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult = inner.stream(request.toDoor(), onLine)

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult = inner.download(request.toDoor(), onHeaders, onBytes)
}
