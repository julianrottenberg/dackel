package nod.client

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import nod.client.data.NotificationContent
import nod.client.logic.NotificationRouting
import nod.client.logic.PendingChat
import nod.client.logic.PendingShortcut
import nod.client.logic.PendingTask
import nod.client.logic.ShortcutRequest
import nod.client.logic.TaskTap
import nod.client.model.NodTask
import nod.client.notify.LiveTask
import nod.client.notify.LockedHint
import nod.client.notify.NotificationRouterActivity
import org.junit.After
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

/** The notification of a followed task, and the phone's assistant button. */
@RunWith(RobolectricTestRunner::class)
class LiveTaskTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val shown: Notification? get() = manager.activeNotifications.firstOrNull { it.id == LiveTask.ID }?.notification

    @Before
    fun allow() = shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    @After
    fun clean() {
        LiveTask.unfollow(app)
        PendingTask.take()
        PendingShortcut.take()
        PendingChat.take()
    }

    private fun task(status: String = "working", step: Int = 1, now: String = "Compare the prices") = NodTask(
        id = "t1", title = "Find a train", now = now, result = "", status = status, question = "", questionMessageId = null,
        messageId = null, waitingFor = "", nextCheck = "", updatedAt = "", closedAt = null,
        steps = listOf("Look up times", "Compare the prices", "Write to Ben"), stepIndex = step, botId = null,
    )

    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun Notification.words() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

    @Test
    fun itShowsTheStepAndStaysUntilTheTaskEnds() {
        assertTrue(LiveTask.follow(app, task(), NotificationContent.FULL_TEXT))
        val first = shown!!
        assertTrue("Find a train" in first.title())
        assertTrue("Compare the prices" in first.words())
        assertEquals("Step 2 of 3", first.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertTrue(first.flags and Notification.FLAG_ONGOING_EVENT != 0)
        LiveTask.update(app, listOf(task(step = 2, now = "Write to Ben")), NotificationContent.FULL_TEXT)
        assertTrue("Write to Ben" in shown!!.words())
        LiveTask.update(app, listOf(task(status = "done")), NotificationContent.FULL_TEXT)
        val last = shown!!
        assertEquals("Your task is done", last.words())
        assertTrue(last.flags and Notification.FLAG_ONGOING_EVENT == 0)
        assertTrue("nothing left to stop", last.actions.isNullOrEmpty())
        assertNull(LiveTask.followed(app))
        LiveTask.unfollow(app)
        assertNull("signing out takes the last word away too", shown)
    }

    @Test
    fun itSaysNoMoreThanTheOwnerAllows() {
        fun all(notification: Notification) = listOf(notification, notification.publicVersion).filterNotNull()
            .joinToString { it.title() + it.words() + it.extras.getCharSequence(Notification.EXTRA_SUB_TEXT) }
        val hidden = all(LiveTask.notification(app, task(), NotificationContent.HIDDEN))
        val kind = all(LiveTask.notification(app, task(), NotificationContent.TYPE_ONLY))
        for (text in listOf(hidden, kind)) {
            assertFalse("Find a train" in text)
            assertFalse("Compare" in text)
        }
        assertFalse("Step" in hidden)
        assertTrue("Step 2 of 3" in kind)
        val full = LiveTask.notification(app, task(), NotificationContent.FULL_TEXT)
        assertFalse("the lock screen's version has no words", "Find a train" in full.publicVersion.title())
    }

    @Test
    fun swipedAwayOrGoneItIsFollowedNoLonger() {
        LiveTask.follow(app, task(), NotificationContent.HIDDEN)
        manager.cancel(LiveTask.ID)
        LiveTask.update(app, listOf(task()), NotificationContent.HIDDEN)
        assertNull(shown)
        assertNull(LiveTask.followed(app))
        LiveTask.follow(app, task(), NotificationContent.HIDDEN)
        LiveTask.update(app, emptyList(), NotificationContent.HIDDEN)
        assertNull(shown)
        assertNull(LiveTask.followed(app))
    }

    @Test
    fun theLineOfTheLockScreenLeavesItAlone() {
        LiveTask.follow(app, task(), NotificationContent.HIDDEN)
        LockedHint.clearWhenUnlocked(app)
        LiveTask.update(app, listOf(task()), NotificationContent.HIDDEN)
        assertNotNull(shown)
        assertEquals("t1", LiveTask.followed(app))
    }

    @Test
    fun withoutThePermissionNothingIsFollowed() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(LiveTask.follow(app, task(), NotificationContent.HIDDEN))
        assertNull(LiveTask.followed(app))
    }

    @Test
    fun stopOnlyOpensThePageAndAsksForTheUnlock() {
        val notification = LiveTask.notification(app, task(), NotificationContent.HIDDEN)
        val stop = notification.actions.single()
        assertTrue(stop.isAuthenticationRequired)
        for ((pending, asks) in listOf(stop.actionIntent to true, notification.contentIntent to false)) {
            assertTrue(pending.isImmutable)
            val intent = shadowOf(pending).savedIntent
            assertEquals(NotificationRouterActivity::class.java.name, intent.component?.className)
            Robolectric.buildActivity(NotificationRouterActivity::class.java, intent).setup()
            assertEquals(TaskTap("t1", stop = asks), PendingTask.take())
        }
    }

    @Test
    fun ofTwoTapsTheLastOneCounts() {
        PendingTask.set(TaskTap("t1", stop = true))
        PendingChat.set("bot-ada")
        assertNull(PendingTask.take())
        PendingTask.set(TaskTap("t1", stop = false))
        assertNull(PendingChat.take())
        PendingShortcut.set(ShortcutRequest.TASKS)
        assertNull(PendingTask.take())
    }

    @Test
    fun theAssistantButtonRecordsOnlyWhileThisAppIsTheAssistant() {
        val intent = Intent(Intent.ACTION_ASSIST).putExtra(Intent.EXTRA_TEXT, "Hello from Ben")
        fun press() = Robolectric.buildActivity(AssistActivity::class.java, intent).create().get()
        val other = press()
        assertTrue(other.isFinishing)
        assertNull("any app can start it", PendingShortcut.take())
        val started = shadowOf(other).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertNull(started.extras)

        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_ASSISTANT)
        press()
        assertEquals(ShortcutRequest.VOICE_MESSAGE, PendingShortcut.take())
        assertNotNull(app.packageManager.resolveActivity(Intent(Intent.ACTION_ASSIST).setPackage(app.packageName), 0))
        assertEquals("task_id", NotificationRouting.EXTRA_TASK_ID)
    }
}
