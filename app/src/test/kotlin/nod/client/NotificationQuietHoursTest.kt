package nod.client

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import nod.client.data.AppSettings
import nod.client.data.SettingsCodec
import nod.client.notify.NotificationChannels
import nod.client.notify.NotificationPoster
import nod.client.notify.NodPoller
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Instant

/** Nod's quiet hours in the background poller (brief item 8). */
@RunWith(RobolectricTestRunner::class)
class NotificationQuietHoursTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val nod = FakeNod()

    private val tBefore = Instant.parse("2026-12-24T21:58:00Z").toEpochMilli() // 21:58 UTC, before 22:00
    private val tQuiet = Instant.parse("2026-12-24T22:01:00Z").toEpochMilli() // 22:01 UTC, inside quiet hours
    private val tAfter15 = Instant.parse("2026-12-24T22:17:00Z").toEpochMilli() // >15 min after tQuiet

    private val prefsJson = JSONObject()
        .put("speechVoice", JSONObject.NULL)
        .put("speechReply", "auto")
        .put("notificationRule", "")
        .put("rules", "")
        .put("timeZone", "UTC")
        .put("locale", JSONObject.NULL)
        .put("hourCycle", "auto")
        .put("quietHoursEnabled", true)
        .put("quietStart", "22:00")
        .put("quietEnd", "08:00")
        .put("proactivePaused", true)
        .put("localFilesEnabled", false)
        .toString()

    @Before
    fun start() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.cancelAll()
        File(context.noBackupFilesDir, "bg/seen.json").delete()
        File(context.noBackupFilesDir, "bg/quiet-prefs.json").delete()
        nod.on("GET /api/preferences", prefsJson)
        nod.on("GET /api/state", stateJson("[]"))
    }

    @After
    fun stop() {
        manager.cancelAll()
    }

    private fun stateJson(messages: String) =
        """{"threadId":"t1","configuration":{"llmReady":true},"messages":$messages,"bots":[],"tasks":[],"turns":[]}"""

    private fun msg(id: String, text: String, approval: Boolean = false, question: Boolean = false): String = when {
        approval -> """{"id":"$id","role":"assistant","text":"","createdAt":"2026-12-24T22:00:30Z",
            "approval":{"id":"ap-$id","state":"pending","title":"Approve $id","app":"Mail"}}"""
        question -> """{"id":"$id","role":"assistant","text":"$text","createdAt":"2026-12-24T22:00:30Z","answerChoicesPending":true}"""
        else -> """{"id":"$id","role":"assistant","text":"$text","createdAt":"2026-12-24T22:00:30Z"}"""
    }

    private fun prefsReads(): Int = nod.requests.count { it.path.endsWith("/api/preferences") }

    private fun nonSummary(): List<Notification> =
        manager.activeNotifications.map { it.notification }.filter { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun onChannel(channel: String): List<Notification> = nonSummary().filter { it.channelId == channel }

    @Test
    fun theOwnersSwitchReachesTheChecks() {
        for ((round, on) in listOf(false, true).withIndex()) {
            manager.cancelAll()
            File(context.noBackupFilesDir, "bg/seen.json").delete()
            nod.on("GET /api/state", stateJson("[]"))
            val settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token", notificationQuietHours = on)
            NodPoller.poll(context, nod.api, settings, round, tBefore)
            nod.on("GET /api/state", stateJson("[${msg("m1", "Hi Ben")}]"))
            NodPoller.poll(context, nod.api, settings, round, tQuiet)
            assertEquals("asked for the quiet hours only with the switch on", if (on) 1 else 0, prefsReads())
            assertEquals(1, nonSummary().size)
        }
    }

    @Test
    fun theTestNotificationHasNoButtons() {
        NotificationPoster.postTest(context)
        assertTrue(nonSummary().single().actions.isNullOrEmpty())
    }

    @Test
    fun quietHoursSilencePlainMessagesOnlyAndNeverLoseAnything() {
        assertNotNull(NodPoller.poll(context, nod.api, 0, respectQuietHours = true, nowMillis = tBefore))
        assertEquals("nothing to post, so nothing to ask", 0, prefsReads())

        nod.on("GET /api/state", stateJson("""[${msg("m1", "Hi Ben")},${msg("m2", "", approval = true)},${msg("m3", "Tea?", question = true)}]"""))
        val decision = NodPoller.poll(context, nod.api, 1, respectQuietHours = true, nowMillis = tQuiet)
        assertNotNull("quiet hours never drop or delay a notification", decision)
        assertEquals(1, onChannel(NotificationChannels.MESSAGES_QUIET).size)
        assertEquals(2, onChannel(NotificationChannels.APPROVALS).size)
        assertEquals(0, onChannel(NotificationChannels.MESSAGES).size)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(NotificationChannels.MESSAGES_QUIET).importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(NotificationChannels.APPROVALS).importance)
        assertEquals(Notification.VISIBILITY_SECRET, manager.getNotificationChannel(NotificationChannels.MESSAGES_QUIET).lockscreenVisibility)

        // Cached preferences are not read again inside 15 minutes, but the clock window is re-evaluated each poll.
        assertEquals(1, prefsReads())
        nod.on("GET /api/state", stateJson("""[${msg("m1", "Hi Ben")},${msg("m2", "", approval = true)},${msg("m3", "Tea?", question = true)},${msg("m4", "Later")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 2, respectQuietHours = true, nowMillis = tQuiet + 14 * 60_000L))
        assertEquals(1, prefsReads())
        assertEquals(2, onChannel(NotificationChannels.MESSAGES_QUIET).size)

        // Once 15 minutes have passed the poller reads preferences again.
        nod.on("GET /api/state", stateJson("""[${msg("m1", "Hi Ben")},${msg("m2", "", approval = true)},${msg("m3", "Tea?", question = true)},${msg("m4", "Later")},${msg("m5", "More")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 3, respectQuietHours = true, nowMillis = tAfter15))
        assertEquals(2, prefsReads())
        assertEquals(3, onChannel(NotificationChannels.MESSAGES_QUIET).size)
    }

    @Test
    fun failedPreferencesReadUsesTheKeptOnesInNoBackupBg() {
        assertNotNull(NodPoller.poll(context, nod.api, 0, respectQuietHours = true, nowMillis = tBefore))
        nod.on("GET /api/state", stateJson("""[${msg("m0", "Silent")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 1, respectQuietHours = true, nowMillis = tQuiet))
        val keptFile = File(context.noBackupFilesDir, "bg/quiet-prefs.json")
        assertTrue("kept preferences live in noBackupFilesDir/bg/", keptFile.isFile && keptFile.length() > 0)

        // Past the 15-minute cache window, and the preferences route now fails.
        nod.on("GET /api/preferences", """{"error":"Nod is not answering."}""", 502)
        nod.on("GET /api/state", stateJson("""[${msg("m0", "Silent")},${msg("m1", "Still silent")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 1, respectQuietHours = true, nowMillis = tAfter15))
        assertEquals(2, onChannel(NotificationChannels.MESSAGES_QUIET).size)
    }

    @Test
    fun doorForbidden403MeansNoQuietHoursEvenWithKeptPreferences() {
        assertNotNull(NodPoller.poll(context, nod.api, 0, respectQuietHours = true, nowMillis = tBefore))
        nod.on("GET /api/state", stateJson("""[${msg("m0", "Silent")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 1, respectQuietHours = true, nowMillis = tQuiet))

        // Now an older door refuses /api/preferences with 403.
        nod.on("GET /api/preferences", """{"error":"The phone may not do this."}""", 403)
        nod.on("GET /api/state", stateJson("""[${msg("m0", "Silent")},${msg("m1", "Must sound")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 1, respectQuietHours = true, nowMillis = tAfter15))
        assertEquals(1, onChannel(NotificationChannels.MESSAGES).size)
        assertEquals("only the one from before", 1, onChannel(NotificationChannels.MESSAGES_QUIET).size)

        // And within the next cache window it does not hammer a 403 route on every poll.
        nod.on("GET /api/state", stateJson("""[${msg("m0", "Silent")},${msg("m1", "Must sound")},${msg("m2", "Second")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 2, respectQuietHours = true, nowMillis = tAfter15 + 60_000L))
        assertEquals(2, prefsReads())
        assertEquals(2, onChannel(NotificationChannels.MESSAGES).size)
    }

    @Test
    fun outsideQuietHoursMessagesUseNormalChannel() {
        assertNotNull(NodPoller.poll(context, nod.api, 0, respectQuietHours = true, nowMillis = tBefore))
        nod.on("GET /api/state", stateJson("""[${msg("m1", "Daytime")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 1, respectQuietHours = true, nowMillis = tBefore + 60_000L))
        assertEquals(1, onChannel(NotificationChannels.MESSAGES).size)
        assertEquals(0, onChannel(NotificationChannels.MESSAGES_QUIET).size)
    }

    @Test
    fun ownerSettingOffSkipsQuietChannelAndPreferenceReads() {
        val off = AppSettings(notificationQuietHours = false)
        assertFalse(off.notificationQuietHours)
        nod.on("GET /api/state", stateJson("[]"))
        NodPoller.poll(context, nod.api, 0)
        nod.on("GET /api/state", stateJson("""[${msg("m1", "Loud")}]"""))
        assertNotNull(NodPoller.poll(context, nod.api, 1, respectQuietHours = off.notificationQuietHours, nowMillis = tQuiet))
        assertEquals(1, onChannel(NotificationChannels.MESSAGES).size)
        assertEquals(0, prefsReads())
    }

    @Test
    fun appSettingQuietHoursDefaultsTrueAndOldFilesDecodeToTrue() {
        assertTrue(AppSettings().notificationQuietHours)
        val oldV2 = SettingsCodec.decode("""{"version":2,"serverUrl":"https://nod.example.ts.net","token":"tok","notificationMode":"instant"}""")
        assertNotNull(oldV2)
        assertTrue(oldV2!!.notificationQuietHours)
        val roundTrip = SettingsCodec.decode(SettingsCodec.encode(AppSettings(notificationQuietHours = false)))
        assertFalse(roundTrip!!.notificationQuietHours)
    }
}
