package nod.client

import android.Manifest
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import java.io.File
import java.time.Instant
import java.util.UUID
import nod.client.data.AppSettings
import nod.client.data.ChatArchive
import nod.client.model.Artifact
import nod.client.ui.AudioPlayer
import nod.client.ui.NodController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaPlayer

/** Two voice messages in one chat. */
@RunWith(RobolectricTestRunner::class)
class AudioPlayerTest {
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private val directory = File(System.getProperty("java.io.tmpdir"), "audio-${UUID.randomUUID()}").apply { mkdirs() }

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun count(label: Int): Int =
        compose.onAllNodesWithContentDescription(compose.activity.getString(label)).fetchSemanticsNodes().size

    @Test
    fun theSecondVoiceMessagePausesTheFirst() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60_000, 0) }
        val nod = FakeNod()
        val sounds = listOf("a1111111-1111-4111-8111-111111111111", "b1111111-1111-4111-8111-111111111111").map {
            nod.on("GET /api/artifacts/$it", "sound")
            Artifact(it, "voice.wav", "audio/wav", 5, "/api/artifacts/$it")
        }
        val archive = ChatArchive(directory = directory, wrapKey = { it }, unwrapKey = { it }, eraseKey = {}, isLocked = { false }, now = Instant::now)
        val controller = NodController.forTest(
            compose.activity.application,
            AppSettings(serverUrl = "https://nod.example.ts.net", token = "synthetic-test-token"),
            archive,
            nod.api,
        )
        compose.runOnUiThread {
            compose.activity.setContent { MaterialTheme { Column { sounds.forEach { AudioPlayer(controller, it) } } } }
        }
        val play = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.audio_play))
        play[0].performClick()
        compose.waitUntil(5_000) { count(R.string.audio_pause) == 1 }
        // Only the second one still offers to play.
        play[0].performClick()
        compose.waitUntil(5_000) { nod.requests.size >= 2 && controller.sounding != null }
        compose.waitUntil(5_000) {
            val nodes = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.audio_pause)).fetchSemanticsNodes()
            val waiting = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.audio_play)).fetchSemanticsNodes()
            nodes.size == 1 && waiting.size == 1 && waiting.single().positionInRoot.y < nodes.single().positionInRoot.y
        }
        assertEquals(1, count(R.string.audio_pause))
        compose.runOnUiThread { controller.sounding = null }
        compose.waitUntil(5_000) { count(R.string.audio_pause) == 0 }
    }
}
