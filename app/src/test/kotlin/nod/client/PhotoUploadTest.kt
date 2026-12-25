package nod.client

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import java.io.File
import nod.client.data.AppSettings
import nod.client.data.AttachmentFiles
import nod.client.data.ShareStaging
import nod.client.data.VoiceFile
import nod.client.logic.StagedFile
import nod.client.net.HttpRequest
import nod.client.net.HttpResponse
import nod.client.ui.CameraApp
import nod.client.ui.NodCamera
import nod.client.ui.NodController
import nod.client.ui.UploadState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/** Picked, shared and taken pictures reach Nod without their hidden data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoUploadTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val bodies = mutableListOf<ByteArray>()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }
    private val context by lazy { controller.getApplication<Application>() }
    private val camera = CameraApp("org.example.camera", "org.example.camera.Main", "Camera")

    class Picked : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String = mime
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            args: Array<out String>?,
            order: String?,
        ): Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            addRow(arrayOf<Any>(displayName, bytes.size.toLong()))
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = File(context!!.cacheDir, "picked-provider").apply { writeBytes(bytes) }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

        companion object {
            @Volatile
            var displayName: String = "ben.jpg"

            @Volatile
            var mime: String = "image/jpeg"

            @Volatile
            var bytes: ByteArray = ByteArray(0)

            fun put(name: String, type: String, data: ByteArray) {
                displayName = name
                mime = type
                bytes = data
            }
        }
    }

    @Before
    fun start() {
        Robolectric.setupContentProvider(Picked::class.java, "org.example.picker")
        compose.waitForSettings(controller)
        compose.runOnUiThread {
            controller.testApi = nod.api
            controller.settings = AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token")
        }
        nod.on("POST /api/uploads") { request ->
            bodies += request.bodySource!!.open().use { it.readBytes() }
            HttpResponse(200, emptyMap(), """{"id":"$FILE_ID","name":"","mimeType":"image/jpeg","size":1,"url":"/api/artifacts/$FILE_ID"}""")
        }
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (compose.runOnUiThread(what)) return
            assertTrue("it never happened", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun pick(name: String, type: String, bytes: ByteArray) {
        Picked.put(name, type, bytes)
        val uri = Uri.Builder().scheme("content").authority("org.example.picker").appendPath(name).build()
        compose.runOnUiThread { controller.upload(null, uri) }
    }

    private fun waitForText(text: String) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()) return
            assertTrue("text never appeared: $text", System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private fun uploadRequest(): HttpRequest = nod.requests.last { it.path == "/api/uploads" }

    private fun header(request: HttpRequest): String =
        String(request.bodyPrefix ?: ByteArray(0), Charsets.UTF_8)

    private fun assertCleanJpeg(bytes: ByteArray) {
        assertFalse("metadata leaked", PhotoFixtures.hasMark(PhotoFixtures.text(bytes)))
        assertTrue("ICC survives", PhotoFixtures.indexOf(bytes, PhotoFixtures.iccProfile()) >= 0)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("cleaned picture decodes", bitmap)
        bitmap!!.recycle()
    }

    @Test
    fun aPickedPictureReachesNodWithoutItsHiddenData() {
        val original = PhotoFixtures.jpegWithMetadata()
        pick("PXL_20261221_141500.jpg", "image/jpeg", original)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertEquals(1, bodies.size)
        assertCleanJpeg(bodies.single())
        val parts = header(uploadRequest())
        assertTrue("the date in the name stays", parts.contains("filename=\"PXL_20261221_141500.jpg\""))
        assertTrue(parts.contains("Content-Type: image/jpeg"))
        assertEquals("PXL_20261221_141500.jpg", compose.runOnUiThread { controller.uploads.single().name })
    }

    @Test
    fun withTheSettingOnAPickedPictureGoesUnchanged() {
        val original = PhotoFixtures.jpegWithMetadata()
        compose.runOnUiThread { controller.setPhotosUnchanged(true) }
        pick("PXL_20261221_141500.jpg", "image/jpeg", original)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertArrayEquals(original, bodies.single())
    }

    @Test
    fun aTextFileGoesThroughUnchanged() {
        val original = "Hello Ada, this is a note from Ben.\n".toByteArray()
        pick("notes for Ada.txt", "text/plain", original)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertArrayEquals(original, bodies.single())
        val parts = header(uploadRequest())
        assertTrue(parts.contains("filename=\"notes for Ada.txt\""))
        assertTrue(parts.contains("Content-Type: text/plain"))
    }

    @Test
    fun aPictureThatCannotBeCleanedIsNotSentAndSaysWhy() {
        val broken = byteArrayOf(
            0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte(),
        ) + ByteArray(64) { 0x42 }
        pick("holiday.heic", "image/heic", broken)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.FAILED }
        val error = compose.runOnUiThread { controller.uploads.single().error }
        assertEquals(context.getString(R.string.photo_clean_failed), error)
        assertTrue("nothing reached the server", nod.requests.isEmpty())
        assertTrue(AttachmentFiles.cacheDir(context).listFiles().isNullOrEmpty())
    }

    @Test
    fun aSharedPictureReachesNodWithoutItsHiddenData() {
        val original = PhotoFixtures.jpegWithMetadata()
        val staged = File(ShareStaging.dir(context), "staged-share-test")
        val sealed = VoiceFile(staged).apply { create().use { it.write(original) } }
        compose.runOnUiThread {
            controller.uploadStaged(null, StagedFile(sealed, "ben.jpg", "image/jpeg", original.size.toLong()))
        }
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertCleanJpeg(bodies.single())
        assertFalse("the staged copy is deleted", staged.exists())
        assertEquals("ben.jpg", compose.runOnUiThread { controller.uploads.single().name })
        val parts = header(uploadRequest())
        assertTrue(parts.contains("filename=\"ben.jpg\""))
        assertTrue(parts.contains("Content-Type: image/jpeg"))
    }

    @Test
    fun aSharedDocumentGoesStraightFromItsEncryptedCopy() {
        val original = "%PDF-1.7 menu for Friday".toByteArray()
        val sealed = VoiceFile(File(ShareStaging.dir(context), "staged-document")).apply { create().use { it.write(original) } }
        compose.runOnUiThread { controller.uploadStaged(null, StagedFile(sealed, "menu.pdf", "application/pdf", original.size.toLong())) }
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertArrayEquals(original, bodies.single())
        assertFalse(File(sealed.path).exists())
        assertTrue(AttachmentFiles.cacheDir(context).listFiles().isNullOrEmpty())
    }

    @Test
    fun aSharedPictureWithTheSettingOnGoesUnchanged() {
        val original = PhotoFixtures.jpegWithMetadata()
        val staged = File(ShareStaging.dir(context), "staged-share-unchanged")
        val sealed = VoiceFile(staged).apply { create().use { it.write(original) } }
        compose.runOnUiThread {
            // The share was copied in while the setting was off. It is read when the picture is sent.
            controller.setPhotosUnchanged(true)
            controller.uploadStaged(null, StagedFile(sealed, "ben.jpg", "image/jpeg", original.size.toLong()))
        }
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertArrayEquals(original, bodies.single())
        assertFalse(staged.exists())
    }

    private fun takePhoto(bytes: ByteArray): File {
        val request = checkNotNull(compose.runOnUiThread<Intent?> { controller.camera.begin(null, camera) })
        val uri = IntentCompat.getParcelableExtra(request, MediaStore.EXTRA_OUTPUT, Uri::class.java)
        assertNotNull(uri)
        val folder = File(context.cacheDir, NodCamera.FOLDER)
        val plain = folder.listFiles().orEmpty().single()
        plain.writeBytes(bytes)
        compose.runOnUiThread { controller.camera.returned(Activity.RESULT_OK) }
        return plain
    }

    @Test
    fun aCameraPhotoIsCleanedBeforeItIsEncrypted() {
        val original = PhotoFixtures.jpegWithMetadata()
        val plain = takePhoto(original)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertCleanJpeg(bodies.single())
        assertFalse("the plain photo is gone", plain.exists())
        assertTrue("no temporary file is left", File(context.cacheDir, NodCamera.FOLDER).listFiles().isNullOrEmpty())
        // The app deletes it on another thread once the upload is done.
        waitFor { File(context.cacheDir, NodCamera.SEALED).listFiles().isNullOrEmpty() }
        val parts = header(uploadRequest())
        assertTrue(parts.contains("filename=\"photo-"))
        assertTrue(parts.contains("Content-Type: image/jpeg"))
    }

    @Test
    fun aCameraPhotoWithTheSettingOnGoesUnchanged() {
        val original = PhotoFixtures.jpegWithMetadata()
        compose.runOnUiThread { controller.setPhotosUnchanged(true) }
        takePhoto(original)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertArrayEquals(original, bodies.single())
    }

    @Test
    fun aCameraPhotoThatCannotBeCleanedIsNotSentAndSaysWhy() {
        val broken = byteArrayOf(
            0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte(),
        ) + ByteArray(64) { 0x42 }
        val plain = takePhoto(broken)
        waitForText(context.getString(R.string.photo_clean_failed))
        assertTrue("nothing reached the server", nod.requests.isEmpty())
        assertTrue("no upload chip", compose.runOnUiThread { controller.uploads.isEmpty() })
        assertFalse(plain.exists())
        assertTrue(File(context.cacheDir, NodCamera.FOLDER).listFiles().isNullOrEmpty())
        assertTrue(File(context.cacheDir, NodCamera.SEALED).listFiles().isNullOrEmpty())
    }

    @Test
    fun aFailedCameraUploadKeepsOnlyTheCleanedEncryptedPhotoForARetry() {
        nod.on("POST /api/uploads") { request ->
            bodies += request.bodySource!!.open().use { it.readBytes() }
            HttpResponse(503, emptyMap(), """{"error":"Busy"}""")
        }
        val original = PhotoFixtures.jpegWithMetadata()
        val plain = takePhoto(original)
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.FAILED }
        assertFalse(plain.exists())
        val sealed = File(context.cacheDir, NodCamera.SEALED).listFiles().orEmpty().single()
        val stored = sealed.readBytes()
        assertFalse("the sealed photo is clean, not the original", PhotoFixtures.hasMark(PhotoFixtures.text(stored)))
        assertFalse("it is encrypted", stored.contentEquals(bodies.single()))
        assertCleanJpeg(bodies.single())
        nod.on("POST /api/uploads") { request ->
            bodies += request.bodySource!!.open().use { it.readBytes() }
            HttpResponse(200, emptyMap(), """{"id":"$FILE_ID","name":"","mimeType":"image/jpeg","size":1,"url":"/api/artifacts/$FILE_ID"}""")
        }
        compose.runOnUiThread { controller.retryUpload(controller.uploads.single()) }
        waitFor { controller.uploads.singleOrNull()?.state == UploadState.READY }
        assertCleanJpeg(bodies.last())
    }

    private companion object {
        const val FILE_ID = "77777777-7777-4777-8777-777777777777"
    }
}
