package nod.client

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.ViewModelProvider
import nod.client.data.DraftStore
import nod.client.logic.ConnectionState
import nod.client.logic.OutgoingMessage
import nod.client.logic.UploadedAttachment
import nod.client.model.Artifact
import nod.client.ui.ChatPage
import nod.client.ui.NodController
import nod.client.ui.ReplyTarget
import nod.client.ui.Route
import nod.client.ui.Samples
import nod.client.ui.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAudioRecord
import java.io.ByteArrayOutputStream
import java.io.File

/** What the owner wrote, said, typed or was reading must still be there afterwards. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class KeptTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() = shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS, Manifest.permission.RECORD_AUDIO)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val main = DraftStore.chatKey(null)

    private fun start(sample: (NodController) -> Unit = Samples::chats) {
        compose.waitForSettings(controller)
        compose.runOnUiThread { sample(controller) }
        compose.waitForIdle()
    }

    private fun act(block: NodController.() -> Unit) {
        compose.runOnUiThread { controller.block() }
        compose.waitForIdle()
    }

    @Test
    fun editingAFailedMessageLosesNothing() {
        start()
        val file = UploadedAttachment(Artifact("f1", "garden.png", "image/png", 12, "/api/artifacts/f1"), 1)
        val failed = OutgoingMessage("c1", null, "First", "", listOf(file), "m1", "quoted", error = "offline")
        act {
            outbox = listOf(failed)
            inputs[main] = "Second"
            discard(failed)
        }
        assertTrue(controller.outbox.isEmpty())
        assertEquals("First\n\nSecond", controller.inputs[main])
        assertEquals(listOf(file), controller.uploads.map { it.uploaded })
        assertEquals(ReplyTarget("m1", "quoted"), controller.replies[main])
        act { discard(failed) }
        assertEquals(1, controller.uploads.size)
    }

    @Test
    fun theMicrophoneStopsWhenItsChatIsLeft() {
        // Silence, at the pace of a real microphone.
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                    Thread.sleep(100)
                    return sizeInBytes
                }
            },
        )
        start()
        act {
            open(Route.Chat(null))
            voice.startRecording(null)
        }
        assertTrue(controller.voice.recorder!!.running)
        act { open(Route.Search(null)) }
        compose.waitFor { controller.voice.recorder?.running == false }
        act {
            open(Route.Chats)
            open(Route.Chat("bot-ada"))
            voice.startRecording("bot-ada")
        }
        assertEquals("The first recording is still there", main, controller.voice.recordingKey)
        compose.onNodeWithText("Send or delete the recording in the other chat first.").assertIsDisplayed()
        act { voice.cancelRecording() }
    }

    /** New words come in at the end of the list, which is where it counts from. */
    @Test
    fun theLinesStayWhileAnAnswerGrows() {
        start(Samples::working)
        fun write(paragraphs: Int) = act {
            live = live.copy(answers = live.answers.map { it.copy(text = (1..paragraphs).joinToString("\n\n") { "Paragraph number $it." }) })
        }
        write(40)
        compose.onNodeWithText("Paragraph number 40.").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = top + 100f, endY = bottom - 100f, durationMillis = 1_000) }
        compose.waitForIdle()
        val shown = (1..40).filter { runCatching { compose.onNodeWithText("Paragraph number $it.").assertIsDisplayed() }.isSuccess }
        assertTrue("scrolled away from the end: $shown", shown.last() < 39)
        val line = compose.onNodeWithText("Paragraph number ${shown[shown.size / 2]}.")
        val before = line.fetchSemanticsNode().boundsInRoot.top
        for (length in 41..46) write(length)
        assertEquals(before, line.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun theEndStaysInSightWhileAnAnswerGrows() {
        start(Samples::working)
        for (length in listOf(30, 31, 45)) {
            act { live = live.copy(answers = live.answers.map { it.copy(text = (1..length).joinToString("\n\n") { "Paragraph number $it." }) }) }
            compose.onNodeWithText("Paragraph number $length.").assertIsDisplayed()
        }
    }

    @Test
    fun theConnectionFormLastsAsLongAsItsPage() {
        start()
        act {
            open(Route.Settings)
            open(Route.Page(SettingsPage.CONNECTION))
            connection.form.address = "https://other.example.ts.net"
        }
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onNodeWithText("https://other.example.ts.net").assertExists()
        compose.activityRule.scenario.onActivity {
            val kept = ViewModelProvider(it)[NodController::class.java]
            kept.back()
            assertEquals("https://nod.example.ts.net", kept.connection.form.address)
        }
    }

    // Instead of a blank page

    @Test
    fun aChatWithoutAConnectionSaysWhy() {
        start(Samples::signIn)
        act {
            pages = emptyMap()
            open(Route.Chat(null))
        }
        compose.onNodeWithText("Open Tailscale sign-in").assertIsDisplayed()
        act { connectionState = ConnectionState.Failed("No way through") }
        compose.onNodeWithText("No way through").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    fun aDeletedHelperIsNamedAsSuch() {
        start()
        act { open(Route.Chat("bot-gone")) }
        compose.onNodeWithText("This helper is gone").assertIsDisplayed()
    }

    @Test
    fun aSearchResultThatDidNotLoadCanBeTriedAgain() {
        start()
        act { open(Route.Chat(null, messageId = "m4")) }
        act { pages = pages + ("at:m4" to ChatPage(emptyList(), hasMore = false, error = "No way through")) }
        compose.onNodeWithText("No way through").assertIsDisplayed()
        act { retryAround(null, "m4") }
        compose.onNodeWithText("No way through").assertDoesNotExist()
    }

    // Pictures

    @Test
    fun photosStandTheWayTheCameraWasHeld() {
        start()
        val photo = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        Canvas(photo).apply {
            drawColor(Color.BLUE)
            clipRect(0, 0, 20, 20)
            drawColor(Color.RED)
        }
        val jpeg = ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()
        // Orientation 6: the top of the picture is on the right of what the sensor stored.
        val turned = "4578696600004D4D002A00000008000101120003000000010006000000000000"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val head = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (turned.size + 2).toByte())
        val file = File.createTempFile("photo", ".jpg")
        file.writeBytes(jpeg.copyOfRange(0, 2) + head + turned + jpeg.copyOfRange(2, jpeg.size))
        val shown = controller.library.decode(file)
        file.delete()
        assertNotNull(shown)
        assertEquals(20 to 40, shown!!.width to shown.height)
        assertTrue("red comes first", Color.red(shown.getPixel(10, 5)) > 200 && Color.blue(shown.getPixel(10, 35)) > 200)
    }
}
