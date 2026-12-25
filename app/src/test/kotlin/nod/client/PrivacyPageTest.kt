package nod.client

import android.Manifest
import android.app.KeyguardManager
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.data.LockAfter
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Settings, "Security and data": what protects less asks for the owner first (ACT-2). */
@RunWith(RobolectricTestRunner::class)
class PrivacyPageTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private fun word(id: Int) = compose.activity.getString(id)

    private fun openPage(secure: Boolean) {
        compose.waitForSettings(controller)
        shadowOf(compose.activity.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(secure)
        compose.runOnUiThread {
            controller.testApi = FakeNod().api
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
            controller.open(Route.Settings)
            controller.open(Route.Page(SettingsPage.PRIVACY))
        }
        compose.waitForIdle()
    }

    private fun tap(id: Int) {
        compose.onNodeWithText(word(id)).performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun withoutAScreenLockTheChoicesApplyAtOnceAndTheNoteSaysWhyNothingLocks() {
        openPage(secure = false)
        compose.onNodeWithText(word(R.string.lock_needs_screen_lock)).assertExists()
        compose.onNodeWithText(word(R.string.lock_five_minutes)).assertIsSelected()
        tap(R.string.lock_never)
        assertEquals(LockAfter.NEVER, controller.settings?.lockAfter)
        compose.onNodeWithText(word(R.string.keep_chats)).performScrollTo().assertIsOff()
        tap(R.string.keep_chats)
        compose.onNodeWithText(word(R.string.keep_chats)).assertIsOn()
        tap(R.string.photos_unchanged)
        assertTrue(controller.settings!!.photosUnchanged)
    }

    @Test
    fun whatProtectsLessWaitsForTheOwnerAndWhatProtectsMoreDoesNot() {
        openPage(secure = true)
        compose.onNodeWithText(word(R.string.lock_needs_screen_lock)).assertDoesNotExist()
        for (weaker in listOf(R.string.lock_fifteen_minutes, R.string.lock_never, R.string.photos_unchanged, R.string.keep_chats, R.string.block_screenshots)) {
            tap(weaker)
        }
        val kept = controller.settings!!
        assertEquals(LockAfter.FIVE_MINUTES, kept.lockAfter)
        assertFalse(kept.photosUnchanged)
        assertFalse(kept.keepChats)
        assertTrue(kept.blockScreenshots)
        tap(R.string.lock_at_once)
        assertEquals(LockAfter.AT_ONCE, controller.settings?.lockAfter)
    }
}
