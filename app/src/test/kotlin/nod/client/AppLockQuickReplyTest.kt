package nod.client

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import nod.client.data.AppSettings
import nod.client.logic.QuickAction
import nod.client.logic.QuickReplyLogic
import nod.client.notify.QuickReplyActivity
import nod.client.notify.QuickReplyModel
import nod.client.ui.appLock
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AppLockQuickReplyTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() = shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val nod = FakeNod()

    @Before
    fun start() {
        appLock.reset()
        QuickReplyModel.testApi = nod.api
        QuickReplyModel.testSettings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        nod.on(
            "GET /api/state",
            """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],"bots":[],
            "messages":[{"id":"m1","role":"assistant","createdAt":"2026-01-02T08:00:00Z","text":"Ben, the report is ready."}]}""",
        )
    }

    @After
    fun stop() {
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
        appLock.reset()
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
    }

    private fun open(): ActivityScenario<QuickReplyActivity> {
        val context = RuntimeEnvironment.getApplication()
        return ActivityScenario.launch(
            Intent(context, QuickReplyActivity::class.java)
                .setData(QuickReplyLogic.dataUri(7, "main", "m1", QuickAction.REPLY).toUri())
                .putExtra(QuickReplyLogic.EXTRA_CHAT_ID, "main")
                .putExtra(QuickReplyLogic.EXTRA_ITEM_ID, "m1"),
        )
    }

    private fun shown(text: String) = compose.waitFor {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun gone(scenario: ActivityScenario<QuickReplyActivity>) = compose.waitUntilFinished(scenario)

    @Test
    fun theChatLoadsOnlyAfterTheSharedUnlock() {
        val scenario = open()
        shown("Watchtide is locked")
        compose.onNodeWithText("Ben, the report is ready.").assertDoesNotExist()
        assertTrue(nod.requests.isEmpty())

        compose.runOnUiThread { appLock.unlock() }
        shown("Ben, the report is ready.")
        assertTrue(nod.requests.any { it.path == "/api/state" })
        scenario.close()
    }

    @Test
    fun unreadableSettingsFinishWithoutLoadingTheChat() {
        QuickReplyModel.testApi = null
        QuickReplyModel.testSettings = null
        val scenario = open()
        gone(scenario)
        compose.onNodeWithText("Ben, the report is ready.").assertDoesNotExist()
        assertTrue(nod.requests.isEmpty())
        scenario.close()
    }

    @Test
    fun backOnQuickReplyFinishesIt() {
        val scenario = open()
        shown("Watchtide is locked")
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        gone(scenario)
        scenario.close()
    }
}
