package nod.client

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Intent
import nod.client.data.NotificationContent
import nod.client.data.NotificationMode
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.PendingNotification
import nod.client.logic.SeenState
import nod.client.notify.LockedHint
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationScheduler
import nod.client.notify.NotificationService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** What the owner notices of alerts without opening the app: the lock screen (ACT-5) and the watchdog (RES-10). */
@RunWith(RobolectricTestRunner::class)
class LockedHintTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val keyguard get() = shadowOf(context.getSystemService(KeyguardManager::class.java))
    private fun hint(): Notification? = shadowOf(manager).getNotification(LockedHint.ID)

    @Before
    fun allow() = shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    private fun post(content: NotificationContent) {
        val item = PendingNotification(NotificationKind.APPROVAL, "a1", "main", "Buy the blue lamp?")
        NotificationPoster.post(context, NotificationDecision(listOf(item), SeenState()), contentOverride = content)
    }

    @Test
    fun aLockedPhoneShowsOneLineWithoutContentUntilItIsUnlocked() {
        keyguard.setIsDeviceLocked(true)
        post(NotificationContent.HIDDEN)
        val shown = hint()!!
        assertEquals(Notification.VISIBILITY_PUBLIC, shown.visibility)
        assertEquals(context.getString(R.string.notif_locked_title), shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(shown.extras.getCharSequence(Notification.EXTRA_TEXT))
        LockedHint.clearWhenUnlocked(context)
        assertNotNull("still locked", hint())
        keyguard.setIsDeviceLocked(false)
        LockedHint.clearWhenUnlocked(context)
        assertNull(hint())
    }

    @Test
    fun anUnlockedPhoneAndTheOwnersChoiceOfTextNeedNoHint() {
        keyguard.setIsDeviceLocked(false)
        post(NotificationContent.HIDDEN)
        assertNull(hint())
        keyguard.setIsDeviceLocked(true)
        post(NotificationContent.FULL_TEXT)
        assertNull(hint())
    }

    @Test
    fun theWatchdogStartsAServiceThatIsGoneAndLeavesARunningOneAlone() {
        val jobs = context.getSystemService(JobScheduler::class.java)
        NotificationScheduler(context).apply(NotificationMode.INSTANT)
        assertTrue(jobs.getPendingJob(NotificationScheduler.JOB_ID)!!.isPeriodic)
        while (shadowOf(context).nextStartedService != null) Unit

        assertFalse(NotificationService.alive)
        assertTrue(NotificationScheduler(context).keepInstant())
        assertEquals(NotificationService::class.java.name, shadowOf(context).nextStartedService.component?.className)

        val service = Robolectric.buildService(NotificationService::class.java, Intent()).create()
        assertTrue(NotificationScheduler(context).keepInstant())
        assertNull(shadowOf(context).nextStartedService)
        service.destroy()
        assertFalse(NotificationService.alive)
    }
}
