package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.provider.Settings
import nod.client.data.AppSettings
import nod.client.data.NotificationContent
import nod.client.data.SettingsCodec
import nod.client.data.NotificationMode
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.PendingNotification
import nod.client.logic.SeenState
import nod.client.notify.NotificationPoster
import nod.client.notify.NotificationScheduler
import nod.client.notify.NodPoller
import nod.client.notify.OtherListeners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow

/** Apps that read notifications get no words of Nod's (ACT-5). */
@RunWith(RobolectricTestRunner::class)
class OtherListenersTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    @Before
    fun start() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.cancelAll()
        listeners()
    }

    private fun install(name: String, flags: Int) = shadowOf(context.packageManager).installPackage(
        PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().also { it.packageName = name; it.flags = flags }
        },
    )

    private fun listeners(vararg names: String) {
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", names.joinToString(":") { "$it/$it.Reader" })
    }

    private fun post() {
        val item = PendingNotification(
            kind = NotificationKind.MESSAGE, id = "m1", chatKey = "6f1c5c1e-2222-4222-8222-222222222222",
            previewText = "Dinner at eight", helperName = "Ada",
        )
        NotificationPoster.post(context, NotificationDecision(listOf(item), SeenState(initialized = true)), NotificationContent.FULL_TEXT)
    }

    private fun words() = manager.activeNotifications.single().notification.extras.let {
        "${it.getCharSequence(Notification.EXTRA_TITLE)} ${it.getCharSequence(Notification.EXTRA_TEXT)}"
    }

    @Test
    fun onlyAnAddedAppCounts() {
        assertFalse(OtherListeners.present(context))
        install("com.example.launcher", ApplicationInfo.FLAG_SYSTEM)
        listeners("com.example.launcher")
        assertFalse("came with the phone", OtherListeners.present(context))
        install("com.example.watch", 0)
        listeners("com.example.launcher", "com.example.watch")
        assertTrue(OtherListeners.present(context))
        listeners("com.example.unseen")
        assertTrue("one Android hides counts too", OtherListeners.present(context))
    }

    @Test
    fun theTextStaysAwayWhileAnotherAppReadsAlong() {
        post()
        assertTrue(words(), "Dinner at eight" in words() && "Ada" in words())
        manager.cancelAll()
        listeners("com.example.watch")
        post()
        assertFalse(words(), "Dinner" in words() || "Ada" in words())
    }

    @Test
    fun whatIsAlreadyShownLosesItsText() {
        post()
        NotificationPoster.takeTextAway(context)
        assertFalse(words(), "Dinner" in words() || "Ada" in words())
        assertTrue(words(), context.getString(R.string.notif_message_title) in words())
    }

    @Test
    fun thePauseNoteGoesWhenTheChecksRunAgain() {
        NotificationPoster.postPaused(context)
        assertEquals(1, manager.activeNotifications.size)
        NotificationScheduler(context).apply(NotificationMode.EVERY_15_MINUTES)
        assertEquals(0, manager.activeNotifications.size)
    }

    private fun sign(name: String, label: String, signer: String) = shadowOf(context.packageManager).installPackage(
        PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().also { it.packageName = name; it.nonLocalizedLabel = label }
            signingInfo = Shadow.newInstanceOf(SigningInfo::class.java)
            shadowOf(signingInfo).setSignatures(arrayOf(Signature(signer.toByteArray())))
        },
    )

    @Test
    fun anAppTheOwnerAllowsMayReadAlongButNoOther() {
        sign("com.example.watch", "Watch", "one")
        listeners("com.example.watch")
        val reader = checkNotNull(OtherListeners.readers(context)).single()
        assertEquals("Watch (com.example.watch)", reader.name)
        val kept = SettingsCodec.decode(SettingsCodec.encode(AppSettings(trustedReaders = setOf(reader.key))))
        val trusted = checkNotNull(kept).trustedReaders
        assertEquals(setOf(reader.key), trusted)
        fun content() = NotificationPoster.allowedContent(context, NotificationContent.FULL_TEXT) { trusted }
        assertEquals(NotificationContent.FULL_TEXT, content())
        listeners("com.example.watch", "com.example.new")
        assertEquals("a new one was not allowed", NotificationContent.TYPE_ONLY, content())
        listeners("com.example.watch")
        shadowOf(context.packageManager).removePackage("com.example.watch")
        sign("com.example.watch", "Watch", "two")
        assertEquals("another signer under the same name", NotificationContent.TYPE_ONLY, content())
        assertTrue("nothing is allowed from the start", AppSettings().trustedReaders.isEmpty())
    }

    @Test
    fun aLateReaderTakesTheTextOutOfWhatIsShown() {
        post()
        NotificationPoster.hideFromStrangers(context)
        assertTrue("nobody reads along", "Dinner at eight" in words())
        listeners("com.example.watch")
        NotificationPoster.hideFromStrangers(context)
        assertFalse(words(), "Dinner" in words() || "Ada" in words())
    }

    @Test
    fun aCheckThatDoesNotReachNodStillTakesTheTextOut() {
        post()
        listeners("com.example.watch")
        assertNull(NodPoller.poll(context, FakeNod().apply { on("GET /api/state", "{}", 503) }.api, 0))
        assertFalse(words(), "Dinner" in words() || "Ada" in words())
        manager.cancelAll()
        listeners()
        post()
        listeners("com.example.watch")
        assertNull("not even set up", NodPoller.poll(context, AppSettings(), 0))
        assertFalse(words(), "Dinner" in words() || "Ada" in words())
    }
}
