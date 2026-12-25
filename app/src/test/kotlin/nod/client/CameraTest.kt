package nod.client

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.io.File
import java.time.Duration
import kotlinx.coroutines.cancel
import nod.client.data.AppSettings
import nod.client.net.HttpResponse
import nod.client.ui.CameraApp
import nod.client.ui.NodCamera
import nod.client.ui.NodController
import nod.client.ui.UploadState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** A photo from the composer: one place, one camera app, two minutes, and no plain file afterwards (CON-6a). */
@RunWith(RobolectricTestRunner::class)
class CameraTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    /** AndroidX keeps the application of the first test in a class for the view models of all others. */
    private val context by lazy { controller.getApplication<Application>() }
    private val camera = CameraApp("org.example.camera", "org.example.camera.Main", "Camera")
    private val picture = PhotoFixtures.baseJpeg()

    private val plain get() = File(context.cacheDir, NodCamera.FOLDER).listFiles().orEmpty().toList()
    private val sealed get() = File(context.cacheDir, NodCamera.SEALED).listFiles().orEmpty().toList()

    @Before
    fun start() {
        wait { controller.settings != null }
        compose.runOnUiThread {
            controller.testApi = nod.api
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "")
        }
    }

    private fun wait(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            compose.waitForIdle()
            if (compose.runOnUiThread(what)) return
            assertTrue("it never happened", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun begin(): Intent = checkNotNull(compose.runOnUiThread<Intent?> { controller.camera.begin(null, camera) })

    private fun returned(result: Int) {
        compose.runOnUiThread { controller.camera.returned(result) }
        compose.waitForIdle()
    }

    private fun install(name: String, system: Boolean) {
        val packages = shadowOf(context.packageManager)
        val activity = ComponentName(name, "$name.Main")
        packages.addActivityIfNotPresent(activity).exported = true
        packages.addIntentFilterForActivity(activity, IntentFilter(MediaStore.ACTION_IMAGE_CAPTURE).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        val info = packages.getInternalMutablePackageInfo(name).applicationInfo!!
        info.flags = if (system) info.flags or ApplicationInfo.FLAG_SYSTEM else info.flags and ApplicationInfo.FLAG_SYSTEM.inv()
    }

    @Test
    fun theCameraAppMayOnlyWriteToOneFile() {
        val request = begin()
        val uri = IntentCompat.getParcelableExtra(request, MediaStore.EXTRA_OUTPUT, Uri::class.java)!!
        assertEquals(ComponentName(camera.packageName, camera.activity), request.component)
        assertEquals("${context.packageName}.capture", uri.authority)
        assertEquals(Intent.FLAG_GRANT_WRITE_URI_PERMISSION, request.flags)
        assertEquals("nothing else is added on the way", uri, request.clipData!!.getItemAt(0).uri)
        assertEquals(plain.single().name, uri.lastPathSegment)
    }

    @Test
    fun aPhotoIsSentAndNothingPlainIsLeft() {
        val bodies = mutableListOf<ByteArray>()
        nod.on("POST /api/uploads") { request ->
            bodies += request.bodySource!!.open().use { it.readBytes() }
            if (bodies.size == 1) HttpResponse(503, emptyMap(), """{"error":"Busy"}""")
            else HttpResponse(200, emptyMap(), """{"id":"$FILE_ID","name":"photo.jpg","mimeType":"image/jpeg","size":2000}""")
        }
        begin()
        plain.single().writeBytes(picture)
        returned(Activity.RESULT_OK)
        wait { controller.uploads.singleOrNull()?.state == UploadState.FAILED }
        assertTrue("the plain photo is gone", plain.isEmpty())
        val kept = sealed.single().readBytes()
        assertEquals(picture.size, kept.size)
        assertFalse("what is left is encrypted", picture.contentEquals(kept))
        assertArrayEquals(picture, bodies.single())
        assertTrue(controller.uploads.single().name.startsWith("photo-"))

        compose.runOnUiThread { controller.retryUpload(controller.uploads.single()) }
        wait { controller.uploads.single().state == UploadState.READY }
        assertArrayEquals("the same photo again", picture, bodies.last())
        wait { sealed.isEmpty() }
        assertNull(controller.uploads.single().source)
    }

    @Test
    fun aPhotoThatIsTakenOutIsDeleted() {
        nod.on("POST /api/uploads", """{"error":"Busy"}""", 503)
        begin()
        plain.single().writeBytes(picture)
        returned(Activity.RESULT_OK)
        wait { controller.uploads.singleOrNull()?.state == UploadState.FAILED }
        compose.runOnUiThread { controller.removeUpload(controller.uploads.single().localId) }
        wait { sealed.isEmpty() }
    }

    @Test
    fun nothingIsKeptWhenNoPhotoWasTaken() {
        begin()
        plain.single().writeBytes(picture)
        returned(Activity.RESULT_CANCELED)
        assertTrue(plain.isEmpty())
        assertTrue(controller.uploads.isEmpty())
        assertNull(controller.notice)

        begin()
        returned(Activity.RESULT_OK)
        wait { controller.notice == context.getString(R.string.photo_empty) }
        assertTrue(plain.isEmpty())
        assertTrue(controller.uploads.isEmpty())
    }

    @Test
    fun aPhotoIsGoneAfterTwoMinutes() {
        begin()
        plain.single().writeBytes(picture)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(121))
        compose.waitForIdle()
        assertTrue(plain.isEmpty())
        returned(Activity.RESULT_OK)
        assertEquals(context.getString(R.string.photo_lost), controller.notice)
        assertTrue(controller.uploads.isEmpty())
    }

    /** Android may hold back the timer of an app that is not on the screen. The clock still counts. */
    @Test
    fun aPhotoThatComesTooLateIsNotSent() {
        begin()
        val file = plain.single().apply { writeBytes(picture) }
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 121_000)
        compose.runOnUiThread { controller.camera.returned(Activity.RESULT_OK) }
        assertFalse(file.exists())
        assertTrue(controller.uploads.isEmpty())
    }

    /** A frozen app may only hear that the screen is on again (DAT-2). */
    @Test
    fun aDarkScreenEndsIt() {
        for (news in listOf(Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON)) {
            begin()
            plain.single().writeBytes(picture)
            context.sendBroadcast(Intent(news))
            ShadowLooper.idleMainLooper()
            assertTrue(news, plain.isEmpty())
            // A camera app that can no longer write may give up or crash. The owner learns why.
            returned(Activity.RESULT_CANCELED)
            assertEquals(news, context.getString(R.string.photo_lost), controller.notice)
            compose.runOnUiThread { controller.notice = null }
            returned(Activity.RESULT_CANCELED)
            assertNull("said once", controller.notice)
        }
    }

    @Test
    fun nothingPlainIsLeftWhenTheAppClosesInTheMiddle() {
        begin()
        plain.single().writeBytes(picture)
        compose.runOnUiThread {
            controller.camera.returned(Activity.RESULT_OK)
            controller.viewModelScope.cancel()
        }
        wait { plain.isEmpty() && sealed.isEmpty() }
    }

    @Test
    fun onlyOnePhotoIsUnderWay() {
        begin()
        val first = plain.single().name
        begin()
        assertNotEquals(first, plain.single().name)
    }

    @Test
    fun theCameraOfThePhoneIsFoundAndAskedForOnce() {
        assertNull(controller.camera.find())
        install("org.example.camera", system = true)
        val found = controller.camera.find()
        assertNotNull(found)
        assertEquals("org.example.camera", found!!.packageName)
        assertTrue(controller.camera.isNew(found))
        compose.runOnUiThread { controller.setCameraApp(found.packageName) }
        assertFalse(controller.camera.isNew(found))
        assertTrue("another app needs a yes of its own", controller.camera.isNew(found.copy(packageName = "org.example.other")))
    }

    private companion object {
        const val FILE_ID = "66666666-6666-4666-8666-666666666666"
    }
}
