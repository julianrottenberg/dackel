package nod.client

import nod.client.model.ModelParser
import nod.client.net.ApiException
import nod.client.net.DownloadResult
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.StreamResult
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

private class HandoffTransport : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    val responses = ArrayDeque<() -> HttpResponse>()
    var downloadStatus = 200
    var downloadHeaders = emptyMap<String, String>()
    var downloadBytes = ByteArray(0)
    var downloadErrorBody = ""
    var downloadChunks = 1

    override fun execute(request: HttpRequest): HttpResponse {
        requests += request
        val next = responses.removeFirstOrNull() ?: return HttpResponse(500, emptyMap(), """{"error":"no stub"}""")
        return next()
    }

    override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult {
        requests += request
        return StreamResult(500, """{"error":"not used"}""")
    }

    override fun download(
        request: HttpRequest,
        onHeaders: (Int, Map<String, String>) -> Unit,
        onBytes: (ByteArray, Int) -> Unit,
    ): DownloadResult {
        requests += request
        if (downloadStatus !in 200..299) return DownloadResult(downloadStatus, downloadErrorBody)
        onHeaders(downloadStatus, downloadHeaders)
        val chunks = downloadChunks.coerceAtLeast(1)
        val size = downloadBytes.size
        for (index in 0 until chunks) {
            val from = size * index / chunks
            val to = size * (index + 1) / chunks
            if (to > from) onBytes(downloadBytes.copyOfRange(from, to), to - from)
        }
        return DownloadResult(downloadStatus, "")
    }
}

private fun lengthPrefix(size: Int): ByteArray = byteArrayOf(
    ((size ushr 24) and 0xff).toByte(),
    ((size ushr 16) and 0xff).toByte(),
    ((size ushr 8) and 0xff).toByte(),
    (size and 0xff).toByte(),
)

private fun framed(bytes: ByteArray): ByteArray =
    ByteArrayOutputStream().apply {
        write(lengthPrefix(bytes.size))
        write(bytes)
    }.toByteArray()

@RunWith(RobolectricTestRunner::class)
class BrowserHandoffTest {
    private val token = "synthetic-test-token-not-a-real-secret"
    private val turnId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"

    private fun keys(obj: JSONObject): Set<String> {
        val result = LinkedHashSet<String>()
        val it = obj.keys()
        while (it.hasNext()) result += it.next()
        return result
    }

    private fun bodyOf(request: HttpRequest): JSONObject =
        JSONObject(String(request.body!!, Charsets.UTF_8))

    private fun assertRoute(request: HttpRequest, method: String, path: String) {
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Content-Type"])
        assertFalse(request.headers.keys.any { it.equals("Host", ignoreCase = true) })
    }

