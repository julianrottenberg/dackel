package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.data.NotificationMode
import nod.client.notify.LoopStatus
import nod.client.notify.LoopStatusText
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationState
import nod.client.ui.NodController
import nod.client.ui.Route
import nod.client.ui.SettingsPage
import org.junit.After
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
import java.time.Instant

/** Notification settings page shows the running loop's truth, last check, quiet switch and test button. */
@RunWith(RobolectricTestRunner::class)
class NotificationSettingsPageTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.HIDE_OVERLAY_WINDOWS,
                Manifest.permission.POST_NOTIFICATIONS,
            )
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val context get() = RuntimeEnvironment.getApplication()

    @After
    fun clean() {
        context.getSystemService(NotificationManager::class.java).cancelAll()
        NotificationState.saveLoopStatus(context, LoopStatus.Connecting)
    }

    @Test
    fun pageShowsTheSameTruthAsServiceNotificationAndLastCheckedAndWorkingControls() {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            controller.settings = AppSettings(
                serverUrl = "https://nod.example.ts.net",
                token = "synthetic-test-token",
                notificationMode = NotificationMode.INSTANT,
            )
        }
        val outageAt = Instant.parse("2026-12-24T14:05:00Z").toEpochMilli()
        val checkedAt = Instant.parse("2026-12-24T14:07:00Z").toEpochMilli()
        val status = LoopStatus.NotReachable(outageAt)
        NotificationState.saveLoopStatus(context, status)
        NotificationState.recordLastChecked(context, checkedAt)

        compose.runOnUiThread {
            controller.open(Route.Settings)
            controller.open(Route.Page(SettingsPage.NOTIFICATIONS))
        }
        compose.waitForIdle()

        val serviceNotification = NotificationPoster.serviceNotification(context, status)
        val serviceText = serviceNotification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals(LoopStatusText.text(context, status), serviceText)
        compose.onNodeWithText(serviceText).performScrollTo().assertIsDisplayed()

        val lastChecked = context.getString(R.string.notify_last_checked, LoopStatusText.clock(context, checkedAt))
        compose.onNodeWithText(lastChecked).performScrollTo().assertIsDisplayed()

        assertEquals(true, controller.settings?.notificationQuietHours)
        compose.onNodeWithText(context.getString(R.string.notify_quiet_hours_title)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(false, controller.settings?.notificationQuietHours)

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        compose.onNodeWithText(context.getString(R.string.notify_test_button)).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue("Test notification button posts a real notification", manager.activeNotifications.isNotEmpty())
        assertFalse(manager.activeNotifications.all { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 })
    }
}
