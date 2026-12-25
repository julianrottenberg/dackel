package nod.client

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import java.io.FileNotFoundException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import nod.client.data.OutgoingFile
import nod.client.data.OutgoingFileProvider
import nod.client.data.OutgoingFiles
import nod.client.data.OutgoingReader
import nod.client.logic.AttachmentLogic
import nod.client.logic.CalendarLogic
import nod.client.logic.ContactLogic
import nod.client.logic.GeoPlace
import nod.client.markdown.MarkdownBlock
import nod.client.markdown.parseMarkdown
import nod.client.model.PresentationBody
import nod.client.model.PresentationParser
import nod.client.ui.calendarIntent
import nod.client.ui.shareText
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** What leaves Nod for other apps on the phone: files, words, addresses, places and dates. */
@RunWith(RobolectricTestRunner::class)
class OutsideTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @After
    fun stop() = OutgoingFiles.drop(app)

    private fun links(text: String) = parseMarkdown(text).blocks.filterIsInstance<MarkdownBlock.Paragraph>()
        .flatMap { it.spans }.mapNotNull { span -> span.linkTarget?.let { span.text to it } }

    @Test
    fun mailLinksKeepOnlyTheAddressAndKnownFields() {
        val link = ContactLogic.mailLink("mailto:ada@example.org?subject=Hello%20you&attach=/etc/hosts&body=a%0Ab&BCC=ben@example.org")!!
        assertEquals("ada@example.org", link.to)
        assertEquals(listOf("subject" to "Hello you", "body" to "a\nb", "bcc" to "ben@example.org"), link.fields)
        assertEquals("mailto:ada@example.org", ContactLogic.mailUri(link, withFields = false))
        assertEquals("mailto:ada@example.org?subject=Hello%20you&body=a%0Ab&bcc=ben%40example.org", ContactLogic.mailUri(link, withFields = true))
        for (bad in listOf("mailto:", "mailto:ada", "mailto:a@b.org,c@d.org", "mailto:ada@example.org%0Abcc:x@y.org", "mailto:ada@example.org?subject=%zz")) {
            assertNull(bad, ContactLogic.mailLink(bad))
        }
    }

    @Test
    fun aPhoneLinkHoldsNothingButANumber() {
        assertEquals("+49 (30) 123-456", ContactLogic.phoneLink("tel:+49%20(30)%20123-456"))
        assertEquals("tel:+4930123456", ContactLogic.phoneUri("+49 (30) 123-456"))
        for (bad in listOf("tel:*21*123%23", "tel:%2331%23123", "tel:123,456", "tel:12", "tel:12+34567", "tel:123;ext=4")) {
            assertNull(bad, ContactLogic.phoneLink(bad))
        }
    }

    @Test
    fun addressesInATextCanBeTapped() {
        assertEquals(
            listOf("ada_b@mail.example.org" to "mailto:ada_b@mail.example.org", "+49 30 1234567" to "tel:+49 30 1234567"),
            links("Write to ada_b@mail.example.org. Or call +49 30 1234567, please."),
        )
        assertEquals(listOf("Ada" to "mailto:ada@example.org"), links("Ask [Ada](mailto:ada@example.org)"))
        assertTrue(links("Call 030 1234567, order 2026-12-24, `ada@example.org`, 5+100200300400, a@b").isEmpty())
        assertTrue(links("[x](intent:abc) [y](sms:123) [z](tel:*21%23)").isEmpty())
    }

    @Test
    fun factsWithAnAddressAreTold() {
        assertEquals("mailto:ada@example.org", ContactLogic.ofFact("Mail", "ada@example.org"))
        assertEquals("tel:030 1234567", ContactLogic.ofFact("Telefon", "030 1234567"))
        assertEquals("tel:+49 30 1234567", ContactLogic.ofFact("", "+49 30 1234567"))
        assertNull(ContactLogic.ofFact("Order", "2026-12-24"))
        assertNull(ContactLogic.ofFact("Order", "0301234567"))
    }

    @Test
    fun aPlaceBecomesAnAddressForTheMapsApp() {
        val place = GeoPlace(52.5, 13.4, "Caf\u00e9 (old)\u202e & more")
        assertEquals("geo:52.500000,13.400000?q=52.500000,13.400000(Caf%C3%A9%20%28old%29%20%26%20more)", ContactLogic.geoUri(place))
        assertNull(ContactLogic.place(91.0, 0.0, ""))
        assertNull(ContactLogic.place(Double.NaN, 0.0, ""))
        fun items(json: String) = (PresentationParser.parse(JSONObject(json))!!.body as PresentationBody.Items).items
        val places = items("""{"type":"map","title":"x","places":[{"name":"A","latitude":1.5,"longitude":2},{"name":"B"}]}""")
        assertEquals(listOf(GeoPlace(1.5, 2.0, "A"), null), places.map { it.place })
        assertEquals("C", items("""{"type":"items","title":"x","items":[{"title":"C","location":{"latitude":1,"longitude":2}}]}""").single().place?.label)
    }

    @Test
    fun daysAreReadOnlyWhenThereIsOneWayToReadThem() {
        val today = LocalDate.of(2026, 12, 24)
        fun start(day: String, time: String = "19:00") = CalendarLogic.of(day, time, "", today)?.start
        val expected = LocalDateTime.of(2026, 11, 28, 19, 0)
        for (day in listOf("Sat 28 Nov", "Sat, Nov 28", "28 November 2026", "2026-11-28", "Sa., 28.11.", "28.11.2026", "Samstag, 28. November")) {
            assertEquals(day, expected, start(day))
        }
        assertEquals("the nearest year", LocalDate.of(2027, 1, 2), start("2 Jan")?.toLocalDate())
        for (day in listOf("Sun 28 Nov", "28/11", "28-30 Nov", "Tomorrow", "", "31 Feb", "November", "2026.11.28", "128.11.2026", "2026-11-281")) assertNull(day, start(day))
        assertEquals(19, start("28 Nov", "7 pm")?.hour)
        assertEquals(0, start("28 Nov", "12:15 am")?.hour)
        for (time in listOf("7", "evening", "25:00", "13 pm", "~19:00")) assertNull(time, start("28 Nov", time))
    }

    @Test
    fun aPlanOpensTheCalendarsForm() {
        val today = LocalDate.of(2026, 12, 24)
        val night = CalendarLogic.of("28 Nov", "22:00", "01:00", today)!!
        val intent = calendarIntent(night, "Concert", "Row 3", ZoneId.of("Europe/Berlin"))
        assertEquals(Intent.ACTION_INSERT, intent.action)
        val begin = intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0)
        assertEquals("2026-11-28T21:00:00Z", java.time.Instant.ofEpochMilli(begin).toString())
        assertEquals(3 * 3_600_000L, intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0) - begin)
        val whole = calendarIntent(CalendarLogic.of("28 Nov", "", "", today)!!, "Fair", "")
        assertTrue(whole.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        assertEquals("2026-11-28T00:00:00Z", java.time.Instant.ofEpochMilli(whole.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0)).toString())
    }

    @Test
    fun sharedWordsLoseWhatNobodySeesAndDoNotComeBack() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).get()
        shareText(activity, "Hello\u202e you")
        val chooser = shadowOf(activity).nextStartedActivity
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("Hello you", send.getStringExtra(Intent.EXTRA_TEXT))
        val left = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)!!
        assertEquals(listOf(ComponentName(app, ShareActivity::class.java)), left.toList())
    }

    private fun offered(bytes: ByteArray): Pair<OutgoingFile, Uri> {
        val sealed = OutgoingFiles.place(app)
        sealed.create().use { it.write(bytes) }
        val file = OutgoingFile(sealed, "plan.pdf", "application/pdf", bytes.size.toLong())
        return file to OutgoingFiles.offer(app, file)
    }

    @Test
    fun aSharedFileIsReadOnlyWhileItIsShared() {
        val bytes = ByteArray(50_000) { (it * 7).toByte() }
        val (file, uri) = offered(bytes)
        assertFalse("nothing readable lies on the disk", java.io.File(file.sealed.path).readBytes().contentEquals(bytes))
        val provider = Robolectric.setupContentProvider(OutgoingFileProvider::class.java)
        assertEquals("application/pdf", provider.getType(uri))
        provider.query(uri, null, null, null, null)!!.use {
            it.moveToFirst()
            assertEquals("plan.pdf", it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            assertEquals(50_000L, it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        val reader = OutgoingReader(file)
        val part = ByteArray(1_000)
        assertEquals(1_000, reader.onRead(12_345, 1_000, part))
        assertArrayEquals(bytes.copyOfRange(12_345, 13_345), part)
        assertEquals("the end", 5, reader.onRead(49_995, 1_000, part))
        assertEquals(0, reader.onRead(50_000, 10, part))
        assertThrows(FileNotFoundException::class.java) { provider.openFile(uri, "rw") }
        assertNull(provider.getType(uri.buildUpon().path("/other").build()))

        OutgoingFiles.drop(app)
        assertThrows(ErrnoException::class.java) { reader.onRead(0, 10, part) }
        assertThrows(FileNotFoundException::class.java) { provider.openFile(uri, "r") }
        assertNull(provider.query(uri, null, null, null, null))
        assertFalse(java.io.File(file.sealed.path).exists())
    }

    @Test
    fun theNextShareEndsTheOneBeforeAndOldTimersLeaveItAlone() {
        val (first, old) = offered(byteArrayOf(1))
        val (_, new) = offered(byteArrayOf(2))
        assertFalse(first.open)
        OutgoingFiles.drop(app, only = old)
        assertNotNull(OutgoingFiles.find(new.lastPathSegment))
    }

    @Test
    fun tenMinutesEndItEvenWhileTheAppIsHeldUp() {
        val (file, uri) = offered(byteArrayOf(1, 2, 3))
        val reader = OutgoingReader(file)
        assertEquals(3, reader.onRead(0, 3, ByteArray(3)))
        android.os.SystemClock.setCurrentTimeMillis(android.os.SystemClock.uptimeMillis() + 10 * 60_000L)
        assertThrows(ErrnoException::class.java) { reader.onRead(0, 3, ByteArray(3)) }
        assertNull(OutgoingFiles.find(uri.lastPathSegment))
    }

    @Test
    fun aFileStillBeingFetchedAtSignOutIsNotShared() {
        lateinit var controller: nod.client.ui.NodController
        val transport = object : nod.client.net.HttpTransport {
            override fun execute(request: nod.client.net.HttpRequest) = nod.client.net.HttpResponse(404, emptyMap(), "{}")
            override fun stream(request: nod.client.net.HttpRequest, onLine: (String) -> Unit) = nod.client.net.StreamResult(404, "")
            override fun download(
                request: nod.client.net.HttpRequest,
                onHeaders: (Int, Map<String, String>) -> Unit,
                onBytes: (ByteArray, Int) -> Unit,
            ): nod.client.net.DownloadResult {
                onHeaders(200, emptyMap())
                onBytes(byteArrayOf(1, 2, 3), 3)
                controller.shareOut.drop()
                return nod.client.net.DownloadResult(200, "")
            }
        }
        controller = nod.client.ui.NodController(app)
        controller.testApi = nod.client.net.NodApiClient(transport, "synthetic-test-token")
        controller.settings = nod.client.data.AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        val file = nod.client.model.Artifact("f1", "plan.pdf", "application/pdf", 3, "/api/artifacts/f1")
        var done = false
        var request: Intent? = null
        controller.viewModelScope.launch {
            request = controller.shareOut.request(file)
            done = true
        }
        val end = System.currentTimeMillis() + 10_000
        while (!done && System.currentTimeMillis() < end) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(done)
        assertNull(request)
        assertNull(controller.shareOut.fetching)
        assertTrue(java.io.File(app.cacheDir, OutgoingFiles.FOLDER).listFiles().orEmpty().isEmpty())
    }

    @Test
    fun onlyKnownKindsOfFilesAreShared() {
        assertEquals("image/png", AttachmentLogic.shareType("image/png"))
        assertEquals("text/plain", AttachmentLogic.shareType("text/markdown; charset=utf-8"))
        for (type in listOf("text/html", "image/svg+xml", "application/vnd.android.package-archive", "")) assertNull(type, AttachmentLogic.shareType(type))
        assertFalse("a file Nod keeps is never renewed", AttachmentLogic.needsRenewal(AttachmentLogic.LIES_IN_NOD, 5))
    }
}
