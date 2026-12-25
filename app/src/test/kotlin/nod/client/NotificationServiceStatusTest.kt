package nod.client

import android.app.Notification
import android.app.NotificationManager
import nod.client.notify.LoopStatus
import nod.client.notify.LoopStatusMachine
import nod.client.notify.LoopStatusReporter
import nod.client.notify.LoopStatusText
import nod.client.notify.NotificationChannels
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationService
import nod.client.notify.NotificationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.Instant

/** The foreground service notification tells the loop's truth, only on change, silently. */
@RunWith(RobolectricTestRunner::class)
class NotificationServiceStatusTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun machineKeepsUnreachableSinceUntilItConnectsAgain() {
        val machine = LoopStatusMachine()
        assertEquals(LoopStatus.Connecting, machine.status)
        machine.failure(1_000L)
        assertEquals(LoopStatus.NotReachable(1_000L), machine.status)
        machine.failure(5_000L)
        assertEquals("since timestamp is the start of the outage, not last retry", LoopStatus.NotReachable(1_000L), machine.status)
        machine.connected()
        assertEquals(LoopStatus.Connected, machine.status)
        machine.failure(9_000L)
        assertEquals(LoopStatus.NotReachable(9_000L), machine.status)
        machine.needsLogin()
        assertEquals(LoopStatus.NeedsTailscaleLogin, machine.status)
    }

    @Test
    fun reporterPublishesOnlyWhenStateChanges() {
        val published = mutableListOf<LoopStatus>()
        val reporter = LoopStatusReporter(publish = { published += it })
        reporter.report(LoopStatus.Connecting)
        reporter.report(LoopStatus.Connecting)
        assertEquals(1, published.size)
        reporter.report(LoopStatus.NotReachable(1_000L))
        reporter.report(LoopStatus.NotReachable(1_000L))
        reporter.report(LoopStatus.NotReachable(2_000L))
        reporter.report(LoopStatus.Connected)
        reporter.report(LoopStatus.Connected)
        reporter.report(LoopStatus.NeedsTailscaleLogin)
        assertEquals(5, published.size)
    }

    @Test
    fun serviceNotificationTextMatchesLoopStateAndIsSilentSecretLocal() {
        NotificationChannels.ensure(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(NotificationChannels.SERVICE).importance)

        val outageAt = Instant.parse("2026-12-24T14:05:00Z").toEpochMilli()
        // Not today, so the day is there too.
        val old = LoopStatusText.clock(context, Instant.parse("2020-05-04T14:05:00Z").toEpochMilli())
        assertTrue(old, old.contains("May 4"))
        assertEquals("14:05", context.getString(R.string.notify_loop_unreachable_since, "14:05").takeLast(5))

        val cases = listOf(
            LoopStatus.Connecting to context.getString(R.string.notify_loop_connecting),
            LoopStatus.Connected to context.getString(R.string.notif_service_text),
            LoopStatus.NotReachable(outageAt) to context.getString(
                R.string.notify_loop_unreachable_since,
                LoopStatusText.clock(context, outageAt),
            ),
            LoopStatus.NeedsTailscaleLogin to context.getString(R.string.notify_loop_needs_login),
        )
        for ((status, expectedText) in cases) {
            val n = NotificationPoster.serviceNotification(context, status)
            assertEquals(expectedText, n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            assertEquals(Notification.VISIBILITY_SECRET, n.visibility)
            assertTrue(n.flags and Notification.FLAG_LOCAL_ONLY != 0)
            assertTrue("updates are silent (onlyAlertOnce)", n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            assertNotEquals(0, n.extras.getCharSequence(Notification.EXTRA_TITLE)?.length)
        }
        assertTrue(context.getString(R.string.notif_service_text).contains("Connected"))
        assertTrue(context.getString(R.string.notify_loop_connecting).contains("Connecting"))
        assertTrue(context.getString(R.string.notify_loop_unreachable_since, "14:05").contains("14:05"))
        assertTrue(context.getString(R.string.notify_loop_needs_login).contains("Tailscale"))
    }

    @Test
    fun reporterDrivesRealNotificationsManagerWithoutRepostingUnchangedStates() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        val reporter = LoopStatusReporter { status ->
            manager.notify(NotificationService.FOREGROUND_ID, NotificationPoster.serviceNotification(context, status))
        }
        reporter.report(LoopStatus.NotReachable(1_000L))
        val firstPostTime = manager.activeNotifications.single().postTime
        reporter.report(LoopStatus.NotReachable(1_000L))
        assertEquals("unchanged state does not post again", firstPostTime, manager.activeNotifications.single().postTime)
        reporter.report(LoopStatus.Connected)
        val active = manager.activeNotifications
        assertEquals(1, active.size)
        assertEquals(context.getString(R.string.notif_service_text), active.single().notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        manager.cancelAll()
    }

    @Test
    fun notificationStatePersistsLoopStatusAndLastChecked() {
        val initialLast = NotificationState.lastCheckedAt(context)
        NotificationState.recordLastChecked(context, 123_456L)
        assertEquals(123_456L, NotificationState.lastCheckedAt(context))

        val states = listOf(
            LoopStatus.Connecting,
            LoopStatus.Connected,
            LoopStatus.NotReachable(987_654L),
            LoopStatus.NeedsTailscaleLogin,
        )
        for (state in states) {
            NotificationState.saveLoopStatus(context, state)
            assertEquals(state, NotificationState.loopStatus(context))
        }
        NotificationState.recordLastChecked(context, initialLast)
    }
}
