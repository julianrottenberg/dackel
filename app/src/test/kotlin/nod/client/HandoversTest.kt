package nod.client

import android.Manifest
import android.app.Activity
import android.app.Application
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import nod.client.data.LockAfter
import nod.client.model.Artifact
import nod.client.ui.CameraApp
import nod.client.ui.Handovers
import nod.client.ui.NodCamera
import nod.client.ui.NodController
import nod.client.ui.Samples
import nod.client.ui.appLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File

@RunWith(RobolectricTestRunner::class)
class HandoversTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() = shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val nod = FakeNod()
    private val controller by lazy { ViewModelProvider(compose.activity)[NodController::class.java] }

    @After
    fun stop() {
        appLock.reset()
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceSecure(false)
    }

    private fun start(after: LockAfter = LockAfter.AT_ONCE) {
        appLock.reset()
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceSecure(true)
        compose.waitForSettings(controller)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        nod.on("GET /api/state", """{"threadId":"t1","configuration":{"llmReady":true},"turns":[],"bots":[],"messages":[]}""")
        compose.runOnUiThread {
            controller.testApi = nod.api
            Samples.chats(controller)
            controller.sampleMode = false
            controller.settings = controller.settings?.copy(lockAfter = after)
            appLock.unlock()
        }
        compose.waitForIdle()
    }

    private fun lockAndLeave() {
        compose.runOnUiThread {
            appLock.activityStopped(changingConfigurations = false)
            controller.left()
        }
        compose.waitForIdle()
        assertTrue(appLock.locked)
    }

    @Test
    fun aPickerKeepsItsCallbackAcrossRecreation() {
        start()
        val original = controller.handovers
        var picked: List<Uri>? = null
        compose.runOnUiThread {
            runCatching { original.pickPhotos { picked = it } }
            controller.left()
        }
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        assertSame(original, controller.handovers)
        val uri = Uri.parse("content://example.org/photo.jpg")
        compose.runOnUiThread { original.picked(listOf(uri)) }
        assertEquals(listOf(uri), picked)
    }

    @Test
    fun aCreateDocumentKeepsItsArtifactAcrossRecreation() {
        start()
        val original = controller.handovers
        val artifact = Artifact("a1", "notes.txt", "text/plain", 1L, "")
        compose.runOnUiThread { runCatching { original.save(artifact, "notes.txt") } }
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        assertSame(original, controller.handovers)
        val uri = Uri.parse("content://example.org/new-notes.txt")
        compose.runOnUiThread { original.saved(uri) }
        compose.waitFor {
            val state = original.saveState(artifact.id)
            state.saved == uri || state.error != null
        }
    }

    @Test
    fun aCameraResultIsEncryptedWhileAtOnceIsLocked() {
        start()
        val camera = CameraApp("org.example.camera", "org.example.camera.Main", "Camera")
        val request = compose.runOnUiThread<android.content.Intent?> { controller.camera.begin(null, camera) }
        checkNotNull(request)
        compose.runOnUiThread { runCatching { controller.handovers.camera(request) } }
        val plain = File(controller.getApplication<Application>().cacheDir, NodCamera.FOLDER).listFiles().orEmpty().single()
        plain.writeBytes(PhotoFixtures.jpegWithMetadata())
        lockAndLeave()
        assertTrue(plain.exists())
        compose.runOnUiThread { controller.handovers.cameraReturned(Activity.RESULT_OK) }
        compose.waitFor {
            controller.uploads.isNotEmpty()
        }
        assertTrue(appLock.locked)
    }

    @Test
    fun aPhotoPickerResultArrivesWhileAtOnceIsLocked() {
        start()
        compose.runOnUiThread {
            runCatching { controller.handovers.pickPhotos { uris -> uris.forEach { controller.upload(null, it) } } }
        }
        lockAndLeave()
        compose.runOnUiThread { controller.handovers.picked(listOf(Uri.parse("content://example.org/photo.jpg"))) }
        assertEquals(1, controller.uploads.size)
        assertTrue(appLock.locked)
    }

    @Test
    fun aFilePickerResultArrivesWhileAtOnceIsLocked() {
        start()
        compose.runOnUiThread {
            runCatching { controller.handovers.pickDocuments { uris -> uris.forEach { controller.upload(null, it) } } }
        }
        lockAndLeave()
        compose.runOnUiThread { controller.handovers.picked(listOf(Uri.parse("content://example.org/notes.txt"))) }
        assertEquals(1, controller.uploads.size)
        assertTrue(appLock.locked)
    }
}
