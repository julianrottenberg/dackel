package nod.client

import nod.client.data.AppSettings
import nod.client.data.ChatTextSize
import nod.client.data.ColorChoice
import nod.client.data.LockAfter
import nod.client.data.NotificationContent
import nod.client.data.NotificationMode
import nod.client.data.SettingsCodec
import nod.client.data.StartPage
import nod.client.data.parseServerUrl
import nod.client.data.tailscaleTags
import nod.client.data.validHostname
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsTest {
    @Test
    fun acceptsOnlyTailnetHttpsAddresses() {
        assertEquals("https://nod.example.ts.net", parseServerUrl("https://nod.example.ts.net"))
        assertEquals("https://nod.example.ts.net", parseServerUrl("https://NOD.example.ts.net/"))
        assertEquals("https://nod-1.example-2.ts.net", parseServerUrl("  https://nod-1.example-2.ts.net  "))
        assertNull(parseServerUrl("http://nod.example.ts.net"))
        assertNull(parseServerUrl("https://nod.example.ts.net:8443"))
        assertNull(parseServerUrl("https://nod.example.ts.net/api"))
        assertNull(parseServerUrl("https://user@nod.example.ts.net"))
        assertNull(parseServerUrl("https://nod.example.ts.net?x=1"))
        assertNull(parseServerUrl("https://example.org"))
        assertNull(parseServerUrl("https://192.168.1.5"))
        assertNull(parseServerUrl(""))
        assertNull(parseServerUrl("https://nod.example.ts.net.attacker.example"))
    }

    @Test
    fun settingsRoundTripAndRedactTheToken() {
        val settings = AppSettings(
            serverUrl = "https://nod.example.ts.net",
            token = "synthetic-token-value",
            notificationMode = NotificationMode.EVERY_15_MINUTES,
            hostname = "phone-abcd",
            tailscalePeerId = "peer-1",
            tailscaleTag = true,
            blockScreenshots = false,
        )
        assertTrue(SettingsCodec.decode("""{"version":2}""")!!.blockScreenshots)
        val decoded = SettingsCodec.decode(SettingsCodec.encode(settings))
        assertEquals(settings, decoded)
        assertFalse(settings.toString().contains("synthetic-token-value"))
        assertTrue(settings.isValid())
        assertFalse(AppSettings(serverUrl = "https://nod.example.ts.net", token = "").isValid())
        assertEquals("nod.example.ts.net", settings.serverHost)
        for (mode in NotificationMode.entries) {
            val roundTrip = SettingsCodec.decode(SettingsCodec.encode(AppSettings(notificationMode = mode)))
            assertEquals(mode, roundTrip?.notificationMode)
        }
        assertEquals(NotificationMode.INSTANT, AppSettings().notificationMode)
        assertEquals(NotificationMode.OFF, NotificationMode.fromWire("off"))
    }

    @Test
    fun tagForNodIsOffByDefault() {
        assertFalse(AppSettings().tailscaleTag)
        val old = """{"version":1,"serverUrl":"","token":"","notificationMode":"instant","hostname":"phone-abcd","tailscalePeerId":""}"""
        val decoded = SettingsCodec.decode(old)
        assertNotNull(decoded)
        assertFalse(decoded!!.tailscaleTag)
    }

    @Test
    fun notificationContentRoundTripsAndDefaultsToHidden() {
        assertEquals(NotificationContent.HIDDEN, AppSettings().notificationContent)
        for (content in NotificationContent.entries) {
            val roundTrip = SettingsCodec.decode(SettingsCodec.encode(AppSettings(notificationContent = content)))
            assertEquals(content, roundTrip?.notificationContent)
        }
        assertEquals(NotificationContent.HIDDEN, NotificationContent.fromWire("bogus"))
        assertEquals(NotificationContent.TYPE_ONLY, NotificationContent.fromWire("type"))
        assertEquals(NotificationContent.FULL_TEXT, NotificationContent.fromWire("full"))
    }

    @Test
    fun v1SettingsMigrateToV2WithHiddenContent() {
        val v1 = """{"version":1,"serverUrl":"https://nod.example.ts.net","token":"tok","notificationMode":"instant","hostname":"phone-abcd","tailscalePeerId":"","tailscaleTag":false}"""
        val decoded = SettingsCodec.decode(v1)
        assertNotNull(decoded)
        assertEquals(NotificationContent.HIDDEN, decoded!!.notificationContent)
        assertEquals(NotificationMode.INSTANT, decoded.notificationMode)
        // Re-encoding produces v2.
        val encoded = SettingsCodec.encode(decoded)
        assertTrue(encoded.contains("\"version\":2"))
        assertTrue(encoded.contains("\"notificationContent\":\"hidden\""))
        // Version 0 and 3 are rejected.
        assertNull(SettingsCodec.decode("""{"version":0}"""))
        assertNull(SettingsCodec.decode("""{"version":3}"""))
    }

    @Test
    fun tagForNodMapsToTailscaleTags() {
        assertEquals(emptyList<String>(), tailscaleTags(tagForNod = false))
        assertEquals(listOf("tag:nod-app"), tailscaleTags(tagForNod = true))
    }

    @Test
    fun hostnameIsValidatedOrGenerated() {
        assertEquals("phone-abcd", validHostname("PHONE-ABCD"))
        assertTrue(validHostname("bad host!").matches(Regex("^phone-[0-9a-f]{4}$")))
        assertTrue(validHostname(null).matches(Regex("^phone-[0-9a-f]{4}$")))
    }

    @Test
    fun looksAndHomeChoicesRoundTrip() {
        val chosen = AppSettings(
            colors = ColorChoice.PLUM,
            pureBlack = true,
            chatText = ChatTextSize.LARGEST,
            homeAsks = false,
            homeTasks = false,
            homeSchedules = true,
            tasksTab = false,
            filesTab = false,
            startPage = StartPage.NOD,
        )
        assertEquals(chosen, SettingsCodec.decode(SettingsCodec.encode(chosen)))
        for (choice in ColorChoice.entries) {
            assertEquals(choice, SettingsCodec.decode(SettingsCodec.encode(AppSettings(colors = choice)))!!.colors)
        }
        for (size in ChatTextSize.entries) {
            assertEquals(size, SettingsCodec.decode(SettingsCodec.encode(AppSettings(chatText = size)))!!.chatText)
        }
    }

    @Test
    fun settingsFromBeforeKeepTheAppAsItWas() {
        val old = """{"version":2,"serverUrl":"","token":"","notificationMode":"instant","hostname":"phone-abcd"}"""
        val decoded = SettingsCodec.decode(old)!!
        assertEquals(ColorChoice.PINE, decoded.colors)
        assertFalse(decoded.pureBlack)
        assertEquals(ChatTextSize.NORMAL, decoded.chatText)
        assertTrue(decoded.homeAsks)
        assertTrue(decoded.homeTasks)
        assertFalse(decoded.homeSchedules)
        assertTrue(decoded.tasksTab)
        assertTrue(decoded.filesTab)
        assertEquals(StartPage.CHATS, decoded.startPage)
        // A word a newer app wrote falls back to what this one knows.
        val newer = """{"version":2,"colors":"sunset","chatText":"huge","startPage":"files"}"""
        val read = SettingsCodec.decode(newer)!!
        assertEquals(ColorChoice.PINE, read.colors)
        assertEquals(ChatTextSize.NORMAL, read.chatText)
        assertEquals(StartPage.CHATS, read.startPage)
    }

    @Test
    fun theAppLocksAndKeepsNothingUnlessTheOwnerSaysSo() {
        val old = SettingsCodec.decode("""{"version":2,"serverUrl":"","token":""}""")!!
        assertEquals(LockAfter.FIVE_MINUTES, old.lockAfter)
        assertFalse(old.photosUnchanged)
        assertFalse(old.keepChats)
        assertEquals(LockAfter.FIVE_MINUTES, SettingsCodec.decode("""{"version":2,"lockAfter":"2h"}""")!!.lockAfter)
        for (after in LockAfter.entries) {
            val chosen = AppSettings(lockAfter = after, photosUnchanged = true, keepChats = true)
            assertEquals(chosen, SettingsCodec.decode(SettingsCodec.encode(chosen)))
        }
    }
}
