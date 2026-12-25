package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import java.time.Instant
import nod.client.notify.NotificationChannels
import nod.client.notify.SignInAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** When the sign-in to Tailscale is gone, nothing else could tell the owner. */
@RunWith(RobolectricTestRunner::class)
class SignInAlertTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val now = Instant.parse("2026-01-31T12:00:00Z").toEpochMilli()
    private fun shown(): Notification? = shadowOf(manager).getNotification(SignInAlert.ID)
    private fun title() = shown()?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

    @Before
    fun allow() = shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    @Test
    fun aLostSignInRingsOnceAndGoesAwayWithTheNextConnection() {
        SignInAlert.needed(context)
        assertEquals(context.getString(R.string.notif_sign_in_title), title())
        assertEquals(NotificationChannels.APPROVALS, shown()?.channelId)
        manager.cancel(SignInAlert.ID)
        SignInAlert.needed(context)
        assertNull("the owner swiped it away and the state is the same", shown())
        SignInAlert.running(context, "", now)
        SignInAlert.needed(context)
        assertNotNull("lost again later", shown())
        SignInAlert.running(context, "", now)
        assertNull(shown())
    }

    @Test
    fun theLastThreeDaysAreAnnouncedOnce() {
        SignInAlert.running(context, "2026-02-10T12:00:00Z", now)
        assertNull(shown())
        val soon = "2026-02-02T12:00:00Z"
        SignInAlert.running(context, soon, now)
        assertTrue(title().isNotBlank() && title() != context.getString(R.string.notif_sign_in_title))
        manager.cancel(SignInAlert.ID)
        SignInAlert.running(context, soon, now)
        assertNull(shown())
        SignInAlert.needed(context)
        assertEquals(context.getString(R.string.notif_sign_in_title), title())
    }

    @Test
    fun withoutThePermissionItIsTriedAgainLater() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        SignInAlert.needed(context)
        assertNull(shown())
        allow()
        SignInAlert.needed(context)
        assertNotNull(shown())
    }
}
