package nod.client

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import nod.client.logic.QuickAction
import nod.client.logic.QuickReplyLogic
import nod.client.notify.QuickReplyActivity
import nod.client.notify.QuickReplyModel
import org.junit.After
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
import java.io.File

/** Pictures of the quick reply window, for a person to look at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class QuickReplyScreensTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val nod = FakeNod()

    @After
    fun stop() {
        QuickReplyModel.testApi = null
    }

    private fun open(action: QuickAction, item: String, chat: String): ActivityScenario<QuickReplyActivity> {
        QuickReplyModel.testApi = nod.api
        nod.on(
            "GET /api/state",
            """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],
            "bots":[{"id":"bot-ada","name":"Ada","job":"research","status":"idle"}],
            "messages":[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z",
            "text":"Ben, the report is ready. I put the three open questions at the end and marked the numbers I could not check."}]}""",
        )
        nod.on(
            "GET /api/bots/bot-ada/messages",
            """{"hasMore":false,"messages":[{"id":"g2","role":"assistant","createdAt":"2026-01-02T08:01:00Z","text":"","botId":"bot-ada",
            "approval":{"id":"a1","state":"pending","title":"Send the mail to Ben","app":"Mail",
            "fields":[{"label":"To","value":"ben@example.org"},{"label":"Subject","value":"Friday"}],"body":"Hi Ben, Friday at 10 works for me."}}]}""",
        )
        val context = RuntimeEnvironment.getApplication()
        return ActivityScenario.launch(
            Intent(context, QuickReplyActivity::class.java)
                .setData(QuickReplyLogic.dataUri(9, chat, item, action).toUri())
                .putExtra(QuickReplyLogic.EXTRA_CHAT_ID, chat)
                .putExtra(QuickReplyLogic.EXTRA_ITEM_ID, item),
        )
    }

    /** The window is see-through. The picture puts the dim Android draws behind it. */
    private fun shoot(name: String) {
        compose.waitForIdle()
        val window = compose.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
        val picture = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        Canvas(picture).apply {
            drawColor(Color.rgb(120, 128, 124))
            drawColor(Color.argb(150, 0, 0, 0))
            drawBitmap(window, 0f, 0f, null)
        }
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        assertTrue("$name is empty", pixels.toHashSet().size > 20)
        val file = File("build/screens/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun every(look: String) {
        val reply = open(QuickAction.REPLY, "m1", "main")
        compose.waitUntil(5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("Thanks, send it to Ada")
        shoot("$look-quick-reply")
        reply.close()
        open(QuickAction.APPROVE, "a1", "bot-ada")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Send the mail to Ben")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(1_000)
        shoot("$look-quick-decide")
    }

    @Test
    fun light() = every("light")

    @Test
    @Config(qualifiers = "+night")
    fun dark() = every("dark")

    @Test
    @Config(qualifiers = "+de-rDE")
    fun german() = every("de")
}
