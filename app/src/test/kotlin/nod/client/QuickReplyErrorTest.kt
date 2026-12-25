package nod.client

import nod.client.data.AppSettings
import nod.client.net.ApiException
import nod.client.net.PhoneKey
import nod.client.notify.QuickReplyModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** QuickReplyModel.friendly matches NodController.friendly (L2, brief item 10). */
@RunWith(RobolectricTestRunner::class)
class QuickReplyErrorTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @After
    fun clean() {
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
    }

    @Test
    fun unpairedPhoneKey401ShowsThePhoneKeyHintNotDoorRawEnglish() {
        val phoneToken = "phone_" + "a".repeat(43)
        assertTrue(PhoneKey.isKey(phoneToken))
        QuickReplyModel.testApi = FakeNod().api
        QuickReplyModel.testSettings = AppSettings(serverUrl = "https://nod.example.ts.net", token = phoneToken)

        // Door answers 401 with {"error":"This phone is not paired."}, which parseError marks fromNod = true.
        val thrown = runCatching {
            FakeNod().apply { on("GET /api/state", """{"error":"This phone is not paired."}""", 401) }.api.state()
        }.exceptionOrNull() as ApiException
        assertEquals(401, thrown.status)
        assertTrue(thrown.fromNod)
        assertEquals("This phone is not paired.", thrown.message)

        val model = QuickReplyModel(context)
        val text = model.friendly(thrown)
        assertEquals(context.getString(R.string.error_phone_key), text)
        assertNotEquals("This phone is not paired.", text)
        assertNotEquals(context.getString(R.string.error_token), text)
    }

    @Test
    fun normalToken401AndServerErrorsMatchNodControllerMapping() {
        QuickReplyModel.testApi = FakeNod().api
        QuickReplyModel.testSettings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "ordinary-nod-token")
        val model = QuickReplyModel(context)

        assertEquals(
            context.getString(R.string.error_token),
            model.friendly(ApiException(401, "Nod rejected the server token", fromNod = false)),
        )
        assertEquals("Server says hello", model.friendly(ApiException(400, "Server says hello", fromNod = true)))

        val cases = mapOf(
            0 to R.string.error_unreachable,
            200 to R.string.error_unreadable,
            401 to R.string.error_token,
            403 to R.string.error_forbidden,
            404 to R.string.error_not_found,
            409 to R.string.error_conflict,
            413 to R.string.attachment_too_large,
            429 to R.string.error_too_many,
            503 to R.string.error_not_ready,
            502 to R.string.error_server,
        )
        for ((status, res) in cases) {
            assertEquals("status $status", context.getString(res), model.friendly(ApiException(status, "x", fromNod = false)))
        }
    }
}
