package nod.client

import java.util.concurrent.CopyOnWriteArrayList
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import org.json.JSONObject

/** A server that answers with what a test wrote down for a method and a path. Anything else is a 404. */
internal class FakeNod : HttpTransport {
    val requests = CopyOnWriteArrayList<HttpRequest>()
    private val answers = HashMap<String, (HttpRequest) -> HttpResponse>()
    val api = NodApiClient(this, "synthetic-test-token-not-a-real-secret")

    fun on(route: String, body: String, status: Int = 200, headers: Map<String, String> = emptyMap()) =
        on(route) { HttpResponse(status, headers, body) }

    fun on(route: String, answer: (HttpRequest) -> HttpResponse) {
        synchronized(answers) { answers[route] = answer }
    }

    fun sent(route: String): List<JSONObject> = requests.filter { it.route() == route }.map { JSONObject(it.text().ifBlank { "{}" }) }

    /** "POST /api/vault {…}", for the last request. */
    fun last(): String = requests.last().let { (it.route() + " " + it.text()).trim() }

    private fun HttpRequest.route() = "$method $path"

    /** org.json writes a slash as \\/, which means the same. */
    private fun HttpRequest.text() = body?.toString(Charsets.UTF_8).orEmpty().replace("\\/", "/")

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val answer = synchronized(answers) { answers[request.route()] }
        return answer?.invoke(request) ?: HttpResponse(404, emptyMap(), """{"error":"Not here"}""")
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult {
        requests += request
        return StreamResult(404, "")
    }

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult {
        val answer = execute(request)
        onHeaders(answer.status, answer.headers)
        val bytes = answer.body.toByteArray()
        if (answer.status in 200..299) onBytes(bytes, bytes.size)
        return DownloadResult(answer.status, if (answer.status in 200..299) "" else answer.body)
    }
}
