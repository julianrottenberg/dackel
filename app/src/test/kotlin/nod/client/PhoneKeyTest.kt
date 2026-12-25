package nod.client

import android.Manifest
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import nod.client.data.AppSettings
import nod.client.data.ChatArchive
import nod.client.logic.ConnectionState
import nod.client.net.ApiException
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.net.HttpTransport
import nod.client.net.NodApiClient
import nod.client.net.PhoneKey
import nod.client.net.StreamResult
import nod.client.ui.NodController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

/** The app swaps Nod's token for a key of its own and then talks to the door only (GATE-13). */
@RunWith(RobolectricTestRunner::class)
class PhoneKeyTest {
    private val key = "phone_" + "k".repeat(43)
    private val token = "t".repeat(43)
    private val directory = File.createTempFile("phone-key", "").let {
        it.delete()
        File(it.parentFile, "phone-key-${UUID.randomUUID()}").apply { mkdirs() }
    }
    private val archive = ChatArchive(directory = directory, wrapKey = { it }, unwrapKey = { it }, eraseKey = {}, isLocked = { false }, now = Instant::now)
    private val nod = FakeNod()
    private val state = JSONObject().put("threadId", "t").put("messages", JSONArray()).put("bots", JSONArray()).toString()

    @Before
    fun start() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        nod.on("GET /api/state", state)
    }

    @After
    fun cleanUp() {
        PhoneKey.accept()
        directory.deleteRecursively()
    }

    private val written = CopyOnWriteArrayList<AppSettings>()

    private fun controller(token: String = this.token, write: (AppSettings) -> Unit = { written += it }): NodController {
        val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = token)
        return NodController.forTest(RuntimeEnvironment.getApplication(), settings, archive, NodApiClient(nod, token), write)
    }

    private fun pairings() = nod.requests.filter { it.path == "/phone/pair" }

    @Test
    fun aKeyIsToldFromNodsTokenByItsForm() {
        assertTrue(PhoneKey.isKey(key))
        for (other in listOf(token, "phone_", key + "x", key.dropLast(1), "phone_" + "k".repeat(42) + "\n", "")) assertFalse(other, PhoneKey.isKey(other))
    }

    @Test
    fun withAKeyEveryKindOfRequestGoesToTheDoor() {
        val api = NodApiClient(nod, key)
        nod.on("GET /phone/api/state", state)
        api.state()
        runCatching { api.streamEvents { } }
        runCatching { api.browserScreen() }
        assertEquals(3, nod.requests.size)
        assertTrue(nod.requests.all { it.path.startsWith("/phone/api/") })
        assertTrue(nod.requests.all { it.headers["Authorization"] == "Bearer $key" })
    }

    @Test
    fun theFirstConnectionSwapsTheTokenForAKey() {
        nod.on("POST /phone/pair") { HttpResponse(200, emptyMap(), """{"id":"a1","key":"$key"}""") }
        val controller = controller()
        runBlocking { controller.refreshNow() }
        assertEquals(key, controller.settings?.token)
        assertEquals(key, written.last().token)
        assertEquals("Bearer $token", pairings().single().headers["Authorization"])
        assertTrue(controller.connectionState is ConnectionState.Connected)
    }

    @Test
    fun withoutADoorTheTokenStaysAndTheAppAsksOnce() {
        val controller = controller()
        repeat(3) { runBlocking { controller.refreshNow() } }
        assertEquals(token, controller.settings?.token)
        assertEquals(1, pairings().size)
        assertTrue(controller.connectionState is ConnectionState.Connected)
    }

    @Test
    fun aDoorThatWasBusyIsAskedAgainAfterTenMinutes() {
        nod.on("POST /phone/pair", """{"error":"busy"}""", 502)
        val controller = controller()
        runBlocking { controller.refreshNow() }
        nod.on("POST /phone/pair") { HttpResponse(200, emptyMap(), """{"id":"a1","key":"$key"}""") }
        runBlocking { controller.refreshNow() }
        assertEquals("not at once", token, controller.settings?.token)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        runBlocking { controller.refreshNow() }
        assertEquals(key, controller.settings?.token)
    }

    @Test
    fun anAnswerThatIsNoKeyChangesNothing() {
        nod.on("POST /phone/pair", """{"key":"$token"}""")
        val controller = controller()
        runBlocking { controller.refreshNow() }
        assertEquals(token, controller.settings?.token)
    }

    @Test
    fun aTokenThatNodRefusesIsNotOfferedToTheDoor() {
        nod.on("GET /api/state", """{"error":"Enter your server authentication token."}""", 401)
        val controller = controller()
        runBlocking { controller.refreshNow() }
        assertTrue(pairings().isEmpty())
        assertEquals(token, controller.settings?.token)
    }

    @Test
    fun aPairedPhoneNeverPairsAgainAndSaysWhenItIsLockedOut() {
        nod.on("GET /phone/api/state", """{"error":"This phone is not paired."}""", 401)
        val controller = controller(key)
        runBlocking { controller.refreshNow() }
        assertTrue(pairings().isEmpty())
        val failed = controller.connectionState as ConnectionState.Failed
        assertEquals(RuntimeEnvironment.getApplication().getString(R.string.error_phone_key), failed.reason)
    }

    @Test
    fun pairingFailuresStayQuiet() {
        for (status in listOf(401, 404, 409, 502)) {
            nod.on("POST /phone/pair", """{"error":"no"}""", status)
            assertNull(NodApiClient(nod, token).pair("Ada"))
        }
        assertEquals(400, runCatching { NodApiClient(nod, key).pair("Ada") }.exceptionOrNull().let { (it as ApiException).status })
    }

    @Test
    fun aStreamThatStillHasTheOldTokenEndsAfterTheSwap() {
        val lines = ArrayList<String>()
        val old = NodApiClient(
            object : HttpTransport by nod {
                override fun stream(request: HttpRequest, onLine: (String) -> Unit): StreamResult {
                    for (n in 1..5) {
                        if (n == 3) PhoneKey.retire(token)
                        onLine(": keepalive")
                        lines += "line $n"
                    }
                    return StreamResult(200, "")
                }
            },
            token,
        )
        assertTrue(runCatching { old.streamEvents { } }.isFailure)
        assertEquals(listOf("line 1", "line 2"), lines)
        // A client made later from settings that were read before the swap does not even begin.
        assertTrue(runCatching { NodApiClient(nod, token).streamEvents { } }.isFailure)
        assertTrue(nod.requests.isEmpty())
        // The owner types the token again.
        PhoneKey.accept()
        runCatching { NodApiClient(nod, token).streamEvents { } }
        assertEquals(1, nod.requests.size)
    }

    @Test
    fun theSwapRetiresTheToken() {
        nod.on("POST /phone/pair", """{"id":"a1","key":"$key"}""")
        runBlocking { controller().refreshNow() }
        assertTrue(PhoneKey.isRetired(token))
        assertFalse(PhoneKey.isRetired(key))
    }

    @Test
    fun aKeyThatCannotBeSavedIsGivenBackAndTheTokenStays() {
        nod.on("POST /phone/pair", """{"id":"a1","key":"$key"}""")
        nod.on("POST /phone/unpair", "", 204)
        val controller = controller { error("the disk is full") }
        runBlocking { controller.refreshNow() }
        assertEquals(token, controller.settings?.token)
        assertFalse(PhoneKey.isRetired(token))
        assertEquals("Bearer $key", nod.requests.single { it.path == "/phone/unpair" }.headers["Authorization"])
    }
}
