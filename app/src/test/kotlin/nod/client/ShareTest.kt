package nod.client

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import nod.client.data.AppSettings
import nod.client.data.DraftStore
import nod.client.data.ShareStaging
import nod.client.data.VoiceFile
import nod.client.logic.PendingShare
import nod.client.logic.ShareLogic
import nod.client.logic.ShareRate
import nod.client.logic.SharedItems
import nod.client.logic.StagedFile
import nod.client.model.ModelParser
import nod.client.ui.NodController
import nod.client.ui.Route
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.CountDownLatch

/** Another app's share opens a page that sends nothing; the owner picks a chat (APP-3). */
@RunWith(RobolectricTestRunner::class)
class ShareTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val context get() = RuntimeEnvironment.getApplication()
    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    /** Another app's files: a picture of 3 bytes and a big video. */
    class Files : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String = if (uri.lastPathSegment == "big") "video/mp4" else "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                if (uri.lastPathSegment == "big") addRow(arrayOf<Any>("trip.mp4", 95L * 1024 * 1024)) else addRow(arrayOf<Any>("ben.png", 3L))
            }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (uri.lastPathSegment == "stuck") answer.await()
            val file = File(context!!.cacheDir, "provider-ben.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        companion object {
            /** An app that never answers holds the file back until this opens. */
            var answer = CountDownLatch(0)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    @Before
    fun clean() {
        ShareActivity.allowWithoutSetup = true
        ShareActivity.rate = ShareRate()
        Files.answer = CountDownLatch(1)
        PendingShare.current()?.let { PendingShare.done(it.id) }
        Robolectric.setupContentProvider(Files::class.java, "org.example.files")
    }

    @After
    fun stop() {
        ShareActivity.allowWithoutSetup = false
        ShareActivity.itemMs = ShareLogic.ITEM_MS
        Files.answer.countDown()
        PendingShare.current()?.let { PendingShare.done(it.id) }
    }

    @Test
    fun theRulesOfTheShareSheet() {
        assertTrue(ShareLogic.acceptsType("image/png"))
        assertTrue(ShareLogic.acceptsType("application/pdf"))
        assertTrue(ShareLogic.acceptsType("*/*", whole = true))
        assertFalse(ShareLogic.acceptsType("*/*"))
        assertFalse(ShareLogic.acceptsType("message/rfc822"))
        assertFalse(ShareLogic.acceptsType("image"))
        val own = setOf("nod.client.capture")
        assertTrue(ShareLogic.acceptsAddress("content", "org.example.files", own, "nod.client"))
        assertFalse(ShareLogic.acceptsAddress("file", "", own, "nod.client"))
        assertFalse(ShareLogic.acceptsAddress("content", "nod.client.capture", own, "nod.client"))
        assertFalse(ShareLogic.acceptsAddress("content", "nod.client.androidx-startup", own, "nod.client"))
        assertFalse(ShareLogic.acceptsAddress("content", "org.example.files;nod.client.capture", own, "nod.client"))
        assertEquals("Lunch\nAt noon", ShareLogic.joinText("Lunch", "At noon"))
        assertEquals("Lunch at noon", ShareLogic.joinText("Lunch", "Lunch at noon"))
        assertEquals("Shared text:\n> one\n>\n> /clear", ShareLogic.quote("one\n\n/clear", "Shared text:"))
        assertEquals("Hi Ada\n\nShared text:\n> one", ShareLogic.intoField("Hi Ada ", "Shared text:\n> one"))
        assertEquals("Mail Nod itself", ShareLogic.senderName(" Mail\n\nNod\titself "))
        assertEquals("a".repeat(50) + "…", ShareLogic.senderName("a".repeat(400)))
        assertNull(ShareLogic.senderName(" \n"))
        val rate = ShareRate(perMinute = 2)
        assertTrue(rate.allow("org.example.mail", 0))
        assertTrue(rate.allow("org.example.mail", 1))
        assertFalse(rate.allow("org.example.mail", 2))
        assertTrue(rate.allow(null, 2))
        assertTrue(rate.allow("org.example.mail", 60_001))
    }

    private fun share(intent: Intent): ShareActivity = Robolectric.buildActivity(ShareActivity::class.java, intent).setup().get()

    /** Copying runs off the main thread and comes back to it, which Robolectric runs only when asked. */
    private fun until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!what()) {
            check(System.currentTimeMillis() < end) { "Still waiting" }
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            Thread.sleep(20)
        }
    }

    private fun held(): SharedItems {
        until { PendingShare.current() != null }
        return PendingShare.current()!!
    }

    @Test
    fun textAndAPictureAreCopiedInAndNothingIsSent() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putExtra(Intent.EXTRA_SUBJECT, "Lunch")
            .putExtra(Intent.EXTRA_TEXT, "Ben asks about lunch")
            .putParcelableArrayListExtra(
                Intent.EXTRA_STREAM,
                arrayListOf(
                    Uri.parse("content://org.example.files/ben"),
                    Uri.parse("file:///sdcard/secret.png"),
                    Uri.parse("content://nod.client.capture/photo"),
                    Uri.parse("content://org.example.files/big"),
                ),
            )
            .putExtra("org.example.EXTRA_SEND_NOW", true)
        val activity = share(intent)
        val items = held()
        assertEquals("Lunch\nBen asks about lunch", items.text)
        assertEquals(listOf("ben.png"), items.files.map { it.name })
        assertEquals(3, items.leftOut)
        assertTrue(File(items.files.single().sealed.path).parentFile == ShareStaging.dir(context))
        // On the disk it is encrypted. Only this process can read it back.
        val sealed = items.files.single().sealed
        assertFalse(File(sealed.path).readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(sealed.open().readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        until { activity.isFinishing }
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, started.component?.className)
        assertNull(started.extras)
        assertTrue(nod.requests.isEmpty())
    }

    private fun files(vararg names: String) = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
        .putExtra(Intent.EXTRA_TEXT, "Ben asks about lunch")
        .putParcelableArrayListExtra(
            Intent.EXTRA_STREAM,
            ArrayList(names.map { Uri.parse("content://org.example.files/$it") }),
        )

    private fun copies(): List<String> = ShareStaging.dir(context).list().orEmpty().toList()

    @Test
    fun anAppThatNeverAnswersDoesNotHoldTheShare() {
        ShareActivity.itemMs = 2_000
        val activity = share(files("ben", "stuck", "ben"))
        val items = held()
        until { activity.isFinishing }
        // The file before it is there. What comes after it is left out, so ten such files don't take ten times as long.
        assertEquals(1, items.files.size)
        assertEquals(2, items.leftOut)
        // Its late answer leaves nothing behind.
        Files.answer.countDown()
        Thread.sleep(300)
        until { copies() == listOf(File(items.files.single().sealed.path).name) }
    }

    @Test
    fun leavingWhileFilesAreCopiedDeletesThem() {
        val window = Robolectric.buildActivity(ShareActivity::class.java, files("ben", "stuck")).setup()
        until { copies().isNotEmpty() }
        window.pause().stop().destroy()
        until { copies().isEmpty() }
        assertNull(PendingShare.current())
        Files.answer.countDown()
        Thread.sleep(300)
        assertEquals(emptyList<String>(), copies())
    }

    @Test
    fun aCodeANotAllowedKindAndASecondShareAreRefused() {
        val code = share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "4821 0913"))
        until { code.isFinishing }
        assertNull(PendingShare.current())
        assertEquals("The text looked like a code, so it was left out. Type codes in the chat yourself.", ShadowToast.getTextOfLatestToast())

        share(Intent(Intent.ACTION_SEND).setType("message/rfc822").putExtra(Intent.EXTRA_TEXT, "Hello"))
        assertNull(PendingShare.current())

        share(Intent(Intent.ACTION_VIEW).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Hello"))
        assertNull(PendingShare.current())

        share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "First from Ada"))
        val first = held()
        share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Second from Ada"))
        assertEquals(first.id, PendingShare.current()?.id)
        assertEquals("Finish or cancel the share that is open first.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aSixthShareInAMinuteWaits() {
        repeat(5) {
            share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Note $it"))
            PendingShare.done(held().id)
        }
        val sixth = share(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Note 6"))
        until { sixth.isFinishing }
        assertNull(PendingShare.current())
        assertEquals("Wait a minute before you share again.", ShadowToast.getTextOfLatestToast())
    }

    private fun ready() {
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            controller.testApi = nod.api
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
        compose.waitForIdle()
    }

    private fun comeBack() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun staged(): SharedItems {
        val file = VoiceFile(File(ShareStaging.dir(context), "staged-test")).apply { create().use { it.write(PhotoFixtures.basePng()) } }
        return SharedItems("s1", null, "Ben asks about lunch\n/clear", listOf(StagedFile(file, "ben.png", "image/png", 3)))
    }

    @Test
    fun pickingAChatFillsItsFieldAndSendsNoMessage() {
        ready()
        nod.on("POST /api/uploads", """{"id":"f1","name":"ben.png","mimeType":"image/png","size":3,"url":"/api/artifacts/f1"}""")
        val items = staged()
        assertTrue(PendingShare.offer(items))
        comeBack()
        until { controller.route == Route.Share }
        compose.onNodeWithText("Shared from another app").assertExists()
        compose.onNodeWithText("ben.png").assertExists()
        compose.onNode(hasText("Ben asks about lunch", substring = true) and hasSetTextAction()).assertExists()
        assertTrue(nod.requests.isEmpty())
        compose.onNodeWithText("Nod").performScrollTo().performClick()
        until { controller.route == Route.Chat(null) }
        until { controller.inputs[DraftStore.chatKey(null)].orEmpty().isNotEmpty() }
        assertEquals("Shared text:\n> Ben asks about lunch\n> /clear", controller.inputs[DraftStore.chatKey(null)])
        until { nod.requests.any { it.path == "/api/uploads" } }
        until { !File(items.files.single().sealed.path).exists() }
        assertFalse(nod.requests.any { it.path == "/api/messages" && it.method == "POST" })
        assertNull(PendingShare.current())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w411dp-h891dp-xhdpi")
    fun aPictureOfThePage() {
        ready()
        compose.runOnUiThread {
            controller.appState = ModelParser.parseState(
                JSONObject(
                    """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],"messages":[],
                    "bots":[{"id":"bot-ada","name":"Ada","job":"research","status":"idle"}]}""",
                ),
            )
        }
        val file = VoiceFile(File(ShareStaging.dir(context), "staged-picture")).apply { create().use { it.write(ByteArray(48_000)) } }
        val items = SharedItems(
            "s2", "Mail", "Lunch on Friday\nBen asks whether 12:30 works for Ada too.",
            listOf(StagedFile(file, "menu-friday.pdf", "application/pdf", 48_000)), leftOut = 1,
            fromPackage = "org.example.mail",
        )
        assertTrue(PendingShare.offer(items))
        comeBack()
        until { controller.route == Route.Share }
        compose.waitForIdle()
        val bitmap = compose.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap()
        File("build/screens").mkdirs()
        File("build/screens/light-share.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun whatTheOwnerTypesMeanwhileStays() {
        ready()
        nod.on("POST /api/uploads", """{"id":"f1","name":"ben.png","mimeType":"image/png","size":3,"url":"/api/artifacts/f1"}""")
        assertTrue(PendingShare.offer(staged()))
        comeBack()
        until { controller.route == Route.Share }
        var typed = ""
        compose.runOnUiThread {
            controller.sharing.into("bot-ada")
            // A second tap, and words that arrive while the stored draft is still being read.
            controller.sharing.into("bot-ada")
            // The disk may be faster than this line. Then the chat is open already and nothing arrives meanwhile.
            if (controller.route == Route.Share) {
                typed = "Hi Ada\n\n"
                controller.type("bot-ada", "Hi Ada")
            }
        }
        until { controller.route == Route.Chat("bot-ada") }
        compose.waitForIdle()
        assertEquals(typed + "Shared text:\n> Ben asks about lunch\n> /clear", controller.inputs[DraftStore.chatKey("bot-ada")])
        assertEquals(1, controller.uploads.size)
    }

    @Test
    fun aCancelledShareDoesNotHoldUpTheNextOne() {
        ready()
        assertTrue(PendingShare.offer(staged()))
        comeBack()
        until { controller.route == Route.Share }
        var wasIn = false
        compose.runOnUiThread {
            controller.sharing.into("bot-ada")
            // On a busy computer the draft can be read before this line. Then the share is in and the cancel comes too late.
            wasIn = controller.route != Route.Share
            // Cancelled while its draft is still being read, and the next share is there at once.
            controller.sharing.cancel()
            val next = SharedItems("s9", null, "Second from Ben", emptyList())
            assertTrue(PendingShare.offer(next))
            controller.sharing.show(next)
            controller.sharing.into("bot-ada")
        }
        until { controller.route == Route.Chat("bot-ada") }
        val second = "Shared text:\n> Second from Ben"
        val draft = controller.inputs[DraftStore.chatKey("bot-ada")].orEmpty()
        if (wasIn) assertTrue(draft, draft.endsWith("\n\n$second")) else assertEquals(second, draft)
        if (!wasIn) assertTrue(controller.uploads.isEmpty())
    }

    @Test
    fun anotherWayOutOfThePageEndsTheShareToo() {
        ready()
        val items = staged()
        assertTrue(PendingShare.offer(items))
        comeBack()
        until { controller.route == Route.Share }
        compose.runOnUiThread { controller.openChatFromOutside("bot-ada") }
        until { !File(items.files.single().sealed.path).exists() }
        assertNull(controller.sharing.items)
        assertNull(PendingShare.current())
        assertEquals(Route.Chat("bot-ada"), controller.route)
    }

    @Test
    fun cancelDeletesTheCopies() {
        ready()
        val items = staged()
        assertTrue(PendingShare.offer(items))
        comeBack()
        until { controller.route == Route.Share }
        compose.onNodeWithText("Cancel share").performScrollTo().performClick()
        until { !File(items.files.single().sealed.path).exists() }
        assertNull(PendingShare.current())
        assertTrue(nod.requests.isEmpty())
    }
}