    @Test
    fun browserStateReadsTheBrowserRouteAndParsesTheSession() {
        val transport = HandoffTransport()
        transport.responses += {
            HttpResponse(
                200,
                emptyMap(),
                """{"currentBrowser":{"browserId":"session-1","title":"Sign in to example.org","status":"waiting","lastActivityAt":"2026-01-02T03:04:05Z"}}""",
            )
        }
        val json = NodApiClient(transport, token).browserState()
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/browser", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Accept"])
        assertEquals(null, request.body)
        val state = ModelParser.parseBrowserState(json)
        assertTrue(state.active)
        assertEquals("session-1", state.browserId)
        assertEquals("Sign in to example.org", state.title)
        assertEquals("waiting", state.status)
        assertEquals("2026-01-02T03:04:05Z", state.lastActivityAt)
    }

    @Test
    fun browserStateWithoutASessionIsInactive() {
        val none = ModelParser.parseBrowserState(JSONObject("""{"currentBrowser":null}"""))
        assertFalse(none.active)
        assertEquals("", none.browserId)
        val missing = ModelParser.parseBrowserState(JSONObject("{}"))
        assertFalse(missing.active)
    }

    @Test
    fun browserScreenReturnsTheImageBytesAsOneStream() {
        val transport = HandoffTransport()
        val png = ByteArray(900) { index -> (index % 251).toByte() }
        transport.downloadStatus = 200
        transport.downloadHeaders = mapOf("content-length" to png.size.toString(), "x-screen-state" to "live")
        transport.downloadBytes = png
        transport.downloadChunks = 7
        val screen = NodApiClient(transport, token).browserScreen()
        assertEquals(png.toList(), screen.toList())
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/browser/screen", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("image/png", request.headers["Accept"])
        assertEquals(null, request.body)
    }

    @Test
    fun browserScreenRefusalCarriesNodsMessage() {
        val transport = HandoffTransport()
        transport.downloadStatus = 423
        transport.downloadErrorBody = """{"error":"Browser observations are paused during credential entry."}"""
        try {
            NodApiClient(transport, token).browserScreen()
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(423, error.status)
            assertEquals("Browser observations are paused during credential entry.", error.message)
            assertFalse(error.message!!.contains(token))
        }
    }

    @Test
    fun handoffCallsCarryTheTurnIdOnTheirOwnRoutes() {
        val transport = HandoffTransport()
        repeat(6) { transport.responses += { HttpResponse(200, emptyMap(), """{"ok":true}""") } }
        val api = NodApiClient(transport, token)
        api.startBrowserHandoff(turnId, JSONArray("""[{"type":"text","text":"hi"}]"""))
        api.acknowledgeFrame(turnId, "view-1")
        api.endBrowserHandoff(turnId)
        api.saveBrowserLogin(turnId)
        api.navigateBrowser(turnId, "back")
        api.navigateBrowser(turnId, "reload")
        val requests = transport.requests
        assertRoute(requests[0], "POST", "/api/browser-handoff")
        assertEquals(setOf("turnId", "inputs"), keys(bodyOf(requests[0])))
        assertEquals(turnId, bodyOf(requests[0]).getString("turnId"))
        assertEquals(1, bodyOf(requests[0]).getJSONArray("inputs").length())
        assertRoute(requests[1], "POST", "/api/browser-handoff/frame-ack")
        assertEquals(setOf("turnId", "view"), keys(bodyOf(requests[1])))
        assertEquals("view-1", bodyOf(requests[1]).getString("view"))
        assertRoute(requests[2], "POST", "/api/browser-handoff/done")
        assertEquals(setOf("turnId"), keys(bodyOf(requests[2])))
        assertRoute(requests[3], "POST", "/api/browser-handoff/save-login")
        assertEquals(setOf("turnId"), keys(bodyOf(requests[3])))
        assertRoute(requests[4], "POST", "/api/browser-handoff/navigate")
        assertEquals(setOf("turnId", "action"), keys(bodyOf(requests[4])))
        assertEquals("back", bodyOf(requests[4]).getString("action"))
        assertEquals("reload", bodyOf(requests[5]).getString("action"))
        requests.forEach { assertFalse(it.toString().contains(token)) }
    }

    @Test
    fun navigateRefusesAnythingButBackOrReloadAndNeedsATurn() {
        val transport = HandoffTransport()
        val api = NodApiClient(transport, token)
        try {
            api.navigateBrowser(turnId, "https://example.org")
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(400, error.status)
        }
        try {
            api.endBrowserHandoff(" ")
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(400, error.status)
        }
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun streamReadsLengthPrefixedFramesAcrossChunkBoundaries() {
        val transport = HandoffTransport()
        val one = "jpeg-frame-one".toByteArray()
        val two = "jpeg-frame-two".toByteArray()
        val body = framed(one) + lengthPrefix(0) + framed(two)
        transport.downloadStatus = 200
        transport.downloadBytes = body
        transport.downloadChunks = 5
        val frames = ArrayList<ByteArray>()
        NodApiClient(transport, token).streamBrowserHandoff(turnId) { frames += it }
        assertEquals(listOf(one.toList(), two.toList()), frames.map { it.toList() })
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/browser-handoff/stream?turnId=$turnId", request.path)
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertEquals("application/octet-stream", request.headers["Accept"])
    }

    @Test
    fun aPacedStreamNamesItsViewAndStopsWhenNobodyLooks() {
        val transport = HandoffTransport()
        transport.downloadBytes = framed("one".toByteArray()) + framed("two".toByteArray())
        transport.downloadChunks = 2
        val frames = ArrayList<String>()
        try {
            NodApiClient(transport, token).streamBrowserHandoff(turnId, view = "view 1", keepGoing = { frames.isEmpty() }) {
                frames += String(it)
            }
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(0, error.status)
        }
        assertEquals(listOf("one"), frames)
        assertEquals("/api/browser-handoff/stream?turnId=$turnId&view=view%201", transport.requests.single().path)
    }

    @Test
    fun streamRefusalAndAnImplausibleFrameBecomeApiExceptions() {
        val refused = HandoffTransport()
        refused.downloadStatus = 423
        refused.downloadErrorBody = """{"error":"The browser opens here when Nod hands it to you."}"""
        try {
            NodApiClient(refused, token).streamBrowserHandoff(turnId) {}
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(423, error.status)
            assertEquals("The browser opens here when Nod hands it to you.", error.message)
        }

        val implausible = HandoffTransport()
        implausible.downloadStatus = 200
        implausible.downloadBytes = lengthPrefix(5 * 1024 * 1024)
        try {
            NodApiClient(implausible, token).streamBrowserHandoff(turnId) {}
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(200, error.status)
            assertEquals("Nod sent an answer this app could not read", error.message)
        }
    }

    @Test
    fun emptyTokenFailsBeforeAnyBrowserRequest() {
        val transport = HandoffTransport()
        val api = NodApiClient(transport, " ")
        try {
            api.browserScreen()
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(401, error.status)
        }
        try {
            api.streamBrowserHandoff(turnId) {}
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertEquals(401, error.status)
        }
        assertTrue(transport.requests.isEmpty())
    }
}
